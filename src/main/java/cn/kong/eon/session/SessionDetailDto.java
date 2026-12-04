package cn.kong.eon.session;

import java.time.Instant;
import java.util.List;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.databind.JsonNode;

/**
 * 会话详情与回放。running 为前端按钮状态的兜底来源；recap 为引擎压缩顺带生成的会话回顾。
 * 历史按 seq 尾部取页：nextBeforeSeq 为更早一页的上界（不含），null 表示没有更早历史。
 * pendingQuestion / pendingApproval 为阻塞中的交互，供刷新后恢复问答与审批卡片。
 */
public record SessionDetailDto(String sessionId, String title, Instant createdAt, Instant lastActiveAt,
                               int messageCount, boolean running,
                               ContextUsageDto contextUsage, List<TodoDto> todos,
                               @JsonInclude(JsonInclude.Include.ALWAYS) Long nextBeforeSeq,
                               List<TranscriptMessageDto> messages, String recap,
                               PendingQuestionDto pendingQuestion, PendingApprovalDto pendingApproval) {

    public record TodoDto(String id, String content, String status) {
    }

    /** 待答问题，形状与 question_asked 帧的 data 一致。 */
    public record PendingQuestionDto(String questionId, String title, List<AskDto> questions) {
    }

    public record AskDto(String id, String text, List<OptionDto> options, boolean multiple) {
    }

    public record OptionDto(String id, String label) {
    }

    /** 待裁决审批，arguments 与 approval_requested 帧同形。 */
    public record PendingApprovalDto(String callId, String name, JsonNode arguments) {
    }

    public record TranscriptMessageDto(long seq, String role, String text,
                                   String thinking, String toolCallId, String toolName,
                                   List<ToolCallDto> toolCalls, String toolView,
                                   List<ContentDto> content) {
    }

    public record ContentDto(String kind, String path, String mediaType, long size, String name) {
    }

    public record ToolCallDto(String id, String name, String arguments) {
    }
}
