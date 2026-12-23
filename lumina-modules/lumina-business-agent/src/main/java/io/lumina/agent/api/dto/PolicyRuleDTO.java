package io.lumina.agent.api.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.Data;

/**
 * 新建 / 修改策略规则的请求（D6）
 *
 * @author Lumina Team
 * @since 3.15.0
 */
@Data
public class PolicyRuleDTO {

    @NotBlank(message = "规则名称不能为空")
    @Size(max = 100, message = "规则名称不能超过 100 个字符")
    private String name;

    @Size(max = 500, message = "说明不能超过 500 个字符")
    private String description;

    /** REDACT_INPUT / REDACT_OUTPUT / SUPPRESS_OUTPUT / INTERRUPT_OUTPUT */
    @NotBlank(message = "策略效果不能为空")
    private String effect;

    /** KEYWORD / REGEX / PII */
    @NotBlank(message = "匹配方式不能为空")
    private String patternType;

    /** 关键字 / 正则 / PII 实体码（PHONE / ID_CARD / BANK_CARD / EMAIL / SECRET） */
    @NotBlank(message = "匹配内容不能为空")
    @Size(max = 1000, message = "匹配内容不能超过 1000 个字符")
    private String pattern;

    @Size(max = 100, message = "替换文本不能超过 100 个字符")
    private String replacement;

    /** 只作用于这个 Agent（空 = 全部） */
    private Long agentId;

    /** 自然语言编译来源（可空） */
    @Size(max = 1000, message = "策略来源不能超过 1000 个字符")
    private String sourceText;

    private Boolean enabled;

    private Integer sortOrder;
}
