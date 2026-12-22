package io.lumina.agent.service.impl;

import io.lumina.agent.config.LuminaAgentProperties;
import io.lumina.agent.manager.MemoryManager;
import io.lumina.agent.service.support.InternalLlmClient;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;

import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * ContextSummarizerImpl 单元测试
 *
 * <p>前置检查（区域太小 / 空输入）不触发任何 LLM 调用；真正摘要时走 InternalLlmClient 并带上
 * summaryMaxTokens 与 purpose；调用失败降级为 null（调用方回退确定性修剪）。
 *
 * @author Lumina Team
 * @since 3.11.0
 */
class ContextSummarizerImplTest {

    private static List<MemoryManager.Memory> bigHistory() {
        List<MemoryManager.Memory> list = new ArrayList<>();
        for (int i = 0; i < 20; i++) {
            list.add(new MemoryManager.Memory("user", "第" + i + "轮：" + "这是一段很长的历史消息内容。".repeat(10), (long) i));
        }
        return list;
    }

    @Test
    void summarizeCheckpointSkipsWhenRegionTooSmall() {
        InternalLlmClient client = Mockito.mock(InternalLlmClient.class);
        LuminaAgentProperties props = new LuminaAgentProperties();
        ContextSummarizerImpl impl = new ContextSummarizerImpl(client, props);

        // 区域 token（约 3）<= summaryMaxTokens（默认 500），压缩无收益
        List<MemoryManager.Memory> small = List.of(new MemoryManager.Memory("user", "短消息", 1L));

        assertThat(impl.summarizeCheckpoint(small, "系统提示词", null)).isNull();
        verifyNoInteractions(client);
    }

    @Test
    void summarizeCheckpointReturnsNullOnEmptyInput() {
        InternalLlmClient client = Mockito.mock(InternalLlmClient.class);
        ContextSummarizerImpl impl = new ContextSummarizerImpl(client, new LuminaAgentProperties());

        assertThat(impl.summarizeCheckpoint(List.of(), "sys", null)).isNull();
        assertThat(impl.summarizeCheckpoint(null, "sys", null)).isNull();
        verifyNoInteractions(client);
    }

    @Test
    void legacySummarizeReturnsEmptyOnEmptyInput() {
        InternalLlmClient client = Mockito.mock(InternalLlmClient.class);
        ContextSummarizerImpl impl = new ContextSummarizerImpl(client, new LuminaAgentProperties());

        assertThat(impl.summarize(List.of(), "Agent")).isEmpty();
        verifyNoInteractions(client);
    }

    @Test
    void summarizeCheckpointCallsTheInternalLlmClientAndReturnsItsSummary() {
        InternalLlmClient client = Mockito.mock(InternalLlmClient.class);
        LuminaAgentProperties props = new LuminaAgentProperties();
        props.getMemory().getCompression().setSummaryMaxTokens(200);
        when(client.complete(any())).thenReturn(new InternalLlmClient.Result("## 当前工作\n继续任务", 100, 20, 120, 50));
        ContextSummarizerImpl impl = new ContextSummarizerImpl(client, props);

        String summary = impl.summarizeCheckpoint(bigHistory(), "会话系统提示词", null);

        assertThat(summary).isEqualTo("## 当前工作\n继续任务");
        ArgumentCaptor<InternalLlmClient.Request> request = ArgumentCaptor.forClass(InternalLlmClient.Request.class);
        verify(client).complete(request.capture());
        assertThat(request.getValue().purpose()).isEqualTo("context-summarizer");
        assertThat(request.getValue().systemPrompt()).isEqualTo("会话系统提示词");
        // 摘要输出限长传给模型
        assertThat(request.getValue().llmConfig().getMaxTokens()).isEqualTo(200);
        // 历史消息按原角色重放 + 最后一条是压缩指令
        assertThat(request.getValue().messages()).hasSize(21);
        assertThat(request.getValue().messages().get(0).getRole().name()).isEqualTo("USER");
        assertThat(request.getValue().messages().get(20).getTextContent()).contains("## 主要请求与意图");
        // 预算检查走默认（开启）
        assertThat(request.getValue().checkBudget()).isNull();
    }

    @Test
    void summarizeCheckpointDegradesToNullWhenTheClientFails() {
        InternalLlmClient client = Mockito.mock(InternalLlmClient.class);
        LuminaAgentProperties props = new LuminaAgentProperties();
        props.getMemory().getCompression().setSummaryMaxTokens(200);
        when(client.complete(any())).thenThrow(new IllegalStateException("circuit open"));
        ContextSummarizerImpl impl = new ContextSummarizerImpl(client, props);

        assertThat(impl.summarizeCheckpoint(bigHistory(), "sys", null)).isNull();
    }
}
