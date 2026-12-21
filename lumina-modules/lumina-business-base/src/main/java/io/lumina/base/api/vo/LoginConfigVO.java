package io.lumina.base.api.vo;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

/**
 * 登录页配置 VO
 *
 * <p>登录页据此决定如何呈现"租户编码"字段。接口无需登录。
 *
 * @author Lumina Team
 * @since 3.15.0
 */
@Data
@Schema(description = "登录页配置")
public class LoginConfigVO {

    /**
     * 租户字段的呈现方式：hidden（已按访问域名识别出租户，不显示）、
     * optional（留空登录平台租户）、required（必须填写）
     */
    @Schema(description = "租户字段呈现方式：hidden / optional / required", example = "optional")
    private String tenantField;

    /**
     * 按访问域名识别出的租户编码（仅 hidden 时返回）
     */
    @Schema(description = "已识别的租户编码", example = "ACME")
    private String resolvedTenantCode;

    /**
     * 按访问域名识别出的租户名称（仅 hidden 时返回，用于展示"登录到 XX"）
     */
    private String resolvedTenantName;
}
