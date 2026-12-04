package cn.kong.eon.search;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

/**
 * 百度千帆 AI Search 检索：中文覆盖好，返回带编号/URL/摘要的网页结果。
 */
public final class BaiduSearchProvider implements SearchProvider {

    private static final String SEARCH_PATH = "/v2/ai_search/web_search";

    private final ObjectMapper mapper;
    private final HttpClient httpClient;
    private final String apiKey;
    private final String baseUrl;
    private final String searchSource;
    private final Duration timeout;

    public BaiduSearchProvider(ObjectMapper mapper, HttpClient httpClient, String apiKey,
                               String baseUrl, String searchSource, Duration timeout) {
        this.mapper = mapper;
        this.httpClient = httpClient;
        this.apiKey = apiKey == null ? "" : apiKey;
        this.baseUrl = baseUrl;
        this.searchSource = searchSource;
        this.timeout = timeout;
    }

    @Override
    public String name() {
        return "baidu";
    }

    @Override
    public Response search(Query query) {
        if (apiKey.isBlank()) {
            throw new SearchException("百度搜索 API Key 未配置");
        }
        try {
            HttpRequest request = HttpRequest.newBuilder()
                    .uri(URI.create(baseUrl + SEARCH_PATH))
                    .header("Authorization", "Bearer " + apiKey)
                    .header("Content-Type", "application/json")
                    .timeout(timeout)
                    .POST(HttpRequest.BodyPublishers.ofString(mapper.writeValueAsString(body(query))))
                    .build();
            HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() / 100 != 2) {
                throw new SearchException("百度搜索 HTTP " + response.statusCode());
            }
            JsonNode root = mapper.readTree(response.body());
            if (root.has("code") && root.has("message")) {
                throw new SearchException("百度搜索 API 错误 " + root.path("code").asText()
                        + ": " + root.path("message").asText());
            }
            return parse(root);
        } catch (SearchException e) {
            throw e;
        } catch (Exception e) {
            throw new SearchException("百度搜索失败: " + e.getMessage(), e);
        }
    }

    // 构造请求体：站点限定与时效按千帆协议下发
    private ObjectNode body(Query query) {
        ObjectNode body = mapper.createObjectNode();
        ArrayNode messages = body.putArray("messages");
        messages.addObject().put("role", "user").put("content", query.query());
        body.put("search_source", searchSource);
        ArrayNode filters = body.putArray("resource_type_filter");
        filters.addObject().put("type", "web").put("top_k", query.maxResults());
        if (query.site() != null) {
            body.putObject("search_filter").putObject("match").putArray("site").add(query.site());
        }
        if (query.recency() != null) {
            body.put("search_recency_filter", query.recency());
        }
        return body;
    }

    // 解析响应：references 归一化为 Hit
    private static Response parse(JsonNode root) {
        List<Hit> hits = new ArrayList<>();
        for (JsonNode ref : root.path("references")) {
            hits.add(new Hit(
                    ref.path("title").asText(""),
                    ref.path("url").asText(""),
                    ref.path("content").asText(""),
                    ref.path("date").asText("")));
        }
        return new Response(hits, null);
    }
}