package io.lumina.agent.infrastructure.mapper;

import com.baomidou.mybatisplus.annotation.InterceptorIgnore;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import io.lumina.agent.infrastructure.entity.KnowledgeDocumentDO;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.util.List;

@Mapper
public interface KnowledgeDocumentMapper extends BaseMapper<KnowledgeDocumentDO> {

    /**
     * 所属知识库已经删了、自己还留着的文档（跨租户；启动线程上没有租户上下文，跳过租户插件）。
     *
     * <p>删除知识库现在会连带删文档；这里是把之前留下的补齐
     */
    @InterceptorIgnore(tenantLine = "true")
    @Select("""
            SELECT d.* FROM lumina_knowledge_document d
            LEFT JOIN lumina_knowledge_base k ON k.id = d.kb_id
            WHERE d.deleted = 0 AND d.kb_id IS NOT NULL AND (k.id IS NULL OR k.is_deleted <> 0)
            ORDER BY d.document_id
            """)
    List<KnowledgeDocumentDO> selectOrphanDocuments();

    /**
     * 重建内存向量索引后回写文档在向量库里的新 id 列表（跨租户，同上）
     */
    @InterceptorIgnore(tenantLine = "true")
    @Update("UPDATE lumina_knowledge_document SET vector_doc_ids = #{vectorDocIds} WHERE document_uuid = #{documentUuid}")
    int updateVectorDocIds(@Param("documentUuid") String documentUuid, @Param("vectorDocIds") String vectorDocIds);

    /**
     * 逻辑删除（跨租户，同上；用于清孤儿文档）
     */
    @InterceptorIgnore(tenantLine = "true")
    @Update("UPDATE lumina_knowledge_document SET deleted = 1 WHERE document_uuid = #{documentUuid}")
    int markDeleted(@Param("documentUuid") String documentUuid);

    /**
     * 用某个向量模型入库、还在用的文档 uuid（跨租户，同上）。重建索引只补这些：换了向量模型之后旧向量与新查询不可比，
     * 那些文档要重新上传，不能按新模型补回来
     */
    @InterceptorIgnore(tenantLine = "true")
    @Select("SELECT document_uuid FROM lumina_knowledge_document WHERE deleted = 0 AND embedding_model = #{embeddingModel} ORDER BY document_id")
    List<String> selectLiveDocumentUuidsByEmbeddingModel(@Param("embeddingModel") String embeddingModel);

    /**
     * 已删除文档的 uuid（跨租户，同上）：用来清它们留下的 chunk 原文。
     * 两张表的字符串列排序规则不同，不能在 SQL 里按 uuid 关联，只能查出来再按页传给 chunk 表
     */
    @InterceptorIgnore(tenantLine = "true")
    @Select("SELECT document_uuid FROM lumina_knowledge_document WHERE deleted = 1 ORDER BY document_id")
    List<String> selectDeletedDocumentUuids();
}
