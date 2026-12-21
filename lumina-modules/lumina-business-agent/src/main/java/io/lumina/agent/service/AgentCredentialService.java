package io.lumina.agent.service;

import io.lumina.agent.api.dto.CreateAgentCredentialDTO;
import io.lumina.agent.api.vo.AgentCredentialVO;

import java.util.List;

/**
 * Agent 短期凭据服务（D5）
 *
 * <p>凭据绑定到具体 Agent，有效期 60 秒 ~ 24 小时，可即时撤销；
 * 明文只在签发时返回一次，DB 仅存 SHA-256 哈希。
 *
 * @author Lumina Team
 * @since 3.15.0
 */
public interface AgentCredentialService {

    /**
     * 查询 Agent 的凭据列表（不含明文）
     */
    List<AgentCredentialVO> listCredentials(Long agentId);

    /**
     * 签发短期凭据（仅 ACTIVE 且启用的 Agent 可签发）
     *
     * @return 凭据信息（含一次性明文 token）
     */
    AgentCredentialVO issueCredential(Long agentId, CreateAgentCredentialDTO dto);

    /**
     * 撤销凭据（幂等；立即生效）
     */
    void revokeCredential(Long agentId, String credentialId);
}
