package cn.kong.eon.web;

/**
 * 统一错误响应体。
 */
public record ErrorResponse(String code, String message, String requestId) {
}
