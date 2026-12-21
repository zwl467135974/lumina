package io.lumina.agent.api.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.Data;

import java.io.Serializable;

/**
 * 公开分享对话请求 DTO
 *
 * @author Lumina Team
 * @since 3.15.0
 */
@Data
public class PublicChatRequestDTO implements Serializable {

    private static final long serialVersionUID = 1L;

    /** 用户消息 */
    @NotBlank(message = "消息内容不能为空")
    @Size(max = 4000, message = "消息内容不能超过 4000 个字符")
    private String message;

    /** 会话 UUID（首轮不传，服务端创建后通过响应头 X-Conversation-Id 返回） */
    private String conversationId;
}
