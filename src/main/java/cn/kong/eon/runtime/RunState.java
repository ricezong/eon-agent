package cn.kong.eon.runtime;

import cn.kong.agent.engine.event.RuntimeEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 会话运行态跟踪：由引擎运行事件驱动，供归属删除、断连宽限与舱壁释放判定。
 */
@Component
public class RunState {

    private final Set<String> running = ConcurrentHashMap.newKeySet();

    @EventListener
    public void onEvent(RuntimeEvent event) {
        if (event instanceof RuntimeEvent.RunStarted e) {
            running.add(e.sessionId());
        } else if (event instanceof RuntimeEvent.RunFinished e) {
            running.remove(e.sessionId());
        }
    }

    public boolean isRunning(String sessionId) {
        return running.contains(sessionId);
    }
}