package cn.kong.eon.web;

import cn.kong.eon.config.EonProperties;
import cn.kong.eon.storage.db.SqliteDatabase;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.io.IOException;
import java.nio.file.FileStore;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 进程、数据库与磁盘健康；数据库不可用时状态降级。
 */
@RestController
@RequestMapping("/api/v1")
public class HealthController {

    private static final Logger log = LoggerFactory.getLogger(HealthController.class);
    private static final long MIN_FREE_BYTES = 100L * 1024 * 1024;

    private final SqliteDatabase database;
    private final Path baseDir;

    public HealthController(SqliteDatabase database, EonProperties properties) {
        this.database = database;
        this.baseDir = Path.of(properties.storage().baseDir()).toAbsolutePath().normalize();
    }

    @GetMapping("/health")
    public Map<String, Object> health() {
        boolean dbUp = database.ping();
        boolean diskUp = diskOk();
        String status = dbUp && diskUp ? "UP" : "DEGRADED";
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("status", status);
        body.put("service", "eon-agent");
        body.put("time", Instant.now().toString());
        body.put("db", dbUp ? "UP" : "DOWN");
        body.put("disk", diskUp ? "UP" : "DOWN");
        return body;
    }

    private boolean diskOk() {
        try {
            Files.createDirectories(baseDir);
            FileStore store = Files.getFileStore(baseDir);
            return store.getUsableSpace() >= MIN_FREE_BYTES;
        } catch (IOException e) {
            log.warn("磁盘健康检查失败: {}", e.getMessage());
            return false;
        }
    }
}
