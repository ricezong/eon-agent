package cn.kong.eon.storage.transcript;

import cn.kong.agent.engine.port.store.SnapshotPort;
import cn.kong.eon.config.EonProperties;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;

/**
 * 会话快照：累计用量、压缩状态、轮次与待办；tmp + 原子替换。
 */
@Component
public class JsonSnapshotStore implements SnapshotPort {

    private static final Logger log = LoggerFactory.getLogger(JsonSnapshotStore.class);

    private final Path baseDir;
    private final ObjectMapper mapper;

    public JsonSnapshotStore(EonProperties properties, ObjectMapper mapper) {
        this.baseDir = Path.of(properties.storage().baseDir()).toAbsolutePath().normalize();
        this.mapper = mapper;
    }

    @Override
    public void save(SessionSnapshot snapshot) {
        Path target = path(snapshot.sessionId());
        try {
            Files.createDirectories(target.getParent());
            Path tmp = Files.createTempFile(target.getParent(), "state-", ".tmp");
            try {
                mapper.writeValue(tmp.toFile(), snapshot);
                try {
                    Files.move(tmp, target, StandardCopyOption.ATOMIC_MOVE,
                            StandardCopyOption.REPLACE_EXISTING);
                } catch (AtomicMoveNotSupportedException e) {
                    Files.deleteIfExists(tmp);
                    throw new IOException("文件系统不支持原子替换", e);
                }
            } finally {
                Files.deleteIfExists(tmp);
            }
        } catch (IOException e) {
            throw new IllegalStateException("快照保存失败", e);
        }
    }

    @Override
    public SessionSnapshot load(String sessionId) {
        Path path = path(sessionId);
        if (!Files.exists(path)) {
            return null;
        }
        try {
            return mapper.readValue(path.toFile(), SessionSnapshot.class);
        } catch (Exception e) {
            log.warn("快照读取失败，降级全量回放 session={}: {}", sessionId, e.getMessage());
            return null;
        }
    }

    private Path path(String sessionId) {
        return baseDir.resolve(sessionId).resolve("state.json");
    }
}
