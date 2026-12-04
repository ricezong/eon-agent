package cn.kong.eon.tool;

import cn.kong.agent.engine.msg.ToolCall;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;

/**
 * 工具参数解析：只接受 JSON 对象，缺参给出稳定错误。
 */
public final class JsonArgs {

    private JsonArgs() {
    }

    public static ObjectNode parse(ObjectMapper mapper, ToolCall call) {
        try {
            JsonNode node = mapper.readTree(call.argumentsJson());
            if (node == null || !node.isObject()) {
                throw new IllegalArgumentException("参数必须是 JSON 对象");
            }
            return (ObjectNode) node;
        } catch (IllegalArgumentException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalArgumentException("参数 JSON 解析失败: " + e.getMessage(), e);
        }
    }

    public static String requiredText(ObjectNode args, String name) {
        JsonNode node = args.get(name);
        if (node == null || !node.isTextual() || node.asText().isBlank()) {
            throw new IllegalArgumentException("缺少参数 '" + name + "'");
        }
        return node.asText();
    }

    public static String text(ObjectNode args, String name, String fallback) {
        JsonNode node = args.get(name);
        return node != null && node.isTextual() && !node.asText().isBlank() ? node.asText() : fallback;
    }

    public static int integer(ObjectNode args, String name, int fallback, int min, int max) {
        JsonNode node = args.get(name);
        int value = node == null || !node.canConvertToInt() ? fallback : node.asInt();
        if (value < min || value > max) {
            throw new IllegalArgumentException("参数 '" + name + "' 必须在 " + min + "–" + max + " 之间");
        }
        return value;
    }
}
