package io.lumina.agent.domain.model;

import io.lumina.common.core.ErrorCode;
import io.lumina.common.exception.BusinessException;
import lombok.Data;

import java.io.Serializable;
import java.time.LocalDateTime;
import java.util.Locale;
import java.util.Set;

/**
 * Agent 领域实体
 *
 * @author Lumina Team
 * @since 1.0.0
 */
@Data
public class Agent implements Serializable {

    private static final long serialVersionUID = 1L;

    /**
     * Agent ID
     */
    private Long agentId;

    /**
     * Agent 名称
     */
    private String agentName;

    /**
     * Agent 类型
     */
    private String agentType;

    /**
     * 描述
     */
    private String description;

    /**
     * LLM 配置 JSON（modelType/modelName/temperature 等）
     */
    private String llmConfig;

    /**
     * 子 Agent 配置 JSON（MultiAgent 模式）
     */
    private String subAgents;

    /**
     * 工具列表（逗号分隔）
     */
    private String tools;

    /**
     * 租户 ID
     */
    private Long tenantId;

    /**
     * 状态（0-禁用，1-启用）
     */
    private Integer status;

    /**
     * 每分钟最大请求数，0=用全局默认
     */
    private Integer rateLimit;

    /**
     * 最大并发执行数，0=不限制
     */
    private Integer maxConcurrent;

    /**
     * 创建时间
     */
    private LocalDateTime createTime;

    /**
     * 更新时间
     */
    private LocalDateTime updateTime;

    /**
     * 负责人用户 ID（数字员工的人类负责人）
     */
    private Long ownerUserId;

    /**
     * 用途说明
     */
    private String purpose;

    /**
     * 权限范围：允许使用的工具名白名单（逗号分隔，null=不额外限制）
     */
    private String permissionScope;

    /**
     * 生命周期状态：DRAFT/ACTIVE/SUSPENDED/RETIRED（null 按 ACTIVE 处理，兼容存量数据）
     */
    private String lifecycleStatus;

    /**
     * 最近一次生命周期变更原因
     */
    private String lifecycleReason;

    /**
     * 身份注册（首次激活）时间
     */
    private LocalDateTime registeredAt;

    /** 生命周期状态常量（D5 Agent 身份） */
    public static final String LIFECYCLE_DRAFT = "DRAFT";
    public static final String LIFECYCLE_ACTIVE = "ACTIVE";
    public static final String LIFECYCLE_SUSPENDED = "SUSPENDED";
    public static final String LIFECYCLE_RETIRED = "RETIRED";

    private static final Set<String> LIFECYCLE_STATES =
            Set.of(LIFECYCLE_DRAFT, LIFECYCLE_ACTIVE, LIFECYCLE_SUSPENDED, LIFECYCLE_RETIRED);

    /**
     * 生效的生命周期状态（null/空 视为 ACTIVE）
     */
    public String effectiveLifecycleStatus() {
        return lifecycleStatus == null || lifecycleStatus.isBlank() ? LIFECYCLE_ACTIVE : lifecycleStatus;
    }

    /**
     * 校验 Agent 当前是否可执行：启用状态 + 生命周期必须为 ACTIVE
     *
     * <p>DRAFT（未激活）、SUSPENDED（治理暂停）、RETIRED（已退役）一律拒绝执行。
     */
    public void ensureExecutable() {
        if (status == null || status != 1) {
            throw new BusinessException(ErrorCode.AGENT_NOT_ACTIVE);
        }
        switch (effectiveLifecycleStatus()) {
            case LIFECYCLE_DRAFT -> throw new BusinessException(ErrorCode.AGENT_DRAFT);
            case LIFECYCLE_SUSPENDED -> throw new BusinessException(ErrorCode.AGENT_SUSPENDED);
            case LIFECYCLE_RETIRED -> throw new BusinessException(ErrorCode.AGENT_RETIRED);
            default -> {
                // ACTIVE：可执行
            }
        }
    }

    /**
     * 生命周期状态迁移（D5）：DRAFT→ACTIVE/RETIRED；ACTIVE→SUSPENDED/RETIRED；
     * SUSPENDED→ACTIVE/RETIRED；RETIRED 为终态不可再变更。
     *
     * @param target 目标状态（忽略大小写）
     * @param reason 变更原因（可空）
     */
    public void changeLifecycle(String target, String reason) {
        if (target == null || target.isBlank()) {
            return;
        }
        String next = target.trim().toUpperCase(Locale.ROOT);
        if (!LIFECYCLE_STATES.contains(next)) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "未知的生命周期状态: " + target);
        }
        String current = effectiveLifecycleStatus();
        if (next.equals(current)) {
            if (reason != null) {
                this.lifecycleReason = reason;
            }
            return;
        }
        boolean allowed = switch (current) {
            case LIFECYCLE_DRAFT -> LIFECYCLE_ACTIVE.equals(next) || LIFECYCLE_RETIRED.equals(next);
            case LIFECYCLE_ACTIVE -> LIFECYCLE_SUSPENDED.equals(next) || LIFECYCLE_RETIRED.equals(next);
            case LIFECYCLE_SUSPENDED -> LIFECYCLE_ACTIVE.equals(next) || LIFECYCLE_RETIRED.equals(next);
            default -> false; // RETIRED 终态
        };
        if (!allowed) {
            throw new BusinessException(ErrorCode.AGENT_LIFECYCLE_TRANSITION_INVALID,
                    "不允许的生命周期状态转换: " + current + " → " + next);
        }
        this.lifecycleStatus = next;
        if (reason != null) {
            this.lifecycleReason = reason;
        }
        if (LIFECYCLE_ACTIVE.equals(next) && this.registeredAt == null) {
            this.registeredAt = LocalDateTime.now();
        }
    }

    /**
     * 激活 Agent
     */
    public void activate() {
        if (this.status == 1) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "Agent 已是启用状态");
        }
        this.status = 1;
    }

    /**
     * 禁用 Agent
     */
    public void deactivate() {
        if (this.status == 0) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "Agent 已是禁用状态");
        }
        this.status = 0;
    }

    /**
     * 判断是否启用
     */
    public boolean isActive() {
        return this.status == 1;
    }

    /**
     * 验证 Agent 名称
     */
    public void validateName() {
        if (agentName == null || agentName.trim().isEmpty()) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "Agent 名称不能为空");
        }
        if (agentName.length() > 100) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "Agent 名称长度不能超过100个字符");
        }
    }

    /**
     * 验证 Agent 类型
     */
    public void validateType() {
        if (agentType == null || agentType.trim().isEmpty()) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "Agent 类型不能为空");
        }
    }
}
