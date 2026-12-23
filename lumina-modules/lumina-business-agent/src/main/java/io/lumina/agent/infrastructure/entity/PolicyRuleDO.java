package io.lumina.agent.infrastructure.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableLogic;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 策略规则 DO（D6 输出侧策略效果）
 *
 * @author Lumina Team
 * @since 3.15.0
 */
@Data
@TableName("lumina_policy_rule")
public class PolicyRuleDO {

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long tenantId;
    private String name;
    private String description;
    /** REDACT_INPUT / REDACT_OUTPUT / SUPPRESS_OUTPUT / INTERRUPT_OUTPUT */
    private String effect;
    /** KEYWORD / REGEX / PII */
    private String patternType;
    private String pattern;
    private String replacement;
    /** 只作用于这个 Agent（null = 全部） */
    private Long agentId;
    /** 自然语言编译来源（手工建的为空） */
    private String sourceText;
    private Integer enabled;
    private Integer sortOrder;
    private Long createBy;
    private LocalDateTime createTime;
    private LocalDateTime updateTime;

    @TableLogic
    @TableField("deleted")
    private Integer deleted;
}
