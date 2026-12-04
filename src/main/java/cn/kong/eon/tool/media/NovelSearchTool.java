package cn.kong.eon.tool.media;

import cn.kong.agent.engine.msg.ToolCall;
import cn.kong.agent.engine.msg.ToolResult;
import cn.kong.agent.engine.port.tool.Tool;
import cn.kong.agent.engine.port.tool.ToolContext;
import cn.kong.agent.engine.port.tool.ToolDescriptor;
import cn.kong.agent.engine.port.tool.ToolKind;
import cn.kong.eon.reader.ReaderSearchService.SearchOutcome;
import cn.kong.eon.reader.ReaderSearchService;
import cn.kong.eon.tool.JsonArgs;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.time.Duration;

/**
 * 小说搜索：按书名或作者并行检索内置小说源，返回可访问的书籍页面与来源。
 */
public final class NovelSearchTool implements Tool {

    private static final String SCHEMA = """
            {
              "type": "object",
              "properties": {
                "keyword": {"type": "string", "description": "书名或作者，如“斗破苍穹”或“天蚕土豆”"}
              },
              "required": ["keyword"],
              "additionalProperties": false
            }
            """;

    /** JSON 参数解析与视图序列化。 */
    private final ObjectMapper mapper;
    /** 小说搜索编排。 */
    private final ReaderSearchService reader;

    public NovelSearchTool(ObjectMapper mapper, ReaderSearchService reader) {
        this.mapper = mapper;
        this.reader = reader;
    }

    @Override
    public ToolDescriptor descriptor() {
        return new ToolDescriptor("novel_search", "novel_search",
                "按书名或作者搜索小说，返回可访问的书籍页面与来源信息。",
                ToolKind.SEARCH, SCHEMA, true, false);
    }

    @Override
    public Duration timeout(Duration fallback) {
        return Duration.ofSeconds(20);
    }

    @Override
    public ToolResult execute(ToolCall call, ToolContext context) {
        try {
            ObjectNode args = JsonArgs.parse(mapper, call);
            String keyword = JsonArgs.requiredText(args, "keyword").strip().replaceAll("\\s+", " ");
            if (keyword.codePointCount(0, keyword.length()) > ReaderToolSupport.MAX_KEYWORD_CHARS) {
                return ToolResult.failure(call, "关键词超过 " + ReaderToolSupport.MAX_KEYWORD_CHARS + " 字符");
            }
            SearchOutcome outcome = reader.searchNovel(keyword);
            String failure = ReaderToolSupport.failure("小说", outcome);
            if (failure != null) {
                return ToolResult.failure(call, failure);
            }
            if (outcome.items().isEmpty()) {
                return ToolResult.success(call,
                        "未找到匹配的小说；书源可能不可用或限流，结果可能不完整，可换个书名或作者再试。");
            }
            return ToolResult.success(call,
                    ReaderToolSupport.render("novel_search", "小说", keyword, outcome),
                    ReaderToolSupport.view(mapper, "小说", keyword, outcome.items()));
        } catch (ReaderSearchService.ReaderUnavailableException e) {
            return ToolResult.failure(call, "小说搜索暂不可用: " + e.getMessage());
        } catch (IllegalArgumentException e) {
            return ToolResult.failure(call, e.getMessage());
        } catch (Exception e) {
            return ToolResult.failure(call, "小说搜索失败: " + e.getMessage());
        }
    }
}
