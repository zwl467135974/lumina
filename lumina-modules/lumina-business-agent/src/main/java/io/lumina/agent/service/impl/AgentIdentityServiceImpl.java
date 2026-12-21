package io.lumina.agent.service.impl;

import io.lumina.agent.api.dto.AgentIdentityDTO;
import io.lumina.agent.api.vo.AgentIdentityVO;
import io.lumina.agent.domain.model.Agent;
import io.lumina.agent.engine.AgentExecutionEngine;
import io.lumina.agent.infrastructure.entity.AgentDO;
import io.lumina.agent.infrastructure.mapper.AgentCredentialMapper;
import io.lumina.agent.infrastructure.mapper.AgentIdentityMapper;
import io.lumina.agent.infrastructure.mapper.AgentMapper;
import io.lumina.agent.service.AgentIdentityService;
import io.lumina.agent.service.AgentService;
import io.lumina.common.core.BaseContext;
import io.lumina.common.core.ErrorCode;
import io.lumina.common.exception.BusinessException;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.Set;

/**
 * Agent 身份与注册表服务实现（D5）
 *
 * @author Lumina Team
 * @since 3.15.0
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class AgentIdentityServiceImpl implements AgentIdentityService {

    private final AgentService agentService;

    private final AgentMapper agentMapper;

    private final AgentIdentityMapper agentIdentityMapper;

    private final AgentCredentialMapper agentCredentialMapper;

    private final AgentExecutionEngine agentExecutionEngine;

    @Override
    public AgentIdentityVO getIdentity(Long agentId) {
        Agent agent = agentService.getAgentById(agentId);
        Long tenantId = tenantIdOf(agent);
        AgentIdentityVO vo = new AgentIdentityVO();
        vo.setAgentId(agent.getAgentId());
        vo.setAgentName(agent.getAgentName());
        vo.setAgentType(agent.getAgentType());
        vo.setStatus(agent.getStatus());
        vo.setOwnerUserId(agent.getOwnerUserId());
        vo.setOwnerUsername(agent.getOwnerUserId() != null
                ? agentIdentityMapper.selectUserInTenant(agent.getOwnerUserId(), tenantId) : null);
        vo.setPurpose(agent.getPurpose());
        vo.setPermissionScope(agent.getPermissionScope());
        vo.setLifecycleStatus(agent.effectiveLifecycleStatus());
        vo.setLifecycleReason(agent.getLifecycleReason());
        vo.setRegisteredAt(agent.getRegisteredAt());
        vo.setActiveCredentials(agentCredentialMapper.countActive(agentId, tenantId));
        return vo;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public AgentIdentityVO updateIdentity(Long agentId, AgentIdentityDTO dto) {
        Agent agent = agentService.getAgentById(agentId);
        Long tenantId = tenantIdOf(agent);

        if (dto.getOwnerUserId() != null) {
            if (dto.getOwnerUserId() == 0L) {
                agent.setOwnerUserId(null);
            } else {
                String ownerUsername = agentIdentityMapper.selectUserInTenant(dto.getOwnerUserId(), tenantId);
                if (ownerUsername == null) {
                    throw new BusinessException(ErrorCode.BAD_REQUEST, "负责人不存在或不属于当前租户");
                }
                agent.setOwnerUserId(dto.getOwnerUserId());
            }
        }
        if (dto.getPurpose() != null) {
            agent.setPurpose(trimToNull(dto.getPurpose()));
        }
        if (dto.getPermissionScope() != null) {
            agent.setPermissionScope(normalizePermissionScope(dto.getPermissionScope()));
        }

        boolean revokeCredentials = false;
        if (StringUtils.hasText(dto.getLifecycleStatus())) {
            String before = agent.effectiveLifecycleStatus();
            agent.changeLifecycle(dto.getLifecycleStatus(), dto.getLifecycleReason());
            String after = agent.effectiveLifecycleStatus();
            if (!before.equals(after)
                    && (Agent.LIFECYCLE_SUSPENDED.equals(after) || Agent.LIFECYCLE_RETIRED.equals(after))) {
                revokeCredentials = true;
            }
            if (dto.getLifecycleReason() != null) {
                agent.setLifecycleReason(trimToNull(dto.getLifecycleReason()));
            }
        }

        // 身份/注册表列配置了 updateStrategy=ALWAYS，updateById 可显式清空可空字段
        AgentDO update = new AgentDO();
        update.setAgentId(agentId);
        update.setOwnerUserId(agent.getOwnerUserId());
        update.setPurpose(agent.getPurpose());
        update.setPermissionScope(agent.getPermissionScope());
        update.setLifecycleStatus(agent.effectiveLifecycleStatus());
        update.setLifecycleReason(agent.getLifecycleReason());
        update.setRegisteredAt(agent.getRegisteredAt());
        agentMapper.updateById(update);

        if (revokeCredentials) {
            int revoked = agentCredentialMapper.revokeAllByAgent(agentId, tenantId, BaseContext.getUserId());
            log.warn("Agent 生命周期转为 {}，已撤销 {} 个凭据: agentId={}",
                    agent.effectiveLifecycleStatus(), revoked, agentId);
        }
        agentExecutionEngine.evictCache(agentId);
        log.info("更新 Agent 身份: agentId={}, lifecycle={}, ownerUserId={}, permissionScope={}",
                agentId, agent.effectiveLifecycleStatus(), agent.getOwnerUserId(), agent.getPermissionScope());
        return getIdentity(agentId);
    }

    /**
     * 权限范围归一化：逗号分隔、去空白、去重；空字符串归一化为 null（清除限制）
     */
    static String normalizePermissionScope(String raw) {
        if (!StringUtils.hasText(raw)) {
            return null;
        }
        Set<String> items = new LinkedHashSet<>();
        Arrays.stream(raw.split(","))
                .map(String::trim)
                .filter(s -> !s.isEmpty())
                .forEach(items::add);
        if (items.isEmpty()) {
            return null;
        }
        String normalized = String.join(",", items);
        if (normalized.length() > 500) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "权限范围不能超过 500 个字符");
        }
        return normalized;
    }

    private String trimToNull(String value) {
        if (!StringUtils.hasText(value)) {
            return null;
        }
        return value.trim();
    }

    private Long tenantIdOf(Agent agent) {
        if (agent.getTenantId() != null) {
            return agent.getTenantId();
        }
        return BaseContext.getTenantId() != null ? BaseContext.getTenantId() : 0L;
    }
}
