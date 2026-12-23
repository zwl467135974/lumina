package io.lumina.agent.policy;

import java.util.regex.Pattern;

/**
 * 内置 PII 实体（D6 的 PII 匹配方式）：与 {@code OutputSanitizer} 的手机号 / 身份证 / 银行卡 / 邮箱同一套口径，另加密钥
 *
 * @author Lumina Team
 * @since 3.15.0
 */
public enum PolicyPiiEntity {

    PHONE(Pattern.compile("(?<![0-9])1[3-9]\\d{9}(?![0-9])")),
    ID_CARD(Pattern.compile("(?<![0-9])\\d{17}[0-9Xx](?![0-9Xx])")),
    BANK_CARD(Pattern.compile("(?<![0-9])\\d{16,19}(?![0-9])")),
    EMAIL(Pattern.compile("[a-zA-Z0-9._%+-]+@[a-zA-Z0-9.-]+\\.[a-zA-Z]{2,}")),
    /** API Key / Bearer 令牌一类的密钥串 */
    SECRET(Pattern.compile("sk-[A-Za-z0-9_-]{16,}|(?i)Bearer\\s+[A-Za-z0-9._-]{20,}"));

    private final Pattern pattern;

    PolicyPiiEntity(Pattern pattern) {
        this.pattern = pattern;
    }

    public Pattern pattern() {
        return pattern;
    }

    public static PolicyPiiEntity of(String value) {
        if (value == null) {
            return null;
        }
        for (PolicyPiiEntity entity : values()) {
            if (entity.name().equalsIgnoreCase(value.trim())) {
                return entity;
            }
        }
        throw new IllegalArgumentException("不支持的 PII 实体: " + value + "（可选 " + java.util.Arrays.toString(values()) + "）");
    }
}
