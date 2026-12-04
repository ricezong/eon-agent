package cn.kong.eon.file;

import java.time.Instant;

/**
 * 工作区目录项；size/contentType 对目录为 0/null。
 */
public record FileEntryDto(String name, String path, boolean directory, long size,
                           Instant lastModified, String contentType) {
}
