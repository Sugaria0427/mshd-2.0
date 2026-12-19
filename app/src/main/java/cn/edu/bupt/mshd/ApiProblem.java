package cn.edu.bupt.mshd;

import org.springframework.http.HttpStatus;

class ApiProblem extends RuntimeException {
    final HttpStatus status;
    final String code;
    final String actor;

    ApiProblem(HttpStatus status, String code, String message) {
        this(status, code, message, null);
    }

    ApiProblem(HttpStatus status, String code, String message, String actor) {
        super(message);
        this.status = status;
        this.code = code;
        this.actor = actor;
    }

    static ApiProblem invalid(String message) {
        return new ApiProblem(HttpStatus.BAD_REQUEST, "INVALID_PARAM", message);
    }

    static ApiProblem unauthorized() {
        return new ApiProblem(HttpStatus.UNAUTHORIZED, "UNAUTHORIZED", "登录或接口凭据无效");
    }

    static ApiProblem forbidden(String actor, String message) {
        return new ApiProblem(HttpStatus.FORBIDDEN, "FORBIDDEN", message, actor);
    }
}
