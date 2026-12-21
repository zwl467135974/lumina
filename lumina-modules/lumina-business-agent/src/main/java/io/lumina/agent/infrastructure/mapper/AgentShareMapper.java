package io.lumina.agent.infrastructure.mapper;

import com.baomidou.mybatisplus.annotation.InterceptorIgnore;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import io.lumina.agent.infrastructure.entity.AgentShareDO;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

/**
 * Agent 公开分享 Mapper
 *
 * @author Lumina Team
 * @since 3.15.0
 */
@Mapper
public interface AgentShareMapper extends BaseMapper<AgentShareDO> {

    /**
     * 按分享 token 查询（公开端点调用时还没有租户上下文，显式跳过租户插件；
     * 调用方必须用返回记录的 tenant_id 建立租户上下文并校验归属）
     *
     * @param shareToken 分享 token
     * @return 分享记录（未删除），不存在返回 null
     */
    @InterceptorIgnore(tenantLine = "true")
    @Select("SELECT * FROM lumina_agent_share WHERE share_token = #{shareToken} AND deleted = 0 LIMIT 1")
    AgentShareDO selectByTokenIgnoreTenant(@Param("shareToken") String shareToken);
}
