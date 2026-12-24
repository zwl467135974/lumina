package io.lumina.agent.tool;

import io.lumina.agent.plugin.Namespace;

/**
 * 工具命名空间：全部工具定义的注册表（{@value #NAME}，工具名区分大小写）
 *
 * <p>{@link io.lumina.agent.manager.EnhancedToolManager} 是它的持有者：注解扫描、MCP、模块代码、插件
 * 登记的工具都在这一张表里，每条带来源。生效条目变化（新增 / 覆盖 / 撤销 / 移除）时通知监听者——
 * 执行引擎据此清 Toolkit 缓存。
 *
 * @author Lumina Team
 * @since 3.15.0
 */
public final class ToolNamespace extends Namespace<ToolDefinition> {

    public static final String NAME = "tool";

    /**
     * 注解扫描登记的工具的来源
     */
    public static final String ANNOTATION_SCAN_SOURCE = "annotation-scan";

    /**
     * 未标明来源的登记（{@code registerToolDefinition(definition)}）
     */
    public static final String API_SOURCE = "api";

    public ToolNamespace() {
        super(NAME, ToolDefinition.class);
    }
}
