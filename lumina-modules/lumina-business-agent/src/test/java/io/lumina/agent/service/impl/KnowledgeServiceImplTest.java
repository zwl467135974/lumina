package io.lumina.agent.service.impl;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.agentscope.core.embedding.EmbeddingModel;
import io.agentscope.core.message.ContentBlock;
import io.agentscope.core.rag.Knowledge;
import io.agentscope.core.rag.knowledge.SimpleKnowledge;
import io.agentscope.core.rag.model.DocumentMetadata;
import io.agentscope.core.rag.store.InMemoryStore;
import io.agentscope.core.rag.store.VDBStoreBase;
import io.lumina.agent.config.RagProperties;
import io.lumina.agent.infrastructure.entity.KnowledgeChunkDO;
import io.lumina.agent.infrastructure.entity.KnowledgeDocumentDO;
import io.lumina.agent.infrastructure.mapper.KnowledgeChunkMapper;
import io.lumina.agent.infrastructure.mapper.KnowledgeDocumentMapper;
import io.lumina.common.core.BaseContext;
import io.lumina.common.exception.BusinessException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.Mockito;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.mock.web.MockMultipartFile;
import reactor.core.publisher.Mono;

import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.when;

/**
 * KnowledgeServiceImpl 单元测试
 *
 * <p>覆盖不依赖 MyBatis-Plus Lambda 缓存的逻辑：入库前置检查、内存向量索引重建、孤儿文档清理、删除时对内存向量库的容错。
 * 涉及 LambdaQueryWrapper 的 CRUD 方法（getDocumentStatus/listDocuments/deleteDocument）
 * 由 KnowledgeServiceIntegrationTest 集成测试覆盖。
 *
 * @author Lumina Team
 * @since 3.2.0
 */
@ExtendWith(MockitoExtension.class)
class KnowledgeServiceImplTest {

    @Mock
    private KnowledgeDocumentMapper documentMapper;

    @Mock
    private KnowledgeChunkMapper chunkMapper;

    @Mock
    private RagProperties ragProperties;

    @InjectMocks
    private KnowledgeServiceImpl service;

    @BeforeEach
    void setUp() throws Exception {
        BaseContext.setTenantId(1L);
        setField("chunkSize", 512);
        setField("overlap", 50);
        setField("scoreThreshold", 0.3);
        setField("storagePath", "./data/knowledge");
    }

    @AfterEach
    void tearDown() {
        BaseContext.clear();
    }

    private void setField(String name, Object value) throws Exception {
        Field field = KnowledgeServiceImpl.class.getDeclaredField(name);
        field.setAccessible(true);
        field.set(service, value);
    }

    // ==================== search ====================

    @Test
    void searchWithoutKnowledgeReturnsEmpty() throws Exception {
        // knowledge 是 @Autowired(required=false)，默认 null
        setField("knowledge", null);

        List<Map<String, Object>> result = service.search("查询内容", 5);

        assertThat(result).isEmpty();
    }

    // ==================== 入库前置检查（知识库功能没启用时不当场报错，文档会显示已完成却检索不到） ====================

    @Test
    void uploadFailsFastWhenKnowledgeIsDisabled() throws Exception {
        setField("knowledge", null);
        MockMultipartFile file = new MockMultipartFile("file", "guide.md", "text/markdown",
                "# 办事指南\n带什么材料".getBytes(StandardCharsets.UTF_8));

        assertThatThrownBy(() -> service.uploadDocument(file, null, 5L))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("知识库功能未启用");
        Mockito.verifyNoInteractions(documentMapper);
    }

    @Test
    void ingestTextFailsFastWhenKnowledgeIsDisabled() throws Exception {
        setField("knowledge", null);

        assertThatThrownBy(() -> service.ingestText("沉淀", "一段文本", 5L))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("知识库功能未启用");
        Mockito.verifyNoInteractions(documentMapper);
    }

    // ==================== 删除：向量不在内存向量库里不算失败 ====================

    @Test
    void deletingAnInMemoryVectorThatIsAlreadyGoneIsNotAFailure() throws Exception {
        setField("embeddingStore", InMemoryStore.builder().dimensions(4).build());
        setField("objectMapper", new ObjectMapper());

        Method method = KnowledgeServiceImpl.class.getDeclaredMethod("removeVectorDocuments", String.class);
        method.setAccessible(true);

        // 重启后索引还没重建 / 重建后 id 变了：内存向量库里没有这个 id，照样往下删记录
        assertThatCode(() -> method.invoke(service, "[\"rebuilt-away\"]")).doesNotThrowAnyException();
    }

    @Test
    void deletingAVectorTheStoreReportsAsFailedStillAborts() throws Exception {
        VDBStoreBase store = Mockito.mock(VDBStoreBase.class);
        when(store.delete("gone")).thenReturn(Mono.just(false));
        setField("embeddingStore", store);
        setField("objectMapper", new ObjectMapper());
        Method method = KnowledgeServiceImpl.class.getDeclaredMethod("removeVectorDocuments", String.class);
        method.setAccessible(true);

        // Qdrant 返回 false 是失败：中止，别留下"记录删了、向量还在"
        assertThatThrownBy(() -> method.invoke(service, "[\"gone\"]"))
                .isInstanceOf(InvocationTargetException.class)
                .cause()
                .isInstanceOf(BusinessException.class);
    }

    // ==================== 内存向量索引重建 ====================

    @Test
    void restoreReEmbedsChunksMakesThemSearchableAgainAndWritesBackVectorIds() throws Exception {
        // 重启后内存向量库是空的；chunk 原文还在 MySQL 里
        InMemoryStore store = InMemoryStore.builder().dimensions(4).build();
        setField("knowledge", SimpleKnowledge.builder().embeddingModel(new SameVectorModel()).embeddingStore(store).build());
        setField("embeddingStore", store);
        setField("objectMapper", new ObjectMapper());
        // @InjectMocks 走的是构造器注入，@Autowired 字段不会自动进来，要自己设
        setField("chunkMapper", chunkMapper);
        RagProperties properties = new RagProperties();
        properties.getEmbedding().setModel("BAAI/bge-m3");
        setField("ragProperties", properties);
        // 文档表与 chunk 表的 uuid 列排序规则不同，不能在 SQL 里 JOIN：先取文档 uuid，再按页取 chunk
        when(documentMapper.selectLiveDocumentUuidsByEmbeddingModel("BAAI/bge-m3")).thenReturn(List.of("d1"));
        when(chunkMapper.selectChunksOfDocuments(List.of("d1"))).thenReturn(List.of(
                chunk("c1", "d1", 7L, 701L, "云江市图书馆办证押金 30 元"),
                chunk("c2", "d1", 7L, 701L, "办证地点：文昌路 12 号")));
        BaseContext.setTenantId(7L);
        assertThat(service.search("图书馆办证押金", 5)).isEmpty();

        int restored = service.restoreInMemoryIndex();

        assertThat(restored).isEqualTo(2);
        ArgumentCaptor<String> first = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<String> second = ArgumentCaptor.forClass(String.class);
        Mockito.verify(chunkMapper).updateVectorDocId(eq("c1"), first.capture());
        Mockito.verify(chunkMapper).updateVectorDocId(eq("c2"), second.capture());
        // 向量库里的 id 由内容派生、重建后会变：回写文档记录，之后删除才找得到向量
        Mockito.verify(documentMapper).updateVectorDocIds("d1",
                "[\"" + first.getValue() + "\",\"" + second.getValue() + "\"]");
        List<Map<String, Object>> hits = service.search("图书馆办证押金", 5);
        assertThat(hits).hasSize(2);
        assertThat(hits).anySatisfy(hit -> assertThat(((DocumentMetadata) hit.get("metadata")).getContentText())
                .contains("图书馆办证押金"));
    }

    @Test
    void restoreOnlyAppliesToTheInMemoryStore() throws Exception {
        setField("knowledge", Mockito.mock(Knowledge.class));
        setField("embeddingStore", Mockito.mock(VDBStoreBase.class));
        setField("objectMapper", new ObjectMapper());
        setField("chunkMapper", chunkMapper);
        RagProperties properties = new RagProperties();
        setField("ragProperties", properties);

        assertThat(service.restoreInMemoryIndex()).isZero();
        Mockito.verifyNoInteractions(chunkMapper);
    }

    @Test
    void restoreDoesNothingWithoutKnowledge() throws Exception {
        setField("knowledge", null);
        setField("embeddingStore", InMemoryStore.builder().dimensions(4).build());

        assertThat(service.restoreInMemoryIndex()).isZero();
        Mockito.verifyNoInteractions(chunkMapper);
    }

    // ==================== 孤儿文档清理 ====================

    @Test
    void purgeRemovesDocumentsWhoseKnowledgeBaseIsGoneAndSweepsChunksOfDeletedDocuments() throws Exception {
        setField("embeddingStore", null);
        setField("chunkMapper", chunkMapper);
        KnowledgeDocumentDO orphan = new KnowledgeDocumentDO();
        orphan.setDocumentUuid("orphan-1");
        orphan.setKbId(99L);
        when(documentMapper.selectOrphanDocuments()).thenReturn(List.of(orphan));
        // chunk 原文按"已删除文档"的 uuid 分页清——顺带清掉之前删除文档时没清的
        when(documentMapper.selectDeletedDocumentUuids()).thenReturn(List.of("orphan-1", "deleted-earlier"));
        when(chunkMapper.deleteChunksOfDocuments(List.of("orphan-1", "deleted-earlier"))).thenReturn(4);

        assertThat(service.purgeOrphanDocuments()).isEqualTo(1);

        Mockito.verify(documentMapper).markDeleted("orphan-1");
        Mockito.verify(chunkMapper).deleteChunksOfDocuments(List.of("orphan-1", "deleted-earlier"));
    }

    @Test
    void purgeWithoutOrphansStillSweepsChunksOfDeletedDocuments() throws Exception {
        setField("embeddingStore", null);
        setField("chunkMapper", chunkMapper);
        when(documentMapper.selectOrphanDocuments()).thenReturn(List.of());
        when(documentMapper.selectDeletedDocumentUuids()).thenReturn(List.of("deleted-earlier"));
        when(chunkMapper.deleteChunksOfDocuments(List.of("deleted-earlier"))).thenReturn(2);

        assertThat(service.purgeOrphanDocuments()).isZero();

        Mockito.verify(documentMapper, Mockito.never()).markDeleted(Mockito.anyString());
        Mockito.verify(chunkMapper).deleteChunksOfDocuments(List.of("deleted-earlier"));
    }

    private KnowledgeChunkDO chunk(String chunkId, String docUuid, Long tenantId, Long kbId, String content) {
        KnowledgeChunkDO chunk = new KnowledgeChunkDO();
        chunk.setChunkId(chunkId);
        chunk.setDocUuid(docUuid);
        chunk.setTenantId(tenantId);
        chunk.setKbId(kbId);
        chunk.setChunkIndex(0);
        chunk.setContent(content);
        return chunk;
    }

    /** 所有文本都映射到同一个向量：重建后的 chunk 与查询的相似度恒为 1 */
    private static final class SameVectorModel implements EmbeddingModel {
        @Override
        public Mono<double[]> embed(ContentBlock content) {
            return Mono.just(new double[] {1, 0, 0, 0});
        }

        @Override
        public String getModelName() {
            return "same-vector";
        }

        @Override
        public int getDimensions() {
            return 4;
        }
    }

    // ==================== getFormat（private 方法反射测试） ====================

    @Test
    void getFormatRecognizesExtensions() throws Exception {
        Method method = KnowledgeServiceImpl.class.getDeclaredMethod("getFormat", String.class);
        method.setAccessible(true);

        assertThat(method.invoke(service, "doc.pdf")).isEqualTo("pdf");
        assertThat(method.invoke(service, "doc.PDF")).isEqualTo("pdf");
        assertThat(method.invoke(service, "doc.docx")).isEqualTo("docx");
        assertThat(method.invoke(service, "doc.doc")).isEqualTo("doc");
        assertThat(method.invoke(service, "doc.md")).isEqualTo("md");
        assertThat(method.invoke(service, "doc.txt")).isEqualTo("txt");
        assertThat(method.invoke(service, "unknown.xyz")).isEqualTo("txt");
        assertThat(method.invoke(service, (Object) null)).isEqualTo("txt");
    }

    // ==================== detectLanguage（private 方法反射测试） ====================

    @Test
    void detectLanguageRecognizesCJK() throws Exception {
        Method method = KnowledgeServiceImpl.class.getDeclaredMethod("detectLanguage", String.class);
        method.setAccessible(true);

        assertThat(method.invoke(service, "中文文档.pdf")).isEqualTo("zh");
        assertThat(method.invoke(service, "日本語.docx")).isEqualTo("zh");
        assertThat(method.invoke(service, "english.pdf")).isEqualTo("en");
        assertThat(method.invoke(service, "test-123.md")).isEqualTo("en");
        assertThat(method.invoke(service, (Object) null)).isEqualTo("auto");
    }

    @Test
    void detectLanguageEmptyStringReturnsEn() throws Exception {
        Method method = KnowledgeServiceImpl.class.getDeclaredMethod("detectLanguage", String.class);
        method.setAccessible(true);

        assertThat(method.invoke(service, "")).isEqualTo("en");
    }

    // ==================== getEmbeddingModelName（private 方法反射测试） ====================

    @Test
    void getEmbeddingModelNameReturnsDefaultWhenNoConfig() throws Exception {
        Method method = KnowledgeServiceImpl.class.getDeclaredMethod("getEmbeddingModelName");
        method.setAccessible(true);

        // ragProperties 是 mock（默认返回 null），getEmbeddingModelName 应回退为 "unknown"
        assertThat(method.invoke(service)).isEqualTo("unknown");
    }
}
