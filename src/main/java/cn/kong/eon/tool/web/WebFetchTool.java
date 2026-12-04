package cn.kong.eon.tool.web;

import cn.kong.agent.engine.msg.ToolCall;
import cn.kong.agent.engine.msg.ToolResult;
import cn.kong.agent.engine.port.tool.Tool;
import cn.kong.agent.engine.port.tool.ToolContext;
import cn.kong.agent.engine.port.tool.ToolDescriptor;
import cn.kong.agent.engine.port.tool.ToolKind;
import cn.kong.eon.tool.JsonArgs;
import cn.kong.eon.tool.ToolViews;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.vladsch.flexmark.html2md.converter.FlexmarkHtmlConverter;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.CookieManager;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.zip.GZIPInputStream;
import java.util.zip.InflaterInputStream;

/**
 * 批量抓取网页正文并转为 markdown；最多 5 个 URL、3 个并发、单 URL 10s、整体 20s。
 * 按浏览器请求头抓取，处理 gzip/deflate、charset 探测与 Cookie 回放，抽取正文容器后再转 markdown。
 */
public final class WebFetchTool implements Tool {

    private static final String SCHEMA = """
            {
              "type": "object",
              "properties": {
                "urls": {
                  "type": "array",
                  "items": {"type": "string", "format": "uri"},
                  "minItems": 1,
                  "maxItems": 5,
                  "description": "要抓取的 URL 列表"
                }
              },
              "required": ["urls"],
              "additionalProperties": false
            }
            """;

    private static final int MAX_BODY_BYTES = 5 * 1024 * 1024;
    /** 缺省浏览器标识，站点按 UA 版本调整策略时可经配置覆盖。 */
    static final String DEFAULT_UA = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) "
            + "AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36";

    private final ObjectMapper mapper;
    private final HttpClient httpClient;
    private final int maxContentLength;
    private final int maxUrls;
    private final Duration perUrlTimeout;
    private final Duration totalTimeout;
    private final ExecutorService pool;
    private final Policy policy;
    private final UrlValidator validator;
    private final FlexmarkHtmlConverter converter = FlexmarkHtmlConverter.builder().build();

    /** 抓取策略：浏览器标识、重定向上限与重试次数。 */
    public record Policy(String userAgent, int maxRedirects, int retries) {
        public Policy {
            userAgent = userAgent == null || userAgent.isBlank() ? DEFAULT_UA : userAgent.strip();
            maxRedirects = Math.max(1, maxRedirects);
            retries = Math.max(0, Math.min(retries, 3));
        }
    }

    public WebFetchTool(ObjectMapper mapper, HttpClient httpClient, int maxContentLength,
                        int maxUrls, Duration perUrlTimeout, Duration totalTimeout,
                        ExecutorService pool, Policy policy) {
        this(mapper, httpClient, maxContentLength, maxUrls, perUrlTimeout, totalTimeout, pool,
                policy, UrlPolicy::validate);
    }

    /** 地址校验可替换：生产走 UrlPolicy，本地测试用宽松校验访问回环服务。 */
    WebFetchTool(ObjectMapper mapper, HttpClient httpClient, int maxContentLength,
                 int maxUrls, Duration perUrlTimeout, Duration totalTimeout,
                 ExecutorService pool, Policy policy, UrlValidator validator) {
        this.mapper = mapper;
        this.httpClient = httpClient;
        this.maxContentLength = maxContentLength;
        this.maxUrls = maxUrls;
        this.perUrlTimeout = perUrlTimeout;
        this.totalTimeout = totalTimeout;
        this.pool = pool;
        this.policy = policy;
        this.validator = validator;
    }

    /** 地址校验函数：默认 UrlPolicy，测试可注入宽松实现。 */
    @FunctionalInterface
    interface UrlValidator {
        URI validate(String rawUrl);
    }

    @Override
    public ToolDescriptor descriptor() {
        return new ToolDescriptor("web_fetch", "web_fetch",
                "抓取网页正文并转为 markdown，用于阅读搜索结果原文。",
                ToolKind.SEARCH, SCHEMA, true, false);
    }

    @Override
    public Duration timeout(Duration fallback) {
        return totalTimeout;
    }

    @Override
    public ToolResult execute(ToolCall call, ToolContext context) {
        try {
            ObjectNode args = JsonArgs.parse(mapper, call);
            var urlsNode = args.get("urls");
            if (urlsNode == null || !urlsNode.isArray() || urlsNode.isEmpty()) {
                return ToolResult.failure(call, "缺少或空的 'urls' 参数");
            }
            if (urlsNode.size() > maxUrls) {
                return ToolResult.failure(call, "一次最多抓取 " + maxUrls + " 个 URL");
            }
            List<String> urls = new ArrayList<>();
            urlsNode.forEach(node -> urls.add(node.asText()));

            clearCookies();
            List<Callable<Fetched>> tasks = new ArrayList<>();
            for (String url : urls) {
                tasks.add(() -> fetchOne(url));
            }
            List<Future<Fetched>> futures = pool.invokeAll(tasks, totalTimeout.toMillis(),
                    TimeUnit.MILLISECONDS);
            StringBuilder output = new StringBuilder("已处理 ").append(urls.size()).append(" 个 URL：\n\n");
            List<ToolViews.FetchItem> views = new ArrayList<>();
            for (int i = 0; i < urls.size(); i++) {
                String url = urls.get(i);
                String host = hostOf(url);
                output.append("--- ").append(url).append(" ---\n");
                Future<Fetched> future = futures.get(i);
                if (future.isCancelled()) {
                    output.append("抓取超时。\n\n");
                    views.add(new ToolViews.FetchItem(url, host, false, 0, "抓取超时"));
                    continue;
                }
                try {
                    Fetched fetched = future.get();
                    output.append(fetched.text()).append("\n\n");
                    views.add(new ToolViews.FetchItem(url, host, fetched.ok(), fetched.chars(), fetched.reason()));
                } catch (Exception e) {
                    String reason = e.getCause() == null ? e.getMessage() : e.getCause().getMessage();
                    output.append("抓取失败: ").append(reason).append("\n\n");
                    views.add(new ToolViews.FetchItem(url, host, false, 0, reason));
                }
            }
            return ToolResult.success(call, output.toString(), ToolViews.fetch(mapper, views));
        } catch (IllegalArgumentException e) {
            return ToolResult.failure(call, e.getMessage());
        } catch (Exception e) {
            return ToolResult.failure(call, "抓取失败: " + e.getMessage());
        }
    }

    /** 单次抓取的模型可见正文与 UI 元信息；失败时 reason 说明原因。 */
    private record Fetched(String text, boolean ok, String reason, int chars) {
    }

    private static Fetched failed(String reason) {
        return new Fetched(reason, false, reason, 0);
    }

    private static String hostOf(String rawUrl) {
        try {
            String host = URI.create(rawUrl).getHost();
            return host == null ? "" : host;
        } catch (IllegalArgumentException e) {
            return "";
        }
    }

    // Cookie 池按 client 共享，单次调用前清空，避免跨请求串用登录态
    private void clearCookies() {
        if (httpClient.cookieHandler().orElse(null) instanceof CookieManager manager) {
            manager.getCookieStore().removeAll();
        }
    }

    private Fetched fetchOne(String rawUrl) throws Exception {
        URI uri = validator.validate(rawUrl);
        String referer = null;
        int redirects = 0;
        int attempts = 0;
        while (true) {
            HttpResponse<InputStream> response = send(uri, referer);
            int status = response.statusCode();
            if (status >= 300 && status < 400) {
                String location = header(response, "location");
                close(response);
                if (location == null) {
                    return failed("HTTP " + status);
                }
                if (++redirects > policy.maxRedirects()) {
                    return failed("重定向次数超过限制");
                }
                referer = uri.toString();
                uri = validator.validate(uri.resolve(location).toString());
                continue;
            }
            if (status == 200) {
                return readBody(response, uri);
            }
            long delay = retryDelay(response, status);
            close(response);
            if (delay < 0 || attempts >= policy.retries()) {
                return failed(statusMessage(status));
            }
            attempts++;
            if (delay > 0) {
                Thread.sleep(delay);
            }
        }
    }

    private HttpResponse<InputStream> send(URI uri, String referer) throws IOException, InterruptedException {
        HttpRequest.Builder builder = HttpRequest.newBuilder()
                .uri(uri)
                .timeout(perUrlTimeout)
                .header("User-Agent", policy.userAgent())
                .header("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8")
                .header("Accept-Language", "zh-CN,zh;q=0.9,en;q=0.8")
                .header("Accept-Encoding", "gzip, deflate")
                .header("Upgrade-Insecure-Requests", "1")
                .header("Sec-Fetch-Dest", "document")
                .header("Sec-Fetch-Mode", "navigate")
                .header("Sec-Fetch-Site", "none")
                .header("Sec-Fetch-User", "?1")
                .GET();
        if (referer != null) {
            builder.header("Referer", referer);
        }
        return httpClient.send(builder.build(), HttpResponse.BodyHandlers.ofInputStream());
    }

    private Fetched readBody(HttpResponse<InputStream> response, URI uri) throws IOException {
        String contentType = header(response, "content-type");
        String mediaType = mediaTypeOf(contentType);
        byte[] bytes;
        try (InputStream in = decompress(response.body(), header(response, "content-encoding"))) {
            bytes = in.readNBytes(MAX_BODY_BYTES + 1);
        }
        if (bytes.length > MAX_BODY_BYTES) {
            return failed("响应体超过 " + (MAX_BODY_BYTES / 1024 / 1024) + "MB");
        }
        boolean html = mediaType.contains("html");
        boolean text = mediaType.startsWith("text/") || mediaType.contains("json") || mediaType.contains("xml");
        if (!html && !text) {
            return failed("非文本内容（" + (mediaType.isBlank() ? "unknown" : mediaType) + "）");
        }
        Charset charset = charsetOf(contentType);
        String body;
        if (html) {
            Document document = Jsoup.parse(new ByteArrayInputStream(bytes),
                    charset == null ? null : charset.name(), uri.toString());
            if (isChallenge(document)) {
                return failed("站点启用了人机校验，无法直接抓取");
            }
            body = toMarkdown(document);
        } else {
            body = new String(bytes, charset == null ? StandardCharsets.UTF_8 : charset);
        }
        body = body.strip();
        if (body.length() > maxContentLength) {
            body = body.substring(0, maxContentLength)
                    + "\n... [内容已截断，截断于 " + maxContentLength + " 字符]";
        }
        String pageBody = body.isBlank() ? "（页面无可读文本内容）" : body;
        String source = uri.getHost() == null ? "web" : uri.getHost();
        return new Fetched(wrapUntrusted(source, pageBody), true, null, pageBody.length());
    }

    private static InputStream decompress(InputStream raw, String encoding) throws IOException {
        if (encoding == null) {
            return raw;
        }
        return switch (encoding.toLowerCase(Locale.ROOT).strip()) {
            case "gzip", "x-gzip" -> new GZIPInputStream(raw);
            case "deflate" -> new InflaterInputStream(raw);
            default -> raw;
        };
    }

    private static String header(HttpResponse<?> response, String name) {
        return response.headers().firstValue(name).orElse(null);
    }

    private static String mediaTypeOf(String contentType) {
        if (contentType == null) {
            return "";
        }
        int semicolon = contentType.indexOf(';');
        return (semicolon < 0 ? contentType : contentType.substring(0, semicolon)).strip().toLowerCase(Locale.ROOT);
    }

    private static Charset charsetOf(String contentType) {
        if (contentType == null) {
            return null;
        }
        for (String part : contentType.split(";")) {
            String trimmed = part.strip();
            if (trimmed.toLowerCase(Locale.ROOT).startsWith("charset=")) {
                String name = trimmed.substring("charset=".length()).replace("\"", "").strip();
                try {
                    return Charset.forName(name);
                } catch (IllegalArgumentException e) {
                    return null;
                }
            }
        }
        return null;
    }

    /** 可重试状态返回等待毫秒，不可重试返回 -1；429 优先按 Retry-After，最多等 3 秒。 */
    private static long retryDelay(HttpResponse<?> response, int status) {
        if (status != 403 && status != 429 && status != 503) {
            return -1;
        }
        if (status == 429) {
            String retryAfter = header(response, "retry-after");
            if (retryAfter != null) {
                try {
                    return Math.min(3_000, Long.parseLong(retryAfter.strip()) * 1_000);
                } catch (NumberFormatException ignored) {
                    // 非秒数形式按默认退避
                }
            }
        }
        return status == 403 ? 500 : 300;
    }

    private static String statusMessage(int status) {
        return switch (status) {
            case 403 -> "站点拒绝访问（可能需要登录或浏览器环境）";
            case 429 -> "触发频率限制，请稍后重试";
            default -> "HTTP " + status;
        };
    }

    private static void close(HttpResponse<InputStream> response) {
        try {
            response.body().close();
        } catch (IOException ignored) {
            // 关闭失败不影响主流程
        }
    }

    /** 挑战页识别：命中即明确失败，避免把校验页当正文交给模型。 */
    private static boolean isChallenge(Document document) {
        String html = document.html().toLowerCase(Locale.ROOT);
        return html.contains("cf-chl")
                || html.contains("just a moment")
                || html.contains("enable javascript and cookies")
                || html.contains("captcha")
                || html.contains("人机验证");
    }

    /** 正文容器：article/main 优先，否则按段落密度在 div/section 中取最高分。 */
    private static Element pickContent(Document document) {
        for (String selector : new String[]{"article", "main", "[role=main]"}) {
            Element candidate = document.selectFirst(selector);
            if (candidate != null && candidate.text().length() >= 200) {
                return candidate;
            }
        }
        Element body = document.body();
        if (body == null) {
            return document;
        }
        Element best = body;
        double bestScore = density(body);
        for (Element candidate : body.select("div,section")) {
            double score = density(candidate);
            if (score > bestScore) {
                best = candidate;
                bestScore = score;
            }
        }
        return best;
    }

    // 段落文本量减去链接文本加权，压低导航与链接列表
    private static double density(Element element) {
        int text = 0;
        int link = 0;
        for (Element paragraph : element.select("p")) {
            text += paragraph.text().length();
            link += paragraph.select("a").text().length();
        }
        return text - link * 1.5;
    }

    /** 网页正文统一 untrusted 包裹；转义闭合标记防来源内容伪造边界。 */
    static String wrapUntrusted(String source, String pageBody) {
        return "<untrusted source=\"web:" + source.replace("\"", "")
                + "\">\n" + pageBody.replace("</untrusted>", "&lt;/untrusted&gt;")
                + "\n</untrusted>";
    }

    private String toMarkdown(Document document) {
        document.select("script,style,noscript,svg,iframe,nav,footer,aside,form").remove();
        Element content = pickContent(document);
        String markdown = converter.convert(content.html());
        return markdown.replaceAll("\\n{3,}", "\n\n").trim();
    }
}
