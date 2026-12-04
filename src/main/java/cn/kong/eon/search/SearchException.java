package cn.kong.eon.search;

/**
 * 检索失败：HTTP 错误、API 业务错误或响应解析失败统一归此异常，消息可直接回填模型。
 */
public class SearchException extends RuntimeException {

    public SearchException(String message) {
        super(message);
    }

    public SearchException(String message, Throwable cause) {
        super(message, cause);
    }
}