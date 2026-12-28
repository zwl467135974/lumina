package io.lumina.agent.service;

import io.lumina.agent.infrastructure.entity.KnowledgeDocumentDO;
import io.lumina.common.core.PageResult;
import org.springframework.web.multipart.MultipartFile;

import java.util.List;
import java.util.Map;

public interface KnowledgeService {
    String uploadDocument(MultipartFile file, Long agentId, Long kbId);

    /**
     * 纯文本直接入库（知识沉淀审核通过后的入库路径，同步执行）
     *
     * <p>复用与文件上传一致的分块/向量化/双写管线；返回文档 uuid。
     *
     * @param title   文档标题
     * @param content 文本内容
     * @param kbId    目标知识库（分块配置按 KB 级优先）
     * @since 3.12.0
     */
    String ingestText(String title, String content, Long kbId);

    KnowledgeDocumentDO getDocumentStatus(String uuid);
    PageResult<KnowledgeDocumentDO> listDocuments(Long agentId, Long kbId, Integer pageNum, Integer pageSize);

    /**
     * 删除一份文档：向量、chunk 原文、文档记录一起删
     */
    void deleteDocument(String uuid);

    /**
     * 删除某个知识库下当前租户的全部文档（向量 + chunk 原文 + 文档记录）；删除知识库时调用
     *
     * @return 删掉的文档数
     */
    int deleteDocumentsOfKnowledgeBase(Long kbId);

    /**
     * 启动时的收尾：清掉所属知识库已经删了、自己还留着的文档（之前删除知识库不连带删文档留下的）
     *
     * @return 清掉的文档数
     */
    int purgeOrphanDocuments();

    /**
     * 内存向量库重启会丢：按 MySQL 里的 chunk 原文重新向量化。只补"用当前向量模型入库、文档与知识库都没删"的 chunk，
     * 向量库里的 id 重建后会变，回写到 chunk 与文档记录上
     *
     * @return 重建的 chunk 数（不是内存向量库、或没有可重建的 chunk 时为 0）
     */
    int restoreInMemoryIndex();

    List<Map<String, Object>> search(String query, int limit);
}
