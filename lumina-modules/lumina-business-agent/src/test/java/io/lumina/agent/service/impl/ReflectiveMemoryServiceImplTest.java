package io.lumina.agent.service.impl;

import com.baomidou.mybatisplus.core.conditions.Wrapper;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import io.lumina.agent.config.LuminaAgentProperties;
import io.lumina.agent.infrastructure.entity.LongTermMemoryDO;
import io.lumina.agent.infrastructure.mapper.LongTermMemoryMapper;
import io.lumina.agent.service.support.InternalLlmClient;
import io.lumina.common.core.BaseContext;
import io.lumina.common.core.LoginContext;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * ReflectiveMemoryServiceImpl 单元测试
 *
 * <p>固定住：事实提取走 InternalLlmClient（带属主与会话归因）、去重、按 (user_id, agent_id) 归属落库，
 * 以及读取查询永远带 user_id 条件（记忆只注入本人，不存在跨用户读取面）。
 *
 * @author Lumina Team
 * @since 3.3.1
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class ReflectiveMemoryServiceImplTest {

    @Mock
    private LongTermMemoryMapper memoryMapper;

    @Mock
    private InternalLlmClient llmClient;

    private LuminaAgentProperties agentProperties;

    private ReflectiveMemoryServiceImpl service;

    @BeforeAll
    static void initTableInfo() {
        // 读取测试要检查 LambdaQueryWrapper 的 SQL 片段，需要 LongTermMemoryDO 的 TableInfo
        com.baomidou.mybatisplus.core.MybatisConfiguration configuration = new com.baomidou.mybatisplus.core.MybatisConfiguration();
        com.baomidou.mybatisplus.core.metadata.TableInfoHelper.initTableInfo(
                new org.apache.ibatis.builder.MapperBuilderAssistant(configuration, ""), LongTermMemoryDO.class);
    }

    @BeforeEach
    void setUp() {
        agentProperties = new LuminaAgentProperties();
        agentProperties.getMemory().getReflective().setEnabled(true);
        agentProperties.getLlm().setApiKey("test-key");
        service = new ReflectiveMemoryServiceImpl(memoryMapper, llmClient, agentProperties);
    }

    @AfterEach
    void tearDown() {
        BaseContext.clear();
    }

    @Test
    void disabledServiceDoesNothing() {
        agentProperties.getMemory().getReflective().setEnabled(false);

        service.extractAndSave(1L, 1L, "conv-1", "hello", "hi");

        verifyNoInteractions(memoryMapper, llmClient);
    }

    @Test
    void nullUserIdDoesNothing() {
        service.extractAndSave(null, 1L, "conv-1", "hello", "hi");

        verifyNoInteractions(memoryMapper, llmClient);
    }

    @Test
    void getLongTermMemoriesReturnsEmptyForNullUserId() {
        List<String> result = service.getLongTermMemories(null, 1L);

        assertThat(result).isEmpty();
        verifyNoInteractions(memoryMapper);
    }

    @Test
    void getLongTermMemoriesReturnsContents() {
        LongTermMemoryDO m1 = new LongTermMemoryDO();
        m1.setContent("用户是 Java 开发者");
        LongTermMemoryDO m2 = new LongTermMemoryDO();
        m2.setContent("偏好简洁回答");
        when(memoryMapper.selectList(any())).thenReturn(List.of(m1, m2));

        List<String> result = service.getLongTermMemories(1L, 10L);

        assertThat(result).hasSize(2);
        assertThat(result.get(0)).isEqualTo("用户是 Java 开发者");
    }

    @Test
    @SuppressWarnings("unchecked")
    void memoryReadIsAlwaysScopedToTheCurrentUserAndAgent() {
        when(memoryMapper.selectList(any())).thenReturn(List.of());

        service.getLongTermMemories(1L, 10L);

        ArgumentCaptor<Wrapper<LongTermMemoryDO>> captor = ArgumentCaptor.forClass(Wrapper.class);
        verify(memoryMapper).selectList(captor.capture());
        LambdaQueryWrapper<LongTermMemoryDO> wrapper = (LambdaQueryWrapper<LongTermMemoryDO>) captor.getValue();
        String sql = wrapper.getSqlSegment();
        assertThat(sql).contains("user_id").contains("agent_id");
        assertThat(wrapper.getParamNameValuePairs().values()).contains(1L, 10L);
    }

    @Test
    void extractAndSaveSendsOwnerScopedRequestAndStoresFactsUnderTheCurrentTenant() {
        BaseContext.setCurrent(new LoginContext(7L, 5L, "alice", new String[]{"TENANT_USER"}, new String[0]));
        when(llmClient.complete(any()))
                .thenReturn(new InternalLlmClient.Result("{\"facts\":[\"用户是 Java 开发者\",\"偏好简洁回答\"]}", 30, 10, 40, 20));
        when(memoryMapper.selectList(any())).thenReturn(List.of());

        service.extractAndSave(5L, 10L, "conv-1", "我用 Java 开发，喜欢简洁", "好的，记住了");

        ArgumentCaptor<InternalLlmClient.Request> request = ArgumentCaptor.forClass(InternalLlmClient.Request.class);
        verify(llmClient).complete(request.capture());
        assertThat(request.getValue().purpose()).isEqualTo("reflective-memory");
        assertThat(request.getValue().agentId()).isEqualTo(10L);
        assertThat(request.getValue().conversationUuid()).isEqualTo("conv-1");
        assertThat(request.getValue().systemPrompt()).contains("JSON");
        assertThat(request.getValue().messages()).hasSize(1);
        assertThat(request.getValue().messages().get(0).getTextContent()).contains("我用 Java 开发");

        ArgumentCaptor<LongTermMemoryDO> saved = ArgumentCaptor.forClass(LongTermMemoryDO.class);
        verify(memoryMapper, org.mockito.Mockito.times(2)).insert(saved.capture());
        LongTermMemoryDO first = saved.getAllValues().get(0);
        assertThat(first.getUserId()).isEqualTo(5L);
        assertThat(first.getAgentId()).isEqualTo(10L);
        assertThat(first.getConversationId()).isEqualTo("conv-1");
        assertThat(first.getTenantId()).isEqualTo(7L);
        assertThat(first.getMemoryType()).isEqualTo("fact");
        assertThat(first.getContent()).isEqualTo("用户是 Java 开发者");
        assertThat(saved.getAllValues().get(1).getContent()).isEqualTo("偏好简洁回答");
    }

    @Test
    void factsAlreadyKnownAreNotInsertedTwice() {
        when(llmClient.complete(any()))
                .thenReturn(new InternalLlmClient.Result("{\"facts\":[\"已有的记忆\",\"新事实\"]}", 10, 5, 15, 5));
        LongTermMemoryDO existing = new LongTermMemoryDO();
        existing.setContent("已有的记忆");
        when(memoryMapper.selectList(any())).thenReturn(List.of(existing));

        service.extractAndSave(1L, 1L, "conv-1", "用户消息", "助手回复");

        ArgumentCaptor<LongTermMemoryDO> saved = ArgumentCaptor.forClass(LongTermMemoryDO.class);
        verify(memoryMapper, org.mockito.Mockito.times(1)).insert(saved.capture());
        assertThat(saved.getValue().getContent()).isEqualTo("新事实");
    }

    @Test
    void extractAndSaveDoesNotCrashOnLlmFailure() {
        when(llmClient.complete(any())).thenThrow(new IllegalStateException("LLM unavailable"));

        assertThatCode(() -> service.extractAndSave(1L, 1L, "conv-1", "用户消息", "助手回复"))
                .doesNotThrowAnyException();

        verify(memoryMapper, never()).insert(any(LongTermMemoryDO.class));
    }

    @Test
    void unparseableLlmOutputStoresNothing() {
        when(llmClient.complete(any())).thenReturn(new InternalLlmClient.Result("不是 JSON", 1, 1, 2, 1));

        service.extractAndSave(1L, 1L, "conv-1", "用户消息", "助手回复");

        verify(memoryMapper, never()).insert(any(LongTermMemoryDO.class));
    }
}
