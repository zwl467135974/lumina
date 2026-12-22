package io.lumina.agent.infrastructure.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * Agent 触发器 DO
 *
 * <p>两种触发方式：{@code CRON}（按时间表）与 {@code WEBHOOK}（外部系统回调）。Webhook 触发器以
 * {@code webhookToken} 作为公开地址标识，签名密钥只存密文（{@code CryptoUtil}）。
 *
 * @author Lumina Team
 * @since 3.5.0
 */
@Data
@TableName("lumina_agent_trigger")
public class AgentTriggerDO {

    public static final String TYPE_CRON = "CRON";

    public static final String TYPE_WEBHOOK = "WEBHOOK";

    @TableId(type = IdType.AUTO)
    private Long id;

    private String name;
    private Long agentId;

    /**
     * 目标工作流 ID（预留，首版仅支持 agentId）
     */
    private Long workflowId;

    /**
     * 触发方式：CRON / WEBHOOK（存量与默认均为 CRON）
     */
    private String triggerType;

    /**
     * Webhook 公开地址标识（仅 WEBHOOK，全局唯一）
     */
    private String webhookToken;

    /**
     * Webhook HMAC 密钥（AES-GCM 密文，仅 WEBHOOK；明文只在创建 / 轮换时返回一次）
     */
    private String webhookSecretEnc;

    /**
     * 入站报文 → 任务输入的模板（仅 WEBHOOK；为空则原样附带报文）
     */
    private String payloadTemplate;

    /**
     * Spring 6 字段 cron：秒 分 时 日 月 周（CRON 必填，WEBHOOK 为空）
     */
    private String cronExpr;

    /**
     * 触发时提交给 Agent 的任务输入（Webhook 触发器作为固定前缀，后接渲染后的报文）
     */
    private String inputText;

    /**
     * 错过策略：FIRE_ONCE=补触发一次 / SKIP=跳过（仅对 CRON 有意义）
     */
    private String misfirePolicy;

    private Integer enabled;
    private LocalDateTime nextFireAt;
    private LocalDateTime lastFireAt;
    private String lastStatus;
    private String lastError;

    /**
     * 连续失败次数，达 5 自动禁用
     */
    private Integer failCount;

    private Long tenantId;
    private Long createBy;
    private LocalDateTime createTime;
    private LocalDateTime updateTime;

    @TableField("is_deleted")
    private Integer isDeleted;

    public boolean isWebhook() {
        return TYPE_WEBHOOK.equals(triggerType);
    }
}
