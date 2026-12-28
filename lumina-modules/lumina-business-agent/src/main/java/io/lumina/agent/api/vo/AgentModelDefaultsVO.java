package io.lumina.agent.api.vo;

import lombok.Data;

import java.io.Serializable;

/**
 * 全局默认模型配置（Agent 没有专属配置时运行时使用的那个）
 *
 * <p>只说明用哪个模型、有没有 Key，不返回 Key 本身——给 Agent 表单判断"能不能直接继承全局默认"。
 *
 * @author Lumina Team
 * @since 3.15.0
 */
@Data
public class AgentModelDefaultsVO implements Serializable {

    private static final long serialVersionUID = 1L;

    /**
     * 模型协议（AgentConfig 里的 modelType；前端表单字段叫 provider）
     */
    private String modelType;

    private String modelName;

    private String baseUrl;

    /**
     * 全局 API Key 配没配：没配时继承全局默认的 Agent 执行不了
     */
    private boolean apiKeyConfigured;
}
