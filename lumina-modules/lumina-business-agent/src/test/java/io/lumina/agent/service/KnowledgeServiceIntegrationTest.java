package io.lumina.agent.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import io.lumina.agent.BaseIntegrationTest;
import io.lumina.agent.infrastructure.entity.KnowledgeChunkDO;
import io.lumina.agent.infrastructure.entity.KnowledgeDocumentDO;
import io.lumina.agent.infrastructure.mapper.KnowledgeChunkMapper;
import io.lumina.agent.infrastructure.mapper.KnowledgeDocumentMapper;
import io.lumina.common.core.BaseContext;
import io.lumina.common.core.PageResult;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * KnowledgeService 集成测试
 *
 * <p>验证知识文档的查询、删除（文档记录连同 chunk 原文）、分页列表等 Mapper 相关操作。
 * 使用真实 MySQL（lumina_dev），事务回滚保证隔离。
 *
 * @author Lumina Team
 * @since 3.2.0
 */
@Transactional
class KnowledgeServiceIntegrationTest extends BaseIntegrationTest {

    @Autowired
    private KnowledgeService knowledgeService;

    @Autowired
    private KnowledgeDocumentMapper documentMapper;

    @Autowired
    private KnowledgeChunkMapper chunkMapper;

    private static final Long TENANT = 9001L;

    @BeforeEach
    void setUp() {
        BaseContext.setTenantId(TENANT);
    }

    @AfterEach
    void tearDown() {
        BaseContext.clear();
    }

    @Test
    void getDocumentStatusReturnsDocument() {
        // given: 插入一条文档记录
        KnowledgeDocumentDO doc = insertDoc("status-test-uuid", "测试.pdf", 1);

        // when
        KnowledgeDocumentDO result = knowledgeService.getDocumentStatus("status-test-uuid");

        // then
        assertThat(result).isNotNull();
        assertThat(result.getTitle()).isEqualTo("测试.pdf");
        assertThat(result.getStatus()).isEqualTo(1);
    }

    @Test
    void getDocumentStatusReturnsNullForNotFound() {
        KnowledgeDocumentDO result = knowledgeService.getDocumentStatus("nonexistent-uuid");

        assertThat(result).isNull();
    }

    @Test
    void listDocumentsReturnsPaginatedResults() {
        insertDoc("list-1", "文档1.txt", 1);
        insertDoc("list-2", "文档2.txt", 1);

        PageResult<KnowledgeDocumentDO> result = knowledgeService.listDocuments(null, null, 1, 10);

        assertThat(result.getList()).isNotEmpty();
        assertThat(result.getPageNum()).isEqualTo(1);
    }

    @Test
    void listDocumentsFilteredByAgentId() {
        insertDoc("agent-filter-1", "Agent文档.txt", 1);

        PageResult<KnowledgeDocumentDO> result = knowledgeService.listDocuments(42L, null, 1, 10);

        // 至少有插入的那条
        assertThat(result.getList()).anyMatch(d -> d.getAgentId() != null && d.getAgentId().equals(42L));
    }

    @Test
    void deleteDocumentRemovesRecord() {
        insertDoc("del-test-uuid", "待删除.txt", 1);

        // when
        knowledgeService.deleteDocument("del-test-uuid");

        // then
        KnowledgeDocumentDO result = knowledgeService.getDocumentStatus("del-test-uuid");
        assertThat(result).isNull();
    }

    @Test
    void deleteDocumentNotFoundDoesNothing() {
        // 不崩溃即可
        knowledgeService.deleteDocument("nonexistent-del-uuid");
    }

    @Test
    void deleteDocumentRemovesItsChunks() {
        // 关键词路只按租户过滤 chunk 原文：文档删了 chunk 不删，混合检索还会搜到已删除的内容
        insertDoc("del-chunks-uuid", "带 chunk 的文档.txt", 1);
        insertChunk("del-chunks-c1", "del-chunks-uuid", "第一条原文");
        insertChunk("del-chunks-c2", "del-chunks-uuid", "第二条原文");
        assertThat(chunkCount("del-chunks-uuid")).isEqualTo(2);

        knowledgeService.deleteDocument("del-chunks-uuid");

        assertThat(chunkCount("del-chunks-uuid")).isZero();
    }

    @Test
    void deleteDocumentsOfKnowledgeBaseRemovesOnlyThatKnowledgeBasesDocuments() {
        KnowledgeDocumentDO mine = insertDoc("kb-docs-mine", "本知识库的文档.txt", 1);
        mine.setKbId(8801L);
        documentMapper.updateById(mine);
        KnowledgeDocumentDO other = insertDoc("kb-docs-other", "别的知识库的文档.txt", 1);
        other.setKbId(8802L);
        documentMapper.updateById(other);
        insertChunk("kb-docs-mine-c1", "kb-docs-mine", "本知识库的 chunk");
        insertChunk("kb-docs-other-c1", "kb-docs-other", "别的知识库的 chunk");

        int removed = knowledgeService.deleteDocumentsOfKnowledgeBase(8801L);

        assertThat(removed).isEqualTo(1);
        assertThat(knowledgeService.getDocumentStatus("kb-docs-mine")).isNull();
        assertThat(chunkCount("kb-docs-mine")).isZero();
        assertThat(knowledgeService.getDocumentStatus("kb-docs-other")).isNotNull();
        assertThat(chunkCount("kb-docs-other")).isEqualTo(1);
    }

    @Test
    void uploadFailsFastWhenRagIsDisabled() {
        // 集成测试上下文里 RAG 未启用（没有向量模型）：入库要当场报错，不能记一条"已完成"却检索不到的文档
        org.springframework.mock.web.MockMultipartFile file = new org.springframework.mock.web.MockMultipartFile(
                "file", "guide.md", "text/markdown", "# 办事指南".getBytes(java.nio.charset.StandardCharsets.UTF_8));

        assertThatThrownBy(() -> knowledgeService.uploadDocument(file, null, 5L))
                .isInstanceOf(io.lumina.common.exception.BusinessException.class)
                .hasMessageContaining("知识库功能未启用");
        assertThat(knowledgeService.getDocumentStatus("never-inserted")).isNull();
    }

    @Test
    void startupMaintenanceRunsOnTheRealSchema() {
        // 文档表（utf8mb4_unicode_ci）与 chunk 表（utf8mb4_0900_ai_ci）的 uuid 列排序规则不同：
        // 跨表比较 uuid 会报 Illegal mix of collations——这些语句必须能在真实库上跑通
        KnowledgeDocumentDO live = insertDoc("schema-live", "在用的文档.txt", 1);
        insertChunk("schema-live-c1", "schema-live", "在用的 chunk");
        KnowledgeDocumentDO gone = insertDoc("schema-gone", "已删除但 chunk 没清的文档.txt", 1);
        insertChunk("schema-gone-c1", "schema-gone", "残留的 chunk");
        documentMapper.deleteById(gone.getDocumentId());

        assertThat(chunkMapper.selectChunksOfDocuments(List.of("schema-live", "schema-gone")))
                .extracting(KnowledgeChunkDO::getChunkId).containsExactlyInAnyOrder("schema-live-c1", "schema-gone-c1");
        assertThat(documentMapper.selectLiveDocumentUuidsByEmbeddingModel("test-model"))
                .contains("schema-live").doesNotContain("schema-gone");

        knowledgeService.purgeOrphanDocuments();

        assertThat(chunkCount("schema-gone")).isZero();
        assertThat(chunkCount("schema-live")).isEqualTo(1);
    }

    @Test
    void searchReturnsEmptyWithoutKnowledge() {
        // RAG 默认未启用，knowledge bean 不存在
        var results = knowledgeService.search("查询内容", 5);
        assertThat(results).isEmpty();
    }

    @Test
    void getDocumentStatusTenantIsolation() {
        // given: 插入 TENANT 的文档
        insertDoc("tenant-iso-uuid", "租户文档.txt", 1);

        // when: 切换到另一个租户
        BaseContext.setTenantId(9999L);

        // then: 查不到
        KnowledgeDocumentDO result = knowledgeService.getDocumentStatus("tenant-iso-uuid");
        assertThat(result).isNull();
    }

    // ==================== 辅助方法 ====================

    private KnowledgeDocumentDO insertDoc(String uuid, String title, int status) {
        KnowledgeDocumentDO doc = new KnowledgeDocumentDO();
        doc.setDocumentUuid(uuid);
        doc.setTenantId(TENANT);
        doc.setAgentId(42L);
        doc.setTitle(title);
        doc.setFormat("txt");
        doc.setFileSize(100L);
        doc.setLanguage("zh");
        doc.setEmbeddingModel("test-model");
        doc.setStatus(status);
        documentMapper.insert(doc);
        return doc;
    }

    private void insertChunk(String chunkId, String docUuid, String content) {
        KnowledgeChunkDO chunk = new KnowledgeChunkDO();
        chunk.setChunkId(chunkId);
        chunk.setDocUuid(docUuid);
        chunk.setTenantId(TENANT);
        chunk.setContent(content);
        chunk.setChunkIndex(0);
        chunkMapper.insert(chunk);
    }

    private long chunkCount(String docUuid) {
        return chunkMapper.selectCount(new LambdaQueryWrapper<KnowledgeChunkDO>()
                .eq(KnowledgeChunkDO::getDocUuid, docUuid));
    }
}
