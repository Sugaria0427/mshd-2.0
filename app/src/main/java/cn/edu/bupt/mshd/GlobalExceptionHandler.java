package cn.edu.bupt.mshd;

import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.HttpMediaTypeNotSupportedException;
import org.springframework.web.HttpRequestMethodNotSupportedException;
import org.springframework.web.bind.MissingRequestHeaderException;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.multipart.MaxUploadSizeExceededException;
import org.springframework.web.multipart.support.MissingServletRequestPartException;

@RestControllerAdvice
class GlobalExceptionHandler {
    private static final Logger LOG = LoggerFactory.getLogger(GlobalExceptionHandler.class);

    @ExceptionHandler(ApiProblem.class)
    ResponseEntity<ApiEnvelope> handleProblem(ApiProblem problem) {
        return ApiEnvelope.respond(problem.status, problem.code, problem.getMessage(), null);
    }

    @ExceptionHandler(MissingRequestHeaderException.class)
    ResponseEntity<ApiEnvelope> handleMissingHeader(MissingRequestHeaderException e) {
        if (HttpHeaders.AUTHORIZATION.equalsIgnoreCase(e.getHeaderName())
                || "X-MSHD-Key".equalsIgnoreCase(e.getHeaderName())) {
            return handleProblem(ApiProblem.unauthorized());
        }
        return handleProblem(ApiProblem.invalid("缺少必填请求头：" + e.getHeaderName()));
    }

    @ExceptionHandler({
        HttpMessageNotReadableException.class,
        MissingServletRequestPartException.class,
        MissingServletRequestParameterException.class,
        MethodArgumentTypeMismatchException.class
    })
    ResponseEntity<ApiEnvelope> handleMalformed(Exception e) {
        return handleProblem(ApiProblem.invalid("请求体或必填参数格式有误"));
    }

    @ExceptionHandler(MaxUploadSizeExceededException.class)
    ResponseEntity<ApiEnvelope> handleFileTooLarge(MaxUploadSizeExceededException e) {
        return ApiEnvelope.respond(HttpStatus.PAYLOAD_TOO_LARGE, "PAYLOAD_TOO_LARGE", "上传文件不能超过 5 MB", null);
    }

    @ExceptionHandler(HttpRequestMethodNotSupportedException.class)
    ResponseEntity<ApiEnvelope> handleMethodNotAllowed(HttpRequestMethodNotSupportedException e) {
        return ApiEnvelope.respond(HttpStatus.METHOD_NOT_ALLOWED, "METHOD_NOT_ALLOWED", "不支持的 HTTP 请求方法", null);
    }

    @ExceptionHandler(HttpMediaTypeNotSupportedException.class)
    ResponseEntity<ApiEnvelope> handleMediaTypeNotSupported(HttpMediaTypeNotSupportedException e) {
        return ApiEnvelope.respond(HttpStatus.UNSUPPORTED_MEDIA_TYPE, "UNSUPPORTED_MEDIA_TYPE", "不支持的请求内容类型", null);
    }

    @ExceptionHandler(Exception.class)
    ResponseEntity<ApiEnvelope> handleUnexpected(Exception e) {
        String requestId = UUID.randomUUID().toString();
        LOG.error("Unhandled API exception [request_id={}]", requestId, e);
        return ApiEnvelope.respondWithId(requestId, HttpStatus.INTERNAL_SERVER_ERROR, "INTERNAL_ERROR",
                "服务内部异常，请凭 request_id 排查日志", null);
    }
}
