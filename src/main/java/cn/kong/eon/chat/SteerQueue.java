package cn.kong.eon.chat;

import cn.kong.agent.engine.hook.UserReminderHook;
import cn.kong.agent.engine.loop.LoopState;
import org.springframework.stereotype.Component;

import java.util.Map;
import java.util.Queue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;

/**
 * 引导队列：把 steer 消息插入当前 run 的下一轮，作为运行时提醒持久化入账本。
 */
@Component
public class SteerQueue implements UserReminderHook {

    private final Map<String, Queue<String>> queues = new ConcurrentHashMap<>();

    public void steer(String sessionId, String text) {
        queues.computeIfAbsent(sessionId, id -> new ConcurrentLinkedQueue<>()).offer(text);
    }

    @Override
    public String onReminder(LoopState state) {
        Queue<String> queue = queues.get(state.sessionId());
        return queue == null ? null : queue.poll();
    }

    @Override
    public int order() {
        return 10;
    }
}