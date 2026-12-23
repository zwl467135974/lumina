package io.lumina.agent.journal;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.agentscope.core.message.ContentBlock;
import io.agentscope.core.message.Msg;
import io.agentscope.core.message.MsgRole;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.Iterator;
import java.util.List;
import java.util.Map;

/**
 * 消息 ⇄ 日志 JSON 的编解码（SDK 的 Msg 类型只在这里出现，日志行模型不带 SDK 类型）
 *
 * <p>内容块按 SDK 自带的 Jackson 注解原样序列化（与 dsh JSONL 同构），两类数据不进日志：
 * <ul>
 *   <li>超长字符串（媒体 base64、超大工具结果）截成带标记的短前缀——完整数据另有出处
 *       （大消息外存化、图片引用标记），日志只留引用</li>
 *   <li>读回时带标记的内容块整块跳过：日志里的内容不完整，不能当模型输入重放</li>
 * </ul>
 *
 * @author Lumina Team
 * @since 3.15.0
 */
public final class JournalMsgCodec {

    /** 截断标记键 */
    static final String TRUNCATED = "$luminaTruncated";

    /** 截断后保留的原文前缀长度 */
    static final int TRIMMED_PREFIX_CHARS = 2000;

    private final ObjectMapper mapper;
    private final int maxInlineChars;

    public JournalMsgCodec(ObjectMapper mapper, int maxInlineChars) {
        this.mapper = mapper;
        this.maxInlineChars = maxInlineChars;
    }

    /** 与本编解码共用的 ObjectMapper（事件载荷的其它部分也用它写） */
    ObjectMapper mapper() {
        return mapper;
    }

    /**
     * 一条消息 → JSON：{@code {role, id?, name?, blocks:[...]}}
     */
    public ObjectNode toJson(Msg msg) {
        ObjectNode node = mapper.createObjectNode();
        node.put("role", msg.getRole().name());
        if (msg.getId() != null) {
            node.put("id", msg.getId());
        }
        if (msg.getName() != null) {
            node.put("name", msg.getName());
        }
        ArrayNode blocks = node.putArray("blocks");
        if (msg.getContent() != null) {
            for (ContentBlock block : msg.getContent()) {
                JsonNode json = mapper.valueToTree(block);
                if (json != null) {
                    trim(json);
                    blocks.add(json);
                }
            }
        }
        return node;
    }

    /**
     * 工具入参的规范化形态：与事件日志里存的 {@code input} 同样的裁剪规则（续跑守卫按它比对"是不是同一次调用"）
     *
     * @return 入参为 null 时返回 null（事件里没有 input 字段）；空入参返回空对象
     */
    public JsonNode canonicalToolInput(Map<String, Object> input) {
        if (input == null) {
            return null;
        }
        JsonNode node = mapper.valueToTree(input);
        trim(node);
        return node;
    }

    /**
     * 消息列表 → JSON 数组
     */
    public ArrayNode toJson(List<Msg> messages) {
        ArrayNode array = mapper.createArrayNode();
        for (Msg msg : messages) {
            array.add(toJson(msg));
        }
        return array;
    }

    /**
     * JSON 数组 → 消息列表（带截断标记的内容块跳过；一条消息的块全被跳过时留一行说明）
     */
    public List<Msg> fromJson(JsonNode array) {
        List<Msg> messages = new ArrayList<>();
        if (array == null || !array.isArray()) {
            return messages;
        }
        for (JsonNode node : array) {
            MsgRole role;
            try {
                role = MsgRole.valueOf(node.path("role").asText("USER"));
            } catch (IllegalArgumentException e) {
                role = MsgRole.USER;
            }
            List<ContentBlock> blocks = new ArrayList<>();
            for (JsonNode block : node.path("blocks")) {
                if (hasMarker(block)) {
                    continue;
                }
                try {
                    ContentBlock restored = mapper.treeToValue(block, ContentBlock.class);
                    if (restored != null) {
                        blocks.add(restored);
                    }
                } catch (Exception ignored) {
                    // 无法还原的块按缺省处理
                }
            }
            Msg.Builder builder = Msg.builder().role(role);
            if (node.hasNonNull("id")) {
                builder.id(node.get("id").asText());
            }
            if (node.hasNonNull("name")) {
                builder.name(node.get("name").asText());
            }
            if (blocks.isEmpty()) {
                builder.textContent("[内容未完整入日志，已省略]");
            } else {
                builder.content(blocks);
            }
            messages.add(builder.build());
        }
        return messages;
    }

    /**
     * 一条消息的内容指纹（用于识别两次模型输入的公共前缀）
     *
     * <p>不含消息 ID：ID 是对象身份，SDK 重建消息（记忆反序列化、格式化后的回填）时会变，
     * 内容没变。前缀按位置比较，同内容的不同消息不会被混同。
     */
    public String hash(ObjectNode msgJson) {
        ObjectNode stable = msgJson.deepCopy();
        stable.remove("id");
        return sha256(stable.toString());
    }

    /**
     * 递归截断超长字符串：替换成 {@code {$luminaTruncated:true, chars:N, text:前缀}}
     */
    void trim(JsonNode node) {
        if (node instanceof ObjectNode object) {
            Iterator<Map.Entry<String, JsonNode>> fields = object.fields();
            List<Map.Entry<String, JsonNode>> oversized = new ArrayList<>();
            while (fields.hasNext()) {
                Map.Entry<String, JsonNode> field = fields.next();
                JsonNode value = field.getValue();
                if (value.isTextual() && value.asText().length() > maxInlineChars) {
                    oversized.add(field);
                } else {
                    trim(value);
                }
            }
            for (Map.Entry<String, JsonNode> field : oversized) {
                object.set(field.getKey(), trimmed(field.getValue().asText()));
            }
        } else if (node instanceof ArrayNode array) {
            for (JsonNode child : array) {
                trim(child);
            }
        }
    }

    private ObjectNode trimmed(String text) {
        // 留下的前缀不能超过上限本身，否则"截断"反而更长
        int prefix = Math.min(Math.min(TRIMMED_PREFIX_CHARS, maxInlineChars), text.length());
        ObjectNode marker = mapper.createObjectNode();
        marker.put(TRUNCATED, true);
        marker.put("chars", text.length());
        marker.put("text", text.substring(0, prefix));
        return marker;
    }

    private static boolean hasMarker(JsonNode node) {
        if (node.isObject()) {
            if (node.has(TRUNCATED)) {
                return true;
            }
            for (JsonNode child : node) {
                if (hasMarker(child)) {
                    return true;
                }
            }
        } else if (node.isArray()) {
            for (JsonNode child : node) {
                if (hasMarker(child)) {
                    return true;
                }
            }
        }
        return false;
    }

    static String sha256(String text) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(digest.digest(text.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 不可用", e);
        }
    }
}
