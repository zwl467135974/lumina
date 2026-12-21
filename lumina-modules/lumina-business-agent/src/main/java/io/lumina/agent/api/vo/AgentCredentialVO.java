package io.lumina.agent.api.vo;

import lombok.Data;

import java.io.Serializable;
import java.time.LocalDateTime;

/**
 * Agent 短期凭据 VO（D5）
 *
 * @author Lumina Team
 * @since 3.15.0
 */
@Data
public class AgentCredentialVO implements Serializable {

    private static final long serialVersionUID = 1L;

    /** 凭据对外 ID */
    private String credentialId;

    private Long agentId;

    private String name;

    /** 明文（仅签发时返回一次，之后不可再取） */
    private String token;

    /** 明文前缀（展示用） */
    private String tokenPrefix;

    private String scopes;

    private LocalDateTime expiresAt;

    /** 是否已撤销 */
    private Boolean revoked;

    /** 是否已过期（计算字段） */
    private Boolean expired;

    private LocalDateTime revokedAt;

    private LocalDateTime lastUsedAt;

    private LocalDateTime createTime;
}
