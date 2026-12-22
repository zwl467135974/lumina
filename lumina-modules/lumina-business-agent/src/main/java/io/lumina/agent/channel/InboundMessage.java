package io.lumina.agent.channel;

import java.time.Instant;

/**
 * 适配器从平台回调里解析出的一条用户消息（与平台无关）
 *
 * @param messageId        平台消息 ID（幂等去重用）
 * @param platformUserId   平台侧发送者标识（钉钉 senderStaffId / 企微 userid / 飞书 open_id）
 * @param platformUserName 平台侧昵称（仅展示，可能为空）
 * @param chatId           平台侧会话标识（单聊 / 群聊 ID）
 * @param groupChat        是否群聊消息
 * @param text             用户文本（已去掉 @ 机器人 等占位）
 * @param receivedAt       平台侧消息时间
 * @param replyAddress     回复地址（由适配器解释：钉钉 sessionWebhook / 企微 userid 或 chatid / 飞书 message_id）
 * @author Lumina Team
 * @since 3.15.0
 */
public record InboundMessage(
        String messageId,
        String platformUserId,
        String platformUserName,
        String chatId,
        boolean groupChat,
        String text,
        Instant receivedAt,
        String replyAddress
) {
}
