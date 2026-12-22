package io.lumina.agent.channel;

import org.springframework.stereotype.Component;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

/**
 * 入站通道注册表：按类型找到适配器
 *
 * @author Lumina Team
 * @since 3.15.0
 */
@Component
public class InboundChannelRegistry {

    private final Map<String, InboundChannel> channels = new LinkedHashMap<>();

    public InboundChannelRegistry(List<InboundChannel> found) {
        for (InboundChannel channel : found) {
            InboundChannel previous = channels.put(normalize(channel.type()), channel);
            if (previous != null) {
                throw new IllegalStateException("重复的入站通道类型: " + channel.type());
            }
        }
    }

    /** 回调地址里的类型不区分大小写，统一成大写 */
    public static String normalize(String type) {
        return type == null ? "" : type.trim().toUpperCase(Locale.ROOT);
    }

    public Optional<InboundChannel> find(String type) {
        return Optional.ofNullable(channels.get(normalize(type)));
    }

    public List<String> types() {
        return List.copyOf(channels.keySet());
    }
}
