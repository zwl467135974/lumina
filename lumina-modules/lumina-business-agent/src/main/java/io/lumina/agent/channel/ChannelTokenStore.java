package io.lumina.agent.channel;

import io.lumina.framework.cache.RedisCacheManager;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.time.Duration;

/**
 * 平台 access_token 的共享缓存（Redis，经 RedisCacheManager）
 *
 * <p>企微 / 飞书的 token 都有每小时调用上限，必须按应用缓存、多实例共享。缓存只是优化：
 * Redis 不可用时静默降级为每次直取平台，不影响回复。
 *
 * @author Lumina Team
 * @since 3.15.0
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class ChannelTokenStore {

    private final RedisCacheManager redisCacheManager;

    public String get(String key) {
        try {
            return redisCacheManager.get(key);
        } catch (Exception e) {
            log.warn("读取平台 token 缓存失败，改为直取平台: {}", e.getMessage());
            return null;
        }
    }

    public void put(String key, String token, Duration ttl) {
        try {
            redisCacheManager.set(key, token, ttl);
        } catch (Exception e) {
            log.warn("写入平台 token 缓存失败: {}", e.getMessage());
        }
    }

    public void evict(String key) {
        try {
            redisCacheManager.delete(key);
        } catch (Exception e) {
            log.warn("清除平台 token 缓存失败: {}", e.getMessage());
        }
    }
}
