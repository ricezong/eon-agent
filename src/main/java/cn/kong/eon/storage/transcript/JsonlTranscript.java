package cn.kong.eon.storage.transcript;

import cn.kong.agent.engine.msg.ChatMsg;
import cn.kong.agent.engine.transcript.TranscriptEntry;
import cn.kong.agent.engine.transcript.TranscriptPort;
import cn.kong.eon.config.EonProperties;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.locks.ReentrantLock;
import java.util.stream.Stream;

/**
 * JSONL 转录：每会话一个文件，只追加消息，seq 会话内 1 起递增，是会话的真相源。
 */
@Component
public class JsonlTranscript implements TranscriptPort {

    private static final Logger log = LoggerFactory.getLogger(JsonlTranscript.class);

    private final Path baseDir;
    private final ObjectMapper mapper;
    private final boolean fsync;
    private final ConcurrentHashMap<String, Long> sizes = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, ReentrantLock> locks = new ConcurrentHashMap<>();

    public JsonlTranscript(EonProperties properties, ObjectMapper mapper) {
        this.baseDir = Path.of(properties.storage().baseDir()).toAbsolutePath().normalize();
        this.mapper = mapper;
        this.fsync = properties.storage().transcriptFsync();
    }

    @Override
    public long append(String sessionId, ChatMsg msg) {
        ReentrantLock lock = locks.computeIfAbsent(sessionId, ignored -> new ReentrantLock());
        lock.lock();
        try {
            long seq = size(sessionId) + 1;
            byte[] bytes = (mapper.writeValueAsString(new TranscriptLine(seq, msg)) + "\n")
                    .getBytes(StandardCharsets.UTF_8);
            Path file = file(sessionId);
            Files.createDirectories(file.getParent());
            try (FileChannel channel = FileChannel.open(file, StandardOpenOption.CREATE,
                    StandardOpenOption.WRITE, StandardOpenOption.APPEND)) {
                channel.write(ByteBuffer.wrap(bytes));
                if (fsync) {
                    channel.force(true);
                }
            }
            sizes.put(sessionId, seq);
            return seq;
        } catch (IOException e) {
            throw new IllegalStateException("transcript追加失败", e);
        } finally {
            lock.unlock();
        }
    }

    @Override
    public List<TranscriptEntry> replay(String sessionId, long fromSeq) {
        Path file = file(sessionId);
        if (!Files.exists(file)) {
            return List.of();
        }
        List<TranscriptEntry> out = new ArrayList<>();
        long maxSeq = 0;
        try (Stream<String> lines = Files.lines(file, StandardCharsets.UTF_8)) {
            for (String line : (Iterable<String>) lines::iterator) {
                if (line.isBlank()) {
                    continue;
                }
                try {
                    TranscriptLine parsed = mapper.readValue(line, TranscriptLine.class);
                    maxSeq = Math.max(maxSeq, parsed.seq());
                    if (parsed.seq() >= fromSeq && parsed.msg() != null) {
                        out.add(new TranscriptEntry(parsed.seq(), parsed.msg()));
                    }
                } catch (Exception e) {
                    log.warn("transcript坏行已跳过 session={} reason={}", sessionId, e.getMessage());
                }
            }
        } catch (IOException e) {
            throw new IllegalStateException("transcript读取失败", e);
        }
        sizes.merge(sessionId, maxSeq, Math::max);
        return out;
    }

    @Override
    public long size(String sessionId) {
        return sizes.computeIfAbsent(sessionId, id -> {
            Path file = file(id);
            if (!Files.exists(file)) {
                return 0L;
            }
            long max = 0;
            try (Stream<String> lines = Files.lines(file, StandardCharsets.UTF_8)) {
                for (String line : (Iterable<String>) lines::iterator) {
                    if (line.isBlank()) {
                        continue;
                    }
                    try {
                        max = Math.max(max, mapper.readValue(line, TranscriptLine.class).seq());
                    } catch (Exception ignored) {
                        // 半行/坏行不影响后续
                    }
                }
            } catch (IOException e) {
                throw new IllegalStateException("transcript读取失败", e);
            }
            return max;
        });
    }

    private Path file(String sessionId) {
        return baseDir.resolve(sessionId).resolve("transcript.jsonl");
    }

    record TranscriptLine(long seq, ChatMsg msg) {
    }
}
