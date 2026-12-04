package cn.kong.eon.storage.artifact;

import cn.kong.agent.engine.port.store.ToolResultStorePort;
import cn.kong.eon.config.EonProperties;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.regex.Pattern;

/**
 * 工具结果工件：以 tool_result_XXXXX 为引用，tmp + 原子 rename 后可见，按字符偏移读回。
 */
@Component
public class ToolResultStore implements ToolResultStorePort {

    private static final Pattern REF = Pattern.compile("tool_result_\\d{5,}");

    private final Path baseDir;

    public ToolResultStore(EonProperties properties) {
        this.baseDir = Path.of(properties.storage().baseDir()).toAbsolutePath().normalize();
    }

    @Override
    public ToolResultRef spill(String sessionId, String toolName, String content, long seq) {
        String refId = String.format("tool_result_%05d", seq);
        Path dir = dir(sessionId);
        Path target = dir.resolve(refId + ".txt");
        try {
            Files.createDirectories(dir);
            Path tmp = Files.createTempFile(dir, refId + "-", ".tmp");
            try {
                Files.writeString(tmp, content == null ? "" : content, StandardCharsets.UTF_8);
                Files.move(tmp, target, StandardCopyOption.ATOMIC_MOVE,
                        StandardCopyOption.REPLACE_EXISTING);
            } finally {
                Files.deleteIfExists(tmp);
            }
            int lines = content == null || content.isEmpty() ? 0 : content.split("\n", -1).length;
            return new ToolResultRef(refId, lines);
        } catch (IOException e) {
            throw new IllegalStateException("工具结果落盘失败", e);
        }
    }

    @Override
    public String read(String sessionId, String refId, int offset, int limit) {
        if (!REF.matcher(refId).matches()) {
            return null;
        }
        Path file = dir(sessionId).resolve(refId + ".txt");
        if (!Files.isRegularFile(file)) {
            return null;
        }
        try {
            String content = Files.readString(file, StandardCharsets.UTF_8);
            int from = Math.max(0, offset);
            if (from >= content.length()) {
                return "";
            }
            int to = Math.min(content.length(), from + Math.max(1, limit));
            return content.substring(from, to);
        } catch (IOException e) {
            return null;
        }
    }

    private Path dir(String sessionId) {
        return baseDir.resolve(sessionId).resolve("tool_results");
    }
}
