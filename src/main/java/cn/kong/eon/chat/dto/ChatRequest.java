package cn.kong.eon.chat.dto;

import java.util.List;

/** 按引用受理的对话请求：文字 + 会话 + 已上传材料的相对路径列表（字节已在 upload/）。 */
public record ChatRequest(String message, String sessionId, List<String> uploads) {

    public ChatRequest {
        uploads = uploads == null ? List.of() : List.copyOf(uploads);
    }
}