package io.lumina.agent.channel;

import com.fasterxml.jackson.databind.JsonNode;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 适配器共用的凭据读取与校验
 *
 * @author Lumina Team
 * @since 3.15.0
 */
final class ChannelSupport {

    /** 单个凭据值的长度上限（平台凭据都在百字节量级，超长只可能是粘贴错了内容） */
    private static final int MAX_SECRET_LENGTH = 512;

    private ChannelSupport() {
    }

    /** 读取一个凭据（去首尾空白）；不存在或为空白返回 null */
    static String secret(JsonNode secrets, String key) {
        return nonBlank(secrets, key);
    }

    /** 读对象上的字符串字段（去首尾空白）；字段缺失、为 null 或空白一律返回 null */
    static String nonBlank(JsonNode parent, String field) {
        JsonNode node = parent == null ? null : parent.get(field);
        if (node == null || node.isNull()) {
            return null;
        }
        String value = node.asText();
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    /**
     * 键集合校验：必填齐全、没有未知键、值不为空白且不超长
     *
     * @return 问题列表，空表示通过
     */
    static List<String> checkKeys(JsonNode secrets, Set<String> required, Set<String> optional, String channelName) {
        List<String> problems = new ArrayList<>();
        if (secrets == null || !secrets.isObject()) {
            problems.add(channelName + " 凭据必须是一个 JSON 对象");
            return problems;
        }
        for (String key : required) {
            String value = secret(secrets, key);
            if (value == null || value.isEmpty()) {
                problems.add(channelName + " 凭据缺少 " + key);
            }
        }
        Iterator<Map.Entry<String, JsonNode>> fields = secrets.fields();
        while (fields.hasNext()) {
            Map.Entry<String, JsonNode> field = fields.next();
            if (!required.contains(field.getKey()) && !optional.contains(field.getKey())) {
                problems.add(channelName + " 凭据不认识键 " + field.getKey());
            } else if (field.getValue() != null && !field.getValue().isNull() && !field.getValue().isTextual()) {
                problems.add(channelName + " 凭据 " + field.getKey() + " 必须是字符串");
            }
        }
        for (String key : required) {
            String value = secret(secrets, key);
            if (value != null && value.length() > MAX_SECRET_LENGTH) {
                problems.add(channelName + " 凭据 " + key + " 长度异常");
            }
        }
        for (String key : optional) {
            String value = secret(secrets, key);
            if (value != null && value.length() > MAX_SECRET_LENGTH) {
                problems.add(channelName + " 凭据 " + key + " 长度异常");
            }
        }
        return problems;
    }
}
