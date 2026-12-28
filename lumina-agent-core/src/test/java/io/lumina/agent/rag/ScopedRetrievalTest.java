package io.lumina.agent.rag;

import io.agentscope.core.message.TextBlock;
import io.agentscope.core.rag.Knowledge;
import io.agentscope.core.rag.model.Document;
import io.agentscope.core.rag.model.DocumentMetadata;
import io.agentscope.core.rag.model.RetrieveConfig;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;
import reactor.core.publisher.Mono;

import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.when;

/**
 * ScopedRetrieval 单元测试：先取候选池、再按范围过滤、截回 limit
 *
 * @author Lumina Team
 * @since 3.15.0
 */
class ScopedRetrievalTest {

    @Test
    void fetchesACandidatePoolBeforeNarrowingToTheScope() {
        Knowledge delegate = Mockito.mock(Knowledge.class);
        ArgumentCaptor<RetrieveConfig> asked = ArgumentCaptor.forClass(RetrieveConfig.class);
        // 向量库按得分给出的前几名全是别的知识库的相近片段，自己的排在后面
        Document mine1 = document("mine-1", 7);
        Document mine2 = document("mine-2", 7);
        when(delegate.retrieve(eq("办营业执照要带什么"), asked.capture()))
                .thenReturn(Mono.just(List.of(document("other-1", 9), document("other-2", 9),
                        mine1, document("other-3", 9), mine2)));
        RetrieveConfig wanted = RetrieveConfig.builder().limit(3).scoreThreshold(0.4).build();

        List<Document> hits = ScopedRetrieval.retrieve(delegate, "办营业执照要带什么", wanted, 50,
                document -> kbIdOf(document) == 7L).block();

        assertThat(hits).containsExactly(mine1, mine2);
        // 取数时 limit 放大到候选池，分数阈值不变
        assertThat(asked.getValue().getLimit()).isEqualTo(50);
        assertThat(asked.getValue().getScoreThreshold()).isEqualTo(0.4);
    }

    @Test
    void cutsBackToTheRequestedLimit() {
        Knowledge delegate = Mockito.mock(Knowledge.class);
        when(delegate.retrieve(eq("q"), Mockito.any(RetrieveConfig.class)))
                .thenReturn(Mono.just(List.of(document("a", 1), document("b", 1), document("c", 1), document("d", 1))));
        RetrieveConfig wanted = RetrieveConfig.builder().limit(2).scoreThreshold(0.3).build();

        List<Document> hits = ScopedRetrieval.retrieve(delegate, "q", wanted, 50,
                document -> kbIdOf(document) == 1L).block();

        assertThat(hits).extracting(document -> document.getMetadata().getContentText())
                .containsExactly("a", "b");
    }

    @Test
    void poolNeverSmallerThanTheLimit() {
        Knowledge delegate = Mockito.mock(Knowledge.class);
        ArgumentCaptor<RetrieveConfig> asked = ArgumentCaptor.forClass(RetrieveConfig.class);
        when(delegate.retrieve(eq("q"), asked.capture())).thenReturn(Mono.just(List.of()));
        RetrieveConfig wanted = RetrieveConfig.builder().limit(80).scoreThreshold(0.3).build();

        ScopedRetrieval.retrieve(delegate, "q", wanted, 50, document -> true).block();

        assertThat(asked.getValue().getLimit()).isEqualTo(80);
    }

    @Test
    void findsInScopeHitsBehindAFullPageOfOutOfScopeCandidates() {
        List<Document> candidates = new ArrayList<>();
        for (int i = 0; i < 60; i++) {
            candidates.add(document("other-" + i, 2));
        }
        candidates.add(document("mine", 1));
        int[] probed = {0};

        List<Document> hits = ScopedRetrieval.narrow(candidates, 1, 60, document -> {
            probed[0]++;
            return kbIdOf(document) == 1L;
        });

        assertThat(hits).extracting(document -> document.getMetadata().getContentText()).containsExactly("mine");
        assertThat(probed[0]).isEqualTo(61);
    }

    @Test
    void widensTheDefaultConfigToThePool() {
        Knowledge delegate = Mockito.mock(Knowledge.class);
        ArgumentCaptor<RetrieveConfig> asked = ArgumentCaptor.forClass(RetrieveConfig.class);
        when(delegate.retrieve(eq("q"), asked.capture())).thenReturn(Mono.just(List.of()));

        ScopedRetrieval.retrieve(delegate, "q", RetrieveConfig.builder().build(), 50, document -> true).block();

        assertThat(asked.getValue().getLimit()).isEqualTo(50);
    }

    @Test
    void nullCandidatesGiveAnEmptyList() {
        assertThat(ScopedRetrieval.narrow(null, 3, 50, document -> true)).isEmpty();
    }

    private static long kbIdOf(Document document) {
        Object value = document.getPayloadValue("kb_id");
        return value instanceof Number number ? number.longValue() : -1L;
    }

    private static Document document(String content, long kbId) {
        return new Document(DocumentMetadata.builder()
                .content(TextBlock.builder().text(content).build())
                .docId("doc")
                .chunkId(content + "-c0")
                .addPayload("kb_id", kbId)
                .build());
    }
}
