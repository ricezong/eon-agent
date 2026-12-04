package cn.kong.eon.file;

/**
 * 文本预览；内容超过 200KB 时截断。
 */
public record FileContentDto(String path, String content, boolean truncated, long size) {
}
