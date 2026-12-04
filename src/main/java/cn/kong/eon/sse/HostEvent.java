package cn.kong.eon.sse;

import cn.kong.agent.engine.msg.ToolCall;
import cn.kong.agent.engine.port.interaction.InteractionChannel;

import java.util.List;

/**
 * 宿主事件：提问、审批与监控更新，经 Spring 事件总线与引擎事件汇流到会话 SSE。
 */
public sealed interface HostEvent permits
        HostEvent.QuestionAsked, HostEvent.QuestionClosed,
        HostEvent.ApprovalRequested, HostEvent.ApprovalResolved, HostEvent.MonitorUpdated {

    String sessionId();

    record QuestionAsked(String sessionId, InteractionChannel.Question question) implements HostEvent {
    }

    record QuestionClosed(String sessionId, String questionId, String reason) implements HostEvent {
    }

    record ApprovalRequested(String sessionId, ToolCall call, String displayName) implements HostEvent {
    }

    record ApprovalResolved(String sessionId, String callId, boolean allowed) implements HostEvent {
    }

    /** 监控投影更新：只携带版本与变化分类，不携带完整投影。 */
    record MonitorUpdated(String sessionId, long version, List<String> sections) implements HostEvent {
    }
}