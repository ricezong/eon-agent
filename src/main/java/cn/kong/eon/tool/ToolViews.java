package cn.kong.eon.tool;

import cn.kong.eon.search.SearchProvider.Hit;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.util.List;
import java.util.function.BiConsumer;

/**
 * 构造工具结果的 UI 结构化视图（tool_view）。只放渲染元数据，不重复工具正文，
 * 且有条目数与总长护栏：SSE 单帧超过 64KB 会被降级为 stream_reset 并断流。
 */
public final class ToolViews {

    private static final int MAX_JSON_CHARS = 12_000;
    private static final int MAX_ITEMS = 20;
    private static final int MAX_TITLE = 160;
    // 地址不截断：生成链接的工具按编码后长度校验（见 VideoSearchTool），超出即失败；
    // 条目总长超限时由 build 裁剪条目并置 truncated，而不是把地址截成不可用
    public static final int MAX_URL = 6_400;
    private static final int MAX_SHORT = 120;

    private ToolViews() {
    }

    /** 单个 URL 的抓取结果元信息。 */
    public record FetchItem(String url, String host, boolean ok, int chars, String reason) {
    }

    public static String search(ObjectMapper mapper, String source, String query, List<Hit> hits) {
        ObjectNode root = mapper.createObjectNode();
        root.put("type", "search_results");
        root.put("source", clip(source, MAX_SHORT));
        root.put("query", clip(query, MAX_SHORT));
        return build(mapper, root, hits, (node, hit) -> {
            node.put("title", clip(hit.title(), MAX_TITLE));
            node.put("url", clip(hit.url(), MAX_URL));
            if (hit.date() != null && !hit.date().isBlank()) {
                node.put("date", clip(hit.date(), MAX_SHORT));
            }
        });
    }

    public static String fetch(ObjectMapper mapper, List<FetchItem> items) {
        ObjectNode root = mapper.createObjectNode();
        root.put("type", "fetch_results");
        return build(mapper, root, items, (node, item) -> {
            node.put("url", clip(item.url(), MAX_URL));
            node.put("host", clip(item.host(), MAX_SHORT));
            node.put("ok", item.ok());
            node.put("chars", item.chars());
            if (item.reason() != null && !item.reason().isBlank()) {
                node.put("reason", clip(item.reason(), MAX_SHORT));
            }
        });
    }

    /** 文件产出视图（写入/下载/解压），供监控投影与产出面板。 */
    public static String fileOutput(ObjectMapper mapper, String path, String name, long size,
                                    String contentType, String action) {
        ObjectNode root = mapper.createObjectNode();
        root.put("type", "file_output");
        root.put("path", clip(path, MAX_URL));
        root.put("name", clip(name, MAX_TITLE));
        root.put("size", size);
        root.put("content_type", clip(contentType, MAX_SHORT));
        root.put("action", clip(action, MAX_SHORT));
        return serialize(mapper, root);
    }

    private static <T> String build(ObjectMapper mapper, ObjectNode root, List<T> all,
                                    BiConsumer<ObjectNode, T> fill) {
        ArrayNode items = root.putArray("items");
        int limit = Math.min(all.size(), MAX_ITEMS);
        boolean truncated = all.size() > limit;
        for (int i = 0; i < limit; i++) {
            fill.accept(items.addObject(), all.get(i));
            if (serialize(mapper, root).length() > MAX_JSON_CHARS) {
                items.remove(items.size() - 1);
                truncated = true;
                break;
            }
        }
        root.put("total", all.size());
        root.put("truncated", truncated);
        return serialize(mapper, root);
    }

    private static String serialize(ObjectMapper mapper, ObjectNode node) {
        try {
            return mapper.writeValueAsString(node);
        } catch (JsonProcessingException e) {
            return "{}";
        }
    }

    private static String clip(String value, int max) {
        if (value == null) {
            return "";
        }
        String trimmed = value.strip();
        return trimmed.length() <= max ? trimmed : trimmed.substring(0, max) + "…";
    }
}
