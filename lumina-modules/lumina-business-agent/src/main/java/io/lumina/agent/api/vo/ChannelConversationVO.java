package io.lumina.agent.api.vo;

import com.fasterxml.jackson.annotation.JsonInclude;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * IM 会话与 Lumina 会话映射 VO
 *
 * @author Lumina Team
 * @since 3.15.0
 */
@Data
@JsonInclude(JsonInclude.Include.NON_NULL)
public class ChannelConversationVO {

    private Long id;

    private Long channelId;

    private String platformChatId;

    private String platformUserId;

    private String conversationUuid;

    private Integer messageCount;

    private LocalDateTime lastActiveAt;

    private LocalDateTime createTime;
}
