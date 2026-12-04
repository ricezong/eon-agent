package cn.kong.eon.chat.dto;

/**
 * run 受理响应；客户端用 stream_url 打开会话 SSE。
 */
public record ChatAccepted(String sessionId, String streamUrl, String title) {
}
