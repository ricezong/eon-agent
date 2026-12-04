package cn.kong.eon.chat;

import cn.kong.agent.engine.AgentException;
import cn.kong.agent.engine.AgentRuntime;
import cn.kong.agent.engine.msg.ContentRef;
import cn.kong.agent.engine.port.interaction.InteractionChannel;
import cn.kong.eon.chat.dto.AnswerRequest;
import cn.kong.eon.chat.dto.ChatAccepted;
import cn.kong.eon.chat.dto.SteerAckDto;
import cn.kong.eon.chat.dto.SteerRequest;
import cn.kong.eon.chat.upload.UploadService;
import cn.kong.eon.config.EonProperties;
import cn.kong.eon.interaction.ApprovalService;
import cn.kong.eon.interaction.AskChannel;
import cn.kong.eon.quota.TokenQuotaService;
import cn.kong.eon.runtime.RunState;
import cn.kong.eon.runtime.TurnPermitService;
import cn.kong.eon.session.SessionGuard;
import cn.kong.eon.session.SessionService;
import cn.kong.eon.sse.SessionStreamRegistry;
import cn.kong.eon.storage.db.SessionRepository;
import cn.kong.eon.web.ApiException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.util.List;

/**
 * 对话编排：会话归属、舱壁预占、提交 run；HTTP 线程不做模型调用。
 * 附件经发送前上传落盘，受理时按引用重建内容随 run 进模型。
 */
@Service
public class ChatService {

    private static final Logger log = LoggerFactory.getLogger(ChatService.class);

    private final AgentRuntime engine;
    private final SessionRepository sessions;
    private final SessionService sessionService;
    private final SessionGuard guard;
    private final TurnPermitService permits;
    private final SessionStreamRegistry streams;
    private final SteerQueue steerQueue;
    private final RunState runState;
    private final AskChannel askChannel;
    private final ApprovalService approvalService;
    private final EonProperties properties;
    private final UploadService uploadService;
    private final TokenQuotaService quota;

    public ChatService(AgentRuntime engine, SessionRepository sessions, SessionService sessionService,
                       TurnPermitService permits, SessionStreamRegistry streams, SessionGuard guard,
                       SteerQueue steerQueue, RunState runState, AskChannel askChannel,
                       ApprovalService approvalService, EonProperties properties, UploadService uploadService,
                       TokenQuotaService quota) {
        this.engine = engine;
        this.sessions = sessions;
        this.sessionService = sessionService;
        this.permits = permits;
        this.streams = streams;
        this.guard = guard;
        this.steerQueue = steerQueue;
        this.runState = runState;
        this.askChannel = askChannel;
        this.approvalService = approvalService;
        this.properties = properties;
        this.uploadService = uploadService;
        this.quota = quota;
    }

    public ChatAccepted chat(String userId, String message, String sessionId, List<String> uploads) {
        quota.assertAvailable(userId);
        String text = message == null ? "" : message.strip();
        List<String> paths = uploads == null ? List.of() : uploads;
        if (text.isEmpty() && paths.isEmpty()) {
            throw ApiException.badRequest("bad_request", "消息不能为空");
        }
        if (text.codePointCount(0, text.length()) > properties.limits().maxMessageChars()) {
            throw ApiException.badRequest("payload_too_large", "消息超过长度上限");
        }
        SessionRepository.SessionRow row;
        if (sessionId == null || sessionId.isBlank()) {
            if (!paths.isEmpty()) {
                throw ApiException.badRequest("bad_request", "附件须先上传建立会话");
            }
            row = sessionService.create(userId, deriveTitle(text));
        } else {
            row = sessions.find(userId, sessionId)
                    .orElseThrow(() -> ApiException.notFound("session_not_found", "会话不存在"));
        }
        // 据 upload/ 字节真相源服务端重建内容引用；图片走视觉，非图片模型可见面由耐久卡承载
        List<ContentRef> content = uploadService.resolveRefs(userId, row.id(), paths);
        return submit(row, text, content);
    }

    private ChatAccepted submit(SessionRepository.SessionRow row, String message, List<ContentRef> content) {
        permits.acquire(row.id());
        try {
            streams.register(row.id(), userId(row));
            engine.run(row.id(), message, content);
            sessions.touch(userId(row), row.id(), 1);
            log.info("run 受理 session={}", row.id());
            return new ChatAccepted(row.id(), "/api/v1/sessions/" + row.id() + "/events", row.title());
        } catch (AgentException e) {
            permits.release(row.id());
            throw ApiException.conflict("session_busy", e.getMessage());
        } catch (RuntimeException e) {
            permits.release(row.id());
            throw e;
        }
    }

    private static String userId(SessionRepository.SessionRow row) {
        return row.userId();
    }

    public void interrupt(String userId, String sessionId) {
        guard.require(userId, sessionId);
        askChannel.cancelSession(sessionId);
        approvalService.cancelSession(sessionId);
        if (!engine.interrupt(sessionId)) {
            throw ApiException.conflict("no_active_turn", "没有正在运行的任务");
        }
    }

    public SteerAckDto steer(String userId, String sessionId, SteerRequest request) {
        guard.require(userId, sessionId);
        String message = request.message() == null ? "" : request.message().strip();
        if (message.codePointCount(0, message.length()) > properties.limits().maxSteerChars()) {
            throw ApiException.badRequest("payload_too_large", "引导消息超过长度上限");
        }
        if (!runState.isRunning(sessionId)) {
            throw ApiException.conflict("no_active_turn", "没有正在运行的任务");
        }
        steerQueue.steer(sessionId, message);
        return new SteerAckDto(true);
    }

    public void answer(String userId, String sessionId, AnswerRequest request) {
        guard.require(userId, sessionId);
        List<InteractionChannel.Answer> answers = request.answers().stream()
                .map(item -> new InteractionChannel.Answer(item.askId(), item.labels(), item.other()))
                .toList();
        if (!engine.answer(sessionId, request.questionId(), answers)) {
            throw ApiException.conflict("no_pending_question", "没有待回答的问题");
        }
    }

    public void approve(String userId, String sessionId, String callId, boolean allowed) {
        guard.require(userId, sessionId);
        if (!approvalService.resolve(sessionId, callId, allowed)) {
            throw ApiException.conflict("no_pending_approval", "没有待审批的操作");
        }
    }

    private static String deriveTitle(String seed) {
        String flat = seed.replaceAll("\\s+", " ").strip();
        int end = flat.offsetByCodePoints(0, Math.min(30, flat.codePointCount(0, flat.length())));
        return flat.substring(0, end);
    }
}