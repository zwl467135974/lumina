package io.lumina.agent.plugin;

import io.lumina.agent.engine.AgentTypeRegistry;
import io.lumina.agent.engine.impl.DefaultAgentExecutionEngine;
import io.lumina.agent.event.AgentTurnEvent;
import io.lumina.agent.manager.EnhancedToolManager;
import io.lumina.agent.model.ChatModelFactory;
import io.lumina.agent.model.ModelProviderRegistry;
import io.lumina.agent.tool.ToolNamespace;
import jakarta.annotation.PreDestroy;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.util.ClassUtils;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * 插件宿主：应用里那个插件注册表的持有者
 *
 * <p>应用就绪时做三件事——把工具 / Agent 类型 / 模型提供者三个命名空间接入注册表并作为服务发布、
 * 按顺序加载全部 {@link Plugin} Bean（一个插件加载失败只回滚它自己的 effect，不影响其它插件与应用启动）、
 * 开始把 Agent 回合事件转发到事件总线。依赖一律经 {@link ObjectProvider} 在就绪时再取：宿主不参与
 * Bean 构造期的依赖图，不会和模型工厂 / 执行引擎形成循环依赖。
 *
 * <p>本阶段插件都是应用内的 Bean（不加载外部 jar）；运行期装卸走 {@link #registry()}，外部插件的
 * 类加载与隔离不在起步范围内。
 *
 * @author Lumina Team
 * @since 3.15.0
 */
@Slf4j
@Component
public class PluginHost {

    private final PluginRegistry registry = new PluginRegistry();

    private final List<Namespace<?>> namespaces = new CopyOnWriteArrayList<>();

    private final ObjectProvider<Plugin> plugins;

    private final ObjectProvider<EnhancedToolManager> toolManager;

    private final ObjectProvider<ChatModelFactory> modelFactory;

    private final ObjectProvider<DefaultAgentExecutionEngine> executionEngine;

    @Autowired
    public PluginHost(ObjectProvider<Plugin> plugins,
                      ObjectProvider<EnhancedToolManager> toolManager,
                      ObjectProvider<ChatModelFactory> modelFactory,
                      ObjectProvider<DefaultAgentExecutionEngine> executionEngine) {
        this.plugins = plugins;
        this.toolManager = toolManager;
        this.modelFactory = modelFactory;
        this.executionEngine = executionEngine;
    }

    /**
     * 插件注册表
     */
    public PluginRegistry registry() {
        return registry;
    }

    /**
     * 已接入注册表的命名空间（按接入顺序）
     */
    public List<Namespace<?>> namespaces() {
        return new ArrayList<>(namespaces);
    }

    /**
     * 运行期加载一个插件
     */
    public Disposable load(Plugin plugin) {
        return registry.load(pluginName(plugin), plugin);
    }

    /**
     * 应用就绪：接入命名空间、发布服务、加载插件
     *
     * <p>排在其它就绪事件（工具扫描、MCP 注册）之前：它们登记工具的变化从第一条起就发得到事件总线。
     */
    @EventListener(ApplicationReadyEvent.class)
    @Order(Ordered.HIGHEST_PRECEDENCE)
    public void start() {
        PluginContext root = registry.root();
        EnhancedToolManager tools = toolManager.getIfAvailable();
        if (tools != null) {
            adopt(root, ToolNamespace.class, tools.registry());
        }
        ChatModelFactory factory = modelFactory.getIfAvailable();
        if (factory != null) {
            adopt(root, ModelProviderRegistry.class, factory.providers());
        }
        DefaultAgentExecutionEngine engine = executionEngine.getIfAvailable();
        if (engine != null) {
            adopt(root, AgentTypeRegistry.class, engine.agentTypes());
        }

        List<Plugin> ordered = plugins.orderedStream().toList();
        for (Plugin plugin : ordered) {
            String name = pluginName(plugin);
            try {
                registry.load(name, plugin);
            } catch (RuntimeException e) {
                log.error("插件加载失败（已回滚它登记的 effect，其余插件继续）: name={}", name, e);
            }
        }
        log.info("插件注册表就绪: {} 个插件, {} 个命名空间 ({})", ordered.size(), namespaces.size(),
                namespaces.stream().map(Namespace::name).toList());
    }

    /**
     * Agent 回合事件转发到事件总线（插件只旁观；处理器异常被隔离）
     */
    @EventListener
    public void onAgentTurn(AgentTurnEvent event) {
        registry.emit(PluginEvents.AGENT_TURN, event);
    }

    @PreDestroy
    public void stop() {
        registry.disposeAll();
    }

    private <T extends Namespace<?>> void adopt(PluginContext root, Class<T> type, T namespace) {
        if (namespace == null) {
            return;
        }
        namespace.attach(registry);
        root.provide(type, namespace);
        namespaces.add(namespace);
    }

    /**
     * 插件名：自定义的 {@link Plugin#name()} 优先；默认实现取类名时换成去掉 Spring 代理后的类名
     */
    static String pluginName(Plugin plugin) {
        String name = plugin.name();
        if (name == null || name.isBlank() || name.equals(plugin.getClass().getSimpleName())) {
            return ClassUtils.getUserClass(plugin).getSimpleName();
        }
        return name;
    }
}
