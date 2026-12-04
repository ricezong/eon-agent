package cn.kong.eon.tool.media;

import cn.kong.agent.engine.msg.ToolCall;
import cn.kong.agent.engine.msg.ToolResult;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;

class VideoSearchToolTest {

    private final ObjectMapper mapper = new ObjectMapper();
    private final VideoSearchTool tool = new VideoSearchTool(mapper);

    private ToolResult run(String args) {
        return tool.execute(new ToolCall("c1", "video_search", args), null);
    }

    private static long countLinks(String text) {
        return Pattern.compile("https?://").matcher(text).results().count();
    }

    @Test
    void titleModeReturnsSinglePlatformSearchPage() throws Exception {
        ToolResult result = run("{\"query\":\"庆余年\",\"platform\":\"腾讯视频\"}");

        assertThat(result.success()).isTrue();
        assertThat(result.output())
                .contains("片名：庆余年")
                .contains("平台：腾讯视频")
                .contains("https://v.qq.com/x/search/?q=%E5%BA%86%E4%BD%99%E5%B9%B4")
                .contains("官方搜索页")
                .contains("提问表单");
        assertThat(result.output()).doesNotContain("so.iqiyi.com");
        assertThat(countLinks(result.output())).isEqualTo(1);
        JsonNode view = mapper.readTree(result.toolView());
        assertThat(view.path("items").size()).isEqualTo(1);
        assertThat(view.path("items").get(0).path("title").asText()).isEqualTo("腾讯视频");
    }

    @ParameterizedTest
    @CsvSource({
            "腾讯视频, https://v.qq.com/x/search/?q=",
            "爱奇艺, https://so.iqiyi.com/so/q_",
            "优酷, https://so.youku.com/search_video/q_",
            "哔哩哔哩, https://search.bilibili.com/all?keyword=",
            "芒果TV, https://so.mgtv.com/so?k=",
            "搜狐视频, https://so.tv.sohu.com/mts?wd=",
            "乐视, https://so.le.com/s?wd=",
            "AcFun, https://www.acfun.cn/search?keyword="
    })
    void everyPlatformReturnsItsSearchPage(String platform, String prefix) {
        ToolResult result = run("{\"query\":\"庆余年\",\"platform\":\"" + platform + "\"}");

        assertThat(result.success()).isTrue();
        assertThat(result.output()).contains(prefix);
        assertThat(countLinks(result.output())).isEqualTo(1);
    }

    @Test
    void fullWidthSpaceInPlatformIsIgnored() {
        ToolResult result = run("{\"query\":\"庆余年\",\"platform\":\"腾讯　视频\"}");

        assertThat(result.success()).isTrue();
        assertThat(result.output()).contains("https://v.qq.com/x/search/?q=");
    }

    @Test
    void platformAliasesAreAccepted() {
        assertThat(run("{\"query\":\"庆余年\",\"platform\":\"腾讯\"}").output())
                .contains("https://v.qq.com/x/search/?q=");
        assertThat(run("{\"query\":\"庆余年\",\"platform\":\"B站\"}").output())
                .contains("https://search.bilibili.com/all?keyword=");
        assertThat(run("{\"query\":\"庆余年\",\"platform\":\" 芒果TV \"}").output())
                .contains("https://so.mgtv.com/so?k=");
    }

    @Test
    void unknownPlatformFails() {
        ToolResult result = run("{\"query\":\"庆余年\",\"platform\":\"咪咕\"}");

        assertThat(result.success()).isFalse();
        assertThat(result.output()).contains("不支持")
                .contains("腾讯视频").contains("AcFun")
                .contains("ask_question");
    }

    @Test
    void missingPlatformFails() {
        ToolResult result = run("{\"query\":\"庆余年\"}");

        assertThat(result.success()).isFalse();
        assertThat(result.output()).contains("query 与 platform");
    }

    @Test
    void pageUrlModeReturnsParseLinks() throws Exception {
        ToolResult result = run("{\"page_url\":\"https://v.qq.com/x/cover/mzc0020yk5u0j3s.html\"}");

        assertThat(result.success()).isTrue();
        assertThat(result.output())
                .contains("识别平台：腾讯视频")
                .contains("https://im1907.top/?jx=https%3A%2F%2Fv.qq.com%2Fx%2Fcover%2Fmzc0020yk5u0j3s.html")
                .contains("TXNQ解析（支持选集）")
                .endsWith("能否播放以对方页面为准。");
        JsonNode view = mapper.readTree(result.toolView());
        assertThat(view.path("items").size()).isEqualTo(9);
        assertThat(view.path("items").get(3).path("url").asText())
                .endsWith("&jk=%E5%8E%BB%E6%8F%92%E6%92%AD");
    }

    @Test
    void existingEscapesArePreserved() {
        ToolResult result = run("{\"page_url\":\"https://v.qq.com/x/search/?q=%E5%BA%86\"}");

        assertThat(result.success()).isTrue();
        assertThat(result.output()).contains("%3Fq%3D%E5%BA%86").doesNotContain("%25");
    }

    @Test
    void encodingKeepsOnlyCompleteEscapes() {
        assertThat(ResourceLinks.encodeUrl("https://a.com/%2")).isEqualTo("https%3A%2F%2Fa.com%2F%252");
        assertThat(ResourceLinks.encodeUrl("%e5%ba%86")).isEqualTo("%e5%ba%86");
        assertThat(ResourceLinks.encodeUrl("%%E5")).isEqualTo("%25%E5");
        assertThat(ResourceLinks.encodeQuery("a b~-_.")).isEqualTo("a%20b~-_.");
    }

    @Test
    void nonHttpSchemeFails() {
        ToolResult result = run("{\"page_url\":\"ftp://example.com/a\"}");

        assertThat(result.success()).isFalse();
        assertThat(result.output()).contains("http");
    }

    @Test
    void userInfoIsRejected() {
        ToolResult result = run("{\"page_url\":\"https://user:pass@v.qq.com/x/cover/a.html\"}");

        assertThat(result.success()).isFalse();
        assertThat(result.output()).contains("用户信息");
    }

    @Test
    void invalidPortIsRejected() {
        ToolResult result = run("{\"page_url\":\"https://v.qq.com:99999/x\"}");

        assertThat(result.success()).isFalse();
        assertThat(result.output()).contains("端口");
    }

    @Test
    void longPageUrlKeepsFullViewUrl() throws Exception {
        String longUrl = "https://v.qq.com/x/cover/" + "a".repeat(600) + ".html";
        ToolResult result = run("{\"page_url\":\"" + longUrl + "\"}");

        assertThat(result.success()).isTrue();
        JsonNode view = mapper.readTree(result.toolView());
        assertThat(view.path("items").size()).isEqualTo(9);
        assertThat(view.path("items").get(0).path("url").asText())
                .doesNotContain("…").endsWith(".html");
    }

    @Test
    void tooLongEncodedUrlFailsInsteadOfClipping() {
        String longUrl = "https://v.qq.com/x/cover/" + "汉".repeat(800) + ".html";
        ToolResult result = run("{\"page_url\":\"" + longUrl + "\"}");

        assertThat(result.success()).isFalse();
        assertThat(result.output()).contains("过长");
    }

    @Test
    void maxLengthPageUrlKeepsViewUrlsIntact() throws Exception {
        String longUrl = "https://v.qq.com/x/cover/" + "a".repeat(2000) + ".html";
        ToolResult result = run("{\"page_url\":\"" + longUrl + "\"}");

        assertThat(result.success()).isTrue();
        JsonNode view = mapper.readTree(result.toolView());
        assertThat(view.path("truncated").asBoolean()).isTrue();
        assertThat(view.path("items").size()).isLessThan(9);
        assertThat(view.path("items").get(0).path("url").asText())
                .doesNotContain("…").endsWith(".html");
    }

    @Test
    void bareDomainGetsHttps() {
        ToolResult result = run("{\"page_url\":\"v.qq.com/x/cover/abc.html\"}");

        assertThat(result.success()).isTrue();
        assertThat(result.output()).contains("https%3A%2F%2Fv.qq.com%2Fx%2Fcover%2Fabc.html");
    }

    @Test
    void musicPageIsRejectedWithMusicToolHint() {
        ToolResult result = run("{\"page_url\":\"https://music.163.com/song?id=1\"}");

        assertThat(result.success()).isFalse();
        assertThat(result.output()).contains("music_search").contains("网易云音乐");
    }

    @Test
    void unknownHostStillBuildsLinks() {
        ToolResult result = run("{\"page_url\":\"https://example.com/play/1\"}");

        assertThat(result.success()).isTrue();
        assertThat(result.output()).contains("未匹配常见视频站").contains("im1907.top");
    }

    @Test
    void pageUrlWithOtherParametersFails() {
        ToolResult result = run("{\"query\":\"庆余年\",\"platform\":\"腾讯视频\",\"page_url\":\"https://v.qq.com/x/cover/a.html\"}");

        assertThat(result.success()).isFalse();
        assertThat(result.output()).contains("只传 page_url");
    }

    @Test
    void noParametersFail() {
        ToolResult result = run("{}");

        assertThat(result.success()).isFalse();
        assertThat(result.output()).contains("query 与 platform");
    }

    @Test
    void invalidUrlFails() {
        ToolResult result = run("{\"page_url\":\"javascript:alert(1)\"}");

        assertThat(result.success()).isFalse();
        assertThat(result.output()).contains("格式无效");
    }

    @Test
    void tooLongPageUrlFails() {
        String longUrl = "https://example.com/" + "x".repeat(ResourceLinks.MAX_PAGE_URL_CHARS);
        ToolResult result = run("{\"page_url\":\"" + longUrl + "\"}");

        assertThat(result.success()).isFalse();
        assertThat(result.output()).contains("超过");
    }
}
