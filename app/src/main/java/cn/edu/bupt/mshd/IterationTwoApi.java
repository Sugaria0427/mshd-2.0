package cn.edu.bupt.mshd;

import cn.edu.bupt.mshd.CourseAuth.Access;
import cn.edu.bupt.mshd.CourseAuth.Actor;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.NullNode;
import java.io.IOException;
import java.util.Map;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

@RestController
@RequestMapping("/api/v1")
class IterationTwoApi {
    private final CourseAuth auth;
    private final DatabaseIntake database;
    private final IngestService ingest;
    private final RecordWorkflow workflow;
    private final OutputWorkflow outputs;
    private final DeliverySettings settings;
    private final TextCodec codec;
    private final ObjectMapper json;
    private final AuditService audit;

    IterationTwoApi(CourseAuth auth,DatabaseIntake database,IngestService ingest,RecordWorkflow workflow,
                    OutputWorkflow outputs,DeliverySettings settings,TextCodec codec,ObjectMapper json,AuditService audit) {
        this.auth=auth;this.database=database;this.ingest=ingest;this.workflow=workflow;
        this.outputs=outputs;this.settings=settings;this.codec=codec;this.json=json;this.audit=audit;
    }

    @PostMapping("/ingest/database")
    ResponseEntity<?> importDatabase(@RequestHeader(HttpHeaders.AUTHORIZATION) String bearer,@RequestBody JsonNode input) {
        var admin = auth.require(bearer, "ADMIN");
        String no=DeliverySettings.required(input,"request_no",64);
        var after=input.path("after_id"); var limit=input.path("limit");
        if ((!after.isMissingNode()&&(!after.isIntegralNumber()||!after.canConvertToLong()))
                || (!limit.isMissingNode()&&(!limit.isIntegralNumber()||!limit.canConvertToInt())))
            throw ApiProblem.invalid("after_id 和 limit 须为整数");
        var items=database.read(after.asLong(0),limit.asInt(100));
        if (items.isEmpty()) return ok(Map.of("count",0,"next_after_id",after.asLong(0)));
        var batch=ingest.submit(Actor.ADMIN,no,items);
        audit.record(admin.user(), "INGEST_SUBMIT", no, no, "SUCCESS",
                Map.of("channel", "DATABASE", "total_count", items.size(), "replay", batch.replay()));
        return response(HttpStatus.ACCEPTED,Map.of("request_no",no,"count",items.size(),"status",batch.status(),
                "next_after_id",items.get(items.size()-1).path("source_id").asLong()));
    }

    @GetMapping("/ingest/exceptions")
    ResponseEntity<?> exceptions(@RequestHeader(HttpHeaders.AUTHORIZATION) String bearer) {
        return ok(workflow.exceptions(editor(bearer)));
    }

    @PostMapping("/ingest/requests/{no}/items/{line}/repair")
    ResponseEntity<?> repair(@RequestHeader(HttpHeaders.AUTHORIZATION) String bearer,@PathVariable String no,
                             @PathVariable int line,@RequestBody JsonNode data) {
        return ok(workflow.repair(editor(bearer),no,line,data));
    }

    @GetMapping("/records/{id}")
    ResponseEntity<?> detail(@RequestHeader(HttpHeaders.AUTHORIZATION) String bearer,@PathVariable long id) {
        return ok(workflow.detail(reader(bearer),id));
    }

    @GetMapping("/records/{id}/versions")
    ResponseEntity<?> versions(@RequestHeader(HttpHeaders.AUTHORIZATION) String bearer,@PathVariable long id) {
        return ok(workflow.versions(reader(bearer),id));
    }

    @PostMapping("/records/{id}/corrections")
    ResponseEntity<?> correct(@RequestHeader(HttpHeaders.AUTHORIZATION) String bearer,@PathVariable long id,
                              @RequestBody JsonNode data) {
        return ok(workflow.correct(editor(bearer),id,data));
    }

    @PostMapping(value="/media",consumes=MediaType.MULTIPART_FORM_DATA_VALUE)
    ResponseEntity<?> upload(@RequestHeader(HttpHeaders.AUTHORIZATION) String bearer,
                             @RequestParam("metadata") String metadata,@RequestParam("file") MultipartFile file) {
        Access access=editor(bearer);
        try {
            var parsed=json.readTree(metadata);
            if (parsed==null || !parsed.isObject()) throw ApiProblem.invalid("metadata 必须是 JSON 对象");
            String code=DeliverySettings.required(parsed,"business_code",36);
            if (!code.matches("[0-9]{36}")) throw ApiProblem.invalid("编码必须是 36 位数字字符串");
            var item=(com.fasterxml.jackson.databind.node.ObjectNode)parsed;
            item.put("line_no",1);
            return response(HttpStatus.CREATED,workflow.upload(access,item,MediaUpload.inspect(code,file)));
        } catch(IOException e) {
            throw ApiProblem.invalid("无法读取媒体或元数据");
        }
    }

    @GetMapping("/records/{id}/versions/{version}/media")
    ResponseEntity<ByteArrayResource> media(@RequestHeader(HttpHeaders.AUTHORIZATION) String bearer,
                                    @RequestHeader(name = HttpHeaders.RANGE, required = false) String rangeHeader,
                                    @PathVariable long id,@PathVariable int version) {
        var access = auth.require(bearer, "ADMIN", "MANAGER", "ANALYST", "REQUESTER");
        var file = workflow.media(access, id, version);
        audit.record(access.user(), "MEDIA_ACCESS", id + "/v" + version, null, "SUCCESS",
                Map.of("file_name", file.name(), "role", access.role(), "range", rangeHeader != null));
        byte[] all = file.data();
        var mediaType = MediaType.parseMediaType(file.mime());
        String disposition = ContentDisposition.inline().filename(file.name()).build().toString();
        if (rangeHeader != null && rangeHeader.startsWith("bytes=") && all.length > 0) {
            String spec = rangeHeader.substring(6).split(",", 2)[0].trim();
            String[] bounds = spec.split("-", -1);
            if (bounds.length == 2) {
                try {
                    long start = bounds[0].isEmpty() ? Math.max(0, all.length - Long.parseLong(bounds[1])) : Long.parseLong(bounds[0]);
                    long end = bounds[1].isEmpty() || bounds[0].isEmpty() ? all.length - 1 : Math.min(all.length - 1, Long.parseLong(bounds[1]));
                    if (start >= 0 && start <= end && end < all.length) {
                        byte[] slice = java.util.Arrays.copyOfRange(all, (int) start, (int) end + 1);
                        return ResponseEntity.status(HttpStatus.PARTIAL_CONTENT)
                                .contentType(mediaType)
                                .contentLength(slice.length)
                                .header(HttpHeaders.ACCEPT_RANGES, "bytes")
                                .header(HttpHeaders.CONTENT_RANGE, "bytes " + start + "-" + end + "/" + all.length)
                                .header("X-Content-Type-Options", "nosniff")
                                .header(HttpHeaders.CACHE_CONTROL, "private, no-store")
                                .header(HttpHeaders.CONTENT_DISPOSITION, disposition)
                                .body(new ByteArrayResource(slice));
                    }
                    return ResponseEntity.status(HttpStatus.REQUESTED_RANGE_NOT_SATISFIABLE)
                            .header(HttpHeaders.CONTENT_RANGE, "bytes */" + all.length)
                            .build();
                } catch (NumberFormatException ignored) {
                    // Fall through to full response on malformed range.
                }
            }
        }
        return ResponseEntity.ok().contentType(mediaType)
                .contentLength(all.length)
                .header(HttpHeaders.ACCEPT_RANGES, "bytes")
                .header("X-Content-Type-Options","nosniff")
                .header(HttpHeaders.CACHE_CONTROL,"private, no-store")
                .header(HttpHeaders.CONTENT_DISPOSITION, disposition)
                .body(new ByteArrayResource(all));
    }

    @PostMapping("/archive/run")
    ResponseEntity<?> archive(@RequestHeader(HttpHeaders.AUTHORIZATION) String bearer) {
        return ok(Map.of("archived_count",workflow.archive(auth.require(bearer,"ADMIN").user())));
    }

    @PostMapping("/records/{id}/restore")
    ResponseEntity<?> restore(@RequestHeader(HttpHeaders.AUTHORIZATION) String bearer,@PathVariable long id) {
        workflow.restore(editor(bearer),id);
        return ok(Map.of("restored",true));
    }

    @GetMapping("/map")
    ResponseEntity<?> map(@RequestHeader(HttpHeaders.AUTHORIZATION) String bearer,@RequestParam Map<String,String> filter) {
        return ok(workflow.map(reader(bearer),filter));
    }

    @GetMapping("/statistics")
    ResponseEntity<?> statistics(@RequestHeader(HttpHeaders.AUTHORIZATION) String bearer,@RequestParam Map<String,String> filter) {
        return ok(workflow.statistics(reader(bearer),filter));
    }

    @GetMapping("/outputs")
    ResponseEntity<?> listOutputs(@RequestHeader(HttpHeaders.AUTHORIZATION) String bearer,
                                  @RequestParam(name = "limit", defaultValue = "50") int limit) {
        return ok(outputs.listRequests(requester(bearer), limit));
    }

    @PostMapping("/outputs")
    ResponseEntity<?> createOutput(@RequestHeader(HttpHeaders.AUTHORIZATION) String bearer,@RequestBody JsonNode data) {
        return response(HttpStatus.CREATED,outputs.create(requester(bearer),data));
    }

    @GetMapping("/outputs/{no}")
    ResponseEntity<?> outputStatus(@RequestHeader(HttpHeaders.AUTHORIZATION) String bearer,@PathVariable String no) {
        return ok(outputs.status(requester(bearer),no));
    }

    @GetMapping("/outputs/{no}/batches/{batch}")
    ResponseEntity<?> downloadBatch(@RequestHeader(HttpHeaders.AUTHORIZATION) String bearer,
                                    @PathVariable String no,@PathVariable int batch) {
        return ok(outputs.fetch(requester(bearer),no,batch));
    }

    @PostMapping("/outputs/{no}/batches/{batch}/{operation}")
    ResponseEntity<?> outputOperation(@RequestHeader(HttpHeaders.AUTHORIZATION) String bearer,
                                      @PathVariable String no,@PathVariable int batch,@PathVariable String operation,
                                      @RequestBody(required=false) JsonNode data) {
        return ok(outputs.transition(requester(bearer),no,batch,operation,data==null?NullNode.getInstance():data));
    }

    @GetMapping("/accounts")
    ResponseEntity<?> accounts(@RequestHeader(HttpHeaders.AUTHORIZATION) String bearer) {
        auth.requireAdmin(bearer);
        return ok(auth.accounts());
    }

    @PutMapping("/accounts/{username}")
    ResponseEntity<?> account(@RequestHeader(HttpHeaders.AUTHORIZATION) String bearer,
                              @PathVariable String username,@RequestBody JsonNode data) {
        auth.saveAccount(auth.require(bearer,"ADMIN").user(),username,data);
        return ok(Map.of("username",username,"saved",true));
    }

    @GetMapping("/policy")
    ResponseEntity<?> policy(@RequestHeader(HttpHeaders.AUTHORIZATION) String bearer) {
        auth.requireAdmin(bearer);
        return ok(Map.of("live_days",settings.liveDays(),"dictionary_version",settings.currentVersion(),
                "releases",settings.revisions()));
    }

    @PutMapping("/policy")
    ResponseEntity<?> policyChange(@RequestHeader(HttpHeaders.AUTHORIZATION) String bearer,@RequestBody JsonNode data) {
        if (!data.path("live_days").isIntegralNumber() || !data.path("live_days").canConvertToInt())
            throw ApiProblem.invalid("live_days 须为整数");
        return ok(settings.setWindow(auth.require(bearer,"ADMIN").user(),data.path("live_days").asInt()));
    }

    @PostMapping("/dictionaries/releases")
    ResponseEntity<?> release(@RequestHeader(HttpHeaders.AUTHORIZATION) String bearer,@RequestBody JsonNode data) {
        return response(HttpStatus.CREATED,settings.publish(auth.require(bearer,"ADMIN").user(),data.path("entries"),codec));
    }

    @GetMapping("/events")
    ResponseEntity<?> events(@RequestHeader(HttpHeaders.AUTHORIZATION) String bearer,
                             @RequestParam(name = "limit", defaultValue = "50") int limit) {
        auth.requireAdmin(bearer);
        return ok(settings.recentEvents(limit));
    }

    private Access editor(String bearer) { return auth.require(bearer, "ADMIN", "MANAGER"); }
    private Access reader(String bearer) { return auth.require(bearer, "ADMIN", "MANAGER", "ANALYST"); }
    private Access requester(String bearer) { return auth.require(bearer, "ADMIN", "REQUESTER"); }
    private ResponseEntity<ApiEnvelope> ok(Object data) { return response(HttpStatus.OK, data); }
    private ResponseEntity<ApiEnvelope> response(HttpStatus status, Object data) {
        String code = status == HttpStatus.ACCEPTED ? "ACCEPTED" : "OK";
        String message = status == HttpStatus.ACCEPTED ? "已受理" : status == HttpStatus.CREATED ? "创建成功" : "操作完成";
        return ApiEnvelope.respond(status, code, message, data);
    }
}
