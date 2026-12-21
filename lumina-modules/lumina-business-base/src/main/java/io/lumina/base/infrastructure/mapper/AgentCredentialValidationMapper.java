package io.lumina.base.infrastructure.mapper;

import com.baomidou.mybatisplus.annotation.InterceptorIgnore;
import io.lumina.base.infrastructure.entity.AgentCredentialValidationRow;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

/**
 * Agent 凭据校验 Mapper（API Token 校验路径，无租户上下文，显式跳过租户插件）
 *
 * <p>Agent 凭据每次校验都回源 DB（不缓存）：撤销、Agent 暂停/退役立即生效。
 *
 * @author Lumina Team
 * @since 3.15.0
 */
@Mapper
public interface AgentCredentialValidationMapper {

    /**
     * 按 token 哈希查询凭据及所属 Agent 的状态
     */
    @InterceptorIgnore(tenantLine = "true")
    @Select("SELECT c.credential_id AS credentialId, c.agent_id AS agentId, c.tenant_id AS tenantId, "
            + "c.scopes AS scopes, c.expires_at AS expiresAt, c.revoked AS revoked, "
            + "a.agent_name AS agentName, a.status AS agentStatus, "
            + "a.lifecycle_status AS lifecycleStatus, a.tenant_id AS agentTenantId "
            + "FROM lumina_agent_credential c "
            + "JOIN lumina_agent a ON a.agent_id = c.agent_id AND a.deleted = 0 "
            + "WHERE c.token_hash = #{hash} AND c.deleted = 0 LIMIT 1")
    AgentCredentialValidationRow selectByHash(@Param("hash") String hash);

    /**
     * 更新最后使用时间
     */
    @InterceptorIgnore(tenantLine = "true")
    @Update("UPDATE lumina_agent_credential SET last_used_at = NOW() "
            + "WHERE credential_id = #{credentialId} AND deleted = 0")
    int updateLastUsedAt(@Param("credentialId") String credentialId);
}
