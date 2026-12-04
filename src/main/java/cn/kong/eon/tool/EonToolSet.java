package cn.kong.eon.tool;

import cn.kong.agent.engine.port.tool.Tool;
import cn.kong.agent.engine.port.tool.ToolRegistry;
import cn.kong.agent.engine.tool.SimpleToolRegistry;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 显式注册的工具集合；重名、数量与 schema 总长上限在注册期校验，构建为不可变注册表。
 */
public final class EonToolSet {

    private final Map<String, Tool> tools = new LinkedHashMap<>();

    public EonToolSet register(Tool tool) {
        String name = tool.descriptor().name();
        if (tools.putIfAbsent(name, tool) != null) {
            throw new IllegalArgumentException("工具重名: " + name);
        }
        return this;
    }

    public int size() {
        return tools.size();
    }

    public void validate(int maxTools, int maxSchemaChars) {
        if (tools.size() > maxTools) {
            throw new IllegalArgumentException("工具数量超过上限 " + maxTools);
        }
        int total = 0;
        for (Tool tool : tools.values()) {
            String schema = tool.descriptor().parameterSchema();
            total += schema == null ? 0 : schema.length();
        }
        if (total > maxSchemaChars) {
            throw new IllegalArgumentException("工具 schema 总长超过上限 " + maxSchemaChars);
        }
    }

    public ToolRegistry build() {
        return new SimpleToolRegistry(List.copyOf(tools.values()));
    }
}
