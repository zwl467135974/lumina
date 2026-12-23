package io.lumina.agent.api.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.Data;

/**
 * 自然语言策略编译请求（D6）
 *
 * @author Lumina Team
 * @since 3.15.0
 */
@Data
public class PolicyCompileDTO {

    @NotBlank(message = "策略描述不能为空")
    @Size(max = 2000, message = "策略描述不能超过 2000 个字符")
    private String text;
}
