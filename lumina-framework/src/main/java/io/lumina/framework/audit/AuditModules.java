package io.lumina.framework.audit;

import java.util.List;
import java.util.Set;

/**
 * 审计模块目录
 *
 * <p>{@code @Audit(module = ...)} 的 module 是自由字符串，散落在各模块的 Controller 与运行时发布点。
 * 这里登记全部已知取值，供审计页的模块下拉与"仅 AI 事件"视图使用；新增模块时在此登记一行。
 * 未登记的 module 照常入库与导出，只是不在下拉里（不会丢数据）。
 *
 * @author Lumina Team
 * @since 3.15.0
 */
public final class AuditModules {

    /** 模块：编码 + 是否 AI 特有事件 */
    public record Module(String code, boolean aiEvent) {}

    /** 全部已知模块（登记顺序即下拉顺序） */
    public static final List<Module> ALL = List.of(
            // AI 特有事件：执行、触发、入站、协议端点、模型、检索、工具审批
            new Module("agent", true),
            new Module("agent_trigger", true),
            new Module("inbound_channel", true),
            new Module("model_route", true),
            new Module("retrieval", true),
            new Module("tool_approval", true),
            new Module("mcp", true),
            new Module("mcp_server", true),
            new Module("a2a", true),
            new Module("agent_identity", true),
            new Module("agent_share", true),
            new Module("llm_provider", true),
            new Module("knowledge", true),
            new Module("knowledge_base", true),
            new Module("evaluation", true),
            new Module("ab_test", true),
            new Module("prompt", true),
            new Module("skill", true),
            new Module("workflow", true),
            new Module("agent_template", true),
            new Module("policy", true),
            // 平台管理
            new Module("audit_log", false),
            new Module("user", false),
            new Module("tenant", false),
            new Module("role", false),
            new Module("permission", false),
            new Module("auth", false),
            new Module("api_token", false),
            new Module("online_user", false),
            new Module("dict", false),
            new Module("file", false),
            new Module("speech", false),
            new Module("notification", false),
            new Module("webhook", false));

    /** AI 特有事件的模块编码 */
    public static final Set<String> AI_EVENT_CODES = ALL.stream()
            .filter(Module::aiEvent)
            .map(Module::code)
            .collect(java.util.stream.Collectors.toUnmodifiableSet());

    private AuditModules() {}

    /**
     * 是否 AI 特有事件
     */
    public static boolean isAiEvent(String module) {
        return module != null && AI_EVENT_CODES.contains(module);
    }
}
