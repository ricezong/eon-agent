package cn.kong.eon.file;

import cn.kong.eon.web.ApiException;
import cn.kong.eon.session.SessionGuard;
import cn.kong.eon.storage.artifact.PathWorkspace;
import org.springframework.core.io.InputStreamResource;
import org.springframework.core.io.Resource;
import cn.kong.eon.file.MediaTypes;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.time.Instant;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.stream.Stream;

/**
 * 会话文件访问：归属校验、只读工作区、文本预览与原始流。
 */
@Service
public class FileService {

    private static final int PREVIEW_BYTES = 200 * 1024;
    private static final int MAX_LIST_ENTRIES = 1_000;

    private final SessionGuard guard;
    private final PathWorkspace workspace;

    public FileService(SessionGuard guard, PathWorkspace workspace) {
        this.guard = guard;
        this.workspace = workspace;
    }

    public List<FileEntryDto> list(String userId, String sessionId, String path) {
        guard.require(userId, sessionId);
        // 根视图只暴露双根目录；转录/快照/tool_results 等内部文件不入文件接口
        if (path == null || path.isBlank() || ".".equals(path) || "/".equals(path)) {
            return List.of(entry(sessionId, workspace.downloadDir(sessionId)),
                    entry(sessionId, workspace.uploadDir(sessionId)));
        }
        Path dir = resolveDirectory(sessionId, path);
        try (Stream<Path> children = Files.list(dir)) {
            return children
                    .filter(child -> !Files.isSymbolicLink(child))
                    .sorted(Comparator
                            .comparing((Path child) -> !Files.isDirectory(child))
                            .thenComparing(child -> child.getFileName().toString()
                                    .toLowerCase(Locale.ROOT)))
                    .limit(MAX_LIST_ENTRIES)
                    .map(child -> entry(sessionId, child))
                    .toList();
        } catch (IOException e) {
            throw ApiException.notFound("file_not_found", "目录不存在");
        }
    }

    public FileMetaDto meta(String userId, String sessionId, String path) {
        guard.require(userId, sessionId);
        Path file = resolve(sessionId, path);
        if (!Files.isRegularFile(file)) {
            throw ApiException.notFound("file_not_found", "文件不存在");
        }
        try {
            return new FileMetaDto(path, Files.size(file), modified(file), contentType(file));
        } catch (IOException e) {
            throw ApiException.notFound("file_not_found", "文件不存在");
        }
    }

    public FileContentDto content(String userId, String sessionId, String path) {
        guard.require(userId, sessionId);
        Path file = resolve(sessionId, path);
        if (!Files.isRegularFile(file)) {
            throw ApiException.notFound("file_not_found", "文件不存在");
        }
        try {
            long size = Files.size(file);
            byte[] bytes;
            try (InputStream input = Files.newInputStream(file)) {
                bytes = input.readNBytes(PREVIEW_BYTES + 1);
            }
            boolean truncated = bytes.length > PREVIEW_BYTES;
            if (truncated) {
                bytes = Arrays.copyOf(bytes, PREVIEW_BYTES);
            }
            for (byte value : bytes) {
                if (value == 0) {
                    throw ApiException.badRequest("bad_request", "二进制文件不支持文本预览");
                }
            }
            return new FileContentDto(path, new String(bytes, StandardCharsets.UTF_8), truncated, size);
        } catch (ApiException e) {
            throw e;
        } catch (IOException e) {
            throw ApiException.notFound("file_not_found", "文件不存在");
        }
    }

    public RawFile rawWithMeta(String userId, String sessionId, String path) {
        guard.require(userId, sessionId);
        Path file = resolve(sessionId, path);
        if (!Files.isRegularFile(file)) {
            throw ApiException.notFound("file_not_found", "文件不存在");
        }
        try {
            String type = contentType(file);
            long size = Files.size(file);
            return new RawFile(new InputStreamResource(Files.newInputStream(file)), type, size);
        } catch (IOException e) {
            throw ApiException.notFound("file_not_found", "文件不存在");
        }
    }

    public record RawFile(Resource resource, String contentType, long size) {
    }

    private Path resolve(String sessionId, String path) {
        try {
            return workspace.resolve(sessionId, path);
        } catch (IllegalArgumentException e) {
            throw ApiException.notFound("file_not_found", "文件不存在");
        }
    }

    private Path resolveDirectory(String sessionId, String path) {
        Path dir = resolve(sessionId, path);
        if (!Files.isDirectory(dir)) {
            throw ApiException.notFound("file_not_found", "目录不存在");
        }
        return dir;
    }

    private FileEntryDto entry(String sessionId, Path child) {
        boolean directory = Files.isDirectory(child);
        long size = 0;
        Instant modified = Instant.EPOCH;
        String contentType = null;
        try {
            if (!directory) {
                size = Files.size(child);
            }
            modified = modified(child);
            if (!directory) {
                contentType = contentType(child);
            }
        } catch (IOException ignored) {
            // 列表项在扫描后被删除时仍返回可识别条目，详情接口会再次校验
        }
        String path = workspace.relativize(sessionId, child);
        return new FileEntryDto(child.getFileName().toString(), path, directory, size,
                modified, contentType);
    }

    private static String contentType(Path file) {
        return MediaTypes.probe(file);
    }

    private static Instant modified(Path file) {
        try {
            FileTime time = Files.getLastModifiedTime(file);
            return time.toInstant();
        } catch (IOException e) {
            return Instant.EPOCH;
        }
    }
}
