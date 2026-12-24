package io.lumina.agent.service;

import io.lumina.agent.api.vo.ExtensionRegistryVO;

/**
 * 插件注册表查询服务
 *
 * <p>只读：把宿主里的注册表整理成可查看的总览（哪些插件加载了、每个扩展点登记了什么、来自哪里）。
 * 运行期装卸走内核的 {@code PluginRegistry}，不在这里提供写接口。
 *
 * @author Lumina Team
 * @since 3.15.0
 */
public interface ExtensionRegistryService {

    /**
     * 插件注册表总览
     */
    ExtensionRegistryVO overview();
}
