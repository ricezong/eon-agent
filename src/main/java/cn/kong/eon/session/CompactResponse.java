package cn.kong.eon.session;

/**
 * 手动压缩响应；运行中压缩抛 409，成功时 compacted 恒为 true 并附最新用量。
 */
public record CompactResponse(boolean compacted, ContextUsageDto usage) {
}
