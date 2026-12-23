package io.lumina.agent.policy;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.agentscope.core.message.Msg;
import io.agentscope.core.message.MsgRole;
import io.lumina.agent.service.support.InternalLlmClient;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;

/**
 * 用内部 LLM 通道把自然语言策略编译成规则草稿（D6）
 *
 * <p>走 {@link InternalLlmClient}（预算 / 熔断 / Trace / token 计量与其它内部调用一致）。
 * 模型只负责"翻译"；每一条草稿仍按 {@link PolicyRule#of} 的同一套校验（效果 / 匹配方式 / 正则可编译）过滤，
 * 不合法的进 warnings、不入草稿。
 *
 * @author Lumina Team
 * @since 3.15.0
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class LlmPolicyRuleCompiler implements PolicyRuleCompiler {

    static final String PURPOSE = "policy-compiler";
    static final int MAX_RULES = 8;
    static final int MAX_INPUT_CHARS = 2000;

    static final String SYSTEM_PROMPT = """
            你是策略规则编译器。把用户用自然语言写的输出侧策略编译成确定性检查规则，只输出 JSON，不要任何解释。
            输出格式：{"rules":[{"name":"规则名（不超过 30 字）","description":"说明","effect":"REDACT_INPUT|REDACT_OUTPUT|SUPPRESS_OUTPUT|INTERRUPT_OUTPUT","patternType":"KEYWORD|REGEX|PII","pattern":"匹配内容","replacement":"脱敏替换文本，可空"}]}
            规则含义：
            - REDACT_INPUT：输入侧脱敏，模型看到的输入里命中的片段替换为 replacement（默认 ******）
            - REDACT_OUTPUT：输出侧脱敏，回复里命中的片段替换为 replacement（默认 ******）
            - SUPPRESS_OUTPUT：命中时扣留整段回复等待人工复核
            - INTERRUPT_OUTPUT：命中时中断正在输出的回复
            patternType 取值：
            - KEYWORD：明确的关键字（子串匹配，不区分大小写）
            - REGEX：需要模式匹配时用 Java 正则
            - PII：手机号 / 身份证 / 银行卡 / 邮箱 / 密钥，pattern 填 PHONE / ID_CARD / BANK_CARD / EMAIL / SECRET
            要求：一条自然语言可能对应多条规则；每条规则只做一件事；最多 %d 条；没有可编译的策略时输出 {"rules":[]}。
            """.formatted(MAX_RULES);

    private final InternalLlmClient llmClient;
    private final ObjectMapper objectMapper;

    @Override
    public CompileResult compile(String text) {
        if (text == null || text.isBlank()) {
            throw new IllegalArgumentException("策略描述不能为空");
        }
        String input = text.length() > MAX_INPUT_CHARS ? text.substring(0, MAX_INPUT_CHARS) : text;
        InternalLlmClient.Result result = llmClient.complete(InternalLlmClient.Request.builder()
                .purpose(PURPOSE)
                .systemPrompt(SYSTEM_PROMPT)
                .messages(List.of(Msg.builder().role(MsgRole.USER).textContent(input).build()))
                .build());
        return parse(result != null ? result.text() : null, text);
    }

    /**
     * 解析模型输出为规则草稿（容忍代码围栏与前后多余文字；不合法的规则进 warnings）
     */
    CompileResult parse(String raw, String sourceText) {
        List<String> warnings = new ArrayList<>();
        if (raw == null || raw.isBlank()) {
            warnings.add("模型没有返回内容");
            return new CompileResult(List.of(), warnings);
        }
        String json = extractJson(raw);
        if (json == null) {
            warnings.add("模型返回的不是 JSON，无法解析");
            return new CompileResult(List.of(), warnings);
        }
        JsonNode root;
        try {
            root = objectMapper.readTree(json);
        } catch (Exception e) {
            warnings.add("模型返回的 JSON 无法解析: " + e.getMessage());
            return new CompileResult(List.of(), warnings);
        }
        JsonNode rulesNode = root.isArray() ? root : root.path("rules");
        if (!rulesNode.isArray()) {
            warnings.add("模型返回的 JSON 里没有 rules 数组");
            return new CompileResult(List.of(), warnings);
        }
        List<Draft> drafts = new ArrayList<>();
        int index = 0;
        for (JsonNode node : rulesNode) {
            index++;
            if (drafts.size() >= MAX_RULES) {
                warnings.add("超过 " + MAX_RULES + " 条规则，后面的已忽略");
                break;
            }
            String name = node.path("name").asText("").trim();
            String effectRaw = node.path("effect").asText("");
            String patternTypeRaw = node.path("patternType").asText("");
            String pattern = node.path("pattern").asText("").trim();
            String replacement = node.path("replacement").isTextual() ? node.path("replacement").asText().trim() : null;
            PolicyEffect effect = PolicyEffect.of(effectRaw);
            PolicyPatternType patternType = PolicyPatternType.of(patternTypeRaw);
            if (effect == null || patternType == null) {
                warnings.add("第 " + index + " 条（" + name + "）的效果或匹配方式不认识: "
                        + effectRaw + " / " + patternTypeRaw);
                continue;
            }
            try {
                PolicyRule.of(null, null, name.isEmpty() ? "规则" + index : name, node.path("description").asText(null),
                        effect, patternType, pattern, replacement == null || replacement.isEmpty() ? null : replacement,
                        null, sourceText, true, drafts.size() + 1);
                drafts.add(new Draft(name.isEmpty() ? "规则" + index : name, node.path("description").asText(null),
                        effect.name(), patternType.name(), pattern, replacement == null || replacement.isEmpty() ? null : replacement));
            } catch (IllegalArgumentException e) {
                warnings.add("第 " + index + " 条（" + name + "）不合法: " + e.getMessage());
            }
        }
        if (drafts.isEmpty() && warnings.isEmpty()) {
            warnings.add("模型没有编译出可用的规则");
        }
        return new CompileResult(List.copyOf(drafts), List.copyOf(warnings));
    }

    /** 从模型输出里截出 JSON 主体（容忍 ```json 围栏与前后说明文字） */
    static String extractJson(String raw) {
        String text = raw.trim();
        int start = text.indexOf('{');
        int end = text.lastIndexOf('}');
        if (start < 0 || end <= start) {
            return null;
        }
        return text.substring(start, end + 1);
    }
}
