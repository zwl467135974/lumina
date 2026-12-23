package io.lumina.agent.api.dto;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import lombok.Data;

/**
 * 扣留复核决定请求（D6）
 *
 * @author Lumina Team
 * @since 3.15.0
 */
@Data
public class PolicyDecideDTO {

    @NotNull(message = "是否通过不能为空")
    private Boolean approved;

    @Size(max = 500, message = "复核意见不能超过 500 个字符")
    private String comment;
}
