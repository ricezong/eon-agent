package cn.kong.eon.sse;

import cn.kong.eon.config.EonProperties;
import cn.kong.eon.web.ApiException;
import cn.kong.eon.web.UserIdentityFilter;
import cn.kong.eon.session.SessionGuard;
import cn.kong.eon.sse.SessionChannel;
import cn.kong.eon.sse.SessionStreamRegistry;
import cn.kong.eon.sse.SsePump;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.time.Duration;

/**
 * 会话事件流：GET + Bearer token，浏览器用 fetch 读取；先回放后实时，跨 run 持续开放。
 */
@RestController
@RequestMapping("/api/v1")
public class SessionStreamController {

    private final SessionStreamRegistry streams;
    private final SessionGuard guard;
    private final long emitterTimeoutMillis;
    private final int heartbeatSeconds;

    public SessionStreamController(SessionStreamRegistry streams, SessionGuard guard,
                                   EonProperties properties) {
        this.streams = streams;
        this.guard = guard;
        this.emitterTimeoutMillis = Duration.ofMinutes(properties.sse().emitterTimeoutMinutes()).toMillis();
        this.heartbeatSeconds = properties.sse().heartbeatSeconds();
    }

    @GetMapping(value = "/sessions/{id}/events", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter events(
            @RequestAttribute(UserIdentityFilter.USER_ID_ATTRIBUTE) String userId,
            @PathVariable String id,
            @RequestHeader(value = "Last-Event-ID", required = false) String lastEventId) {
        guard.require(userId, id);
        SessionChannel channel = streams.find(id);
        if (channel == null) {
            channel = streams.register(id, userId);
        }
        SseEmitter emitter = new SseEmitter(emitterTimeoutMillis);
        SsePump pump = new SsePump(channel, emitter, heartbeatSeconds);
        SessionChannel.Replay replay = streams.open(id, userId, parseLastEventId(lastEventId), pump);
        if (replay == null) {
            throw ApiException.notFound("session_not_found", "会话不存在");
        }
        emitter.onCompletion(pump::close);
        emitter.onTimeout(pump::close);
        emitter.onError(error -> pump.close());
        pump.start(replay);
        return emitter;
    }

    private static long parseLastEventId(String value) {
        if (value == null || value.isBlank()) {
            return 0;
        }
        try {
            return Math.max(0, Long.parseLong(value));
        } catch (NumberFormatException e) {
            return 0;
        }
    }
}