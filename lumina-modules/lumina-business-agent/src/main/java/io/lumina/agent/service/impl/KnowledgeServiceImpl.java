package io.lumina.agent.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.agentscope.core.message.TextBlock;
import io.agentscope.core.rag.Knowledge;
import io.agentscope.core.rag.model.Document;
import io.agentscope.core.rag.model.DocumentMetadata;
import io.agentscope.core.rag.model.RetrieveConfig;
import io.agentscope.core.rag.reader.PDFReader;
import io.agentscope.core.rag.reader.ReaderInput;
import io.agentscope.core.rag.reader.SplitStrategy;
import io.agentscope.core.rag.reader.TextReader;
import io.agentscope.core.rag.reader.WordReader;
import io.agentscope.core.rag.store.InMemoryStore;
import io.agentscope.core.rag.store.VDBStoreBase;
import io.lumina.agent.infrastructure.entity.KnowledgeChunkDO;
import io.lumina.agent.infrastructure.entity.KnowledgeDocumentDO;
import io.lumina.agent.infrastructure.mapper.KnowledgeChunkMapper;
import io.lumina.agent.infrastructure.mapper.KnowledgeDocumentMapper;
import io.lumina.agent.mq.DocumentIngestMessage;
import io.lumina.agent.rag.ScopedRetrieval;
import io.lumina.agent.service.KnowledgeService;
import io.lumina.common.core.BaseContext;
import io.lumina.common.core.ErrorCode;
import io.lumina.common.core.PageResult;
import io.lumina.common.exception.BusinessException;
import io.lumina.framework.config.RocketMQConfig;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;
import org.apache.rocketmq.spring.core.RocketMQTemplate;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;

/**
 * 知识文档的入库、检索与删除
 *
 * <p>入库同时写三处：向量库（检索用）、MySQL 的 chunk 原文（混合检索的关键词路用）、文档记录。
 * 删除时三处一起删；内存向量库重启会丢，启动时按 chunk 原文重建（{@link #restoreInMemoryIndex()}）
 *
 * @author Lumina Team
 * @since 3.3.0
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class KnowledgeServiceImpl implements KnowledgeService {

    /** 重建内存向量索引时每批向量化的 chunk 数 */
    private static final int RESTORE_BATCH_SIZE = 32;

    /** 按文档 uuid 分页取 / 删 chunk 时每页的文档数 */
    private static final int UUID_PAGE_SIZE = 500;

    private final KnowledgeDocumentMapper documentMapper;
    private final ObjectMapper objectMapper;

    @Autowired(required = false)
    private Knowledge knowledge;

    @Autowired(required = false)
    private VDBStoreBase embeddingStore;

    @Autowired(required = false)
    private KnowledgeChunkMapper chunkMapper;

    @Autowired(required = false)
    private RocketMQTemplate rocketMQTemplate;

    @Autowired(required = false)
    private io.lumina.agent.config.RagProperties ragProperties;

    @Autowired(required = false)
    private io.lumina.agent.rag.PdfOcrProcessor pdfOcrProcessor;

    @Autowired(required = false)
    private io.lumina.agent.infrastructure.mapper.KnowledgeBaseMapper knowledgeBaseMapper;

    @Value("${lumina.rag.reader.chunk-size:512}")
    private int chunkSize;

    @Value("${lumina.rag.reader.overlap:50}")
    private int overlap;

    @Value("${lumina.rag.retrieve.score-threshold:0.3}")
    private double scoreThreshold;

    @Value("${lumina.rag.storage-path:./data/knowledge}")
    private String storagePath;

    @Override
    public String uploadDocument(MultipartFile file, Long agentId, Long kbId) {
        // 没有向量模型时三条入库路径都会"跳过向量化、照样记成功"：文档显示已完成，检索却什么都搜不到——宁可当场报错
        requireKnowledge();
        String filename = file.getOriginalFilename();
        String format = getFormat(filename);
        String uuid = UUID.randomUUID().toString().replace("-", "");

        log.info("上传知识文档: filename={}, format={}, size={}, kbId={}", filename, format, file.getSize(), kbId);

        Long tenantId = BaseContext.getTenantId() != null ? BaseContext.getTenantId() : 0L;

        // 从知识库配置读取分块策略（KB 配置优先，null 回退全局默认）
        int effectiveChunkSize = chunkSize;
        int effectiveOverlap = overlap;
        String effectiveSplitStrategy = null; // null 让 consumer 用全局默认
        if (knowledgeBaseMapper != null && kbId != null) {
            io.lumina.agent.infrastructure.entity.KnowledgeBaseDO kb = knowledgeBaseMapper.selectById(kbId);
            if (kb != null) {
                if (kb.getChunkSize() != null) effectiveChunkSize = kb.getChunkSize();
                if (kb.getOverlap() != null) effectiveOverlap = kb.getOverlap();
                effectiveSplitStrategy = kb.getSplitStrategy();
                log.info("使用知识库分块配置: kbId={}, chunkSize={}, overlap={}, strategy={}",
                        kbId, effectiveChunkSize, effectiveOverlap, effectiveSplitStrategy);
            }
        }

        if (rocketMQTemplate != null) {
            return uploadAsync(file, agentId, kbId, filename, format, uuid, tenantId,
                    effectiveChunkSize, effectiveOverlap, effectiveSplitStrategy);
        } else {
            log.info("RocketMQ 不可用，降级为同步处理");
            return uploadSync(file, agentId, kbId, filename, format, uuid, tenantId,
                    effectiveChunkSize, effectiveOverlap, effectiveSplitStrategy);
        }
    }

    /**
     * 异步上传：保存文件 → 创建 PENDING 记录 → 发送 MQ 消息 → 立即返回
     */
    private String uploadAsync(MultipartFile file, Long agentId, Long kbId, String filename,
                               String format, String uuid, Long tenantId,
                               int effectiveChunkSize, int effectiveOverlap, String effectiveSplitStrategy) {
        try {
            Path storageDir = Path.of(storagePath);
            Files.createDirectories(storageDir);
            Path destFile = storageDir.resolve(uuid + "_" + filename);
            file.transferTo(destFile.toFile());

            KnowledgeDocumentDO doc = new KnowledgeDocumentDO();
            doc.setDocumentUuid(uuid);
            doc.setTenantId(tenantId);
            doc.setAgentId(agentId);
            doc.setKbId(kbId);
            doc.setTitle(filename);
            doc.setFormat(format);
            doc.setFileSize(file.getSize());
            doc.setLanguage(detectLanguage(filename));
            doc.setEmbeddingModel(getEmbeddingModelName());
            doc.setStatus(0);
            documentMapper.insert(doc);

            DocumentIngestMessage msg = new DocumentIngestMessage(
                    uuid, destFile.toAbsolutePath().toString(), format,
                    agentId, tenantId, kbId, effectiveChunkSize, effectiveOverlap, effectiveSplitStrategy);

            rocketMQTemplate.convertAndSend(RocketMQConfig.TOPIC_KNOWLEDGE_INGEST, msg);

            log.info("文档已提交异步处理: uuid={}", uuid);
            return uuid;

        } catch (Exception e) {
            log.error("文档上传失败: {}", filename, e);
            throw new BusinessException(ErrorCode.FILE_UPLOAD_FAILED, "文档上传失败: " + e.getMessage(), e);
        }
    }

    /**
     * 同步上传（降级模式，RocketMQ 不可用时使用）
     */
    private String uploadSync(MultipartFile file, Long agentId, Long kbId, String filename,
                              String format, String uuid, Long tenantId,
                              int effectiveChunkSize, int effectiveOverlap, String effectiveSplitStrategy) {
        Path tempFile = null;
        try {
            tempFile = Files.createTempFile("lumina_rag_", "_" + filename);
            file.transferTo(tempFile.toFile());

            // 分块策略：KB 配置优先，null 回退全局
            io.agentscope.core.rag.reader.SplitStrategy strategy = effectiveSplitStrategy != null
                    ? io.agentscope.core.rag.reader.SplitStrategy.valueOf(effectiveSplitStrategy)
                    : getSplitStrategy();

            List<Document> docs;
            ReaderInput input = ReaderInput.fromPath(tempFile);

            switch (format) {
                case "pdf":
                    docs = new PDFReader(effectiveChunkSize, strategy, effectiveOverlap).read(input).block();
                    break;
                case "doc":
                case "docx":
                    docs = new WordReader(effectiveChunkSize, strategy, effectiveOverlap,
                            false, true, io.agentscope.core.rag.reader.TableFormat.MARKDOWN).read(input).block();
                    break;
                default:
                    // TextReader 需要文件内容（fromFile），fromPath 会把路径串当正文入库
                    docs = new TextReader(effectiveChunkSize, strategy, effectiveOverlap)
                            .read(ReaderInput.fromFile(tempFile)).block();
            }

            // 扫描件检测：PDF 解析后无任何文本内容（扫描件/图片型 PDF 无可提取文本层）
            if ((docs == null || docs.isEmpty()) && "pdf".equalsIgnoreCase(format)) {
                log.warn("PDF 文档无可提取文本（疑似扫描件），尝试 OCR: uuid={}, file={}", uuid, filename);

                // 尝试 OCR 识别（tempFile 此时仍存在）
                if (pdfOcrProcessor != null) {
                    String ocrText = pdfOcrProcessor.processPdf(tempFile);
                    if (!ocrText.isBlank()) {
                        // OCR 成功，将文本写入临时文件走 TextReader 分块
                        java.nio.file.Path ocrTempFile = null;
                        try {
                            ocrTempFile = java.nio.file.Files.createTempFile("lumina_ocr_", ".txt");
                            java.nio.file.Files.writeString(ocrTempFile, ocrText);
                            docs = new TextReader(effectiveChunkSize, strategy, effectiveOverlap)
                                    .read(ReaderInput.fromFile(ocrTempFile)).block();
                            log.info("OCR 识别成功: file={}, textLen={}", filename, ocrText.length());
                        } finally {
                            if (ocrTempFile != null) {
                                try { java.nio.file.Files.deleteIfExists(ocrTempFile); } catch (Exception ignored) {}
                            }
                        }
                    }
                }

                // OCR 后仍为空 → 抛异常
                if (docs == null || docs.isEmpty()) {
                    throw new BusinessException(ErrorCode.FILE_UPLOAD_FAILED,
                            "文档 " + filename + " 似乎是扫描件或图片型 PDF，无法提取文本。"
                                    + "请上传可复制文字的电子版 PDF。");
                }
            }

            if (docs != null && !docs.isEmpty()) {
                // 多租户隔离：在 ingest 时把 tenant_id/kb_id 写入每个 doc 的 payload，
                // 这样 QdrantRestStore.doAdd 才能把它们落到 Qdrant point payload，
                // doSearch 才能用 filter.must[].tenant_id 做隔离过滤。
                stampTenantAndKb(docs, tenantId, kbId);
                knowledge.addDocuments(docs).block();
            }

            List<String> vectorDocIds = new ArrayList<>();
            if (docs != null) {
                for (Document d : docs) {
                    if (d.getId() != null) {
                        vectorDocIds.add(d.getId());
                    }
                }
            }

            KnowledgeDocumentDO doc = new KnowledgeDocumentDO();
            doc.setDocumentUuid(uuid);
            doc.setTenantId(tenantId);
            doc.setAgentId(agentId);
            doc.setKbId(kbId);
            doc.setTitle(filename);
            doc.setFormat(format);
            doc.setChunkCount(docs != null ? docs.size() : 0);
            doc.setVectorDocIds(objectMapper.writeValueAsString(vectorDocIds));
            doc.setFileSize(file.getSize());
            doc.setLanguage(detectLanguage(filename));
            doc.setEmbeddingModel(getEmbeddingModelName());
            doc.setStatus(1);
            documentMapper.insert(doc);

            // 双写 chunk 原文到 MySQL（混合检索关键词路数据源）
            saveChunksToMysql(docs, uuid, tenantId, kbId);

            log.info("文档同步入库成功: uuid={}, chunks={}", uuid, docs != null ? docs.size() : 0);
            return uuid;

        } catch (Exception e) {
            log.error("文档入库失败: {}", filename, e);
            throw new BusinessException(ErrorCode.FILE_UPLOAD_FAILED, "文档处理失败: " + e.getMessage(), e);
        } finally {
            // 确保临时文件在任何路径下都被清理
            if (tempFile != null) {
                try { Files.deleteIfExists(tempFile); } catch (Exception ignored) {}
            }
        }
    }

    @Override
    public String ingestText(String title, String content, Long kbId) {
        if (content == null || content.isBlank()) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "入库文本为空");
        }
        if (kbId == null) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "目标知识库不能为空");
        }
        requireKnowledge();
        Long tenantId = BaseContext.getTenantId() != null ? BaseContext.getTenantId() : 0L;
        String uuid = UUID.randomUUID().toString().replace("-", "");

        // KB 级分块配置优先，与文件上传路径一致
        int effectiveChunkSize = chunkSize;
        int effectiveOverlap = overlap;
        io.agentscope.core.rag.reader.SplitStrategy strategy = getSplitStrategy();
        if (knowledgeBaseMapper != null) {
            io.lumina.agent.infrastructure.entity.KnowledgeBaseDO kb = knowledgeBaseMapper.selectById(kbId);
            if (kb == null) {
                throw new BusinessException(ErrorCode.NOT_FOUND, "目标知识库不存在: " + kbId);
            }
            if (kb.getChunkSize() != null) effectiveChunkSize = kb.getChunkSize();
            if (kb.getOverlap() != null) effectiveOverlap = kb.getOverlap();
            if (kb.getSplitStrategy() != null) {
                try {
                    strategy = SplitStrategy.valueOf(kb.getSplitStrategy().toUpperCase());
                } catch (IllegalArgumentException ignored) {
                }
            }
        }

        Path tempFile = null;
        try {
            tempFile = Files.createTempFile("lumina_deposit_", ".txt");
            Files.writeString(tempFile, content);
            // fromFile 读入内容（fromPath 会把路径串当正文分块入库）
            List<Document> docs = new TextReader(effectiveChunkSize, strategy, effectiveOverlap)
                    .read(ReaderInput.fromFile(tempFile)).block();
            if (docs == null || docs.isEmpty()) {
                throw new BusinessException(ErrorCode.BAD_REQUEST, "文本分块结果为空，无法入库");
            }

            stampTenantAndKb(docs, tenantId, kbId);
            knowledge.addDocuments(docs).block();

            List<String> vectorDocIds = new ArrayList<>();
            for (Document d : docs) {
                if (d.getId() != null) {
                    vectorDocIds.add(d.getId());
                }
            }

            KnowledgeDocumentDO doc = new KnowledgeDocumentDO();
            doc.setDocumentUuid(uuid);
            doc.setTenantId(tenantId);
            doc.setAgentId(null);
            doc.setKbId(kbId);
            doc.setTitle(title);
            doc.setFormat("txt");
            doc.setChunkCount(docs.size());
            doc.setVectorDocIds(objectMapper.writeValueAsString(vectorDocIds));
            doc.setFileSize((long) content.getBytes(java.nio.charset.StandardCharsets.UTF_8).length);
            doc.setLanguage(detectLanguage(content));
            doc.setEmbeddingModel(getEmbeddingModelName());
            doc.setStatus(1);
            documentMapper.insert(doc);

            saveChunksToMysql(docs, uuid, tenantId, kbId);

            log.info("文本入库成功（知识沉淀）: uuid={}, kbId={}, title={}, chunks={}",
                    uuid, kbId, title, docs.size());
            return uuid;
        } catch (BusinessException e) {
            throw e;
        } catch (Exception e) {
            log.error("文本入库失败: title={}", title, e);
            throw new BusinessException(ErrorCode.INTERNAL_ERROR, "文本入库失败: " + e.getMessage());
        } finally {
            if (tempFile != null) {
                try { Files.deleteIfExists(tempFile); } catch (Exception ignored) {}
            }
        }
    }

    /**
     * 双写 chunk 原文到 MySQL（混合检索关键词路数据源）
     *
     * <p>当 chunkMapper 可用（混合检索启用）时，将每个 chunk 的原文写入 lumina_knowledge_chunk 表，
     * 支持后续 MySQL FULLTEXT 关键词检索。失败仅记录日志，不影响主入库流程。
     *
     * @since 3.3.0
     */
    private void saveChunksToMysql(List<Document> docs, String docUuid, Long tenantId, Long kbId) {
        if (chunkMapper == null || docs == null || docs.isEmpty()) {
            return;
        }
        try {
            for (int i = 0; i < docs.size(); i++) {
                Document d = docs.get(i);
                String content = d.getMetadata() != null ? d.getMetadata().getContentText() : null;
                if (content == null || content.isBlank()) {
                    continue;
                }
                io.lumina.agent.infrastructure.entity.KnowledgeChunkDO chunk =
                        new io.lumina.agent.infrastructure.entity.KnowledgeChunkDO();
                chunk.setChunkId(d.getId() != null ? d.getId() : docUuid + "_chunk_" + i);
                chunk.setDocUuid(docUuid);
                chunk.setKbId(kbId);
                chunk.setTenantId(tenantId != null ? tenantId : 0L);
                chunk.setContent(content);
                chunk.setChunkIndex(i);
                chunk.setVectorDocId(d.getId());
                chunkMapper.insert(chunk);
            }
            log.debug("chunk 原文双写 MySQL 成功: docUuid={}, chunks={}", docUuid, docs.size());
        } catch (Exception e) {
            log.warn("chunk 原文双写 MySQL 失败（不影响向量入库）: docUuid={}, error={}", docUuid, e.getMessage());
        }
    }

    @Override
    public KnowledgeDocumentDO getDocumentStatus(String uuid) {
        Long tenantId = BaseContext.getTenantId() != null ? BaseContext.getTenantId() : 0L;
        LambdaQueryWrapper<KnowledgeDocumentDO> wrapper = new LambdaQueryWrapper<>();
        wrapper.eq(KnowledgeDocumentDO::getDocumentUuid, uuid);
        wrapper.eq(KnowledgeDocumentDO::getTenantId, tenantId);
        wrapper.select(KnowledgeDocumentDO::getDocumentUuid, KnowledgeDocumentDO::getTitle,
                KnowledgeDocumentDO::getStatus, KnowledgeDocumentDO::getChunkCount,
                KnowledgeDocumentDO::getFileSize, KnowledgeDocumentDO::getCreateTime);
        return documentMapper.selectOne(wrapper);
    }

    @Override
    public PageResult<KnowledgeDocumentDO> listDocuments(Long agentId, Long kbId, Integer pageNum, Integer pageSize) {
        Long tenantId = BaseContext.getTenantId();
        LambdaQueryWrapper<KnowledgeDocumentDO> wrapper = new LambdaQueryWrapper<>();
        wrapper.eq(KnowledgeDocumentDO::getTenantId, tenantId != null ? tenantId : 0L);
        if (agentId != null) {
            wrapper.eq(KnowledgeDocumentDO::getAgentId, agentId);
        }
        if (kbId != null) {
            wrapper.eq(KnowledgeDocumentDO::getKbId, kbId);
        }
        wrapper.orderByDesc(KnowledgeDocumentDO::getCreateTime);

        Page<KnowledgeDocumentDO> page = new Page<>(pageNum, pageSize);
        Page<KnowledgeDocumentDO> result = documentMapper.selectPage(page, wrapper);

        PageResult<KnowledgeDocumentDO> pr = new PageResult<>();
        pr.setList(result.getRecords());
        pr.setTotal(result.getTotal());
        pr.setPageNum(pageNum);
        pr.setPageSize(pageSize);
        pr.setPages((int) result.getPages());
        return pr;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void deleteDocument(String uuid) {
        Long tenantId = BaseContext.getTenantId() != null ? BaseContext.getTenantId() : 0L;
        LambdaQueryWrapper<KnowledgeDocumentDO> wrapper = new LambdaQueryWrapper<>();
        wrapper.eq(KnowledgeDocumentDO::getDocumentUuid, uuid);
        wrapper.eq(KnowledgeDocumentDO::getTenantId, tenantId);
        KnowledgeDocumentDO doc = documentMapper.selectOne(wrapper);
        if (doc == null) return;

        removeVectorDocuments(doc.getVectorDocIds());

        documentMapper.deleteById(doc.getDocumentId());
        // chunk 原文也要删：关键词路只按租户过滤，留着就会被搜出来（混合检索时已删除的内容照样命中）
        deleteChunksOfDocument(uuid);
        log.info("文档已删除: uuid={}", uuid);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public int deleteDocumentsOfKnowledgeBase(Long kbId) {
        Long tenantId = BaseContext.getTenantId() != null ? BaseContext.getTenantId() : 0L;
        List<KnowledgeDocumentDO> docs = documentMapper.selectList(new LambdaQueryWrapper<KnowledgeDocumentDO>()
                .eq(KnowledgeDocumentDO::getKbId, kbId)
                .eq(KnowledgeDocumentDO::getTenantId, tenantId));
        for (KnowledgeDocumentDO doc : docs) {
            removeVectorDocuments(doc.getVectorDocIds());
            documentMapper.deleteById(doc.getDocumentId());
            deleteChunksOfDocument(doc.getDocumentUuid());
        }
        return docs.size();
    }

    @Override
    public int purgeOrphanDocuments() {
        int purged = 0;
        try {
            List<KnowledgeDocumentDO> orphans = documentMapper.selectOrphanDocuments();
            if (orphans != null) {
                for (KnowledgeDocumentDO doc : orphans) {
                    try {
                        removeVectorDocuments(doc.getVectorDocIds());
                        documentMapper.markDeleted(doc.getDocumentUuid());
                        purged++;
                    } catch (Exception e) {
                        log.error("清理孤儿知识文档失败: uuid={}, kbId={}", doc.getDocumentUuid(), doc.getKbId(), e);
                    }
                }
                if (purged > 0) {
                    log.warn("已清理所属知识库被删除后留下的知识文档: documents={}", purged);
                }
            }
        } catch (Exception e) {
            log.warn("查询孤儿知识文档失败（跳过清理）: {}", e.getMessage());
        }
        // 文档标记删除之后再清它们留下的 chunk 原文（也顺带清掉之前删除文档时没清的）
        deleteChunksOfDeletedDocuments();
        return purged;
    }

    /** 清掉已删除文档留下的 chunk 原文；文档表与 chunk 表的 uuid 列排序规则不同，不能在 SQL 里关联，查出来分页删 */
    private int deleteChunksOfDeletedDocuments() {
        if (chunkMapper == null) {
            return 0;
        }
        int chunks = 0;
        try {
            List<String> deletedUuids = documentMapper.selectDeletedDocumentUuids();
            for (List<String> part : partition(deletedUuids, UUID_PAGE_SIZE)) {
                chunks += chunkMapper.deleteChunksOfDocuments(part);
            }
        } catch (Exception e) {
            log.warn("清理已删除文档的 chunk 原文失败（下次启动再试）: {}", e.getMessage());
        }
        if (chunks > 0) {
            log.warn("已清理已删除文档留下的 chunk 原文: chunks={}", chunks);
        }
        return chunks;
    }

    @Override
    public int restoreInMemoryIndex() {
        if (knowledge == null || !(embeddingStore instanceof InMemoryStore)) {
            return 0;
        }
        if (chunkMapper == null || ragProperties == null) {
            return 0;
        }
        long start = System.currentTimeMillis();
        List<KnowledgeChunkDO> chunks;
        try {
            // 文档表与 chunk 表的 uuid 列排序规则不同，不能在 SQL 里 JOIN：先取文档 uuid，再分页取 chunk
            chunks = new ArrayList<>();
            List<String> docUuids = documentMapper.selectLiveDocumentUuidsByEmbeddingModel(getEmbeddingModelName());
            for (List<String> part : partition(docUuids, UUID_PAGE_SIZE)) {
                chunks.addAll(chunkMapper.selectChunksOfDocuments(part));
            }
        } catch (Exception e) {
            log.error("读取待重建的知识 chunk 失败，内存向量索引为空（检索不到任何知识）", e);
            return 0;
        }
        if (chunks == null || chunks.isEmpty()) {
            log.info("内存向量索引：没有需要重建的 chunk（模型 {}）", getEmbeddingModelName());
            return 0;
        }
        int restored = 0;
        int failed = 0;
        Map<String, List<String>> idsByDocument = new LinkedHashMap<>();
        // 分批向量化：一批失败只影响这一批
        for (List<KnowledgeChunkDO> batch : partition(chunks, RESTORE_BATCH_SIZE)) {
            List<Document> docs = new ArrayList<>();
            for (KnowledgeChunkDO chunk : batch) {
                DocumentMetadata.Builder meta = DocumentMetadata.builder()
                        .content(TextBlock.builder().text(chunk.getContent()).build())
                        .docId(chunk.getDocUuid())
                        .chunkId(chunk.getChunkId())
                        .addPayload("tenant_id", chunk.getTenantId() != null ? chunk.getTenantId() : 0L);
                if (chunk.getKbId() != null) {
                    meta.addPayload("kb_id", chunk.getKbId());
                }
                docs.add(new Document(meta.build()));
            }
            try {
                knowledge.addDocuments(docs).block();
            } catch (Exception e) {
                failed += batch.size();
                log.error("重建内存向量索引：一批 chunk 向量化失败（{} 个），这些 chunk 检索不到", batch.size(), e);
                continue;
            }
            // 向量库里的 id 由内容派生，重建后与入库时不同：回写，之后删除文档 / 知识库才找得到向量
            for (int i = 0; i < batch.size(); i++) {
                KnowledgeChunkDO chunk = batch.get(i);
                String vectorDocId = docs.get(i).getId();
                chunkMapper.updateVectorDocId(chunk.getChunkId(), vectorDocId);
                idsByDocument.computeIfAbsent(chunk.getDocUuid(), k -> new ArrayList<>()).add(vectorDocId);
            }
            restored += batch.size();
        }
        for (Map.Entry<String, List<String>> entry : idsByDocument.entrySet()) {
            try {
                documentMapper.updateVectorDocIds(entry.getKey(), objectMapper.writeValueAsString(entry.getValue()));
            } catch (Exception e) {
                log.error("回写文档的向量 id 列表失败（删除这份文档时清不掉向量）: docUuid={}", entry.getKey(), e);
            }
        }
        log.info("内存向量索引重建完成: 模型={}, chunks={}, 失败={}, 耗时 {}ms",
                getEmbeddingModelName(), restored, failed, System.currentTimeMillis() - start);
        return restored;
    }

    private void deleteChunksOfDocument(String docUuid) {
        if (chunkMapper == null) {
            return;
        }
        try {
            chunkMapper.delete(new LambdaQueryWrapper<KnowledgeChunkDO>().eq(KnowledgeChunkDO::getDocUuid, docUuid));
        } catch (Exception e) {
            // 与入库时一致：chunk 原文是关键词路的副本，删不掉只记日志（下次启动会按"文档已删除"再清一遍）
            log.warn("删除 chunk 原文失败（下次启动清理）: docUuid={}, error={}", docUuid, e.getMessage());
        }
    }

    private static <T> List<List<T>> partition(List<T> list, int size) {
        List<List<T>> parts = new ArrayList<>();
        if (list == null) {
            return parts;
        }
        for (int i = 0; i < list.size(); i += size) {
            parts.add(list.subList(i, Math.min(i + size, list.size())));
        }
        return parts;
    }

    /** 范围过滤前的候选数（RAG 配置没加载到时用默认值） */
    private int retrievePoolSize() {
        return ragProperties != null && ragProperties.getRetrieve() != null
                ? ragProperties.getRetrieve().getPoolSize() : ScopedRetrieval.DEFAULT_POOL_SIZE;
    }

    private static boolean sameTenant(Document doc, Long tenantId) {
        // stampTenantAndKb / 重建写入的 payload 键为 tenant_id（snake_case）
        Object docTenantId = doc.getPayloadValue("tenant_id");
        return docTenantId == null || String.valueOf(tenantId).equals(String.valueOf(docTenantId));
    }

    /** 知识库功能没启用（没有向量模型）：入库三条路径都会"跳过向量化、照样记成功"，文档显示已完成却检索不到——当场报错 */
    private void requireKnowledge() {
        if (knowledge == null) {
            throw new BusinessException(ErrorCode.RAG_NOT_ENABLED,
                    "知识库功能未启用：设置 RAG_ENABLED=true 并配置向量模型（RAG_EMBEDDING_*）后重启");
        }
    }

    /**
     * 删除向量数据；任一向量删除失败即抛异常中止，避免 MySQL 记录被删后留下孤儿向量
     */
    private void removeVectorDocuments(String vectorDocIdsJson) {
        if (embeddingStore == null || vectorDocIdsJson == null || vectorDocIdsJson.isBlank()) {
            return;
        }
        List<String> ids;
        try {
            ids = objectMapper.readValue(vectorDocIdsJson, new TypeReference<List<String>>() {});
        } catch (Exception e) {
            log.warn("解析向量文档ID列表失败: {}", vectorDocIdsJson, e);
            return;
        }
        // 内存向量库的 delete 返回 false 只说明这个 id 不在库里（重启后索引还没重建 / 重建后 id 变了）；Qdrant 返回 false 才是失败
        boolean absentIsOk = embeddingStore instanceof InMemoryStore;
        for (String id : ids) {
            try {
                Boolean ok = embeddingStore.delete(id).block();
                if (Boolean.TRUE.equals(ok)) {
                    log.info("向量文档已删除: id={}", id);
                } else if (absentIsOk) {
                    log.debug("向量文档不在内存向量库里，跳过: id={}", id);
                } else {
                    log.error("删除向量数据失败（Qdrant 返回失败），中止删除: id={}", id);
                    throw new BusinessException(ErrorCode.INTERNAL_ERROR,
                            "删除知识库文档失败（向量数据清理失败），请重试或联系管理员");
                }
            } catch (BusinessException be) {
                throw be;
            } catch (Exception e) {
                log.error("删除向量数据失败，中止删除: id={}", id, e);
                throw new BusinessException(ErrorCode.INTERNAL_ERROR,
                        "删除知识库文档失败（向量数据清理失败），请重试或联系管理员", e);
            }
        }
    }

    @Override
    public List<Map<String, Object>> search(String query, int limit) {
        if (knowledge == null) {
            return Collections.emptyList();
        }
        Long tenantId = BaseContext.getTenantId() != null ? BaseContext.getTenantId() : 0L;
        RetrieveConfig config = RetrieveConfig.builder().limit(Math.max(1, limit)).scoreThreshold(scoreThreshold).build();
        // 先按候选池取、再按租户过滤、截回 limit：直接按 limit 取，前几个候选若是别的租户里相近的片段，过滤后就不剩几个了（见 ScopedRetrieval）
        List<Document> results = ScopedRetrieval.retrieve(knowledge, query, config, retrievePoolSize(),
                doc -> sameTenant(doc, tenantId)).block();

        if (results == null) return Collections.emptyList();

        List<Map<String, Object>> list = new ArrayList<>();
        for (Document doc : results) {
            Map<String, Object> item = new LinkedHashMap<>();
            // 检索结果的 content 在 metadata.content（TextBlock），payload 中不含（写入侧保留字段）
            String contentText = doc.getMetadata() != null ? doc.getMetadata().getContentText() : null;
            item.put("content", contentText != null ? contentText : "");
            item.put("score", doc.getScore());
            item.put("metadata", doc.getMetadata());
            list.add(item);
        }
        return list;
    }

    private io.agentscope.core.rag.reader.SplitStrategy getSplitStrategy() {
        if (ragProperties != null && ragProperties.getReader() != null) {
            String strategy = ragProperties.getReader().getSplitStrategy();
            if (strategy != null) {
                try {
                    return io.agentscope.core.rag.reader.SplitStrategy.valueOf(strategy.toUpperCase());
                } catch (IllegalArgumentException ignored) {}
            }
        }
        return SplitStrategy.PARAGRAPH;
    }

    private String getFormat(String filename) {
        if (filename == null) return "txt";
        String lower = filename.toLowerCase();
        if (lower.endsWith(".pdf")) return "pdf";
        if (lower.endsWith(".doc")) return "doc";
        if (lower.endsWith(".docx")) return "docx";
        if (lower.endsWith(".md")) return "md";
        return "txt";
    }

    /**
     * 简单语言检测：文件名含 CJK 字符判定为中文
     */
    private String detectLanguage(String text) {
        if (text == null) return "auto";
        for (int i = 0; i < text.length(); i++) {
            char ch = text.charAt(i);
            if ((ch >= '\u4E00' && ch <= '\u9FFF') || (ch >= '\u3040' && ch <= '\u30FF')) {
                return "zh";
            }
        }
        return "en";
    }

    /**
     * 获取当前配置的 Embedding 模型名称
     */
    private String getEmbeddingModelName() {
        if (ragProperties != null && ragProperties.getEmbedding() != null) {
            return ragProperties.getEmbedding().getModel();
        }
        return "unknown";
    }

    /**
     * 在 ingest 时把 tenant_id / kb_id 写入每个 doc 的 payload。
     *
     * <p>多租户隔离的关键：QdrantRestStore.doAdd 会从 doc payload 取这两个值写到 Qdrant point 的 payload，
     * doSearch 再用 filter.must[].tenant_id 做下推过滤。不调用本方法会导致向量层无法区分租户，
     * 与关键词路（已用 MySQL WHERE tenant_id 过滤）形成隔离断层。
     *
     * <p><b>实现说明</b>：{@link DocumentMetadata#getPayload()} 返回的是
     * {@code Collections.unmodifiableMap} 包装的视图（直接 put 会抛 UnsupportedOperationException），
     * 且 {@code DocumentMetadata.payload} 字段是 final——只能通过反射替换内部 Map。
     * 这是 AgentScope SDK 1.0.7 的设计限制，升级 SDK 时需重新评估。
     */
    private void stampTenantAndKb(List<Document> docs, Long tenantId, Long kbId) {
        if (docs == null || docs.isEmpty()) {
            return;
        }
        long effectiveTenantId = tenantId != null ? tenantId : 0L;
        for (Document d : docs) {
            if (d.getMetadata() == null) {
                continue;
            }
            // 原有 payload 是 unmodifiableMap，复制到可变 Map 再加 tenant/kb，反射替换回 metadata
            Map<String, Object> mutable = new java.util.HashMap<>(d.getMetadata().getPayload());
            mutable.put("tenant_id", effectiveTenantId);
            if (kbId != null) {
                mutable.put("kb_id", kbId);
            }
            try {
                java.lang.reflect.Field f = d.getMetadata().getClass().getDeclaredField("payload");
                f.setAccessible(true);
                f.set(d.getMetadata(), mutable);
            } catch (Exception e) {
                // 反射失败不中断——QdrantRestStore.doAdd 会 fallback 到 BaseContext.getTenantId()
                log.warn("反射替换 DocumentMetadata.payload 失败（向量层将 fallback 到 BaseContext）: {}", e.getMessage());
            }
        }
    }
}
