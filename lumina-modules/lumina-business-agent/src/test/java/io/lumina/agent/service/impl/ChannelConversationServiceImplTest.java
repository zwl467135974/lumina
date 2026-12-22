package io.lumina.agent.service.impl;

import io.lumina.agent.channel.InboundMessage;
import io.lumina.agent.infrastructure.entity.ChannelConversationDO;
import io.lumina.agent.infrastructure.entity.ConversationDO;
import io.lumina.agent.infrastructure.entity.InboundChannelDO;
import io.lumina.agent.infrastructure.mapper.ChannelConversationMapper;
import io.lumina.agent.service.ChannelConversationService;
import io.lumina.agent.service.ConversationService;
import io.lumina.common.core.ErrorCode;
import io.lumina.common.exception.BusinessException;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.dao.DuplicateKeyException;

import java.time.Instant;
import java.time.LocalDateTime;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * ChannelConversationServiceImpl 单元测试
 *
 * <p>固定住"一轮对话"的判定：映射存在、未超时、当前身份可访问才续用；否则删掉映射新开一轮；
 * 并发首轮撞唯一键时以已落库的映射为准。
 *
 * @author Lumina Team
 * @since 3.15.0
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class ChannelConversationServiceImplTest {

    @Mock
    private ChannelConversationMapper conversationMapper;

    @Mock
    private ConversationService conversationService;

    private ChannelConversationServiceImpl service;

    private InboundChannelDO channel;

    private InboundMessage message;

    @BeforeAll
    static void initTableInfo() {
        // 纯单测环境无 MyBatis 上下文：LambdaUpdateWrapper.set() 会立即解析列名，需要 TableInfo
        com.baomidou.mybatisplus.core.MybatisConfiguration configuration = new com.baomidou.mybatisplus.core.MybatisConfiguration();
        com.baomidou.mybatisplus.core.metadata.TableInfoHelper.initTableInfo(
                new org.apache.ibatis.builder.MapperBuilderAssistant(configuration, ""), ChannelConversationDO.class);
    }

    @BeforeEach
    void setUp() {
        service = new ChannelConversationServiceImpl(conversationMapper, conversationService);
        channel = new InboundChannelDO();
        channel.setId(5L);
        channel.setTenantId(3L);
        channel.setAgentId(100L);
        channel.setSessionTimeoutMinutes(30);
        message = new InboundMessage("m1", "staff-1", "", "cid-1", false, "今天天气怎么样", Instant.now(), "hook");
    }

    @Test
    void anUnexpiredAccessibleMappingIsReused() {
        ChannelConversationDO mapping = mapping("conv-1", LocalDateTime.now());
        when(conversationMapper.selectMapping(3L, 5L, "cid-1", "staff-1")).thenReturn(mapping);

        ChannelConversationService.Round round = service.resolve(channel, message);

        assertThat(round.conversationUuid()).isEqualTo("conv-1");
        assertThat(round.fresh()).isFalse();
        verify(conversationService, never()).createConversation(any(), anyString());
        verify(conversationMapper, never()).insert(any(ChannelConversationDO.class));
    }

    @Test
    void anExpiredMappingStartsANewRound() {
        ChannelConversationDO mapping = mapping("conv-1", LocalDateTime.now().minusMinutes(31));
        when(conversationMapper.selectMapping(3L, 5L, "cid-1", "staff-1")).thenReturn(mapping);
        when(conversationService.createConversation(anyLong(), anyString())).thenReturn(conversation("conv-2"));

        ChannelConversationService.Round round = service.resolve(channel, message);

        assertThat(round.conversationUuid()).isEqualTo("conv-2");
        assertThat(round.fresh()).isTrue();
        verify(conversationMapper).deleteById(11L);
    }

    @Test
    void aMappingTheCurrentIdentityCannotAccessStartsANewRound() {
        // 绑定 / 解绑 / 管理员代理解绑后旧会话属主变了：getByUuid 抛 FORBIDDEN
        ChannelConversationDO mapping = mapping("conv-1", LocalDateTime.now());
        when(conversationMapper.selectMapping(3L, 5L, "cid-1", "staff-1")).thenReturn(mapping);
        when(conversationService.getByUuid("conv-1")).thenThrow(new BusinessException(ErrorCode.FORBIDDEN));
        when(conversationService.createConversation(anyLong(), anyString())).thenReturn(conversation("conv-2"));

        ChannelConversationService.Round round = service.resolve(channel, message);

        assertThat(round.conversationUuid()).isEqualTo("conv-2");
        verify(conversationMapper).deleteById(11L);
    }

    @Test
    void aNewRoundCreatesTheConversationUnderTheCurrentIdentityAndStoresTheMapping() {
        when(conversationService.createConversation(anyLong(), anyString())).thenReturn(conversation("conv-new"));

        ChannelConversationService.Round round = service.resolve(channel, message);

        assertThat(round.fresh()).isTrue();
        verify(conversationService).createConversation(100L, "今天天气怎么样");
        ArgumentCaptor<ChannelConversationDO> stored = ArgumentCaptor.forClass(ChannelConversationDO.class);
        verify(conversationMapper).insert(stored.capture());
        assertThat(stored.getValue().getTenantId()).isEqualTo(3L);
        assertThat(stored.getValue().getChannelId()).isEqualTo(5L);
        assertThat(stored.getValue().getPlatformChatId()).isEqualTo("cid-1");
        assertThat(stored.getValue().getPlatformUserId()).isEqualTo("staff-1");
        assertThat(stored.getValue().getConversationUuid()).isEqualTo("conv-new");
        assertThat(stored.getValue().getMessageCount()).isZero();
        assertThat(stored.getValue().getLastActiveAt()).isNotNull();
    }

    @Test
    void longMessagesAreAbbreviatedForTheTitle() {
        when(conversationService.createConversation(anyLong(), anyString())).thenReturn(conversation("conv-new"));
        InboundMessage longMessage = new InboundMessage("m1", "staff-1", "", "cid-1", false, "很".repeat(80), Instant.now(), "h");

        service.resolve(channel, longMessage);

        verify(conversationService).createConversation(100L, "很".repeat(30));
    }

    @Test
    void aConcurrentFirstMessageFallsBackToTheMappingThatWon() {
        when(conversationMapper.selectMapping(3L, 5L, "cid-1", "staff-1"))
                .thenReturn(null)
                .thenReturn(mapping("conv-winner", LocalDateTime.now()));
        when(conversationService.createConversation(anyLong(), anyString())).thenReturn(conversation("conv-loser"));
        doThrow(new DuplicateKeyException("dup")).when(conversationMapper).insert(any(ChannelConversationDO.class));

        ChannelConversationService.Round round = service.resolve(channel, message);

        assertThat(round.conversationUuid()).isEqualTo("conv-winner");
        assertThat(round.fresh()).isFalse();
    }

    @Test
    void aDuplicateKeyWithoutAWinningRowSurfacesTheError() {
        when(conversationService.createConversation(anyLong(), anyString())).thenReturn(conversation("conv-loser"));
        doThrow(new DuplicateKeyException("dup")).when(conversationMapper).insert(any(ChannelConversationDO.class));

        assertThatThrownBy(() -> service.resolve(channel, message)).isInstanceOf(DuplicateKeyException.class);
    }

    @Test
    void markActiveResetAndDropAllHitTheMappingTable() {
        service.markActive("conv-1");
        verify(conversationMapper).update(eq(null), any());

        when(conversationMapper.selectMapping(3L, 5L, "cid-1", "staff-1")).thenReturn(mapping("conv-1", LocalDateTime.now()));
        service.reset(channel, message);
        verify(conversationMapper).deleteById(11L);

        service.dropAll(channel, "staff-1");
        verify(conversationMapper).delete(any());
    }

    private static ChannelConversationDO mapping(String uuid, LocalDateTime lastActive) {
        ChannelConversationDO mapping = new ChannelConversationDO();
        mapping.setId(11L);
        mapping.setConversationUuid(uuid);
        mapping.setLastActiveAt(lastActive);
        mapping.setCreateTime(lastActive);
        return mapping;
    }

    private static ConversationDO conversation(String uuid) {
        ConversationDO conversation = new ConversationDO();
        conversation.setConversationUuid(uuid);
        return conversation;
    }
}
