package cn.kong.eon.session;

import java.time.Instant;

/**
 * 会话列表项。
 */
public record SessionSummaryDto(String sessionId, String title, Instant createdAt,
                                Instant lastActiveAt, int messageCount, boolean running) {
}
