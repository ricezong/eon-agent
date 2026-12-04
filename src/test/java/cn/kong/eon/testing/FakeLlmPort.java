package cn.kong.eon.testing;

import cn.kong.agent.engine.msg.ChatMsg;
import cn.kong.agent.engine.msg.LlmUsage;
import cn.kong.agent.engine.msg.ToolCall;
import cn.kong.agent.engine.port.Cancellation;
import cn.kong.agent.engine.port.model.LlmCompletion;
import cn.kong.agent.engine.port.model.LlmPort;
import cn.kong.agent.engine.port.model.LlmPortException;
import cn.kong.agent.engine.port.model.LlmReply;
import cn.kong.agent.engine.port.model.LlmRequest;
import cn.kong.agent.engine.port.model.ReplyStreams;
import cn.kong.agent.engine.port.model.StreamCallbacks;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * 可编排的假模型：按队列顺序返回纯文本、工具调用或错误。
 */
public final class FakeLlmPort implements LlmPort {

    private final Deque<Step> steps = new ArrayDeque<>();
    private final List<LlmRequest> requests = new CopyOnWriteArrayList<>();

    public void enqueueText(String text) {
        steps.addLast(new Step(text, List.of(), "end_turn", 0, false));
    }

    public void enqueueTools(ToolCall... calls) {
        steps.addLast(new Step("", List.of(calls), "tool_use", 0, false));
    }

    public void enqueueSlowText(String text, long delayMillis) {
        steps.addLast(new Step(text, List.of(), "end_turn", delayMillis, false));
    }

    public void enqueueSlowTools(long delayMillis, ToolCall... calls) {
        steps.addLast(new Step("", List.of(calls), "tool_use", delayMillis, false));
    }

    public void enqueueTruncated(String text) {
        steps.addLast(new Step(text, List.of(), "max_tokens", 0, false));
    }

    public void enqueueError() {
        steps.addLast(new Step("", List.of(), "end_turn", 0, true));
    }

    public void enqueuePromptTooLong() {
        steps.addLast(new Step("", List.of(), "end_turn", 0, "context_length exceeded"));
    }

    public void enqueue(Step step) {
        steps.addLast(step);
    }

    public void clear() {
        steps.clear();
        requests.clear();
    }

    public List<LlmRequest> requests() {
        return List.copyOf(requests);
    }

    @Override
    public void chat(LlmRequest request, StreamCallbacks callbacks) {
        requests.add(request);
        Step step;
        synchronized (steps) {
            step = steps.pollFirst();
        }
        if (step == null) {
            step = new Step("（没有更多假响应）", List.of(), "end_turn", 0, false);
        }
        if (step.delayMillis() > 0) {
            try {
                Thread.sleep(step.delayMillis());
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                callbacks.onError(new LlmPortException("fake interrupted"));
                return;
            }
        }
        if (step.error() != null) {
            callbacks.onError(new LlmPortException(step.error()));
            return;
        }
        LlmReply reply = new LlmReply(step.text(), null, step.toolCalls(),
                new LlmUsage(100, 10), step.stopReason());
        ReplyStreams.emit(reply, callbacks);
    }

    @Override
    public LlmCompletion complete(List<ChatMsg> messages, Cancellation cancellation) {
        return new LlmCompletion("summary", new LlmUsage(50, 5));
    }

    public record Step(String text, List<ToolCall> toolCalls, String stopReason,
                       long delayMillis, String error) {
        public Step(String text, List<ToolCall> toolCalls, String stopReason,
                    long delayMillis, boolean error) {
            this(text, toolCalls, stopReason, delayMillis, error ? "fake error" : null);
        }

        public Step {
            toolCalls = toolCalls == null ? List.of() : List.copyOf(toolCalls);
        }
    }
}