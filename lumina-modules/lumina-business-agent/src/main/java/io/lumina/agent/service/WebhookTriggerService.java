package io.lumina.agent.service;

import java.util.Map;

/**
 * Webhook 入站触发服务
 *
 * <p>外部系统按 {@code POST /api/v1/public/webhooks/triggers/{token}} 回调时：定位触发器 → 校验 HMAC 签名与时间窗 →
 * 防重放 → 把报文按模板渲染成任务输入 → 经 {@link AgentTriggerService#fireWithInput} 走异步任务管线。
 *
 * @author Lumina Team
 * @since 3.15.0
 */
public interface WebhookTriggerService {

    /**
     * 接收一次入站 Webhook
     *
     * @param token     地址标识（路径里的 webhookToken）
     * @param timestamp {@code X-Lumina-Timestamp}
     * @param nonce     {@code X-Lumina-Nonce}
     * @param signature {@code X-Lumina-Signature}
     * @param body      报文原始字节（参与签名计算，原样保留）
     * @param headers   请求头（键为小写），供模板里的 {@code {{header.*}}} 使用
     * @param clientIp  来源 IP（限频）
     * @return 已受理的任务 UUID
     * @throws io.lumina.common.exception.BusinessException 地址未知（404）、签名无效（401）、重复（409）、停用（409）、限频（429）
     */
    String accept(String token, String timestamp, String nonce, String signature, byte[] body,
                  Map<String, String> headers, String clientIp);
}
