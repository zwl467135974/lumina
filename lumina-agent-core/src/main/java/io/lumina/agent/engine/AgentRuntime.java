package io.lumina.agent.engine;

import io.agentscope.core.model.Model;
import io.agentscope.core.tool.Toolkit;
import io.agentscope.core.message.Msg;
import io.lumina.agent.model.AgentConfig;
import reactor.core.publisher.Mono;

/**
 * Agent 类型执行器可用的受治理的运行时能力
 *
 * <p>自定义 Agent 类型（{@link AgentTypeHandler}）不要自己 new Model / Toolkit、不要直接 block SDK 的
 * Mono：经这里拿到的模型与工具集带缓存，并由引擎在模型配置 / 工具集变化时统一失效；{@link #invoke}
 * 把调用包进熔断器并带上 Trace 上下文。绕开它直连模型会漏掉熔断、Trace 与预算——引擎级治理的盲区。
 *
 * @author Lumina Team
 * @since 3.15.0
 */
public interface AgentRuntime {

    /**
     * 解析后的 LLM 配置（Agent 级优先，未设置的字段回退全局默认）
     */
    AgentConfig.LLMConfig llmConfig(AgentConfig config);

    /**
     * Agent 配置对应的 Model（带缓存）
     */
    Model model(AgentConfig config);

    /**
     * Agent 配置对应的 Toolkit（带缓存；工具已过白名单、只读门与安全管线的包装）
     */
    Toolkit toolkit(AgentConfig config);

    /**
     * 经熔断器与 Trace 上下文执行一次模型调用并等待结果
     *
     * @param call SDK 的调用（如 {@code agent.call(messages)}）
     * @return 模型回复
     */
    Msg invoke(Mono<Msg> call);
}
