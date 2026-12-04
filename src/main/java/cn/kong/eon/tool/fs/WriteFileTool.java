package cn.kong.eon.tool.fs;

import cn.kong.agent.engine.msg.ToolCall;
import cn.kong.agent.engine.msg.ToolResult;
import cn.kong.agent.engine.port.tool.Tool;
import cn.kong.agent.engine.port.tool.ToolContext;
import cn.kong.agent.engine.port.tool.ToolDescriptor;
import cn.kong.agent.engine.port.tool.ToolKind;
import cn.kong.eon.tool.JsonArgs;
import cn.kong.eon.tool.ToolViews;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Duration;

/**
 * 写入工作区 download/：内容上限、tmp + 原子 rename。
 */
public final class WriteFileTool implements Tool {

    private static final String SCHEMA = """
            {
              "type": "object",
              "properties": {
                "path": {"type": "string", "description": "工作区相对写入路径（仅 download/ 前缀）"},
                "content": {"type": "string", "description": "UTF-8 文本内容"}
              },
              "required": ["path", "content"],
              "additionalProperties": false
            }
            """;

    private final ObjectMapper mapper;
    private final int maxContentChars;

    public WriteFileTool(ObjectMapper mapper, int maxContentChars) {
        this.mapper = mapper;
        this.maxContentChars = maxContentChars;
    }

    @Override
    public ToolDescriptor descriptor() {
        return new ToolDescriptor("write_file", "write_file",
                "把文本写入工作区 download/，用于保存报告或中间结果。",
                ToolKind.WRITE, SCHEMA, false, true);
    }

    @Override
    public boolean inline() {
        return true;
    }

    @Override
    public Duration timeout(Duration fallback) {
        return Duration.ofSeconds(10);
    }

    @Override
    public ToolResult execute(ToolCall call, ToolContext context) {
        try {
            ObjectNode args = JsonArgs.parse(mapper, call);
            String path = JsonArgs.requiredText(args, "path");
            String content = args.has("content") && args.get("content").isTextual()
                    ? args.get("content").asText() : null;
            if (content == null) {
                return ToolResult.failure(call, "缺少参数 'content'");
            }
            if (content.length() > maxContentChars) {
                return ToolResult.failure(call, "内容超过上限 " + maxContentChars + " 字符");
            }
            Path target = context.workspace().resolveWritable(context.sessionId(), path);
            Files.createDirectories(target.getParent());
            Path tmp = Files.createTempFile(target.getParent(), ".eon-write-", ".tmp");
            try {
                Files.writeString(tmp, content, StandardCharsets.UTF_8);
                try {
                    Files.move(tmp, target, StandardCopyOption.ATOMIC_MOVE,
                            StandardCopyOption.REPLACE_EXISTING);
                } catch (AtomicMoveNotSupportedException e) {
                    Files.deleteIfExists(tmp);
                    return ToolResult.failure(call, "当前文件系统不支持原子写入");
                }
            } finally {
                Files.deleteIfExists(tmp);
            }
            byte[] bytes = content.getBytes(StandardCharsets.UTF_8);
            String rel = context.workspace().relativize(context.sessionId(), target);
            return ToolResult.success(call, "已写入 " + rel + "（" + bytes.length + " 字节）",
                    ToolViews.fileOutput(mapper, rel, target.getFileName().toString(), bytes.length,
                            cn.kong.eon.file.MediaTypes.probe(target), "write"));
        } catch (IllegalArgumentException e) {
            return ToolResult.failure(call, e.getMessage());
        } catch (Exception e) {
            return ToolResult.failure(call, "写入失败: " + e.getMessage());
        }
    }
}
