package io.lumina.agent.service.impl;

import io.lumina.agent.api.vo.ExtensionRegistryVO;
import io.lumina.agent.plugin.Namespace;
import io.lumina.agent.plugin.PluginHost;
import io.lumina.agent.plugin.PluginRegistry;
import io.lumina.agent.service.ExtensionRegistryService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.List;

/**
 * 插件注册表查询服务实现
 *
 * @author Lumina Team
 * @since 3.15.0
 */
@Service
@RequiredArgsConstructor
public class ExtensionRegistryServiceImpl implements ExtensionRegistryService {

    private final PluginHost pluginHost;

    @Override
    public ExtensionRegistryVO overview() {
        PluginRegistry registry = pluginHost.registry();

        List<ExtensionRegistryVO.PluginVO> plugins = new ArrayList<>();
        for (PluginRegistry.PluginState state : registry.states()) {
            plugins.add(new ExtensionRegistryVO.PluginVO(state.name(), state.loaded(), state.effects()));
        }

        List<ExtensionRegistryVO.NamespaceVO> namespaces = new ArrayList<>();
        for (Namespace<?> namespace : pluginHost.namespaces()) {
            List<ExtensionRegistryVO.EntryVO> entries = namespace.entries().stream()
                    .map(entry -> new ExtensionRegistryVO.EntryVO(entry.key(), entry.source()))
                    .toList();
            namespaces.add(new ExtensionRegistryVO.NamespaceVO(namespace.name(), namespace.size(), entries));
        }

        List<String> services = registry.serviceKeys().stream()
                .map(ExtensionRegistryServiceImpl::simpleName)
                .toList();

        return new ExtensionRegistryVO(plugins, namespaces, services, registry.events());
    }

    /**
     * 服务类型名只留类名：总览是给人看的，包名没有信息量
     */
    private static String simpleName(String className) {
        int dot = className.lastIndexOf('.');
        return dot < 0 ? className : className.substring(dot + 1);
    }
}
