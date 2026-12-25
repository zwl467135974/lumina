package io.lumina.agent.engine.impl;

import io.agentscope.core.event.AgentResultEvent;
import io.agentscope.core.event.AgentStartEvent;
import io.agentscope.core.event.TextBlockDeltaEvent;
import io.agentscope.core.event.TextBlockEndEvent;
import io.agentscope.core.event.TextBlockStartEvent;
import io.agentscope.core.event.ThinkingBlockDeltaEvent;
import io.agentscope.core.event.ToolCallStartEvent;
import io.agentscope.core.message.Msg;
import io.agentscope.core.model.ChatUsage;
import io.lumina.agent.config.LuminaAgentProperties;
import io.lumina.agent.config.RagProperties;
import io.lumina.agent.event.AgentEvent;
import io.lumina.agent.event.AgentEventTranslator;
import io.lumina.agent.loader.ConfigLoader;
import io.lumina.agent.loader.PromptLoader;
import io.lumina.agent.manager.EnhancedToolManager;
import io.lumina.agent.manager.MemoryManager;
import io.lumina.agent.model.ChatModelFactory;
import io.lumina.agent.model.ExecuteResult;
import io.lumina.agent.model.StreamChunk;
import io.lumina.agent.monitor.ToolCircuitBreaker;
import io.lumina.agent.monitor.ToolInvocationRecorder;
import io.lumina.agent.resilience.LlmResilienceWrapper;
import io.lumina.common.core.BaseContext;
import io.micrometer.core.instrument.MeterRegistry;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.context.ApplicationContext;

import java.lang.reflect.Method;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * DefaultAgentExecutionEngine 纯逻辑方法单元测试
 *
 * <p>覆盖 private 工具方法的转换与提取逻辑，不依赖 Spring 容器与 AgentScope 运行时。
 * 主执行路径（executeSyncInternal）依赖 createReActAgent 内部创建真实 ReActAgent，
 * 需要完整集成测试环境，不在本类覆盖。
 *
 * @author Lumina Team
 * @since 3.2.0
 */
class DefaultAgentExecutionEngineUnitTest {

    private DefaultAgentExecutionEngine engine;

    private MemoryManager memoryManager;

    private LuminaAgentProperties agentProperties;

    @BeforeEach
    void setUp() {
        memoryManager = Mockito.mock(MemoryManager.class);
        agentProperties = new LuminaAgentProperties();
        engine = new DefaultAgentExecutionEngine(
                Mockito.mock(ConfigLoader.class),
                Mockito.mock(PromptLoader.class),
                memoryManager,
                agentProperties,
                Mockito.mock(ChatModelFactory.class),
                Mockito.mock(LlmResilienceWrapper.class),
                Mockito.mock(ApplicationContext.class),
                Mockito.mock(EnhancedToolManager.class),
                Mockito.mock(ToolInvocationRecorder.class),
                Mockito.mock(ToolCircuitBreaker.class),
                Mockito.mock(MeterRegistry.class),
                Mockito.mock(io.agentscope.core.rag.Knowledge.class),
                Mockito.mock(RagProperties.class));
    }

    // ==================== AgentEvent 翻译与旧协议投影 ====================

    @Test
    void agentResultEventProjectsToFinalChunk() {
        Msg msg = Mockito.mock(Msg.class);
        Mockito.when(msg.getTextContent()).thenReturn("最终回复");

        StreamChunk chunk = project(new AgentResultEvent(msg));

        assertThat(chunk.type()).isEqualTo("FINAL");
        assertThat(chunk.content()).isEqualTo("最终回复");
        assertThat(chunk.last()).isTrue();
    }

    @Test
    void textDeltaEventProjectsToTextChunkNotFinal() {
        StreamChunk chunk = project(new TextBlockDeltaEvent("reply-1", "text", "正文增量"));

        // 正文增量先于终态下发，类型为 TEXT_CHUNK：读 FINAL 的落库/记忆/成本逻辑不会把它当最终回答
        assertThat(chunk.type()).isEqualTo("TEXT_CHUNK");
        assertThat(chunk.content()).isEqualTo("正文增量");
        assertThat(chunk.last()).isFalse();
    }

    @Test
    void thinkingDeltaEventProjectsToReasoningChunk() {
        StreamChunk chunk = project(new ThinkingBlockDeltaEvent("reply-1", "thinking", "思考中..."));

        assertThat(chunk.type()).isEqualTo("REASONING_CHUNK");
        assertThat(chunk.content()).isEqualTo("思考中...");
        assertThat(chunk.last()).isFalse();
    }

    @Test
    void toolCallStartEventProjectsToJsonPayloadChunk() {
        StreamChunk chunk = project(new ToolCallStartEvent("reply-1", "call-1", "getCurrentTime"));

        assertThat(chunk.type()).isEqualTo("TOOL_CALL_START");
        assertThat(chunk.content()).contains("\"toolCallId\":\"call-1\"").contains("\"toolCallName\":\"getCurrentTime\"");
    }

    @Test
    void lifecycleEventProjectsToNothing() {
        assertThat(project(new AgentStartEvent(null, "reply-1", "assistant"))).isNull();
    }

    @Test
    void streamedResultIsNotRepeatedAsSeparateFinal() {
        // 同一次流：正文增量 → 终态。终态与已流式正文一致时复用同一 messageId（下游据此去重）
        AgentEventTranslator translator = new AgentEventTranslator();
        List<AgentEvent> events = new java.util.ArrayList<>();
        events.addAll(translator.translate(new TextBlockStartEvent("reply-1", "text")));
        events.addAll(translator.translate(new TextBlockDeltaEvent("reply-1", "text", "最终回复")));
        events.addAll(translator.translate(new TextBlockEndEvent("reply-1", "text")));
        events.addAll(translator.translate(new AgentResultEvent(
                io.agentscope.core.message.Msg.builder().textContent("最终回复").build())));

        assertThat(events).extracting(AgentEvent::type).containsExactly(
                "TEXT_MESSAGE_START", "TEXT_MESSAGE_CONTENT", "TEXT_MESSAGE_END", "TEXT_MESSAGE_CONTENT");
        assertThat(((AgentEvent.TextMessageContent) events.get(3)).messageId())
                .isEqualTo(((AgentEvent.TextMessageStart) events.get(0)).messageId());
        assertThat(((AgentEvent.TextMessageContent) events.get(3)).last()).isTrue();
    }

    // ==================== extractTokenUsage ====================

    @Test
    void extractTokenUsageSuccess() throws Exception {
        Msg response = Mockito.mock(Msg.class);
        ChatUsage usage = Mockito.mock(ChatUsage.class);
        Mockito.when(usage.getInputTokens()).thenReturn(100);
        Mockito.when(usage.getOutputTokens()).thenReturn(50);
        Mockito.when(usage.getTotalTokens()).thenReturn(150);
        Mockito.when(response.getChatUsage()).thenReturn(usage);

        ExecuteResult.TokenUsage result = invokeExtractTokenUsage(response);

        assertThat(result).isNotNull();
        assertThat(result.getPromptTokens()).isEqualTo(100L);
        assertThat(result.getCompletionTokens()).isEqualTo(50L);
        assertThat(result.getTotalTokens()).isEqualTo(150L);
    }

    @Test
    void extractTokenUsageReturnsNullWhenNoUsage() throws Exception {
        Msg response = Mockito.mock(Msg.class);
        Mockito.when(response.getChatUsage()).thenReturn(null);

        ExecuteResult.TokenUsage result = invokeExtractTokenUsage(response);

        assertThat(result).isNull();
    }

    @Test
    void extractTokenUsageReturnsNullOnException() throws Exception {
        Msg response = Mockito.mock(Msg.class);
        Mockito.when(response.getChatUsage()).thenThrow(new RuntimeException("parse error"));

        ExecuteResult.TokenUsage result = invokeExtractTokenUsage(response);

        assertThat(result).isNull();
    }

    // ==================== buildContextMessages（Token 预算装填） ====================

    @Test
    void buildContextMessagesKeepsAllHistoryUnderBudget() throws Exception {
        agentProperties.getMemory().setContextWindowTokens(16000);
        List<Msg> messages = invokeBuildContextMessages("conv-1", "当前问题", buildMemories(30, 20));

        // 30 条历史（30*20=600 token << 预算）+ 1 条当前输入
        assertThat(messages).hasSize(31);
        assertThat(messages.get(0).getTextContent()).startsWith("消息0");
        assertThat(messages.get(29).getTextContent()).startsWith("消息29");
        assertThat(messages.get(30).getTextContent()).isEqualTo("当前问题");
    }

    @Test
    void buildContextMessagesDropsOldestWhenBudgetExceeded() throws Exception {
        // 预算 100，prompt 占 2，5 条历史每条 20 token → 只能装 4 条最新的
        agentProperties.getMemory().setContextWindowTokens(100);
        List<Msg> messages = invokeBuildContextMessages("conv-1", "你好", buildMemories(5, 20));

        // 4 条历史（消息1~消息4，最旧的消息0 被裁掉）+ 1 条当前输入
        assertThat(messages).hasSize(5);
        assertThat(messages.get(0).getTextContent()).startsWith("消息1");
        assertThat(messages.get(3).getTextContent()).startsWith("消息4");
    }

    @Test
    void buildContextMessagesFallsBackToCountWindowWhenBudgetDisabled() throws Exception {
        agentProperties.getMemory().setContextWindowTokens(0);
        // 快照里有 40 条：预算关闭时只取最后 20 条
        List<Msg> messages = invokeBuildContextMessages("conv-1", "当前问题", buildMemories(40, 20));

        // 固定窗口 20 条 + 1 条当前输入
        assertThat(messages).hasSize(21);
        assertThat(messages.get(0).getTextContent()).startsWith("消息20");
        assertThat(messages.get(19).getTextContent()).startsWith("消息39");
    }

    private List<MemoryManager.Memory> buildMemories(int count, int cjkCharsPerMessage) {
        java.util.List<MemoryManager.Memory> memories = new java.util.ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            // "消息{i}" + 填充汉字，保证估算 token 可控（每条 = 2+数字位数 + cjkCharsPerMessage）
            String content = "消息" + i + "字".repeat(cjkCharsPerMessage);
            memories.add(new MemoryManager.Memory("user", content, System.currentTimeMillis() + i));
        }
        return memories;
    }

    @SuppressWarnings("unchecked")
    private List<Msg> invokeBuildContextMessages(String conversationId, String currentPrompt,
                                                 List<MemoryManager.Memory> memories) throws Exception {
        Mockito.when(memoryManager.getMemories(conversationId)).thenReturn(memories);
        // 与引擎入口同一条路径：先取本轮的历史快照（入参传 null = 不做在途消息判定），再装填上下文
        Method snapshot = DefaultAgentExecutionEngine.class.getDeclaredMethod(
                "loadConversationHistory", String.class, String.class);
        snapshot.setAccessible(true);
        Object history = snapshot.invoke(engine, conversationId, null);

        Method method = DefaultAgentExecutionEngine.class.getDeclaredMethod(
                "buildContextMessages", String.class, history.getClass(), String.class, List.class,
                io.lumina.agent.model.AgentConfig.class);
        method.setAccessible(true);
        return (List<Msg>) method.invoke(engine, conversationId, history, currentPrompt,
                java.util.Collections.emptyList(), (io.lumina.agent.model.AgentConfig) null);
    }

    // ==================== 上下文压缩（两级管线） ====================

    @Test
    void buildContextMessagesInjectsCheckpointSummaryForDroppedHistory() throws Exception {
        // 预算 100，prompt 占 2，5 条历史每条 20 token → 裁掉最旧 1 条，压缩为摘要
        agentProperties.getMemory().setContextWindowTokens(100);
        agentProperties.getMemory().getCompression().setEnabled(true);
        io.lumina.agent.service.ContextSummarizer summarizer =
                Mockito.mock(io.lumina.agent.service.ContextSummarizer.class);
        Mockito.when(summarizer.summarizeCheckpoint(Mockito.anyList(), Mockito.any(), Mockito.any()))
                .thenReturn("检查点摘要");
        injectField("contextSummarizer", summarizer);

        List<Msg> messages = invokeBuildContextMessages("conv-1", "你好", buildMemories(5, 20));

        // [摘要 SYSTEM] + 4 条保留历史 + 1 条当前输入
        assertThat(messages).hasSize(6);
        assertThat(messages.get(0).getTextContent()).startsWith("[对话历史摘要] 检查点摘要");
        assertThat(messages.get(1).getTextContent()).startsWith("消息1");
        Mockito.verify(summarizer).summarizeCheckpoint(
                Mockito.argThat(list -> list.size() == 1), Mockito.isNull(), Mockito.isNull());
    }

    @Test
    void buildContextMessagesDegradesToDropWhenSummaryUnavailable() throws Exception {
        agentProperties.getMemory().setContextWindowTokens(100);
        agentProperties.getMemory().getCompression().setEnabled(true);
        io.lumina.agent.service.ContextSummarizer summarizer =
                Mockito.mock(io.lumina.agent.service.ContextSummarizer.class);
        Mockito.when(summarizer.summarizeCheckpoint(Mockito.anyList(), Mockito.any(), Mockito.any()))
                .thenReturn(null);
        injectField("contextSummarizer", summarizer);

        List<Msg> messages = invokeBuildContextMessages("conv-1", "你好", buildMemories(5, 20));

        // 摘要不可用 -> 降级为丢弃，无摘要消息
        assertThat(messages).hasSize(5);
        assertThat(messages.get(0).getTextContent()).startsWith("消息1");
    }

    @Test
    void buildContextMessagesAppliesDeterministicPruneToOversizedHistory() throws Exception {
        // 单条历史 5000 字（超过默认 pruneThresholdChars=4000），预算充足也应被修剪
        agentProperties.getMemory().setContextWindowTokens(16000);
        List<Msg> messages = invokeBuildContextMessages("conv-1", "当前问题",
                List.of(new MemoryManager.Memory("user", "字".repeat(5000), 1L)));

        assertThat(messages).hasSize(2);
        String historyContent = messages.get(0).getTextContent();
        assertThat(historyContent).contains("已省略");
        assertThat(historyContent.length()).isLessThan(2500);
    }

    // ==================== 溢出恢复 ====================

    @Test
    void isContextOverflowMatchesProviderSignatures() throws Exception {
        Method method = DefaultAgentExecutionEngine.class.getDeclaredMethod("isContextOverflow", Throwable.class);
        method.setAccessible(true);

        assertThat((Boolean) method.invoke(engine,
                new RuntimeException("This model's maximum context length is 4096 tokens"))).isTrue();
        assertThat((Boolean) method.invoke(engine,
                new RuntimeException("prompt is too long: 200000 tokens > 128000 maximum"))).isTrue();
        assertThat((Boolean) method.invoke(engine,
                new RuntimeException("Connection timeout after 30000ms"))).isFalse();
        assertThat((Boolean) method.invoke(engine,
                new RuntimeException("nested", new RuntimeException("messages too long")))).isTrue();
    }

    @Test
    void emergencyCompactKeepsSystemHeadAndRecentTail() throws Exception {
        List<Msg> messages = new java.util.ArrayList<>();
        messages.add(Msg.builder().role(io.agentscope.core.message.MsgRole.SYSTEM).textContent("长期记忆").build());
        messages.add(Msg.builder().role(io.agentscope.core.message.MsgRole.USER).textContent("问题1").build());
        messages.add(Msg.builder().role(io.agentscope.core.message.MsgRole.ASSISTANT).textContent("回答1").build());
        messages.add(Msg.builder().role(io.agentscope.core.message.MsgRole.USER).textContent("问题2").build());
        messages.add(Msg.builder().role(io.agentscope.core.message.MsgRole.ASSISTANT).textContent("回答2").build());
        messages.add(Msg.builder().role(io.agentscope.core.message.MsgRole.USER).textContent("问题3").build());

        Method method = DefaultAgentExecutionEngine.class.getDeclaredMethod("emergencyCompact", List.class);
        method.setAccessible(true);
        @SuppressWarnings("unchecked")
        List<Msg> compacted = (List<Msg>) method.invoke(engine, messages);

        // [SYSTEM 长期记忆] + [SYSTEM 紧急压缩段] + 最近 2 条 = 4 条
        assertThat(compacted).hasSize(4);
        assertThat(compacted.get(0).getTextContent()).isEqualTo("长期记忆");
        assertThat(compacted.get(1).getTextContent()).contains("已紧急压缩").contains("问题1");
        assertThat(compacted.get(2).getTextContent()).isEqualTo("回答2");
        assertThat(compacted.get(3).getTextContent()).isEqualTo("问题3");
    }

    // ==================== 技能目录渐进披露 ====================

    @Test
    void buildContextMessagesInjectsSkillCatalogWhenEnabled() throws Exception {
        agentProperties.getSkill().setEnabled(true);
        io.lumina.agent.service.SkillCatalogProvider provider =
                Mockito.mock(io.lumina.agent.service.SkillCatalogProvider.class);
        Mockito.when(provider.listSkills()).thenReturn(List.of(
                new io.lumina.agent.service.SkillCatalogProvider.SkillCatalogEntry(
                        "refund-policy", "客服退款政策问答规范", "用户咨询退款时")));
        injectField("skillCatalogProvider", provider);

        List<Msg> messages = invokeBuildContextMessages("conv-1", "当前问题", List.of());

        // 第一条 = 技能目录 SYSTEM 块
        assertThat(messages.get(0).getTextContent())
                .contains("<available_skills>")
                .contains("refund-policy")
                .contains("util.loadSkill")
                .doesNotContain("七天无理由");
    }

    @Test
    void buildContextMessagesSkipsSkillCatalogWhenDisabled() throws Exception {
        io.lumina.agent.service.SkillCatalogProvider provider =
                Mockito.mock(io.lumina.agent.service.SkillCatalogProvider.class);
        injectField("skillCatalogProvider", provider);

        List<Msg> messages = invokeBuildContextMessages("conv-1", "当前问题", List.of());

        assertThat(messages.get(0).getTextContent()).isEqualTo("当前问题");
        Mockito.verifyNoInteractions(provider);
    }

    private void injectField(String name, Object value) throws Exception {
        java.lang.reflect.Field field = DefaultAgentExecutionEngine.class.getDeclaredField(name);
        field.setAccessible(true);
        field.set(engine, value);
    }

    // ==================== 反射辅助方法 ====================

    private StreamChunk project(io.agentscope.core.event.AgentEvent event) {
        return new io.lumina.agent.event.AgentEventTranslator().translate(event).stream()
                .map(io.lumina.agent.event.StreamChunkProjector::project)
                .filter(java.util.Objects::nonNull)
                .findFirst()
                .orElse(null);
    }

    private ExecuteResult.TokenUsage invokeExtractTokenUsage(Msg response) throws Exception {
        // v3.15：以推理链逐步合计为准；没有 Trace 上下文时退回响应上的用量（这里测的就是这条回退路径）
        Method method = DefaultAgentExecutionEngine.class.getDeclaredMethod("extractTokenUsage", Msg.class,
                io.lumina.agent.tracing.TraceContext.class);
        method.setAccessible(true);
        return (ExecuteResult.TokenUsage) method.invoke(engine, response, (Object) null);
    }
}
