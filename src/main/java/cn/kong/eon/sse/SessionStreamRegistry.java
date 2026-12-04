package cn.kong.eon.sse;

import cn.kong.agent.engine.AgentRuntime;
import cn.kong.agent.engine.event.RuntimeEvent;
import cn.kong.eon.config.EonProperties;
import cn.kong.eon.runtime.RunState;
import cn.kong.eon.runtime.TurnPermitService;
import cn.kong.eon.sse.HostEvent;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/**
 * 会话事件网关：汇流引擎事件与宿主事件，为每个会话建立缓冲；SSE 连接可先建流或后建流。
 */
@Component
public class SessionStreamRegistry {

    private static final Logger log = LoggerFactory.getLogger(SessionStreamRegistry.class);
    private static final Duration RETENTION = Duration.ofHours(2);

    private final AgentRuntime engine;
    private final EventFormatter formatter;
    private final ObjectMapper mapper;
    private final RunState runState;
    private final TurnPermitService permits;
    private final int replayLimit;
    private final int disconnectGraceSeconds;
    private final boolean cancelOnDisconnect;
    private final Map<String, SessionChannel> channels = new ConcurrentHashMap<>();
    private final ScheduledExecutorService cleaner = Executors.newSingleThreadScheduledExecutor(runnable -> {
        Thread thread = new Thread(runnable, "session-channel-cleaner");
        thread.setDaemon(true);
        return thread;
    });

    public SessionStreamRegistry(AgentRuntime engine, EventFormatter formatter, ObjectMapper mapper,
                                 RunState runState, TurnPermitService permits, EonProperties properties) {
        this.engine = engine;
        this.formatter = formatter;
        this.mapper = mapper;
        this.runState = runState;
        this.permits = permits;
        this.replayLimit = properties.sse().replayBufferFrames();
        this.disconnectGraceSeconds = properties.sse().disconnectGraceSeconds();
        this.cancelOnDisconnect = properties.sse().cancelOnDisconnect();
    }

    @PostConstruct
    public void start() {
        cleaner.scheduleAtFixedRate(this::cleanup, 1, 1, TimeUnit.MINUTES);
        cleaner.scheduleAtFixedRate(this::disconnectCheck, 1, 1, TimeUnit.SECONDS);
    }

    @PreDestroy
    public void shutdown() {
        cleaner.shutdownNow();
    }

    @EventListener
    public void onRuntimeEvent(RuntimeEvent event) {
        EventFormatter.WireEvent wire = formatter.format(event);
        if (wire != null) {
            channel(event.sessionId()).publish(wire);
        }
        if (event instanceof RuntimeEvent.RunFinished) {
            permits.release(event.sessionId());
        }
    }

    @EventListener
    public void onHostEvent(HostEvent event) {
        EventFormatter.WireEvent wire = formatter.format(event);
        if (wire != null) {
            channel(event.sessionId()).publish(wire);
        }
    }

    private SessionChannel channel(String sessionId) {
        return channels.computeIfAbsent(sessionId,
                id -> new SessionChannel(id, formatter, mapper, replayLimit));
    }

    public SessionChannel register(String sessionId, String userId) {
        SessionChannel channel = channel(sessionId);
        channel.bind(userId);
        return channel;
    }

    public SessionChannel find(String sessionId) {
        return channels.get(sessionId);
    }

    public SessionChannel.Replay open(String sessionId, String userId, long lastEventId,
                                      SessionChannel.Subscriber subscriber) {
        SessionChannel channel = channels.get(sessionId);
        if (channel == null) {
            return null;
        }
        if (channel.userId() == null) {
            channel.bind(userId);
        } else if (!channel.userId().equals(userId)) {
            return null;
        }
        return channel.subscribe(lastEventId, subscriber);
    }

    private void cleanup() {
        channels.entrySet().removeIf(entry -> entry.getValue().expired(RETENTION));
    }

    /** 断连宽限：到点仍未重连且会话仍在运行，则硬中断。 */
    private void disconnectCheck() {
        if (!cancelOnDisconnect) {
            return;
        }
        Instant threshold = Instant.now().minusSeconds(disconnectGraceSeconds);
        for (SessionChannel channel : channels.values()) {
            Instant disconnectedAt = channel.disconnectedAt();
            if (disconnectedAt == null || disconnectedAt.isAfter(threshold)) {
                continue;
            }
            if (!runState.isRunning(channel.sessionId())) {
                continue;
            }
            if (!channel.markDisconnectInterrupt()) {
                continue;
            }
            try {
                engine.interrupt(channel.sessionId());
                log.info("断连宽限到期，已中断 session={}", channel.sessionId());
            } catch (Exception e) {
                log.debug("断连中断失败 session={}: {}", channel.sessionId(), e.getMessage());
            }
        }
    }
}