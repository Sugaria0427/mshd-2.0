package cn.edu.bupt.mshd;

import java.util.UUID;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

record ApiEnvelope(String requestId, String code, String message, Object data) {
    static ResponseEntity<ApiEnvelope> respond(HttpStatus status, String code, String message, Object data) {
        return respondWithId(UUID.randomUUID().toString(), status, code, message, data);
    }

    static ResponseEntity<ApiEnvelope> respondWithId(String requestId, HttpStatus status, String code,
                                                     String message, Object data) {
        return ResponseEntity.status(status)
                .cacheControl(CacheControl.noStore())
                .body(new ApiEnvelope(requestId, code, message, data));
    }

    static ResponseEntity<ApiEnvelope> ok(String message, Object data) {
        return respond(HttpStatus.OK, "OK", message, data);
    }
}
