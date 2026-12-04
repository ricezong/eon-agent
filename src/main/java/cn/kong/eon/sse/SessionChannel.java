package cn.kong.eon.sse;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * 单个会话的事件缓冲与订阅者管理；event_id 单调递增，流跨多次 run 持续开放。
 */
public final class SessionChannel {

    private static final Logger log = LoggerFactory.getLogger(SessionChannel.class);
    private static final int MAX_FRAME_CHARS = 64 * 1024;

    private final String sessionId;
    private final EventFormatter formatter;
    private final ObjectMapper mapper;
    private final int replayLimit;
    private final List<Frame> history = new ArrayList<>();
    private final List<Subscriber> subscribers = new CopyOnWriteArrayList<>();
    private String userId;
    private long lastEventId;
    private boolean streamOpen;
    private Instant lastActivityAt = Instant.now();
    private Instant disconnectedAt;
    private boolean disconnectInterruptIssued;

    public SessionChannel(String sessionId, EventFormatter formatter, ObjectMapper mapper, int replayLimit) {
        this.sessionId = sessionId;
        this.formatter = formatter;
        this.mapper = mapper;
        this.replayLimit = Math.max(1, replayLimit);
    }

    public synchronized void bind(String userId) {
        if (this.userId == null) {
            this.userId = userId;
        } else if (!this.userId.equals(userId)) {
            throw new IllegalStateException("会话归属不匹配");
        }
    }

    public String sessionId() {
        return sessionId;
    }

    public synchronized List<Frame> frames() {
        return List.copyOf(history);
    }

    public String userId() {
        return userId;
    }

    public synchronized Replay subscribe(long lastEventIdSeen, Subscriber subscriber) {
        // 单流约束：新订阅替换旧订阅（旧连接视为失效），避免断开感知滞后导致重连被拒。
        if (streamOpen) {
            for (Subscriber existing : subscribers) {
                existing.close();
            }
        }
        streamOpen = true;
        disconnectedAt = null;
        disconnectInterruptIssued = false;
        subscribers.add(subscriber);
        long from = lastEventIdSeen + 1;
        List<Frame> replay = history.stream().filter(frame -> frame.eventId() >= from).toList();
        boolean gap = lastEventIdSeen > 0 && !history.isEmpty()
                && lastEventIdSeen < history.get(0).eventId() - 1;
        return new Replay(List.copyOf(replay), gap);
    }

    public synchronized void unsubscribe(Subscriber subscriber) {
        subscribers.remove(subscriber);
        streamOpen = false;
        if (disconnectedAt == null) {
            disconnectedAt = Instant.now();
        }
    }

    public synchronized Instant disconnectedAt() {
        return disconnectedAt;
    }

    public synchronized boolean markDisconnectInterrupt() {
        if (disconnectInterruptIssued) {
            return false;
        }
        disconnectInterruptIssued = true;
        return true;
    }

    public void publish(EventFormatter.WireEvent wire) {
        if (wire == null) {
            return;
        }
        synchronized (this) {
            String json;
            try {
                json = mapper.writeValueAsString(wire.body());
            } catch (Exception e) {
                log.warn("SSE 帧序列化失败 session={} type={}", sessionId, wire.type(), e);
                return;
            }
            if (json.length() > MAX_FRAME_CHARS) {
                log.warn("SSE 帧超过上限，降级为 stream_reset session={} type={} chars={}",
                        sessionId, wire.type(), json.length());
                wire = formatter.streamReset(sessionId, "frame_too_large");
                try {
                    json = mapper.writeValueAsString(wire.body());
                } catch (Exception e) {
                    log.warn("SSE reset 帧序列化失败 session={}", sessionId, e);
                    return;
                }
            }
            long id = ++lastEventId;
            Frame frame = new Frame(id, wire.type(), json, wire.closeStream());
            history.add(frame);
            while (history.size() > replayLimit) {
                history.remove(0);
            }
            lastActivityAt = Instant.now();
            for (Subscriber subscriber : subscribers) {
                try {
                    subscriber.onFrame(frame);
                } catch (Exception e) {
                    subscribers.remove(subscriber);
                    log.warn("SSE 订阅者投递失败 session={}: {}", sessionId, e.getMessage());
                }
            }
        }
    }

    public String streamResetJson(String reason) {
        try {
            return mapper.writeValueAsString(formatter.streamReset(sessionId, reason).body());
        } catch (Exception e) {
            return "{\"v\":1,\"type\":\"stream_reset\",\"session_id\":\"" + sessionId
                    + "\",\"data\":{\"reason\":\"" + reason + "\"}}";
        }
    }

    public synchronized boolean expired(Duration retention) {
        return Instant.now().isAfter(lastActivityAt.plus(retention));
    }

    public record Frame(long eventId, String name, String json, boolean closeStream) {
    }

    public record Replay(List<Frame> frames, boolean gap) {
    }

    @FunctionalInterface
    public interface Subscriber {
        void onFrame(Frame frame);

        /** 被新订阅替换时关闭自身连接。 */
        default void close() {
        }
    }
}