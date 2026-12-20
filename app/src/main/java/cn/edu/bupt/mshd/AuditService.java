package cn.edu.bupt.mshd;

import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

@Service
class AuditService {
    private static final Logger LOG = LoggerFactory.getLogger(AuditService.class);
    private static final List<String> ALLOWED_RESULTS = List.of("SUCCESS", "FAILED", "DENIED");

    private final JdbcTemplate db;
    private final DeliverySettings settings;

    AuditService(JdbcTemplate db, DeliverySettings settings) {
        this.db = db;
        this.settings = settings;
    }

    void record(String actor, String action, String subject, String requestNo, String result, Object detail) {
        try {
            settings.event(actor, action, subject, requestNo, result, detail);
        } catch (RuntimeException e) {
            LOG.error("Audit write failed for action={} subject={}", action, subject, e);
        }
    }

    void recordAccessDenied(String actor, String method, String path, String code, String reason) {
        String safeActor = (actor == null || actor.isBlank()) ? "anonymous" : actor;
        String safePath = path == null ? "/" : path.replaceAll("[\\r\\n]", "");
        String subject = (method == null ? "REQ" : method) + " " + safePath;
        record(safeActor, "ACCESS_DENIED", subject, null, "DENIED",
                Map.of("code", code == null ? "DENIED" : code, "reason", reason == null ? "access_denied" : reason));
    }

    Map<String, Object> query(Map<String, String> params) {
        int page = positiveInt(params.getOrDefault("page", "1"), "page", Integer.MAX_VALUE);
        int size = positiveInt(params.getOrDefault("size", "20"), "size", 100);
        WhereSpec spec = buildWhere(params);

        Long total = db.queryForObject("SELECT COUNT(*) FROM practice_event" + spec.where(),
                Long.class, spec.args().toArray());
        var bindings = new ArrayList<>(spec.args());
        bindings.add(size);
        bindings.add((long) (page - 1) * size);
        var items = db.query("""
                SELECT log_id, occurred_at, actor, action, subject, request_no, result, detail
                FROM practice_event""" + spec.where() + " ORDER BY occurred_at DESC, log_id DESC LIMIT ? OFFSET ?",
                (r, n) -> {
                    var dt = r.getObject(2, OffsetDateTime.class);
                    return mapRow(r.getLong(1), dt == null ? null : dt.toString(), r.getString(3), r.getString(4),
                            r.getString(5), r.getString(6), r.getString(7), r.getString(8));
                },
                bindings.toArray());

        var summaryRows = db.query("""
                SELECT action, COUNT(*) FROM practice_event""" + spec.where() + " GROUP BY action ORDER BY COUNT(*) DESC",
                (r, n) -> Map.<String, Object>of("action", r.getString(1), "count", r.getLong(2)),
                spec.args().toArray());

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("total", total == null ? 0L : total);
        out.put("page", page);
        out.put("size", size);
        out.put("items", items);
        out.put("action_counts", summaryRows);
        return out;
    }

    String exportCsv(Map<String, String> params) {
        WhereSpec spec = buildWhere(params);
        var bindings = new ArrayList<>(spec.args());
        bindings.add(2000);
        var items = db.query("""
                SELECT log_id, occurred_at, actor, action, subject, request_no, result, detail
                FROM practice_event""" + spec.where() + " ORDER BY occurred_at DESC, log_id DESC LIMIT ?",
                (r, n) -> {
                    var dt = r.getObject(2, OffsetDateTime.class);
                    return new String[]{
                        Long.toString(r.getLong(1)),
                        dt == null ? "" : dt.toString(),
                        nullSafe(r.getString(3)),
                        nullSafe(r.getString(4)),
                        nullSafe(r.getString(5)),
                        nullSafe(r.getString(6)),
                        nullSafe(r.getString(7)),
                        nullSafe(r.getString(8))
                    };
                }, bindings.toArray());

        StringBuilder sb = new StringBuilder("\uFEFF");
        sb.append("日志编号,发生时间,操作者,动作,对象,请求编号,结果,脱敏详情\r\n");
        for (String[] row : items) {
            for (int i = 0; i < row.length; i++) {
                if (i > 0) sb.append(',');
                sb.append('"').append(row[i].replace("\"", "\"\"")).append('"');
            }
            sb.append("\r\n");
        }
        return sb.toString();
    }

    private WhereSpec buildWhere(Map<String, String> params) {
        var where = new StringBuilder(" WHERE 1=1");
        var args = new ArrayList<>();

        String actor = text(params, "actor");
        if (actor != null) {
            where.append(" AND actor = ?");
            args.add(actor);
        }
        String action = text(params, "action");
        if (action != null) {
            where.append(" AND action = ?");
            args.add(action);
        }
        String requestNo = text(params, "request_no");
        if (requestNo != null) {
            where.append(" AND request_no = ?");
            args.add(requestNo);
        }
        String subject = text(params, "subject");
        if (subject != null) {
            where.append(" AND LOWER(subject) LIKE ?");
            args.add("%" + subject.toLowerCase(java.util.Locale.ROOT) + "%");
        }
        String result = text(params, "result");
        if (result != null) {
            if (!ALLOWED_RESULTS.contains(result)) {
                throw ApiProblem.invalid("result 仅支持 SUCCESS、FAILED、DENIED");
            }
            where.append(" AND result = ?");
            args.add(result);
        }
        OffsetDateTime from = parseTime(text(params, "from"), "from");
        if (from != null) {
            where.append(" AND occurred_at >= ?");
            args.add(from);
        }
        OffsetDateTime to = parseTime(text(params, "to"), "to");
        if (to != null) {
            where.append(" AND occurred_at <= ?");
            args.add(to);
        }
        return new WhereSpec(where.toString(), args);
    }

    private Map<String, Object> mapRow(long logId, String occurredAt, String actor, String action,
                                       String subject, String requestNo, String result, String detail) {
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("log_id", logId);
        row.put("occurred_at", occurredAt);
        row.put("actor", actor);
        row.put("action", action);
        row.put("subject", subject);
        row.put("request_no", requestNo);
        row.put("result", result);
        row.put("detail", settings.document(detail));
        return row;
    }

    private static String text(Map<String, String> params, String key) {
        String val = params.get(key);
        return val == null || val.isBlank() ? null : val.strip();
    }

    private static String nullSafe(String s) {
        return s == null ? "" : s;
    }

    private static OffsetDateTime parseTime(String value, String field) {
        if (value == null) return null;
        String normalized = value.replace(' ', 'T');
        try {
            return OffsetDateTime.parse(normalized, DateTimeFormatter.ISO_OFFSET_DATE_TIME);
        } catch (java.time.format.DateTimeParseException e) {
            try {
                return LocalDateTime.parse(normalized).atZone(TextCodec.BUSINESS_ZONE).toOffsetDateTime();
            } catch (java.time.DateTimeException ex) {
                throw ApiProblem.invalid(field + " 时间格式无效");
            }
        }
    }

    private static int positiveInt(String value, String name, int max) {
        try {
            int parsed = Integer.parseInt(value);
            if (parsed > 0 && parsed <= max) return parsed;
        } catch (NumberFormatException ignored) {
            // Fall through to invalid parameter exception.
        }
        throw ApiProblem.invalid(name + " 必须为 1 至 " + max + " 的整数");
    }

    private record WhereSpec(String where, List<Object> args) {}
}
