package io.lumina.agent.service;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

/**
 * 启动时收尾知识库（RAG 启用时）：清掉所属知识库已删除的孤儿文档；内存向量库重启会丢，按 chunk 原文重建索引
 *
 * <p>放在单独的线程上：向量化要调外部服务，不能挡着启动
 *
 * @author Lumina Team
 * @since 3.15.0
 */
@Slf4j
@Component
@RequiredArgsConstructor
@ConditionalOnProperty(prefix = "lumina.rag", name = "enabled", havingValue = "true")
public class KnowledgeIndexStartup implements ApplicationRunner {

    private final KnowledgeService knowledgeService;

    @Override
    public void run(ApplicationArguments args) {
        Thread thread = new Thread(this::maintain, "knowledge-index-restore");
        thread.setDaemon(true);
        thread.start();
    }

    void maintain() {
        try {
            knowledgeService.purgeOrphanDocuments();
        } catch (Exception e) {
            log.error("清理孤儿知识文档失败（下次启动再试）", e);
        }
        try {
            knowledgeService.restoreInMemoryIndex();
        } catch (Exception e) {
            log.error("重建内存向量索引失败（重启后检索不到知识，重启进程再试）", e);
        }
    }
}
