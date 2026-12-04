package cn.kong.eon.chat.upload;

/** 发送前上传返回的内容引用（path 为工作区相对路径，前端凭此拼 raw URL 与按引用发送）。 */
public record UploadRefDto(String sessionId, String path, String kind, String mediaType, long size, String name) {
}