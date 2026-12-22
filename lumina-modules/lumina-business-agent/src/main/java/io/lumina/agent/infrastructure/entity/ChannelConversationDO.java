package io.lumina.agent.infrastructure.entity;

import com.baomidou.mybatisplus.annotation.FieldFill;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.io.Serializable;
import java.time.LocalDateTime;

/**
 * IM 会话与 Lumina 会话的映射实体（lumina_channel_conversation）
 *
 * <p>私聊与群聊都按 {@code (channel, 平台会话, 发送者)} 各自一轮对话：Lumina 会话有属主（userId），
 * 群里不同成员的绑定身份各不相同，共用一个会话会撞属主校验；按发送者分开后身份、权限、审计都归到人。
 * 超过 {@code sessionTimeoutMinutes} 没有新消息，下一条消息新开一轮；绑定 / 解绑后也新开一轮。
 *
 * @author Lumina Team
 * @since 3.15.0
 */
@Data
@TableName("lumina_channel_conversation")
public class ChannelConversationDO implements Serializable {

    private static final long serialVersionUID = 1L;

    @TableId(value = "id", type = IdType.AUTO)
    private Long id;

    @TableField("tenant_id")
    private Long tenantId;

    @TableField("channel_id")
    private Long channelId;

    @TableField("platform_chat_id")
    private String platformChatId;

    @TableField("platform_user_id")
    private String platformUserId;

    @TableField("conversation_uuid")
    private String conversationUuid;

    @TableField("message_count")
    private Integer messageCount;

    @TableField("last_active_at")
    private LocalDateTime lastActiveAt;

    @TableField(value = "create_time", fill = FieldFill.INSERT)
    private LocalDateTime createTime;

    @TableField(value = "update_time", fill = FieldFill.INSERT_UPDATE)
    private LocalDateTime updateTime;
}
