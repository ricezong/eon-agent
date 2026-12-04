package cn.kong.eon.tool.fs;

import cn.kong.agent.engine.msg.ToolCall;
import cn.kong.agent.engine.msg.ToolResult;
import cn.kong.agent.engine.port.tool.Tool;
import cn.kong.agent.engine.port.tool.ToolContext;
import cn.kong.agent.engine.port.tool.ToolDescriptor;
import cn.kong.agent.engine.port.tool.ToolKind;
import cn.kong.eon.tool.JsonArgs;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.stream.Stream;

/**
 * 列出工作区目录，默认向下展开三层；不跟随符号链接。
 */
public final class ListDirTool implements Tool {

    private static final String SCHEMA = """
            {
              "type": "object",
              "properties": {
                "path": {"type": "string", "description": "工作区相对目录（download/ 或 upload/ 前缀），默认 download"},
                "depth": {"type": "integer", "minimum": 1, "maximum": 3, "description": "向下展开的层数，默认 3"}
              },
              "additionalProperties": false
            }
            """;

    /** 目录在前、同层按名称排序。 */
    private static final Comparator<Path> ORDER = Comparator
            .comparing((Path path) -> !Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS))
            .thenComparing(path -> path.getFileName().toString());

    private final ObjectMapper mapper;
    private final int maxEntries;

    public ListDirTool(ObjectMapper mapper, int maxEntries) {
        this.mapper = mapper;
        this.maxEntries = maxEntries;
    }

    @Override
    public ToolDescriptor descriptor() {
        return new ToolDescriptor("list_dir", "list_dir",
                "列出工作区目录（download/ 或 upload/），默认展开三层。",
                ToolKind.READ, SCHEMA, true, false);
    }

    @Override
    public Duration timeout(Duration fallback) {
        return Duration.ofSeconds(10);
    }

    @Override
    public ToolResult execute(ToolCall call, ToolContext context) {
        try {
            ObjectNode args = JsonArgs.parse(mapper, call);
            String path = JsonArgs.text(args, "path", "download");
            int depth = JsonArgs.integer(args, "depth", 3, 1, 3);
            Path dir = context.workspace().resolve(context.sessionId(), path);
            if (!Files.isDirectory(dir)) {
                return ToolResult.failure(call, "不是目录");
            }
            List<Entry> entries = new ArrayList<>();
            boolean truncated = collect(dir, depth, 1, entries);
            StringBuilder out = new StringBuilder("目录: ")
                    .append(context.workspace().relativize(context.sessionId(), dir))
                    .append("（展开 ").append(depth).append(" 层）\n\n");
            for (Entry entry : entries) {
                out.append("  ".repeat(entry.level() - 1));
                switch (entry.kind()) {
                    case 'D' -> out.append("[D] ").append(entry.name()).append("/\n");
                    case 'L' -> out.append("[L] ").append(entry.name()).append("（符号链接，未跟随）\n");
                    default -> out.append("[F] ").append(entry.name())
                            .append(" (").append(entry.size()).append(" 字节)\n");
                }
            }
            if (entries.isEmpty()) {
                out.append("（空目录）\n");
            }
            if (truncated) {
                out.append("... [条目超过上限 ").append(maxEntries)
                        .append("，缩小 depth 或指定子目录继续]\n");
            }
            return ToolResult.success(call, out.toString());
        } catch (IllegalArgumentException e) {
            return ToolResult.failure(call, e.getMessage());
        } catch (Exception e) {
            return ToolResult.failure(call, "列目录失败: " + e.getMessage());
        }
    }

    /**
     * 深度优先收集条目，超过上限即停止。
     *
     * @return 是否因条目上限被截断
     */
    private boolean collect(Path dir, int maxDepth, int level, List<Entry> entries) {
        if (level > maxDepth) {
            return false;
        }
        List<Path> children;
        try (Stream<Path> stream = Files.list(dir)) {
            children = stream.sorted(ORDER).toList();
        } catch (IOException e) {
            return false; // 目录不可读时跳过该子树
        }
        for (Path child : children) {
            if (entries.size() >= maxEntries) {
                return true;
            }
            boolean symlink = Files.isSymbolicLink(child);
            boolean directory = !symlink && Files.isDirectory(child, LinkOption.NOFOLLOW_LINKS);
            long size = directory || symlink ? -1 : sizeOf(child);
            entries.add(new Entry(child.getFileName().toString(), level,
                    symlink ? 'L' : directory ? 'D' : 'F', size));
            if (directory && collect(child, maxDepth, level + 1, entries)) {
                return true;
            }
        }
        return false;
    }

    private static long sizeOf(Path path) {
        try {
            return Files.size(path);
        } catch (IOException e) {
            return -1;
        }
    }

    /** 单个条目：名称、层级、类型与字节数（目录/链接为 -1）。 */
    private record Entry(String name, int level, char kind, long size) {
    }
}
