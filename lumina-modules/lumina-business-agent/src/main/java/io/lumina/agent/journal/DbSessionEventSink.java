package io.lumina.agent.journal;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.lumina.agent.infrastructure.entity.SessionEventDO;
import io.lumina.agent.infrastructure.entity.SessionRunDO;
import io.lumina.agent.infrastructure.mapper.SessionEventMapper;
import io.lumina.agent.infrastructure.mapper.SessionRunMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.List;

/**
 * 会话事件日志的落盘出口（MySQL）
 *
 * <p>契约：{@link #append} 返回即表示这批事件已持久化——工具调用意图依赖这一点做写前日志。
 * 一个 Turn 下的 Run 序号由 {@code (turn_id, run_no)} 唯一键守护：同一 Turn 并发开 Run 时换下一个序号重试。
 * RUN_FINISHED 随事件一起到达时，同一事务里把 Run 行写成终态。
 *
 * <p>调用线程是执行线程或 ForkJoinPool 公共池，没有请求线程的租户上下文：Mapper 的写方法跳过租户插件、显式带租户。
 *
 * @author Lumina Team
 * @since 3.15.0
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class DbSessionEventSink implements SessionEventSink {

    /** 首次执行（断点续跑的 Run 记 RESUME） */
    static final String KIND_INITIAL = "INITIAL";
    static final String KIND_RESUME = "RESUME";
    static final String STATUS_RUNNING = "RUNNING";
    /** 同一 Turn 并发开 Run 时的序号重试次数 */
    static final int MAX_RUN_NO_ATTEMPTS = 5;

    private final SessionRunMapper runMapper;
    private final SessionEventMapper eventMapper;
    private final ObjectMapper objectMapper;

    @Override
    public int openRun(SessionRunInfo info) {
        Long tenantId = tenantIdOf(info);
        DuplicateKeyException lastConflict = null;
        for (int attempt = 1; attempt <= MAX_RUN_NO_ATTEMPTS; attempt++) {
            SessionRunDO row = new SessionRunDO();
            fill(row, info, tenantId);
            row.setRunNo(runMapper.selectMaxRunNo(info.turnId(), tenantId) + 1);
            try {
                runMapper.insertRun(row);
                return row.getRunNo();
            } catch (DuplicateKeyException e) {
                // 同一 Turn 的另一个 Run 抢先落了同一个序号
                lastConflict = e;
            }
        }
        throw new IllegalStateException("无法为 Turn " + info.turnId() + " 分配 Run 序号（" + MAX_RUN_NO_ATTEMPTS + " 次冲突）", lastConflict);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void append(SessionRunInfo info, List<SessionEventRecord> events) {
        Long tenantId = tenantIdOf(info);
        List<SessionEventDO> rows = new ArrayList<>(events.size());
        String finishStatus = null;
        boolean incomplete = false;
        for (SessionEventRecord event : events) {
            rows.add(toRow(info, event, tenantId));
            if (SessionEventType.RUN_FINISHED.equals(event.type())) {
                JsonNode payload = readPayload(event.payload());
                finishStatus = payload.path("status").asText("FINISHED");
                incomplete |= payload.path("incomplete").asBoolean(false);
            }
        }
        eventMapper.insertBatch(rows);
        if (finishStatus != null) {
            runMapper.finishRun(info.runId(), tenantId, finishStatus, incomplete ? 1 : 0);
        }
    }

    private static void fill(SessionRunDO row, SessionRunInfo info, Long tenantId) {
        row.setTenantId(tenantId);
        row.setTurnId(info.turnId());
        row.setRunId(info.runId());
        row.setAgentId(info.agentId());
        row.setAgentName(info.agentName());
        row.setAgentType(info.agentType());
        row.setConversationUuid(info.conversationUuid());
        row.setTaskUuid(info.taskUuid());
        row.setUserId(info.userId());
        boolean resumed = info.resumedFromRunId() != null;
        row.setKind(resumed ? KIND_RESUME : KIND_INITIAL);
        row.setResumedFromRunId(resumed ? info.resumedFromRunId() : null);
        row.setResumedBy(resumed ? info.resumedBy() : null);
        row.setStatus(STATUS_RUNNING);
        row.setIncomplete(0);
    }

    private static SessionEventDO toRow(SessionRunInfo info, SessionEventRecord event, Long tenantId) {
        SessionEventDO row = new SessionEventDO();
        row.setTenantId(tenantId);
        row.setTurnId(info.turnId());
        row.setRunId(info.runId());
        row.setRunNo(info.runNo());
        row.setSeq(event.seq());
        row.setEventType(event.type());
        row.setMessageId(event.messageId());
        row.setToolCallId(event.toolCallId());
        row.setModelVisible(event.modelVisible() ? 1 : 0);
        row.setPayload(event.payload());
        row.setAgentId(info.agentId());
        row.setConversationUuid(info.conversationUuid());
        row.setTaskUuid(info.taskUuid());
        row.setUserId(info.userId());
        return row;
    }

    private JsonNode readPayload(String json) {
        try {
            JsonNode node = objectMapper.readTree(json);
            return node != null ? node : objectMapper.createObjectNode();
        } catch (Exception e) {
            return objectMapper.createObjectNode();
        }
    }

    /** 事件日志的归属始终带租户：没有登录上下文的线程上取不到时按 0（平台租户），不留 NULL */
    static Long tenantIdOf(SessionRunInfo info) {
        return info.tenantId() != null ? info.tenantId() : 0L;
    }
}
