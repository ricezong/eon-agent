package cn.kong.eon.storage.artifact;

import cn.kong.agent.engine.port.store.Workspace;
import cn.kong.eon.config.EonProperties;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 工作区沙箱：唯一可写区 download/，只读系统产物 tool_results/ 不暴露为普通路径。
 */
@Component
public class PathWorkspace implements Workspace {

    private final Path baseDir;
    private final Set<String> initialized = ConcurrentHashMap.newKeySet();

    public PathWorkspace(EonProperties properties) {
        this.baseDir = Path.of(properties.storage().baseDir()).toAbsolutePath().normalize();
    }

    @Override
    public Path sessionRoot(String sessionId) {
        Path root = baseDir.resolve(sessionId).normalize();
        if (!root.startsWith(baseDir)) {
            throw new IllegalArgumentException("会话路径越界");
        }
        if (initialized.add(sessionId)) {
            try {
                Files.createDirectories(root.resolve("download"));
                Files.createDirectories(root.resolve("upload"));
                Files.createDirectories(root.resolve("tool_results"));
            } catch (IOException e) {
                initialized.remove(sessionId);
                throw new IllegalStateException("创建工作区失败", e);
            }
        }
        return root;
    }

    public Path downloadDir(String sessionId) {
        return sessionRoot(sessionId).resolve("download");
    }

    /** 用户输入区：附件字节真相源，agent 工具只读。 */
    public Path uploadDir(String sessionId) {
        return sessionRoot(sessionId).resolve("upload");
    }

    @Override
    public Path resolve(String sessionId, String relativePath) {
        if (relativePath == null || relativePath.isBlank()) {
            throw new IllegalArgumentException("路径为空");
        }
        if (relativePath.startsWith("tool_result://")) {
            throw new IllegalArgumentException("虚拟引用不能作为普通文件路径");
        }
        Rooted rooted = rooted(sessionId, relativePath);
        Path boundary = rooted.boundary();
        Path target = resolve(boundary, rooted.rest());
        if (!target.startsWith(boundary)) {
            throw new IllegalArgumentException("路径超出工作区");
        }
        if (!Files.exists(target)) {
            throw new IllegalArgumentException("文件不存在");
        }
        rejectSymlinkParents(boundary, target);
        try {
            Path real = target.toRealPath();
            if (!real.startsWith(boundary.toRealPath())) {
                throw new IllegalArgumentException("路径解析后超出工作区");
            }
        } catch (IOException e) {
            throw new IllegalArgumentException("路径解析失败");
        }
        return target;
    }

    @Override
    public Path resolveWritable(String sessionId, String relativePath) {
        if (relativePath == null || relativePath.isBlank()) {
            throw new IllegalArgumentException("路径为空");
        }
        String norm = relativePath.replace('\\', '/');
        if (norm.equals("upload") || norm.startsWith("upload/")) {
            throw new IllegalArgumentException("upload/ 为用户输入区，只读");
        }
        if (!norm.startsWith("download/")) {
            throw new IllegalArgumentException("写入路径须带 download/ 前缀");
        }
        Path boundary = downloadDir(sessionId);
        Path target = resolve(boundary, norm.substring("download/".length()));
        if (!target.startsWith(boundary)) {
            throw new IllegalArgumentException("路径超出工作区");
        }
        rejectSymlinkParents(boundary, target);
        if (Files.exists(target, LinkOption.NOFOLLOW_LINKS) && Files.isSymbolicLink(target)) {
            throw new IllegalArgumentException("不允许写入符号链接");
        }
        return target;
    }

    /** 宿主摄入专用写入口：upload/ 根区落盘，agent 工具经 resolveWritable 无法触及。 */
    public Path resolveIngest(String sessionId, String relativePath) {
        if (relativePath == null || relativePath.isBlank()) {
            throw new IllegalArgumentException("路径为空");
        }
        Path boundary = uploadDir(sessionId);
        Path target = resolve(boundary, relativePath);
        if (!target.startsWith(boundary)) {
            throw new IllegalArgumentException("路径超出工作区");
        }
        rejectSymlinkParents(boundary, target);
        return target;
    }

    @Override
    public String relativize(String sessionId, Path absolute) {
        Path target = absolute.toAbsolutePath().normalize();
        for (String rootName : new String[]{"download", "upload"}) {
            Path boundary = sessionRoot(sessionId).resolve(rootName);
            if (target.startsWith(boundary)) {
                String rel = boundary.relativize(target).toString().replace('\\', '/');
                return rel.isBlank() ? rootName : rootName + "/" + rel;
            }
        }
        return target.getFileName() == null ? "" : target.getFileName().toString();
    }

    // 双根显式前缀契约：download/ 产出区（读写）、upload/ 输入区（只读）
    private Rooted rooted(String sessionId, String relativePath) {
        String norm = relativePath.replace('\\', '/');
        if (norm.equals("download") || norm.startsWith("download/")) {
            return new Rooted(downloadDir(sessionId),
                    norm.equals("download") ? "" : norm.substring("download/".length()));
        }
        if (norm.equals("upload") || norm.startsWith("upload/")) {
            return new Rooted(uploadDir(sessionId),
                    norm.equals("upload") ? "" : norm.substring("upload/".length()));
        }
        throw new IllegalArgumentException("路径须带 download/ 或 upload/ 前缀");
    }

    private record Rooted(Path boundary, String rest) {
    }

    private static Path resolve(Path boundary, String raw) {
        Path path;
        try {
            path = Path.of(raw);
        } catch (Exception e) {
            throw new IllegalArgumentException("路径格式无效");
        }
        Path target = path.isAbsolute()
                ? path.toAbsolutePath().normalize()
                : boundary.resolve(path).toAbsolutePath().normalize();
        return target;
    }

    private static void rejectSymlinkParents(Path boundary, Path target) {
        Path cursor = boundary;
        Path relative = boundary.relativize(target);
        for (Path part : relative) {
            cursor = cursor.resolve(part);
            if (Files.isSymbolicLink(cursor)) {
                throw new IllegalArgumentException("路径包含符号链接");
            }
        }
    }
}
