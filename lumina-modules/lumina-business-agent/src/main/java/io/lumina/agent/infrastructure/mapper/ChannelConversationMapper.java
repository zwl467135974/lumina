package io.lumina.agent.infrastructure.mapper;

import com.baomidou.mybatisplus.annotation.InterceptorIgnore;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import io.lumina.agent.infrastructure.entity.ChannelConversationDO;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

/**
 * IM 会话与 Lumina 会话映射 Mapper
 *
 * @author Lumina Team
 * @since 3.15.0
 */
@Mapper
public interface ChannelConversationMapper extends BaseMapper<ChannelConversationDO> {

    /**
     * 按 (通道, 平台会话, 平台用户) 查询映射（入站线程上尚无用户上下文，显式跳过租户插件并用通道归属租户约束）
     *
     * @return 映射记录，不存在返回 null
     */
    @InterceptorIgnore(tenantLine = "true")
    @Select("SELECT * FROM lumina_channel_conversation WHERE tenant_id = #{tenantId} AND channel_id = #{channelId} "
            + "AND platform_chat_id = #{platformChatId} AND platform_user_id = #{platformUserId} LIMIT 1")
    ChannelConversationDO selectMapping(@Param("tenantId") Long tenantId, @Param("channelId") Long channelId,
                                        @Param("platformChatId") String platformChatId,
                                        @Param("platformUserId") String platformUserId);
}
