package io.lumina.agent.service;

import io.lumina.agent.api.dto.AgUiRunRequest;
import reactor.core.publisher.Flux;

/**
 * AG-UI 协议服务
 *
 * <p>把 AG-UI 1.0 的 RunAgentInput 请求接入 Lumina 的 Agent 执行管线，输出 AG-UI 事件 JSON 流。
 *
 * @author Lumina Team
 * @since 3.15.0
 */
public interface AgUiService {

    /**
     * 执行一次 AG-UI run
     *
     * @param agentId Agent ID
     * @param request AG-UI 请求（messages/threadId/runId）
     * @return AG-UI 事件 JSON 字符串流（RUN_STARTED → ... → RUN_FINISHED / RUN_ERROR）
     */
    Flux<String> run(Long agentId, AgUiRunRequest request);
}
