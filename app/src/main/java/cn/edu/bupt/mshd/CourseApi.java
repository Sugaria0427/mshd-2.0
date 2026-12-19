package cn.edu.bupt.mshd;

import com.fasterxml.jackson.databind.JsonNode;
import cn.edu.bupt.mshd.CourseAuth.Actor;
import cn.edu.bupt.mshd.CourseAuth.BatchCaller;
import java.util.Map;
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
import org.springframework.web.multipart.MultipartFile;

@RestController
@RequestMapping("/api/v1")
class CourseApi {
    private final CourseAuth auth;
    private final IngestService service;
    private final SpreadsheetImport spreadsheets;
    private final AuditService audit;

    CourseApi(CourseAuth auth, IngestService service, SpreadsheetImport spreadsheets, AuditService audit) {
        this.auth = auth;
        this.service = service;
        this.spreadsheets = spreadsheets;
        this.audit = audit;
    }

    @GetMapping("/health")
    ResponseEntity<ApiEnvelope> health() {
        return ApiEnvelope.ok("服务就绪", null);
    }

    @PostMapping("/auth/login")
    ResponseEntity<ApiEnvelope> login(@RequestBody JsonNode input) {
        return ApiEnvelope.ok("登录成功",
                auth.login(input.path("username").textValue(), input.path("password").textValue()));
    }

    @PostMapping("/ingest/requests")
    ResponseEntity<ApiEnvelope> ingest(@RequestHeader(name = "X-MSHD-Key", required = false) String key,
                                       @RequestBody JsonNode input) {
        auth.requireProvider(key);
        var result = service.submit(Actor.PROVIDER, input.path("request_no").textValue(), input.path("items"));
        audit.record("provider", "INGEST_SUBMIT", result.requestNo(), result.requestNo(), "SUCCESS",
                Map.of("channel", "API", "total_count", result.totalCount(), "replay", result.replay()));
        return accepted(Actor.PROVIDER, result);
    }

    @PostMapping(path = "/ingest/requests/excel", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    ResponseEntity<ApiEnvelope> upload(@RequestHeader(name = "Authorization", required = false) String bearer,
                                       @RequestHeader(name = "X-MSHD-Key", required = false) String key,
                                       @RequestParam("request_no") String requestNo,
                                       @RequestParam("file") MultipartFile file) {
        BatchCaller caller = auth.requireBatchOperator(bearer, key);
        var result = service.submit(caller, requestNo, spreadsheets.read(file));
        String actorName = caller.access() != null ? caller.access().user() : "provider";
        audit.record(actorName, "INGEST_SUBMIT", result.requestNo(), result.requestNo(), "SUCCESS",
                Map.of("channel", "SPREADSHEET", "file_name", java.util.Objects.toString(file.getOriginalFilename(), ""),
                        "total_count", result.totalCount(), "replay", result.replay()));
        return accepted(caller, result);
    }

    @GetMapping("/ingest/requests")
    ResponseEntity<ApiEnvelope> listBatches(@RequestHeader(name = "Authorization", required = false) String bearer,
                                            @RequestParam(name = "limit", defaultValue = "50") int limit) {
        var access = auth.require(bearer, "ADMIN", "MANAGER");
        return ApiEnvelope.ok("查询完成", service.listBatches(access, limit));
    }

    @GetMapping("/ingest/requests/{requestNo}")
    ResponseEntity<ApiEnvelope> batch(@RequestHeader(name = "Authorization", required = false) String bearer,
                                      @RequestHeader(name = "X-MSHD-Key", required = false) String key,
                                      @PathVariable String requestNo) {
        var result = service.result(auth.requireBatchOperator(bearer, key), requestNo);
        if (result.finishedAt() == null) {
            return ApiEnvelope.respond(HttpStatus.ACCEPTED, "ACCEPTED", "批次等待处理", result);
        }
        var status = result.failedCount() > 0 ? HttpStatus.MULTI_STATUS : HttpStatus.OK;
        return ApiEnvelope.respond(status, status == HttpStatus.OK ? "OK" : "PARTIAL_FAILURE", "批次处理完成", result);
    }

    @GetMapping("/records")
    ResponseEntity<ApiEnvelope> records(@RequestHeader(name = "Authorization", required = false) String bearer,
                                        @RequestParam Map<String, String> parameters) {
        var access = auth.require(bearer, "ADMIN", "MANAGER", "ANALYST");
        return ApiEnvelope.ok("查询完成", service.records(parameters, access));
    }

    private ResponseEntity<ApiEnvelope> accepted(Actor actor, IngestService.Acceptance result) {
        return accepted(new BatchCaller(actor, null), result);
    }

    private ResponseEntity<ApiEnvelope> accepted(BatchCaller caller, IngestService.Acceptance result) {
        if (result.replay() && "已完成".equals(result.status())) {
            var original = service.result(caller, result.requestNo());
            var status = original.failedCount() == 0 ? HttpStatus.OK : HttpStatus.MULTI_STATUS;
            return ApiEnvelope.respond(status, status == HttpStatus.OK ? "OK" : "PARTIAL_FAILURE", "返回原批次结果", original);
        }
        return ApiEnvelope.respond(HttpStatus.ACCEPTED, "ACCEPTED", "批次已受理", result);
    }
}
