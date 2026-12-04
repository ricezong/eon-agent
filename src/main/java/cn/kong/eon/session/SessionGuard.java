package cn.kong.eon.session;

import cn.kong.eon.storage.db.SessionRepository;
import cn.kong.eon.web.ApiException;
import org.springframework.stereotype.Component;

/**
 * 会话归属校验：跨用户统一 404。
 */
@Component
public class SessionGuard {

    private final SessionRepository sessions;

    public SessionGuard(SessionRepository sessions) {
        this.sessions = sessions;
    }

    public SessionRepository.SessionRow require(String userId, String sessionId) {
        return sessions.find(userId, sessionId)
                .orElseThrow(() -> ApiException.notFound("session_not_found", "会话不存在"));
    }
}
