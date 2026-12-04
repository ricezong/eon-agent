package cn.kong.eon.tool.agent;

import cn.kong.agent.engine.msg.ToolCall;
import cn.kong.agent.engine.msg.ToolResult;
import cn.kong.agent.engine.port.tool.Tool;
import cn.kong.agent.engine.port.tool.ToolContext;
import cn.kong.agent.engine.port.tool.ToolDescriptor;
import cn.kong.agent.engine.port.tool.ToolKind;
import cn.kong.eon.memory.MemoryAccess;
import cn.kong.eon.tool.JsonArgs;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.time.Duration;

/**
 * 写入一条跨会话用户记忆；是否值得记录由模型按提示词判断。
 */
public final class UpdateMemoryTool implements Tool {

    private static final String SCHEMA = """
            {
              "type": "object",
              "properties": {
                "content": {"type": "string", "description": "一条可复用的用户偏好或长期事实，不要写任务过程"}
              },
              "required": ["content"],
              "additionalProperties": false
            }
            """;

    private final ObjectMapper mapper;
    private final MemoryAccess store;
    private final int maxChars;

    public UpdateMemoryTool(ObjectMapper mapper, MemoryAccess store, int maxChars) {
        this.mapper = mapper;
        this.store = store;
        this.maxChars = maxChars;
    }

    @Override
    public ToolDescriptor descriptor() {
        return new ToolDescriptor("update_memory", "update_memory",
                "记住用户长期偏好或稳定事实；单条不超过 " + maxChars + " 字符。不要记录任务过程。",
                ToolKind.OTHER, SCHEMA, false, false);
    }

    @Override
    public Duration timeout(Duration fallback) {
        return Duration.ofSeconds(10);
    }

    @Override
    public ToolResult execute(ToolCall call, ToolContext context) {
        try {
            ObjectNode args = JsonArgs.parse(mapper, call);
            String content = JsonArgs.requiredText(args, "content").strip();
            if (content.length() > maxChars) {
                return ToolResult.failure(call, "记忆内容超过 " + maxChars + " 字符");
            }
            store.add(context.sessionId(), content);
            return ToolResult.success(call, "已写入记忆。");
        } catch (IllegalArgumentException e) {
            return ToolResult.failure(call, e.getMessage());
        } catch (Exception e) {
            return ToolResult.failure(call, "记忆写入失败: " + e.getMessage());
        }
    }
}