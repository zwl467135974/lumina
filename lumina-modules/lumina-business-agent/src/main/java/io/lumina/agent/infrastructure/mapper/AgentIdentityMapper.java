package io.lumina.agent.infrastructure.mapper;

import com.baomidou.mybatisplus.annotation.InterceptorIgnore;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

/**
 * Agent 身份辅助查询 Mapper（负责人信息查询）
 *
 * @author Lumina Team
 * @since 3.15.0
 */
@Mapper
public interface AgentIdentityMapper {

    /**
     * 查询同租户下的用户名称（校验负责人存在且属于当前租户）
     *
     * @param userId   用户 ID
     * @param tenantId 租户 ID
     * @return 用户名；用户不存在/不属于该租户/已删除时返回 null
     */
    @InterceptorIgnore(tenantLine = "true")
    @Select("SELECT username FROM lumina_user WHERE user_id = #{userId} AND tenant_id = #{tenantId} "
            + "AND deleted = 0 LIMIT 1")
    String selectUserInTenant(@Param("userId") Long userId, @Param("tenantId") Long tenantId);
}
