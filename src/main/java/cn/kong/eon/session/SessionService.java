package cn.kong.eon.session;

import cn.kong.agent.engine.AgentRuntime;
import cn.kong.agent.engine.msg.ChatMsg;
import cn.kong.agent.engine.transcript.TranscriptEntry;
import cn.kong.agent.engine.transcript.TranscriptPort;
import cn.kong.eon.config.EonProperties;
import cn.kong.eon.interaction.ApprovalService;
import cn.kong.eon.interaction.AskChannel;
import cn.kong.eon.quota.TokenQuotaService;
import cn.kong.eon.runtime.RunState;
import cn.kong.eon.storage.artifact.PathWorkspace;
import cn.kong.eon.storage.db.SessionRepository;
import cn.kong.eon.web.ApiException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.stream.Stream;

/**
 * 会话索引服务：创建、分页、回放、归属校验与删除。所有跨用户访问统一 404。
 */
@Service
public class SessionService {

    private static final Logger log = LoggerFactory.getLogger(SessionService.class);

    private final SessionRepository sessions;
    private final TranscriptPort transcript;
    private final AgentRuntime engine;
    private final RunState runState;
    private final Path baseDir;
    private final SessionGuard guard;
    private final PathWorkspace workspace;
    private final TokenQuotaService quota;
    private final AskChannel askChannel;
    private final ApprovalService approvalService;
    private final ObjectMapper mapper;

    public SessionService(SessionRepository sessions, TranscriptPort transcript, AgentRuntime engine,
                          RunState runState, SessionGuard guard, EonProperties properties,
                          PathWorkspace workspace, TokenQuotaService quota,
                          AskChannel askChannel, ApprovalService approvalService, ObjectMapper mapper) {
        this.sessions = sessions;
        this.transcript = transcript;
        this.engine = engine;
        this.runState = runState;
        this.guard = guard;
        this.baseDir = Path.of(properties.storage().baseDir()).toAbsolutePath().normalize();
        this.workspace = workspace;
        this.quota = quota;
        this.askChannel = askChannel;
        this.approvalService = approvalService;
        this.mapper = mapper;
    }

    public SessionRepository.SessionRow create(String userId, String title) {
        String normalizedTitle = title == null || title.isBlank() ? "新会话" : title.strip();
        return sessions.create(UUID.randomUUID().toString(), userId, normalizedTitle);
    }

    public SessionPageDto list(String userId, int limit, String cursor) {
        int pageSize = Math.max(1, Math.min(limit, 100));
        var rows = sessions.list(userId, pageSize, cursor);
        List<SessionSummaryDto> items = rows.stream()
                .map(row -> new SessionSummaryDto(row.id(), row.title(), row.createdAt(),
                        row.lastActiveAt(), row.messageCount(), runState.isRunning(row.id())))
                .toList();
        return new SessionPageDto(items, SessionRepository.nextCursor(rows, pageSize));
    }

    /**
     * 会话详情与历史分页：按 seq 尾部取页，不带 beforeSeq 时取最新一页；消息按 seq 升序返回。
     *
     * @param userId    验签后的用户标识
     * @param sessionId 会话标识
     * @param beforeSeq 可选的上界（不含），null 表示最新一页
     * @param limit     单页条数上限
     * @return 会话详情、当前页消息与更早一页的上界（null 表示没有更早历史）
     */
    public SessionDetailDto get(String userId, String sessionId, Long beforeSeq, int limit) {
        var row = guard.require(userId, sessionId);
        boolean running = runState.isRunning(sessionId);
        int safeLimit = Math.max(1, Math.min(limit, 500));
        long size = transcript.size(sessionId);
        long endExclusive = beforeSeq == null ? size + 1 : Math.min(Math.max(1, beforeSeq), size + 1);
        long fromSeq = Math.max(1, endExclusive - safeLimit);
        List<TranscriptEntry> records = transcript.replay(sessionId, fromSeq).stream()
                .filter(record -> record.seq() < endExclusive)
                .toList();
        List<SessionDetailDto.TranscriptMessageDto> messages = records.stream()
                .map(record -> toDto(sessionId, record))
                .toList();
        Long nextBeforeSeq = fromSeq > 1 && !messages.isEmpty() ? messages.get(0).seq() : null;
        ContextUsageDto usageDto = ContextUsageDto.from(engine.getContextUsage(sessionId));
        List<SessionDetailDto.TodoDto> todos = engine.getTodos(sessionId).stream()
                .map(todo -> new SessionDetailDto.TodoDto(todo.id(), todo.content(),
                        todo.status().name().toLowerCase(Locale.ROOT)))
                .toList();
        return new SessionDetailDto(row.id(), row.title(), row.createdAt(), row.lastActiveAt(),
                row.messageCount(), running, usageDto,
                todos, nextBeforeSeq, messages, engine.recap(sessionId),
                pendingQuestion(sessionId), pendingApproval(sessionId));
    }

    // 提问与审批出舱后只活在内存；随会话详情一并返回，刷新后才能恢复卡片。
    private SessionDetailDto.PendingQuestionDto pendingQuestion(String sessionId) {
        return askChannel.pendingQuestion(sessionId)
                .map(question -> new SessionDetailDto.PendingQuestionDto(question.id(), question.title(),
                        question.asks().stream()
                                .map(ask -> new SessionDetailDto.AskDto(ask.id(), ask.text(),
                                        ask.options().stream()
                                                .map(option -> new SessionDetailDto.OptionDto(option.id(), option.label()))
                                                .toList(),
                                        ask.multiple()))
                                .toList()))
                .orElse(null);
    }

    private SessionDetailDto.PendingApprovalDto pendingApproval(String sessionId) {
        return approvalService.pendingCall(sessionId)
                .map(call -> new SessionDetailDto.PendingApprovalDto(call.id(), call.name(),
                        parseJson(call.argumentsJson())))
                .orElse(null);
    }

    // 参数按 JSON 对象出舱；非法 JSON 退化为文本节点，避免整条详情失败。
    private JsonNode parseJson(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        try {
            return mapper.readTree(value);
        } catch (Exception e) {
            return mapper.getNodeFactory().textNode(value);
        }
    }

    public ContextUsageDto contextUsage(String userId, String sessionId) {
        guard.require(userId, sessionId);
        return ContextUsageDto.from(engine.getContextUsage(sessionId));
    }

    public CompactResponse compact(String userId, String sessionId) {
        guard.require(userId, sessionId);
        if (runState.isRunning(sessionId)) {
            throw ApiException.conflict("session_busy", "会话正在运行中，暂不可压缩");
        }
        quota.assertAvailable(userId); // 手动压缩会调用摘要模型，额度耗尽时拒绝
        boolean compacted = engine.compact(sessionId);
        if (!compacted) {
            throw ApiException.conflict("session_busy", "会话正在运行中，暂不可压缩");
        }
        return new CompactResponse(true, ContextUsageDto.from(engine.getContextUsage(sessionId)));
    }

    private SessionDetailDto.TranscriptMessageDto toDto(String sessionId, TranscriptEntry record) {
        ChatMsg msg = record.msg();
        List<SessionDetailDto.ToolCallDto> calls = msg.toolCalls().stream()
                .map(call -> new SessionDetailDto.ToolCallDto(call.id(), call.name(), call.argumentsJson()))
                .toList();
        List<SessionDetailDto.ContentDto> content = msg.content().stream()
                .map(ref -> new SessionDetailDto.ContentDto(
                        ref.kind().name().toLowerCase(),
                        workspace.relativize(sessionId, Path.of(ref.path())),
                        ref.mediaType(), ref.sizeBytes(), ref.displayName()))
                .toList();
        return new SessionDetailDto.TranscriptMessageDto(record.seq(),
                msg.role().name().toLowerCase(), msg.text(), msg.thinking(), msg.toolCallId(),
                msg.toolName(), calls, msg.toolView(), content);
    }

    public void delete(String userId, String sessionId) {
        var row = guard.require(userId, sessionId);
        if (runState.isRunning(sessionId)) {
            throw ApiException.conflict("session_busy", "会话正在运行中");
        }
        if (!sessions.delete(userId, sessionId)) {
            throw ApiException.notFound("session_not_found", "会话不存在");
        }
        deleteDirectory(row.id());
    }

    private void deleteDirectory(String sessionId) {
        Path target = baseDir.resolve(sessionId).normalize();
        if (!target.startsWith(baseDir) || target.equals(baseDir)) {
            log.error("拒绝删除越界会话目录: {}", target);
            return;
        }
        if (!Files.exists(target)) {
            return;
        }
        try (Stream<Path> paths = Files.walk(target)) {
            paths.sorted(Comparator.reverseOrder()).forEach(path -> {
                try {
                    Files.deleteIfExists(path);
                } catch (IOException e) {
                    log.warn("删除会话文件失败 path={}: {}", path, e.getMessage());
                }
            });
        } catch (IOException e) {
            log.warn("遍历会话目录失败 path={}: {}", target, e.getMessage());
        }
    }
}