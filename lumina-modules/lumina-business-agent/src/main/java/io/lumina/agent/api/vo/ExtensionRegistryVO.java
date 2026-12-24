package io.lumina.agent.api.vo;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.List;

/**
 * 插件注册表总览 VO——已加载的插件、三类扩展点的登记情况、发布的服务与有人在听的事件
 *
 * @author Lumina Team
 * @since 3.15.0
 */
@Data
@NoArgsConstructor
@AllArgsConstructor
public class ExtensionRegistryVO {

    /**
     * 已加载的插件（按加载先后）
     */
    private List<PluginVO> plugins;

    /**
     * 扩展点命名空间（工具 / Agent 类型 / 模型提供者）
     */
    private List<NamespaceVO> namespaces;

    /**
     * 已发布的服务类型名
     */
    private List<String> services;

    /**
     * 有处理器监听的事件名
     */
    private List<String> events;

    /**
     * 插件状态
     */
    @Data
    @NoArgsConstructor
    @AllArgsConstructor
    public static class PluginVO {

        private String name;

        private boolean loaded;

        /**
         * 仍在生效的 effect 数（登记的工具 / 监听 / 依赖等）
         */
        private int effects;
    }

    /**
     * 命名空间：一类扩展点的生效条目
     */
    @Data
    @NoArgsConstructor
    @AllArgsConstructor
    public static class NamespaceVO {

        private String name;

        /**
         * 生效中的条目数
         */
        private int count;

        private List<EntryVO> entries;
    }

    /**
     * 命名空间里的一条生效条目
     */
    @Data
    @NoArgsConstructor
    @AllArgsConstructor
    public static class EntryVO {

        private String key;

        /**
         * 登记来源（插件名 / 模块名 / "mcp:<server>"）
         */
        private String source;
    }
}
