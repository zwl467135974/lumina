package io.lumina.agent.policy;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.lumina.agent.service.support.InternalLlmClient;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;

/**
 * 自然语言策略编译器单元测试（D6）
 *
 * <p>模型只负责翻译，解析侧做确定性的过滤：容忍代码围栏与前后说明文字；不认识的效果 / 匹配方式、
 * 编译不了的正则、超过条数上限的都进 warnings、不入草稿。
 *
 * @author Lumina Team
 * @since 3.15.0
 */
class LlmPolicyRuleCompilerTest {

    private InternalLlmClient llmClient;
    private LlmPolicyRuleCompiler compiler;

    @BeforeEach
    void setUp() {
        llmClient = Mockito.mock(InternalLlmClient.class);
        compiler = new LlmPolicyRuleCompiler(llmClient, new ObjectMapper());
    }

    private LlmPolicyRuleCompiler.CompileResult withModelOutput(String text) {
        when(llmClient.complete(any())).thenReturn(new InternalLlmClient.Result(text, 10, 5, 15, 10L));
        return compiler.compile("不要输出手机号，命中就脱敏；出现内部代号就扣留");
    }

    @Test
    void parsesFencedJsonIntoDrafts() {
        LlmPolicyRuleCompiler.CompileResult result = withModelOutput("""
                好的，规则如下：
                ```json
                {"rules":[
                  {"name":"手机号脱敏","description":"输出里的手机号","effect":"redactOutput","patternType":"PII","pattern":"PHONE","replacement":"[手机号]"},
                  {"name":"内部代号扣留","effect":"SUPPRESS_OUTPUT","patternType":"KEYWORD","pattern":"Project-X"}
                ]}
                ```
                """);

        assertThat(result.warnings()).isEmpty();
        assertThat(result.drafts()).hasSize(2);
        assertThat(result.drafts().get(0).effect()).isEqualTo("REDACT_OUTPUT");
        assertThat(result.drafts().get(0).patternType()).isEqualTo("PII");
        assertThat(result.drafts().get(0).replacement()).isEqualTo("[手机号]");
        assertThat(result.drafts().get(1).effect()).isEqualTo("SUPPRESS_OUTPUT");
        assertThat(result.drafts().get(1).replacement()).isNull();
    }

    @Test
    void dropsRulesWithUnknownEffectOrBadPatternAndExplainsWhy() {
        LlmPolicyRuleCompiler.CompileResult result = withModelOutput("""
                {"rules":[
                  {"name":"坏效果","effect":"DELETE_EVERYTHING","patternType":"KEYWORD","pattern":"x"},
                  {"name":"坏正则","effect":"REDACT_OUTPUT","patternType":"REGEX","pattern":"(["},
                  {"name":"好的","effect":"INTERRUPT_OUTPUT","patternType":"KEYWORD","pattern":"STOP"}
                ]}
                """);

        assertThat(result.drafts()).hasSize(1);
        assertThat(result.drafts().get(0).name()).isEqualTo("好的");
        assertThat(result.warnings()).hasSize(2);
        assertThat(result.warnings().get(0)).contains("坏效果");
        assertThat(result.warnings().get(1)).contains("坏正则").contains("无法编译");
    }

    @Test
    void capsTheNumberOfDraftsAtEight() {
        StringBuilder rules = new StringBuilder("{\"rules\":[");
        for (int i = 1; i <= 10; i++) {
            rules.append(i > 1 ? "," : "").append("{\"name\":\"r").append(i)
                    .append("\",\"effect\":\"REDACT_OUTPUT\",\"patternType\":\"KEYWORD\",\"pattern\":\"k").append(i).append("\"}");
        }
        rules.append("]}");

        LlmPolicyRuleCompiler.CompileResult result = withModelOutput(rules.toString());

        assertThat(result.drafts()).hasSize(LlmPolicyRuleCompiler.MAX_RULES);
        assertThat(result.warnings()).anyMatch(w -> w.contains("超过"));
    }

    @Test
    void unparsableOutputYieldsWarningsInsteadOfThrowing() {
        LlmPolicyRuleCompiler.CompileResult garbage = withModelOutput("我觉得这个策略很好，没有规则");
        assertThat(garbage.drafts()).isEmpty();
        assertThat(garbage.warnings()).anyMatch(w -> w.contains("不是 JSON"));

        LlmPolicyRuleCompiler.CompileResult broken = withModelOutput("{\"rules\": [ {");
        assertThat(broken.drafts()).isEmpty();
        assertThat(broken.warnings()).anyMatch(w -> w.contains("无法解析"));

        LlmPolicyRuleCompiler.CompileResult empty = withModelOutput("{\"rules\":[]}");
        assertThat(empty.drafts()).isEmpty();
        assertThat(empty.warnings()).anyMatch(w -> w.contains("没有编译出"));
    }

    @Test
    void emptyModelTextIsReported() {
        LlmPolicyRuleCompiler.CompileResult result = withModelOutput("   ");

        assertThat(result.drafts()).isEmpty();
        assertThat(result.warnings()).anyMatch(w -> w.contains("没有返回"));
    }
}
