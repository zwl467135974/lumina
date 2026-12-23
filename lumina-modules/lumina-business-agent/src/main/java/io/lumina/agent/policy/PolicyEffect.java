package io.lumina.agent.policy;

/**
 * 策略效果（D6）：对标 AWS AgentCore Policy 的四种输出侧效果
 *
 * <ul>
 *   <li>{@link #REDACT_INPUT}：输入侧——模型看到的输入里命中的片段替换成脱敏文本</li>
 *   <li>{@link #REDACT_OUTPUT}：输出侧——命中的片段替换成脱敏文本（流式下经回扣缓冲，不让命中片段先流出去）</li>
 *   <li>{@link #SUPPRESS_OUTPUT}：输出侧——扣留整段响应待人工复核，调用方拿到的是占位文本 + 复核单号</li>
 *   <li>{@link #INTERRUPT_OUTPUT}：输出侧——在命中处中断输出（流式：停止上游、在命中处截断并给出中断说明）</li>
 * </ul>
 *
 * @author Lumina Team
 * @since 3.15.0
 */
public enum PolicyEffect {

    REDACT_INPUT("redactInput", "脱敏输入", false),
    REDACT_OUTPUT("redactOutput", "脱敏输出", true),
    SUPPRESS_OUTPUT("suppressOutput", "扣留输出", true),
    INTERRUPT_OUTPUT("interruptOutput", "中断输出", true);

    private final String code;
    private final String label;
    private final boolean outputSide;

    PolicyEffect(String code, String label, boolean outputSide) {
        this.code = code;
        this.label = label;
        this.outputSide = outputSide;
    }

    /** 策略文档里的名字（redactInput 等） */
    public String code() {
        return code;
    }

    public String label() {
        return label;
    }

    public boolean outputSide() {
        return outputSide;
    }

    public static PolicyEffect of(String value) {
        if (value == null) {
            return null;
        }
        for (PolicyEffect effect : values()) {
            if (effect.name().equalsIgnoreCase(value.trim()) || effect.code.equalsIgnoreCase(value.trim())) {
                return effect;
            }
        }
        return null;
    }
}
