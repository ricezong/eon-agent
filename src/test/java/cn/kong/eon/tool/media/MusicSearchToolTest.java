package cn.kong.eon.tool.media;

import cn.kong.agent.engine.msg.ToolCall;
import cn.kong.agent.engine.msg.ToolResult;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class MusicSearchToolTest {

    private final ObjectMapper mapper = new ObjectMapper();
    private final MusicSearchTool tool = new MusicSearchTool(mapper);

    private ToolResult run(String args) {
        return tool.execute(new ToolCall("c1", "music_search", args), null);
    }

    @Test
    void returnsThirdPartyEntryAndPlatformSearchPages() throws Exception {
        ToolResult result = run("{\"query\":\"晴天\"}");

        assertThat(result.success()).isTrue();
        assertThat(result.output())
                .contains("https://www.jbsou.cn/?name=%E6%99%B4%E5%A4%A9&type=qq")
                .contains("网易云音乐").contains("QQ音乐").contains("酷狗音乐")
                .contains("酷我音乐").contains("喜马拉雅")
                .contains("以对方页面为准");
        JsonNode view = mapper.readTree(result.toolView());
        assertThat(view.path("type").asText()).isEqualTo("search_results");
        assertThat(view.path("items").size()).isEqualTo(6);
        assertThat(view.path("items").get(0).path("url").asText()).contains("jbsou.cn");
    }

    @Test
    void encodesSpacesAndSymbols() {
        ToolResult result = run("{\"query\":\"晴天 周杰伦&+\"}");

        assertThat(result.success()).isTrue();
        assertThat(result.output())
                .contains("name=%E6%99%B4%E5%A4%A9%20%E5%91%A8%E6%9D%B0%E4%BC%A6%26%2B&type=qq");
    }

    @Test
    void strictEncodingEncodesPercentSign() {
        ToolResult result = run("{\"query\":\"100%晴天\"}");

        assertThat(result.success()).isTrue();
        assertThat(result.output()).contains("%25%E6%99%B4%E5%A4%A9");
    }

    @Test
    void blankQueryFails() {
        ToolResult result = run("{\"query\":\"   \"}");

        assertThat(result.success()).isFalse();
        assertThat(result.output()).contains("query");
    }

    @Test
    void tooLongQueryFails() {
        String longQuery = "歌".repeat(ResourceLinks.MAX_QUERY_CHARS + 1);
        ToolResult result = run("{\"query\":\"" + longQuery + "\"}");

        assertThat(result.success()).isFalse();
        assertThat(result.output()).contains("超过");
    }

    @Test
    void malformedArgumentsFail() {
        ToolResult result = run("{not json");

        assertThat(result.success()).isFalse();
        assertThat(result.output()).contains("执行失败");
    }
}
