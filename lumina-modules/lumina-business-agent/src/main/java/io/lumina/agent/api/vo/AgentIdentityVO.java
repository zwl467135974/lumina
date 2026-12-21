package io.lumina.agent.api.vo;

import lombok.Data;

import java.io.Serializable;
import java.time.LocalDateTime;

/**
 * Agent 身份与注册表 VO（D5）
 *
 * @author Lumina Team
 * @since 3.15.0
 */
@Data
public class AgentIdentityVO implements Serializable {

    private static final long serialVersionUID = 1L;

    private Long agentId;

    private String agentName;

    private String agentType;

    /** 启用状态（0-禁用，1-启用） */
    private Integer status;

    /** 负责人用户 ID */
    private Long ownerUserId;

    /** 负责人用户名（按用户表解析，可空） */
    private String ownerUsername;

    /** 用途说明 */
    private String purpose;

    /** 权限范围：工具名白名单（逗号分隔） */
    private String permissionScope;

    /** 生命周期状态：DRAFT/ACTIVE/SUSPENDED/RETIRED */
    private String lifecycleStatus;

    /** 最近一次生命周期变更原因 */
    private String lifecycleReason;

    /** 身份注册（首次激活）时间 */
    private LocalDateTime registeredAt;

    /** 当前有效（未撤销、未过期）凭据数量 */
    private Long activeCredentials;
}
