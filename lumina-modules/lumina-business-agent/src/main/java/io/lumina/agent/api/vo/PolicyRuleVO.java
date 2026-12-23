package io.lumina.agent.api.vo;

import lombok.Data;

import java.time.LocalDateTime;

/**
 * 策略规则 VO（D6）
 *
 * @author Lumina Team
 * @since 3.15.0
 */
@Data
public class PolicyRuleVO {

    private Long id;
    private String name;
    private String description;
    /** REDACT_INPUT / REDACT_OUTPUT / SUPPRESS_OUTPUT / INTERRUPT_OUTPUT */
    private String effect;
    /** KEYWORD / REGEX / PII */
    private String patternType;
    private String pattern;
    private String replacement;
    private Long agentId;
    private String sourceText;
    private Boolean enabled;
    private Integer sortOrder;
    private LocalDateTime createTime;
    private LocalDateTime updateTime;
}
