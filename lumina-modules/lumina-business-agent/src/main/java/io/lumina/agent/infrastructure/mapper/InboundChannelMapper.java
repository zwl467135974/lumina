package io.lumina.agent.infrastructure.mapper;

import com.baomidou.mybatisplus.annotation.InterceptorIgnore;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import io.lumina.agent.infrastructure.entity.InboundChannelDO;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

/**
 * 入站通道 Mapper
 *
 * <p>公开回调按 callback_token 查询时还没有租户上下文，相关查询显式跳过租户插件；
 * 调用方必须用返回记录的 tenant_id 建立上下文。
 *
 * @author Lumina Team
 * @since 3.15.0
 */
@Mapper
public interface InboundChannelMapper extends BaseMapper<InboundChannelDO> {

    /**
     * 按回调标识全局查询（公开回调入口）
     *
     * @param callbackToken 回调地址标识
     * @return 未删除的通道，不存在返回 null
     */
    @InterceptorIgnore(tenantLine = "true")
    @Select("SELECT * FROM lumina_inbound_channel WHERE callback_token = #{callbackToken} AND deleted = 0 LIMIT 1")
    InboundChannelDO selectByTokenIgnoreTenant(@Param("callbackToken") String callbackToken);
}
