package cn.edu.bupt.mshd;

import com.fasterxml.jackson.databind.JsonNode;
import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Map;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1")
class OperationsApi {
    private static final DateTimeFormatter QUAKE_OUT = DateTimeFormatter.ofPattern("uuuuMMddHHmmss", java.util.Locale.ROOT);

    private final CourseAuth auth;
    private final RecordWorkflow workflow;
    private final RegionDictionary regions;
    private final TextCodec codec;
    private final DeliverySettings settings;
    private final AuditService audit;
    private final BackupService backups;

    OperationsApi(CourseAuth auth, RecordWorkflow workflow, RegionDictionary regions, TextCodec codec,
                  DeliverySettings settings, AuditService audit, BackupService backups) {
        this.auth = auth;
        this.workflow = workflow;
        this.regions = regions;
        this.codec = codec;
        this.settings = settings;
        this.audit = audit;
        this.backups = backups;
    }

    @GetMapping("/overview")
    ResponseEntity<ApiEnvelope> overview(@RequestHeader(HttpHeaders.AUTHORIZATION) String bearer,
                                         @RequestParam(name = "mode", defaultValue = "all") String mode) {
        var access = auth.require(bearer, "ADMIN", "MANAGER", "ANALYST");
        return ApiEnvelope.ok("态势总览查询完成", workflow.overview(access, mode));
    }

    @GetMapping("/records/export")
    ResponseEntity<ByteArrayResource> exportRecords(@RequestHeader(HttpHeaders.AUTHORIZATION) String bearer,
                                                    @RequestParam Map<String, String> params) {
        var access = auth.require(bearer, "ADMIN", "MANAGER", "ANALYST");
        String format = params.getOrDefault("format", "csv").strip().toLowerCase(java.util.Locale.ROOT);
        var filter = new java.util.HashMap<>(params);
        filter.remove("format");
        if ("xlsx".equals(format)) {
            byte[] bytes = workflow.exportXlsx(access, filter);
            audit.record(access.user(), "RECORD_EXPORT", "xlsx", null, "SUCCESS",
                    Map.of("format", "xlsx", "filter", filter));
            return ResponseEntity.ok()
                    .contentType(MediaType.parseMediaType(
                            "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"))
                    .header(HttpHeaders.CACHE_CONTROL, "private, no-store")
                    .header(HttpHeaders.CONTENT_DISPOSITION,
                            ContentDisposition.attachment().filename("MSHD2.0-decoded-records.xlsx", StandardCharsets.UTF_8).build().toString())
                    .body(new ByteArrayResource(bytes));
        }
        if (!"csv".equals(format)) {
            throw ApiProblem.invalid("export format 仅支持 csv 或 xlsx");
        }
        byte[] bytes = workflow.exportCsv(access, filter).getBytes(StandardCharsets.UTF_8);
        audit.record(access.user(), "RECORD_EXPORT", "csv", null, "SUCCESS",
                Map.of("format", "csv", "filter", filter));
        return ResponseEntity.ok()
                .contentType(new MediaType("text", "csv", StandardCharsets.UTF_8))
                .header(HttpHeaders.CACHE_CONTROL, "private, no-store")
                .header(HttpHeaders.CONTENT_DISPOSITION,
                        ContentDisposition.attachment().filename("MSHD2.0-decoded-records.csv", StandardCharsets.UTF_8).build().toString())
                .body(new ByteArrayResource(bytes));
    }

    @GetMapping("/regions/children")
    ResponseEntity<ApiEnvelope> regionChildren(@RequestHeader(HttpHeaders.AUTHORIZATION) String bearer,
                                               @RequestParam(name = "parent", defaultValue = "") String parent) {
        auth.require(bearer, "ADMIN", "MANAGER", "ANALYST", "REQUESTER");
        return ApiEnvelope.ok("行政区级联查询完成", regions.children(parent));
    }

    @GetMapping("/regions/search")
    ResponseEntity<ApiEnvelope> regionSearch(@RequestHeader(HttpHeaders.AUTHORIZATION) String bearer,
                                             @RequestParam(name = "q", defaultValue = "") String query,
                                             @RequestParam(name = "limit", defaultValue = "30") int limit) {
        auth.require(bearer, "ADMIN", "MANAGER", "ANALYST", "REQUESTER");
        return ApiEnvelope.ok("行政区检索完成", regions.search(query, limit));
    }

    @GetMapping("/dictionaries/current")
    ResponseEntity<ApiEnvelope> currentDictionary(@RequestHeader(HttpHeaders.AUTHORIZATION) String bearer) {
        auth.require(bearer, "ADMIN", "MANAGER", "ANALYST", "REQUESTER");
        long version = settings.currentVersion();
        var data = codec.catalog(version);
        data.put("releases", settings.revisions());
        return ApiEnvelope.ok("当前字典快照", data);
    }

    @PostMapping("/dictionaries/rollback")
    ResponseEntity<ApiEnvelope> rollbackDictionary(@RequestHeader(HttpHeaders.AUTHORIZATION) String bearer,
                                                   @RequestBody JsonNode body) {
        var admin = auth.require(bearer, "ADMIN");
        if (!body.path("target_version").isIntegralNumber() || !body.path("target_version").canConvertToLong()) {
            throw ApiProblem.invalid("target_version 须为整数");
        }
        return ApiEnvelope.ok("字典版本已回退",
                settings.rollbackDictionary(admin.user(), body.path("target_version").asLong()));
    }

    @PostMapping("/codec/inspect")
    ResponseEntity<ApiEnvelope> inspectCode(@RequestHeader(HttpHeaders.AUTHORIZATION) String bearer,
                                            @RequestBody JsonNode body) {
        auth.require(bearer, "ADMIN", "MANAGER", "ANALYST", "REQUESTER");
        String code = body.path("business_code").textValue();
        if (code == null || code.isBlank()) {
            code = assembleCode(body);
        }
        String value = body.path("indicator_value").isTextual() ? body.path("indicator_value").asText() : null;
        String unit = body.path("unit").isTextual() ? body.path("unit").asText() : null;
        String description = body.path("description").isTextual() ? body.path("description").asText() : null;
        String carrierOverride = body.path("file_carrier").isTextual() ? body.path("file_carrier").asText() : null;
        long dictVersion = body.path("dictionary_version").isIntegralNumber()
                ? body.path("dictionary_version").asLong() : settings.currentVersion();
        return ApiEnvelope.ok("编码检验完成",
                codec.inspect(code.strip(), value, unit, description, DeliverySettings.now(), dictVersion, carrierOverride));
    }

    private static String assembleCode(JsonNode body) {
        String region = digits(body, "region_code", 12);
        String quakeRaw = body.path("quake_time").asText("").strip();
        String quake14;
        if (quakeRaw.matches("[0-9]{14}")) {
            quake14 = quakeRaw;
        } else {
            try {
                String normalized = quakeRaw.replace(' ', 'T');
                if (normalized.length() == 16) normalized = normalized + ":00";
                quake14 = LocalDateTime.parse(normalized).format(QUAKE_OUT);
                if (!quake14.matches("[0-9]{14}")) {
                    throw ApiProblem.invalid("quake_time 年份须为 4 位数字");
                }
            } catch (java.time.DateTimeException e) {
                throw ApiProblem.invalid("quake_time 须为 14 位数字（yyyyMMddHHmmss）或 ISO 时间");
            }
        }
        String source = digits(body, "source_code", 3);
        String carrier = digits(body, "carrier_code", 1);
        String disasterType = digits(body, "disaster_type_code", 3);
        String indicator = digits(body, "indicator_code", 3);
        return region + quake14 + source + carrier + disasterType + indicator;
    }

    private static String digits(JsonNode body, String field, int width) {
        String value = body.path(field).asText("").strip();
        if (value.length() != width || !value.matches("[0-9]+")) {
            throw ApiProblem.invalid(field + " 须为 " + width + " 位 ASCII 数字");
        }
        return value;
    }

    @GetMapping("/audit/events")
    ResponseEntity<ApiEnvelope> queryAudit(@RequestHeader(HttpHeaders.AUTHORIZATION) String bearer,
                                           @RequestParam Map<String, String> params) {
        auth.requireAdmin(bearer);
        return ApiEnvelope.ok("审计日志查询完成", audit.query(params));
    }

    @GetMapping("/audit/events/export")
    ResponseEntity<ByteArrayResource> exportAudit(@RequestHeader(HttpHeaders.AUTHORIZATION) String bearer,
                                                  @RequestParam Map<String, String> params) {
        var admin = auth.require(bearer, "ADMIN");
        byte[] bytes = audit.exportCsv(params).getBytes(StandardCharsets.UTF_8);
        audit.record(admin.user(), "AUDIT_EXPORT", "csv", null, "SUCCESS", Map.of("filter", params));
        return ResponseEntity.ok()
                .contentType(new MediaType("text", "csv", StandardCharsets.UTF_8))
                .header(HttpHeaders.CACHE_CONTROL, "private, no-store")
                .header(HttpHeaders.CONTENT_DISPOSITION,
                        ContentDisposition.attachment().filename("MSHD2.0-audit-log.csv", StandardCharsets.UTF_8).build().toString())
                .body(new ByteArrayResource(bytes));
    }

    @GetMapping("/backups")
    ResponseEntity<ApiEnvelope> listBackups(@RequestHeader(HttpHeaders.AUTHORIZATION) String bearer) {
        auth.requireAdmin(bearer);
        return ApiEnvelope.ok("备份清单查询完成", backups.listBackups());
    }

    @PostMapping("/backups")
    ResponseEntity<ApiEnvelope> createBackup(@RequestHeader(HttpHeaders.AUTHORIZATION) String bearer,
                                             @RequestBody(required = false) JsonNode body) {
        var admin = auth.require(bearer, "ADMIN");
        String note = body == null ? "" : body.path("note").asText("");
        return ApiEnvelope.respond(HttpStatus.CREATED, "OK", "备份创建完成",
                backups.createBackup(admin.user(), "MANUAL", note));
    }

    @PostMapping("/backups/{id}/verify")
    ResponseEntity<ApiEnvelope> verifyBackup(@RequestHeader(HttpHeaders.AUTHORIZATION) String bearer,
                                             @PathVariable long id) {
        var admin = auth.require(bearer, "ADMIN");
        return ApiEnvelope.ok("备份一致性核验完成", backups.verify(admin.user(), id));
    }

    @PostMapping("/backups/{id}/restore")
    ResponseEntity<ApiEnvelope> restoreBackup(@RequestHeader(HttpHeaders.AUTHORIZATION) String bearer,
                                              @PathVariable long id) {
        var admin = auth.require(bearer, "ADMIN");
        var outcome = backups.restore(admin.user(), id);
        if (!outcome.restored()) {
            return ApiEnvelope.respond(HttpStatus.CONFLICT, "BACKUP_CORRUPTED",
                    "备份一致性核验未通过，已终止恢复并保留原业务状态", outcome.job());
        }
        return ApiEnvelope.ok("受控恢复与一致性核验通过", outcome.job());
    }

    @GetMapping("/restores")
    ResponseEntity<ApiEnvelope> listRestores(@RequestHeader(HttpHeaders.AUTHORIZATION) String bearer) {
        auth.requireAdmin(bearer);
        return ApiEnvelope.ok("恢复核验记录查询完成", backups.listRestores());
    }
}
