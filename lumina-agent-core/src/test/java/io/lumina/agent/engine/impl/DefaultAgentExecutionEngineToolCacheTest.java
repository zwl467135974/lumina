package io.lumina.agent.engine.impl;

import io.agentscope.core.tool.Toolkit;
import io.lumina.agent.config.LuminaAgentProperties;
import io.lumina.agent.loader.ConfigLoader;
import io.lumina.agent.loader.PromptLoader;
import io.lumina.agent.manager.EnhancedToolManager;
import io.lumina.agent.manager.MemoryManager;
import io.lumina.agent.model.AgentConfig;
import io.lumina.agent.model.ChatModelFactory;
import io.lumina.agent.plugin.Disposable;
import io.lumina.agent.resilience.LlmResilienceWrapper;
import io.lumina.agent.tool.ToolDefinition;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.context.ApplicationContext;

import java.lang.reflect.Method;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

/**
 * 工具集变化 → Toolkit 缓存失效（技术债"toolkitCache 无全局失效"）
 *
 * <p>Toolkit 按 agentId 缓存 30 分钟。工具在运行期增删之后，下一次取到的必须是重建的 Toolkit，
 * 而不是缓存里的旧工具集。
 *
 * @author Lumina Team
 * @since 3.15.0
 */
class DefaultAgentExecutionEngineToolCacheTest {

    private EnhancedToolManager toolManager;

    private DefaultAgentExecutionEngine engine;

    @BeforeEach
    void setUp() {
        toolManager = new EnhancedToolManager(mock(ApplicationContext.class));
        engine = new DefaultAgentExecutionEngine(
                mock(ConfigLoader.class), mock(PromptLoader.class), new MemoryManager(), new LuminaAgentProperties(),
                mock(ChatModelFactory.class), mock(LlmResilienceWrapper.class), mock(ApplicationContext.class),
                toolManager, null, null, new io.micrometer.core.instrument.simple.SimpleMeterRegistry(), null, null);
        toolManager.registerTool("util.a", "工具 A", "util", params -> "a");
    }

    private static AgentConfig cachedConfig(Long agentId) {
        AgentConfig config = new AgentConfig();
        config.setAgentId(agentId);
        config.setAgentType("ReAct");
        return config;
    }

    private Toolkit resolveToolkit(AgentConfig config) throws Exception {
        Method method = DefaultAgentExecutionEngine.class.getDeclaredMethod("resolveToolkit", AgentConfig.class);
        method.setAccessible(true);
        return (Toolkit) method.invoke(engine, config);
    }

    @Test
    void toolkitIsCachedBetweenCallsWhileTheToolSetIsUnchanged() throws Exception {
        Toolkit first = resolveToolkit(cachedConfig(99L));

        assertThat(first.getToolNames()).containsExactly("util.a");
        assertThat(resolveToolkit(cachedConfig(99L))).isSameAs(first);
    }

    @Test
    void registeringAToolRebuildsEveryCachedToolkit() throws Exception {
        Toolkit before = resolveToolkit(cachedConfig(99L));
        Toolkit otherAgent = resolveToolkit(cachedConfig(100L));

        Disposable handle = toolManager.registerToolDefinition(
                ToolDefinition.create("util.b", "工具 B", "util", params -> "b"), "test-plugin");

        Toolkit after = resolveToolkit(cachedConfig(99L));
        assertThat(after).isNotSameAs(before);
        assertThat(after.getToolNames()).containsExactlyInAnyOrder("util.a", "util.b");
        // 不是只清某一个 Agent：全部缓存一起失效
        assertThat(resolveToolkit(cachedConfig(100L))).isNotSameAs(otherAgent);
        assertThat(resolveToolkit(cachedConfig(100L)).getToolNames()).containsExactlyInAnyOrder("util.a", "util.b");

        // 撤销这次登记：缓存再失效，工具消失
        handle.dispose();

        Toolkit reverted = resolveToolkit(cachedConfig(99L));
        assertThat(reverted).isNotSameAs(after);
        assertThat(reverted.getToolNames()).containsExactly("util.a");
    }

    @Test
    void removingAToolRebuildsCachedToolkits() throws Exception {
        Toolkit before = resolveToolkit(cachedConfig(99L));

        toolManager.removeTool("util.a");

        Toolkit after = resolveToolkit(cachedConfig(99L));
        assertThat(after).isNotSameAs(before);
        assertThat(after.getToolNames()).isEmpty();
    }

    @Test
    void engineWithoutToolManagerStillWorks() throws Exception {
        DefaultAgentExecutionEngine bare = new DefaultAgentExecutionEngine(
                mock(ConfigLoader.class), mock(PromptLoader.class), new MemoryManager(), new LuminaAgentProperties(),
                mock(ChatModelFactory.class), mock(LlmResilienceWrapper.class), mock(ApplicationContext.class),
                null, null, null, null, null, null);
        Method method = DefaultAgentExecutionEngine.class.getDeclaredMethod("resolveToolkit", AgentConfig.class);
        method.setAccessible(true);

        Toolkit toolkit = (Toolkit) method.invoke(bare, cachedConfig(7L));

        assertThat(toolkit).isNotNull();
    }
}
