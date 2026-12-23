package io.lumina.agent.engine;

import io.lumina.agent.model.AgentConfig;
import io.lumina.agent.model.ExecuteResult;
import io.lumina.agent.model.MultimodalContent;
import io.lumina.agent.model.MultimodalImage;
import io.lumina.agent.model.StreamChunk;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

import java.util.List;

/**
 * Agent 执行引擎接口
 *
 * <p>Agent 执行引擎是 Lumina 框架的核心组件，负责根据业务类型和任务配置执行 Agent。
 *
 * @author Lumina Team
 * @since 1.0.0
 */
public interface AgentExecutionEngine {

    /**
     * 流式响应中断标记
     *
     * <p>客户端断开 / 执行错误导致流式响应未完成时，已生成的部分内容仍会落库并写入记忆，
     * 末尾追加此标记——保证会话记录"合成闭合"：下一轮对话模型与用户看到一致的中断事实，
     * 而不是丢失整段回复留下孤儿用户消息。
     *
     * @since 3.11.0
     */
    String INTERRUPTED_RESPONSE_MARKER = "\n\n[本次响应因中断未完成，内容可能不完整]";

    /**
     * 执行 Agent（响应式，带会话上下文）
     *
     * @param businessType    业务类型（如：customer-service、data-analysis）
     * @param task            任务描述
     * @param config          Agent 配置
     * @param conversationId  会话 ID（null 表示无会话上下文，即单轮无状态执行）
     * @return 执行结果（响应式）
     */
    Mono<ExecuteResult> execute(String businessType, String task, AgentConfig config, String conversationId);

    /**
     * 异步执行 Agent（阻塞等待结果，带会话上下文）
     *
     * @param conversationId 会话 ID（null 表示无会话上下文）
     */
    ExecuteResult executeSync(String businessType, String task, AgentConfig config, String conversationId);

    /**
     * 执行多模态 Agent（文本 + 图片/文档，阻塞等待结果）
     *
     * @param contents       多模态内容列表（图片或文档）
     * @param conversationId 会话 ID（null 表示无会话上下文）
     */
    ExecuteResult executeMultimodalSync(String businessType, String task, List<MultimodalContent> contents,
                                        AgentConfig config, String conversationId);

    /**
     * 流式执行 Agent，逐片段返回（用于 SSE 打字机效果，带会话上下文）
     *
     * @param conversationId 会话 ID（null 表示无会话上下文）
     */
    Flux<StreamChunk> executeStream(String businessType, String task, AgentConfig config, String conversationId);

    /**
     * 流式执行多模态 Agent（文本 + 图片/文档，逐片段返回，用于 SSE 打字机效果）
     *
     * @param contents       多模态内容列表（图片或文档）
     * @param conversationId 会话 ID（null 表示无会话上下文）
     */
    Flux<StreamChunk> executeMultimodalStream(String businessType, String task, List<MultimodalContent> contents,
                                              AgentConfig config, String conversationId);

    /**
     * 获取引擎名称
     */
    String getEngineName();

    /**
     * 清除指定 Agent 的内部缓存（Model / Toolkit）
     *
     * <p>当 Agent 配置变更（LLM 配置、工具白名单等）后调用，
     * 确保下次执行使用最新配置。
     *
     * @param agentId Agent ID（null 则不做任何操作）
     */
    default void evictCache(Long agentId) {
    }

    /**
     * 兼容重载：执行 Agent（无会话上下文）
     */
    default Mono<ExecuteResult> execute(String businessType, String task, AgentConfig config) {
        return execute(businessType, task, config, null);
    }

    /**
     * 兼容重载：异步执行 Agent（无会话上下文）
     */
    default ExecuteResult executeSync(String businessType, String task, AgentConfig config) {
        return executeSync(businessType, task, config, null);
    }

    /**
     * 兼容重载：执行多模态 Agent（无会话上下文）
     */
    default ExecuteResult executeMultimodalSync(String businessType, String task, List<MultimodalContent> contents,
                                               AgentConfig config) {
        return executeMultimodalSync(businessType, task, contents, config, null);
    }

    /**
     * 兼容重载：流式执行 Agent（无会话上下文）
     */
    default Flux<StreamChunk> executeStream(String businessType, String task, AgentConfig config) {
        return executeStream(businessType, task, config, null);
    }

    /**
     * 兼容重载：流式执行多模态 Agent（无会话上下文）
     */
    default Flux<StreamChunk> executeMultimodalStream(String businessType, String task, List<MultimodalContent> contents,
                                                       AgentConfig config) {
        return executeMultimodalStream(businessType, task, contents, config, null);
    }

    /**
     * 续跑一次中断的执行（C5，阻塞等待结果）：不重新构建上下文，用上次中断处的模型可见上下文继续
     *
     * <p>上下文（含续跑说明）、结果未知不重放的工具调用（续跑守卫）与续跑来源都在 {@link ResumeContext} 里；
     * 事件日志里这次执行是同一个 Turn 下的新 Run（kind = RESUME、首事件 RUN_RESUMED）。
     *
     * @param task           原任务描述（用于模型路由、追踪与 Run 的输入存档）
     * @param config         Agent 配置
     * @param conversationId 会话 ID（null 表示无会话）
     * @param resume         续跑上下文（不能为空）
     * @since 3.15.0
     */
    ExecuteResult resumeSync(String businessType, String task, AgentConfig config, String conversationId,
                             io.lumina.agent.journal.ResumeContext resume);
}
