package io.lumina.agent.service.impl;

import com.baomidou.mybatisplus.core.conditions.Wrapper;
import io.lumina.agent.infrastructure.entity.ConversationDO;
import io.lumina.agent.infrastructure.entity.MessageDO;
import io.lumina.agent.infrastructure.mapper.ConversationMapper;
import io.lumina.agent.infrastructure.mapper.MessageMapper;
import io.lumina.agent.manager.MemoryManager;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * DB 冷启记忆加载：排序与还原
 *
 * <p>{@code lumina_message.create_time} 只到秒，回复与紧跟着的下一句常落在同一秒——同一秒内的先后
 * 必须由 {@code message_id} 定，否则还原出来的对话会错位。
 *
 * @author Lumina Team
 * @since 3.15.0
 */
@ExtendWith(MockitoExtension.class)
class DbColdStartMemoryLoaderTest {

    @InjectMocks
    private DbColdStartMemoryLoader loader;

    @Mock
    private ConversationMapper conversationMapper;

    @Mock
    private MessageMapper messageMapper;

    @BeforeAll
    static void initTableInfo() {
        // Wrapper 生成 SQL 片段需要实体的表信息（纯单测里没有 MyBatis 上下文，手动初始化）
        com.baomidou.mybatisplus.core.MybatisConfiguration configuration = new com.baomidou.mybatisplus.core.MybatisConfiguration();
        com.baomidou.mybatisplus.core.metadata.TableInfoHelper.initTableInfo(
                new org.apache.ibatis.builder.MapperBuilderAssistant(configuration, ""), MessageDO.class);
    }

    @Test
    void ordersByTimeThenIdAndReturnsOldestFirst() {
        ConversationDO conv = new ConversationDO();
        conv.setConversationId(9L);
        when(conversationMapper.selectOne(any())).thenReturn(conv);
        // 查询按 DESC 返回（MyBatis 给的是可变列表，加载器会原地反转）；其中 2、3 落在同一秒
        when(messageMapper.selectList(any())).thenReturn(new java.util.ArrayList<>(List.of(
                message(4L, "user", "第二问"),
                message(3L, "assistant", "第一答"),
                message(2L, "user", "第一问"))));

        List<MemoryManager.Memory> memories = loader.loadFromDb("conv-uuid", 50);

        assertThat(memories).extracting(MemoryManager.Memory::role, MemoryManager.Memory::content)
                .containsExactly(
                        org.assertj.core.groups.Tuple.tuple("user", "第一问"),
                        org.assertj.core.groups.Tuple.tuple("assistant", "第一答"),
                        org.assertj.core.groups.Tuple.tuple("user", "第二问"));
        @SuppressWarnings("unchecked")
        ArgumentCaptor<Wrapper<MessageDO>> captor = ArgumentCaptor.forClass(Wrapper.class);
        verify(messageMapper).selectList(captor.capture());
        String sql = captor.getValue().getSqlSegment();
        assertThat(sql).contains("ORDER BY create_time DESC,message_id DESC").contains("LIMIT 50");
    }

    @Test
    void limitIsAtLeastOne() {
        ConversationDO conv = new ConversationDO();
        conv.setConversationId(9L);
        when(conversationMapper.selectOne(any())).thenReturn(conv);
        when(messageMapper.selectList(any())).thenReturn(new java.util.ArrayList<>());

        loader.loadFromDb("conv-uuid", 0);

        @SuppressWarnings("unchecked")
        ArgumentCaptor<Wrapper<MessageDO>> captor = ArgumentCaptor.forClass(Wrapper.class);
        verify(messageMapper).selectList(captor.capture());
        assertThat(captor.getValue().getSqlSegment()).contains("LIMIT 1");
    }

    @Test
    void emptyInputsReturnNothing() {
        assertThat(loader.loadFromDb(null, 10)).isEmpty();
        assertThat(loader.loadFromDb(" ", 10)).isEmpty();
    }

    private static MessageDO message(long id, String role, String content) {
        MessageDO msg = new MessageDO();
        msg.setMessageId(id);
        msg.setRole(role);
        msg.setContent(content);
        return msg;
    }
}
