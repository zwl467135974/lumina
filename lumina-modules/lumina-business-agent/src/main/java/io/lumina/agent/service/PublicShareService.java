package io.lumina.agent.service;

import io.lumina.agent.api.dto.PublicChatRequestDTO;
import io.lumina.agent.api.vo.PublicShareVO;
import io.lumina.agent.model.StreamChunk;
import reactor.core.publisher.Flux;

/**
 * 公开分享访问服务（匿名，凭分享 token 访问）
 *
 * @author Lumina Team
 * @since 3.15.0
 */
public interface PublicShareService {

    /**
     * 获取公开分享页展示信息
     *
     * @param token 分享 token
     * @return 展示信息（名称/欢迎语/Agent 名称与描述）
     */
    PublicShareVO getPublicInfo(String token);

    /**
     * 公开分享对话（多轮；首轮自动创建匿名会话）
     *
     * @param token    分享 token
     * @param request  对话请求（message + 可选 conversationId）
     * @param clientIp 访客 IP（限频维度）
     * @return 会话 ID + 只含 FINAL/ERROR 的流式分片
     */
    PublicShareChatResult chat(String token, PublicChatRequestDTO request, String clientIp);

    /**
     * 公开分享对话结果
     *
     * @param conversationId 会话 UUID（响应头 X-Conversation-Id）
     * @param chunks         过滤后的流式分片（仅 FINAL / ERROR）
     */
    record PublicShareChatResult(String conversationId, Flux<StreamChunk> chunks) {
    }
}
