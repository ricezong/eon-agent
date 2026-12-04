package cn.kong.eon.tool.web;

import cn.kong.agent.engine.msg.ToolCall;
import cn.kong.agent.engine.msg.ToolResult;
import cn.kong.agent.engine.port.tool.ToolContext;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.CookieManager;
import java.net.CookiePolicy;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.zip.GZIPOutputStream;

import static org.assertj.core.api.Assertions.assertThat;

/** 抓取契约：压缩、编码、Cookie、重试、挑战页识别、正文抽取、非文本拒绝。 */
class WebFetchToolHttpTest {

    private HttpServer server;
    private final ObjectMapper mapper = new ObjectMapper();
    private final ExecutorService pool = Executors.newFixedThreadPool(3);

    @BeforeEach
    void start() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.setExecutor(pool);
        server.start();
    }

    @AfterEach
    void stop() {
        server.stop(0);
        pool.shutdownNow();
    }

    private String url(String path) {
        return "http://127.0.0.1:" + server.getAddress().getPort() + path;
    }

    private ToolResult fetch(String path) {
        CookieManager cookies = new CookieManager(null, CookiePolicy.ACCEPT_ALL);
        HttpClient client = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(3))
                .followRedirects(HttpClient.Redirect.NEVER)
                .cookieHandler(cookies)
                .build();
        WebFetchTool tool = new WebFetchTool(mapper, client, 50_000, 5,
                Duration.ofSeconds(5), Duration.ofSeconds(10), pool,
                new WebFetchTool.Policy("TestBrowser/1.0", 5, 1), URI::create);
        return tool.execute(new ToolCall("c1", "web_fetch",
                "{\"urls\":[\"" + url(path) + "\"]}"),
                new ToolContext("s", 1, null, null, null, null));
    }

    private static void respond(HttpExchange exchange, int status, String contentType, byte[] body)
            throws IOException {
        exchange.getResponseHeaders().add("Content-Type", contentType);
        exchange.sendResponseHeaders(status, body.length);
        exchange.getResponseBody().write(body);
        exchange.close();
    }

    private static byte[] gzip(String text) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (GZIPOutputStream gzip = new GZIPOutputStream(out)) {
            gzip.write(text.getBytes(StandardCharsets.UTF_8));
        }
        return out.toByteArray();
    }

    @Test
    void decodesGzipResponse() throws IOException {
        server.createContext("/gzip", exchange -> {
            byte[] body = gzip("<html><body>压缩后的正文</body></html>");
            exchange.getResponseHeaders().add("Content-Encoding", "gzip");
            respond(exchange, 200, "text/html; charset=utf-8", body);
        });

        ToolResult result = fetch("/gzip");

        assertThat(result.output()).contains("压缩后的正文");
    }

    @Test
    void decodesGbkPage() throws IOException {
        server.createContext("/gbk", exchange -> {
            byte[] body = "<html><body>中文标题</body></html>".getBytes(Charset.forName("GBK"));
            respond(exchange, 200, "text/html; charset=gbk", body);
        });

        ToolResult result = fetch("/gbk");

        assertThat(result.output()).contains("中文标题");
    }

    @Test
    void keepsCookieAcrossRedirect() throws IOException {
        server.createContext("/cookie-start", exchange -> {
            exchange.getResponseHeaders().add("Set-Cookie", "sid=abc; Path=/");
            exchange.getResponseHeaders().add("Location", "/cookie-end");
            exchange.sendResponseHeaders(302, -1);
            exchange.close();
        });
        server.createContext("/cookie-end", exchange -> {
            String cookie = exchange.getRequestHeaders().getFirst("Cookie");
            String body = cookie != null && cookie.contains("sid=abc")
                    ? "<html><body>cookie ok</body></html>"
                    : "<html><body>cookie missing</body></html>";
            respond(exchange, 200, "text/html; charset=utf-8", body.getBytes(StandardCharsets.UTF_8));
        });

        ToolResult result = fetch("/cookie-start");

        assertThat(result.output()).contains("cookie ok").doesNotContain("cookie missing");
    }

    @Test
    void retriesOnServiceUnavailable() throws IOException {
        AtomicInteger hits = new AtomicInteger();
        server.createContext("/retry", exchange -> {
            if (hits.incrementAndGet() == 1) {
                respond(exchange, 503, "text/html; charset=utf-8",
                        "<html><body>busy</body></html>".getBytes(StandardCharsets.UTF_8));
                return;
            }
            respond(exchange, 200, "text/html; charset=utf-8",
                    "<html><body>second try</body></html>".getBytes(StandardCharsets.UTF_8));
        });

        ToolResult result = fetch("/retry");

        assertThat(hits.get()).isEqualTo(2);
        assertThat(result.output()).contains("second try");
    }

    @Test
    void reportsChallengePage() throws IOException {
        server.createContext("/challenge", exchange -> respond(exchange, 200, "text/html; charset=utf-8",
                "<html><head><title>Just a moment...</title></head><body>Enable JavaScript and cookies to continue</body></html>"
                        .getBytes(StandardCharsets.UTF_8)));

        ToolResult result = fetch("/challenge");

        assertThat(result.output()).contains("人机校验");
    }

    @Test
    void extractsArticleBody() throws IOException {
        server.createContext("/article", exchange -> respond(exchange, 200, "text/html; charset=utf-8",
                ("<html><body>"
                        + "<nav>导航菜单 首页 关于</nav>"
                        + "<article><h1>标题</h1><p>第一段正文，足够长以便被识别为主要内容。</p>"
                        + "<p>第二段正文，同样足够长，用于正文密度判断。</p></article>"
                        + "<aside>相关推荐 广告位</aside>"
                        + "<footer>版权信息</footer>"
                        + "</body></html>").getBytes(StandardCharsets.UTF_8)));

        ToolResult result = fetch("/article");

        assertThat(result.output()).contains("第一段正文").contains("第二段正文");
        assertThat(result.output()).doesNotContain("导航菜单").doesNotContain("相关推荐");
    }

    @Test
    void rejectsNonTextContentType() throws IOException {
        server.createContext("/pdf", exchange -> respond(exchange, 200, "application/pdf",
                "%PDF-1.4".getBytes(StandardCharsets.UTF_8)));

        ToolResult result = fetch("/pdf");

        assertThat(result.output()).contains("非文本内容");
    }
}
