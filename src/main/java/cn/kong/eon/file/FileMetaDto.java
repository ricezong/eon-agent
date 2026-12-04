package cn.kong.eon.file;

import java.time.Instant;

/**
 * 文件元信息。
 */
public record FileMetaDto(String path, long size, Instant lastModified, String contentType) {
}
