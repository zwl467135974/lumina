package io.lumina.agent.policy;

import java.util.regex.Pattern;

/**
 * 策略规则的匹配方式（D6）：确定性检查的三种形式
 *
 * @author Lumina Team
 * @since 3.15.0
 */
public enum PolicyPatternType {

    /** 关键字：子串匹配，不区分大小写 */
    KEYWORD,
    /** 正则：按写法编译（需要忽略大小写时在表达式里写 (?i)） */
    REGEX,
    /** 内置 PII 实体：pattern 写实体码（PHONE / ID_CARD / BANK_CARD / EMAIL / SECRET） */
    PII;

    public static PolicyPatternType of(String value) {
        if (value == null) {
            return null;
        }
        for (PolicyPatternType type : values()) {
            if (type.name().equalsIgnoreCase(value.trim())) {
                return type;
            }
        }
        return null;
    }

    /** 把一条规则编译成正则（失败抛 IllegalArgumentException） */
    public static Pattern compile(PolicyPatternType type, String pattern) {
        if (pattern == null || pattern.isBlank()) {
            throw new IllegalArgumentException("匹配内容不能为空");
        }
        switch (type) {
            case KEYWORD:
                return Pattern.compile(Pattern.quote(pattern), Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
            case REGEX:
                try {
                    return Pattern.compile(pattern);
                } catch (java.util.regex.PatternSyntaxException e) {
                    throw new IllegalArgumentException("匹配内容无法编译（正则）: " + e.getDescription(), e);
                }
            case PII:
                return PolicyPiiEntity.of(pattern).pattern();
            default:
                throw new IllegalArgumentException("不支持的匹配方式: " + type);
        }
    }
}
