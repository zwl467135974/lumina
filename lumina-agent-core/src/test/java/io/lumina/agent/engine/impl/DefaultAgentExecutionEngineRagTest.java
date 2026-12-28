package io.lumina.agent.engine.impl;

import io.agentscope.core.message.TextBlock;
import io.agentscope.core.rag.Knowledge;
import io.agentscope.core.rag.RAGMode;
import io.agentscope.core.rag.model.Document;
import io.agentscope.core.rag.model.DocumentMetadata;
import io.agentscope.core.rag.model.RetrieveConfig;
import io.lumina.agent.config.LuminaAgentProperties;
import io.lumina.agent.config.RagProperties;
import io.lumina.agent.loader.ConfigLoader;
import io.lumina.agent.loader.PromptLoader;
import io.lumina.agent.manager.EnhancedToolManager;
import io.lumina.agent.manager.MemoryManager;
import io.lumina.agent.model.ChatModelFactory;
import io.lumina.agent.monitor.ToolCircuitBreaker;
import io.lumina.agent.monitor.ToolInvocationRecorder;
import io.lumina.agent.rag.ScopedRetrieval;
import io.lumina.agent.resilience.LlmResilienceWrapper;
import io.micrometer.core.instrument.MeterRegistry;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;
import org.springframework.context.ApplicationContext;
import reactor.core.publisher.Mono;

import java.lang.reflect.Method;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.when;

/**
 * DefaultAgentExecutionEngine RAG 集成相关逻辑单元测试
 *
 * <p>验证 RAG 模式解析与知识库隔离逻辑（不依赖 Spring 容器与 AgentScope 运行时）。
 *
 * @author Lumina Team
 * @since 1.2.0
 */
class DefaultAgentExecutionEngineRagTest {

    private DefaultAgentExecutionEngine createEngine(Knowledge knowledge, RagProperties ragProperties) {
        return new DefaultAgentExecutionEngine(
                Mockito.mock(ConfigLoader.class),
                Mockito.mock(PromptLoader.class),
                Mockito.mock(MemoryManager.class),
                new LuminaAgentProperties(),
                Mockito.mock(ChatModelFactory.class),
                Mockito.mock(LlmResilienceWrapper.class),
                Mockito.mock(ApplicationContext.class),
                Mockito.mock(EnhancedToolManager.class),
                Mockito.mock(ToolInvocationRecorder.class),
                Mockito.mock(ToolCircuitBreaker.class),
                Mockito.mock(MeterRegistry.class),
                knowledge,
                ragProperties);
    }

    private DefaultAgentExecutionEngine createEngine(Knowledge knowledge) {
        return createEngine(knowledge, Mockito.mock(RagProperties.class));
    }

    private DefaultAgentExecutionEngine createEngine() {
        return createEngine(Mockito.mock(Knowledge.class));
    }

    @Test
    void parseRagModeGeneric() {
        assertThat(createEngine().parseRagMode("generic")).isEqualTo(RAGMode.GENERIC);
    }

    @Test
    void parseRagModeAgentic() {
        assertThat(createEngine().parseRagMode("agentic")).isEqualTo(RAGMode.AGENTIC);
    }

    @Test
    void parseRagModeNone() {
        assertThat(createEngine().parseRagMode("none")).isEqualTo(RAGMode.NONE);
    }

    @Test
    void parseRagModeCaseInsensitive() {
        assertThat(createEngine().parseRagMode("GENERIC")).isEqualTo(RAGMode.GENERIC);
        assertThat(createEngine().parseRagMode("Agentic")).isEqualTo(RAGMode.AGENTIC);
    }

    @Test
    void parseRagModeTrimWhitespace() {
        assertThat(createEngine().parseRagMode("  generic  ")).isEqualTo(RAGMode.GENERIC);
    }

    @Test
    void parseRagModeNullDefaultsToGeneric() {
        assertThat(createEngine().parseRagMode(null)).isEqualTo(RAGMode.GENERIC);
    }

    @Test
    void parseRagModeBlankDefaultsToGeneric() {
        assertThat(createEngine().parseRagMode("   ")).isEqualTo(RAGMode.GENERIC);
    }

    @Test
    void parseRagModeInvalidFallsBackToGeneric() {
        assertThat(createEngine().parseRagMode("unknown")).isEqualTo(RAGMode.GENERIC);
    }

    @Test
    void scopedKnowledgeOnlyReturnsMountedKnowledgeBases() throws Exception {
        Knowledge delegate = Mockito.mock(Knowledge.class);
        Document allowed = document("allowed", "kb_id", 101L);
        Document unmounted = document("unmounted", "kbId", "202");
        when(delegate.retrieve(anyString(), any(RetrieveConfig.class)))
                .thenReturn(Mono.just(List.of(allowed, unmounted)));

        Knowledge scoped = scopedKnowledge(createEngine(delegate), List.of(101L));

        assertThat(scoped.retrieve("test", RetrieveConfig.builder().build()).block())
                .extracting(document -> document.getMetadata().getContentText())
                .containsExactly("allowed");
    }

    @Test
    void scopedKnowledgeWithoutMountsReturnsNoDocuments() throws Exception {
        Knowledge delegate = Mockito.mock(Knowledge.class);
        Knowledge scoped = scopedKnowledge(createEngine(delegate), List.of());

        assertThat(scoped.retrieve("test", RetrieveConfig.builder().build()).block()).isEmpty();
        Mockito.verify(delegate, Mockito.never()).retrieve(anyString(), any(RetrieveConfig.class));
    }

    @Test
    void scopedKnowledgeFetchesACandidatePoolBeforeFilteringByKnowledgeBase() throws Exception {
        // 向量库按得分给出的前几名全是别的知识库里相近的片段（两个租户装同一个行业包就会这样）：
        // 按 limit 直接取，前 3 个过滤完一个不剩；按候选池取才捞得到自己知识库里排在后面的
        Knowledge delegate = Mockito.mock(Knowledge.class);
        ArgumentCaptor<RetrieveConfig> asked = ArgumentCaptor.forClass(RetrieveConfig.class);
        Document mine1 = document("mine-1", "kb_id", 101L);
        Document mine2 = document("mine-2", "kbId", "101");
        when(delegate.retrieve(anyString(), asked.capture()))
                .thenReturn(Mono.just(List.of(document("other-1", "kb_id", 202L),
                        document("other-2", "kb_id", 202L), document("other-3", "kb_id", 202L), mine1, mine2)));
        Knowledge scoped = scopedKnowledge(createEngine(delegate), List.of(101L));

        List<Document> hits = scoped.retrieve("test",
                RetrieveConfig.builder().limit(3).scoreThreshold(0.35).build()).block();

        assertThat(hits).extracting(document -> document.getMetadata().getContentText())
                .containsExactly("mine-1", "mine-2");
        // 取数时 limit 放大到候选池，分数阈值不变
        assertThat(asked.getValue().getLimit()).isEqualTo(ScopedRetrieval.DEFAULT_POOL_SIZE);
        assertThat(asked.getValue().getScoreThreshold()).isEqualTo(0.35);
    }

    @Test
    void scopedKnowledgeCutsBackToTheLimitAndHonoursTheConfiguredPoolSize() throws Exception {
        Knowledge delegate = Mockito.mock(Knowledge.class);
        ArgumentCaptor<RetrieveConfig> asked = ArgumentCaptor.forClass(RetrieveConfig.class);
        when(delegate.retrieve(anyString(), asked.capture()))
                .thenReturn(Mono.just(List.of(document("a", "kb_id", 101L), document("b", "kb_id", 101L),
                        document("c", "kb_id", 101L), document("d", "kb_id", 101L))));
        RagProperties ragProperties = new RagProperties();
        ragProperties.getRetrieve().setPoolSize(7);
        Knowledge scoped = scopedKnowledge(createEngine(delegate, ragProperties), List.of(101L));

        List<Document> hits = scoped.retrieve("test",
                RetrieveConfig.builder().limit(2).scoreThreshold(0.3).build()).block();

        assertThat(hits).extracting(document -> document.getMetadata().getContentText()).containsExactly("a", "b");
        assertThat(asked.getValue().getLimit()).isEqualTo(7);
    }

    @SuppressWarnings("unchecked")
    private Knowledge scopedKnowledge(DefaultAgentExecutionEngine engine, List<Long> knowledgeBaseIds) throws Exception {
        Method method = DefaultAgentExecutionEngine.class.getDeclaredMethod("scopedKnowledge", List.class);
        method.setAccessible(true);
        return (Knowledge) method.invoke(engine, knowledgeBaseIds);
    }

    private Document document(String content, String kbKey, Object kbId) {
        return new Document(DocumentMetadata.builder()
                .content(TextBlock.builder().text(content).build())
                .docId(content)
                .chunkId(content + "-c0")
                .addPayload(kbKey, kbId)
                .build());
    }
}
