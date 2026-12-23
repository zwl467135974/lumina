package io.lumina.agent.policy;

import java.util.List;

/**
 * 自然语言策略编译器（D6）：把自然语言书写的策略编译成确定性规则草稿
 *
 * <p>编译只产出草稿（不落库）：调用方确认后再逐条保存为 {@link PolicyRule}——运行时只跑确定性检查。
 *
 * @author Lumina Team
 * @since 3.15.0
 */
public interface PolicyRuleCompiler {

    /** 规则草稿（尚未保存） */
    record Draft(String name, String description, String effect, String patternType, String pattern, String replacement) {
    }

    /**
     * @param drafts   编译出的合法规则草稿
     * @param warnings 被丢弃 / 需要人工确认的条目说明
     */
    record CompileResult(List<Draft> drafts, List<String> warnings) {
    }

    /**
     * 编译一段自然语言策略
     *
     * @throws RuntimeException 模型调用失败或未配置 API Key
     */
    CompileResult compile(String text);
}
