package cn.edu.bupt.mshd;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Instant;
import java.util.Base64;
import java.util.Map;
import java.util.List;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.http.HttpStatus;
import org.springframework.transaction.annotation.Transactional;

@Component
class CourseAuth {
    private static final Base64.Encoder ENCODER = Base64.getUrlEncoder().withoutPadding();
    private static final Base64.Decoder DECODER = Base64.getUrlDecoder();
    private static final String JWT_HEADER = encode("{\"alg\":\"HS256\",\"typ\":\"JWT\"}");
    private static final long SESSION_SECONDS = 7_200;
    private final byte[] signingKey;
    private final String username;
    private final String password;
    private final String providerKey;
    private final ObjectMapper json;
    private final JdbcTemplate db;
    private final DeliverySettings settings;

    CourseAuth(@Value("${mshd.admin-username}") String username,
               @Value("${mshd.admin-password:}") String password,
               @Value("${mshd.provider-key:}") String providerKey,
               @Value("${mshd.jwt-secret:}") String jwtSecret,
               ObjectMapper json, JdbcTemplate db, DeliverySettings settings) {
        if (password.length() < 12 || providerKey.length() < 16 || password.equals(providerKey)) {
            throw new IllegalArgumentException("请分别设置至少 12 位的 MSHD_ADMIN_PASSWORD 和至少 16 位的 MSHD_PROVIDER_KEY");
        }
        this.username = username;
        this.password = password;
        this.providerKey = providerKey;
        this.json = json;
        this.db = db;
        this.settings = settings;
        this.signingKey = stableSigningKey(jwtSecret, username, password, providerKey);
        ensureBootstrapAccount();
    }

    Map<String, Object> login(String inputUser, String inputPassword) {
        String safeUser = inputUser == null ? "" : inputUser.strip();
        var user = find(safeUser);
        if (inputPassword == null || inputPassword.length() > 128 ||
            user == null || !user.enabled() ||
                !equal(user.passwordHash(), derive(inputPassword, user.passwordHash().split(":", 2)[0]))) {
            String auditUser = safeUser.isEmpty() ? "anonymous" : safeUser.substring(0, Math.min(safeUser.length(), 40));
            settings.event(auditUser, "LOGIN_FAILED", "auth", null, "FAILED", Map.of("reason", "invalid_credentials"));
            throw ApiProblem.unauthorized();
        }
        String role = user.role();
        String revision = user.revision();
        try {
            String claims = json.writeValueAsString(Map.of("sub", safeUser, "role", role, "revision", revision, "exp",
                    Instant.now().getEpochSecond() + SESSION_SECONDS));
            String token = JWT_HEADER + "." + encode(claims);
            settings.event(safeUser, "LOGIN_OK", role, null, "SUCCESS", Map.of("role", role));
            return Map.of("token", token + "." + sign(token), "token_type", "Bearer", "expires_in", SESSION_SECONDS,
                          "role", role, "username", safeUser);
        } catch (com.fasterxml.jackson.core.JsonProcessingException e) {
            throw new IllegalStateException("无法编码登录会话", e);
        }
    }

    void requireProvider(String key) {
        if (!equal(providerKey, key)) throw ApiProblem.unauthorized();
    }

    BatchCaller requireBatchOperator(String bearer, String key) {
        if (equal(providerKey, key)) return new BatchCaller(Actor.PROVIDER, null);
        return new BatchCaller(Actor.ADMIN, require(bearer, "ADMIN", "MANAGER"));
    }

    Actor requireEither(String bearer, String key) {
        return requireBatchOperator(bearer, key).actor();
    }

    void requireAdmin(String bearer) {
        require(bearer,"ADMIN");
    }

    Access require(String bearer, String... roles) {
        Access access = resolve(bearer);
        if (!java.util.Arrays.asList(roles).contains(access.role())) {
            throw ApiProblem.forbidden(access.user(), "当前角色无操作权限");
        }
        return access;
    }

    private Access resolve(String bearer) {
        if (bearer == null || !bearer.startsWith("Bearer ") || bearer.length() > 2048) {
            throw ApiProblem.unauthorized();
        }
        String[] segments = bearer.substring(7).split("\\.", -1);
        if (segments.length != 3 || !JWT_HEADER.equals(segments[0])
                || !equal(sign(segments[0] + "." + segments[1]), segments[2])) throw ApiProblem.unauthorized();
        try {
            var claims = json.readTree(DECODER.decode(segments[1]));
            if (Instant.now().getEpochSecond() >= claims.path("exp").asLong()) throw ApiProblem.unauthorized();
            String sub = claims.path("sub").asText();
            String rev = claims.path("revision").asText();
            var user = find(sub);
            if (user != null && user.enabled() && user.revision().equals(rev)) {
                return new Access(sub,user.role(),user.region(),user.event());
            }
        } catch (java.io.IOException | IllegalArgumentException ignored) {
            // Invalid encoded claims are treated as an invalid login session.
        }
        throw ApiProblem.unauthorized();
    }


    void ensureBootstrapAccount() {
        Account prior = find(username);
        if (prior != null) {
            if (!"ADMIN".equals(prior.role())) {
                throw new IllegalStateException("管理员引导账户已被占用：" + username);
            }
            return;
        }
        byte[] salt = new byte[18];
        new SecureRandom().nextBytes(salt);
        db.update("""
                INSERT INTO practice_account(username, password_hash, account_role, enabled, revision)
                VALUES (?, ?, 'ADMIN', TRUE, ?)
                """, username, derive(password, ENCODER.encodeToString(salt)), java.util.UUID.randomUUID().toString());
    }

    private static byte[] stableSigningKey(String configured, String user, String password, String key) {
        String material = configured == null || configured.isBlank()
                ? "MSHD2.0/JWT/" + user + ":" + password + ":" + key
                : configured.strip();
        try {
            return MessageDigest.getInstance("SHA-256").digest(material.getBytes(StandardCharsets.UTF_8));
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException("缺少 SHA-256 算法", e);
        }
    }

    private Account find(String user) {
        return db.query("""
                SELECT password_hash,account_role,region_prefix,event_code,enabled,revision
                  FROM practice_account WHERE username=?
                """,(r,n)->new Account(r.getString(1),r.getString(2),r.getString(3),r.getString(4),
                                      r.getBoolean(5),r.getString(6)),user).stream().findFirst().orElse(null);
    }

    @Transactional
    public void saveAccount(String operator, String user, com.fasterxml.jackson.databind.JsonNode payload) {
        if (!user.matches("[A-Za-z0-9_-]{3,40}") || username.equalsIgnoreCase(user))
            throw ApiProblem.invalid("账户名限 3 至 40 位字母数字、连字符或下划线，管理员账号为保留值");
        String role = DeliverySettings.required(payload,"role",16);
        if (!List.of("MANAGER","ANALYST","REQUESTER").contains(role)) throw ApiProblem.invalid("账户角色无效");
        String region = payload.path("region_prefix").asText("").strip();
        String event = payload.path("event_code").asText("").strip();
        if (!region.matches("(?:[0-9]{2}|[0-9]{4}|[0-9]{6}|[0-9]{9}|[0-9]{12})?")
                || !event.matches("([0-9]{26})?")) throw ApiProblem.invalid("地区前缀或事件编码无效");
        var prior = find(user);
        String secret = payload.path("password").textValue();
        String hash = prior == null ? null : prior.passwordHash();
        if (secret != null || hash == null) {
            if (secret == null || secret.length() < 12 || secret.length() > 128)
                throw ApiProblem.invalid("新账户密码须为 12 至 128 字符");
            byte[] salt = new byte[18];
            new SecureRandom().nextBytes(salt);
            hash = derive(secret,ENCODER.encodeToString(salt));
        }
        if (!payload.path("enabled").isBoolean()) throw ApiProblem.invalid("enabled 须为布尔值");
        boolean enabled = payload.path("enabled").booleanValue();
        String regionVal = region.isEmpty() ? null : region;
        String eventVal = event.isEmpty() ? null : event;
        String rev = java.util.UUID.randomUUID().toString();
        int updated = db.update("""
                UPDATE practice_account
                SET password_hash = ?, account_role = ?, region_prefix = ?, event_code = ?, enabled = ?, revision = ?
                WHERE username = ?
                """, hash, role, regionVal, eventVal, enabled, rev, user);
        if (updated == 0) {
            db.update("""
                    INSERT INTO practice_account(username, password_hash, account_role, region_prefix, event_code, enabled, revision)
                    VALUES (?, ?, ?, ?, ?, ?, ?)
                    """, user, hash, role, regionVal, eventVal, enabled, rev);
        }
        Map<String, Object> beforeState = prior == null ? Map.of() : Map.of(
                "role", prior.role(),
                "region_prefix", prior.region() == null ? "" : prior.region(),
                "event_code", prior.event() == null ? "" : prior.event(),
                "enabled", prior.enabled());
        Map<String, Object> afterState = Map.of(
                "role", role,
                "region_prefix", region,
                "event_code", event,
                "enabled", enabled);
        settings.event(operator, "ACCOUNT", user, null, "SUCCESS",
                Map.of("before", beforeState, "after", afterState));
    }

    List<Map<String, Object>> accounts() {
        return db.query("""
                SELECT username, account_role, region_prefix, event_code, enabled
                FROM practice_account ORDER BY username
                """, (r, n) -> {
            Map<String, Object> row = new java.util.LinkedHashMap<>();
            row.put("username", r.getString(1));
            row.put("role", r.getString(2));
            row.put("region_prefix", r.getString(3));
            row.put("event_code", r.getString(4));
            row.put("enabled", r.getBoolean(5));
            return row;
        });
    }

    private static String derive(String secret, String salt) {
        var input = new javax.crypto.spec.PBEKeySpec(secret.toCharArray(),DECODER.decode(salt),210_000,256);
        try {
            var factory = javax.crypto.SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256");
            return salt+":"+ENCODER.encodeToString(factory.generateSecret(input).getEncoded());
        } catch (java.security.GeneralSecurityException e) {
            throw new IllegalStateException(e);
        } finally { input.clearPassword(); }
    }

    record Access(String user,String role,String region,String event) {
        boolean permits(String code) {
            return (region == null || code.startsWith(region)) && (event == null || code.startsWith(event));
        }
        void check(String code) {
            if (!permits(code)) throw ApiProblem.forbidden(user, "灾情超出授权范围");
        }
    }

    private record Account(String passwordHash,String role,String region,String event,boolean enabled,String revision) {}

    private String sign(String input) {
        try {
            var mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(signingKey, "HmacSHA256"));
            return ENCODER.encodeToString(mac.doFinal(input.getBytes(StandardCharsets.UTF_8)));
        } catch (java.security.GeneralSecurityException e) {
            throw new IllegalStateException("无法签发登录会话", e);
        }
    }

    private static boolean equal(String expected, String actual) {
        return actual != null && MessageDigest.isEqual(expected.getBytes(StandardCharsets.UTF_8),
                actual.getBytes(StandardCharsets.UTF_8));
    }

    private static String encode(String input) {
        return ENCODER.encodeToString(input.getBytes(StandardCharsets.UTF_8));
    }

    record BatchCaller(Actor actor, Access access) {}

    enum Actor { ADMIN, PROVIDER }
}
