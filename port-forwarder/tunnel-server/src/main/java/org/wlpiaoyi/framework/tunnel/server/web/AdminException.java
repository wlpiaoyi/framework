package org.wlpiaoyi.framework.tunnel.server.web;

/**
 * 管理接口的业务失败。由 HTTP 层转换成统一 JSON 响应，不把内部堆栈回给调用方。
 */
final class AdminException extends RuntimeException {
    private final int code;
    private final int httpStatus;

    AdminException(int code, int httpStatus, String message) {
        super(message);
        this.code = code;
        this.httpStatus = httpStatus;
    }

    int code() {
        return code;
    }

    int httpStatus() {
        return httpStatus;
    }

    static AdminException badRequest(String message) {
        return new AdminException(40000, 400, message);
    }

    static AdminException unauthorized() {
        return new AdminException(40100, 401, "unauthorized");
    }

    static AdminException loginFailed() {
        return new AdminException(40100, 401, "invalid username or password");
    }

    static AdminException notFound(String message) {
        return new AdminException(40400, 404, message);
    }

    static AdminException locked() {
        return new AdminException(42900, 429, "login temporarily locked");
    }

    static AdminException serverError(String message) {
        return new AdminException(50000, 500, message);
    }
}
