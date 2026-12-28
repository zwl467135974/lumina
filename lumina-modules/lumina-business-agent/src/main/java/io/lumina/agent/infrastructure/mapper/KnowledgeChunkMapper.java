package io.lumina.agent.infrastructure.mapper;

import com.baomidou.mybatisplus.annotation.InterceptorIgnore;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import io.lumina.agent.infrastructure.entity.KnowledgeChunkDO;
import org.apache.ibatis.annotations.Delete;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.util.List;

/**
 * 知识库 chunk Mapper（全文检索）
 *
 * @author Lumina Team
 * @since 3.3.0
 */
@Mapper
public interface KnowledgeChunkMapper extends BaseMapper<KnowledgeChunkDO> {

    /**
     * MySQL FULLTEXT 全文检索（ngram 分词，支持中文）
     *
     * @param query    搜索关键词
     * @param tenantId 租户 ID
     * @param kbId     知识库 ID（null 则不限）
     * @param limit    返回条数
     * @return 匹配的 chunk 列表
     */
    @Select("""
            <script>
            SELECT * FROM lumina_knowledge_chunk
            WHERE tenant_id = #{tenantId}
            <if test="kbId != null"> AND kb_id = #{kbId} </if>
            AND MATCH(content) AGAINST(#{query} IN NATURAL LANGUAGE MODE)
            ORDER BY MATCH(content) AGAINST(#{query} IN NATURAL LANGUAGE MODE) DESC
            LIMIT #{limit}
            </script>
            """)
    List<KnowledgeChunkDO> fulltextSearch(@Param("query") String query,
                                           @Param("tenantId") Long tenantId,
                                           @Param("kbId") Long kbId,
                                           @Param("limit") int limit);

    /**
     * 启动时重建内存向量索引用的读（跨租户；启动线程上没有租户上下文，跳过租户插件）。
     *
     * <p>文档 uuid 由调用方分页给进来，不在这里 JOIN 文档表：两张表的字符串列排序规则不同
     * （文档表 utf8mb4_unicode_ci、chunk 表 utf8mb4_0900_ai_ci），跨表比较字符串会报 "Illegal mix of collations"。
     * 所属知识库已经删掉的 chunk 不要（kb_id 为空的历史数据照取）
     *
     * @param docUuids 文档 uuid（一页）
     */
    @InterceptorIgnore(tenantLine = "true")
    @Select("""
            <script>
            SELECT c.* FROM lumina_knowledge_chunk c
            LEFT JOIN lumina_knowledge_base k ON k.id = c.kb_id
            WHERE c.doc_uuid IN
            <foreach collection="docUuids" item="uuid" open="(" separator="," close=")">#{uuid}</foreach>
              AND (c.kb_id IS NULL OR k.is_deleted = 0)
            ORDER BY c.id
            </script>
            """)
    List<KnowledgeChunkDO> selectChunksOfDocuments(@Param("docUuids") List<String> docUuids);

    /**
     * 重建后回写 chunk 在向量库里的新 id（跨租户，同上）
     */
    @InterceptorIgnore(tenantLine = "true")
    @Update("UPDATE lumina_knowledge_chunk SET vector_doc_id = #{vectorDocId} WHERE chunk_id = #{chunkId}")
    int updateVectorDocId(@Param("chunkId") String chunkId, @Param("vectorDocId") String vectorDocId);

    /**
     * 删掉给定文档的 chunk 原文（跨租户，同上；用于清已删除文档留下的 chunk——关键词检索只按租户过滤，这些行不删就会被搜出来）
     *
     * @param docUuids 文档 uuid（一页）
     */
    @InterceptorIgnore(tenantLine = "true")
    @Delete("""
            <script>
            DELETE FROM lumina_knowledge_chunk WHERE doc_uuid IN
            <foreach collection="docUuids" item="uuid" open="(" separator="," close=")">#{uuid}</foreach>
            </script>
            """)
    int deleteChunksOfDocuments(@Param("docUuids") List<String> docUuids);
}
