package cn.kong.eon.session;

import java.util.List;

/**
 * 会话分页结果；next_cursor 为 null 表示没有更多。
 */
public record SessionPageDto(List<SessionSummaryDto> items, String nextCursor) {
}
