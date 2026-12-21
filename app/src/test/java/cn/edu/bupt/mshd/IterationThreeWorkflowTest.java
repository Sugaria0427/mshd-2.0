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
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import javax.imageio.ImageIO;
import org.apache.poi.ss.usermodel.CellType;
import org.apache.poi.ss.usermodel.WorkbookFactory;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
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
    "mshd.archive-delay-ms=3600000",
    "mshd.output-scan-ms=3600000",
    "mshd.backup-delay-ms=3600000",
    "mshd.backup-initial-delay-ms=3600000"
})
class IterationThreeWorkflowTest {
    private static final String ADMIN_PASS = "TestAdminPassword2026!";
    private static final String PROVIDER_KEY = "test-provider-key-2026-secret";
    private static final String QH_PREFIX = "63262620020620210522020400";
    private static final String QH_PREFIX_2 = "63262610020120210522020400";
    private static final String BJ_PREFIX = "11010100100120210522020400";

    @TempDir
    static Path tempBackupDir;

    @DynamicPropertySource
    static void registerBackupDir(DynamicPropertyRegistry registry) {
        registry.add("mshd.backup-dir", () -> tempBackupDir.toAbsolutePath().toString());
    }

    @Autowired
    private MockMvc mvc;

    @Autowired
    private ObjectMapper json;

    @Autowired
    private IngestService ingest;

    @Test
    @DisplayName("IT3-01 M11 完整审计：接入留痕、401/403 越权拒绝审计、条件检索分页与脱敏 CSV 导出（AC-18 / NFR-05）")
    void auditsIngestAndAccessDeniedWithFilteredSearchAndExport() throws Exception {
        String adminToken = login("course-admin", ADMIN_PASS);
        String analystPass = "AnalystAudit2026!";
        mvc.perform(put("/api/v1/accounts/audit-analyst")
                        .header("Authorization", "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of(
                                "role", "ANALYST", "region_prefix", "632626", "enabled", true, "password", analystPass))))
                .andExpect(status().isOk());
        String analystToken = login("audit-analyst", analystPass);

        // 1. Trigger API ingest (must be audited with request_no)
        mvc.perform(post("/api/v1/ingest/requests")
                        .header("X-MSHD-Key", PROVIDER_KEY)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of(
                                "request_no", "AUDIT-INGEST-01",
                                "items", List.of(Map.of(
                                        "line_no", 1,
                                        "business_code", QH_PREFIX + "1010302001",
                                        "description", "320平方米"))))))
                .andExpect(status().isAccepted());
        ingest.processNextBatch();

        // 2. Trigger anonymous 401 and role-forbidden 403 (must both be audited as ACCESS_DENIED)
        mvc.perform(get("/api/v1/records")).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/v1/audit/events").header("Authorization", "Bearer " + analystToken))
                .andExpect(status().isForbidden());

        // 3. Query filtered audit by request_no
        String byReq = mvc.perform(get("/api/v1/audit/events")
                        .param("request_no", "AUDIT-INGEST-01")
                        .header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        JsonNode reqData = json.readTree(byReq).path("data");
        assertThat(reqData.path("total").asLong()).isGreaterThanOrEqualTo(1L);
        assertThat(reqData.path("items").get(0).path("action").asText()).isEqualTo("INGEST_SUBMIT");

        // 4. Query filtered audit by ACCESS_DENIED & DENIED result
        String deniedJson = mvc.perform(get("/api/v1/audit/events")
                        .param("action", "ACCESS_DENIED")
                        .param("result", "DENIED")
                        .header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        JsonNode deniedItems = json.readTree(deniedJson).path("data").path("items");
        assertThat(deniedItems.size()).isGreaterThanOrEqualTo(2);
        assertThat(deniedJson).contains("audit-analyst");
        assertThat(deniedJson).doesNotContain(ADMIN_PASS).doesNotContain(analystPass).doesNotContain(PROVIDER_KEY);

        // 5. Export sanitized CSV
        String csv = mvc.perform(get("/api/v1/audit/events/export")
                        .param("action", "ACCESS_DENIED")
                        .header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        assertThat(csv).contains("日志编号,发生时间,操作者,动作");
        assertThat(csv).contains("ACCESS_DENIED");
        assertThat(csv).doesNotContain(ADMIN_PASS);
    }

    @Test
    @DisplayName("IT3-02 M12 备份恢复：分离存储备份、核验、受控恢复与损坏备份中止保护（AC-19 / AC-20 / NFR-04）")
    void backsUpVerifiesRestoresAndAbortsOnCorruptedBundle() throws Exception {
        String adminToken = login("course-admin", ADMIN_PASS);

        // Seed a text record + a PNG media record
        mvc.perform(post("/api/v1/ingest/requests")
                        .header("X-MSHD-Key", PROVIDER_KEY)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of(
                                "request_no", "BK-BASE-01",
                                "items", List.of(Map.of(
                                        "line_no", 1,
                                        "business_code", QH_PREFIX + "1010301001",
                                        "description", "420平方米"))))))
                .andExpect(status().isAccepted());
        ingest.processNextBatch();

        String mediaCode = QH_PREFIX + "1011302001";
        byte[] png = encodePng();
        mvc.perform(multipart("/api/v1/media")
                        .file(new MockMultipartFile("file", mediaCode + ".png", "image/png", png))
                        .param("metadata", json.writeValueAsString(Map.of(
                                "business_code", mediaCode,
                                "longitude", 98.21, "latitude", 34.62, "coordinate_source", "备份测试坐标")))
                        .header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isCreated());

        // 1. Create backup
        String bkResp = mvc.perform(post("/api/v1/backups")
                        .header("Authorization", "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"note\":\"iter3-baseline\"}"))
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        JsonNode bk = json.readTree(bkResp).path("data");
        long backupId = bk.path("backup_id").asLong();
        String location = bk.path("location").asText();
        assertThat(bk.path("status").asText()).isEqualTo("SUCCESS");
        assertThat(bk.path("checksum").asText()).hasSize(64);
        assertThat(bk.path("media_count").asInt()).isGreaterThanOrEqualTo(1);
        assertThat(Files.isRegularFile(Path.of(location).resolve("manifest.json"))).isTrue();
        assertThat(Files.isRegularFile(Path.of(location).resolve("snapshot.json"))).isTrue();

        // 1b. List backups endpoint must succeed with latest_rpo_seconds & last_successful_backup
        mvc.perform(get("/api/v1/backups").header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.last_successful_backup.backup_id").value(backupId))
                .andExpect(jsonPath("$.data.latest_rpo_seconds").isNumber())
                .andExpect(jsonPath("$.data.backups[0].backup_id").value(backupId));

        // 2. Dry-run verify passes with 0 diffs
        mvc.perform(post("/api/v1/backups/" + backupId + "/verify")
                        .header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.verified").value(true))
                .andExpect(jsonPath("$.data.diff_count").value(0));

        // 3. Mutate state AFTER backup (add an extra Beijing record & change policy window to 77)
        mvc.perform(put("/api/v1/policy")
                        .header("Authorization", "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"live_days\":77}"))
                .andExpect(status().isOk());
        mvc.perform(post("/api/v1/ingest/requests")
                        .header("X-MSHD-Key", PROVIDER_KEY)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of(
                                "request_no", "BK-AFTER-01",
                                "items", List.of(Map.of(
                                        "line_no", 1,
                                        "business_code", BJ_PREFIX + "1010305001",
                                        "description", "999平方米"))))))
                .andExpect(status().isAccepted());
        ingest.processNextBatch();

        // 4. Controlled restore reverts extra record & window, preserves media & identity sequence
        String restoreResp = mvc.perform(post("/api/v1/backups/" + backupId + "/restore")
                        .header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.verify_result").value("PASSED"))
                .andExpect(jsonPath("$.data.status").value("COMPLETED"))
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        assertThat(json.readTree(restoreResp).path("data").path("rto_ms").asLong()).isGreaterThanOrEqualTo(1L);

        String afterRestoreAdminToken = login("course-admin", ADMIN_PASS);
        assertThat(afterRestoreAdminToken).isNotBlank();

        mvc.perform(get("/api/v1/policy").header("Authorization", "Bearer " + afterRestoreAdminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.live_days").value(30));

        String afterRestoreBj = mvc.perform(get("/api/v1/records")
                        .param("mode", "all")
                        .param("region_prefix", "110101")
                        .param("disaster_type_code", "305")
                        .header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        assertThat(json.readTree(afterRestoreBj).path("data").path("total").asInt()).isZero();

        // Confirm identity sequences work cleanly after restore by inserting a brand-new record
        mvc.perform(post("/api/v1/ingest/requests")
                        .header("X-MSHD-Key", PROVIDER_KEY)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of(
                                "request_no", "BK-POST-INSERT-01",
                                "items", List.of(Map.of(
                                        "line_no", 1,
                                        "business_code", QH_PREFIX_2 + "1010303001",
                                        "description", "111平方米"))))))
                .andExpect(status().isAccepted());
        ingest.processNextBatch();
        mvc.perform(get("/api/v1/ingest/requests/BK-POST-INSERT-01").header("X-MSHD-Key", PROVIDER_KEY))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.success_count").value(1));

        // 5. Tamper with a media file inside the backup folder -> verify & restore MUST abort and preserve live state
        Path mediaDir = Path.of(location).resolve("media");
        try (var files = Files.list(mediaDir)) {
            Path firstMedia = files.findFirst().orElseThrow();
            Files.write(firstMedia, "corrupted-bytes".getBytes(StandardCharsets.UTF_8));
        }

        mvc.perform(post("/api/v1/backups/" + backupId + "/verify")
                        .header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.verified").value(false))
                .andExpect(jsonPath("$.data.diffs[0].category").isNotEmpty());

        mvc.perform(post("/api/v1/backups/" + backupId + "/restore")
                        .header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("BACKUP_CORRUPTED"))
                .andExpect(jsonPath("$.data.status").value("ABORTED"))
                .andExpect(jsonPath("$.data.diff_report").isNotEmpty());

        // Live post-restore record must STILL exist (pre-restore state preserved!)
        String stillIntact = mvc.perform(get("/api/v1/records")
                        .param("mode", "all")
                        .param("disaster_type_code", "303")
                        .header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        assertThat(json.readTree(stillIntact).path("data").path("total").asInt()).isGreaterThanOrEqualTo(1);
    }

    @Test
    @DisplayName("IT3-03 外部请求者授权载体引用与 HTTP Range 206 分段流播放（FR-14 / REQ-09）")
    void servesAuthorizedMediaRefAndRangeToRequesterWhileBlockingOutOfScope() throws Exception {
        String adminToken = login("course-admin", ADMIN_PASS);
        String reqPass = "RequesterPass2026!";
        mvc.perform(put("/api/v1/accounts/qh-requester")
                        .header("Authorization", "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of(
                                "role", "REQUESTER", "region_prefix", "632626", "enabled", true, "password", reqPass))))
                .andExpect(status().isOk());
        mvc.perform(put("/api/v1/accounts/bj-requester")
                        .header("Authorization", "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of(
                                "role", "REQUESTER", "region_prefix", "110101", "enabled", true, "password", reqPass))))
                .andExpect(status().isOk());

        String wavCode = QH_PREFIX + "1012203002";
        byte[] wav = new byte[]{'R', 'I', 'F', 'F', 0x24, 0, 0, 0, 'W', 'A', 'V', 'E', 'f', 'm', 't', ' ', 1, 2, 3, 4};
        mvc.perform(multipart("/api/v1/media")
                        .file(new MockMultipartFile("file", wavCode + ".wav", "audio/wav", wav))
                        .param("metadata", json.writeValueAsString(Map.of("business_code", wavCode)))
                        .header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isCreated());

        String qhToken = login("qh-requester", reqPass);
        String bjToken = login("bj-requester", reqPass);

        mvc.perform(post("/api/v1/outputs")
                        .header("Authorization", "Bearer " + qhToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of(
                                "request_no", "OUT-MEDIA-01",
                                "filter", Map.of("mode", "all", "carrier_code", "2")))))
                .andExpect(status().isCreated());

        String batchBody = mvc.perform(get("/api/v1/outputs/OUT-MEDIA-01/batches/1")
                        .header("Authorization", "Bearer " + qhToken))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        JsonNode rec = json.readTree(batchBody).path("data").path("records").get(0);
        String mediaRef = rec.path("media_ref").asText();
        assertThat(mediaRef).startsWith("/api/v1/records/").endsWith("/media");

        // Full fetch by authorized REQUESTER
        byte[] downloaded = mvc.perform(get(mediaRef).header("Authorization", "Bearer " + qhToken))
                .andExpect(status().isOk())
                .andExpect(header().string("Accept-Ranges", "bytes"))
                .andReturn().getResponse().getContentAsByteArray();
        assertThat(downloaded).isEqualTo(wav);

        // Partial Range 206 fetch
        byte[] partial = mvc.perform(get(mediaRef)
                        .header("Authorization", "Bearer " + qhToken)
                        .header("Range", "bytes=0-11"))
                .andExpect(status().isPartialContent())
                .andExpect(header().string("Content-Range", "bytes 0-11/" + wav.length))
                .andReturn().getResponse().getContentAsByteArray();
        assertThat(partial).hasSize(12);
        assertThat(new String(partial, 8, 4, StandardCharsets.ISO_8859_1)).isEqualTo("WAVE");

        // Out-of-scope Beijing REQUESTER must be denied with 403
        mvc.perform(get(mediaRef).header("Authorization", "Bearer " + bjToken))
                .andExpect(status().isForbidden());
    }

    @Test
    @DisplayName("IT3-04 总览/地图服务端聚合、受灾程度分布、解码 Excel 导出、地区五级级联、编解码助手与字典回退")
    void validatesOverviewDistributionsExportRegionsCodecAndDictRollback() throws Exception {
        String adminToken = login("course-admin", ADMIN_PASS);

        // Seed degree (non-numeric) + review + Beijing record
        mvc.perform(post("/api/v1/ingest/requests")
                        .header("X-MSHD-Key", PROVIDER_KEY)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of(
                                "request_no", "IT3-DIST-01",
                                "items", List.of(
                                        Map.of("line_no", 1, "business_code", QH_PREFIX + "1010203002", "description", "严重"),
                                        Map.of("line_no", 2, "business_code", QH_PREFIX_2 + "1010203002", "description", "中等"),
                                        Map.of("line_no", 3, "business_code", BJ_PREFIX + "1010201001", "description", "500平方米")
                                )))))
                .andExpect(status().isAccepted());
        ingest.processNextBatch();

        // 1. Overview & Map server-side aggregation
        mvc.perform(get("/api/v1/overview").param("mode", "all").header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.valid_count").isNumber())
                .andExpect(jsonPath("$.data.review_count").isNumber())
                .andExpect(jsonPath("$.data.by_major").isArray());

        String mapBody = mvc.perform(get("/api/v1/map").param("mode", "all").header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        assertThat(json.readTree(mapBody).path("data").path("province_summary")).isNotEmpty();

        // 2. Statistics includes distributions for 受灾程度 and excluded_review_count
        String statsBody = mvc.perform(get("/api/v1/statistics")
                        .param("mode", "all").param("group_by", "source")
                        .header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        JsonNode statsData = json.readTree(statsBody).path("data");
        assertThat(statsData.path("excluded_review_count").asInt()).isGreaterThanOrEqualTo(1);
        JsonNode dists = statsData.path("distributions");
        assertThat(dists).isNotEmpty();
        boolean foundDegree = false;
        for (JsonNode d : dists) {
            if ("203".equals(d.path("disaster_type").asText()) && "002".equals(d.path("indicator").asText())) {
                assertThat(d.path("counts").path("严重").asInt()).isGreaterThanOrEqualTo(1);
                assertThat(d.path("counts").path("中等").asInt()).isGreaterThanOrEqualTo(1);
                foundDegree = true;
            }
        }
        assertThat(foundDegree).isTrue();

        // 3. Major-category filter + Excel (.xlsx) export preserves 36-digit code strictly as STRING
        mvc.perform(get("/api/v1/records").param("mode", "all").param("major_code", "2")
                        .header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total").isNumber());

        byte[] xlsx = mvc.perform(get("/api/v1/records/export")
                        .param("mode", "all").param("format", "xlsx")
                        .header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsByteArray();
        try (var book = WorkbookFactory.create(new ByteArrayInputStream(xlsx))) {
            var sheet = book.getSheetAt(0);
            assertThat(sheet.getPhysicalNumberOfRows()).isGreaterThan(1);
            var codeCell = sheet.getRow(1).getCell(0);
            assertThat(codeCell.getCellType()).isEqualTo(CellType.STRING);
            assertThat(codeCell.getStringCellValue()).matches("[0-9]{36}");
        }

        // 4. 5-level region cascade & search
        mvc.perform(get("/api/v1/regions/children").param("parent", "").header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data[?(@.code=='63')]").isNotEmpty());
        mvc.perform(get("/api/v1/regions/children").param("parent", "632626200").header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data[0].code").value("632626200206"));
        mvc.perform(get("/api/v1/regions/search").param("q", "果洛新村").header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data[0].code").value("632626200206"));

        // 5. Codec assemble & inspect (read-only)
        mvc.perform(post("/api/v1/codec/inspect")
                        .header("Authorization", "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of(
                                "region_code", "632626200206",
                                "quake_time", "2021-05-22T02:04:00",
                                "source_code", "101",
                                "carrier_code", "0",
                                "disaster_type_code", "302",
                                "indicator_code", "001",
                                "description", "500平方米"))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.business_code").value(QH_PREFIX + "1010302001"))
                .andExpect(jsonPath("$.data.status").value("有效"))
                .andExpect(jsonPath("$.data.region_parts.province").value("青海省"));

        // 6. Dictionary publish v2 -> catalog sees 102 -> rollback to v1 -> catalog drops 102
        String relResp = mvc.perform(post("/api/v1/dictionaries/releases")
                        .header("Authorization", "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of(
                                "entries", List.of(Map.of("type", "source", "code", "102", "label", "临时前指分队"))))))
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        long v2 = json.readTree(relResp).path("data").path("version").asLong();

        mvc.perform(get("/api/v1/dictionaries/current").header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.version").value(v2))
                .andExpect(jsonPath("$.data.sources.102").value("临时前指分队"));

        mvc.perform(post("/api/v1/dictionaries/rollback")
                        .header("Authorization", "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"target_version\":1}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.active_version").value(1));

        String afterRollback = mvc.perform(get("/api/v1/dictionaries/current").header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        assertThat(json.readTree(afterRollback).path("data").path("version").asLong()).isEqualTo(1L);
        assertThat(json.readTree(afterRollback).path("data").path("sources").has("102")).isFalse();
    }

    @Test
    void rejectsShiftedSegmentsEvenWhenTotalLengthIsCorrect() throws Exception {
        String token = login("course-admin", ADMIN_PASS);
        mvc.perform(post("/api/v1/codec/inspect")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"region_code":"632626200206","quake_time":"20210522020400",
                                 "source_code":"10","carrier_code":"10","disaster_type_code":"302",
                                 "indicator_code":"001","description":"500平方米"}
                                """))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_PARAM"))
                .andExpect(jsonPath("$.message").value(org.hamcrest.Matchers.containsString("source_code")));
    }

    @Test
    @Transactional
    void inheritsLegacyReleasesAcrossGapsAndRespectsRollback(
            @Autowired JdbcTemplate db, @Autowired DeliverySettings settings, @Autowired TextCodec codec) {
        try {
            db.update("UPDATE delivery_policy SET active_dict_version = NULL WHERE policy_id = 1");
            db.update("DELETE FROM dictionary_release");
            settings.invalidateCache();

            String insert = "INSERT INTO dictionary_release(published_at, entries) VALUES (CURRENT_TIMESTAMP, ?)";
            db.update(insert, """
                    [{"type":"source","code":"102","label":"甲"}]
                    """);
            long first = db.queryForObject("SELECT MAX(version_id) FROM dictionary_release", Long.class);
            db.update(insert, "[]");
            db.update("DELETE FROM dictionary_release WHERE version_id > ?", first);
            db.update(insert, """
                    [{"type":"source","code":"103","label":"乙"}]
                    """);
            long second = db.queryForObject("SELECT MAX(version_id) FROM dictionary_release", Long.class);
            settings.rollbackDictionary("admin", second);
            var changes = settings.document("""
                    [{"type":"source","code":"104","label":"丙"}]
                    """);
            settings.publish("admin", changes, codec);
            assertThat(settings.overrides(settings.currentVersion()))
                    .containsEntry("source:102", "甲").containsEntry("source:103", "乙").containsEntry("source:104", "丙");
            assertThat(settings.revisions().get(1).get("base_version")).isEqualTo(first);

            settings.rollbackDictionary("admin", first);
            settings.publish("admin", changes, codec);
            assertThat(settings.overrides(settings.currentVersion()))
                    .containsEntry("source:102", "甲").containsEntry("source:104", "丙").doesNotContainKey("source:103");
        } finally {
            settings.invalidateCache();
        }
    }

    private String login(String username, String password) throws Exception {
        String response = mvc.perform(post("/api/v1/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("username", username, "password", password))))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        return json.readTree(response).path("data").path("token").asText();
    }

    private static byte[] encodePng() throws Exception {
        var img = new BufferedImage(2, 2, BufferedImage.TYPE_INT_RGB);
        var out = new ByteArrayOutputStream();
        ImageIO.write(img, "png", out);
        return out.toByteArray();
    }
}
