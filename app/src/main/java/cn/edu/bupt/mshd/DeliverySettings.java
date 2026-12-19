package cn.edu.bupt.mshd;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.OffsetDateTime;
import java.util.HashMap;
import java.util.Map;
import java.util.List;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
class DeliverySettings {
    private final JdbcTemplate db;
    private final ObjectMapper json;
    private final int defaultWindow;
    private final Map<Long,Map<String,String>> snapshots = new java.util.concurrent.ConcurrentHashMap<>();

    DeliverySettings(JdbcTemplate db, ObjectMapper json, @Value("${mshd.live-days}") int defaultWindow) {
        this.db = db;
        this.json = json;
        this.defaultWindow = defaultWindow;
    }

    int liveDays() {
        return db.query("SELECT live_days FROM delivery_policy WHERE policy_id = 1",
                (r, n) -> r.getInt(1)).stream().findFirst().orElse(defaultWindow);
    }

    long currentVersion() {
        return db.queryForObject("SELECT COALESCE(MAX(version_id),1) FROM dictionary_release", Long.class);
    }

    Map<String, String> overrides(long version) {
        return snapshots.computeIfAbsent(version,this::readSnapshot);
    }

    private Map<String,String> readSnapshot(long version) {
        var result = new HashMap<String, String>();
        for (String entry : db.queryForList("SELECT entries FROM dictionary_release WHERE version_id <= ? ORDER BY version_id",
                String.class, version)) {
            document(entry).forEach(row -> result.put(row.path("type").asText() + ":" + row.path("code").asText(),
                    row.path("label").asText()));
        }
        return Map.copyOf(result);
    }

    @Transactional
    public Map<String, Object> publish(String user, JsonNode entries, TextCodec codec) {
        if (!entries.isArray() || entries.isEmpty() || entries.size() > 300) {
            throw ApiProblem.invalid("每次发布须提供 1 至 300 项字典条目");
        }
        var seen = new java.util.HashSet<String>();
        for (JsonNode row : entries) {
            String type = required(row, "type", 20), code = required(row, "code", 12);
            required(row, "label", 100);
            if (!seen.add(type + ":" + code) || !codec.canPublish(type, code)) {
                throw ApiProblem.invalid("重复、未知或类别不匹配的字典项：" + type + "/" + code);
            }
        }
        var published = now();
        var key = new org.springframework.jdbc.support.GeneratedKeyHolder();
        db.update(c -> {
            var statement = c.prepareStatement("INSERT INTO dictionary_release(published_at,entries) VALUES (?,?)",
                    new String[]{"VERSION_ID"});
            statement.setObject(1, published);
            statement.setString(2, entries.toString());
            return statement;
        }, key);
        long id = java.util.Objects.requireNonNull(key.getKey()).longValue();
        event(user, "DICT_RELEASE", Long.toString(id), Map.of("entry_count", entries.size()));
        return Map.of("version", id, "published_at", published.toString());
    }

    @Transactional
    public Map<String, Object> setWindow(String user, int days) {
        if (days < 1 || days > 3650) throw ApiProblem.invalid("时效窗口须为 1 至 3650 天");
        int before = liveDays();
        var at = now();
        String sql = """
                SELECT COUNT(*) FROM disaster_record r JOIN record_version v ON v.version_id=r.current_version_id
                WHERE v.effective_at>=? AND v.effective_at<?
                """;
        long affected = db.queryForObject(sql, Long.class, at.minusDays(Math.max(before, days)),
                at.minusDays(Math.min(before, days)));
        int updated = db.update("UPDATE delivery_policy SET live_days = ? WHERE policy_id = 1", days);
        if (updated == 0) {
            db.update("INSERT INTO delivery_policy(policy_id, live_days) VALUES (1, ?)", days);
        }
        int reactivated = 0;
        if (days > before) {
            reactivated = db.update("""
                    UPDATE disaster_record r SET archived_at = NULL WHERE r.archived_at IS NOT NULL
                    AND EXISTS (SELECT 1 FROM record_version v WHERE v.version_id = r.current_version_id AND v.effective_at >= ?)
                    """, at.minusDays(days));
        }
        var result = Map.<String, Object>of("previous_days", before, "live_days", days,
                "affected_count", affected, "reactivated_count", reactivated);
        event(user, "LIVE_WINDOW", "1", result);
        return result;
    }

    void event(String actor, String action, String subject, Object detail) {
        db.update("INSERT INTO practice_event(occurred_at,actor,action,subject,detail) VALUES (?,?,?,?,?)",
                now(), actor, action, subject, encode(detail));
    }

    List<Map<String, Object>> recentEvents(int limit) {
        int clamped = Math.max(1, Math.min(limit, 200));
        return db.query("""
                SELECT log_id, occurred_at, actor, action, subject, detail
                FROM practice_event ORDER BY occurred_at DESC, log_id DESC LIMIT ?
                """, (r, n) -> {
            Map<String, Object> row = new java.util.LinkedHashMap<>();
            row.put("log_id", r.getLong(1));
            row.put("occurred_at", r.getString(2));
            row.put("actor", r.getString(3));
            row.put("action", r.getString(4));
            row.put("subject", r.getString(5));
            row.put("detail", document(r.getString(6)));
            return row;
        }, clamped);
    }

    List<Map<String,Object>> revisions() {
        return db.queryForList("SELECT version_id AS \"version\",published_at AS \"published_at\" FROM dictionary_release ORDER BY version_id DESC");
    }

    String encode(Object value) {
        try { return json.writeValueAsString(value); }
        catch (com.fasterxml.jackson.core.JsonProcessingException e) { throw new IllegalStateException(e); }
    }

    JsonNode document(String value) {
        try { return json.readTree(value); }
        catch (com.fasterxml.jackson.core.JsonProcessingException e) { throw new IllegalStateException(e); }
    }

    static String required(JsonNode body, String key, int max) {
        var value = body.path(key).textValue();
        if (value == null || value.isBlank() || value.strip().length() > max) {
            throw ApiProblem.invalid(key + " 不能为空且最多 " + max + " 字符");
        }
        return value.strip();
    }

    static OffsetDateTime now() { return OffsetDateTime.now(TextCodec.BUSINESS_ZONE); }
}
