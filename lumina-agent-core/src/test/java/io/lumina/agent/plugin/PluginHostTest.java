package io.lumina.agent.plugin;

import io.lumina.agent.engine.AgentTypeRegistry;
import io.lumina.agent.engine.impl.DefaultAgentExecutionEngine;
import io.lumina.agent.event.AgentTurnEvent;
import io.lumina.agent.manager.EnhancedToolManager;
import io.lumina.agent.model.ChatModelFactory;
import io.lumina.agent.model.ModelProviderRegistry;
import io.lumina.agent.plugin.builtin.OpenAiPresetProvidersPlugin;
import io.lumina.agent.tool.ToolDefinition;
import io.lumina.agent.tool.ToolNamespace;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.aop.framework.ProxyFactory;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;

import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * 插件宿主在真实 Spring 上下文里的接线
 *
 * <p>就绪事件到来时接入三个命名空间并发布为服务、按顺序加载插件（一个失败不影响其余与启动）、
 * 把 Agent 回合事件转发到事件总线。
 *
 * @author Lumina Team
 * @since 3.15.0
 */
class PluginHostTest {

    /** 记录自己被加载的先后 */
    static class RecordingPlugin implements Plugin {
        final List<String> order;
        final String marker;

        RecordingPlugin(List<String> order, String marker) {
            this.order = order;
            this.marker = marker;
        }

        @Override
        public String name() {
            return "recording-" + marker;
        }

        @Override
        public void apply(PluginContext context) {
            order.add(marker);
        }
    }

    /** 装配到一半失败：已经登记的 effect 必须被回滚 */
    static class BrokenPlugin implements Plugin {
        @Override
        public String name() {
            return "broken";
        }

        @Override
        public void apply(PluginContext context) {
            context.on("never.heard", (Object payload) -> {
                throw new IllegalStateException("不应该被调用");
            });
            throw new IllegalStateException("装配失败");
        }
    }

    /** 经依赖注入拿到工具命名空间后再登记工具 */
    static class ToolContributingPlugin implements Plugin {
        @Override
        public String name() {
            return "tool-contributor";
        }

        @Override
        public void apply(PluginContext context) {
            context.inject(ToolNamespace.class, (ctx, tools) -> ctx.register(tools, "util.from-plugin",
                    ToolDefinition.create("util.from-plugin", "插件登记的工具", "plugin", params -> "ok")));
        }
    }

    /** 用类名当插件名的普通实现（被 Spring 代理后类名会带代理后缀） */
    static class ProxiedPlugin implements Plugin {
        @Override
        public void apply(PluginContext context) {
        }
    }

    private AnnotationConfigApplicationContext context;

    private EnhancedToolManager toolManager;

    private ChatModelFactory modelFactory;

    private AgentTypeRegistry agentTypes;

    private final List<String> order = new ArrayList<>();

    @BeforeEach
    void setUp() {
        context = new AnnotationConfigApplicationContext();
        context.registerBean(EnhancedToolManager.class, () -> {
            toolManager = new EnhancedToolManager(context);
            return toolManager;
        });
        context.registerBean(ChatModelFactory.class, () -> {
            modelFactory = new ChatModelFactory(new io.lumina.agent.config.LuminaAgentProperties());
            return modelFactory;
        });
        context.registerBean(DefaultAgentExecutionEngine.class, () -> {
            DefaultAgentExecutionEngine engine = mock(DefaultAgentExecutionEngine.class);
            agentTypes = new AgentTypeRegistry();
            when(engine.agentTypes()).thenReturn(agentTypes);
            return engine;
        });
        context.registerBean(PluginHost.class);
        context.registerBean("second", RecordingPlugin.class, () -> new RecordingPlugin(order, "second"));
        context.registerBean("third", RecordingPlugin.class, () -> new RecordingPlugin(order, "third"));
        context.registerBean(BrokenPlugin.class);
        context.registerBean(ToolContributingPlugin.class);
        context.registerBean(OpenAiPresetProvidersPlugin.class);
        context.refresh();
    }

    @AfterEach
    void tearDown() {
        context.close();
    }

    private void ready() {
        context.publishEvent(new ApplicationReadyEvent(new SpringApplication(Object.class), new String[0], context, java.time.Duration.ZERO));
    }

    @Test
    void nothingIsLoadedBeforeTheApplicationIsReady() {
        PluginHost host = context.getBean(PluginHost.class);

        assertThat(host.namespaces()).isEmpty();
        assertThat(host.registry().states()).isEmpty();
    }

    @Test
    void readyAdoptsNamespacesPublishesServicesAndLoadsPlugins() {
        PluginHost host = context.getBean(PluginHost.class);
        List<Namespace.Change<?>> changes = new ArrayList<>();
        host.registry().root().on(Namespace.changedEvent(ToolNamespace.NAME),
                (Object change) -> changes.add((Namespace.Change<?>) change));
        ready();

        assertThat(host.namespaces()).extracting(Namespace::name)
                .containsExactly(ToolNamespace.NAME, ModelProviderRegistry.NAME, AgentTypeRegistry.NAME);
        assertThat(host.registry().service(ToolNamespace.class)).isSameAs(toolManager.registry());
        assertThat(host.registry().service(ModelProviderRegistry.class)).isSameAs(modelFactory.providers());
        assertThat(host.registry().service(AgentTypeRegistry.class)).isSameAs(agentTypes);
        assertThat(host.registry().serviceKeys()).contains(
                ToolNamespace.class.getName(), ModelProviderRegistry.class.getName());

        // 插件按顺序加载；装配失败的那个被回滚，不影响其余插件与应用
        assertThat(host.registry().states()).extracting(PluginRegistry.PluginState::name)
                .contains("recording-second", "recording-third", "tool-contributor", OpenAiPresetProvidersPlugin.NAME)
                .doesNotContain("broken");
        assertThat(host.registry().hasListeners("never.heard")).isFalse();

        // 经依赖注入登记的工具进了工具表，来源是插件名
        assertThat(toolManager.getToolDefinition("util.from-plugin")).isNotNull();
        assertThat(toolManager.registry().get("util.from-plugin").getCategory()).isEqualTo("plugin");
        assertThat(changes).isNotEmpty();

        // 内置插件登记了全部预设的提供者
        assertThat(modelFactory.providers().types()).containsAll(
                io.lumina.agent.model.ProviderPresets.BUILTIN_PRESETS.keySet());
        assertThat(modelFactory.providers().entries()).filteredOn(entry -> entry.key().equals("glm"))
                .extracting(Namespace.Entry::source).containsExactly(OpenAiPresetProvidersPlugin.NAME);
    }

    @Test
    void agentTurnEventsAreForwardedToTheBus() {
        PluginHost host = context.getBean(PluginHost.class);
        ready();
        List<AgentTurnEvent> seen = new ArrayList<>();
        host.registry().root().on(PluginEvents.AGENT_TURN, (AgentTurnEvent event) -> seen.add(event));

        AgentTurnEvent event = AgentTurnEvent.completed("ReAct", 1L, "tester", "c-1", true, 0, null);
        context.publishEvent(event);

        assertThat(seen).containsExactly(event);
    }

    @Test
    void loadingAtRuntimeAndClosingTheContextUnloadCleanly() {
        PluginHost host = context.getBean(PluginHost.class);
        ready();

        Disposable late = host.load(new RecordingPlugin(order, "late"));

        assertThat(host.registry().states()).extracting(PluginRegistry.PluginState::name).contains("recording-late");
        late.dispose();
        assertThat(host.registry().states()).extracting(PluginRegistry.PluginState::name).doesNotContain("recording-late");

        context.close();

        assertThat(host.registry().states()).isEmpty();
        assertThat(modelFactory.providers().types()).containsExactlyInAnyOrder(
                "anthropic", "claude", "dashscope", "gemini", "google", "ollama", "openai");
        assertThat(toolManager.getToolDefinition("util.from-plugin")).isNull();
    }

    @Test
    void pluginNameDropsTheSpringProxySuffix() {
        ProxyFactory proxyFactory = new ProxyFactory(new ProxiedPlugin());
        proxyFactory.setProxyTargetClass(true);
        Plugin proxied = (Plugin) proxyFactory.getProxy();
        assertThat(proxied.getClass().getSimpleName()).isNotEqualTo("ProxiedPlugin");

        assertThat(PluginHost.pluginName(proxied)).isEqualTo("ProxiedPlugin");
        assertThat(PluginHost.pluginName(new BrokenPlugin())).isEqualTo("broken");
        assertThat(PluginHost.pluginName(new OpenAiPresetProvidersPlugin()))
                .isEqualTo(OpenAiPresetProvidersPlugin.NAME);
    }
}
