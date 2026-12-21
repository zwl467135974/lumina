package io.lumina.agent.service;

import io.lumina.agent.api.dto.CreateAgentShareDTO;
import io.lumina.agent.api.dto.UpdateAgentShareDTO;
import io.lumina.agent.api.vo.AgentShareVO;

import java.util.List;

/**
 * Agent 公开分享管理服务（管理端，需 agent:update 权限）
 *
 * @author Lumina Team
 * @since 3.15.0
 */
public interface AgentShareService {

    /**
     * 查询 Agent 的分享列表
     */
    List<AgentShareVO> listShares(Long agentId);

    /**
     * 创建分享
     */
    AgentShareVO createShare(Long agentId, CreateAgentShareDTO dto);

    /**
     * 更新分享（名称/欢迎语/启停/过期时间）
     */
    AgentShareVO updateShare(Long agentId, Long shareId, UpdateAgentShareDTO dto);

    /**
     * 删除分享（逻辑删除，旧链接立即失效）
     */
    void deleteShare(Long agentId, Long shareId);

    /**
     * 重置分享令牌（旧链接立即失效）
     */
    AgentShareVO rotateToken(Long agentId, Long shareId);
}
