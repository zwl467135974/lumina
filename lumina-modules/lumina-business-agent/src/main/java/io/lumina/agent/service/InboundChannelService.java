package io.lumina.agent.service;

import com.fasterxml.jackson.databind.JsonNode;
import io.lumina.agent.api.dto.CreateInboundChannelDTO;
import io.lumina.agent.api.dto.UpdateInboundChannelDTO;
import io.lumina.agent.api.vo.ChannelConversationVO;
import io.lumina.agent.api.vo.ChannelIdentityVO;
import io.lumina.agent.api.vo.ChannelOptionVO;
import io.lumina.agent.api.vo.ChannelVerifyVO;
import io.lumina.agent.api.vo.InboundChannelVO;
import io.lumina.agent.infrastructure.entity.InboundChannelDO;
import io.lumina.common.core.PageResult;

import java.util.List;

/**
 * 入站通道管理服务
 *
 * <p>平台凭据只进不出：创建 / 更新收明文，库里存 AES-GCM 密文，任何查询都不回显明文。
 *
 * @author Lumina Team
 * @since 3.15.0
 */
public interface InboundChannelService {

    InboundChannelVO create(CreateInboundChannelDTO dto);

    InboundChannelVO update(Long id, UpdateInboundChannelDTO dto);

    InboundChannelVO get(Long id);

    PageResult<InboundChannelVO> page(int pageNum, int pageSize, String channelType, Boolean enabled);

    void delete(Long id);

    /** 轮换回调地址标识（旧地址立即 404，需到平台侧更新回调地址） */
    InboundChannelVO rotateCallbackToken(Long id);

    /** 调用平台接口验证凭据可用 */
    ChannelVerifyVO verify(Long id);

    PageResult<ChannelIdentityVO> pageIdentities(Long channelId, int pageNum, int pageSize);

    /** 管理员解绑某个 IM 用户 */
    void unbind(Long channelId, Long identityId);

    PageResult<ChannelConversationVO> pageConversations(Long channelId, int pageNum, int pageSize);

    /** 当前租户可绑定（已启用）的通道，给普通用户的"绑定 IM 账号"用；不含回调地址与凭据信息 */
    List<ChannelOptionVO> listOptions();

    // ==================== 回调链路使用（无登录上下文）====================

    /**
     * 按回调地址里的类型 + 标识全局定位通道（跳过租户过滤）
     *
     * @return 通道；不存在或类型不匹配返回 null
     */
    InboundChannelDO locateByCallbackToken(String channelType, String callbackToken);

    /** 解密平台凭据（回调链路上每次解密一次，不缓存明文） */
    JsonNode decryptSecrets(InboundChannelDO channel);
}
