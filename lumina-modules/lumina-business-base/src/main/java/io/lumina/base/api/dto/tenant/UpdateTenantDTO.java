package io.lumina.base.api.dto.tenant;

import com.fasterxml.jackson.annotation.JsonFormat;
import io.lumina.common.core.BaseDTO;
import jakarta.validation.constraints.Size;
import lombok.Data;
import lombok.EqualsAndHashCode;

import java.time.LocalDateTime;

/**
 * 更新租户 DTO
 *
 * @author Lumina Team
 * @since 1.0.0
 */
@Data
@EqualsAndHashCode(callSuper = true)
public class UpdateTenantDTO extends BaseDTO {

    /**
     * 租户ID
     */
    private Long tenantId;

    /**
     * 租户名称
     */
    @Size(max = 100, message = "租户名称长度不能超过100")
    private String tenantName;

    /**
     * 联系人
     */
    @Size(max = 50, message = "联系人长度不能超过50")
    private String contact;

    /**
     * 联系电话
     */
    @Size(max = 20, message = "联系电话长度不能超过20")
    private String phone;

    /**
     * 联系邮箱
     */
    @Size(max = 100, message = "联系邮箱长度不能超过100")
    private String email;

    /**
     * 过期时间（必须晚于当前时间）。不传表示保持不变
     */
    @JsonFormat(pattern = "yyyy-MM-dd HH:mm:ss", timezone = "GMT+8")
    private LocalDateTime expireTime;

    /**
     * 是否设为永久有效（清除过期时间）；与 expireTime 不能同时提供
     */
    private Boolean permanent;
}
