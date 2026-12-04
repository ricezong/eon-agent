package cn.kong.eon.runtime;

import cn.kong.eon.config.EonProperties;
import cn.kong.eon.web.ApiException;
import org.springframework.stereotype.Service;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Semaphore;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * turn 并发舱壁：全局许可限制服务并发，按会话去重保证同会话至多一个运行。
 */
@Service
public class TurnPermitService {

    private final Semaphore global; // 服务级并发上限
    private final Map<String, Permit> bySession = new ConcurrentHashMap<>(); // 会话级运行占位

    public TurnPermitService(EonProperties properties) {
        this.global = new Semaphore(properties.pool().maxConcurrentTurns());
    }

    public Permit acquire(String sessionId) {
        if (!global.tryAcquire()) {
            throw ApiException.tooManyRequests("too_many_requests", "服务并发任务已达上限");
        }
        Permit permit = new Permit(global);
        if (bySession.putIfAbsent(sessionId, permit) != null) {
            permit.close();
            throw ApiException.conflict("session_busy", "会话正在运行中");
        }
        return permit;
    }

    public void release(String sessionId) {
        Permit permit = bySession.remove(sessionId);
        if (permit != null) {
            permit.close();
        }
    }

    public static final class Permit implements AutoCloseable {

        private final Semaphore global;
        private final AtomicBoolean closed = new AtomicBoolean();

        private Permit(Semaphore global) {
            this.global = global;
        }

        @Override
        public void close() {
            if (closed.compareAndSet(false, true)) {
                global.release();
            }
        }
    }
}