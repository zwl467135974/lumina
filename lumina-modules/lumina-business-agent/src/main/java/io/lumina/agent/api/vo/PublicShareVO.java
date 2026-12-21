package io.lumina.agent.api.vo;

import lombok.Data;

import java.io.Serializable;

/**
 * 公开分享页展示信息 VO（不暴露 Agent 内部 ID / 配置 / 工具）
 *
 * @author Lumina Team
 * @since 3.15.0
 */
@Data
public class PublicShareVO implements Serializable {

    private static final long serialVersionUID = 1L;

    /** 分享名称 */
    private String name;

    /** 欢迎语 */
    private String welcomeMessage;

    /** Agent 名称 */
    private String agentName;

    /** Agent 描述 */
    private String agentDescription;
}
