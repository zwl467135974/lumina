package io.lumina.agent.api.dto;

import jakarta.validation.constraints.Size;
import lombok.Data;

import java.io.Serializable;

/**
 * 签发 Agent 短期凭据 DTO（D5）
 *
 * @author Lumina Team
 * @since 3.15.0
 */
@Data
public class CreateAgentCredentialDTO implements Serializable {

    private static final long serialVersionUID = 1L;

    /** 凭据名称 */
    @Size(max = 100, message = "凭据名称不能超过 100 个字符")
    private String name;

    /** 有效期（秒）：默认 3600，范围 60 ~ 86400（最长 24 小时） */
    private Integer ttlSeconds;

    /** 权限范围（逗号分隔；当前仅支持 agent:execute，默认 agent:execute） */
    @Size(max = 256, message = "权限范围不能超过 256 个字符")
    private String scopes;
}
