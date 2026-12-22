package io.lumina.agent.api.vo;

import com.fasterxml.jackson.annotation.JsonInclude;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * IM 用户与 Lumina 账号绑定 VO
 *
 * @author Lumina Team
 * @since 3.15.0
 */
@Data
@JsonInclude(JsonInclude.Include.NON_NULL)
public class ChannelIdentityVO {

    private Long id;

    private Long channelId;

    private String channelName;

    private String channelType;

    /** 平台侧发送者标识（钉钉 senderStaffId / 企微 userid / 飞书 open_id） */
    private String platformUserId;

    private String platformUserName;

    private Long userId;

    private String username;

    private LocalDateTime boundAt;

    private LocalDateTime lastSeenAt;
}
