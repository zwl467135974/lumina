package io.lumina.agent.manager;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import io.lumina.framework.cache.RedisCacheManager;
import io.lumina.agent.util.JsonUtils;
import io.micrometer.core.instrument.MeterRegistry;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Collections;
import java.util.LinkedList;
import java.util.concurrent.TimeUnit;

/**
 * 记忆管理器
 *
 * <p>管理 Agent 的对话记忆和历史记录。
 *
 * @author Lumina Team
 * @since 1.0.0
 */
@Slf4j
@Component
public class MemoryManager {

    /**
     * Redis Key 前缀
     */
    private static final String REDIS_KEY_PREFIX = "lumina:agent:memory:";

    /**
     * 会话记忆存储（内存备用，当 Redis 不可用时使用）
     *
     * <p>使用 Caffeine 缓存限制全局会话数量（最大 10000 个会话），
     * 并在 30 分钟无访问后自动过期，避免内存无限增长。
     */
    private final Cache<String, List<Memory>> memoryStore = Caffeine.newBuilder()
            .maximumSize(10000)
            .expireAfterAccess(30, TimeUnit.MINUTES)
            .build();

    /**
     * Redis 缓存管理器（可选，如果未配置则使用内存存储）
     */
    @Autowired(required = false)
    private RedisCacheManager redisCacheManager;

    /**
     * 冷启记忆加载器（可选，从 DB 恢复 Redis 丢失的记忆）
     */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    @org.springframework.context.annotation.Lazy
    private io.lumina.agent.service.ColdStartMemoryLoader coldStartLoader;

    /**
     * ObjectMapper 用于序列化/反序列化
     */
    private final ObjectMapper objectMapper = JsonUtils.OBJECT_MAPPER;

    /**
     * 记忆落 Redis 失败计数（指标 {@code agent.state.save.errors}，SLO-4「状态一致性」的数据来源）
     *
     * <p>保存失败会降级到本实例内存：其它实例看不到这几条，实例重启后丢失——必须可观测。
     * 不带 userId 标签：用户数不受控，标签基数会跟着涨。
     */
    @Autowired(required = false)
    private MeterRegistry meterRegistry;

    private static final String SAVE_ERROR_METRIC = "agent.state.save.errors";

    /**
     * 最大记忆条数
     */
    private static final int MAX_MEMORY_SIZE = 100;

    /**
     * 记忆过期时间（秒），默认 7 天
     */
    @Value("${lumina.agent.memory.ttl:604800}")
    private long memoryTtl;

    /**
     * 添加记忆
     *
     * @param sessionId 会话 ID
     * @param role      角色（user/assistant/system）
     * @param content   内容
     */
    public void addMemory(String sessionId, String role, String content) {
        Memory newMemory = new Memory(role, content, System.currentTimeMillis());

        if (redisCacheManager != null) {
            addMemoryToRedis(sessionId, newMemory);
        } else {
            memoryStore.asMap().computeIfAbsent(sessionId, k -> Collections.synchronizedList(new LinkedList<>()))
                       .add(newMemory);

            // 限制记忆条数
            List<Memory> memories = memoryStore.getIfPresent(sessionId);
            if (memories != null && memories.size() > MAX_MEMORY_SIZE) {
                memories.remove(0);
                log.debug("会话 {} 记忆超出限制，移除最旧记录", sessionId);
            }
        }
    }

    /**
     * 添加记忆到 Redis
     *
     * <p>顺序调用 RPUSH + LTRIM + EXPIRE 三次 Redis 操作来维护记忆列表的长度和过期。
     */
    private void addMemoryToRedis(String sessionId, Memory newMemory) {
        try {
            String key = getRedisKey(sessionId);

            redisCacheManager.pushToList(key, newMemory);
            redisCacheManager.trimList(key, -MAX_MEMORY_SIZE, -1);
            redisCacheManager.expire(key, Duration.ofSeconds(memoryTtl));

            log.debug("记忆已保存到 Redis: sessionId={}", sessionId);

        } catch (Exception e) {
            log.error("保存记忆到 Redis 失败，降级到内存存储: sessionId={}", sessionId, e);
            recordSaveError();
            memoryStore.asMap().computeIfAbsent(sessionId, k -> Collections.synchronizedList(new LinkedList<>()))
                       .add(newMemory);
        }
    }

    private void recordSaveError() {
        if (meterRegistry != null) {
            meterRegistry.counter(SAVE_ERROR_METRIC).increment();
        }
    }

    /**
     * 获取会话记忆
     *
     * @param sessionId 会话 ID
     * @return 记忆列表
     */
    public List<Memory> getMemories(String sessionId) {
        if (redisCacheManager != null) {
            // 从 Redis 获取
            return getMemoriesFromRedis(sessionId);
        } else {
            // 从内存获取
            List<Memory> memories = memoryStore.getIfPresent(sessionId);
            return memories != null ? memories : new ArrayList<>();
        }
    }

    /**
     * 从 Redis 获取记忆
     */
    private List<Memory> getMemoriesFromRedis(String sessionId) {
        try {
            String key = getRedisKey(sessionId);
            List<?> rawList = redisCacheManager.getList(key);

            if (rawList == null || rawList.isEmpty()) {
                // Redis 为空 → 冷启回退：从 DB 加载 + 回填 Redis
                return loadFromDbAndWarmUp(sessionId);
            }

            List<Memory> memories = new ArrayList<>(rawList.size());
            for (Object item : rawList) {
                Memory memory = toMemory(item);
                if (memory != null) {
                    memories.add(memory);
                }
            }
            return memories;

        } catch (Exception e) {
            log.error("从 Redis 获取记忆失败，尝试从内存获取: sessionId={}", sessionId, e);
            List<Memory> memories = memoryStore.getIfPresent(sessionId);
            return memories != null ? memories : new ArrayList<>();
        }
    }

    /** Redis 列表里的一个元素 → 记忆（序列化形态可能是 Memory 或 Map；认不出的返回 null） */
    private Memory toMemory(Object item) {
        if (item instanceof Memory memory) {
            return memory;
        }
        if (item instanceof Map) {
            try {
                return objectMapper.convertValue(item, Memory.class);
            } catch (Exception e) {
                log.debug("记忆元素无法转换，跳过: {}", e.getMessage());
            }
        }
        return null;
    }

    private static boolean sameMemory(Memory a, Memory b) {
        return a != null && b != null
                && java.util.Objects.equals(a.role(), b.role())
                && java.util.Objects.equals(a.content(), b.content());
    }

    /**
     * 移除末尾那条记忆——仅当它就是 {@code expected}
     *
     * <p>用于剔除"在途"的用户消息：Service 层在执行前已把本轮用户消息落库，Redis 没有这个会话的记忆时
     * 冷启回填会把它一起带回；不剔除的话它会作为历史进入本轮的模型输入，回合结束时引擎再记一次。
     *
     * <p>Redis 侧是 RPOP + 比对：弹出来的不是预期的那条（期间有别的写入）就原样放回，不动别人的数据。
     *
     * @return 是否移除；末尾不是预期的那条、或读写失败时返回 false（记忆保持原样）
     * @since 3.15.0
     */
    public boolean removeLastMemory(String sessionId, Memory expected) {
        if (sessionId == null || expected == null) {
            return false;
        }
        if (redisCacheManager == null) {
            List<Memory> memories = memoryStore.getIfPresent(sessionId);
            if (memories == null || memories.isEmpty()) {
                return false;
            }
            synchronized (memories) {
                Memory last = memories.get(memories.size() - 1);
                if (!sameMemory(last, expected)) {
                    return false;
                }
                memories.remove(memories.size() - 1);
                return true;
            }
        }
        Object popped = null;
        try {
            String key = getRedisKey(sessionId);
            popped = redisCacheManager.popFromList(key);
            if (sameMemory(toMemory(popped), expected)) {
                log.debug("已移除末尾记忆: sessionId={}", sessionId);
                return true;
            }
            if (popped != null) {
                redisCacheManager.pushToList(key, popped);
                log.debug("末尾记忆与预期不符，已放回: sessionId={}", sessionId);
            }
            return false;
        } catch (Exception e) {
            if (popped != null) {
                // 弹出后放回失败：这一条没有回到 Redis（DB 里仍有原文，下次冷启会再带回来）
                log.warn("末尾记忆弹出后放回失败: sessionId={}, error={}", sessionId, e.getMessage());
            } else {
                log.warn("移除末尾记忆失败（记忆保持原样）: sessionId={}, error={}", sessionId, e.getMessage());
            }
            return false;
        }
    }

    /**
     * 冷启恢复：Redis 无记忆时从 DB 加载，并回填 Redis（warm-up）
     *
     * @param sessionId 会话 ID（conversationUuid）
     * @return 从 DB 加载的记忆列表；无 DB 数据或加载器未注入时返回空列表
     */
    private List<Memory> loadFromDbAndWarmUp(String sessionId) {
        if (coldStartLoader == null) {
            return new ArrayList<>();
        }

        List<Memory> dbMemories = coldStartLoader.loadFromDb(sessionId, MAX_MEMORY_SIZE);
        if (dbMemories.isEmpty()) {
            return dbMemories;
        }

        // 回填 Redis（warm-up），下次直接命中
        // 批量写入：一次 RPUSH 全部 + 一次 LTRIM + 一次 EXPIRE（共 3 次往返），
        // 而非逐条 addMemoryToRedis（100 条会打 300 次 Redis 调用，其中 200 次 trim/expire 完全冗余）
        try {
            String key = getRedisKey(sessionId);
            redisCacheManager.pushAllToList(key, dbMemories);
            redisCacheManager.trimList(key, -MAX_MEMORY_SIZE, -1);
            redisCacheManager.expire(key, Duration.ofSeconds(memoryTtl));
            log.info("冷启记忆 warm-up 完成: sessionId={}, 回填 {} 条到 Redis", sessionId, dbMemories.size());
        } catch (Exception e) {
            log.warn("冷启记忆 warm-up 失败（不影响本次使用）: sessionId={}, error={}", sessionId, e.getMessage());
        }

        return dbMemories;
    }

    /**
     * 清空会话记忆
     *
     * @param sessionId 会话 ID
     */
    public void clearMemories(String sessionId) {
        if (redisCacheManager != null) {
            // 从 Redis 删除
            try {
                String key = getRedisKey(sessionId);
                redisCacheManager.delete(key);
                log.info("从 Redis 清空会话记忆: {}", sessionId);
            } catch (Exception e) {
                log.error("从 Redis 清空记忆失败: sessionId={}", sessionId, e);
            }
        }
        
        // 同时清除内存中的记录
        memoryStore.invalidate(sessionId);
        log.info("清空会话记忆: {}", sessionId);
    }

    /**
     * 获取最近的 N 条记忆
     *
     * @param sessionId 会话 ID
     * @param n         条数
     * @return 记忆列表
     */
    public List<Memory> getRecentMemories(String sessionId, int n) {
        List<Memory> memories = getMemories(sessionId);
        int size = memories.size();
        if (size <= n) {
            return new ArrayList<>(memories);
        }
        return new ArrayList<>(memories.subList(size - n, size));
    }

    /**
     * 获取 Redis Key
     */
    private String getRedisKey(String sessionId) {
        return REDIS_KEY_PREFIX + sessionId;
    }

    /**
     * 记忆
     *
     * <p>使用 record 类型，支持 Jackson 序列化/反序列化
     */
    public record Memory(String role, String content, Long timestamp) {
    }
}
