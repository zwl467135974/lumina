package io.lumina.agent.mcp.server;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 工具定义与结果序列化辅助
 *
 * @author Lumina Team
 * @since 3.15.0
 */
public final class McpToolSupport {

    private McpToolSupport() {
    }

    /**
     * 构造 object 类型的 inputSchema
     *
     * @param properties 参数名 → 类型描述（{@code "type:描述"} 或 JSON Schema 片段）
     * @param required   必填参数名
     */
    public static String schema(Map<String, String> properties, String... required) {
        StringBuilder json = new StringBuilder("{\"type\":\"object\",\"properties\":{");
        boolean first = true;
        for (Map.Entry<String, String> entry : properties.entrySet()) {
            if (!first) {
                json.append(',');
            }
            first = false;
            json.append('"').append(escape(entry.getKey())).append("\":")
                    .append(entry.getValue().startsWith("{") ? entry.getValue() : "{\"type\":\"" + entry.getValue() + "\"}");
        }
        json.append("},\"required\":[");
        for (int i = 0; i < required.length; i++) {
            if (i > 0) {
                json.append(',');
            }
            json.append('"').append(escape(required[i])).append('"');
        }
        json.append("],\"additionalProperties\":false}");
        return json.toString();
    }

    /**
     * 带描述的参数 Schema 片段
     */
    public static String prop(String type, String description) {
        return "{\"type\":\"" + type + "\",\"description\":\"" + escape(description) + "\"}";
    }

    public static String enumProp(String description, String... values) {
        StringBuilder json = new StringBuilder("{\"type\":\"string\",\"description\":\"")
                .append(escape(description)).append("\",\"enum\":[");
        for (int i = 0; i < values.length; i++) {
            if (i > 0) {
                json.append(',');
            }
            json.append('"').append(escape(values[i])).append('"');
        }
        return json.append("]}").toString();
    }

    /**
     * 有序结果 Map
     */
    public static Map<String, Object> obj(Object... keyValues) {
        Map<String, Object> map = new LinkedHashMap<>();
        for (int i = 0; i + 1 < keyValues.length; i += 2) {
            map.put(String.valueOf(keyValues[i]), keyValues[i + 1]);
        }
        return map;
    }

    private static String escape(String text) {
        if (text == null) {
            return "";
        }
        StringBuilder out = new StringBuilder(text.length() + 8);
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            switch (c) {
                case '"' -> out.append("\\\"");
                case '\\' -> out.append("\\\\");
                case '\n' -> out.append("\\n");
                case '\r' -> out.append("\\r");
                case '\t' -> out.append("\\t");
                default -> {
                    if (c < 0x20) {
                        out.append(String.format("\\u%04x", (int) c));
                    } else {
                        out.append(c);
                    }
                }
            }
        }
        return out.toString();
    }
}
