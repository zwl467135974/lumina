package io.lumina.agent.mcp.server;

import java.util.Map;

/**
 * Lumina 暴露给 MCP 客户端的工具
 *
 * <p>四类资产（路线图 A2）：Agent 执行、工作流触发、知识库检索、技能目录；外加两个发现用的只读工具。
 * 每个工具声明所需权限，调用时按当前主体（API Token scope / 用户权限 / Agent 凭据 scope）校验。
 *
 * @author Lumina Team
 * @since 3.15.0
 */
public interface LuminaMcpTool {

    /** 工具名（MCP 协议里的 name） */
    String name();

    /** 展示名 */
    String title();

    /** 描述（给客户端模型看的说明） */
    String description();

    /** JSON Schema（inputSchema，固定为 object） */
    String inputSchema();

    /**
     * 所需权限码：拥有其中任意一项即可调用（与 {@code @RequirePermission} 的默认语义一致）
     *
     * <p>发现类工具（列出可执行对象）同时接受对应的执行权限——能执行的主体必须能发现可执行对象，
     * 否则只带默认 scope（{@code agent:execute}）的 API Token 用不了 MCP 服务端（与 /v1/models 的口径一致）。
     */
    String[] requiredPermissions();

    /** 只读提示（ToolAnnotations.readOnlyHint） */
    boolean readOnly();

    /** 是否可能产生破坏性副作用（ToolAnnotations.destructiveHint） */
    boolean destructive();

    /** 是否幂等（ToolAnnotations.idempotentHint） */
    boolean idempotent();

    /** 是否与开放世界交互（ToolAnnotations.openWorldHint） */
    boolean openWorld();

    /** 是否属于会改变状态的操作（需要写审计） */
    default boolean audited() {
        return !readOnly();
    }

    /**
     * 执行工具。调用时 {@code BaseContext} 已按调用方主体设置好（租户隔离 / 权限判定可直接使用）
     *
     * @param args 客户端传入的参数
     * @return 结果对象（序列化为 JSON 文本内容）
     */
    Object call(Map<String, Object> args);

    // ==================== 参数读取辅助 ====================

    default String stringArg(Map<String, Object> args, String key) {
        Object value = args == null ? null : args.get(key);
        return value == null ? null : String.valueOf(value);
    }

    default Long longArg(Map<String, Object> args, String key) {
        Object value = args == null ? null : args.get(key);
        if (value instanceof Number number) {
            return number.longValue();
        }
        if (value instanceof String text && !text.isBlank()) {
            try {
                return Long.parseLong(text.trim());
            } catch (NumberFormatException e) {
                return null;
            }
        }
        return null;
    }

    default Integer intArg(Map<String, Object> args, String key, Integer defaultValue) {
        Long value = longArg(args, key);
        return value == null ? defaultValue : value.intValue();
    }

    @SuppressWarnings("unchecked")
    default Map<String, Object> mapArg(Map<String, Object> args, String key) {
        Object value = args == null ? null : args.get(key);
        return value instanceof Map<?, ?> map ? (Map<String, Object>) map : null;
    }

    /** 缺少必填参数时的统一报错信息 */
    default String missing(String key) {
        return "Missing required argument: " + key;
    }
}
