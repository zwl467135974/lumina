package io.lumina.agent.api.vo;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * 绑定码 VO——明文只在签发响应里出现一次
 *
 * @author Lumina Team
 * @since 3.15.0
 */
@Data
@NoArgsConstructor
@AllArgsConstructor
public class ChannelBindCodeVO {

    private Long channelId;

    private String channelName;

    private String channelType;

    /** 绑定码明文（如 AB2C-DE3F） */
    private String code;

    private int expiresInSeconds;

    /** 要在 IM 里发给机器人的那句话 */
    private String instruction;
}
