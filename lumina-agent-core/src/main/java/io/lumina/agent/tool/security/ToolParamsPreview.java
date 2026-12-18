package io.lumina.agent.tool.security;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fasterxml.jackson.databind.node.TextNode;
import io.lumina.agent.util.JsonUtils;

import java.util.Iterator;
import java.util.Locale;
import java.util.Map;

/**
 * 工具参数预览（供审批记录、确认卡与通知展示）
 *
 * <p>两道处理：
 * <ol>
 *   <li><b>脱敏</b>：键名命中凭据类字段的值一律掩码，嵌套对象与数组递归处理。
 *       命中规则（键名小写、去掉 {@code -} 与 {@code _} 后比对）：包含 authorization、
 *       api-key、password、secret，或以 token 结尾（避免误伤 maxTokens 之类的参数名）</li>
 *   <li><b>截断</b>：结果不超过 {@value #MAX_LENGTH} 个字符</li>
 * </ol>
 *
 * <p>fail-safe：参数不是合法 JSON 时无法按键脱敏，返回占位符而不是原文。
 *
 * @author Lumina Team
 * @since 3.15.0
 */
public final class ToolParamsPreview {

    /** 预览最大长度（字符） */
    public static final int MAX_LENGTH = 500;

    /** 掩码值 */
    static final String MASK = "******";

    /** 无法脱敏时的占位符 */
    static final String UNAVAILABLE = "<参数预览不可用>";

    /** 凭据类键名片段（包含即命中） */
    private static final String[] SECRET_KEY_PARTS = {"authorization", "apikey", "password", "secret"};

    /** 凭据类键名后缀（以 token 结尾才命中，maxTokens 之类不命中） */
    private static final String TOKEN_KEY_SUFFIX = "token";

    private ToolParamsPreview() {
    }

    /**
     * 生成脱敏并截断后的参数预览
     *
     * @param paramsJson 工具参数 JSON
     * @return 预览文本；入参为空时返回 {@code "{}"}
     */
    public static String of(String paramsJson) {
        if (paramsJson == null || paramsJson.isEmpty()) {
            return "{}";
        }
        try {
            JsonNode masked = mask(JsonUtils.OBJECT_MAPPER.readTree(paramsJson));
            String preview = JsonUtils.OBJECT_MAPPER.writeValueAsString(masked);
            return preview.length() <= MAX_LENGTH ? preview : preview.substring(0, MAX_LENGTH - 1) + "…";
        } catch (Exception e) {
            return UNAVAILABLE;
        }
    }

    private static JsonNode mask(JsonNode node) {
        if (node == null) {
            return null;
        }
        if (node.isObject()) {
            ObjectNode masked = JsonUtils.OBJECT_MAPPER.createObjectNode();
            Iterator<Map.Entry<String, JsonNode>> fields = node.fields();
            while (fields.hasNext()) {
                Map.Entry<String, JsonNode> field = fields.next();
                masked.set(field.getKey(), isSecretKey(field.getKey())
                        ? TextNode.valueOf(MASK)
                        : mask(field.getValue()));
            }
            return masked;
        }
        if (node.isArray()) {
            ArrayNode masked = JsonUtils.OBJECT_MAPPER.createArrayNode();
            for (JsonNode item : node) {
                masked.add(mask(item));
            }
            return masked;
        }
        return node;
    }

    /** 键名是否属于凭据类字段 */
    static boolean isSecretKey(String key) {
        if (key == null) {
            return false;
        }
        String normalized = key.toLowerCase(Locale.ROOT).replace("-", "").replace("_", "");
        if (normalized.endsWith(TOKEN_KEY_SUFFIX)) {
            return true;
        }
        for (String part : SECRET_KEY_PARTS) {
            if (normalized.contains(part)) {
                return true;
            }
        }
        return false;
    }
}
