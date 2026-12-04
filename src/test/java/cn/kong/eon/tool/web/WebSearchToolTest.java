package cn.kong.eon.tool.web;

import cn.kong.agent.engine.msg.ToolCall;
import cn.kong.agent.engine.msg.ToolResult;
import cn.kong.eon.search.BaiduSearchProvider;
import cn.kong.eon.search.SearchException;
import cn.kong.eon.search.SearchProvider.Query;
import cn.kong.eon.search.SearchProvider.Response;
import cn.kong.eon.search.SearchProvider;
import cn.kong.eon.search.TavilySearchProvider;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class WebSearchToolTest {

    private final ObjectMapper mapper = new ObjectMapper();
    private HttpServer server;
    private String baseUrl;
    private volatile String responseBody = "{}";
    private volatile int responseStatus = 200;
    private final AtomicReference<String> lastPath = new AtomicReference<>();
    private final AtomicReference<String> lastBody = new AtomicReference<>();
    private final AtomicReference<String> lastAuth = new AtomicReference<>();

    @BeforeEach
    void startStub() throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            lastPath.set(exchange.getRequestURI().getPath());
            lastBody.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            lastAuth.set(exchange.getRequestHeaders().getFirst("Authorization"));
            byte[] bytes = responseBody.getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(responseStatus, bytes.length);
            exchange.getResponseBody().write(bytes);
            exchange.close();
        });
        server.start();
        baseUrl = "http://127.0.0.1:" + server.getAddress().getPort();
    }

    @AfterEach
    void stopStub() {
        server.stop(0);
    }

    private TavilySearchProvider tavily() {
        return new TavilySearchProvider(mapper, java.net.http.HttpClient.newHttpClient(), "test-key", baseUrl, Duration.ofSeconds(5));
    }

    private BaiduSearchProvider baidu() {
        return new BaiduSearchProvider(mapper, java.net.http.HttpClient.newHttpClient(), "test-key", baseUrl, "baidu_search_v2", Duration.ofSeconds(5));
    }

    private WebSearchTool tool() {
        Map<String, SearchProvider> providers = Map.of("tavily", tavily(), "baidu", baidu());
        return new WebSearchTool(mapper, providers, "tavily", 10, null, Duration.ofSeconds(5));
    }

    private static ToolCall call(String args) {
        return new ToolCall("c1", "web_search", args);
    }

    @Test
    void tavilyParsesResultsAndAnswer() {
        responseBody = "{\"answer\":\"摘要\",\"results\":[{\"title\":\"标题\",\"url\":\"https://a.com\",\"content\":\"正文\",\"score\":0.9}]}";
        Response response = tavily().search(new Query("俄乌", 5, null, null, "general"));
        assertThat(response.answer()).isEqualTo("摘要");
        assertThat(response.hits()).hasSize(1);
        assertThat(response.hits().get(0).title()).isEqualTo("标题");
        assertThat(response.hits().get(0).url()).isEqualTo("https://a.com");
        assertThat(response.hits().get(0).snippet()).isEqualTo("正文");
        assertThat(lastPath.get()).isEqualTo("/search");
        assertThat(lastAuth.get()).isEqualTo("Bearer test-key");
        assertThat(lastBody.get()).contains("俄乌");
    }

    @Test
    void baiduParsesReferences() {
        responseBody = "{\"references\":[{\"title\":\"中文标题\",\"url\":\"https://b.com\",\"content\":\"中文摘要\",\"date\":\"2026-01-01\"}]}";
        Response response = baidu().search(new Query("短剧", 5, null, null, "general"));
        assertThat(response.hits()).hasSize(1);
        assertThat(response.hits().get(0).title()).isEqualTo("中文标题");
        assertThat(response.hits().get(0).date()).isEqualTo("2026-01-01");
        assertThat(response.answer()).isNull();
        assertThat(lastPath.get()).isEqualTo("/v2/ai_search/web_search");
    }

    @Test
    void baiduApiErrorThrows() {
        responseBody = "{\"code\":\"err\",\"message\":\"配额不足\"}";
        assertThatThrownBy(() -> baidu().search(new Query("q", 5, null, null, "general")))
                .isInstanceOf(SearchException.class)
                .hasMessageContaining("配额不足");
    }

    @Test
    void missingKeyThrows() {
        TavilySearchProvider noKey = new TavilySearchProvider(mapper, java.net.http.HttpClient.newHttpClient(), "", baseUrl, Duration.ofSeconds(5));
        assertThatThrownBy(() -> noKey.search(new Query("q", 5, null, null, "general")))
                .isInstanceOf(SearchException.class)
                .hasMessageContaining("未配置");
    }

    @Test
    void toolRoutesToBaidu() {
        responseBody = "{\"references\":[{\"title\":\"百度结果\",\"url\":\"https://b.com\",\"content\":\"c\",\"date\":\"\"}]}";
        ToolResult result = tool().execute(call("{\"query\":\"短剧\",\"source\":\"baidu\"}"), null);
        assertThat(result.success()).isTrue();
        assertThat(result.output()).contains("百度结果").contains("https://b.com").contains("<untrusted");
        assertThat(lastPath.get()).isEqualTo("/v2/ai_search/web_search");
    }

    @Test
    void toolDefaultsToTavily() {
        responseBody = "{\"results\":[{\"title\":\"Tavily结果\",\"url\":\"https://t.com\",\"content\":\"c\"}]}";
        ToolResult result = tool().execute(call("{\"query\":\"news\"}"), null);
        assertThat(result.success()).isTrue();
        assertThat(result.output()).contains("Tavily结果");
        assertThat(lastPath.get()).isEqualTo("/search");
    }

    @Test
    void toolUnknownSourceFails() {
        ToolResult result = tool().execute(call("{\"query\":\"q\",\"source\":\"xxx\"}"), null);
        assertThat(result.success()).isFalse();
        assertThat(result.output()).contains("未知检索源");
    }

    @Test
    void toolHttpErrorFails() {
        responseStatus = 500;
        ToolResult result = tool().execute(call("{\"query\":\"q\"}"), null);
        assertThat(result.success()).isFalse();
        assertThat(result.output()).contains("HTTP 500");
    }
}