package cn.edu.bupt.mshd;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.charset.StandardCharsets;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.TestExecutionListeners;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@TestExecutionListeners(
    listeners = MysqlTestSupport.class,
    mergeMode = TestExecutionListeners.MergeMode.MERGE_WITH_DEFAULTS
)
@TestPropertySource(properties = {
    "mshd.regions=classpath:test-regions.csv",
    "mshd.admin-password=TestAdminPassword2026!",
    "mshd.provider-key=test-provider-key-2026-secret",
    "mshd.jwt-secret=test-jwt-secret-2026-stable",
    "mshd.archive-delay-ms=3600000",
    "mshd.output-scan-ms=3600000",
    "mshd.backup-delay-ms=3600000",
    "mshd.backup-initial-delay-ms=3600000"
})
class ApiContractAndWorkflowTest {
    private static final String ADMIN_PASS = "TestAdminPassword2026!";
    private static final String PROVIDER_KEY = "test-provider-key-2026-secret";
    private static final String QINGHAI_PREFIX = "63262620020620210522020400";
    private static final String QINGHAI_PREFIX_2 = "63262610020120210522020400";
    private static final String BEIJING_PREFIX = "11010100100120210522020400";

    @Autowired
    private MockMvc mvc;

    @Autowired
    private ObjectMapper json;

    @Autowired
    private IngestService ingest;

    @Autowired
    private JdbcTemplate db;

    @Autowired
    private DeliverySettings settings;

    @Test
    @DisplayName("V1 验收：Actuator 健康探针返回 HTTP 200 且状态为 UP")
    void exposesActuatorHealthProbe() throws Exception {
        mvc.perform(get("/actuator/health"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("UP"));
    }

    @Test
    @DisplayName("V1 回归：精确标识列区分大小写且时间戳统一为毫秒级 ISO-8601 +08:00")
    void preservesCaseSensitiveIdentifiersAndMillisecondIsoTimestamps() throws Exception {
        String adminToken = login("course-admin", ADMIN_PASS);

        // Wrong-case admin username must not match course-admin
        mvc.perform(post("/api/v1/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("username", "COURSE-ADMIN", "password", ADMIN_PASS))))
                .andExpect(status().isUnauthorized());

        // Accounts differing only in letter case must stay distinct
        mvc.perform(put("/api/v1/accounts/case-reader")
                        .header("Authorization", "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of(
                                "role", "ANALYST", "region_prefix", "632626", "enabled", true,
                                "password", "CasePassLower2026!"))))
                .andExpect(status().isOk());
        mvc.perform(put("/api/v1/accounts/Case-Reader")
                        .header("Authorization", "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of(
                                "role", "REQUESTER", "region_prefix", "110101", "enabled", true,
                                "password", "CasePassUpper2026!"))))
                .andExpect(status().isOk());

        assertThat(login("case-reader", "CasePassLower2026!")).isNotBlank();
        assertThat(login("Case-Reader", "CasePassUpper2026!")).isNotBlank();

        // request_no differing only in case must not collide
        String codeA = QINGHAI_PREFIX + "1010304001";
        String codeB = QINGHAI_PREFIX_2 + "1010304001";
        mvc.perform(post("/api/v1/ingest/requests")
                        .header("X-MSHD-Key", PROVIDER_KEY)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of(
                                "request_no", "CASE-REQ-a",
                                "items", java.util.List.of(Map.of(
                                        "line_no", 1, "business_code", codeA, "description", "100平方米"))))))
                .andExpect(status().isAccepted());
        mvc.perform(post("/api/v1/ingest/requests")
                        .header("X-MSHD-Key", PROVIDER_KEY)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of(
                                "request_no", "CASE-REQ-A",
                                "items", java.util.List.of(Map.of(
                                        "line_no", 1, "business_code", codeB, "description", "200平方米"))))))
                .andExpect(status().isAccepted());
        ingest.processNextBatch();
        ingest.processNextBatch();

        // Exact effective_at boundary query must match the stored millisecond timestamp
        String listing = mvc.perform(get("/api/v1/records")
                        .param("mode", "all")
                        .param("disaster_type_code", "304")
                        .header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        JsonNode first = json.readTree(listing).path("data").path("records").get(0);
        String effectiveAt = first.path("effective_at").asText();
        assertThat(effectiveAt).endsWith("+08:00");
        mvc.perform(get("/api/v1/records")
                        .param("mode", "all")
                        .param("disaster_type_code", "304")
                        .param("effective_from", effectiveAt)
                        .param("effective_to", effectiveAt)
                        .header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total").value(org.hamcrest.Matchers.greaterThanOrEqualTo(1)));

        // Events timestamp must also be ISO-8601 with +08:00 offset
        String eventsResp = mvc.perform(get("/api/v1/events").param("limit", "5")
                        .header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        String occurredAt = json.readTree(eventsResp).path("data").get(0).path("occurred_at").asText();
        assertThat(occurredAt).contains("T").endsWith("+08:00");
    }

    @Test
    @DisplayName("M09 回归：引导管理员持久化，重建认证组件后原 JWT 仍可验证")
    void persistsBootstrapAdminAndKeepsSessionSignatureStableAcrossRestart() throws Exception {
        String token = login("course-admin", ADMIN_PASS);
        assertThat(db.queryForObject("SELECT COUNT(*) FROM practice_account WHERE username = ? AND account_role = 'ADMIN'",
                Integer.class, "course-admin")).isEqualTo(1);

        CourseAuth restarted = new CourseAuth("course-admin", ADMIN_PASS, PROVIDER_KEY,
                "test-jwt-secret-2026-stable", json, db, settings);
        assertThat(restarted.require("Bearer " + token, "ADMIN").role()).isEqualTo("ADMIN");
    }

    @Test
    @DisplayName("DEF-02 回归：全站统一响应信封、Cache-Control 与异常映射")
    void enforcesUnifiedEnvelopeAndExceptionHandling() throws Exception {
        mvc.perform(get("/api/v1/health"))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.request_id").isNotEmpty())
                .andExpect(jsonPath("$.code").value("OK"))
                .andExpect(jsonPath("$.message").isNotEmpty());

        mvc.perform(get("/api/v1/records/not-a-number")
                        .header("Authorization", "Bearer " + login("course-admin", ADMIN_PASS)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.request_id").isNotEmpty())
                .andExpect(jsonPath("$.code").value("INVALID_PARAM"))
                .andExpect(jsonPath("$.message").isNotEmpty());

        mvc.perform(post("/api/v1/outputs")
                        .header("Authorization", "Bearer " + login("course-admin", ADMIN_PASS))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{broken-json"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_PARAM"))
                .andExpect(jsonPath("$.request_id").isNotEmpty());

        mvc.perform(get("/api/v1/events"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("UNAUTHORIZED"));

        mvc.perform(get("/api/v1/outputs")
                        .header("Authorization", "Bearer " + login("course-admin", ADMIN_PASS)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data").isArray());
    }

    @Test
    @DisplayName("DEF-01 回归：统计口径区分可加指标（SUM）与非可加震级/烈度指标（MAX_AVG）")
    void separatesAdditiveAndNonAdditiveStatistics() throws Exception {
        String adminToken = login("course-admin", ADMIN_PASS);
        var batch = Map.of(
                "request_no", "UT-STATS-01",
                "items", java.util.List.of(
                        Map.of("line_no", 1, "business_code", QINGHAI_PREFIX + "1010101003", "description", "5.2级"),
                        Map.of("line_no", 2, "business_code", QINGHAI_PREFIX_2 + "1010101003", "description", "6.0M"),
                        Map.of("line_no", 3, "business_code", QINGHAI_PREFIX + "1010302001", "description", "500平方米"),
                        Map.of("line_no", 4, "business_code", QINGHAI_PREFIX_2 + "1010302001", "description", "0.001平方公里")
                )
        );
        mvc.perform(post("/api/v1/ingest/requests")
                        .header("X-MSHD-Key", PROVIDER_KEY)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(batch)))
                .andExpect(status().isAccepted());
        ingest.processNextBatch();

        String body = mvc.perform(get("/api/v1/statistics")
                        .param("mode", "all")
                        .param("region_prefix", "632626")
                        .param("group_by", "source")
                        .header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);

        JsonNode data = json.readTree(body).path("data").path("data");
        JsonNode mag = findStat(data, "101", "003");
        assertThat(mag).isNotNull();
        assertThat(mag.path("aggregation").asText()).isEqualTo("MAX_AVG");
        assertThat(mag.path("unit").asText()).isEqualTo("级");
        assertThat(mag.path("value").decimalValue()).isEqualByComparingTo("6");
        assertThat(mag.path("max_value").decimalValue()).isEqualByComparingTo("6");
        assertThat(mag.path("min_value").decimalValue()).isEqualByComparingTo("5.2");
        assertThat(mag.path("avg_value").decimalValue()).isEqualByComparingTo("5.6");
        assertThat(mag.path("record_count").asInt()).isEqualTo(2);

        JsonNode area = findStat(data, "302", "001");
        assertThat(area).isNotNull();
        assertThat(area.path("aggregation").asText()).isEqualTo("SUM");
        assertThat(area.path("unit").asText()).isEqualTo("平方米");
        assertThat(area.path("value").decimalValue()).isEqualByComparingTo("1500");
        assertThat(area.path("record_count").asInt()).isEqualTo(2);
    }

    @Test
    @DisplayName("DEF-03 回归：MANAGER 允许在授权地区内导入表格并查询批次，越权地区返回 403")
    void allowsManagerScopedExcelImportAndBlocksOutOfScope() throws Exception {
        String adminToken = login("course-admin", ADMIN_PASS);
        String mgrPass = "ManagerPass2026!";
        mvc.perform(put("/api/v1/accounts/qh-manager")
                        .header("Authorization", "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of(
                                "role", "MANAGER",
                                "region_prefix", "632626",
                                "enabled", true,
                                "password", mgrPass))))
                .andExpect(status().isOk());

        String mgrToken = login("qh-manager", mgrPass);

        String okCsv = "业务编码,描述\n" + QINGHAI_PREFIX + "1010301001,200平方米\n";
        mvc.perform(multipart("/api/v1/ingest/requests/excel")
                        .file(new MockMultipartFile("file", "ok.csv", "text/csv", okCsv.getBytes(StandardCharsets.UTF_8)))
                        .param("request_no", "MGR-OK-01")
                        .header("Authorization", "Bearer " + mgrToken))
                .andExpect(status().isAccepted());
        ingest.processNextBatch();

        mvc.perform(get("/api/v1/ingest/requests/MGR-OK-01")
                        .header("Authorization", "Bearer " + mgrToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total_count").value(1));

        mvc.perform(get("/api/v1/ingest/requests")
                        .header("Authorization", "Bearer " + mgrToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data[?(@.request_no=='MGR-OK-01')]").isNotEmpty());

        String forbiddenCsv = "业务编码,描述\n" + BEIJING_PREFIX + "1010301001,200平方米\n";
        mvc.perform(multipart("/api/v1/ingest/requests/excel")
                        .file(new MockMultipartFile("file", "bad.csv", "text/csv", forbiddenCsv.getBytes(StandardCharsets.UTF_8)))
                        .param("request_no", "MGR-BAD-01")
                        .header("Authorization", "Bearer " + mgrToken))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("FORBIDDEN"));
    }

    @Test
    @DisplayName("DEF-04 & DEF-08 回归：实时与归档互斥、调大窗口立即重新激活、登录失败记录脱敏审计事件")
    void enforcesLiveArchiveExclusionAndSanitizedAuditEvents() throws Exception {
        String adminToken = login("course-admin", ADMIN_PASS);
        String oldCode = QINGHAI_PREFIX + "1010305001";
        String oldTime = OffsetDateTime.now(ZoneOffset.ofHours(8)).minusDays(45).toString();
        var batch = Map.of(
                "request_no", "UT-ARCHIVE-01",
                "items", java.util.List.of(
                        Map.of("line_no", 1, "business_code", oldCode, "description", "88平方米", "observed_at", oldTime)
                )
        );
        mvc.perform(post("/api/v1/ingest/requests")
                        .header("X-MSHD-Key", PROVIDER_KEY)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(batch)))
                .andExpect(status().isAccepted());
        ingest.processNextBatch();

        mvc.perform(post("/api/v1/archive/run").header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isOk());

        String archived = mvc.perform(get("/api/v1/records")
                        .param("mode", "archive")
                        .param("disaster_type_code", "305")
                        .header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        assertThat(json.readTree(archived).path("data").path("total").asInt()).isGreaterThanOrEqualTo(1);

        mvc.perform(put("/api/v1/policy")
                        .header("Authorization", "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"live_days\":60}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.reactivated_count").value(1));

        String nowLive = mvc.perform(get("/api/v1/records")
                        .param("mode", "live")
                        .param("disaster_type_code", "305")
                        .header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        assertThat(json.readTree(nowLive).path("data").path("total").asInt()).isGreaterThanOrEqualTo(1);

        // Trigger a failed login and verify sanitized audit event
        mvc.perform(post("/api/v1/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"username\":\"course-admin\",\"password\":\"WrongSecret999!\"}"))
                .andExpect(status().isUnauthorized());

        String eventsJson = mvc.perform(get("/api/v1/events").param("limit", "20")
                        .header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        assertThat(eventsJson).contains("LOGIN_FAILED");
        assertThat(eventsJson).doesNotContain("WrongSecret999!");

        // Restore policy window back to 30 days
        mvc.perform(put("/api/v1/policy")
                        .header("Authorization", "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"live_days\":30}"))
                .andExpect(status().isOk());
    }

    private String login(String username, String password) throws Exception {
        String response = mvc.perform(post("/api/v1/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("username", username, "password", password))))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        return json.readTree(response).path("data").path("token").asText();
    }

    private static JsonNode findStat(JsonNode rows, String type, String indicator) {
        for (JsonNode row : rows) {
            if (type.equals(row.path("disaster_type").asText()) && indicator.equals(row.path("indicator").asText())) {
                return row;
            }
        }
        return null;
    }
}
