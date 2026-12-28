package io.lumina.agent.service;

import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

class KnowledgeIndexStartupTest {

    @Test
    void keepsRestoringTheIndexWhenPurgingOrphansFails() {
        KnowledgeService knowledgeService = Mockito.mock(KnowledgeService.class);
        Mockito.doThrow(new IllegalStateException("db down")).when(knowledgeService).purgeOrphanDocuments();

        new KnowledgeIndexStartup(knowledgeService).maintain();

        Mockito.verify(knowledgeService).restoreInMemoryIndex();
    }

    @Test
    void runsBothSteps() {
        KnowledgeService knowledgeService = Mockito.mock(KnowledgeService.class);

        new KnowledgeIndexStartup(knowledgeService).maintain();

        Mockito.verify(knowledgeService).purgeOrphanDocuments();
        Mockito.verify(knowledgeService).restoreInMemoryIndex();
    }
}
