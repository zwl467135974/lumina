package io.lumina.agent.infrastructure.entity;

import com.baomidou.mybatisplus.annotation.FieldFill;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableLogic;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.io.Serializable;
import java.time.LocalDateTime;

/**
 * 入站通道实体（lumina_inbound_channel）
 *
 * <p>一条通道 = 一个 IM 应用 / 机器人 + 一个负责应答的 Agent。平台凭据 {@code secretsEnc} 是 JSON 的 AES-GCM 密文，
 * 明文只在装配适配器时在内存里解出，任何接口都不下发。
 *
 * @author Lumina Team
 * @since 3.15.0
 */
@Data
@TableName("lumina_inbound_channel")
public class InboundChannelDO implements Serializable {

    private static final long serialVersionUID = 1L;

    public static final String TYPE_DINGTALK = "DINGTALK";

    public static final String TYPE_WECOM = "WECOM";

    public static final String TYPE_FEISHU = "FEISHU";

    /** 匿名对话一律 PLAN：非只读工具被构造性阻断（与公开分享同一口径） */
    public static final String ANONYMOUS_SESSION_MODE = "PLAN";

    @TableId(value = "id", type = IdType.AUTO)
    private Long id;

    @TableField("tenant_id")
    private Long tenantId;

    @TableField("name")
    private String name;

    /** 平台：DINGTALK / WECOM / FEISHU */
    @TableField("channel_type")
    private String channelType;

    @TableField("agent_id")
    private Long agentId;

    /** 回调地址标识（32 字节 SecureRandom 的 base64url） */
    @TableField("callback_token")
    private String callbackToken;

    /** 平台凭据（JSON 明文的 AES-GCM 密文） */
    @TableField("secrets_enc")
    private String secretsEnc;

    /** 未绑定账号的 IM 用户是否可匿名对话（0-否，1-是） */
    @TableField("allow_unbound")
    private Integer allowUnbound;

    /** 已绑定用户的会话模式：PLAN / BUILD */
    @TableField("session_mode")
    private String sessionMode;

    /** 多久没有新消息就新开一轮对话（分钟） */
    @TableField("session_timeout_minutes")
    private Integer sessionTimeoutMinutes;

    @TableField("welcome_message")
    private String welcomeMessage;

    @TableField("enabled")
    private Integer enabled;

    @TableField("remark")
    private String remark;

    @TableField("created_by")
    private Long createdBy;

    @TableField(value = "create_time", fill = FieldFill.INSERT)
    private LocalDateTime createTime;

    @TableField(value = "update_time", fill = FieldFill.INSERT_UPDATE)
    private LocalDateTime updateTime;

    @TableLogic
    @TableField("deleted")
    private Integer deleted;

    public boolean allowsUnbound() {
        return allowUnbound != null && allowUnbound == 1;
    }

    /**
     * 是否启用。不叫 isEnabled：与 Lombok 生成的 getEnabled()（Integer）在同一个属性 enabled 上形成
     * 重载 getter，MyBatis 反射会直接抛"ambiguous getter"——插入 / 查询全失败
     */
    public boolean enabledNow() {
        return enabled != null && enabled == 1;
    }
}
