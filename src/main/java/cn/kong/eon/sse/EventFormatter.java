package cn.kong.eon.sse;

import cn.kong.agent.engine.event.RuntimeEvent;
import cn.kong.agent.engine.msg.ContentRef;
import cn.kong.agent.engine.msg.LlmUsage;
import cn.kong.agent.engine.msg.ToolResult;
import cn.kong.agent.engine.todo.Todo;
import cn.kong.agent.engine.port.interaction.InteractionChannel;
import cn.kong.eon.storage.artifact.PathWorkspace;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.stereotype.Component;

import java.nio.file.Path;
import java.time.Instant;
import java.util.*;

/**
 * 引擎事件与宿主事件 → SSE 线协议。统一信封、snake_case 事件名、嵌套 data；按会话隔离。
 */
@Component
public class EventFormatter {

    private static final int TOOL_CONTENT_PREVIEW = 8_000;
    private static final int DELTA_PREVIEW = 16_000;

    private final ObjectMapper mapper;
    private final PathWorkspace workspace;

    public EventFormatter(ObjectMapper mapper, PathWorkspace workspace) {
        this.mapper = mapper;
        this.workspace = workspace;
    }

    public WireEvent format(RuntimeEvent event) {
        if (event instanceof RuntimeEvent.RunStarted e) {
            return wire("run_started", e.sessionId(), null, data());
        }
        if (event instanceof RuntimeEvent.UserMessage e) {
            return wire("user_message", e.sessionId(), null,
                    data("text", e.text(), "content", content(e.sessionId(), e.content())));
        }
        if (event instanceof RuntimeEvent.TurnStarted e) {
            return wire("turn_started", e.sessionId(), e.turn(), data("turn", e.turn()));
        }
        if (event instanceof RuntimeEvent.TurnFinished e) {
            return wire("turn_finished", e.sessionId(), e.turn(), data("turn", e.turn()));
        }
        if (event instanceof RuntimeEvent.MessageStart e) {
            return wire("message_start", e.sessionId(), e.turn(), data());
        }
        if (event instanceof RuntimeEvent.ContentBlockStart e) {
            return wire("content_block_start", e.sessionId(), e.turn(),
                    data("block_index", e.index(), "block_type", lower(e.type()),
                            "tool_call_id", e.toolCallId(), "name", e.toolName()));
        }
        if (event instanceof RuntimeEvent.ContentBlockDelta e) {
            String delta = e.delta();
            boolean truncated = delta != null && delta.length() > DELTA_PREVIEW;
            if (truncated) {
                delta = delta.substring(0, DELTA_PREVIEW);
            }
            Map<String, Object> data = data("block_index", e.index(), "kind", lower(e.kind()),
                    "tool_call_id", e.toolCallId(), "delta", delta);
            if (truncated) {
                data.put("delta_truncated", true);
            }
            return wire("content_block_delta", e.sessionId(), e.turn(), data);
        }
        if (event instanceof RuntimeEvent.ContentBlockStop e) {
            return wire("content_block_stop", e.sessionId(), e.turn(), data("block_index", e.index()));
        }
        if (event instanceof RuntimeEvent.MessageDelta e) {
            return wire("message_delta", e.sessionId(), e.turn(),
                    data("stop_reason", e.stopReason(), "usage", usage(e.usage())));
        }
        if (event instanceof RuntimeEvent.MessageStop e) {
            return wire("message_stop", e.sessionId(), e.turn(), data());
        }
        if (event instanceof RuntimeEvent.ToolPreparing e) {
            return wire("tool_preparing", e.sessionId(), e.turn(),
                    data("tool_call_id", e.toolCallId(), "name", e.toolName()));
        }
        if (event instanceof RuntimeEvent.ToolExecutionStarted e) {
            return wire("tool_started", e.sessionId(), null,
                    data("tool_call_id", e.toolCallId(), "name", e.toolName()));
        }
        if (event instanceof RuntimeEvent.ToolExecutionFinished e) {
            return wire("tool_finished", e.sessionId(), null, toolFinished(e.result()));
        }
        if (event instanceof RuntimeEvent.HookDecision e) {
            return wire("hook_decision", e.sessionId(), null,
                    data("hook", e.hook(), "message", e.message(), "stopped", e.stopped()));
        }
        if (event instanceof RuntimeEvent.CompactionApplied e) {
            return wire("context_compacted", e.sessionId(), null,
                    data("trigger", lower(e.trigger()),
                            "before_tokens", e.beforeTokens(), "after_tokens", e.afterTokens()));
        }
        if (event instanceof RuntimeEvent.TodosUpdated e) {
            return wire("todos_updated", e.sessionId(), null, todosData(e.todos()));
        }
        if (event instanceof RuntimeEvent.RunFinished e) {
            return wire("run_finished", e.sessionId(), null,
                    data("reason", lower(e.reason()), "message", e.message(),
                            "usage", usage(e.totalUsage()), "permission_denials", e.permissionDenials()));
        }
        return null;
    }

    public WireEvent format(HostEvent event) {
        if (event instanceof HostEvent.QuestionAsked e) {
            InteractionChannel.Question question = e.question();
            return wire("question_asked", e.sessionId(), null,
                    data("question_id", question.id(), "title", question.title(),
                            "questions", questions(question.asks())));
        }
        if (event instanceof HostEvent.QuestionClosed e) {
            return wire("question_closed", e.sessionId(), null,
                    data("question_id", e.questionId(), "reason", e.reason()));
        }
        if (event instanceof HostEvent.ApprovalRequested e) {
            return wire("approval_requested", e.sessionId(), null,
                    data("call_id", e.call().id(), "name", e.displayName(),
                            "arguments", parseJson(e.call().argumentsJson())));
        }
        if (event instanceof HostEvent.ApprovalResolved e) {
            return wire("approval_resolved", e.sessionId(), null,
                    data("call_id", e.callId(), "allowed", e.allowed()));
        }
        if (event instanceof HostEvent.MonitorUpdated e) {
            return wire("monitor_updated", e.sessionId(), null,
                    data("version", e.version(), "sections", e.sections()));
        }
        return null;
    }

    public WireEvent streamReset(String sessionId, String reason) {
        Map<String, Object> body = envelope("stream_reset", sessionId, null,
                Instant.now().toString(), data("reason", reason));
        return new WireEvent("stream_reset", body, true);
    }

    private Map<String, Object> toolFinished(ToolResult result) {
        String content = result.output() == null ? "" : result.output();
        boolean truncated = content.length() > TOOL_CONTENT_PREVIEW;
        if (truncated) {
            content = content.substring(0, TOOL_CONTENT_PREVIEW);
        }
        Map<String, Object> data = data("tool_call_id", result.toolCallId(),
                "name", result.toolName(), "status", toolStatus(result),
                "content", content, "tool_view", parseJson(result.toolView()));
        if (truncated) {
            data.put("content_truncated", true);
        }
        return data;
    }

    // 内容引用相对化为双根前缀路径，前端凭相对路径拼 raw URL；带类型/大小/展示名；无内容返回 null 不入帧
    private List<Map<String, Object>> content(String sessionId, List<ContentRef> refs) {
        if (refs.isEmpty()) {
            return null;
        }
        List<Map<String, Object>> out = new ArrayList<>();
        for (ContentRef ref : refs) {
            out.add(data("kind", ref.kind().name().toLowerCase(Locale.ROOT),
                    "path", workspace.relativize(sessionId, Path.of(ref.path())),
                    "media_type", ref.mediaType(), "size", ref.sizeBytes(), "name", ref.displayName()));
        }
        return out;
    }

    private Map<String, Object> todosData(List<Todo> todos) {
        List<Map<String, Object>> items = new ArrayList<>();
        for (Todo todo : todos) {
            items.add(data("id", todo.id(), "content", todo.content(), "status", lower(todo.status())));
        }
        return data("todos", items);
    }

    private List<Map<String, Object>> questions(List<InteractionChannel.Question.Ask> asks) {
        List<Map<String, Object>> result = new ArrayList<>();
        for (var ask : asks) {
            List<Map<String, Object>> options = new ArrayList<>();
            for (var option : ask.options()) {
                options.add(data("id", option.id(), "label", option.label()));
            }
            result.add(data("id", ask.id(), "text", ask.text(), "options", options,
                    "multiple", ask.multiple()));
        }
        return result;
    }

    private static Map<String, Object> usage(LlmUsage usage) {
        LlmUsage value = usage == null ? LlmUsage.ZERO : usage;
        return data("input_tokens", value.inputTokens(), "output_tokens", value.outputTokens());
    }

    private JsonNode parseJson(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        try {
            return mapper.readTree(value);
        } catch (Exception e) {
            return mapper.getNodeFactory().textNode(value);
        }
    }

    private WireEvent wire(String type, String sessionId, Integer turn, Map<String, Object> data) {
        return new WireEvent(type,
                envelope(type, sessionId, turn, Instant.now().toString(), data), false);
    }

    private static Map<String, Object> envelope(String type, String sessionId, Integer turn,
                                                String timestamp, Map<String, Object> data) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("v", 1);
        body.put("type", type);
        body.put("session_id", sessionId);
        if (turn != null) {
            body.put("turn", turn);
        }
        body.put("timestamp", timestamp);
        body.put("data", data);
        return body;
    }

    private static Map<String, Object> data(Object... keyValues) {
        Map<String, Object> value = new LinkedHashMap<>();
        for (int i = 0; i < keyValues.length; i += 2) {
            if (keyValues[i + 1] != null) {
                value.put(String.valueOf(keyValues[i]), keyValues[i + 1]);
            }
        }
        return value;
    }

    private static String toolStatus(ToolResult result) {
        if (result.denied()) {
            return "denied";
        }
        return result.success() ? "success" : "failed";
    }

    private static String lower(Enum<?> value) {
        return value.name().toLowerCase(Locale.ROOT);
    }

    public record WireEvent(String type, Map<String, Object> body, boolean closeStream) {
    }
}