package io.lumina.base.api.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import lombok.Data;

/**
 * 登录请求 DTO
 *
 * @author Lumina Team
 * @since 1.0.0
 */
@Data
public class LoginDTO {

    /**
     * 租户 ID（兼容旧调用方，与 tenantCode 二选一）。两者都为空时按访问域名识别，仍未识别则登录平台租户
     */
    private Long tenantId;

    /**
     * 租户编码（推荐）：登录页的"租户编码"字段，大小写不敏感；PLATFORM 保留给平台租户（系统管理员）
     */
    @Size(max = 50, message = "租户编码长度不能超过 50 个字符")
    @Pattern(regexp = "^$|^[A-Za-z0-9_-]+$", message = "租户编码只能包含字母、数字、下划线和连字符")
    private String tenantCode;

    /**
     * 用户名
     */
    @NotBlank(message = "用户名不能为空")
    @Size(min = 3, max = 50, message = "用户名长度须在 3-50 个字符之间")
    private String username;

    /**
     * 密码
     */
    @NotBlank(message = "密码不能为空")
    @Size(max = 128, message = "密码长度不能超过 128 个字符")
    private String password;
}
