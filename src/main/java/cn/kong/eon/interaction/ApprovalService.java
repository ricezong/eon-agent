package cn.kong.eon.interaction;

import cn.kong.agent.engine.msg.ToolCall;
import cn.kong.eon.config.EonProperties;
import cn.kong.eon.sse.HostEvent;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;

/**
 * 破坏性操作审批：出舱审批请求并阻塞等待用户裁决；超时、中断或异常按拒绝处理。
 */
@Component
public class ApprovalService {

    private final Map<String, Pending> pending = new ConcurrentHashMap<>();
    private final ApplicationEventPublisher events;
    private final Duration timeout;

    public ApprovalService(ApplicationEventPublisher events, EonProperties properties) {
        this.events = events;
        this.timeout = Duration.ofSeconds(properties.interaction().timeoutSeconds());
    }

    /** 出舱审批并阻塞等待用户裁决；超时、中断或异常按拒绝处理。 */
    public boolean approve(String sessionId, ToolCall call) {
        CompletableFuture<Boolean> future = new CompletableFuture<>();
        if (pending.putIfAbsent(call.id(), new Pending(sessionId, call, future)) != null) {
            return false;
        }
        try {
            events.publishEvent(new HostEvent.ApprovalRequested(sessionId, call, call.name()));
            Boolean allowed = future.get(Math.max(1, timeout.toMillis()), TimeUnit.MILLISECONDS);
            boolean result = Boolean.TRUE.equals(allowed);
            events.publishEvent(new HostEvent.ApprovalResolved(sessionId, call.id(), result));
            return result;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            events.publishEvent(new HostEvent.ApprovalResolved(sessionId, call.id(), false));
            return false;
        } catch (Exception e) {
            events.publishEvent(new HostEvent.ApprovalResolved(sessionId, call.id(), false));
            return false;
        } finally {
            pending.remove(call.id());
        }
    }

    public boolean resolve(String sessionId, String callId, boolean allowed) {
        Pending current = pending.get(callId);
        if (current == null || !current.sessionId().equals(sessionId)) {
            return false;
        }
        return current.future().complete(allowed);
    }

    public void cancelSession(String sessionId) {
        pending.values().stream()
                .filter(p -> p.sessionId().equals(sessionId))
                .forEach(p -> p.future().complete(false));
    }

    /** 会话当前待裁决的调用；无待审批返回 empty。会话详情据此在刷新后恢复审批卡。 */
    public Optional<ToolCall> pendingCall(String sessionId) {
        return pending.values().stream()
                .filter(p -> p.sessionId().equals(sessionId))
                .map(Pending::call)
                .findFirst();
    }

    private record Pending(String sessionId, ToolCall call, CompletableFuture<Boolean> future) {
    }
}