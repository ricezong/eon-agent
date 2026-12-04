package cn.kong.eon.tool.media;

import cn.kong.agent.engine.msg.ToolCall;
import cn.kong.agent.engine.msg.ToolResult;
import cn.kong.agent.engine.port.tool.Tool;
import cn.kong.agent.engine.port.tool.ToolContext;
import cn.kong.agent.engine.port.tool.ToolDescriptor;
import cn.kong.agent.engine.port.tool.ToolKind;
import cn.kong.eon.search.SearchProvider.Hit;
import cn.kong.eon.tool.JsonArgs;
import cn.kong.eon.tool.ToolViews;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

/**
 * 音乐搜索：按歌名给出第三方音乐入口与各音乐平台搜索页，只生成地址，不抓取、不下载。
 */
public final class MusicSearchTool implements Tool {

    private static final String SCHEMA = """
            {
              "type": "object",
              "properties": {
                "query": {"type": "string", "description": "歌名，可带歌手，如“晴天 周杰伦”"}
              },
              "required": ["query"],
              "additionalProperties": false
            }
            """;

    private final ObjectMapper mapper;

    public MusicSearchTool(ObjectMapper mapper) {
        this.mapper = mapper;
    }

    @Override
    public ToolDescriptor descriptor() {
        return new ToolDescriptor("music_search", "music_search",
                "按歌名查找音乐资源，返回可直接打开的搜索入口。",
                ToolKind.SEARCH, SCHEMA, true, false);
    }

    @Override
    public Duration timeout(Duration fallback) {
        return Duration.ofSeconds(5);
    }

    @Override
    public ToolResult execute(ToolCall call, ToolContext context) {
        try {
            ObjectNode args = JsonArgs.parse(mapper, call);
            String query = JsonArgs.requiredText(args, "query").strip().replaceAll("\\s+", " ");
            if (query.codePointCount(0, query.length()) > ResourceLinks.MAX_QUERY_CHARS) {
                return ToolResult.failure(call, "歌名超过 " + ResourceLinks.MAX_QUERY_CHARS + " 字符");
            }
            String encoded = ResourceLinks.encodeQuery(query);
            String entry = ResourceLinks.musicEntry(encoded);
            List<Hit> platforms = new ArrayList<>();
            for (ResourceLinks.SearchSite site : ResourceLinks.MUSIC_SEARCH_SITES) {
                platforms.add(new Hit(site.name(), site.url(encoded), "", null));
            }
            List<Hit> links = new ArrayList<>();
            links.add(new Hit("第三方音乐入口（jbsou）", entry, "", null));
            links.addAll(platforms);
            return ToolResult.success(call, render(query, entry, platforms),
                    ToolViews.search(mapper, "音乐入口", query, links));
        } catch (IllegalArgumentException e) {
            return ToolResult.failure(call, e.getMessage());
        } catch (Exception e) {
            return ToolResult.failure(call, "音乐搜索失败: " + e.getMessage());
        }
    }

    // 输出给模型：入口单独一行，平台搜索页编号列出，末尾说明来源性质
    private static String render(String query, String entry, List<Hit> platforms) {
        StringBuilder output = new StringBuilder();
        output.append("音乐入口：").append(query).append("\n\n");
        output.append("第三方入口（第三方站点，打开后按页面提示试听或获取）：\n")
                .append(entry).append("\n\n各平台搜索页（各平台官方页面）：\n");
        for (int i = 0; i < platforms.size(); i++) {
            output.append(i + 1).append(". ").append(platforms.get(i).title())
                    .append("：").append(platforms.get(i).url()).append("\n");
        }
        return output.append("\n平台搜索页为各平台官方页面；第三方入口由第三方站点提供，能否播放以对方页面为准。")
                .toString();
    }
}
