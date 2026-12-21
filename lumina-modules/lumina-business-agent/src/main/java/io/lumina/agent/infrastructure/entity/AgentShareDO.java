package io.lumina.agent.infrastructure.entity;

import com.baomidou.mybatisplus.annotation.FieldFill;
import com.baomidou.mybatisplus.annotation.FieldStrategy;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableLogic;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.io.Serializable;
import java.time.LocalDateTime;

/**
 * Agent 公开分享实体（lumina_agent_share）
 *
 * @author Lumina Team
 * @since 3.15.0
 */
@Data
@TableName("lumina_agent_share")
public class AgentShareDO implements Serializable {

    private static final long serialVersionUID = 1L;

    @TableId(value = "id", type = IdType.AUTO)
    private Long id;

    /** 公开访问令牌（32 字节 SecureRandom 的 base64url） */
    @TableField("share_token")
    private String shareToken;

    /** 被分享的 Agent ID */
    @TableField("agent_id")
    private Long agentId;

    /** 租户 ID */
    @TableField("tenant_id")
    private Long tenantId;

    /** 分享名称 */
    @TableField("name")
    private String name;

    /** 公开页欢迎语 */
    @TableField("welcome_message")
    private String welcomeMessage;

    /** 是否启用（0-停用，1-启用） */
    @TableField("enabled")
    private Integer enabled;

    /** 过期时间（null 表示永不过期；更新时始终写入，支持显式清空） */
    @TableField(value = "expires_at", updateStrategy = FieldStrategy.ALWAYS)
    private LocalDateTime expiresAt;

    /** 创建人用户 ID */
    @TableField("created_by")
    private Long createdBy;

    @TableField(value = "create_time", fill = FieldFill.INSERT)
    private LocalDateTime createTime;

    @TableField(value = "update_time", fill = FieldFill.INSERT_UPDATE)
    private LocalDateTime updateTime;

    /** 逻辑删除（0-未删除，1-已删除） */
    @TableLogic
    @TableField("deleted")
    private Integer deleted;
}
