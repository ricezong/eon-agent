package cn.kong.eon.tool.media;

import cn.kong.agent.engine.msg.ToolCall;
import cn.kong.agent.engine.msg.ToolResult;
import cn.kong.eon.reader.ReaderSearchService;
import cn.kong.eon.reader.ReaderTestGateway;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.List;

import static cn.kong.eon.reader.ReaderTestGateway.book;
import static cn.kong.eon.reader.ReaderTestGateway.comicSource;
import static org.assertj.core.api.Assertions.assertThat;

class ComicSearchToolTest {

    private final ObjectMapper mapper = new ObjectMapper();
    private ReaderSearchService reader;

    @AfterEach
    void tearDown() {
        if (reader != null) {
            reader.shutdown();
        }
    }

    private ComicSearchTool tool(ReaderTestGateway gateway) {
        reader = new ReaderSearchService(gateway, 5, 20);
        return new ComicSearchTool(mapper, reader);
    }

    private static ToolCall call(String args) {
        return new ToolCall("c1", "comic_search", args);
    }

    @Test
    void rendersComicResultsAndView() throws Exception {
        ReaderTestGateway gateway = new ReaderTestGateway(List.of(comicSource("comic_1", "包子漫画")))
                .respond("comic_1", List.of(
                        book("斗破苍穹", "", "comic_1", "包子漫画", "https://c/1")));
        ToolResult result = tool(gateway).execute(call("{\"keyword\":\"斗破苍穹\"}"), null);

        assertThat(result.success()).isTrue();
        assertThat(result.output())
                .startsWith("<untrusted source=\"comic_search\">")
                .contains("漫画搜索「斗破苍穹」：1 条结果")
                .contains("1. 《斗破苍穹》 ｜ 包子漫画")
                .contains("https://c/1");
        JsonNode view = mapper.readTree(result.toolView());
        assertThat(view.path("source").asText()).isEqualTo("漫画");
        assertThat(view.path("items").get(0).path("title").asText())
                .isEqualTo("《斗破苍穹》 · 包子漫画");
    }

    @Test
    void allComicSourcesFailedReturnsFailure() {
        ReaderTestGateway gateway = new ReaderTestGateway(List.of(comicSource("comic_1", "包子漫画")))
                .fail("comic_1", new IllegalStateException("不可用"));
        ToolResult result = tool(gateway).execute(call("{\"keyword\":\"斗破苍穹\"}"), null);

        assertThat(result.success()).isFalse();
        assertThat(result.output()).contains("所有漫画源搜索失败");
    }

    @Test
    void noResultsReturnsSuccessMessage() {
        ToolResult result = tool(new ReaderTestGateway(List.of(comicSource("comic_1", "包子漫画"))))
                .execute(call("{\"keyword\":\"不存在的漫画\"}"), null);

        assertThat(result.success()).isTrue();
        assertThat(result.output()).contains("未找到匹配的漫画").contains("结果可能不完整");
    }
}
