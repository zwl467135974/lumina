package io.lumina.agent.infrastructure.entity;

import com.baomidou.mybatisplus.annotation.FieldFill;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableLogic;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.io.Serializable;
import java.time.LocalDateTime;

/**
 * Agent 短期凭据实体（lumina_agent_credential，D5）
 *
 * <p>明文格式 {@code sk-agent-<Base62>}，DB 仅存 SHA-256 哈希；有效期最长 24 小时，
 * 支持显式撤销；Agent 暂停/退役时批量撤销。
 *
 * @author Lumina Team
 * @since 3.15.0
 */
@Data
@TableName("lumina_agent_credential")
public class AgentCredentialDO implements Serializable {

    private static final long serialVersionUID = 1L;

    @TableId(value = "id", type = IdType.AUTO)
    private Long id;

    /** 凭据对外 ID（UUID） */
    @TableField("credential_id")
    private String credentialId;

    @TableField("agent_id")
    private Long agentId;

    @TableField("tenant_id")
    private Long tenantId;

    @TableField("name")
    private String name;

    @TableField("token_hash")
    private String tokenHash;

    /** 明文前缀（仅展示用） */
    @TableField("token_prefix")
    private String tokenPrefix;

    @TableField("scopes")
    private String scopes;

    @TableField("expires_at")
    private LocalDateTime expiresAt;

    /** 是否已撤销（0-否，1-是） */
    @TableField("revoked")
    private Integer revoked;

    @TableField("revoked_at")
    private LocalDateTime revokedAt;

    @TableField("revoked_by")
    private Long revokedBy;

    @TableField("last_used_at")
    private LocalDateTime lastUsedAt;

    @TableField("issued_by")
    private Long issuedBy;

    @TableField(value = "create_time", fill = FieldFill.INSERT)
    private LocalDateTime createTime;

    @TableField(value = "update_time", fill = FieldFill.INSERT_UPDATE)
    private LocalDateTime updateTime;

    @TableLogic
    @TableField("deleted")
    private Integer deleted;
}
