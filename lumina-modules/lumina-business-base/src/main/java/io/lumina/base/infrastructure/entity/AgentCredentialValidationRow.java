package io.lumina.base.infrastructure.entity;

import lombok.Data;

import java.io.Serializable;
import java.time.LocalDateTime;

/**
 * Agent 凭据校验行（lumina_agent_credential JOIN lumina_agent）
 *
 * <p>仅用于 API Token 校验路径读取 Agent 凭据及其所属 Agent 的状态/生命周期，
 * 不参与业务 CRUD（凭据管理在 agent 模块）。
 *
 * @author Lumina Team
 * @since 3.15.0
 */
@Data
public class AgentCredentialValidationRow implements Serializable {

    private static final long serialVersionUID = 1L;

    private String credentialId;

    private Long agentId;

    private Long tenantId;

    private String scopes;

    private LocalDateTime expiresAt;

    private Integer revoked;

    /** Agent 名称（作为审计用户名展示） */
    private String agentName;

    /** Agent 启用状态（1-启用） */
    private Integer agentStatus;

    /** Agent 生命周期状态（仅 ACTIVE 可执行） */
    private String lifecycleStatus;

    /** Agent 所属租户（必须与凭据租户一致） */
    private Long agentTenantId;
}
