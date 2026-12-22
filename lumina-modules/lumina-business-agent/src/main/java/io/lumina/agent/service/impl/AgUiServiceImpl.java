package io.lumina.agent.service.impl;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.lumina.agent.api.dto.AgUiRunRequest;
import io.lumina.agent.event.AgentEvent;
import io.lumina.agent.event.AgUiEventEncoder;
import io.lumina.agent.event.StreamChunkEventMapper;
import io.lumina.agent.model.StreamChunk;
import io.lumina.agent.service.AgentService;
import io.lumina.agent.service.AgUiService;
import io.lumina.common.core.ErrorCode;
import io.lumina.common.exception.BusinessException;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import reactor.core.publisher.Flux;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * AG-UI 协议服务实现
 *
 * <p>复用 {@link AgentService#executeAgentStream} 的完整执行管线（限流/预算/注入检测/审计/记忆），
 * 再把 StreamChunk 还原为 {@link AgentEvent} 交给 {@link AgUiEventEncoder} 编码：
 * RUN_STARTED → （REASONING_START/… → REASONING_END）→ TOOL_CALL_* → TEXT_MESSAGE_START/CONTENT/END →
 * RUN_FINISHED；执行出错（ERROR 分片或流异常）时以 RUN_ERROR 终止，不再补 RUN_FINISHED。
 *
 * <p>与 OpenAI 兼容入口一致，AG-UI 请求每次携带完整历史，服务端无状态执行（不绑定会话），
 * threadId/runId 仅作为协议标识贯穿事件流。
 *
 * @author Lumina Team
 * @since 3.15.0
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class AgUiServiceImpl implements AgUiService {

    private final AgentService agentService;

    private final ObjectMapper objectMapper;

    @Override
    public Flux<String> run(Long agentId, AgUiRunRequest request) {
        String task = composeTask(request);
        String threadId = hasText(request.getThreadId())
                ? request.getThreadId() : "thread-" + UUID.randomUUID();
        String runId = hasText(request.getRunId())
                ? request.getRunId() : "run-" + UUID.randomUUID();

        // 同步触发校验（Agent 不存在/未激活、任务为空、限流等）由 executeAgentStream 直接抛出，
        // 与旧 SSE 入口一致交由 EventStreamExceptionResolver 输出业务错误
        Flux<StreamChunk> chunks = agentService.executeAgentStream(agentId, task, null, null);

        AgUiEventEncoder encoder = new AgUiEventEncoder(objectMapper);
        StreamChunkEventMapper mapper = new StreamChunkEventMapper(objectMapper);
        AtomicBoolean runErrored = new AtomicBoolean(false);

        Flux<String> start = Flux.defer(() -> Flux.fromIterable(encoder.start(threadId, runId)));
        Flux<String> body = chunks
                .concatMapIterable(chunk -> encodeChunk(encoder, mapper, chunk, runErrored))
                .onErrorResume(e -> {
                    log.warn("AG-UI 流式执行失败: agentId={}, threadId={}, runId={}, error={}",
                            agentId, threadId, runId, e.getMessage());
                    runErrored.set(true);
                    return Flux.defer(() -> Flux.fromIterable(encoder.error(
                            e.getMessage() != null ? e.getMessage() : "Agent 执行失败",
                            "EXECUTION_ERROR")));
                });
        Flux<String> end = Flux.defer(() -> {
            if (runErrored.get()) {
                return Flux.empty();
            }
            return Flux.fromIterable(encoder.finish(threadId, runId));
        });
        return Flux.concat(start, body, end);
    }

    /**
     * StreamChunk → AG-UI 事件载荷（ERROR 分片转为 RUN_ERROR 并标记终止）
     */
    private List<String> encodeChunk(AgUiEventEncoder encoder, StreamChunkEventMapper mapper,
                                      StreamChunk chunk, AtomicBoolean runErrored) {
        List<String> out = new ArrayList<>();
        for (AgentEvent event : mapper.fromChunk(chunk, "assistant")) {
            if (event instanceof AgentEvent.RunError error) {
                runErrored.set(true);
                out.addAll(encoder.error(error.message(), error.code()));
            } else {
                out.addAll(encoder.encodeAll(event));
            }
        }
        return out;
    }

    /**
     * 拼装 messages → 单 task 字符串（与 OpenAI 兼容入口同一规则）
     *
     * <p>system/developer 消息作为任务前缀；多轮历史按用户/助手逐行拼接；最后一条用户消息为当前任务。
     */
    private String composeTask(AgUiRunRequest request) {
        if (request == null || request.getMessages() == null || request.getMessages().isEmpty()) {
            throw new BusinessException(ErrorCode.AGENT_TASK_EMPTY);
        }
        StringBuilder systemPrefix = new StringBuilder();
        List<AgUiRunRequest.Message> turns = new ArrayList<>();
        for (AgUiRunRequest.Message message : request.getMessages()) {
            if (message == null || !hasText(message.getContent())) {
                continue;
            }
            String role = message.getRole() != null ? message.getRole() : "";
            if ("system".equalsIgnoreCase(role) || "developer".equalsIgnoreCase(role)) {
                if (systemPrefix.length() > 0) {
                    systemPrefix.append("\n");
                }
                systemPrefix.append(message.getContent());
            } else if ("tool".equalsIgnoreCase(role)) {
                // 工具结果由服务端执行产生，客户端回传的历史工具结果不进入任务文本
                continue;
            } else {
                turns.add(message);
            }
        }
        if (turns.isEmpty()) {
            throw new BusinessException(ErrorCode.AGENT_TASK_EMPTY);
        }

        StringBuilder task = new StringBuilder();
        if (systemPrefix.length() > 0) {
            task.append("[系统指令]\n").append(systemPrefix).append("\n\n");
        }
        if (turns.size() == 1) {
            task.append(turns.get(0).getContent());
        } else {
            task.append("[对话历史]\n");
            for (int i = 0; i < turns.size() - 1; i++) {
                AgUiRunRequest.Message turn = turns.get(i);
                String label = "assistant".equalsIgnoreCase(turn.getRole()) ? "助手" : "用户";
                task.append(label).append("：").append(turn.getContent()).append("\n");
            }
            task.append("\n[当前任务]\n").append(turns.get(turns.size() - 1).getContent());
        }
        return task.toString();
    }

    private boolean hasText(String value) {
        return value != null && !value.isBlank();
    }
}
