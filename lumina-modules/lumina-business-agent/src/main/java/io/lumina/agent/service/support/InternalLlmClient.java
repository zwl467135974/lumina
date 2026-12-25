package io.lumina.agent.service.support;

import io.agentscope.core.ReActAgent;
import io.agentscope.core.message.Msg;
import io.agentscope.core.model.ChatUsage;
import io.agentscope.core.model.Model;
import io.agentscope.core.tool.Toolkit;
import io.lumina.agent.config.LuminaAgentProperties;
import io.lumina.agent.model.AgentConfig;
import io.lumina.agent.model.ChatModelFactory;
import io.lumina.agent.resilience.LlmResilienceWrapper;
import io.lumina.agent.service.BudgetService;
import io.lumina.agent.tracing.TraceCollector;
import io.lumina.agent.tracing.TraceContext;
import io.lumina.agent.tracing.TraceStep;
import io.lumina.common.core.BaseContext;
import io.micrometer.core.instrument.MeterRegistry;
import lombok.Builder;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Mono;

import java.util.List;

/**
 * 内部 LLM 调用薄通道（收编影子直连）
 *
 * <p>上下文摘要、反思记忆、记忆整理、复杂度路由、LLM 评分这五处原先各自 {@code new ReActAgent().call().block()}：
 * 模型工厂、API Key 解析各写一份，绕过了引擎的熔断 / 预算 / Trace / token 计量。统一走这里后：
 * <ul>
 *   <li><b>模型</b>：{@link ChatModelFactory} + 全局默认配置（与引擎同一套创建逻辑）</li>
 *   <li><b>熔断与重试</b>：{@link LlmResilienceWrapper}（与 Agent 执行共用同一个熔断器，内部调用异常也能触发熔断保护）</li>
 *   <li><b>预算</b>：有归属 Agent 时先 {@link BudgetService#checkBudget(Long, String)}，预算耗尽与前台一样拒绝</li>
 *   <li><b>Trace</b>：每次调用落一行 {@code agent_type=INTERNAL_LLM}、{@code agent_name=internal:<purpose>} 的
 *       Trace（含 token 用量与耗时），用 {@link TraceCollector#saveStandalone} 落库，不碰调用线程上正在进行的执行 Trace</li>
 *   <li><b>指标</b>：{@code agent.internal.llm.calls{purpose,result}}、{@code agent.internal.llm.tokens{purpose,kind}}</li>
 * </ul>
 *
 * <p>失败一律抛出（预算超限是 {@code BusinessException}，熔断打开是 Resilience4j 的异常），由调用方决定降级
 * （摘要放弃、记忆提取跳过、路由回退默认模型、评分回退包含评分）——与收编前各调用方的 try/catch 语义一致。
 *
 * @author Lumina Team
 * @since 3.15.0
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class InternalLlmClient {

    /** Trace 的 agent_type 标记（区别于真实 Agent 执行） */
    public static final String AGENT_TYPE = TraceContext.AGENT_TYPE_INTERNAL_LLM;

    private static final String METRIC_CALLS = "agent.internal.llm.calls";

    private static final String METRIC_TOKENS = "agent.internal.llm.tokens";

    private static final int MAX_NAME_CHARS = 100;

    /** 这次调用的 Trace：{@link #invoke} 把它经 Reactor Context 交给 Tracer（调用线程上取，用完即清） */
    private final ThreadLocal<TraceContext> currentTrace = new ThreadLocal<>();

    private final ChatModelFactory chatModelFactory;

    private final LuminaAgentProperties agentProperties;

    private final LlmResilienceWrapper llmResilience;

    private final TraceCollector traceCollector;

    private final BudgetService budgetService;

    private final ObjectProvider<MeterRegistry> meterRegistry;

    /**
     * 一次单轮文本调用（无工具、无会话状态）
     *
     * @param purpose          调用目的（日志 / 指标 / Trace 名，如 context-summarizer）
     * @param agentId          归属 Agent（预算检查与 Trace 归因）；为空回退 {@code BaseContext.getAgentId()}
     * @param conversationUuid 归属会话；为空回退 {@code BaseContext.getConversationId()}
     * @param systemPrompt     系统提示词
     * @param messages         消息列表（最后一条通常是本次指令）
     * @param llmConfig        模型覆盖（如路由用 simpleModel、摘要限 maxTokens）；为空用全局默认
     * @param checkBudget      是否做预算检查（为空按 true；仅在调用方已确认无需检查时显式关闭）
     */
    @Builder
    public record Request(
            String purpose,
            Long agentId,
            String conversationUuid,
            String systemPrompt,
            List<Msg> messages,
            AgentConfig.LLMConfig llmConfig,
            Boolean checkBudget
    ) {
    }

    /**
     * @param text             模型返回文本（可能为空）
     * @param promptTokens     输入 token
     * @param completionTokens 输出 token
     * @param totalTokens      总 token
     * @param durationMs       耗时
     */
    public record Result(String text, int promptTokens, int completionTokens, int totalTokens, long durationMs) {
    }

    /**
     * 执行一次内部 LLM 调用
     *
     * @throws RuntimeException 预算超限、熔断打开、模型调用失败或未配置 API Key
     */
    public Result complete(Request request) {
        if (request == null || request.purpose() == null || request.purpose().isBlank()) {
            throw new IllegalArgumentException("InternalLlmClient 需要 purpose");
        }
        String purpose = request.purpose();
        Long agentId = request.agentId() != null ? request.agentId() : BaseContext.getAgentId();
        String conversationUuid = request.conversationUuid() != null
                ? request.conversationUuid() : BaseContext.getConversationId();

        TraceContext trace = new TraceContext();
        trace.setAgentName(abbreviate(AGENT_TYPE.toLowerCase() + ":" + purpose));
        trace.setAgentType(AGENT_TYPE);
        trace.setAgentId(agentId);
        trace.setConversationUuid(conversationUuid);
        trace.setTaskUuid(BaseContext.getTaskUuid());
        trace.setTenantId(BaseContext.getTenantId());
        trace.setCreateBy(BaseContext.getUserId());
        trace.setInputText(describeInput(purpose, request.messages()));

        long start = System.currentTimeMillis();
        currentTrace.set(trace);
        try {
            boolean checkBudget = request.checkBudget() == null || request.checkBudget();
            if (checkBudget && agentId != null) {
                budgetService.checkBudget(agentId, conversationUuid);
            }
            Model model = chatModelFactory.create(
                    request.llmConfig() != null ? request.llmConfig() : new AgentConfig.LLMConfig(),
                    agentProperties.getLlm(), resolveApiKey());
            Msg response = llmResilience.execute("internal-llm:" + purpose,
                    () -> invoke(purpose, model, request.systemPrompt() != null ? request.systemPrompt() : "",
                            request.messages() != null ? request.messages() : List.of()));

            long elapsed = System.currentTimeMillis() - start;
            String text = response != null ? response.getTextContent() : null;
            ChatUsage usage = response != null ? response.getChatUsage() : null;
            int promptTokens = usage != null ? usage.getInputTokens() : 0;
            int completionTokens = usage != null ? usage.getOutputTokens() : 0;
            int totalTokens = usage != null && usage.getTotalTokens() > 0
                    ? usage.getTotalTokens() : promptTokens + completionTokens;

            finishTrace(trace, purpose, text, promptTokens, completionTokens, elapsed, true, null, model);
            record(purpose, "success", promptTokens, completionTokens);
            log.debug("内部 LLM 调用完成: purpose={}, tokens={}/{}, 耗时 {}ms",
                    purpose, promptTokens, completionTokens, elapsed);
            return new Result(text, promptTokens, completionTokens, totalTokens, elapsed);
        } catch (RuntimeException e) {
            long elapsed = System.currentTimeMillis() - start;
            finishTrace(trace, purpose, null, 0, 0, elapsed, false, e.getMessage(), null);
            record(purpose, "failed", 0, 0);
            throw e;
        } finally {
            currentTrace.remove();
        }
    }

    /**
     * 真正发起模型调用（测试用 spy 替身绕过真实模型）
     *
     * <p>这次调用的 Trace 经 Reactor Context 交给 Tracer：模型调用那一步由 Tracer 记在内部调用自己的 Trace 上
     * （带模型 / 协议 / 执行者归因，成本账本按它计价）。不这么做的话，调用线程上正有一个执行 Trace 时
     * （同步执行线程里触发的上下文摘要）Tracer 会经 ThreadLocal 兜底把这一步记到那个执行上——同一笔用量落两条 Trace，
     * 成本算两遍。
     */
    Msg invoke(String purpose, Model model, String systemPrompt, List<Msg> messages) {
        ReActAgent agent = ReActAgent.builder()
                .name("InternalLlm-" + abbreviate(purpose))
                .sysPrompt(systemPrompt)
                .model(model)
                .toolkit(new Toolkit())
                .build();
        Mono<Msg> call = agent.call(messages);
        TraceContext trace = currentTrace.get();
        if (trace != null) {
            call = call.contextWrite(ctx -> ctx.put(TraceContext.KEY, trace));
        }
        return call.block();
    }

    /**
     * 解析 API Key：全局配置优先，回退环境变量（与原五处各自的解析逻辑一致，这里只留一份）
     */
    String resolveApiKey() {
        String apiKey = agentProperties.getLlm().getApiKey();
        if (apiKey != null && !apiKey.isBlank()) {
            return apiKey;
        }
        apiKey = System.getenv("LLM_API_KEY");
        if (apiKey != null && !apiKey.isBlank()) {
            return apiKey;
        }
        apiKey = System.getenv("DASHSCOPE_API_KEY");
        if (apiKey != null && !apiKey.isBlank()) {
            log.warn("内部 LLM 调用使用已废弃的 DASHSCOPE_API_KEY，请改用 LLM_API_KEY");
            return apiKey;
        }
        throw new IllegalStateException("LLM API Key 未配置，请在 Nacos 或环境变量中设置 lumina.agent.llm.api-key 或 LLM_API_KEY");
    }

    private void finishTrace(TraceContext trace, String purpose, String text, int promptTokens,
                             int completionTokens, long elapsed, boolean success, String error, Model model) {
        try {
            // 经 Tracer 执行时模型调用那一步已经由它记好（带模型 / 协议 / 执行者归因）；没经过 Tracer
            // （测试替身、Tracer 未注册）才在这里补记
            boolean traced = trace.getSteps().stream().anyMatch(step -> step.getPromptTokens() != null);
            if (!traced) {
                TraceStep step = trace.newStep("REASONING", "内部 LLM 调用: " + purpose);
                step.setPromptTokens(promptTokens);
                step.setCompletionTokens(completionTokens);
                step.setDurationMs(elapsed);
                step.setActorType(TraceStep.ACTOR_INTERNAL_LLM);
                step.setActor(trace.getAgentName());
                if (model != null) {
                    step.setModel(model.getModelName());
                    step.setProvider(chatModelFactory.providerOf(model).orElse(null));
                }
                step.finish();
                trace.addStep(step);
            }
            if (success) {
                trace.markSuccess(text != null ? text : "");
            } else {
                trace.markFailed(error != null ? error : "failed");
            }
            traceCollector.saveStandalone(trace);
        } catch (Exception e) {
            log.debug("内部 LLM 调用 Trace 组装失败（不影响调用）: {}", e.getMessage());
        }
    }

    private void record(String purpose, String result, int promptTokens, int completionTokens) {
        MeterRegistry registry = meterRegistry.getIfAvailable();
        if (registry == null) {
            return;
        }
        registry.counter(METRIC_CALLS, "purpose", purpose, "result", result).increment();
        if (promptTokens > 0) {
            registry.counter(METRIC_TOKENS, "purpose", purpose, "kind", "input").increment(promptTokens);
        }
        if (completionTokens > 0) {
            registry.counter(METRIC_TOKENS, "purpose", purpose, "kind", "output").increment(completionTokens);
        }
    }

    /** Trace 输入摘要：目的 + 最后一条消息（截断由 TraceContext.setInputText 统一做） */
    private static String describeInput(String purpose, List<Msg> messages) {
        String last = "";
        if (messages != null) {
            for (int i = messages.size() - 1; i >= 0; i--) {
                Msg m = messages.get(i);
                if (m != null && m.getTextContent() != null && !m.getTextContent().isBlank()) {
                    last = m.getTextContent();
                    break;
                }
            }
        }
        return "[" + purpose + "] " + last;
    }

    private static String abbreviate(String text) {
        return text.length() <= MAX_NAME_CHARS ? text : text.substring(0, MAX_NAME_CHARS);
    }
}
