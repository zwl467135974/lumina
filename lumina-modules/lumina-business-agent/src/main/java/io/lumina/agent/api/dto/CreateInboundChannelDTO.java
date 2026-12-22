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
 * 创建入站通道 DTO
 *
 * <p>{@code secrets} 是平台凭据明文，只在创建 / 更新请求里出现；库中存 AES-GCM 密文，任何响应都不回显。
 *
 * @author Lumina Team
 * @since 3.15.0
 */
@Data
public class CreateInboundChannelDTO {

    @NotBlank(message = "通道名称不能为空")
    @Size(max = 100, message = "通道名称不能超过 100 字符")
    private String name;

    @NotBlank(message = "通道类型不能为空")
    @Pattern(regexp = "(?i)DINGTALK|WECOM|FEISHU", message = "channelType 只能是 DINGTALK / WECOM / FEISHU")
    private String channelType;

    @NotNull(message = "Agent ID 不能为空")
    private Long agentId;

    /** 平台凭据（键名由各通道适配器定义，如 appSecret / corpId / appId） */
    @NotNull(message = "平台凭据不能为空")
    @Size(max = 12, message = "平台凭据键过多")
    private Map<String, String> secrets;

    /** 未绑定账号的 IM 用户是否可匿名对话（默认否） */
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

    /** 是否启用，默认启用 */
    private Boolean enabled;
}
