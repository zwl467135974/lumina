package io.lumina.agent.infrastructure.entity;

import com.baomidou.mybatisplus.annotation.*;
import lombok.Data;

import java.io.Serializable;
import java.time.LocalDateTime;

/**
 * Agent 数据库实体（DO）
 *
 * @author Lumina Team
 * @since 1.0.0
 */
@Data
@TableName("lumina_agent")
public class AgentDO implements Serializable {

    private static final long serialVersionUID = 1L;

    /**
     * Agent ID
     */
    @TableId(value = "agent_id", type = IdType.AUTO)
    private Long agentId;

    /**
     * Agent 名称
     */
    @TableField("agent_name")
    private String agentName;

    /**
     * Agent 类型
     */
    @TableField("agent_type")
    private String agentType;

    /**
     * 描述
     */
    @TableField("description")
    private String description;

    /**
     * LLM 配置 JSON
     */
    @TableField("llm_config")
    private String llmConfig;

    /**
     * 子 Agent 配置 JSON（MultiAgent 模式）
     */
    @TableField("sub_agents")
    private String subAgents;

    /**
     * 工具列表（逗号分隔）
     */
    @TableField("tools")
    private String tools;

    /**
     * 租户 ID
     */
    @TableField("tenant_id")
    private Long tenantId;

    /**
     * 状态（0-禁用，1-启用）
     */
    @TableField("status")
    private Integer status;

    /**
     * 每分钟最大请求数，0=用全局默认
     */
    @TableField("rate_limit")
    private Integer rateLimit;

    /**
     * 最大并发执行数，0=不限制
     */
    @TableField("max_concurrent")
    private Integer maxConcurrent;

    /**
     * 负责人用户 ID（数字员工的人类负责人）
     */
    @TableField(value = "owner_user_id", updateStrategy = FieldStrategy.ALWAYS)
    private Long ownerUserId;

    /**
     * 用途说明
     */
    @TableField(value = "purpose", updateStrategy = FieldStrategy.ALWAYS)
    private String purpose;

    /**
     * 权限范围：允许使用的工具名白名单（逗号分隔，null=不额外限制）
     */
    @TableField(value = "permission_scope", updateStrategy = FieldStrategy.ALWAYS)
    private String permissionScope;

    /**
     * 生命周期状态：DRAFT/ACTIVE/SUSPENDED/RETIRED
     */
    @TableField(value = "lifecycle_status", updateStrategy = FieldStrategy.ALWAYS)
    private String lifecycleStatus;

    /**
     * 最近一次生命周期变更原因
     */
    @TableField(value = "lifecycle_reason", updateStrategy = FieldStrategy.ALWAYS)
    private String lifecycleReason;

    /**
     * 身份注册（首次激活）时间
     */
    @TableField(value = "registered_at", updateStrategy = FieldStrategy.ALWAYS)
    private LocalDateTime registeredAt;

    /**
     * 创建时间
     */
    @TableField(value = "create_time", fill = FieldFill.INSERT)
    private LocalDateTime createTime;

    /**
     * 更新时间
     */
    @TableField(value = "update_time", fill = FieldFill.INSERT_UPDATE)
    private LocalDateTime updateTime;

    /**
     * 逻辑删除（0-未删除，1-已删除）
     */
    @TableLogic
    @TableField("deleted")
    private Integer deleted;
}
