package io.lumina.agent.infrastructure.entity;

import com.baomidou.mybatisplus.annotation.FieldFill;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.io.Serializable;
import java.time.LocalDateTime;

/**
 * IM 用户与 Lumina 账号的绑定实体（lumina_channel_identity）
 *
 * <p>没有逻辑删除列：{@code (channel_id, platform_user_id)} 唯一，解绑是物理删除、重新绑定是 upsert。
 *
 * @author Lumina Team
 * @since 3.15.0
 */
@Data
@TableName("lumina_channel_identity")
public class ChannelIdentityDO implements Serializable {

    private static final long serialVersionUID = 1L;

    @TableId(value = "id", type = IdType.AUTO)
    private Long id;

    @TableField("tenant_id")
    private Long tenantId;

    @TableField("channel_id")
    private Long channelId;

    /** 平台侧用户标识（钉钉 senderStaffId / 企微 userid / 飞书 open_id） */
    @TableField("platform_user_id")
    private String platformUserId;

    @TableField("platform_user_name")
    private String platformUserName;

    @TableField("user_id")
    private Long userId;

    @TableField("bound_at")
    private LocalDateTime boundAt;

    @TableField("last_seen_at")
    private LocalDateTime lastSeenAt;

    @TableField(value = "create_time", fill = FieldFill.INSERT)
    private LocalDateTime createTime;

    @TableField(value = "update_time", fill = FieldFill.INSERT_UPDATE)
    private LocalDateTime updateTime;
}
