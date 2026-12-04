package cn.kong.eon.monitor;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

import cn.kong.agent.engine.AgentRuntime;
import cn.kong.agent.engine.msg.ChatMsg;
import cn.kong.agent.engine.msg.ContentRef;
import cn.kong.agent.engine.msg.Role;
import cn.kong.agent.engine.transcript.TranscriptEntry;
import cn.kong.agent.engine.transcript.TranscriptPort;
import cn.kong.eon.chat.upload.UploadNames;
import cn.kong.eon.config.EonProperties;
import cn.kong.eon.monitor.TaskMonitorDto.BrowsedPageRecord;
import cn.kong.eon.monitor.TaskMonitorDto.EnvironmentInfo;
import cn.kong.eon.monitor.TaskMonitorDto.OutputRecord;
import cn.kong.eon.monitor.TaskMonitorDto.SourceRecord;
import cn.kong.eon.runtime.RunState;
import cn.kong.eon.session.SessionGuard;
import cn.kong.eon.storage.artifact.PathWorkspace;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.stereotype.Service;

/**
 * 任务监控投影服务：over transcript 重建分类视图（来源/网页查询/产出/回顾/环境），
 * 产出与来源同工作区文件对账。按会话版本缓存，事件递增版本，失效或重启后重建。
 * 不读模型上下文作事实源，压缩后仍从原始 transcript 重建。
 */
@Service
public class TaskMonitorService {

    private final TranscriptPort transcript;
    private final AgentRuntime engine;
    private final PathWorkspace workspace;
    private final SessionGuard guard;
    private final RunState runState;
    private final EonProperties properties;
    private final ObjectMapper mapper;

    private final Map<String, AtomicLong> versions = new ConcurrentHashMap<>();
    private final Map<String, Cached> cache = new ConcurrentHashMap<>();

    public TaskMonitorService(TranscriptPort transcript, AgentRuntime engine, PathWorkspace workspace,
                              SessionGuard guard, RunState runState, EonProperties properties,
                              ObjectMapper mapper) {
        this.transcript = transcript;
        this.engine = engine;
        this.workspace = workspace;
        this.guard = guard;
        this.runState = runState;
        this.properties = properties;
        this.mapper = mapper;
    }

    private record Cached(long version, TaskMonitorDto dto) {
    }

    /** 事件触发版本递增，返回新版本。 */
    public long bump(String sessionId) {
        return versions.computeIfAbsent(sessionId, id -> new AtomicLong()).incrementAndGet();
    }

    /** 归属校验后返回投影；版本未变命中缓存，否则重建。 */
    public TaskMonitorDto project(String userId, String sessionId) {
        guard.require(userId, sessionId);
        long version = versions.computeIfAbsent(sessionId, id -> new AtomicLong()).get();
        Cached cached = cache.get(sessionId);
        if (cached != null && cached.version() == version) {
            return cached.dto();
        }
        TaskMonitorDto dto = build(sessionId, version);
        cache.put(sessionId, new Cached(version, dto));
        return dto;
    }

    private TaskMonitorDto build(String sessionId, long version) {
        Map<String, SourceRecord> sources = new LinkedHashMap<>();
        Map<String, OutputRecord> outputs = new LinkedHashMap<>();
        List<BrowsedPageRecord> pages = new ArrayList<>();
        for (TranscriptEntry entry : transcript.replay(sessionId, 1)) {
            ChatMsg msg = entry.msg();
            if (msg.role() == Role.USER) {
                collectSources(sessionId, entry.seq(), msg, sources);
            } else if (msg.role() == Role.TOOL && msg.toolView() != null && !msg.toolView().isBlank()) {
                collectToolView(sessionId, msg, pages, outputs);
            }
        }
        String baseDir = properties.storage().baseDir();
        EnvironmentInfo environment = new EnvironmentInfo(baseDir, properties.llm().model(), baseDir,
                runState.isRunning(sessionId));
        return new TaskMonitorDto(sessionId, version, engine.recap(sessionId), environment,
                new ArrayList<>(outputs.values()), pages, new ArrayList<>(sources.values()));
    }

    private void collectSources(String sessionId, long seq, ChatMsg msg, Map<String, SourceRecord> sources) {
        for (ContentRef ref : msg.content()) {
            String rel = workspace.relativize(sessionId, Path.of(ref.path()));
            String name = ref.displayName().isBlank()
                    ? UploadNames.displayName(Path.of(ref.path()).getFileName().toString())
                    : ref.displayName();
            sources.putIfAbsent(rel, new SourceRecord(rel, name, ref.sizeBytes(), ref.mediaType(),
                    ref.kind().name().toLowerCase(), modified(sessionId, rel), exists(sessionId, rel), seq));
        }
    }

    private void collectToolView(String sessionId, ChatMsg msg, List<BrowsedPageRecord> pages,
                                 Map<String, OutputRecord> outputs) {
        JsonNode view = parse(msg.toolView());
        String type = view.path("type").asText("");
        if ("fetch_results".equals(type)) {
            for (JsonNode item : view.path("items")) {
                pages.add(new BrowsedPageRecord(item.path("url").asText(""), item.path("host").asText(""),
                        item.path("ok").asBoolean(false), item.path("chars").asInt(0),
                        item.path("reason").asText(null)));
            }
        } else if ("file_output".equals(type)) {
            String rel = view.path("path").asText("");
            outputs.putIfAbsent(rel, new OutputRecord(rel, view.path("name").asText(""),
                    view.path("size").asLong(0), view.path("content_type").asText(""),
                    view.path("action").asText(""), msg.toolCallId(), exists(sessionId, rel)));
        }
    }

    private JsonNode parse(String toolView) {
        try {
            return mapper.readTree(toolView);
        } catch (Exception e) {
            return mapper.createObjectNode();
        }
    }

    private boolean exists(String sessionId, String rel) {
        try {
            workspace.resolve(sessionId, rel);
            return true;
        } catch (IllegalArgumentException e) {
            return false;
        }
    }

    private Instant modified(String sessionId, String rel) {
        try {
            return Files.getLastModifiedTime(workspace.resolve(sessionId, rel)).toInstant();
        } catch (Exception e) {
            return null;
        }
    }
}