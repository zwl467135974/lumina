package io.lumina.agent.api.vo;

import com.fasterxml.jackson.annotation.JsonInclude;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * Agent 触发器 VO
 *
 * <p>{@code webhookSecret} 只在创建 / 轮换密钥的响应里出现一次，列表与详情不返回密钥。
 *
 * @author Lumina Team
 * @since 3.5.0
 */
@Data
@JsonInclude(JsonInclude.Include.NON_NULL)
public class AgentTriggerVO {

    private Long id;
    private String name;
    private Long agentId;
    private Long workflowId;
    private String triggerType;
    private String cronExpr;
    private String inputText;
    private String misfirePolicy;
    private Integer enabled;
    private LocalDateTime nextFireAt;
    private LocalDateTime lastFireAt;
    private String lastStatus;
    private String lastError;
    private Integer failCount;
    private LocalDateTime createTime;

    /**
     * 人类可读的下次触发时间描述（如 "下次：2026-07-17 09:00:00"）
     */
    private String nextFireAtDescription;

    /**
     * Webhook 触发器：公开地址标识、回调路径（相对应用根）与报文模板
     */
    private String webhookToken;
    private String webhookPath;
    private String payloadTemplate;

    /**
     * Webhook 签名密钥明文——仅创建 / 轮换密钥时返回一次
     */
    private String webhookSecret;
}
