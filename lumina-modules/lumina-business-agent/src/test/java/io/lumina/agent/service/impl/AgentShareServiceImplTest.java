package io.lumina.agent.service.impl;

import io.lumina.agent.api.dto.CreateAgentShareDTO;
import io.lumina.agent.api.dto.UpdateAgentShareDTO;
import io.lumina.agent.api.vo.AgentShareVO;
import io.lumina.agent.domain.model.Agent;
import io.lumina.agent.infrastructure.entity.AgentShareDO;
import io.lumina.agent.infrastructure.mapper.AgentShareMapper;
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
 * AgentShareServiceImpl 单元测试
 *
 * @author Lumina Team
 * @since 3.15.0
 */
@ExtendWith(MockitoExtension.class)
class AgentShareServiceImplTest {

    @Mock
    private AgentShareMapper agentShareMapper;

    @Mock
    private AgentService agentService;

    private AgentShareServiceImpl service;

    @BeforeEach
    void setUp() {
        service = new AgentShareServiceImpl(agentShareMapper, agentService);
        BaseContext.setCurrent(new LoginContext(1L, 7L, "admin", new String[]{"TENANT_ADMIN"},
                new String[]{"agent:update"}));
    }

    @AfterEach
    void tearDown() {
        BaseContext.clear();
    }

    private Agent agent() {
        Agent agent = new Agent();
        agent.setAgentId(10L);
        agent.setAgentName("客服助手");
        agent.setTenantId(1L);
        agent.setStatus(1);
        return agent;
    }

    @Test
    void createShareDefaultsToAgentNameAndGeneratesUrlSafeToken() {
        when(agentService.getAgentById(10L)).thenReturn(agent());
        when(agentShareMapper.insert(any(AgentShareDO.class))).thenAnswer(invocation -> {
            AgentShareDO share = invocation.getArgument(0);
            share.setId(99L);
            return 1;
        });

        AgentShareVO vo = service.createShare(10L, new CreateAgentShareDTO());

        ArgumentCaptor<AgentShareDO> captor = ArgumentCaptor.forClass(AgentShareDO.class);
        verify(agentShareMapper).insert(captor.capture());
        AgentShareDO saved = captor.getValue();
        assertThat(saved.getName()).isEqualTo("客服助手");
        assertThat(saved.getWelcomeMessage()).isEmpty();
        assertThat(saved.getEnabled()).isEqualTo(1);
        assertThat(saved.getTenantId()).isEqualTo(1L);
        assertThat(saved.getCreatedBy()).isEqualTo(7L);
        assertThat(saved.getAgentId()).isEqualTo(10L);
        assertThat(saved.getShareToken()).matches("[A-Za-z0-9_-]{43}");
        assertThat(vo.getShareToken()).isEqualTo(saved.getShareToken());
        assertThat(vo.getSharePath()).isEqualTo("/share/" + saved.getShareToken());
        assertThat(vo.getEmbedPath()).isEqualTo("/embed/" + saved.getShareToken());
        assertThat(vo.getEnabled()).isTrue();
        assertThat(vo.getExpired()).isFalse();
    }

    @Test
    void createShareHonoursCustomFields() {
        when(agentService.getAgentById(10L)).thenReturn(agent());
        when(agentShareMapper.insert(any(AgentShareDO.class))).thenAnswer(invocation -> {
            ((AgentShareDO) invocation.getArgument(0)).setId(1L);
            return 1;
        });
        CreateAgentShareDTO dto = new CreateAgentShareDTO();
        dto.setName(" 官网客服 ");
        dto.setWelcomeMessage(" 你好，请问有什么可以帮您？ ");
        dto.setEnabled(false);
        dto.setExpiresAt(LocalDateTime.now().plusDays(7));

        AgentShareVO vo = service.createShare(10L, dto);

        assertThat(vo.getName()).isEqualTo("官网客服");
        assertThat(vo.getWelcomeMessage()).isEqualTo("你好，请问有什么可以帮您？");
        assertThat(vo.getEnabled()).isFalse();
        assertThat(vo.getExpired()).isFalse();
    }

    @Test
    void createShareRejectsPastExpiresAt() {
        when(agentService.getAgentById(10L)).thenReturn(agent());
        CreateAgentShareDTO dto = new CreateAgentShareDTO();
        dto.setExpiresAt(LocalDateTime.now().minusMinutes(1));

        assertThatThrownBy(() -> service.createShare(10L, dto))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getErrorCode())
                .isEqualTo(ErrorCode.BAD_REQUEST);
        verify(agentShareMapper, never()).insert(any(AgentShareDO.class));
    }

    @Test
    void listSharesMapsExpiredFlagAndPaths() {
        when(agentService.getAgentById(10L)).thenReturn(agent());
        AgentShareDO active = share(1L, "tok-active", LocalDateTime.now().plusDays(1));
        AgentShareDO expired = share(2L, "tok-expired", LocalDateTime.now().minusDays(1));
        when(agentShareMapper.selectList(any())).thenReturn(List.of(active, expired));

        List<AgentShareVO> list = service.listShares(10L);

        assertThat(list).hasSize(2);
        assertThat(list.get(0).getExpired()).isFalse();
        assertThat(list.get(0).getSharePath()).isEqualTo("/share/tok-active");
        assertThat(list.get(1).getExpired()).isTrue();
    }

    @Test
    void updateShareTogglesEnabledAndFields() {
        AgentShareDO existing = share(5L, "tok-1", null);
        when(agentShareMapper.selectOne(any())).thenReturn(existing);
        UpdateAgentShareDTO dto = new UpdateAgentShareDTO();
        dto.setName("新名称");
        dto.setWelcomeMessage("新欢迎语");
        dto.setEnabled(false);

        AgentShareVO vo = service.updateShare(10L, 5L, dto);

        assertThat(vo.getName()).isEqualTo("新名称");
        assertThat(vo.getWelcomeMessage()).isEqualTo("新欢迎语");
        assertThat(vo.getEnabled()).isFalse();
        verify(agentShareMapper).updateById(existing);
        assertThat(existing.getEnabled()).isEqualTo(0);
    }

    @Test
    void updateShareClearsExpiresAtExplicitly() {
        AgentShareDO existing = share(5L, "tok-1", LocalDateTime.now().plusDays(1));
        when(agentShareMapper.selectOne(any())).thenReturn(existing);
        UpdateAgentShareDTO dto = new UpdateAgentShareDTO();
        dto.setClearExpiresAt(true);

        AgentShareVO vo = service.updateShare(10L, 5L, dto);

        assertThat(vo.getExpiresAt()).isNull();
        assertThat(vo.getExpired()).isFalse();
        verify(agentShareMapper).updateById(existing);
        assertThat(existing.getExpiresAt()).isNull();
    }

    @Test
    void updateShareRejectsBlankName() {
        when(agentShareMapper.selectOne(any())).thenReturn(share(5L, "tok-1", null));
        UpdateAgentShareDTO dto = new UpdateAgentShareDTO();
        dto.setName("   ");

        assertThatThrownBy(() -> service.updateShare(10L, 5L, dto))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getErrorCode())
                .isEqualTo(ErrorCode.BAD_REQUEST);
    }

    @Test
    void unknownShareIsReportedAsNotFound() {
        when(agentShareMapper.selectOne(any())).thenReturn(null);

        assertThatThrownBy(() -> service.deleteShare(10L, 404L))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getErrorCode())
                .isEqualTo(ErrorCode.AGENT_SHARE_NOT_FOUND);
    }

    @Test
    void deleteShareLogicDeletesOwnedShare() {
        AgentShareDO existing = share(5L, "tok-1", null);
        when(agentShareMapper.selectOne(any())).thenReturn(existing);

        service.deleteShare(10L, 5L);

        verify(agentShareMapper).deleteById(5L);
    }

    @Test
    void rotateTokenReplacesToken() {
        AgentShareDO existing = share(5L, "tok-old", null);
        when(agentShareMapper.selectOne(any())).thenReturn(existing);

        AgentShareVO vo = service.rotateToken(10L, 5L);

        assertThat(vo.getShareToken()).isNotEqualTo("tok-old").matches("[A-Za-z0-9_-]{43}");
        verify(agentShareMapper).updateById(existing);
    }

    private AgentShareDO share(Long id, String token, LocalDateTime expiresAt) {
        AgentShareDO share = new AgentShareDO();
        share.setId(id);
        share.setAgentId(10L);
        share.setTenantId(1L);
        share.setShareToken(token);
        share.setName("分享");
        share.setWelcomeMessage("");
        share.setEnabled(1);
        share.setExpiresAt(expiresAt);
        share.setCreatedBy(7L);
        return share;
    }
}
