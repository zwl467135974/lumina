package io.lumina.base.service.impl;

import io.lumina.base.api.vo.apitoken.ApiTokenUserVO;
import io.lumina.base.infrastructure.entity.AgentCredentialValidationRow;
import io.lumina.base.infrastructure.entity.ApiTokenDO;
import io.lumina.base.infrastructure.entity.UserDO;
import io.lumina.base.infrastructure.mapper.AgentCredentialValidationMapper;
import io.lumina.base.infrastructure.mapper.ApiTokenMapper;
import io.lumina.base.infrastructure.mapper.UserMapper;
import io.lumina.base.service.UserIdentityService;
import io.lumina.framework.cache.RedisCacheManager;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.LocalDateTime;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * ApiTokenServiceImpl Agent 短期凭据校验测试（D5）
 *
 * @author Lumina Team
 * @since 3.15.0
 */
@ExtendWith(MockitoExtension.class)
class ApiTokenServiceImplAgentCredentialTest {

    @Mock
    private ApiTokenMapper apiTokenMapper;

    @Mock
    private UserMapper userMapper;

    @Mock
    private RedisCacheManager redisCacheManager;

    @Mock
    private UserIdentityService userIdentityService;

    @Mock
    private AgentCredentialValidationMapper agentCredentialValidationMapper;

    private ApiTokenServiceImpl service;

    @BeforeEach
    void setUp() {
        service = new ApiTokenServiceImpl(apiTokenMapper, userMapper, redisCacheManager,
                userIdentityService, agentCredentialValidationMapper);
    }

    private AgentCredentialValidationRow row() {
        AgentCredentialValidationRow row = new AgentCredentialValidationRow();
        row.setCredentialId("cred-1");
        row.setAgentId(42L);
        row.setTenantId(3L);
        row.setScopes("agent:execute");
        row.setExpiresAt(LocalDateTime.now().plusHours(1));
        row.setRevoked(0);
        row.setAgentName("客服助手");
        row.setAgentStatus(1);
        row.setLifecycleStatus("ACTIVE");
        row.setAgentTenantId(3L);
        return row;
    }

    private ApiTokenUserVO validateWith(AgentCredentialValidationRow row) {
        when(redisCacheManager.get(anyString())).thenReturn(null);
        when(apiTokenMapper.selectValidByHash(anyString())).thenReturn(null);
        when(agentCredentialValidationMapper.selectByHash(anyString())).thenReturn(row);
        return service.validateToken("sk-agent-abcdefghijklmnopqrstuvwxyz012345");
    }

    @Test
    void validAgentCredentialReturnsIndependentAgentPrincipal() {
        ApiTokenUserVO user = validateWith(row());

        assertThat(user).isNotNull();
        assertThat(user.getAgentId()).isEqualTo(42L);
        assertThat(user.getUserId()).isNull();
        assertThat(user.getUsername()).isEqualTo("客服助手");
        assertThat(user.getTenantId()).isEqualTo(3L);
        assertThat(user.getScopes()).isEqualTo("agent:execute");
        assertThat(user.getRoles()).isEqualTo("AGENT_CLIENT");
    }

    @Test
    void revokedCredentialIsRejectedImmediately() {
        AgentCredentialValidationRow row = row();
        row.setRevoked(1);

        assertThat(validateWith(row)).isNull();
    }

    @Test
    void expiredCredentialIsRejected() {
        AgentCredentialValidationRow row = row();
        row.setExpiresAt(LocalDateTime.now().minusSeconds(1));

        assertThat(validateWith(row)).isNull();
    }

    @Test
    void disabledAgentRejectsItsCredentials() {
        AgentCredentialValidationRow row = row();
        row.setAgentStatus(0);

        assertThat(validateWith(row)).isNull();
    }

    @Test
    void suspendedOrRetiredAgentRejectsItsCredentials() {
        AgentCredentialValidationRow suspended = row();
        suspended.setLifecycleStatus("SUSPENDED");
        assertThat(validateWith(suspended)).isNull();

        org.mockito.Mockito.reset(redisCacheManager, apiTokenMapper, agentCredentialValidationMapper);
        AgentCredentialValidationRow retired = row();
        retired.setLifecycleStatus("RETIRED");
        assertThat(validateWith(retired)).isNull();
    }

    @Test
    void tenantMismatchRejectsCredential() {
        AgentCredentialValidationRow row = row();
        row.setAgentTenantId(99L);

        assertThat(validateWith(row)).isNull();
    }

    @Test
    void agentCredentialPathIsSkippedForUnknownNonAgentTokens() {
        when(redisCacheManager.get(anyString())).thenReturn(null);
        when(apiTokenMapper.selectValidByHash(anyString())).thenReturn(null);
        when(agentCredentialValidationMapper.selectByHash(anyString())).thenReturn(null);

        assertThat(service.validateToken("sk-unknown")).isNull();
        verify(agentCredentialValidationMapper).selectByHash(anyString());
    }

    @Test
    void normalUserTokenStillWinsOverAgentCredentialLookup() {
        when(redisCacheManager.get(anyString())).thenReturn(null);
        ApiTokenDO tokenDO = new ApiTokenDO();
        tokenDO.setId(9L);
        tokenDO.setUserId(5L);
        tokenDO.setTenantId(3L);
        tokenDO.setScopes("agent:execute");
        tokenDO.setStatus(1);
        when(apiTokenMapper.selectValidByHash(anyString())).thenReturn(tokenDO);
        UserDO userDO = new UserDO();
        userDO.setUserId(5L);
        userDO.setUsername("alice");
        userDO.setStatus(1);
        when(userMapper.selectByUserId(5L)).thenReturn(userDO);

        ApiTokenUserVO user = service.validateToken("sk-usertoken");

        assertThat(user).isNotNull();
        assertThat(user.getUserId()).isEqualTo(5L);
        assertThat(user.getAgentId()).isNull();
        verify(agentCredentialValidationMapper, never()).selectByHash(anyString());
    }
}
