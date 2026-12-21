package io.lumina.common.identity;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.util.StringUtils;

/**
 * 身份快照的 JSON 编解码
 *
 * <p>网关与业务服务可能版本不同步（滚动升级），所以反序列化忽略未知字段；
 * 解析失败一律返回 null，由调用方按"快照无效"处理——认证链路上宁可要求重新登录，
 * 也不能把半截数据当成有效身份。
 *
 * @author Lumina Team
 * @since 3.15.0
 */
public final class IdentitySnapshotCodec {

    private static final ObjectMapper MAPPER = new ObjectMapper()
            .configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false);

    private IdentitySnapshotCodec() {
    }

    /**
     * 序列化为 JSON
     *
     * @throws IllegalStateException 序列化失败（只可能是编程错误：快照结构不可序列化）
     */
    public static String write(Object value) {
        try {
            return MAPPER.writeValueAsString(value);
        } catch (Exception e) {
            throw new IllegalStateException("身份快照序列化失败: " + e.getMessage(), e);
        }
    }

    /**
     * 从 JSON 反序列化
     *
     * @return 对象；内容为空或无法解析时返回 null
     */
    public static <T> T read(String json, Class<T> type) {
        if (!StringUtils.hasText(json) || type == null) {
            return null;
        }
        try {
            return MAPPER.readValue(json, type);
        } catch (Exception e) {
            return null;
        }
    }
}
