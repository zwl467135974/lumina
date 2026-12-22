package io.lumina.agent.api.vo;

import com.fasterxml.jackson.annotation.JsonInclude;
import lombok.Data;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 入站通道 VO
 *
 * <p>平台凭据明文任何情况下都不下发，只给 {@code secretKeys}（已配置的键名）供界面提示。
 *
 * @author Lumina Team
 * @since 3.15.0
 */
@Data
@JsonInclude(JsonInclude.Include.NON_NULL)
public class InboundChannelVO {

    private Long id;

    private String name;

    /** DINGTALK / WECOM / FEISHU */
    private String channelType;

    private Long agentId;

    private String agentName;

    /** 回调地址里的随机标识 */
    private String callbackToken;

    /** 回调路径（相对应用根，拼上网关 / 域名即完整地址） */
    private String callbackPath;

    /** 已配置的平台凭据键名（不含值） */
    private List<String> secretKeys;

    private Integer allowUnbound;

    private String sessionMode;

    private Integer sessionTimeoutMinutes;

    private String welcomeMessage;

    private Integer enabled;

    private String remark;

    private Long createdBy;

    private LocalDateTime createTime;

    private LocalDateTime updateTime;
}
