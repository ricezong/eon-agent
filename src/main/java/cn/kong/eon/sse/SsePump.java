package cn.kong.eon.sse;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.io.IOException;
import java.util.List;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

/**
 * 单条 SSE 连接的发送泵：先回放缓冲，再发送实时帧；空闲时发心跳注释。
 */
public final class SsePump implements SessionChannel.Subscriber, AutoCloseable {

    private static final Logger log = LoggerFactory.getLogger(SsePump.class);
    private static final int QUEUE_CAPACITY = 512;

    private final SessionChannel channel;
    private final SseEmitter emitter;
    private final int heartbeatSeconds;
    private final BlockingQueue<SessionChannel.Frame> queue = new LinkedBlockingQueue<>(QUEUE_CAPACITY);
    private final Thread worker;
    private volatile boolean closed;
    private volatile List<SessionChannel.Frame> replay = List.of();
    private volatile boolean gap;

    public SsePump(SessionChannel channel, SseEmitter emitter, int heartbeatSeconds) {
        this.channel = channel;
        this.emitter = emitter;
        this.heartbeatSeconds = Math.max(1, heartbeatSeconds);
        this.worker = new Thread(this::run, "sse-pump-" + channel.sessionId());
        this.worker.setDaemon(true);
    }

    public void start(SessionChannel.Replay replay) {
        this.replay = replay.frames();
        this.gap = replay.gap();
        worker.start();
    }

    @Override
    public void onFrame(SessionChannel.Frame frame) {
        if (closed) {
            return;
        }
        if (!queue.offer(frame)) {
            log.warn("SSE 队列已满，关闭连接 session={}", channel.sessionId());
            closed = true;
            worker.interrupt();
        }
    }

    private void run() {
        try {
            if (gap) {
                emitter.send(SseEmitter.event().name("stream_reset")
                        .data(channel.streamResetJson("event_gap")));
                close();
                return;
            }
            for (SessionChannel.Frame frame : replay) {
                send(frame);
                if (frame.closeStream()) {
                    close();
                    return;
                }
            }
            while (!closed) {
                SessionChannel.Frame frame = queue.poll(heartbeatSeconds, TimeUnit.SECONDS);
                if (frame == null) {
                    emitter.send(SseEmitter.event().comment("ping"));
                    continue;
                }
                send(frame);
                if (frame.closeStream()) {
                    close();
                    return;
                }
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (Exception e) {
            log.debug("SSE 发送结束 session={}: {}", channel.sessionId(), e.getMessage());
        } finally {
            close();
        }
    }

    private void send(SessionChannel.Frame frame) throws IOException {
        emitter.send(SseEmitter.event()
                .id(Long.toString(frame.eventId()))
                .name(frame.name())
                .data(frame.json()));
    }

    @Override
    public void close() {
        if (closed) {
            return;
        }
        closed = true;
        worker.interrupt();
        channel.unsubscribe(this);
        try {
            emitter.complete();
        } catch (Exception ignored) {
            // 客户端可能已断开
        }
    }
}