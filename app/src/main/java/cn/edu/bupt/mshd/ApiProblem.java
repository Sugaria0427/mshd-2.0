package cn.edu.bupt.mshd;

import org.springframework.http.HttpStatus;

class ApiProblem extends RuntimeException {
    final HttpStatus status;
    final String code;

    ApiProblem(HttpStatus status, String code, String message) {
        super(message);
        this.status = status;
        this.code = code;
    }

    static ApiProblem invalid(String message) {
        return new ApiProblem(HttpStatus.BAD_REQUEST, "INVALID_PARAM", message);
    }

    static ApiProblem unauthorized() {
        return new ApiProblem(HttpStatus.UNAUTHORIZED, "UNAUTHORIZED", "登录或接口凭据无效");
    }
}
