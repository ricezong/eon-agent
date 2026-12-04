package cn.kong.eon.memory;

/**
 * 记忆写入端口，由接入层按会话归属用户隔离实现。
 */
@FunctionalInterface
public interface MemoryAccess {

    void add(String sessionId, String content);
}