package io.lumina.agent.service.impl;

import io.lumina.agent.api.dto.AgentIdentityDTO;
import io.lumina.agent.api.vo.AgentIdentityVO;
import io.lumina.agent.domain.model.Agent;
import io.lumina.agent.engine.AgentExecutionEngine;
import io.lumina.agent.infrastructure.entity.AgentDO;
import io.lumina.agent.infrastructure.mapper.AgentCredentialMapper;
import io.lumina.agent.infrastructure.mapper.AgentIdentityMapper;
import io.lumina.agent.infrastructure.mapper.AgentMapper;
import io.lumina.agent.service.AgentService;
import io.lumina.common.core.BaseContext;
import io.lumina.common.core.ErrorCode;
import io.lumina.common.core.LoginContext;
import io.lumina.common.exception.BusinessException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.LocalDateTime;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * AgentIdentityServiceImpl 单元测试（D5）
 *
 * @author Lumina Team
 * @since 3.15.0
 */
@ExtendWith(MockitoExtension.class)
class AgentIdentityServiceImplTest {

    @Mock
    private AgentService agentService;

    @Mock
    private AgentMapper agentMapper;

    @Mock
    private AgentIdentityMapper agentIdentityMapper;

    @Mock
    private AgentCredentialMapper agentCredentialMapper;

    @Mock
    private AgentExecutionEngine agentExecutionEngine;

    private AgentIdentityServiceImpl service;

    @BeforeEach
    void setUp() {
        service = new AgentIdentityServiceImpl(agentService, agentMapper, agentIdentityMapper,
                agentCredentialMapper, agentExecutionEngine);
        BaseContext.setCurrent(new LoginContext(10L, 7L, "admin", new String[]{"TENANT_ADMIN"},
                new String[]{"agent:update"}));
    }

    @AfterEach
    void tearDown() {
        BaseContext.clear();
    }

    private Agent agent() {
        Agent agent = new Agent();
        agent.setAgentId(1L);
        agent.setAgentName("客服助手");
        agent.setAgentType("REACT");
        agent.setTenantId(10L);
        agent.setStatus(1);
        agent.setLifecycleStatus("ACTIVE");
        agent.setRegisteredAt(LocalDateTime.of(2026, 1, 1, 0, 0));
        return agent;
    }

    @Test
    void getIdentityResolvesOwnerUsernameAndActiveCredentials() {
        Agent agent = agent();
        agent.setOwnerUserId(5L);
        agent.setPurpose("7x24 客服");
        agent.setPermissionScope("util.httpRequest,base.getUser");
        when(agentService.getAgentById(1L)).thenReturn(agent);
        when(agentIdentityMapper.selectUserInTenant(5L, 10L)).thenReturn("alice");
        when(agentCredentialMapper.countActive(1L, 10L)).thenReturn(2L);

        AgentIdentityVO vo = service.getIdentity(1L);

        assertThat(vo.getAgentId()).isEqualTo(1L);
        assertThat(vo.getAgentName()).isEqualTo("客服助手");
        assertThat(vo.getOwnerUserId()).isEqualTo(5L);
        assertThat(vo.getOwnerUsername()).isEqualTo("alice");
        assertThat(vo.getPurpose()).isEqualTo("7x24 客服");
        assertThat(vo.getPermissionScope()).isEqualTo("util.httpRequest,base.getUser");
        assertThat(vo.getLifecycleStatus()).isEqualTo("ACTIVE");
        assertThat(vo.getActiveCredentials()).isEqualTo(2L);
    }

    @Test
    void ownerMustBelongToCurrentTenant() {
        when(agentService.getAgentById(1L)).thenReturn(agent());
        when(agentIdentityMapper.selectUserInTenant(99L, 10L)).thenReturn(null);
        AgentIdentityDTO dto = new AgentIdentityDTO();
        dto.setOwnerUserId(99L);

        assertThatThrownBy(() -> service.updateIdentity(1L, dto))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getErrorCode())
                .isEqualTo(ErrorCode.BAD_REQUEST);
        verify(agentMapper, never()).updateById(any(AgentDO.class));
    }

    @Test
    void updateIdentityNormalizesAndClearsFields() {
        Agent agent = agent();
        agent.setOwnerUserId(5L);
        when(agentService.getAgentById(1L)).thenReturn(agent);
        when(agentCredentialMapper.countActive(1L, 10L)).thenReturn(0L);
        AgentIdentityDTO dto = new AgentIdentityDTO();
        dto.setOwnerUserId(0L);
        dto.setPurpose("  用于官网客服  ");
        dto.setPermissionScope(" util.httpRequest , base.getUser,util.httpRequest ");

        AgentIdentityVO vo = service.updateIdentity(1L, dto);

        assertThat(vo.getOwnerUserId()).isNull();
        assertThat(vo.getPurpose()).isEqualTo("用于官网客服");
        assertThat(vo.getPermissionScope()).isEqualTo("util.httpRequest,base.getUser");
        ArgumentCaptor<AgentDO> captor = ArgumentCaptor.forClass(AgentDO.class);
        verify(agentMapper).updateById(captor.capture());
        assertThat(captor.getValue().getOwnerUserId()).isNull();
        assertThat(captor.getValue().getPermissionScope()).isEqualTo("util.httpRequest,base.getUser");
        verify(agentExecutionEngine).evictCache(1L);
        verify(agentCredentialMapper, never()).revokeAllByAgent(anyLong(), anyLong(), any());
    }

    @Test
    void blankPermissionScopeClearsTheRestriction() {
        Agent agent = agent();
        agent.setPermissionScope("util.httpRequest");
        when(agentService.getAgentById(1L)).thenReturn(agent);
        when(agentCredentialMapper.countActive(1L, 10L)).thenReturn(0L);
        AgentIdentityDTO dto = new AgentIdentityDTO();
        dto.setPermissionScope("   ");

        AgentIdentityVO vo = service.updateIdentity(1L, dto);

        assertThat(vo.getPermissionScope()).isNull();
        verify(agentExecutionEngine).evictCache(1L);
    }

    @Test
    void suspendingAnAgentRevokesAllCredentials() {
        Agent agent = agent();
        when(agentService.getAgentById(1L)).thenReturn(agent);
        when(agentCredentialMapper.countActive(1L, 10L)).thenReturn(0L);
        when(agentCredentialMapper.revokeAllByAgent(1L, 10L, 7L)).thenReturn(3);
        AgentIdentityDTO dto = new AgentIdentityDTO();
        dto.setLifecycleStatus("SUSPENDED");
        dto.setLifecycleReason("违规调用外部接口");

        AgentIdentityVO vo = service.updateIdentity(1L, dto);

        assertThat(vo.getLifecycleStatus()).isEqualTo("SUSPENDED");
        assertThat(vo.getLifecycleReason()).isEqualTo("违规调用外部接口");
        verify(agentCredentialMapper).revokeAllByAgent(1L, 10L, 7L);
        verify(agentExecutionEngine).evictCache(1L);
    }

    @Test
    void retiringAnAgentRevokesAllCredentials() {
        Agent agent = agent();
        when(agentService.getAgentById(1L)).thenReturn(agent);
        when(agentCredentialMapper.countActive(1L, 10L)).thenReturn(0L);
        when(agentCredentialMapper.revokeAllByAgent(1L, 10L, 7L)).thenReturn(1);
        AgentIdentityDTO dto = new AgentIdentityDTO();
        dto.setLifecycleStatus("RETIRED");

        AgentIdentityVO vo = service.updateIdentity(1L, dto);

        assertThat(vo.getLifecycleStatus()).isEqualTo("RETIRED");
        verify(agentCredentialMapper).revokeAllByAgent(1L, 10L, 7L);
    }

    @Test
    void illegalLifecycleTransitionIsRejectedBeforePersisting() {
        Agent agent = agent();
        agent.setLifecycleStatus("RETIRED");
        when(agentService.getAgentById(1L)).thenReturn(agent);
        AgentIdentityDTO dto = new AgentIdentityDTO();
        dto.setLifecycleStatus("ACTIVE");

        assertThatThrownBy(() -> service.updateIdentity(1L, dto))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getErrorCode())
                .isEqualTo(ErrorCode.AGENT_LIFECYCLE_TRANSITION_INVALID);
        verify(agentMapper, never()).updateById(any(AgentDO.class));
        verify(agentCredentialMapper, never()).revokeAllByAgent(anyLong(), anyLong(), any());
    }

    @Test
    void activatingADraftSetsRegisteredAt() {
        Agent agent = agent();
        agent.setLifecycleStatus("DRAFT");
        agent.setRegisteredAt(null);
        when(agentService.getAgentById(1L)).thenReturn(agent);
        when(agentCredentialMapper.countActive(1L, 10L)).thenReturn(0L);
        AgentIdentityDTO dto = new AgentIdentityDTO();
        dto.setLifecycleStatus("ACTIVE");

        AgentIdentityVO vo = service.updateIdentity(1L, dto);

        assertThat(vo.getLifecycleStatus()).isEqualTo("ACTIVE");
        assertThat(vo.getRegisteredAt()).isNotNull();
        verify(agentCredentialMapper, never()).revokeAllByAgent(anyLong(), anyLong(), any());
    }
}
