package io.lumina.agent.api.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import lombok.Data;

/**
 * 创建 Agent 触发器 DTO
 *
 * <p>类型相关的必填项（CRON 的 cronExpr、WEBHOOK 的模板合法性）在服务层按 {@code triggerType} 校验。
 *
 * @author Lumina Team
 * @since 3.5.0
 */
@Data
public class CreateAgentTriggerDTO {

    /**
     * 触发方式：CRON（默认）/ WEBHOOK
     */
    @Pattern(regexp = "CRON|WEBHOOK", message = "triggerType 只能是 CRON 或 WEBHOOK")
    private String triggerType;

    /**
     * 触发器名称
     */
    @NotBlank(message = "触发器名称不能为空")
    @Size(max = 64, message = "触发器名称不能超过 64 字符")
    private String name;

    /**
     * 目标 Agent ID
     */
    @NotNull(message = "Agent ID 不能为空")
    private Long agentId;

    /**
     * 目标工作流 ID（预留，首版仅支持 agentId）
     */
    private Long workflowId;

    /**
     * cron 表达式，Spring 6 字段格式：秒 分 时 日 月 周（CRON 必填，WEBHOOK 不填）
     *
     * <p>如 {@code 0 0 9 * * *} = 每天 9 点（注意不是 Quartz 7 字段格式）
     */
    @Size(max = 64, message = "cron 表达式不能超过 64 字符")
    private String cronExpr;

    /**
     * 触发时提交给 Agent 的任务输入（Webhook 触发器作为固定前缀，后接渲染后的报文）
     */
    @NotBlank(message = "任务输入不能为空")
    @Size(max = 8000, message = "任务输入不能超过 8000 字符")
    private String inputText;

    /**
     * 错过策略：FIRE_ONCE=补触发一次（默认）/ SKIP=跳过（仅对 CRON 有意义）
     */
    @Pattern(regexp = "|FIRE_ONCE|SKIP", message = "misfirePolicy 只能是 FIRE_ONCE 或 SKIP")
    private String misfirePolicy;

    /**
     * 入站报文 → 任务输入的模板（仅 WEBHOOK；为空则原样附带报文）
     *
     * <p>占位符：{@code {{payload}}}（原始报文）、{@code {{payload.a.b}}}（JSON 报文的字段）、
     * {@code {{header.X-Event}}}（请求头）、{@code {{timestamp}}}（接收时间）
     */
    @Size(max = 2000, message = "报文模板不能超过 2000 字符")
    private String payloadTemplate;

    /**
     * 自定义签名密钥（仅 WEBHOOK；留空则由服务端生成）。长度 16~128
     */
    @Size(min = 16, max = 128, message = "签名密钥长度需在 16~128 之间")
    private String webhookSecret;
}
