package io.lumina.agent.manager;

import io.lumina.framework.cache.RedisCacheManager;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * MemoryManager 单元测试（内存模式为主；Redis 分支用 mock 的 RedisCacheManager）
 *
 * @author Lumina Team
 * @since 1.1.0
 */
class MemoryManagerTest {

    private MemoryManager manager;

    @BeforeEach
    void setUp() {
        manager = new MemoryManager();
    }

    @Test
    void addAndRetrieveMemory() {
        manager.addMemory("s1", "user", "hello");

        List<MemoryManager.Memory> memories = manager.getMemories("s1");
        assertThat(memories).hasSize(1);
        assertThat(memories.get(0).content()).isEqualTo("hello");
        assertThat(memories.get(0).role()).isEqualTo("user");
        assertThat(memories.get(0).timestamp()).isPositive();
    }

    @Test
    void multipleMemoriesOrderedByInsertion() {
        manager.addMemory("s1", "user", "first");
        manager.addMemory("s1", "assistant", "second");

        List<MemoryManager.Memory> memories = manager.getMemories("s1");
        assertThat(memories).hasSize(2);
        assertThat(memories.get(0).content()).isEqualTo("first");
        assertThat(memories.get(1).content()).isEqualTo("second");
    }

    @Test
    void emptySessionReturnsEmptyList() {
        assertThat(manager.getMemories("nonexistent")).isEmpty();
    }

    @Test
    void clearMemories() {
        manager.addMemory("s1", "user", "data");
        manager.clearMemories("s1");

        assertThat(manager.getMemories("s1")).isEmpty();
    }

    @Test
    void getRecentMemoriesReturnsLastN() {
        for (int i = 0; i < 10; i++) {
            manager.addMemory("s1", "user", "msg" + i);
        }

        List<MemoryManager.Memory> recent = manager.getRecentMemories("s1", 3);
        assertThat(recent).hasSize(3);
        assertThat(recent.get(0).content()).isEqualTo("msg7");
        assertThat(recent.get(2).content()).isEqualTo("msg9");
    }

    @Test
    void getRecentMemoriesWhenFewerThanN() {
        manager.addMemory("s1", "user", "only");

        List<MemoryManager.Memory> recent = manager.getRecentMemories("s1", 5);
        assertThat(recent).hasSize(1);
    }

    @Test
    void maxMemorySizeEvictsOldest() {
        for (int i = 0; i < 105; i++) {
            manager.addMemory("s1", "user", "msg" + i);
        }

        List<MemoryManager.Memory> memories = manager.getMemories("s1");
        assertThat(memories).hasSize(100);
        assertThat(memories.get(0).content()).isEqualTo("msg5");
        assertThat(memories.get(99).content()).isEqualTo("msg104");
    }

    @Test
    void sessionsAreIsolated() {
        manager.addMemory("s1", "user", "session1");
        manager.addMemory("s2", "user", "session2");

        assertThat(manager.getMemories("s1")).hasSize(1);
        assertThat(manager.getMemories("s2")).hasSize(1);

        manager.clearMemories("s1");
        assertThat(manager.getMemories("s1")).isEmpty();
        assertThat(manager.getMemories("s2")).hasSize(1);
    }

    // ==================== 剔除在途的用户消息（末尾记忆的移除） ====================

    @Test
    void removeLastMemoryOnlyDropsTheTrailingMessageWhenItMatches() {
        manager.addMemory("s1", "user", "hello");
        manager.addMemory("s1", "assistant", "hi");
        MemoryManager.Memory stale = new MemoryManager.Memory("user", "hello", 1L);

        // 末尾不是它：不动
        assertThat(manager.removeLastMemory("s1", stale)).isFalse();
        assertThat(manager.getMemories("s1")).hasSize(2);
        // 末尾就是它（时间戳不同也算：只比角色与内容）
        assertThat(manager.removeLastMemory("s1", new MemoryManager.Memory("assistant", "hi", 999L))).isTrue();
        assertThat(manager.getMemories("s1")).hasSize(1);
        assertThat(manager.removeLastMemory("s1", stale)).isTrue();
        // 已经空了
        assertThat(manager.removeLastMemory("s1", stale)).isFalse();
        assertThat(manager.removeLastMemory(null, stale)).isFalse();
        assertThat(manager.removeLastMemory("s1", null)).isFalse();
    }

    private RedisCacheManager useRedis() {
        RedisCacheManager redis = Mockito.mock(RedisCacheManager.class);
        ReflectionTestUtils.setField(manager, "redisCacheManager", redis);
        return redis;
    }

    @Test
    void redisRemovalPutsBackAMessageThatIsNotTheExpectedOne() {
        RedisCacheManager redis = useRedis();
        String key = "lumina:agent:memory:s2";
        // 期间有别的写入：弹出来的是一条助手回复（Redis 里是序列化后的 Map 形态）
        Map<String, Object> other = Map.of("role", "assistant", "content", "刚写入的回复", "timestamp", 2L);
        when(redis.<Object>popFromList(key)).thenReturn(other);

        assertThat(manager.removeLastMemory("s2", new MemoryManager.Memory("user", "你好", 1L))).isFalse();

        verify(redis).pushToList(key, other);
    }

    @Test
    void redisRemovalRecognizesTheStoredFormOfTheExpectedMessage() {
        RedisCacheManager redis = useRedis();
        String key = "lumina:agent:memory:s2";
        when(redis.<Object>popFromList(key))
                .thenReturn(Map.of("role", "user", "content", "你好", "timestamp", 1L));

        assertThat(manager.removeLastMemory("s2", new MemoryManager.Memory("user", "你好", 1L))).isTrue();

        verify(redis, never()).pushToList(anyString(), any());
    }

    @Test
    void redisRemovalOnAnEmptyListChangesNothing() {
        RedisCacheManager redis = useRedis();

        assertThat(manager.removeLastMemory("s2", new MemoryManager.Memory("user", "你好", 1L))).isFalse();

        verify(redis, never()).pushToList(anyString(), any());
    }

    @Test
    void redisRemovalFailureLeavesTheListAlone() {
        RedisCacheManager redis = useRedis();
        when(redis.<Object>popFromList(anyString())).thenThrow(new IllegalStateException("redis down"));

        assertThat(manager.removeLastMemory("s2", new MemoryManager.Memory("user", "你好", 1L))).isFalse();

        verify(redis, never()).pushToList(anyString(), any());
    }

    @Test
    void redisSaveFailureIsCountedAndFallsBackToMemory() {
        RedisCacheManager redis = useRedis();
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        ReflectionTestUtils.setField(manager, "meterRegistry", registry);
        doThrow(new IllegalStateException("redis down")).when(redis).pushToList(anyString(), any());

        manager.addMemory("s3", "user", "x");

        // SLO-4 的数据来源：落 Redis 失败必须可观测
        assertThat(registry.counter("agent.state.save.errors").count()).isEqualTo(1.0);
        assertThat(registry.counter("agent.state.save.errors").getId().getTags()).isEmpty();
        ReflectionTestUtils.setField(manager, "redisCacheManager", null);
        assertThat(manager.getMemories("s3")).hasSize(1);
    }
}
