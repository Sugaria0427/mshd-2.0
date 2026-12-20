package cn.edu.bupt.mshd;

import cn.edu.bupt.mshd.CourseAuth.Access;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import org.apache.poi.ss.usermodel.Cell;
import org.apache.poi.ss.usermodel.CellStyle;
import org.apache.poi.ss.usermodel.Font;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

@Service
class RecordWorkflow {
    private static final int MAX_TRACE_IDS = 50;

    private final JdbcTemplate db;
    private final IngestService ingest;
    private final DeliverySettings settings;
    private final ObjectMapper json;

    RecordWorkflow(JdbcTemplate db, IngestService ingest, DeliverySettings settings, ObjectMapper json) {
        this.db = db;
        this.ingest = ingest;
        this.settings = settings;
        this.json = json;
    }

    JsonNode detail(Access access, long id) {
        return current(access, id, false).data();
    }

    List<JsonNode> versions(Access access, long id) {
        current(access, id, false);
        return db.query("SELECT payload FROM record_version WHERE record_id=? ORDER BY version_no DESC",
                (r, n) -> settings.document(r.getString(1)), id);
    }

    List<JsonNode> exceptions(Access access) {
        var entries = db.query("""
                SELECT i.request_no,i.line_no,i.input_json,i.outcome_json,b.received_at,b.owner
                FROM ingest_item i JOIN ingest_batch b ON b.request_no=i.request_no
                LEFT JOIN ingest_correction c ON c.request_no=i.request_no AND c.line_no=i.line_no
                WHERE i.outcome_json IS NOT NULL AND c.version_id IS NULL ORDER BY b.received_at DESC,i.line_no
                """, (r, n) -> {
            var dt = r.getObject(5, OffsetDateTime.class);
            var entry = json.createObjectNode().put("request_no", r.getString(1)).put("line_no", r.getInt(2))
                    .put("received_at", dt == null ? null : dt.toString()).put("origin", r.getString(6));
            entry.set("outcome", settings.document(r.getString(4)));
            entry.set("original", settings.document(r.getString(3)));
            return entry;
        });
        return entries.stream().filter(e -> !"成功".equals(e.path("outcome").path("result").asText()))
                .filter(e -> access.permits(e.path("original").path("business_code").asText()))
                .limit(100).map(x -> (JsonNode) x).toList();
    }

    @Transactional
    public IngestService.Outcome correct(Access access, long id, JsonNode body) {
        var prior = current(access, id, true);
        if (!body.path("base_version").isIntegralNumber()
                || body.path("base_version").asInt() != prior.data().path("version_no").asInt()) {
            throw conflict("基准版本已变化，请重新读取详情");
        }
        String reason = DeliverySettings.required(body, "reason", 200);
        String code = prior.data().path("business_code").asText();
        ObjectNode item = json.createObjectNode().put("line_no", 1).put("business_code", code)
                .put("indicator_value", DeliverySettings.required(body, "indicator_value", 250));
        item.set("unit", body.path("unit").isMissingNode() ? prior.data().path("unit") : body.path("unit"));
        var priorDate = prior.data().path("effective_at").asText();
        var priorBasis = prior.data().path("effective_time_basis").asText("观测");
        if (!priorDate.isBlank()) {
            if ("上报".equals(priorBasis)) {
                item.put("reported_at", priorDate);
            } else {
                item.put("observed_at", priorDate);
            }
        }
        boolean hasNewCoord = body.has("longitude") || body.has("latitude") || body.has("coordinate_source");
        for (String field : List.of("longitude", "latitude", "coordinate_source")) {
            if (hasNewCoord) {
                if (body.hasNonNull(field)) item.set(field, body.path(field));
            } else if (prior.data().hasNonNull(field)) {
                item.set(field, prior.data().path(field));
            }
        }
        MediaUpload.Asset media = prior.data().hasNonNull("media_name")
                ? readAsset(id, prior.data().path("version_no").asInt()) : null;
        var trace = json.createObjectNode().put("operator", access.user()).put("reason", reason)
                .put("at", DeliverySettings.now().toString()).put("previous_version", body.path("base_version").asInt());
        trace.set("previous_value", prior.data().path("indicator_value"));
        trace.set("previous_unit", prior.data().path("unit"));
        return verifyCorrection(access, item, media, trace, "RECORD_CORRECT", Long.toString(id));
    }

    @Transactional
    public IngestService.Outcome repair(Access access, String requestNo, int line, JsonNode body) {
        var entries = db.query("SELECT input_json,outcome_json FROM ingest_item WHERE request_no=? AND line_no=? FOR UPDATE",
                (r, n) -> new String[]{r.getString(1), r.getString(2)}, requestNo, line);
        if (entries.isEmpty() || entries.get(0)[1] == null) throw notFound("异常行不存在或尚未处理");
        if (db.queryForObject("SELECT COUNT(*) FROM ingest_correction WHERE request_no=? AND line_no=?",
                Integer.class, requestNo, line) > 0) throw conflict("该行已补正");
        var old = settings.document(entries.get(0)[0]);
        access.check(old.path("business_code").asText());
        if ("成功".equals(settings.document(entries.get(0)[1]).path("result").asText())) {
            throw ApiProblem.invalid("合法行请从记录详情纠错");
        }
        String code = DeliverySettings.required(body, "business_code", 36);
        access.check(code);
        ObjectNode item = json.createObjectNode().put("line_no", line).put("business_code", code);
        for (String name : List.of("description", "indicator_value", "unit", "observed_at", "reported_at",
                "latitude", "longitude", "coordinate_source")) {
            var val = body.has(name) ? body.path(name) : old.path(name);
            if (!val.isMissingNode()) item.set(name, val);
        }
        var trace = json.createObjectNode().put("operator", access.user()).put("request_no", requestNo)
                .put("original_line", line).put("reason", DeliverySettings.required(body, "reason", 200));
        trace.set("previous_input", old);
        var outcome = verifyCorrection(access, item, null, trace, "INGEST_REPAIR", requestNo + "/" + line);
        db.update("""
                INSERT INTO ingest_correction(request_no,line_no,version_id)
                SELECT ?,?,version_id FROM record_version WHERE record_id=? AND version_no=?
                """, requestNo, line, outcome.recordId(), outcome.versionNo());
        return outcome;
    }

    private IngestService.Outcome verifyCorrection(Access access, ObjectNode item, MediaUpload.Asset media,
                                                   ObjectNode trace, String action, String subject) {
        var outcome = ingest.process(item, DeliverySettings.now(), settings.currentVersion(), media, trace);
        if (!"成功".equals(outcome.result())) {
            String note = outcome.errors().stream().map(TextCodec.FieldError::reason)
                    .collect(java.util.stream.Collectors.joining("，"));
            throw ApiProblem.invalid("校验未通过，原记录已保留。" + note);
        }
        String reqNo = trace.hasNonNull("request_no") ? trace.path("request_no").asText() : null;
        settings.event(access.user(), action, subject, reqNo, "SUCCESS", trace);
        return outcome;
    }

    @Transactional
    public IngestService.Outcome upload(Access access, ObjectNode item, MediaUpload.Asset media) {
        access.check(item.path("business_code").asText());
        var outcome = ingest.process(item, DeliverySettings.now(), settings.currentVersion(), media, null);
        if (outcome.recordId() == null) {
            throw ApiProblem.invalid(outcome.errors().stream().map(TextCodec.FieldError::reason)
                    .collect(java.util.stream.Collectors.joining("，")));
        }
        settings.event(access.user(), "MEDIA_UPLOAD", Long.toString(outcome.recordId()), null, "SUCCESS",
                Map.of("name", media.name(), "mime", media.mime(), "result", outcome.result()));
        return outcome;
    }

    MediaUpload.Asset media(Access access, long recordId, int version) {
        current(access, recordId, false);
        return readAsset(recordId, version);
    }

    private MediaUpload.Asset readAsset(long recordId, int version) {
        return db.query("""
                SELECT m.file_name,m.mime_type,m.content
                FROM media_asset m JOIN record_version v ON v.version_id=m.version_id
                JOIN disaster_record r ON r.record_id=v.record_id WHERE r.record_id=? AND v.version_no=?
                """, (r, n) -> new MediaUpload.Asset(r.getString(1), r.getString(2),
                MediaUpload.carrier(r.getString(2)), r.getBytes(3)), recordId, version)
                .stream().findFirst().orElseThrow(() -> notFound("该版本没有可读媒体"));
    }

    @Scheduled(
            fixedDelayString = "${mshd.archive-delay-ms:60000}",
            initialDelayString = "${mshd.archive-initial-delay-ms:60000}"
    )
    @Transactional
    public void scheduleArchive() {
        archive("scheduler");
    }

    @Transactional
    public int archive(String actor) {
        var cutoff = DeliverySettings.now().minusDays(settings.liveDays());
        var at = DeliverySettings.now();
        int marked = db.update("""
                UPDATE disaster_record r SET archived_at=? WHERE r.archived_at IS NULL
                AND (r.restored_version_id IS NULL OR r.restored_version_id<>r.current_version_id)
                AND EXISTS(SELECT 1 FROM record_version v WHERE v.version_id=r.current_version_id AND v.effective_at<?)
                """, at, cutoff);
        int live = db.update("""
                UPDATE disaster_record r SET archived_at=NULL WHERE r.archived_at IS NOT NULL
                AND EXISTS(SELECT 1 FROM record_version v WHERE v.version_id=r.current_version_id AND v.effective_at>=?)
                """, cutoff);
        if (marked > 0 || live > 0) {
            settings.event(actor, "ARCHIVE", "window", null, "SUCCESS",
                    Map.of("archived", marked, "reactivated", live));
        }
        return marked;
    }

    @Transactional
    public void restore(Access access, long id) {
        var item = current(access, id, true);
        if (!item.data().path("archived").asBoolean()) throw conflict("该记录当前未归档");
        db.update("UPDATE disaster_record SET restored_version_id=current_version_id,archived_at=NULL WHERE record_id=?", id);
        settings.event(access.user(), "ARCHIVE_RESTORE", Long.toString(id), null, "SUCCESS",
                Map.of("effective_at", item.data().path("effective_at").asText()));
    }

    private Current current(Access access, long id, boolean lock) {
        var row = db.query("""
                SELECT v.payload,r.archived_at,r.business_code FROM disaster_record r
                JOIN record_version v ON v.version_id=r.current_version_id WHERE r.record_id=?
                """ + (lock ? " FOR UPDATE" : ""), (r, n) -> {
            var value = (ObjectNode) settings.document(r.getString(1));
            value.put("archived", r.getObject(2) != null);
            return new Current(value, r.getString(3));
        }, id).stream().findFirst().orElseThrow(() -> notFound("记录不存在"));
        access.check(row.code());
        return row;
    }

    List<JsonNode> collect(Access access, Map<String, String> filter, int limit) {
        return ingest.findAllForAnalysis(filter, access, limit);
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public Map<String, Object> overview(Access access, String mode) {
        String safeMode = (mode == null || mode.isBlank()) ? "all" : mode.strip();
        var records = collect(access, Map.of("mode", safeMode), 100_000);

        int validCount = 0;
        int reviewCount = 0;
        int archivedCount = 0;
        int mappedCount = 0;
        Set<String> provinces = new java.util.HashSet<>();
        Map<String, Integer> majorCounts = new LinkedHashMap<>();
        Map<String, String> majorNames = new LinkedHashMap<>();
        Map<String, Integer> sourceCounts = new LinkedHashMap<>();
        Map<String, String> sourceNames = new LinkedHashMap<>();
        TreeMap<String, int[]> dayCounts = new TreeMap<>();

        for (var r : records) {
            boolean isValid = "有效".equals(r.path("quality_status").asText());
            if (isValid) validCount++;
            else reviewCount++;
            if (r.path("archived").asBoolean()) archivedCount++;
            if (r.hasNonNull("latitude") && r.hasNonNull("longitude")) mappedCount++;

            String reg = r.path("region_code").asText("");
            if (reg.length() >= 2) provinces.add(reg.substring(0, 2));

            String src = r.path("source_code").asText("");
            if (!src.isEmpty()) {
                sourceCounts.merge(src, 1, Integer::sum);
                sourceNames.putIfAbsent(src, r.path("source_name").asText("来源 " + src));
            }

            if (isValid) {
                String typeCode = r.path("disaster_type_code").asText("");
                String major = typeCode.isEmpty() ? "?" : typeCode.substring(0, 1);
                majorCounts.merge(major, 1, Integer::sum);
                majorNames.putIfAbsent(major, r.path("major_name").asText("类别 " + major));
            }

            String eff = r.path("effective_at").asText(r.path("quake_time").asText(""));
            if (eff.length() >= 10) {
                String day = eff.substring(0, 10);
                int[] bucket = dayCounts.computeIfAbsent(day, k -> new int[2]);
                if (isValid) bucket[0]++;
                else bucket[1]++;
            }
        }

        int exceptionCount = List.of("ADMIN", "MANAGER").contains(access.role()) ? exceptions(access).size() : 0;

        var byMajor = majorCounts.entrySet().stream()
                .sorted(Map.Entry.<String, Integer>comparingByValue().reversed())
                .map(e -> Map.<String, Object>of(
                        "major_code", e.getKey(),
                        "major_name", majorNames.getOrDefault(e.getKey(), e.getKey()),
                        "count", e.getValue()))
                .toList();

        var bySource = sourceCounts.entrySet().stream()
                .sorted(Map.Entry.<String, Integer>comparingByValue().reversed())
                .map(e -> Map.<String, Object>of(
                        "source_code", e.getKey(),
                        "source_name", sourceNames.getOrDefault(e.getKey(), e.getKey()),
                        "count", e.getValue()))
                .toList();

        var allDays = new ArrayList<>(dayCounts.entrySet());
        int start = Math.max(0, allDays.size() - 14);
        var byDay = allDays.subList(start, allDays.size()).stream()
                .map(e -> Map.<String, Object>of(
                        "day", e.getKey(),
                        "valid_count", e.getValue()[0],
                        "review_count", e.getValue()[1]))
                .toList();

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("mode", safeMode);
        out.put("total_count", records.size());
        out.put("valid_count", validCount);
        out.put("review_count", reviewCount);
        out.put("archived_count", archivedCount);
        out.put("mapped_count", mappedCount);
        out.put("unmapped_count", records.size() - mappedCount);
        out.put("exception_count", exceptionCount);
        out.put("province_count", provinces.size());
        out.put("source_count", sourceCounts.size());
        out.put("by_major", byMajor);
        out.put("by_source", bySource);
        out.put("by_day", byDay);
        out.put("latest_records", records.subList(0, Math.min(6, records.size())));
        out.put("as_of", DeliverySettings.now().toString());
        return out;
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public Map<String, Object> map(Access access, Map<String, String> filter) {
        var records = collect(access, filter, 100_000);
        var points = new ArrayList<Map<String, Object>>();
        var provStats = new LinkedHashMap<String, int[]>();

        for (var row : records) {
            String reg = row.path("region_code").asText("");
            boolean hasCoord = row.hasNonNull("latitude") && row.hasNonNull("longitude");
            if (reg.length() >= 2) {
                int[] counts = provStats.computeIfAbsent(reg.substring(0, 2), k -> new int[3]);
                counts[0]++;
                if ("有效".equals(row.path("quality_status").asText())) counts[1]++;
                if (hasCoord) counts[2]++;
            }
            if (!hasCoord) continue;
            points.add(Map.of("type", "Feature", "geometry", Map.of("type", "Point", "coordinates",
                    List.of(row.path("longitude").asDouble(), row.path("latitude").asDouble())),
                    "properties", Map.of("record_id", row.path("record_id").asLong(),
                            "region", row.path("region_name").asText(),
                            "source", row.path("coordinate_source").asText(),
                            "event_id", row.path("event_id").asText("未知"),
                            "updated_at", row.path("effective_at").asText())));
        }

        var provinceSummary = provStats.entrySet().stream()
                .sorted(Comparator.<Map.Entry<String, int[]>>comparingInt(e -> e.getValue()[0]).reversed())
                .map(e -> Map.<String, Object>of(
                        "code", e.getKey(),
                        "total", e.getValue()[0],
                        "valid", e.getValue()[1],
                        "mapped", e.getValue()[2],
                        "unmapped", e.getValue()[0] - e.getValue()[2]))
                .toList();

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("type", "FeatureCollection");
        out.put("features", points);
        out.put("matched_count", records.size());
        out.put("unmapped_count", records.size() - points.size());
        out.put("province_summary", provinceSummary);
        out.put("as_of", DeliverySettings.now().toString());
        return out;
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public Map<String, Object> statistics(Access access, Map<String, String> filter) {
        var params = new java.util.HashMap<>(filter);
        params.put("quality_status", "有效");
        params.putIfAbsent("mode", "live");
        String dimension = params.getOrDefault("group_by", "source");
        if (!List.of("event", "province", "city", "county", "source", "disaster_type").contains(dimension)) {
            throw ApiProblem.invalid("未知的统计维度");
        }

        var reviewParams = new java.util.HashMap<>(filter);
        reviewParams.put("quality_status", "待校核");
        reviewParams.putIfAbsent("mode", "live");
        int excludedReviewCount = collect(access, reviewParams, 5000).size();

        var validRows = collect(access, params, 5000);
        var buckets = new LinkedHashMap<Key, StatBucket>();
        var distributions = new LinkedHashMap<DistKey, DistBucket>();

        for (var row : validRows) {
            String unit = row.path("unit").asText("");
            String value = row.path("indicator_value").asText("");
            if (value.isEmpty() || value.length() > 120) continue;

            String region = row.path("region_code").asText("");
            String source = row.path("source_code").asText("");
            String type = row.path("disaster_type_code").asText("");
            String indicator = row.path("indicator_code").asText("");
            long recordId = row.path("record_id").asLong();
            String group = resolveGroup(dimension, row, region, source, type);

            if (unit.isEmpty()) {
                DistKey dk = new DistKey(group, source, type, indicator);
                distributions.computeIfAbsent(dk, ignored -> new DistBucket()).add(value, recordId);
                continue;
            }
            BigDecimal num;
            try {
                num = new BigDecimal(value);
            } catch (NumberFormatException e) {
                DistKey dk = new DistKey(group, source, type, indicator);
                distributions.computeIfAbsent(dk, ignored -> new DistBucket()).add(value, recordId);
                continue;
            }
            if (Math.abs((long) num.scale()) > 100 || num.precision() > 100) continue;
            if (List.of("平方公里", "平方千米").contains(unit)) {
                num = num.multiply(BigDecimal.valueOf(1_000_000));
                unit = "平方米";
            } else if (List.of("㎡", "m2").contains(unit)) {
                unit = "平方米";
            } else if (unit.equals("万元")) {
                num = num.multiply(BigDecimal.valueOf(10_000));
                unit = "元";
            } else if (unit.equals("亿元")) {
                num = num.multiply(BigDecimal.valueOf(100_000_000));
                unit = "元";
            } else if (List.of("公里", "km").contains(unit)) {
                unit = "千米";
            } else if (unit.equals("M")) {
                unit = "级";
            }
            Key key = new Key(group, source, type, indicator, unit);
            buckets.computeIfAbsent(key, ignored -> new StatBucket(isAdditive(type, indicator))).add(num, recordId);
        }

        var data = buckets.entrySet().stream().map(entry -> entry.getValue().toResponse(entry.getKey())).toList();
        var distData = distributions.entrySet().stream().map(entry -> entry.getValue().toResponse(entry.getKey())).toList();

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("data", data);
        out.put("distributions", distData);
        out.put("total_valid_records", validRows.size());
        out.put("excluded_review_count", excludedReviewCount);
        out.put("filter", params);
        out.put("as_of", DeliverySettings.now().toString());
        out.put("basis", "每个业务编码取当前有效版本（已排除 " + excludedReviewCount
                + " 条待校核记录），按来源分别统计；可加和指标按兼容单位换算求和（SUM），震级/烈度/震源深度等非可加指标输出极值与均值（MAX_AVG），受灾程度等枚举指标按分布统计（DISTRIBUTION）");
        return out;
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public String exportCsv(Access access, Map<String, String> filter) {
        var records = collect(access, filter, 5000);
        StringBuilder sb = new StringBuilder("\uFEFF");
        String[] headers = exportHeaders();
        for (int i = 0; i < headers.length; i++) {
            if (i > 0) sb.append(',');
            sb.append('"').append(headers[i]).append('"');
        }
        sb.append("\r\n");
        for (JsonNode r : records) {
            String[] cols = exportRow(r);
            for (int i = 0; i < cols.length; i++) {
                if (i > 0) sb.append(',');
                sb.append('"').append(cols[i].replace("\"", "\"\"")).append('"');
            }
            sb.append("\r\n");
        }
        return sb.toString();
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public byte[] exportXlsx(Access access, Map<String, String> filter) {
        var records = collect(access, filter, 5000);
        try (var book = new XSSFWorkbook(); var out = new ByteArrayOutputStream()) {
            Sheet sheet = book.createSheet("MSHD2.0灾情解码导出");
            CellStyle headerStyle = book.createCellStyle();
            Font bold = book.createFont();
            bold.setBold(true);
            headerStyle.setFont(bold);

            CellStyle textStyle = book.createCellStyle();
            textStyle.setDataFormat(book.createDataFormat().getFormat("@"));

            String[] headers = exportHeaders();
            Row headRow = sheet.createRow(0);
            for (int i = 0; i < headers.length; i++) {
                Cell cell = headRow.createCell(i);
                cell.setCellValue(headers[i]);
                cell.setCellStyle(headerStyle);
            }
            for (int r = 0; r < records.size(); r++) {
                Row row = sheet.createRow(r + 1);
                String[] cols = exportRow(records.get(r));
                for (int c = 0; c < cols.length; c++) {
                    Cell cell = row.createCell(c);
                    cell.setCellValue(cols[c]);
                    if (c == 0) {
                        cell.setCellStyle(textStyle);
                    }
                }
            }
            sheet.setColumnWidth(0, 40 * 256);
            sheet.setColumnWidth(1, 34 * 256);
            sheet.setColumnWidth(2, 22 * 256);
            sheet.setColumnWidth(3, 24 * 256);
            book.write(out);
            return out.toByteArray();
        } catch (IOException e) {
            throw new IllegalStateException("无法生成 Excel 导出文件", e);
        }
    }

    private static String[] exportHeaders() {
        return new String[]{
                "业务编码(id)", "地理位置(location)", "地震时间(date)", "数据来源(origin)",
                "载体类型(carrier)", "灾情大类", "灾情子类(category)", "灾情指标(label)",
                "指标值", "单位", "原始描述/媒体(description)", "状态", "版本", "时效时间", "经纬度坐标"
        };
    }

    private static String[] exportRow(JsonNode r) {
        String desc = r.path("original_description").asText("");
        if (desc.isEmpty()) {
            desc = r.path("media_name").asText("");
        }
        String coords = (r.hasNonNull("longitude") && r.hasNonNull("latitude"))
                ? r.path("longitude").asText() + "," + r.path("latitude").asText()
                : "";
        return new String[]{
                r.path("business_code").asText(""),
                r.path("region_name").asText(""),
                r.path("quake_time").asText(""),
                r.path("source_name").asText(""),
                r.path("carrier_name").asText(""),
                r.path("major_name").asText(""),
                r.path("subtype_name").asText(""),
                r.path("indicator_name").asText(""),
                r.path("indicator_value").asText(""),
                r.path("unit").asText(""),
                desc,
                r.path("quality_status").asText(""),
                "v" + r.path("version_no").asInt(1),
                r.path("effective_at").asText(""),
                coords
        };
    }

    private static String resolveGroup(String dimension, JsonNode row, String region, String source, String type) {
        return switch (dimension) {
            case "event" -> row.path("event_id").asText(row.path("business_code").asText().substring(0, 26));
            case "province" -> region.length() >= 2 ? region.substring(0, 2) : region;
            case "city" -> region.length() >= 4 ? region.substring(0, 4) : region;
            case "county" -> region.length() >= 6 ? region.substring(0, 6) : region;
            case "disaster_type" -> type;
            default -> source;
        };
    }

    static boolean isAdditive(String disasterTypeCode, String indicatorCode) {
        return !(disasterTypeCode.startsWith("1") && List.of("003", "004", "005").contains(indicatorCode));
    }

    private static BigDecimal normalizeDecimal(BigDecimal value) {
        BigDecimal stripped = value.stripTrailingZeros();
        return stripped.scale() < 0 ? stripped.setScale(0, RoundingMode.UNNECESSARY) : stripped;
    }

    private static final class StatBucket {
        private final boolean additive;
        private int count;
        private BigDecimal sum = BigDecimal.ZERO;
        private BigDecimal min;
        private BigDecimal max;
        private final List<Long> recordIds = new ArrayList<>();

        private StatBucket(boolean additive) {
            this.additive = additive;
        }

        private void add(BigDecimal num, long recordId) {
            count++;
            sum = sum.add(num);
            if (min == null || num.compareTo(min) < 0) min = num;
            if (max == null || num.compareTo(max) > 0) max = num;
            if (recordIds.size() < MAX_TRACE_IDS) recordIds.add(recordId);
        }

        private Map<String, Object> toResponse(Key key) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("group", key.group());
            row.put("source", key.source());
            row.put("disaster_type", key.type());
            row.put("indicator", key.indicator());
            row.put("unit", key.unit());
            row.put("record_count", count);
            row.put("record_ids", recordIds);
            if (additive) {
                row.put("aggregation", "SUM");
                row.put("value", normalizeDecimal(sum));
            } else {
                BigDecimal avg = sum.divide(BigDecimal.valueOf(count), 2, RoundingMode.HALF_UP);
                row.put("aggregation", "MAX_AVG");
                row.put("value", normalizeDecimal(max));
                row.put("max_value", normalizeDecimal(max));
                row.put("min_value", normalizeDecimal(min));
                row.put("avg_value", normalizeDecimal(avg));
            }
            return row;
        }
    }

    private static final class DistBucket {
        private int count;
        private final Map<String, Integer> counts = new LinkedHashMap<>();
        private final List<Long> recordIds = new ArrayList<>();

        private void add(String label, long recordId) {
            count++;
            counts.merge(label, 1, Integer::sum);
            if (recordIds.size() < MAX_TRACE_IDS) recordIds.add(recordId);
        }

        private Map<String, Object> toResponse(DistKey key) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("group", key.group());
            row.put("source", key.source());
            row.put("disaster_type", key.type());
            row.put("indicator", key.indicator());
            row.put("aggregation", "DISTRIBUTION");
            row.put("record_count", count);
            row.put("counts", counts);
            row.put("record_ids", recordIds);
            return row;
        }
    }

    static ApiProblem notFound(String detail) {
        return new ApiProblem(HttpStatus.NOT_FOUND, "NOT_FOUND", detail);
    }

    static ApiProblem conflict(String detail) {
        return new ApiProblem(HttpStatus.CONFLICT, "CONFLICT", detail);
    }

    private record Current(JsonNode data, String code) {}
    private record Key(String group, String source, String type, String indicator, String unit) {}
    private record DistKey(String group, String source, String type, String indicator) {}
}
