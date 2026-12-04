package cn.kong.eon.memory;

import cn.kong.eon.config.EonProperties;
import cn.kong.eon.memory.MemoryAccess;
import cn.kong.eon.storage.db.SessionRepository;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;

/**
 * 按用户隔离的长期记忆；单条长度与条数有上限。
 */
@Component
public class MemoryStore implements MemoryAccess {

    private final Path memoryDir;
    private final ObjectMapper mapper;
    private final SessionRepository sessions;
    private final int maxItems;
    private final int maxChars;

    public MemoryStore(EonProperties properties, ObjectMapper mapper, SessionRepository sessions) {
        this.memoryDir = Path.of(properties.storage().memoryDir()).toAbsolutePath().normalize();
        this.mapper = mapper;
        this.sessions = sessions;
        this.maxItems = properties.limits().maxMemoryItems();
        this.maxChars = properties.limits().maxMemoryChars();
    }

    @Override
    public synchronized void add(String sessionId, String content) {
        if (content == null || content.isBlank()) {
            return;
        }
        String userId = sessions.findById(sessionId)
                .map(SessionRepository.SessionRow::userId)
                .orElseThrow(() -> new IllegalArgumentException("会话不存在: " + sessionId));
        if (content.length() > maxChars) {
            throw new IllegalArgumentException("记忆超过 " + maxChars + " 字符");
        }
        List<Memory> current = list(userId);
        if (current.size() >= maxItems) {
            throw new IllegalStateException("记忆条数已达上限 " + maxItems);
        }
        Memory memory = new Memory(UUID.randomUUID().toString(), content.strip(), Instant.now().toString());
        Path dir = dir(userId);
        try {
            Files.createDirectories(dir);
            Path target = dir.resolve("mem_" + memory.id() + ".json");
            Path tmp = Files.createTempFile(dir, "mem-", ".tmp");
            try {
                mapper.writeValue(tmp.toFile(), memory);
                try {
                    Files.move(tmp, target, StandardCopyOption.ATOMIC_MOVE);
                } catch (AtomicMoveNotSupportedException e) {
                    Files.deleteIfExists(tmp);
                    throw new IOException("文件系统不支持原子写入", e);
                }
            } finally {
                Files.deleteIfExists(tmp);
            }
        } catch (IOException e) {
            throw new IllegalStateException("记忆写入失败", e);
        }
    }

    public synchronized List<Memory> list(String userId) {
        Path dir = dir(userId);
        if (!Files.isDirectory(dir)) {
            return List.of();
        }
        List<Memory> result = new ArrayList<>();
        try (var files = Files.list(dir)) {
            files.filter(path -> path.getFileName().toString().startsWith("mem_"))
                    .filter(path -> path.getFileName().toString().endsWith(".json"))
                    .forEach(path -> {
                        try {
                            result.add(mapper.readValue(path.toFile(), Memory.class));
                        } catch (Exception ignored) {
                            // 单个坏文件不影响其它记忆
                        }
                    });
        } catch (IOException e) {
            return List.of();
        }
        result.sort(Comparator.comparing(Memory::updatedAt).reversed());
        return List.copyOf(result);
    }

    public synchronized boolean delete(String userId, String id) {
        Path file = dir(userId).resolve("mem_" + id + ".json");
        try {
            return Files.deleteIfExists(file);
        } catch (IOException e) {
            return false;
        }
    }

    private Path dir(String userId) {
        return memoryDir.resolve(userId);
    }

    public record Memory(String id, String content, String updatedAt) {
    }
}
