package io.lumina.agent.service.impl;

import io.lumina.agent.api.dto.CreateAgentCredentialDTO;
import io.lumina.agent.api.vo.AgentCredentialVO;
import io.lumina.agent.domain.model.Agent;
import io.lumina.agent.infrastructure.entity.AgentCredentialDO;
import io.lumina.agent.infrastructure.mapper.AgentCredentialMapper;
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
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * AgentCredentialServiceImpl 单元测试（D5）
 *
 * @author Lumina Team
 * @since 3.15.0
 */
@ExtendWith(MockitoExtension.class)
class AgentCredentialServiceImplTest {

    @Mock
    private AgentService agentService;

    @Mock
    private AgentCredentialMapper agentCredentialMapper;

    private AgentCredentialServiceImpl service;

    @BeforeEach
    void setUp() {
        service = new AgentCredentialServiceImpl(agentService, agentCredentialMapper);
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
        agent.setTenantId(10L);
        agent.setStatus(1);
        agent.setLifecycleStatus("ACTIVE");
        return agent;
    }

    @Test
    void issueCredentialGeneratesShortLivedHashedToken() {
        when(agentService.getAgentById(1L)).thenReturn(agent());
        when(agentCredentialMapper.insert(any(AgentCredentialDO.class))).thenAnswer(invocation -> {
            AgentCredentialDO saved = invocation.getArgument(0);
            saved.setId(100L);
            return 1;
        });
        CreateAgentCredentialDTO dto = new CreateAgentCredentialDTO();
        dto.setName(" 官网调用 ");
        LocalDateTime before = LocalDateTime.now();

        AgentCredentialVO vo = service.issueCredential(1L, dto);

        ArgumentCaptor<AgentCredentialDO> captor = ArgumentCaptor.forClass(AgentCredentialDO.class);
        verify(agentCredentialMapper).insert(captor.capture());
        AgentCredentialDO saved = captor.getValue();
        assertThat(saved.getCredentialId()).isNotBlank();
        assertThat(saved.getAgentId()).isEqualTo(1L);
        assertThat(saved.getTenantId()).isEqualTo(10L);
        assertThat(saved.getName()).isEqualTo("官网调用");
        assertThat(saved.getScopes()).isEqualTo("agent:execute");
        assertThat(saved.getRevoked()).isEqualTo(0);
        assertThat(saved.getIssuedBy()).isEqualTo(7L);
        assertThat(saved.getExpiresAt()).isAfter(before.plusSeconds(3500)).isBefore(before.plusSeconds(3700));

        assertThat(vo.getToken()).startsWith("sk-agent-");
        assertThat(vo.getToken()).hasSize("sk-agent-".length() + 32);
        assertThat(saved.getTokenHash()).isEqualTo(AgentCredentialServiceImpl.sha256Hex(vo.getToken()));
        assertThat(saved.getTokenHash()).hasSize(64).isNotEqualTo(vo.getToken());
        assertThat(saved.getTokenPrefix()).isEqualTo(vo.getToken().substring(0, 16));
        assertThat(vo.getExpired()).isFalse();
        assertThat(vo.getRevoked()).isFalse();
    }

    @Test
    void ttlMustBeWithinOneMinuteAnd24Hours() {
        when(agentService.getAgentById(1L)).thenReturn(agent());
        CreateAgentCredentialDTO tooShort = new CreateAgentCredentialDTO();
        tooShort.setTtlSeconds(30);
        CreateAgentCredentialDTO tooLong = new CreateAgentCredentialDTO();
        tooLong.setTtlSeconds(86401);

        assertThatThrownBy(() -> service.issueCredential(1L, tooShort))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getErrorCode())
                .isEqualTo(ErrorCode.BAD_REQUEST);
        assertThatThrownBy(() -> service.issueCredential(1L, tooLong))
                .extracting(e -> ((BusinessException) e).getErrorCode())
                .isEqualTo(ErrorCode.BAD_REQUEST);
        verify(agentCredentialMapper, never()).insert(any(AgentCredentialDO.class));
    }

    @Test
    void unsupportedScopeIsRejected() {
        when(agentService.getAgentById(1L)).thenReturn(agent());
        CreateAgentCredentialDTO dto = new CreateAgentCredentialDTO();
        dto.setScopes("agent:execute,agent:list");

        assertThatThrownBy(() -> service.issueCredential(1L, dto))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getErrorCode())
                .isEqualTo(ErrorCode.AGENT_CREDENTIAL_INVALID_SCOPE);
    }

    @Test
    void suspendedAgentCannotIssueCredentials() {
        Agent agent = agent();
        agent.setLifecycleStatus("SUSPENDED");
        when(agentService.getAgentById(1L)).thenReturn(agent);

        assertThatThrownBy(() -> service.issueCredential(1L, new CreateAgentCredentialDTO()))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getErrorCode())
                .isEqualTo(ErrorCode.AGENT_SUSPENDED);
        verify(agentCredentialMapper, never()).insert(any(AgentCredentialDO.class));
    }

    @Test
    void listCredentialsMapsFlagsWithoutLeakingToken() {
        when(agentService.getAgentById(1L)).thenReturn(agent());
        AgentCredentialDO active = credential("c-1", 0, LocalDateTime.now().plusHours(1));
        AgentCredentialDO revoked = credential("c-2", 1, LocalDateTime.now().plusHours(1));
        AgentCredentialDO expired = credential("c-3", 0, LocalDateTime.now().minusMinutes(1));
        when(agentCredentialMapper.selectByAgent(1L, 10L)).thenReturn(List.of(active, revoked, expired));

        List<AgentCredentialVO> list = service.listCredentials(1L);

        assertThat(list).hasSize(3);
        assertThat(list.get(0).getToken()).isNull();
        assertThat(list.get(0).getRevoked()).isFalse();
        assertThat(list.get(0).getExpired()).isFalse();
        assertThat(list.get(1).getRevoked()).isTrue();
        assertThat(list.get(2).getExpired()).isTrue();
    }

    @Test
    void revokeCredentialIsIdempotentAndNotFoundIsReported() {
        when(agentService.getAgentById(1L)).thenReturn(agent());
        when(agentCredentialMapper.selectByCredentialId("missing", 1L, 10L)).thenReturn(null);
        assertThatThrownBy(() -> service.revokeCredential(1L, "missing"))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getErrorCode())
                .isEqualTo(ErrorCode.AGENT_CREDENTIAL_NOT_FOUND);

        when(agentCredentialMapper.selectByCredentialId("c-1", 1L, 10L))
                .thenReturn(credential("c-1", 0, LocalDateTime.now().plusHours(1)));
        service.revokeCredential(1L, "c-1");
        verify(agentCredentialMapper).revokeOne("c-1", 1L, 10L, 7L);

        when(agentCredentialMapper.selectByCredentialId("c-2", 1L, 10L))
                .thenReturn(credential("c-2", 1, LocalDateTime.now().plusHours(1)));
        service.revokeCredential(1L, "c-2");
        verify(agentCredentialMapper, never()).revokeOne("c-2", 1L, 10L, 7L);
    }

    @Test
    void scopesAreNormalized() {
        assertThat(AgentCredentialServiceImpl.normalizeScopes(null)).isEqualTo("agent:execute");
        assertThat(AgentCredentialServiceImpl.normalizeScopes(" agent:execute , agent:execute ")).isEqualTo("agent:execute");
        assertThat(AgentCredentialServiceImpl.randomBase62(32)).matches("[0-9A-Za-z]{32}");
    }

    private AgentCredentialDO credential(String credentialId, int revoked, LocalDateTime expiresAt) {
        AgentCredentialDO credential = new AgentCredentialDO();
        credential.setCredentialId(credentialId);
        credential.setAgentId(1L);
        credential.setTenantId(10L);
        credential.setName("凭据");
        credential.setTokenPrefix("sk-agent-abcdefg");
        credential.setScopes("agent:execute");
        credential.setExpiresAt(expiresAt);
        credential.setRevoked(revoked);
        return credential;
    }
}
