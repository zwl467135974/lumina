package io.lumina.agent.api.vo;

import io.lumina.agent.policy.PolicyRuleCompiler;
import lombok.AllArgsConstructor;
import lombok.Data;

import java.util.List;

/**
 * 自然语言策略编译结果 VO（D6）：草稿（待确认后保存）+ 被丢弃 / 需人工确认的说明
 *
 * @author Lumina Team
 * @since 3.15.0
 */
@Data
@AllArgsConstructor
public class PolicyCompileVO {

    private List<PolicyRuleCompiler.Draft> drafts;
    private List<String> warnings;
}
