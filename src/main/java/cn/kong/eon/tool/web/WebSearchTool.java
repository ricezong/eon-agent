package cn.kong.eon.tool.web;

import cn.kong.agent.engine.msg.ToolCall;
import cn.kong.agent.engine.msg.ToolResult;
import cn.kong.agent.engine.port.tool.Tool;
import cn.kong.agent.engine.port.tool.ToolContext;
import cn.kong.agent.engine.port.tool.ToolDescriptor;
import cn.kong.agent.engine.port.tool.ToolKind;
import cn.kong.eon.search.SearchException;
import cn.kong.eon.search.SearchProvider.Hit;
import cn.kong.eon.search.SearchProvider.Query;
import cn.kong.eon.search.SearchProvider.Response;
import cn.kong.eon.search.SearchProvider;
import cn.kong.eon.tool.JsonArgs;
import cn.kong.eon.tool.ToolViews;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.time.Duration;
import java.util.List;
import java.util.Map;

/**
 * 统一网页检索：按 source 选择提供方（tavily 通用/国际，baidu 中文），结果归一化为带编号/URL/摘要的文本。
 */
public final class WebSearchTool implements Tool {

    private static final String SCHEMA = """
            {
              "type": "object",
              "properties": {
                "query": {"type": "string", "description": "检索关键词或自然语言问题"},
                "source": {"type": "string", "enum": ["tavily", "baidu"], "description": "检索源：tavily 通用/国际调研（默认），baidu 中文娱乐/八卦/短剧"},
                "topic": {"type": "string", "enum": ["general", "news"], "description": "主题：general 通用，news 新闻"},
                "max_results": {"type": "integer", "minimum": 1, "maximum": 20, "description": "返回条数"},
                "site_filter": {"type": "string", "description": "限定站点域名，可选"},
                "recency_filter": {"type": "string", "enum": ["week", "month", "semiyear", "year"], "description": "时效过滤，可选；完整历史脉络不要限定"}
              },
              "required": ["query"],
              "additionalProperties": false
            }
            """;

    private final ObjectMapper mapper;
    private final Map<String, SearchProvider> providers; // 按 source 名索引的提供方
    private final String defaultSource; // 未指定 source 时的默认源
    private final int defaultTopK; // 默认返回条数
    private final String defaultRecency; // 默认时效，null 表示不限
    private final Duration timeout;

    public WebSearchTool(ObjectMapper mapper, Map<String, SearchProvider> providers,
                         String defaultSource, int defaultTopK, String defaultRecency, Duration timeout) {
        this.mapper = mapper;
        this.providers = Map.copyOf(providers);
        this.defaultSource = defaultSource;
        this.defaultTopK = defaultTopK;
        this.defaultRecency = defaultRecency;
        this.timeout = timeout;
    }

    @Override
    public ToolDescriptor descriptor() {
        return new ToolDescriptor("web_search", "web_search",
                "检索公开网页，返回标题、URL 与摘要；需要正文时再用 web_fetch。source 选源：tavily 通用/国际，baidu 中文。",
                ToolKind.SEARCH, SCHEMA, true, false);
    }

    @Override
    public Duration timeout(Duration fallback) {
        return timeout;
    }

    @Override
    public ToolResult execute(ToolCall call, ToolContext context) {
        try {
            ObjectNode args = JsonArgs.parse(mapper, call);
            String query = JsonArgs.requiredText(args, "query");
            String source = JsonArgs.text(args, "source", defaultSource);
            SearchProvider provider = providers.get(source);
            if (provider == null) {
                return ToolResult.failure(call, "未知检索源: " + source);
            }
            int topK = JsonArgs.integer(args, "max_results", defaultTopK, 1, 20);
            String site = JsonArgs.text(args, "site_filter", null);
            String recency = JsonArgs.text(args, "recency_filter", defaultRecency);
            String topic = JsonArgs.text(args, "topic", "general");
            Response response = provider.search(new Query(query, topK, site, recency, topic));
            String output = render(source, query, response);
            return ToolResult.success(call, output, ToolViews.search(mapper, source, query, response.hits()));
        } catch (IllegalArgumentException | SearchException e) {
            return ToolResult.failure(call, e.getMessage());
        } catch (Exception e) {
            return ToolResult.failure(call, "搜索失败: " + e.getMessage());
        }
    }

    // 归一化渲染：AI 摘要置顶 + 编号结果（标题/URL/日期/摘要），统一 untrusted 包裹防注入
    private static String render(String source, String query, Response response) {
        StringBuilder sb = new StringBuilder("<untrusted source=\"web_search\">\n");
        sb.append("检索源 ").append(source).append("，query: ").append(escape(query)).append("\n");
        if (response.answer() != null) {
            sb.append("AI 摘要: ").append(escape(response.answer())).append("\n");
        }
        List<Hit> hits = response.hits();
        if (hits.isEmpty()) {
            return sb.append("未找到结果。\n</untrusted>").toString();
        }
        sb.append("共找到 ").append(hits.size()).append(" 条结果：\n\n");
        for (int i = 0; i < hits.size(); i++) {
            Hit hit = hits.get(i);
            sb.append(i + 1).append(". ").append(escape(hit.title())).append("\n")
                    .append("   URL: ").append(escape(hit.url())).append("\n");
            if (hit.date() != null && !hit.date().isBlank()) {
                sb.append("   日期: ").append(escape(hit.date())).append("\n");
            }
            sb.append("   摘要: ").append(escape(hit.snippet())).append("\n\n");
        }
        return sb.append("</untrusted>").toString();
    }

    // 转义闭合标记，防止来源内容伪造 untrusted 边界
    private static String escape(String text) {
        return text == null ? "" : text.replace("</untrusted>", "&lt;/untrusted&gt;");
    }
}