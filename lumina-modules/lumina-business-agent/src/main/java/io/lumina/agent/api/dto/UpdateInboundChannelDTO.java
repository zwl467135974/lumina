package io.lumina.agent.api.dto;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import lombok.Data;

import java.util.Map;

/**
 * 更新入站通道 DTO
 *
 * <p>通道类型创建后不可改（凭据格式与回调地址都依赖类型）。{@code secrets} 为 null 表示不改；
 * 传了就整体替换（不按键合并——避免改了一半留下旧值）。
 *
 * @author Lumina Team
 * @since 3.15.0
 */
@Data
public class UpdateInboundChannelDTO {

    @NotBlank(message = "通道名称不能为空")
    @Size(max = 100, message = "通道名称不能超过 100 字符")
    private String name;

    @NotNull(message = "Agent ID 不能为空")
    private Long agentId;

    @Size(max = 12, message = "平台凭据键过多")
    private Map<String, String> secrets;

    private Boolean allowUnbound;

    @Pattern(regexp = "|(?i)PLAN|BUILD|YOLO", message = "sessionMode 只能是 PLAN / BUILD / YOLO")
    private String sessionMode;

    @Min(value = 1, message = "会话超时不能小于 1 分钟")
    @Max(value = 10080, message = "会话超时不能超过 7 天")
    private Integer sessionTimeoutMinutes;

    @Size(max = 500, message = "欢迎语不能超过 500 字符")
    private String welcomeMessage;

    @Size(max = 500, message = "备注不能超过 500 字符")
    private String remark;

    private Boolean enabled;
}
