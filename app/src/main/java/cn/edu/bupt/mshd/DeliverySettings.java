package cn.edu.bupt.mshd;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
class DeliverySettings {
    private final JdbcTemplate db;
    private final ObjectMapper json;
    private final int defaultWindow;
    private final Map<Long, Map<String, String>> snapshots = new java.util.concurrent.ConcurrentHashMap<>();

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
        List<Long> active = db.query(
                "SELECT active_dict_version FROM delivery_policy WHERE policy_id = 1 AND active_dict_version IS NOT NULL",
                (r, n) -> r.getLong(1));
        if (!active.isEmpty()) {
            return active.get(0);
        }
        return db.queryForObject("SELECT COALESCE(MAX(version_id), 1) FROM dictionary_release", Long.class);
    }

    void invalidateCache() {
        snapshots.clear();
    }

    Map<String, String> overrides(long version) {
        if (version <= 1L) {
            return Map.of();
        }
        return snapshots.computeIfAbsent(version, this::readSnapshot);
    }

    private Map<String, String> readSnapshot(long version) {
        var releases = db.query(
                "SELECT version_id, base_version, entries FROM dictionary_release WHERE version_id <= ? ORDER BY version_id",
                (r, n) -> new ReleaseRow(r.getLong(1), r.getObject(2) == null ? null : r.getLong(2), r.getString(3)),
                version);
        if (releases.isEmpty()) {
            return Map.of();
        }
        Map<Long, ReleaseRow> byId = new HashMap<>();
        for (ReleaseRow row : releases) {
            byId.put(row.versionId(), row);
        }
        List<ReleaseRow> chain = new ArrayList<>();
        ReleaseRow cursor = byId.get(version);
        if (cursor != null && cursor.baseVersion() != null) {
            var visited = new java.util.HashSet<Long>();
            while (cursor != null && visited.add(cursor.versionId())) {
                chain.add(cursor);
                Long parent = cursor.baseVersion();
                if (parent == null || parent <= 1L) {
                    break;
                }
                cursor = byId.get(parent);
            }
            Collections.reverse(chain);
        } else {
            chain = releases;
        }
        var result = new HashMap<String, String>();
        for (ReleaseRow row : chain) {
            document(row.entries()).forEach(item -> result.put(
                    item.path("type").asText() + ":" + item.path("code").asText(),
                    item.path("label").asText()));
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
        long baseVersion = currentVersion();
        var published = now();
        var key = new org.springframework.jdbc.support.GeneratedKeyHolder();
        db.update(c -> {
            var statement = c.prepareStatement(
                    "INSERT INTO dictionary_release(published_at, entries, base_version) VALUES (?, ?, ?)",
                    new String[]{"VERSION_ID"});
            statement.setObject(1, published);
            statement.setString(2, entries.toString());
            statement.setLong(3, baseVersion);
            return statement;
        }, key);
        long id = java.util.Objects.requireNonNull(key.getKey()).longValue();
        saveActiveDictionaryVersion(id);
        snapshots.remove(id);
        event(user, "DICT_RELEASE", Long.toString(id), null, "SUCCESS",
                Map.of("before_version", baseVersion, "after_version", id, "entry_count", entries.size()));
        return Map.of("version", id, "base_version", baseVersion, "published_at", published.toString());
    }

    @Transactional
    public Map<String, Object> rollbackDictionary(String user, long targetVersion) {
        if (targetVersion < 1L) {
            throw ApiProblem.invalid("目标字典版本须大于等于 1");
        }
        if (targetVersion > 1L) {
            Integer exists = db.queryForObject(
                    "SELECT COUNT(*) FROM dictionary_release WHERE version_id = ?", Integer.class, targetVersion);
            if (exists == null || exists == 0) {
                throw RecordWorkflow.notFound("目标字典版本不存在：v" + targetVersion);
            }
        }
        long before = currentVersion();
        saveActiveDictionaryVersion(targetVersion);
        snapshots.clear();
        var result = Map.<String, Object>of(
                "previous_version", before,
                "active_version", targetVersion,
                "switched_at", now().toString());
        event(user, "DICT_ROLLBACK", Long.toString(targetVersion), null, "SUCCESS", result);
        return result;
    }

    private void saveActiveDictionaryVersion(long versionId) {
        int updated = db.update("UPDATE delivery_policy SET active_dict_version = ? WHERE policy_id = 1", versionId);
        if (updated == 0) {
            db.update("INSERT INTO delivery_policy(policy_id, live_days, active_dict_version) VALUES (1, ?, ?)",
                    defaultWindow, versionId);
        }
    }

    @Transactional
    public Map<String, Object> setWindow(String user, int days) {
        if (days < 1 || days > 3650) {
            throw ApiProblem.invalid("时效窗口须为 1 至 3650 天");
        }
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
        event(user, "LIVE_WINDOW", "1", null, "SUCCESS", result);
        return result;
    }

    void event(String actor, String action, String subject, Object detail) {
        event(actor, action, subject, null, "SUCCESS", detail);
    }

    void event(String actor, String action, String subject, String requestNo, String result, Object detail) {
        String safeActor = truncate(actor == null || actor.isBlank() ? "system" : actor, 40);
        String safeAction = truncate(action == null ? "UNKNOWN" : action, 30);
        String safeSubject = truncate(subject == null ? "-" : subject, 150);
        String safeReqNo = requestNo == null || requestNo.isBlank() ? null : truncate(requestNo, 64);
        String safeResult = truncate(result == null || result.isBlank() ? "SUCCESS" : result, 16);
        db.update("""
                INSERT INTO practice_event(occurred_at, actor, action, subject, request_no, result, detail)
                VALUES (?, ?, ?, ?, ?, ?, ?)
                """, now(), safeActor, safeAction, safeSubject, safeReqNo, safeResult, encode(detail));
    }

    List<Map<String, Object>> recentEvents(int limit) {
        int clamped = Math.max(1, Math.min(limit, 200));
        return db.query("""
                SELECT log_id, occurred_at, actor, action, subject, request_no, result, detail
                FROM practice_event ORDER BY occurred_at DESC, log_id DESC LIMIT ?
                """, (r, n) -> {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("log_id", r.getLong(1));
            row.put("occurred_at", r.getString(2));
            row.put("actor", r.getString(3));
            row.put("action", r.getString(4));
            row.put("subject", r.getString(5));
            row.put("request_no", r.getString(6));
            row.put("result", r.getString(7));
            row.put("detail", document(r.getString(8)));
            return row;
        }, clamped);
    }

    List<Map<String, Object>> revisions() {
        long active = currentVersion();
        return db.query("""
                SELECT version_id, base_version, published_at, entries
                FROM dictionary_release ORDER BY version_id DESC
                """, (r, n) -> {
            long version = r.getLong(1);
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("version", version);
            row.put("base_version", r.getObject(2) == null ? Math.max(1L, version - 1L) : r.getLong(2));
            row.put("published_at", r.getString(3));
            row.put("entries", document(r.getString(4)));
            row.put("active", version == active);
            return row;
        });
    }

    String encode(Object value) {
        try {
            return json.writeValueAsString(value);
        } catch (com.fasterxml.jackson.core.JsonProcessingException e) {
            throw new IllegalStateException(e);
        }
    }

    JsonNode document(String value) {
        try {
            return json.readTree(value);
        } catch (com.fasterxml.jackson.core.JsonProcessingException e) {
            throw new IllegalStateException(e);
        }
    }

    static String required(JsonNode body, String key, int max) {
        var value = body.path(key).textValue();
        if (value == null || value.isBlank() || value.strip().length() > max) {
            throw ApiProblem.invalid(key + " 不能为空且最多 " + max + " 字符");
        }
        return value.strip();
    }

    private static String truncate(String value, int max) {
        return value.length() <= max ? value : value.substring(0, max);
    }

    static OffsetDateTime now() {
        return OffsetDateTime.now(TextCodec.BUSINESS_ZONE);
    }

    private record ReleaseRow(long versionId, Long baseVersion, String entries) {}
}
