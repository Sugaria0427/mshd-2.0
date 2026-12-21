package cn.edu.bupt.mshd;

import cn.edu.bupt.mshd.CourseAuth.Access;
import com.fasterxml.jackson.databind.JsonNode;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

@Service
class OutputWorkflow {
    private final JdbcTemplate db;
    private final DeliverySettings settings;
    private final RecordWorkflow records;
    private static final int SIZE=200;

    @org.springframework.scheduling.annotation.Scheduled(
            fixedDelayString = "${mshd.output-scan-ms:60000}",
            initialDelayString = "${mshd.output-scan-initial-delay-ms:60000}"
    )
    public void expireUnconfirmed() {
        db.update("""
                UPDATE output_batch SET state='FAILED',failure_reason='接收确认超过 10 分钟'
                WHERE state='SENT' AND sent_at<?
                """,DeliverySettings.now().minusMinutes(10));
    }

    OutputWorkflow(JdbcTemplate db,DeliverySettings settings,RecordWorkflow records){
        this.db=db;
        this.settings=settings;
        this.records=records;
    }

    @Transactional(isolation=Isolation.REPEATABLE_READ)
    public Map<String,Object> create(Access access,JsonNode payload) {
        String no=DeliverySettings.required(payload,"request_no",64);
        if (!no.matches("[A-Za-z0-9_-][A-Za-z0-9._-]{0,63}")) throw ApiProblem.invalid("请求编号无效");
        var filter=new TreeMap<String,String>();
        var allowed=List.of("mode","recent","event_id","region_prefix","source_code","carrier_code",
                "disaster_type_code","indicator_code","quality_status","effective_from","effective_to");
        JsonNode input=payload.path("filter");
        if (!input.isMissingNode() && !input.isObject()) throw ApiProblem.invalid("filter 须为对象");
        input.fields().forEachRemaining(pair->{
            if (!allowed.contains(pair.getKey())||!pair.getValue().isTextual())
                throw ApiProblem.invalid("无效的输出筛选项 "+pair.getKey());
            filter.put(pair.getKey(),pair.getValue().asText());
        });
        filter.putIfAbsent("mode","live");
        String region=filter.get("region_prefix"),event=filter.get("event_id");
        if ((access.region()!=null && region!=null && !region.startsWith(access.region())
                && !access.region().startsWith(region)) ||
                (access.event()!=null && event!=null && !access.event().equals(event))) {
            throw ApiProblem.forbidden(access.user(), "筛选条件超出授权范围");
        }
        String receiver=payload.path("receiver").asText(access.user());
        if (receiver.isBlank()||receiver.length()>100) throw ApiProblem.invalid("接收方无效");
        String serialized=settings.encode(Map.of("receiver",receiver,"filter",filter));
        var prior=db.queryForList("SELECT filter FROM output_request WHERE requester=? AND request_no=?",
                String.class,access.user(),no);
        if (!prior.isEmpty()) {
            if (!prior.get(0).equals(serialized)) throw RecordWorkflow.conflict("同号输出请求参数发生变化");
            return status(access,no);
        }
        var rawList = records.collect(access, filter, 5000);
        var list = rawList.stream().map(node -> {
            if (node instanceof com.fasterxml.jackson.databind.node.ObjectNode obj && obj.hasNonNull("media_name")) {
                var copy = obj.deepCopy();
                copy.put("media_ref", "/api/v1/records/" + copy.path("record_id").asLong()
                        + "/versions/" + copy.path("version_no").asInt() + "/media");
                return (JsonNode) copy;
            }
            return node;
        }).toList();
        try {
            db.update("INSERT INTO output_request(requester,request_no,filter,created_at) VALUES (?,?,?,?)",
                    access.user(),no,serialized,DeliverySettings.now());
        } catch(org.springframework.dao.DuplicateKeyException e) {
            throw RecordWorkflow.conflict("同号输出请求正在提交，请读取原请求结果");
        }
        for (int start=0;start<list.size();start+=SIZE) {
            db.update("""
                    INSERT INTO output_batch(requester,request_no,batch_no,payload,state,attempts)
                    VALUES (?,?,?,?,'READY',0)
                    """,access.user(),no,start/SIZE+1,settings.encode(list.subList(start,Math.min(start+SIZE,list.size()))));
        }
        settings.event(access.user(),"OUTPUT_SNAPSHOT",no,no,"SUCCESS",Map.of("count",list.size(),"receiver",receiver));
        return status(access,no);
    }

    Map<String,Object> status(Access access,String no) {
        var request=db.query("""
                SELECT filter,created_at FROM output_request WHERE requester=? AND request_no=?
                """,(r,n)->{
            var created = r.getObject(2, OffsetDateTime.class);
            Map<String,Object> meta = new java.util.LinkedHashMap<>();
            meta.put("criteria", settings.document(r.getString(1)));
            meta.put("created_at", created == null ? null : created.toString());
            return meta;
        },access.user(),no);
        if (request.isEmpty()) throw RecordWorkflow.notFound("输出请求不存在");
        var batches=db.query("""
                SELECT batch_no,state,attempts,failure_reason,sent_at,payload FROM output_batch
                WHERE requester=? AND request_no=? ORDER BY batch_no
                """,(r,n)->{
            var sent = r.getObject(5, OffsetDateTime.class);
            Map<String,Object> row=new java.util.LinkedHashMap<>();
            row.put("batch_no",r.getInt(1));row.put("state",r.getString(2));row.put("attempts",r.getInt(3));
            row.put("failure_reason",r.getString(4));row.put("sent_at",sent == null ? null : sent.toString());
            row.put("item_count",settings.document(r.getString(6)).size());
            return row;
        },access.user(),no);
        return Map.of("request_no",no,"request",request.get(0),"batch_size",SIZE,"batches",batches,
                "total_count",batches.stream().mapToInt(x->(Integer)x.get("item_count")).sum());
    }

    List<Map<String, Object>> listRequests(Access access, int limit) {
        int clamped = Math.max(1, Math.min(limit, 100));
        var rows = db.query("""
                SELECT request_no, filter, created_at FROM output_request
                WHERE requester = ? ORDER BY created_at DESC, request_no DESC LIMIT ?
                """, (r, n) -> {
            var created = r.getObject(3, OffsetDateTime.class);
            Map<String, Object> m = new java.util.LinkedHashMap<>();
            m.put("request_no", r.getString(1));
            m.put("criteria", settings.document(r.getString(2)));
            m.put("created_at", created == null ? null : created.toString());
            return m;
        }, access.user(), clamped);
        for (var row : rows) {
            String no = (String) row.get("request_no");
            var batches = db.query("""
                    SELECT state, payload FROM output_batch WHERE requester = ? AND request_no = ?
                    """, (r, n) -> new Batch(r.getString(1), settings.document(r.getString(2))), access.user(), no);
            int total = batches.stream().mapToInt(b -> b.payload().size()).sum();
            long ack = batches.stream().filter(b -> "ACKNOWLEDGED".equals(b.state())).count();
            long failed = batches.stream().filter(b -> "FAILED".equals(b.state())).count();
            row.put("batch_count", batches.size());
            row.put("total_count", total);
            row.put("acknowledged_batches", ack);
            row.put("failed_batches", failed);
        }
        return rows;
    }

    @Transactional
    public Map<String,Object> fetch(Access access,String no,int number) {
        var batch=load(access,no,number,true);
        if ("FAILED".equals(batch.state())) throw RecordWorkflow.conflict("批次已失败，请先重试");
        if ("READY".equals(batch.state())) {
            db.update("""
                    UPDATE output_batch SET state='SENT',attempts=attempts+1,sent_at=?
                    WHERE requester=? AND request_no=? AND batch_no=?
                    """,DeliverySettings.now(),access.user(),no,number);
        }
        return Map.of("batch_no",number,"record_count",batch.payload().size(),"records",batch.payload());
    }

    @Transactional
    public Map<String,Object> transition(Access access,String no,int number,String operation,JsonNode payload) {
        var batch=load(access,no,number,true);
        String next=switch(operation) {
            case "ack" -> "ACKNOWLEDGED";
            case "fail" -> "FAILED";
            case "retry" -> "READY";
            default -> throw RecordWorkflow.notFound("未知的批次操作");
        };
        if (batch.state().equals(next)) return status(access,no);
        String expected=operation.equals("retry")?"FAILED":"SENT";
        if (!expected.equals(batch.state())) throw RecordWorkflow.conflict("当前批次状态不允许该操作");
        String reason=operation.equals("fail")?DeliverySettings.required(payload,"reason",240):null;
        db.update("""
                UPDATE output_batch SET state=?,failure_reason=? WHERE requester=? AND request_no=? AND batch_no=?
                """,next,reason,access.user(),no,number);
        settings.event(access.user(),"OUTPUT_"+operation.toUpperCase(java.util.Locale.ROOT),no+"/"+number,
                no,operation.equals("fail")?"FAILED":"SUCCESS",
                reason==null?Map.of("state",next):Map.of("state",next,"reason",reason));
        return status(access,no);
    }

    private Batch load(Access access,String no,int number,boolean lock) {
        var row=db.query("""
                SELECT state,payload FROM output_batch WHERE requester=? AND request_no=? AND batch_no=?
                """+(lock?" FOR UPDATE":""),(r,n)->new Batch(r.getString(1),settings.document(r.getString(2))),
                access.user(),no,number).stream().findFirst().orElseThrow(()->RecordWorkflow.notFound("输出批次不存在"));
        for (var record:row.payload()) access.check(record.path("business_code").asText());
        return row;
    }

    private record Batch(String state,JsonNode payload){}
}
