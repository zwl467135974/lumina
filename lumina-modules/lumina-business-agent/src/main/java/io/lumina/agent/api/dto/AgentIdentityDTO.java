package io.lumina.agent.api.dto;

import jakarta.validation.constraints.Size;
import lombok.Data;

import java.io.Serializable;

/**
 * 更新 Agent 身份与注册表 DTO（字段为 null 表示不修改）
 *
 * @author Lumina Team
 * @since 3.15.0
 */
@Data
public class AgentIdentityDTO implements Serializable {

    private static final long serialVersionUID = 1L;

    /** 负责人用户 ID（0 表示清空负责人） */
    private Long ownerUserId;

    /** 用途说明 */
    @Size(max = 500, message = "用途说明不能超过 500 个字符")
    private String purpose;

    /** 权限范围：允许使用的工具名白名单（逗号分隔；空字符串表示清除限制） */
    @Size(max = 500, message = "权限范围不能超过 500 个字符")
    private String permissionScope;

    /** 目标生命周期状态：DRAFT / ACTIVE / SUSPENDED / RETIRED（null 表示不变更） */
    private String lifecycleStatus;

    /** 生命周期变更原因（转为 SUSPENDED/RETIRED 等时建议填写） */
    @Size(max = 500, message = "变更原因不能超过 500 个字符")
    private String lifecycleReason;
}
