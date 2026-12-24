package io.lumina.agent.service.impl;

import io.lumina.agent.api.vo.ExtensionRegistryVO;
import io.lumina.agent.plugin.PluginHost;
import io.lumina.agent.plugin.PluginRegistry;
import io.lumina.agent.tool.ToolDefinition;
import io.lumina.agent.tool.ToolNamespace;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * 插件注册表总览的整理逻辑
 */
class ExtensionRegistryServiceImplTest {

    @Test
    void overviewSummarisesPluginsNamespacesServicesAndEvents() {
        PluginHost host = mock(PluginHost.class);
        PluginRegistry registry = new PluginRegistry();
        ToolNamespace tools = new ToolNamespace();
        tools.attach(registry);
        registry.root().provide(ToolNamespace.class, tools);
        registry.load("tool-contributor", context -> {
            context.register(tools, "util.zeta", ToolDefinition.create("util.zeta", "Z", "util", p -> "z"));
            context.register(tools, "util.alpha", ToolDefinition.create("util.alpha", "A", "util", p -> "a"));
            context.on("agent.turn", (Object event) -> {
            });
        });
        when(host.registry()).thenReturn(registry);
        when(host.namespaces()).thenReturn(List.of(tools));

        ExtensionRegistryVO vo = new ExtensionRegistryServiceImpl(host).overview();

        assertThat(vo.getPlugins()).containsExactly(new ExtensionRegistryVO.PluginVO("tool-contributor", true, 3));
        assertThat(vo.getNamespaces()).hasSize(1);
        ExtensionRegistryVO.NamespaceVO namespace = vo.getNamespaces().get(0);
        assertThat(namespace.getName()).isEqualTo("tool");
        assertThat(namespace.getCount()).isEqualTo(2);
        // 条目按键名排序，来源是登记它的插件
        assertThat(namespace.getEntries()).containsExactly(
                new ExtensionRegistryVO.EntryVO("util.alpha", "tool-contributor"),
                new ExtensionRegistryVO.EntryVO("util.zeta", "tool-contributor"));
        assertThat(vo.getServices()).containsExactly("ToolNamespace");
        assertThat(vo.getEvents()).containsExactly("agent.turn");
    }

    @Test
    void overviewBeforeTheHostIsReadyIsEmpty() {
        PluginHost host = mock(PluginHost.class);
        when(host.registry()).thenReturn(new PluginRegistry());
        when(host.namespaces()).thenReturn(List.of());

        ExtensionRegistryVO vo = new ExtensionRegistryServiceImpl(host).overview();

        assertThat(vo.getPlugins()).isEmpty();
        assertThat(vo.getNamespaces()).isEmpty();
        assertThat(vo.getServices()).isEmpty();
        assertThat(vo.getEvents()).isEmpty();
    }
}
