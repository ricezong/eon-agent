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

import java.net.URI;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;

/**
 * 视频搜索：按片名给出资源所属平台的官方搜索页；按用户复制的详情页地址生成多条第三方解析地址。
 * 视频站不支持按名字直接给出播放地址，因此分两步走。
 */
public final class VideoSearchTool implements Tool {

    private static final String SCHEMA = """
            {
              "type": "object",
              "properties": {
                "query": {"type": "string", "description": "片名"},
                "platform": {"type": "string", "description": "视频平台：腾讯视频、爱奇艺、优酷、哔哩哔哩、芒果TV、搜狐视频、乐视、AcFun"},
                "page_url": {"type": "string", "description": "视频详情页完整地址"}
              },
              "additionalProperties": false
            }
            """;

    private final ObjectMapper mapper;

    public VideoSearchTool(ObjectMapper mapper) {
        this.mapper = mapper;
    }

    @Override
    public ToolDescriptor descriptor() {
        return new ToolDescriptor("video_search", "video_search",
                "查找视频资源：按片名返回资源所属平台的官方搜索入口；按视频详情页地址返回播放解析地址。",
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
            String query = JsonArgs.text(args, "query", null);
            String platform = JsonArgs.text(args, "platform", null);
            String pageUrl = JsonArgs.text(args, "page_url", null);
            if (pageUrl != null) {
                if (query != null || platform != null) {
                    return ToolResult.failure(call, "按详情页查询时只传 page_url，不要再传 query 或 platform");
                }
                return byPageUrl(call, pageUrl.strip());
            }
            if (query == null || platform == null) {
                return ToolResult.failure(call, "按片名查询需要同时提供 query 与 platform；按详情页查询请提供 page_url");
            }
            return byTitle(call, query.strip().replaceAll("\\s+", " "), platform.strip());
        } catch (IllegalArgumentException e) {
            return ToolResult.failure(call, e.getMessage());
        } catch (Exception e) {
            return ToolResult.failure(call, "视频搜索失败: " + e.getMessage());
        }
    }

    // 按片名 + 平台：只给该平台的官方搜索页，并提示用户复制详情页链接后再调用
    private ToolResult byTitle(ToolCall call, String query, String platform) {
        if (query.codePointCount(0, query.length()) > ResourceLinks.MAX_QUERY_CHARS) {
            return ToolResult.failure(call, "片名超过 " + ResourceLinks.MAX_QUERY_CHARS + " 字符");
        }
        Optional<ResourceLinks.SearchSite> site = ResourceLinks.videoPlatform(platform);
        if (site.isEmpty()) {
            String supported = String.join("、",
                    ResourceLinks.VIDEO_SEARCH_SITES.stream().map(ResourceLinks.SearchSite::name).toList());
            return ToolResult.failure(call, "暂不支持平台「" + platform + "」的官方搜索页；支持："
                    + supported + "。请改用 web_search 检索，或用 ask_question 让用户重选平台");
        }
        ResourceLinks.SearchSite target = site.get();
        String url = target.url(ResourceLinks.encodeQuery(query));
        List<Hit> hits = List.of(new Hit(target.name(), url, "", null));
        StringBuilder output = new StringBuilder();
        output.append("片名：").append(query).append("\n");
        output.append("平台：").append(target.name()).append("\n");
        output.append("官方搜索页：").append(url).append("\n\n");
        output.append("下一步：请用户打开该页面，进入视频详情页后复制地址栏完整链接，再通过提问表单粘贴回来。");
        return ToolResult.success(call, output.toString(),
                ToolViews.search(mapper, "视频站搜索", query, hits));
    }

    // 按播放页地址：给多条解析地址；音乐页面拦回音乐搜索，未匹配站点仍生成并提示
    private ToolResult byPageUrl(ToolCall call, String pageUrl) {
        URI uri;
        try {
            uri = ResourceLinks.normalizePageUrl(pageUrl);
        } catch (IllegalArgumentException e) {
            return ToolResult.failure(call, e.getMessage());
        }
        String host = uri.getHost().toLowerCase(Locale.ROOT);
        Optional<ResourceLinks.MusicSite> music = ResourceLinks.musicSite(host);
        if (music.isPresent()) {
            return ToolResult.failure(call, "该链接是音乐页面（" + music.get().name()
                    + "），请改用 music_search 按歌名搜索");
        }
        Optional<ResourceLinks.VideoSite> platform = ResourceLinks.videoSite(host);
        String encoded = ResourceLinks.encodeUrl(uri.toString());
        int longest = 0;
        for (ResourceLinks.ParseSource source : ResourceLinks.PARSE_SOURCES) {
            longest = Math.max(longest, source.url(encoded).length());
        }
        if (longest > ToolViews.MAX_URL) {
            return ToolResult.failure(call, "页面地址过长，生成的解析地址超出展示上限，请去掉问号后的跟踪参数后重试");
        }
        List<Hit> hits = new ArrayList<>();
        for (ResourceLinks.ParseSource source : ResourceLinks.PARSE_SOURCES) {
            hits.add(new Hit(source.selectable() ? source.name() + "（支持选集）" : source.name(),
                    source.url(encoded), "", null));
        }
        String platformName = platform.map(ResourceLinks.VideoSite::name)
                .orElse("未匹配常见视频站，仍生成解析地址");
        StringBuilder output = new StringBuilder();
        output.append("页面地址：").append(uri).append("\n");
        output.append("识别平台：").append(platformName).append("\n\n");
        output.append("解析地址（第三方解析服务，按响应速度排序；某条打不开就换下一条）：\n");
        appendNumbered(output, hits);
        output.append("\n以上地址由第三方站点提供，能否播放以对方页面为准。");
        return ToolResult.success(call, output.toString(),
                ToolViews.search(mapper, "解析源", platformName, hits));
    }

    private static void appendNumbered(StringBuilder output, List<Hit> hits) {
        for (int i = 0; i < hits.size(); i++) {
            output.append(i + 1).append(". ").append(hits.get(i).title())
                    .append("：").append(hits.get(i).url()).append("\n");
        }
    }
}
