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

import java.io.BufferedReader;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Locale;
import java.util.Set;

/**
 * 读取工作区文本文件，支持行分页与 tool_result:// 引用取回。
 * 按后缀判定文本文件：图片与压缩包直接拒绝并给出替代做法，无后缀文件按文本尝试。
 */
public final class ReadFileTool implements Tool {

    private static final String SCHEMA = """
            {
              "type": "object",
              "properties": {
                "path": {"type": "string", "description": "工作区相对路径（download/ 或 upload/ 前缀），或 tool_result:// 引用"},
                "offset": {"type": "integer", "minimum": 1, "description": "文件起始行 / 引用字符偏移，默认 1"},
                "limit": {"type": "integer", "minimum": 1, "maximum": 500, "description": "文件最多行数 / 引用最多字符数，默认 200"}
              },
              "required": ["path"],
              "additionalProperties": false
            }
            """;
    private static final int MAX_RESULT_CHARS = 64_000;

    /** 可按文本读取的后缀（小写，不含点）。 */
    private static final Set<String> TEXT_SUFFIXES = Set.of(
            "md", "markdown", "txt", "text", "log", "csv", "tsv",
            "json", "jsonl", "yaml", "yml", "toml", "ini", "conf", "properties",
            "xml", "html", "htm", "css", "scss", "svg",
            "js", "ts", "jsx", "tsx", "vue", "java", "kt", "py", "go", "rs",
            "c", "h", "cpp", "hpp", "cs", "rb", "php", "sh", "bash", "ps1", "bat",
            "sql", "gradle", "sbt");
    /** 图片后缀：内容已在用户消息中直接可见。 */
    private static final Set<String> IMAGE_SUFFIXES = Set.of(
            "png", "jpg", "jpeg", "gif", "webp", "bmp", "tif", "tiff", "ico");
    /** 压缩包后缀：需先解压才能读取。 */
    private static final Set<String> ARCHIVE_SUFFIXES = Set.of(
            "zip", "tar", "gz", "tgz", "7z", "rar");

    private final ObjectMapper mapper;
    private final long maxFileBytes;

    public ReadFileTool(ObjectMapper mapper, long maxFileBytes) {
        this.mapper = mapper;
        this.maxFileBytes = maxFileBytes;
    }

    @Override
    public ToolDescriptor descriptor() {
        return new ToolDescriptor("read_file", "read_file",
                "读取工作区文本文件（按行分页）；支持 tool_result:// 引用（按字符分页）。",
                ToolKind.READ, SCHEMA, true, false);
    }

    @Override
    public Duration timeout(Duration fallback) {
        return Duration.ofSeconds(10);
    }

    @Override
    public boolean rederivableResult() {
        return true; // 结果可按 path/offset/limit 重新读取，压缩时无需落盘原文
    }

    @Override
    public ToolResult execute(ToolCall call, ToolContext context) {
        try {
            ObjectNode args = JsonArgs.parse(mapper, call);
            String path = JsonArgs.requiredText(args, "path");
            int offset = JsonArgs.integer(args, "offset", 1, 1, Integer.MAX_VALUE);
            int limit = JsonArgs.integer(args, "limit", 200, 1, 500);

            if (path.startsWith("tool_result://")) {
                String ref = path.substring("tool_result://".length());
                String content = context.toolResultStore().read(context.sessionId(), ref, offset - 1, limit);
                return content == null
                        ? ToolResult.failure(call, "工具结果引用不存在")
                        : ToolResult.success(call, content);
            }

            Path file = context.workspace().resolve(context.sessionId(), path);
            if (!Files.isRegularFile(file)) {
                return ToolResult.failure(call, "不是普通文件");
            }
            String fileName = file.getFileName().toString();
            if (!isTextFile(fileName)) {
                return ToolResult.failure(call, rejectMessage(fileName));
            }
            if (Files.size(file) > maxFileBytes) {
                return ToolResult.failure(call, "文件超过读取上限");
            }
            StringBuilder out = new StringBuilder();
            out.append("文件: ").append(context.workspace().relativize(context.sessionId(), file))
                    .append("（从第 ").append(offset).append(" 行起，最多 ").append(limit).append(" 行）\n\n");
            int lineNo = 0;
            int written = 0;
            try (BufferedReader reader = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
                String line;
                while ((line = reader.readLine()) != null) {
                    lineNo++;
                    if (lineNo < offset) {
                        continue;
                    }
                    if (written >= limit) {
                        break;
                    }
                    String rendered = lineNo + " | " + line + "\n";
                    if (out.length() + rendered.length() > MAX_RESULT_CHARS) {
                        out.append("... [已达到输出上限]\n");
                        break;
                    }
                    out.append(rendered);
                    written++;
                }
            }
            if (written == 0) {
                out.append("（该范围没有内容）");
            }
            return ToolResult.success(call, out.toString());
        } catch (CharacterCodingException e) {
            return ToolResult.failure(call, "文件不是 UTF-8 编码，无法按文本读取");
        } catch (IllegalArgumentException e) {
            return ToolResult.failure(call, e.getMessage());
        } catch (Exception e) {
            return ToolResult.failure(call, "读取失败: " + e.getMessage());
        }
    }

    /** 后缀（小写，不含点）；无后缀返回空串，含 .gitignore 这类点文件。 */
    private static String suffix(String fileName) {
        int dot = fileName.lastIndexOf('.');
        return dot <= 0 || dot == fileName.length() - 1
                ? "" : fileName.substring(dot + 1).toLowerCase(Locale.ROOT);
    }

    /** 是否可按文本读取：无后缀放行，其余须在白名单内。 */
    static boolean isTextFile(String fileName) {
        String suffix = suffix(fileName);
        return suffix.isEmpty() || TEXT_SUFFIXES.contains(suffix);
    }

    /** 非文本文件的拒绝文案：按后缀给出可行动的替代做法。 */
    private static String rejectMessage(String fileName) {
        String suffix = suffix(fileName);
        if (IMAGE_SUFFIXES.contains(suffix)) {
            return "图片已在消息中直接可见，无需读取";
        }
        if (ARCHIVE_SUFFIXES.contains(suffix)) {
            return "压缩包请用 unzip_file 解压后读取";
        }
        return "仅支持文本文件，不支持 ." + suffix;
    }
}
