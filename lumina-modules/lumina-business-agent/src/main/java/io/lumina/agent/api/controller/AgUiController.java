package io.lumina.agent.api.controller;

import io.lumina.agent.api.dto.AgUiRunRequest;
import io.lumina.agent.service.AgUiService;
import io.lumina.common.annotation.RequirePermission;
import io.lumina.framework.audit.annotation.Audit;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.MediaType;
import org.springframework.http.codec.ServerSentEvent;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import reactor.core.publisher.Flux;

/**
 * AG-UI 协议 Controller
 *
 * <p>AG-UI 1.0 事件流入口：{@code POST /api/v1/agents/{id}/agui/run}，请求体为 AG-UI
 * RunAgentInput（threadId/runId/messages…），响应为 SSE，每条 {@code data:} 是一个 AG-UI 事件 JSON
 * （RUN_STARTED / TEXT_MESSAGE_START / TEXT_MESSAGE_CONTENT / TEXT_MESSAGE_END / RUN_FINISHED 等）。
 *
 * <p>权限与 OpenAI 兼容、A2A 入口一致：{@code agent:execute}（API Token 的默认 scope）。
 *
 * @author Lumina Team
 * @since 3.15.0
 */
@Slf4j
@Tag(name = "AG-UI 协议", description = "AG-UI 1.0 事件流入口（SSE）")
@RestController
@RequestMapping("/api/v1/agents")
@RequirePermission("agent:execute")
@Validated
@RequiredArgsConstructor
public class AgUiController {

    private final AgUiService agUiService;

    /**
     * AG-UI run（SSE，每个事件 data 为 AG-UI 事件 JSON）
     */
    @Audit(module = "agent", action = "EXECUTE", description = "AG-UI协议执行Agent")
    @Operation(summary = "AG-UI 事件流执行 Agent")
    @PostMapping(value = "/{id}/agui/run", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public Flux<ServerSentEvent<String>> run(@PathVariable("id") Long id,
                                             @Valid @RequestBody AgUiRunRequest request) {
        log.info("AG-UI 执行: agentId={}, threadId={}, runId={}, messages={}", id,
                request.getThreadId(), request.getRunId(),
                request.getMessages() != null ? request.getMessages().size() : 0);
        return agUiService.run(id, request)
                .map(payload -> ServerSentEvent.<String>builder().data(payload).build());
    }
}
