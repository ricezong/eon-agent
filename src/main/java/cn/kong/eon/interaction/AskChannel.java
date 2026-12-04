package cn.kong.eon.interaction;

import cn.kong.agent.engine.msg.ToolCall;
import cn.kong.agent.engine.port.interaction.InteractionChannel;
import cn.kong.agent.engine.port.permission.PermissionDecision;
import cn.kong.agent.engine.port.tool.ToolDescriptor;
import cn.kong.eon.sse.HostEvent;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * 提问通道：每会话至多一个待答问题；question.id 携带会话归属，出舱提问帧并阻塞等待作答。
 * 破坏性审批经引擎门禁 gate 出舱，委托 ApprovalService 等待用户裁决。
 */
@Component
public class AskChannel implements InteractionChannel {

    private final Map<String, Pending> pending = new ConcurrentHashMap<>();
    private final ApplicationEventPublisher events;
    private final ApprovalService approval;

    public AskChannel(ApplicationEventPublisher events, ApprovalService approval) {
        this.events = events;
        this.approval = approval;
    }

    @Override
    public QuestionReply ask(Question question, Duration timeout) {
        String sessionId = sessionOf(question.id());
        Pending next = new Pending(question.id(), question, new CompletableFuture<>());
        if (pending.putIfAbsent(question.id(), next) != null) {
            return new QuestionReply.Cancelled();
        }
        try {
            events.publishEvent(new HostEvent.QuestionAsked(sessionId, question));
            QuestionReply reply = next.future().get(Math.max(1, timeout.toMillis()), TimeUnit.MILLISECONDS);
            String reason = reply instanceof QuestionReply.Answered ? "answered"
                    : reply instanceof QuestionReply.TimedOut ? "timeout" : "cancelled";
            events.publishEvent(new HostEvent.QuestionClosed(sessionId, question.id(), reason));
            return reply;
        } catch (TimeoutException e) {
            events.publishEvent(new HostEvent.QuestionClosed(sessionId, question.id(), "timeout"));
            return new QuestionReply.TimedOut();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            events.publishEvent(new HostEvent.QuestionClosed(sessionId, question.id(), "cancelled"));
            return new QuestionReply.Cancelled();
        } catch (ExecutionException e) {
            events.publishEvent(new HostEvent.QuestionClosed(sessionId, question.id(), "cancelled"));
            return new QuestionReply.Cancelled();
        } finally {
            pending.remove(question.id(), next);
        }
    }

    @Override
    public PermissionDecision gate(String sessionId, ToolCall call, ToolDescriptor descriptor) {
        return approval.approve(sessionId, call)
                ? PermissionDecision.allow()
                : PermissionDecision.deny("用户拒绝该操作");
    }

    @Override
    public boolean deliverAnswer(String sessionId, String questionId, List<Answer> answers) {
        if (!sessionOf(questionId).equals(sessionId)) {
            return false;
        }
        Pending current = pending.get(questionId);
        return current != null && current.future().complete(new QuestionReply.Answered(answers));
    }

    public void cancelSession(String sessionId) {
        pending.values().stream()
                .filter(p -> sessionOf(p.questionId()).equals(sessionId))
                .forEach(p -> p.future().complete(new QuestionReply.Cancelled()));
    }

    /** 会话当前待答问题；无待答返回 empty。会话详情据此在刷新后恢复问答卡。 */
    public Optional<Question> pendingQuestion(String sessionId) {
        return pending.values().stream()
                .filter(p -> sessionOf(p.questionId()).equals(sessionId))
                .map(Pending::question)
                .findFirst();
    }

    private static String sessionOf(String questionId) {
        int split = questionId.indexOf(':');
        return split <= 0 ? "" : questionId.substring(0, split);
    }

    private record Pending(String questionId, Question question, CompletableFuture<QuestionReply> future) {
    }
}