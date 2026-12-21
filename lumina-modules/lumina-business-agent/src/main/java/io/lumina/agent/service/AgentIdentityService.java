package io.lumina.agent.service;

import io.lumina.agent.api.dto.AgentIdentityDTO;
import io.lumina.agent.api.vo.AgentIdentityVO;

/**
 * Agent 身份与注册表服务（D5）
 *
 * <p>把 Agent 当作有负责人、有用途、有权限范围、有生命周期的"数字员工"来管理。
 *
 * @author Lumina Team
 * @since 3.15.0
 */
public interface AgentIdentityService {

    /**
     * 查询 Agent 身份与注册表信息
     */
    AgentIdentityVO getIdentity(Long agentId);

    /**
     * 更新 Agent 身份与注册表信息（含生命周期状态迁移；转为 SUSPENDED/RETIRED 时撤销全部凭据）
     */
    AgentIdentityVO updateIdentity(Long agentId, AgentIdentityDTO dto);
}
