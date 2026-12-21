package io.lumina.base.api.dto.tenant;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import lombok.Data;

/**
 * 变更租户状态 DTO
 *
 * <p>启停是独立的高风险操作：单独的接口、单独的审计记录，不混在资料更新里。
 *
 * @author Lumina Team
 * @since 3.15.0
 */
@Data
public class UpdateTenantStatusDTO {

    /**
     * 目标状态（0-禁用，1-启用）
     */
    @NotNull(message = "状态不能为空")
    @Min(value = 0, message = "状态只能是 0 或 1")
    @Max(value = 1, message = "状态只能是 0 或 1")
    private Integer status;
}
