package cn.edu.bupt.mshd;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import cn.edu.bupt.mshd.CourseAuth.Actor;
import cn.edu.bupt.mshd.CourseAuth.Access;
import cn.edu.bupt.mshd.CourseAuth.BatchCaller;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.sql.Statement;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.util.UriUtils;

@Service
class IngestService {
    private static final Logger LOG = LoggerFactory.getLogger(IngestService.class);
    static final int MAX_ITEMS = 1_000;
    private static final String VALID = "有效";
    private static final String REVIEW = "待校核";
    private final JdbcTemplate db;
    private final TransactionTemplate transactions;
    private final ObjectMapper json;
    private final TextCodec codec;
    private final DeliverySettings settings;
    private final Object batchWorkerLock = new Object();

    IngestService(JdbcTemplate db, PlatformTransactionManager manager, ObjectMapper json, TextCodec codec,
                  DeliverySettings settings) {
        this.db = db;
        this.transactions = new TransactionTemplate(manager);
        this.json = json;
        this.codec = codec;
        this.settings = settings;
    }

    synchronized Acceptance submit(BatchCaller caller, String requestNo, JsonNode items) {
        enforceBatchScope(caller.access(), items);
        return submit(caller.actor(), requestNo, items);
    }

    private void enforceBatchScope(Access access, JsonNode items) {
        if (access == null || (access.region() == null && access.event() == null) || items == null || !items.isArray()) {
            return;
        }
        for (JsonNode item : items) {
            JsonNode raw = item.path("business_code");
            if (raw.isTextual()) {
                String code = raw.asText();
                if (code.matches("[0-9]{36}")) {
                    access.check(code);
                }
            }
        }
    }

    synchronized Acceptance submit(Actor actor, String requestNo, JsonNode items) {
        if (requestNo == null || !requestNo.matches("[A-Za-z0-9._-]{1,64}")
                || requestNo.equals(".") || requestNo.equals("..")) {
            throw ApiProblem.invalid("request_no 须为 1 至 64 位字母、数字、点、下划线或连字符");
        }
        if (items == null || !items.isArray() || items.isEmpty() || items.size() > MAX_ITEMS) {
            throw ApiProblem.invalid("每个批次须有 1 至 1000 条记录");
        }

        var rows = new TreeMap<Integer, String>();
        var normalized = new TreeMap<Integer, JsonNode>();
        for (JsonNode item : items) {
            JsonNode lineNo = item.path("line_no");
            if (!item.isObject() || !lineNo.isIntegralNumber() || !lineNo.canConvertToInt()
                    || lineNo.intValue() < 1) {
                throw ApiProblem.invalid("line_no 必须为正整数");
            }
            if (rows.putIfAbsent(lineNo.intValue(), stringify(item)) != null) {
                throw ApiProblem.invalid("批次内的 line_no 不可重复");
            }
            normalized.put(lineNo.intValue(), canonical(item));
        }
        String digest = digest(stringify(normalized));
        String resultUrl = "/api/v1/ingest/requests/" + UriUtils.encodePathSegment(requestNo, StandardCharsets.UTF_8);
        return transactions.execute(status -> {
            var existing = db.query("SELECT owner, content_hash, finished_at FROM ingest_batch WHERE request_no = ?",
                    (rs, n) -> new BatchState(Actor.valueOf(rs.getString(1)), rs.getString(2),
                            rs.getObject(3, OffsetDateTime.class)), requestNo);
            if (!existing.isEmpty()) {
                var prior = existing.get(0);
                if (prior.owner() != actor || !prior.hash().equals(digest)) {
                    throw new ApiProblem(HttpStatus.CONFLICT, "REQUEST_CONFLICT", "该请求编号已被占用");
                }
                return new Acceptance(requestNo, prior.finishedAt() == null ? "已受理" : "已完成",
                        rows.size(), resultUrl, true);
            }
            db.update("""
                    INSERT INTO ingest_batch(request_no, owner, content_hash, received_at, total_count,dictionary_version)
                    VALUES (?, ?, ?, ?, ?, ?)
                    """, requestNo, actor.name(), digest, now(), rows.size(),settings.currentVersion());
            db.batchUpdate("INSERT INTO ingest_item(request_no, line_no, input_json) VALUES (?, ?, ?)",
                    rows.entrySet().stream().map(row -> new Object[]{requestNo, row.getKey(), row.getValue()}).toList());
            return new Acceptance(requestNo, "已受理", rows.size(), resultUrl, false);
        });
    }

    @Scheduled(
            fixedDelayString = "${mshd.ingest-delay-ms:400}",
            initialDelayString = "${mshd.ingest-initial-delay-ms:400}"
    )
    public void processNextBatch() {
        synchronized (batchWorkerLock) {
            var batches = db.query("""
                    SELECT request_no, received_at, dictionary_version FROM ingest_batch WHERE finished_at IS NULL
                    ORDER BY received_at, request_no LIMIT 1
                    """, (rs, n) -> new Pending(rs.getString(1), rs.getObject(2, OffsetDateTime.class), rs.getLong(3)));
            if (batches.isEmpty()) return;
            Pending batch = batches.get(0);
            var items = db.query("""
                    SELECT input_json FROM ingest_item WHERE request_no = ? AND outcome_json IS NULL ORDER BY line_no
                    """, (rs, n) -> readJson(rs.getString(1)), batch.requestNo());
            for (JsonNode item : items) {
                try {
                    transactions.executeWithoutResult(status -> saveOutcome(batch.requestNo(),
                            process(item, batch.receivedAt(), batch.dictionaryVersion(), null, null)));
                } catch (RuntimeException e) {
                    int line = item.path("line_no").asInt();
                    LOG.warn("Batch {} row {} was isolated after a processing error", batch.requestNo(), line, e);
                    saveOutcome(batch.requestNo(), Outcome.failed(line, originalCode(item.path("business_code")),
                            TextCodec.error("SYSTEM", "单条处理失败，可更正后以新批次重试")));
                }
            }
            db.update("UPDATE ingest_batch SET finished_at = ? WHERE request_no = ?", now(), batch.requestNo());
        }
    }

    private void saveOutcome(String requestNo, Outcome outcome) {
        db.update("UPDATE ingest_item SET outcome_json = ? WHERE request_no = ? AND line_no = ?",
                stringify(outcome), requestNo, outcome.lineNo());
    }

    BatchResult result(BatchCaller caller, String requestNo) {
        BatchResult res = result(caller.actor(), requestNo);
        Access access = caller.access();
        if (access != null && (access.region() != null || access.event() != null)) {
            var inputs = db.queryForList("SELECT input_json FROM ingest_item WHERE request_no = ?", String.class, requestNo);
            for (String rawInput : inputs) {
                JsonNode code = readJson(rawInput).path("business_code");
                if (code.isTextual() && code.asText().matches("[0-9]{36}")) {
                    access.check(code.asText());
                }
            }
        }
        return res;
    }

    BatchResult result(Actor actor, String requestNo) {
        var batches = db.query("SELECT owner, received_at, finished_at, total_count FROM ingest_batch WHERE request_no = ?",
                (rs, n) -> new BatchTiming(Actor.valueOf(rs.getString(1)), rs.getObject(2, OffsetDateTime.class),
                        rs.getObject(3, OffsetDateTime.class), rs.getInt(4)), requestNo);
        if (batches.isEmpty() || (actor == Actor.PROVIDER && batches.get(0).owner() != actor)) {
            throw new ApiProblem(HttpStatus.NOT_FOUND, "NOT_FOUND", "未找到灾情接入批次");
        }
        BatchTiming timing = batches.get(0);
        if (timing.finishedAt() == null) {
            return new BatchResult(requestNo, "已受理", timing.total(), 0, 0, 0,
                    timing.receivedAt(), null, List.of());
        }
        var items = db.query("SELECT outcome_json FROM ingest_item WHERE request_no = ? ORDER BY line_no",
                (rs, n) -> readJson(rs.getString(1)), requestNo);
        int failed = (int) items.stream().filter(item -> "失败".equals(item.path("result").asText())).count();
        int review = (int) items.stream().filter(item -> REVIEW.equals(item.path("result").asText())).count();
        return new BatchResult(requestNo, "已完成", timing.total(), timing.total() - failed, failed, review,
                timing.receivedAt(), timing.finishedAt(), items);
    }

    List<Map<String, Object>> listBatches(Access access, int limit) {
        int clamped = Math.max(1, Math.min(limit, 100));
        var rows = db.query("""
                SELECT request_no, owner, received_at, finished_at, total_count, dictionary_version
                FROM ingest_batch ORDER BY received_at DESC, request_no DESC LIMIT ?
                """, (rs, n) -> {
            Map<String, Object> m = new java.util.LinkedHashMap<>();
            m.put("request_no", rs.getString(1));
            m.put("owner", rs.getString(2));
            m.put("received_at", rs.getObject(3, OffsetDateTime.class));
            m.put("finished_at", rs.getObject(4, OffsetDateTime.class));
            m.put("total_count", rs.getInt(5));
            m.put("dictionary_version", rs.getLong(6));
            return m;
        }, clamped);
        var scoped = access.region() != null || access.event() != null;
        var out = new ArrayList<Map<String, Object>>();
        for (var row : rows) {
            String reqNo = (String) row.get("request_no");
            if (scoped) {
                var inputs = db.queryForList("SELECT input_json FROM ingest_item WHERE request_no = ?", String.class, reqNo);
                boolean allowed = true;
                for (String raw : inputs) {
                    JsonNode code = readJson(raw).path("business_code");
                    if (code.isTextual() && code.asText().matches("[0-9]{36}") && !access.permits(code.asText())) {
                        allowed = false;
                        break;
                    }
                }
                if (!allowed) continue;
            }
            OffsetDateTime finished = (OffsetDateTime) row.get("finished_at");
            int total = (Integer) row.get("total_count");
            if (finished == null) {
                row.put("status", "已受理");
                row.put("success_count", 0);
                row.put("failed_count", 0);
                row.put("review_count", 0);
            } else {
                var outcomes = db.query("SELECT outcome_json FROM ingest_item WHERE request_no = ?",
                        (rs, n) -> readJson(rs.getString(1)), reqNo);
                int failed = (int) outcomes.stream().filter(i -> "失败".equals(i.path("result").asText())).count();
                int review = (int) outcomes.stream().filter(i -> REVIEW.equals(i.path("result").asText())).count();
                row.put("status", failed == 0 ? "已完成" : (failed == total ? "全部失败" : "部分成功"));
                row.put("success_count", total - failed);
                row.put("failed_count", failed);
                row.put("review_count", review);
            }
            out.add(row);
        }
        return out;
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public RecordPage records(Map<String, String> params, Access access) {
        int page = positiveInt(params.getOrDefault("page", "1"), "page", Integer.MAX_VALUE);
        int size = positiveInt(params.getOrDefault("size", "20"), "size", 100);
        QuerySpec query = buildQuery(params, access);
        Long total = db.queryForObject("SELECT COUNT(*)" + query.fromWhere(), Long.class, query.args().toArray());
        var bindings = new ArrayList<>(query.args());
        bindings.add(size);
        bindings.add((long) (page - 1) * size);
        var records = db.query("SELECT v.payload, r.archived_at" + query.fromWhere()
                        + " ORDER BY v.effective_at DESC, r.record_id DESC LIMIT ? OFFSET ?",
                (rs, n) -> withArchive(rs.getString(1), rs.getObject(2, OffsetDateTime.class)), bindings.toArray());
        return new RecordPage(total, page, size, records);
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public List<JsonNode> findAllForAnalysis(Map<String, String> params, Access access, int limit) {
        QuerySpec query = buildQuery(params, access);
        var bindings = new ArrayList<>(query.args());
        bindings.add(limit + 1);
        var records = db.query("SELECT v.payload, r.archived_at" + query.fromWhere()
                        + " ORDER BY v.effective_at DESC, r.record_id DESC LIMIT ?",
                (rs, n) -> withArchive(rs.getString(1), rs.getObject(2, OffsetDateTime.class)), bindings.toArray());
        if (records.size() > limit) {
            throw ApiProblem.invalid("匹配记录超过 " + limit + " 条，请缩小筛选范围");
        }
        return records;
    }

    private QuerySpec buildQuery(Map<String, String> params, Access access) {
        OffsetDateTime searchTime = now();
        var args = new ArrayList<>();
        var where = new StringBuilder(" WHERE 1=1");
        scope(access, where, args);
        var mode = params.getOrDefault("mode", "live");
        if (mode.equals("live")) {
            int liveDays = settings.liveDays();
            int days = switch (params.getOrDefault("recent", "")) {
                case "" -> liveDays;
                case "24h" -> Math.min(1, liveDays);
                case "7d" -> Math.min(7, liveDays);
                case "30d" -> Math.min(30, liveDays);
                default -> throw ApiProblem.invalid("recent 只支持 24h、7d 和 30d");
            };
            where.append(" AND r.archived_at IS NULL AND v.effective_at BETWEEN ? AND ?");
            args.add(searchTime.minusDays(days));
            args.add(searchTime);
        } else if (mode.equals("archive")) {
            where.append(" AND r.archived_at IS NOT NULL");
        } else if (!mode.equals("all")) {
            throw ApiProblem.invalid("mode 只支持 live、archive 和 all");
        }

        String region = params.get("region_prefix");
        if (region != null && !region.isBlank()) {
            if (!region.matches("(?:[0-9]{2}|[0-9]{4}|[0-9]{6}|[0-9]{9}|[0-9]{12})")) {
                throw ApiProblem.invalid("地区编码前缀须为 2、4、6、9 或 12 位数字");
            }
            where.append(" AND r.business_code LIKE ?");
            args.add(region + "%");
        }
        filter(params, "source_code", "[0-9]{3}", "SUBSTRING(r.business_code, 27, 3)", where, args);
        filter(params, "carrier_code", "[0-9]", "SUBSTRING(r.business_code, 30, 1)", where, args);
        filter(params, "major_code", "[1-5]", "SUBSTRING(r.business_code, 31, 1)", where, args);
        filter(params, "disaster_type_code", "[0-9]{3}", "SUBSTRING(r.business_code, 31, 3)", where, args);
        filter(params, "indicator_code", "[0-9]{3}", "SUBSTRING(r.business_code, 34, 3)", where, args);
        filter(params, "quality_status", "有效|待校核", "v.quality_status", where, args);
        filter(params, "event_id", "[0-9]{26}", "SUBSTRING(r.business_code,1,26)", where, args);
        filterTime(params, "effective_from", ">=", where, args);
        filterTime(params, "effective_to", "<=", where, args);
        String from = " FROM disaster_record r JOIN record_version v ON v.version_id = r.current_version_id";
        return new QuerySpec(from + where, args);
    }

    private record QuerySpec(String fromWhere, List<Object> args) {}

    private JsonNode withArchive(String payload, OffsetDateTime archivedAt) {
        var record = (ObjectNode) readJson(payload);
        record.put("archived",archivedAt != null);
        return record;
    }

    static void scope(Access access,StringBuilder where,List<Object> args) {
        if (access.region()!=null) { where.append(" AND r.business_code LIKE ?"); args.add(access.region()+"%"); }
        if (access.event()!=null) { where.append(" AND r.business_code LIKE ?"); args.add(access.event()+"%"); }
    }

    private static void filterTime(Map<String,String> params,String key,String op,StringBuilder sql,List<Object> args) {
        try {
            var bound = parseTime(params.get(key));
            if (bound != null) { sql.append(" AND v.effective_at ").append(op).append(" ?"); args.add(bound); }
        } catch (java.time.DateTimeException e) {
            throw ApiProblem.invalid(key+" 时间格式无效");
        }
    }

    Outcome process(JsonNode item, OffsetDateTime receivedAt,long dictionaryVersion, MediaUpload.Asset media, ObjectNode provenance) {
        int lineNo = item.path("line_no").asInt();
        JsonNode raw = item.path("business_code");
        String businessCode = originalCode(raw);
        if (!raw.isTextual() && !raw.isMissingNode() && !raw.isNull()) {
            return Outcome.failed(lineNo, businessCode, TextCodec.error("FORMAT", "业务编码必须按文本输入"));
        }
        var verdict = codec.check(businessCode, text(item, "indicator_value"), text(item, "unit"),
                text(item, "description"), receivedAt,dictionaryVersion, media==null?null:media.carrier());
        if (verdict.decoded() == null) {
            return new Outcome(lineNo, businessCode, "失败", null, null, verdict.errors());
        }
        OffsetDateTime observed;
        OffsetDateTime reported;
        try {
            observed = parseTime(text(item, "observed_at"));
            reported = parseTime(text(item, "reported_at"));
        } catch (java.time.DateTimeException e) {
            return Outcome.failed(lineNo, businessCode, TextCodec.error("EFFECTIVE_TIME", "观测或上报时间格式无效"));
        }
        OffsetDateTime effective = observed != null ? observed : reported != null ? reported : receivedAt;
        String basis = observed != null ? "观测" : reported != null ? "上报" : "接收";
        var errors = new ArrayList<>(verdict.errors());
        if (effective.isAfter(receivedAt.plusMinutes(5))) {
            errors.add(TextCodec.error("EFFECTIVE_TIME", "时效时间超前超过 5 分钟"));
        }
        String quality = errors.isEmpty() ? VALID : REVIEW;
        ObjectNode payload = json.valueToTree(verdict.decoded());
        payload.put("dictionary_version",dictionaryVersion);
        payload.put("event_id",businessCode.substring(0,26));
        JsonNode lat=item.path("latitude"), lon=item.path("longitude");
        if (!lat.isMissingNode() || !lon.isMissingNode()) {
            String source=text(item,"coordinate_source");
            if (!lat.isNumber()||!lon.isNumber()||!Double.isFinite(lat.asDouble())||!Double.isFinite(lon.asDouble())
                    ||Math.abs(lat.asDouble())>90||Math.abs(lon.asDouble())>180||source==null||source.isBlank()||source.length()>120) {
                return Outcome.failed(lineNo,businessCode,TextCodec.error("COORDINATES","需提供有效经纬度和坐标来源"));
            }
            payload.set("latitude",lat);
            payload.set("longitude",lon);
            payload.put("coordinate_source",source);
        }
        if (provenance != null) payload.set("correction",provenance);
        if (media != null) {
            payload.put("media_name",media.name());
            payload.put("media_type",media.mime());
        }
        return saveVersion(lineNo, businessCode,payload,effective,basis,quality,errors,media);
    }

    private Outcome saveVersion(int lineNo, String code, ObjectNode payload, OffsetDateTime effective,
                                String basis, String quality, List<TextCodec.FieldError> errors, MediaUpload.Asset media) {
        OffsetDateTime effectiveMillis = effective.truncatedTo(ChronoUnit.MILLIS);
        var logical = resolveOrCreateRecord(code);
        int number = logical.lastVersion() + 1;
        payload.put("record_id", logical.id());
        payload.put("version_no", number);
        payload.put("quality_status", quality);
        payload.put("effective_at", effectiveMillis.toString());
        payload.put("effective_time_basis", basis);
        long versionId=insertId(
                "INSERT INTO record_version(record_id, version_no, effective_at, quality_status, payload) VALUES (?, ?, ?, ?, ?)",
                logical.id(), number, effectiveMillis, quality, stringify(payload));
        db.update("""
                UPDATE disaster_record SET last_version_no = ?, current_version_id = (
                    SELECT version_id FROM record_version WHERE record_id = ?
                    ORDER BY CASE WHEN quality_status = '有效' THEN 0 ELSE 1 END, effective_at DESC, version_no DESC
                    LIMIT 1
                ) WHERE record_id = ?
                """, number, logical.id(), logical.id());
        if (media != null) db.update("INSERT INTO media_asset(version_id,file_name,mime_type,content) VALUES (?,?,?,?)",
                versionId,media.name(),media.mime(),media.data());
        return new Outcome(lineNo, code, errors.isEmpty() ? "成功" : REVIEW, logical.id(), number, errors);
    }

    private LogicalId resolveOrCreateRecord(String code) {
        var existing = db.queryForList("SELECT record_id FROM disaster_record WHERE business_code = ?", Long.class, code);
        if (!existing.isEmpty()) {
            var locked = db.query("SELECT record_id, last_version_no FROM disaster_record WHERE business_code = ? FOR UPDATE",
                    (rs, n) -> new LogicalId(rs.getLong(1), rs.getInt(2)), code);
            if (!locked.isEmpty()) {
                return locked.get(0);
            }
        }
        db.update("""
                INSERT INTO disaster_record(business_code) VALUES (?)
                ON DUPLICATE KEY UPDATE record_id = record_id
                """, code);
        return db.query("SELECT record_id, last_version_no FROM disaster_record WHERE business_code = ? FOR UPDATE",
                (rs, n) -> new LogicalId(rs.getLong(1), rs.getInt(2)), code).get(0);
    }

    private long insertId(String statement, Object... args) {
        var key = new GeneratedKeyHolder();
        db.update(conn -> {
            var sql = conn.prepareStatement(statement, Statement.RETURN_GENERATED_KEYS);
            for (int i = 0; i < args.length; i++) sql.setObject(i + 1, args[i]);
            return sql;
        }, key);
        return java.util.Objects.requireNonNull(key.getKey()).longValue();
    }

    private static void filter(Map<String, String> params, String name, String allowed, String column,
                               StringBuilder where, List<Object> args) {
        String val = params.get(name);
        if (val == null || val.isBlank()) return;
        List<String> values = List.of(val.split(",", -1));
        if (values.size() > 30 || values.stream().anyMatch(value -> !value.matches(allowed))) {
            throw ApiProblem.invalid(name + " 筛选值无效");
        }
        where.append(" AND ").append(column).append(" IN (")
                .append(String.join(",", java.util.Collections.nCopies(values.size(), "?"))).append(')');
        args.addAll(values);
    }

    private static int positiveInt(String value, String name, int maximum) {
        try {
            int result = Integer.parseInt(value);
            if (result > 0 && result <= maximum) return result;
        } catch (NumberFormatException ignored) {
            // The same parameter error applies to non-integers and out-of-range values.
        }
        throw ApiProblem.invalid(name + " 必须为 1 至 " + maximum + " 的整数");
    }

    private static String text(JsonNode item, String field) {
        JsonNode node = item.path(field);
        return node.isNull() || node.isMissingNode() ? null : node.asText();
    }

    private static String originalCode(JsonNode raw) {
        if (raw.isMissingNode() || raw.isNull()) return null;
        if (raw.hasNonNull("original_display")) return raw.path("original_display").asText();
        return raw.isValueNode() ? raw.asText() : raw.toString();
    }

    private static OffsetDateTime parseTime(String value) {
        if (value == null || value.isBlank()) return null;
        var normalized = value.strip().replace(' ', 'T');
        try {
            return OffsetDateTime.parse(normalized, DateTimeFormatter.ISO_OFFSET_DATE_TIME);
        } catch (java.time.format.DateTimeParseException e) {
            return LocalDateTime.parse(normalized).atZone(TextCodec.BUSINESS_ZONE).toOffsetDateTime();
        }
    }

    private JsonNode canonical(JsonNode node) {
        if (node.isObject()) {
            Map<String, JsonNode> fields = new TreeMap<>();
            Iterator<Map.Entry<String, JsonNode>> iter = node.fields();
            iter.forEachRemaining(field -> fields.put(field.getKey(),
                    "business_code".equals(field.getKey()) ? field.getValue() : canonical(field.getValue())));
            ObjectNode ordered = json.createObjectNode();
            fields.forEach(ordered::set);
            return ordered;
        }
        if (node.isArray()) {
            ArrayNode list = json.createArrayNode();
            node.forEach(child -> list.add(canonical(child)));
            return list;
        }
        return node.isTextual() ? json.getNodeFactory().textNode(node.textValue().strip()) : node;
    }

    private String stringify(Object value) {
        try {
            return json.writeValueAsString(value);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("无法编码灾情数据", e);
        }
    }

    private JsonNode readJson(String value) {
        try {
            return json.readTree(value);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("无法读取灾情数据", e);
        }
    }

    private static String digest(String value) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException("缺少 SHA-256", e);
        }
    }

    private static OffsetDateTime now() {
        return OffsetDateTime.now(TextCodec.BUSINESS_ZONE).truncatedTo(ChronoUnit.MILLIS);
    }

    record Acceptance(String requestNo, String status, int totalCount, String resultUrl, boolean replay) {}
    record BatchResult(String requestNo, String status, int totalCount, int successCount, int failedCount,
                       int reviewCount, OffsetDateTime receivedAt, OffsetDateTime finishedAt, List<JsonNode> items) {}
    record RecordPage(long total, int page, int size, List<JsonNode> records) {}
    private record BatchState(Actor owner, String hash, OffsetDateTime finishedAt) {}
    private record BatchTiming(Actor owner, OffsetDateTime receivedAt, OffsetDateTime finishedAt, int total) {}
    private record Pending(String requestNo, OffsetDateTime receivedAt,long dictionaryVersion) {}
    private record LogicalId(long id, int lastVersion) {}
    record Outcome(int lineNo, String businessCode, String result, Long recordId, Integer versionNo,
                           List<TextCodec.FieldError> errors) {
        static Outcome failed(int lineNo, String code, TextCodec.FieldError error) {
            return new Outcome(lineNo, code, "失败", null, null, List.of(error));
        }
    }
}
