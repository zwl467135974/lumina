package io.lumina.common.core;

import lombok.extern.slf4j.Slf4j;

/**
 * Base 上下文工具类
 *
 * <p>使用单个 {@link ThreadLocal}&lt;{@link LoginContext}&gt; 快照存储当前请求的用户上下文信息
 * （租户 ID、用户 ID、用户名、角色、权限）。
 *
 * <p>通过 {@link #current()} 与 {@link #setCurrent(LoginContext)} 暴露快照级读写，
 * 配合 Micrometer Context Propagation 实现跨线程（Reactor subscribeOn / boundedElastic）的自动传播，
 * 解决 Agent 执行引擎与工具调用在线程切换时上下文丢失、租户隔离失效的问题。
 *
 * @author Lumina Team
 * @since 1.0.0
 */
@Slf4j
public class BaseContext {

    /**
     * 当前请求的登录上下文快照
     */
    private static final ThreadLocal<LoginContext> CONTEXT = new ThreadLocal<>();

    /**
     * 当前会话 ID（独立于 LoginContext，用于 Agent 工具调用记录关联会话上下文）
     */
    private static final ThreadLocal<String> CONVERSATION_ID = new ThreadLocal<>();

    /**
     * 当前异步任务 UUID（用于 Trace 关联异步任务记录）
     */
    private static final ThreadLocal<String> TASK_UUID = new ThreadLocal<>();

    /**
     * 当前执行的 Trace UUID（一次 Agent 执行 = 一个 Trace；工具调用、审批记录、运行时审计事件据此关联到这次执行）
     */
    private static final ThreadLocal<String> TRACE_UUID = new ThreadLocal<>();

    // ==================== 快照级操作（供 ThreadLocalAccessor / 跨线程传播使用）====================

    /**
     * 获取当前上下文快照
     *
     * @return 当前线程的 LoginContext，未设置时返回 null
     */
    public static LoginContext current() {
        return CONTEXT.get();
    }

    /**
     * 设置当前上下文快照
     *
     * @param ctx 上下文快照，传入 null 等同于 {@link #clear()}
     */
    public static void setCurrent(LoginContext ctx) {
        if (ctx == null) {
            CONTEXT.remove();
        } else {
            CONTEXT.set(ctx);
        }
    }

    // ==================== 个体字段读写 ====================

    /**
     * 设置租户 ID
     */
    public static void setTenantId(Long tenantId) {
        LoginContext cur = current();
        setCurrent(new LoginContext(
                tenantId,
                cur != null ? cur.userId() : null,
                cur != null ? cur.username() : null,
                cur != null ? cur.roles() : null,
                cur != null ? cur.permissions() : null
        ));
        log.debug("设置租户 ID: {}", tenantId);
    }

    /**
     * 获取租户 ID
     */
    public static Long getTenantId() {
        LoginContext ctx = current();
        return ctx != null ? ctx.tenantId() : null;
    }

    /**
     * 设置用户 ID
     */
    public static void setUserId(Long userId) {
        LoginContext cur = current();
        setCurrent(new LoginContext(
                cur != null ? cur.tenantId() : null,
                userId,
                cur != null ? cur.username() : null,
                cur != null ? cur.roles() : null,
                cur != null ? cur.permissions() : null
        ));
    }

    /**
     * 获取用户 ID
     */
    public static Long getUserId() {
        LoginContext ctx = current();
        return ctx != null ? ctx.userId() : null;
    }

    /**
     * 设置用户名
     */
    public static void setUsername(String username) {
        LoginContext cur = current();
        setCurrent(new LoginContext(
                cur != null ? cur.tenantId() : null,
                cur != null ? cur.userId() : null,
                username,
                cur != null ? cur.roles() : null,
                cur != null ? cur.permissions() : null
        ));
    }

    /**
     * 获取用户名
     */
    public static String getUsername() {
        LoginContext ctx = current();
        return ctx != null ? ctx.username() : null;
    }

    /**
     * 设置角色列表
     */
    public static void setRoles(String[] roles) {
        LoginContext cur = current();
        setCurrent(new LoginContext(
                cur != null ? cur.tenantId() : null,
                cur != null ? cur.userId() : null,
                cur != null ? cur.username() : null,
                roles,
                cur != null ? cur.permissions() : null
        ));
    }

    /**
     * 获取角色列表
     */
    public static String[] getRoles() {
        LoginContext ctx = current();
        return ctx != null ? ctx.roles() : null;
    }

    /**
     * 设置权限列表
     */
    public static void setPermissions(String[] permissions) {
        LoginContext cur = current();
        setCurrent(new LoginContext(
                cur != null ? cur.tenantId() : null,
                cur != null ? cur.userId() : null,
                cur != null ? cur.username() : null,
                cur != null ? cur.roles() : null,
                permissions
        ));
    }

    /**
     * 获取权限列表
     */
    public static String[] getPermissions() {
        LoginContext ctx = current();
        return ctx != null ? ctx.permissions() : null;
    }

    // ==================== 会话 ID ====================

    /**
     * 设置会话 ID（Agent 执行入口调用，工具适配器通过 {@link #getConversationId()} 读取）
     *
     * @param conversationId 会话 ID
     */
    public static void setConversationId(String conversationId) {
        CONVERSATION_ID.set(conversationId);
    }

    /**
     * 获取会话 ID
     *
     * @return 当前线程绑定的会话 ID，未设置时返回 null
     */
    public static String getConversationId() {
        return CONVERSATION_ID.get();
    }

    /**
     * 清除会话 ID
     */
    public static void clearConversationId() {
        CONVERSATION_ID.remove();
    }

    // ==================== 异步任务 UUID ====================

    /**
     * 设置异步任务 UUID（异步执行入口调用，引擎层 Trace 通过此关联任务记录）
     *
     * @param taskUuid 任务 UUID
     */
    public static void setTaskUuid(String taskUuid) {
        TASK_UUID.set(taskUuid);
    }

    /**
     * 获取异步任务 UUID
     *
     * @return 当前线程绑定的任务 UUID，未设置时返回 null
     */
    public static String getTaskUuid() {
        return TASK_UUID.get();
    }

    /**
     * 清除异步任务 UUID
     */
    public static void clearTaskUuid() {
        TASK_UUID.remove();
    }

    // ==================== 执行 Trace UUID ====================

    /**
     * 设置当前执行的 Trace UUID（TraceCollector.startTrace 调用，finishTrace 清除）
     *
     * @param traceUuid Trace UUID
     */
    public static void setTraceUuid(String traceUuid) {
        TRACE_UUID.set(traceUuid);
    }

    /**
     * 获取当前执行的 Trace UUID
     *
     * @return 当前线程绑定的 Trace UUID，未设置时返回 null
     */
    public static String getTraceUuid() {
        return TRACE_UUID.get();
    }

    /**
     * 清除当前执行的 Trace UUID
     */
    public static void clearTraceUuid() {
        TRACE_UUID.remove();
    }

    // ==================== 会话模式（v3.13 plan/build/yolo） ====================

    /**
     * 会话 ID 绑定的执行模式（PLAN/BUILD/YOLO）；未设置（null）表示非交互入口，默认确认规则不生效
     */
    private static final ThreadLocal<String> SESSION_MODE = new ThreadLocal<>();

    /**
     * 设置会话执行模式（Agent 执行入口调用，工具安全管线通过 {@link #getSessionMode()} 读取）
     *
     * <p>取值：{@code PLAN}（只读约束：非可证明只读的工具调用被构造性阻断）、
     * {@code BUILD}（交互入口默认：非只读调用需人工确认）、{@code YOLO}（跳过人工审批，
     * 但平台 DENY 与单调守卫仍然生效）；未设置表示非交互入口（OpenAI 兼容、A2A、
     * 异步任务、工作流），默认确认规则不生效，只有名单策略。
     *
     * @param sessionMode 会话模式（null 等同未设置）
     */
    public static void setSessionMode(String sessionMode) {
        if (sessionMode == null || sessionMode.isBlank()) {
            SESSION_MODE.remove();
        } else {
            SESSION_MODE.set(sessionMode.trim().toUpperCase());
        }
    }

    /**
     * 获取会话执行模式
     *
     * @return 当前线程绑定的模式（PLAN/BUILD/YOLO），未设置返回 null
     */
    public static String getSessionMode() {
        return SESSION_MODE.get();
    }

    /**
     * 清除会话执行模式
     */
    public static void clearSessionMode() {
        SESSION_MODE.remove();
    }

    // ==================== Agent 身份归因（D5） ====================

    /**
     * 当前请求的 Agent ID：Agent 凭据（sk-agent-...）调用时为凭据绑定的 Agent；
     * 用户直接执行 Agent 时由执行入口写入目标 Agent，用于审计按 Agent 归因
     */
    private static final ThreadLocal<Long> AGENT_ID = new ThreadLocal<>();

    /**
     * 设置当前 Agent ID（null 等同清除）
     */
    public static void setAgentId(Long agentId) {
        if (agentId == null) {
            AGENT_ID.remove();
        } else {
            AGENT_ID.set(agentId);
        }
    }

    /**
     * 获取当前 Agent ID（非 Agent 身份/执行链路返回 null）
     */
    public static Long getAgentId() {
        return AGENT_ID.get();
    }

    /**
     * 清除当前 Agent ID
     */
    public static void clearAgentId() {
        AGENT_ID.remove();
    }

    /**
     * 调用方主体是否为 Agent 凭据（X-Agent-Id 注入的原始身份；仅用于最小权限边界校验，
     * 与执行链路的审计归因 {@link #getAgentId()} 区分）
     */
    private static final ThreadLocal<Long> CALLER_AGENT_ID = new ThreadLocal<>();

    /**
     * 获取调用方 Agent 身份（仅当请求以 Agent 凭据认证时非空）
     */
    public static Long getCallerAgentId() {
        return CALLER_AGENT_ID.get();
    }

    // ==================== 角色与权限判定 ====================

    /**
     * 判断是否是超级管理员
     */
    public static boolean isSuperAdmin() {
        String[] roles = getRoles();
        if (roles == null) {
            return false;
        }
        for (String role : roles) {
            if ("SUPER_ADMIN".equals(role)) {
                return true;
            }
        }
        return false;
    }

    /**
     * 判断是否是租户管理员
     */
    public static boolean isTenantAdmin() {
        String[] roles = getRoles();
        if (roles == null) {
            return false;
        }
        for (String role : roles) {
            if ("TENANT_ADMIN".equals(role)) {
                return true;
            }
        }
        return false;
    }

    /**
     * 判断是否拥有指定权限
     */
    public static boolean hasPermission(String permission) {
        // 超级管理员拥有所有权限
        if (isSuperAdmin()) {
            return true;
        }

        String[] permissions = getPermissions();
        if (permissions == null) {
            return false;
        }

        for (String perm : permissions) {
            if (perm.equals(permission)) {
                return true;
            }
            // 支持通配符匹配（例如：system:* 匹配 system:user、system:role 等）
            if (perm.endsWith("*")) {
                String prefix = perm.substring(0, perm.length() - 1);
                if (permission.startsWith(prefix)) {
                    return true;
                }
            }
        }
        return false;
    }

    /**
     * 判断是否拥有指定角色
     */
    public static boolean hasRole(String role) {
        String[] roles = getRoles();
        if (roles == null) {
            return false;
        }
        for (String r : roles) {
            if (r.equals(role)) {
                return true;
            }
        }
        return false;
    }

    /**
     * 清除上下文信息
     */
    public static void clear() {
        CONTEXT.remove();
        CONVERSATION_ID.remove();
        TASK_UUID.remove();
        TRACE_UUID.remove();
        SESSION_MODE.remove();
        AGENT_ID.remove();
        CALLER_AGENT_ID.remove();
        log.debug("清除 Base 上下文");
    }

    /**
     * 从 HttpServletRequest Header 中提取并设置上下文信息
     *
     * <p>一次性构建不可变快照，避免多次 ThreadLocal 写入。
     *
     * @param userIdHeader      用户 ID Header（X-User-Id）
     * @param usernameHeader    用户名 Header（X-Username）
     * @param tenantIdHeader    租户 ID Header（X-Tenant-Id）
     * @param rolesHeader       角色列表 Header（X-Roles，逗号分隔）
     * @param permissionsHeader 权限列表 Header（X-Permissions，逗号分隔）
     */
    public static void initFromHeaders(String userIdHeader, String usernameHeader,
                                       String tenantIdHeader, String rolesHeader,
                                       String permissionsHeader) {
        initFromHeaders(userIdHeader, usernameHeader, tenantIdHeader, rolesHeader, permissionsHeader, null);
    }

    /**
     * 从 HttpServletRequest Header 中提取并设置上下文信息（含 Agent 身份归因）
     *
     * @param agentIdHeader Agent ID Header（X-Agent-Id，Agent 凭据调用时由网关/过滤器注入）
     */
    public static void initFromHeaders(String userIdHeader, String usernameHeader,
                                       String tenantIdHeader, String rolesHeader,
                                       String permissionsHeader, String agentIdHeader) {
        Long userId = parseLongHeader("X-User-Id", userIdHeader);
        Long tenantId = parseLongHeader("X-Tenant-Id", tenantIdHeader);
        Long agentId = parseLongHeader("X-Agent-Id", agentIdHeader);
        String[] roles = (rolesHeader != null && !rolesHeader.isEmpty()) ? rolesHeader.split(",") : null;
        String[] permissions = (permissionsHeader != null && !permissionsHeader.isEmpty())
                ? permissionsHeader.split(",") : null;

        setCurrent(new LoginContext(tenantId, userId, usernameHeader, roles, permissions));
        setAgentId(agentId);
        if (agentId == null) {
            CALLER_AGENT_ID.remove();
        } else {
            CALLER_AGENT_ID.set(agentId);
        }

        log.debug("BaseContext 初始化完成: userId={}, username={}, tenantId={}, roles={}, agentId={}",
                userId, usernameHeader, tenantId, roles, agentId);
    }

    private static Long parseLongHeader(String headerName, String value) {
        if (value == null) {
            return null;
        }
        try {
            return Long.valueOf(value);
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException(
                    "请求头 " + headerName + " 的值不是合法数字: " + value, e);
        }
    }
}
