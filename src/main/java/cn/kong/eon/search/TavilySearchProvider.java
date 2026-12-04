package cn.kong.eon.search;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

/**
 * Tavily 检索：LLM 原生搜索，返回清洗正文与可选 AI 摘要，支持主题/域名/时效过滤。
 */
public final class TavilySearchProvider implements SearchProvider {

    private final ObjectMapper mapper;
    private final HttpClient httpClient;
    private final String apiKey;
    private final String baseUrl;
    private final Duration timeout;

    public TavilySearchProvider(ObjectMapper mapper, HttpClient httpClient,
                                String apiKey, String baseUrl, Duration timeout) {
        this.mapper = mapper;
        this.httpClient = httpClient;
        this.apiKey = apiKey == null ? "" : apiKey;
        this.baseUrl = baseUrl;
        this.timeout = timeout;
    }

    @Override
    public String name() {
        return "tavily";
    }

    @Override
    public Response search(Query query) {
        if (apiKey.isBlank()) {
            throw new SearchException("Tavily API Key 未配置");
        }
        try {
            HttpRequest request = HttpRequest.newBuilder()
                    .uri(URI.create(baseUrl + "/search"))
                    .header("Authorization", "Bearer " + apiKey)
                    .header("Content-Type", "application/json")
                    .timeout(timeout)
                    .POST(HttpRequest.BodyPublishers.ofString(mapper.writeValueAsString(body(query))))
                    .build();
            HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() / 100 != 2) {
                throw new SearchException("Tavily HTTP " + response.statusCode());
            }
            return parse(mapper.readTree(response.body()));
        } catch (SearchException e) {
            throw e;
        } catch (Exception e) {
            throw new SearchException("Tavily 检索失败: " + e.getMessage(), e);
        }
    }

    // 构造请求体：主题/域名/时效按需映射，默认基础深度、不取全文与 AI 摘要以控制开销
    private ObjectNode body(Query query) {
        ObjectNode body = mapper.createObjectNode();
        body.put("query", query.query());
        body.put("search_depth", "basic");
        body.put("max_results", query.maxResults());
        if ("news".equals(query.topic())) {
            body.put("topic", "news");
        }
        if (query.site() != null) {
            body.putArray("include_domains").add(query.site());
        }
        String range = timeRange(query.recency());
        if (range != null) {
            body.put("time_range", range);
        }
        return body;
    }

    // 时效映射：Tavily 无半年档，semiyear 归入 year
    private static String timeRange(String recency) {
        if (recency == null) {
            return null;
        }
        return switch (recency) {
            case "week" -> "week";
            case "month" -> "month";
            case "semiyear", "year" -> "year";
            default -> null;
        };
    }

    // 解析响应：results 归一化为 Hit，answer 透传
    private static Response parse(JsonNode root) {
        List<Hit> hits = new ArrayList<>();
        for (JsonNode ref : root.path("results")) {
            hits.add(new Hit(
                    ref.path("title").asText(""),
                    ref.path("url").asText(""),
                    ref.path("content").asText(""),
                    ref.path("published_date").asText("")));
        }
        String answer = root.path("answer").asText(null);
        return new Response(hits, answer == null || answer.isBlank() ? null : answer);
    }
}