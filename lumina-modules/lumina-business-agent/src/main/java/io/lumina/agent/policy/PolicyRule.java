package io.lumina.agent.policy;

import java.util.regex.Pattern;

/**
 * 一条策略规则（D6，领域模型）：效果 + 确定性匹配（关键字 / 正则 / 内置 PII 实体）+ 作用范围
 *
 * @author Lumina Team
 * @since 3.15.0
 */
public final class PolicyRule {

    /** 脱敏替换的默认文本（与工具参数预览的掩码一致） */
    public static final String DEFAULT_REPLACEMENT = "******";
    /** 规则名 / 匹配内容的最大长度 */
    public static final int NAME_MAX = 100;
    public static final int PATTERN_MAX = 1000;
    public static final int REPLACEMENT_MAX = 100;

    private final Long id;
    private final Long tenantId;
    private final String name;
    private final String description;
    private final PolicyEffect effect;
    private final PolicyPatternType patternType;
    private final String pattern;
    private final String replacement;
    private final Long agentId;
    private final String sourceText;
    private final boolean enabled;
    private final int sortOrder;
    private final Pattern compiled;

    private PolicyRule(Long id, Long tenantId, String name, String description, PolicyEffect effect,
                       PolicyPatternType patternType, String pattern, String replacement, Long agentId,
                       String sourceText, boolean enabled, int sortOrder, Pattern compiled) {
        this.id = id;
        this.tenantId = tenantId;
        this.name = name;
        this.description = description;
        this.effect = effect;
        this.patternType = patternType;
        this.pattern = pattern;
        this.replacement = replacement;
        this.agentId = agentId;
        this.sourceText = sourceText;
        this.enabled = enabled;
        this.sortOrder = sortOrder;
        this.compiled = compiled;
    }

    /**
     * 构造并校验一条规则（匹配内容当场编译，非法直接抛 IllegalArgumentException）
     */
    public static PolicyRule of(Long id, Long tenantId, String name, String description, PolicyEffect effect,
                                PolicyPatternType patternType, String pattern, String replacement, Long agentId,
                                String sourceText, boolean enabled, int sortOrder) {
        if (name == null || name.isBlank()) {
            throw new IllegalArgumentException("规则名称不能为空");
        }
        if (name.length() > NAME_MAX) {
            throw new IllegalArgumentException("规则名称不能超过 " + NAME_MAX + " 个字符");
        }
        if (effect == null) {
            throw new IllegalArgumentException("策略效果不能为空");
        }
        if (patternType == null) {
            throw new IllegalArgumentException("匹配方式不能为空");
        }
        if (pattern == null || pattern.isBlank()) {
            throw new IllegalArgumentException("匹配内容不能为空");
        }
        if (pattern.length() > PATTERN_MAX) {
            throw new IllegalArgumentException("匹配内容不能超过 " + PATTERN_MAX + " 个字符");
        }
        if (replacement != null && replacement.length() > REPLACEMENT_MAX) {
            throw new IllegalArgumentException("替换文本不能超过 " + REPLACEMENT_MAX + " 个字符");
        }
        Pattern compiled;
        try {
            compiled = PolicyPatternType.compile(patternType, pattern);
        } catch (IllegalArgumentException e) {
            throw e;
        } catch (RuntimeException e) {
            throw new IllegalArgumentException("匹配内容无法编译: " + e.getMessage());
        }
        return new PolicyRule(id, tenantId, name.trim(), description, effect, patternType, pattern.trim(), replacement,
                agentId, sourceText, enabled, sortOrder, compiled);
    }

    /** 脱敏用的替换文本（未配置时用默认掩码） */
    public String replacementText() {
        return replacement != null && !replacement.isBlank() ? replacement : DEFAULT_REPLACEMENT;
    }

    public Long getId() { return id; }
    public Long getTenantId() { return tenantId; }
    public String getName() { return name; }
    public String getDescription() { return description; }
    public PolicyEffect getEffect() { return effect; }
    public PolicyPatternType getPatternType() { return patternType; }
    public String getPattern() { return pattern; }
    public String getReplacement() { return replacement; }
    public Long getAgentId() { return agentId; }
    public String getSourceText() { return sourceText; }
    public boolean isEnabled() { return enabled; }
    public int getSortOrder() { return sortOrder; }
    public Pattern compiled() { return compiled; }
}
