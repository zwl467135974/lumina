package io.lumina.agent.infrastructure.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import io.lumina.agent.infrastructure.entity.AgentCredentialDO;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

/**
 * Agent 短期凭据 Mapper（管理端：签发/列表/撤销/按 Agent 批量撤销）
 *
 * @author Lumina Team
 * @since 3.15.0
 */
@Mapper
public interface AgentCredentialMapper extends BaseMapper<AgentCredentialDO> {

    /**
     * 批量撤销某 Agent 的全部未撤销凭据（生命周期转为 SUSPENDED/RETIRED 或 Agent 停用时调用）
     *
     * @return 影响行数
     */
    @Update("UPDATE lumina_agent_credential SET revoked = 1, revoked_at = NOW(), revoked_by = #{operatorId} "
            + "WHERE agent_id = #{agentId} AND tenant_id = #{tenantId} AND revoked = 0 AND deleted = 0")
    int revokeAllByAgent(@Param("agentId") Long agentId, @Param("tenantId") Long tenantId,
                         @Param("operatorId") Long operatorId);

    /**
     * 查询某 Agent 的全部凭据（按创建时间倒序）
     */
    @Select("SELECT * FROM lumina_agent_credential WHERE agent_id = #{agentId} AND tenant_id = #{tenantId} "
            + "AND deleted = 0 ORDER BY create_time DESC, id DESC")
    java.util.List<AgentCredentialDO> selectByAgent(@Param("agentId") Long agentId,
                                                    @Param("tenantId") Long tenantId);

    /**
     * 按对外 ID 查询某 Agent 的凭据
     */
    @Select("SELECT * FROM lumina_agent_credential WHERE credential_id = #{credentialId} "
            + "AND agent_id = #{agentId} AND tenant_id = #{tenantId} AND deleted = 0 LIMIT 1")
    AgentCredentialDO selectByCredentialId(@Param("credentialId") String credentialId,
                                           @Param("agentId") Long agentId,
                                           @Param("tenantId") Long tenantId);

    /**
     * 撤销单个凭据（幂等：已撤销时影响 0 行）
     */
    @Update("UPDATE lumina_agent_credential SET revoked = 1, revoked_at = NOW(), revoked_by = #{operatorId} "
            + "WHERE credential_id = #{credentialId} AND agent_id = #{agentId} AND tenant_id = #{tenantId} "
            + "AND revoked = 0 AND deleted = 0")
    int revokeOne(@Param("credentialId") String credentialId, @Param("agentId") Long agentId,
                  @Param("tenantId") Long tenantId, @Param("operatorId") Long operatorId);

    /**
     * 统计某 Agent 当前有效（未撤销、未过期）凭据数量
     */
    @Select("SELECT COUNT(*) FROM lumina_agent_credential WHERE agent_id = #{agentId} "
            + "AND tenant_id = #{tenantId} AND revoked = 0 AND deleted = 0 AND expires_at > NOW()")
    long countActive(@Param("agentId") Long agentId, @Param("tenantId") Long tenantId);
}
