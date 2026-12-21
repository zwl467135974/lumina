package io.lumina.agent.api.vo;

import lombok.Data;

import java.io.Serializable;
import java.time.LocalDateTime;

/**
 * Agent 分享 VO
 *
 * @author Lumina Team
 * @since 3.15.0
 */
@Data
public class AgentShareVO implements Serializable {

    private static final long serialVersionUID = 1L;

    private Long id;

    private Long agentId;

    /** 公开访问令牌（仅在管理端返回，用于拼分享链接/嵌入代码） */
    private String shareToken;

    private String name;

    private String welcomeMessage;

    private Boolean enabled;

    private LocalDateTime expiresAt;

    /** 是否已过期（计算字段） */
    private Boolean expired;

    /** 公开对话页路径：/share/{token} */
    private String sharePath;

    /** iframe 嵌入页路径：/embed/{token} */
    private String embedPath;

    private LocalDateTime createTime;

    private LocalDateTime updateTime;
}
