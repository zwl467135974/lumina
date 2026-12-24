package io.lumina.agent.service.impl;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.agentscope.core.message.ContentBlock;
import io.agentscope.core.message.Msg;
import io.agentscope.core.message.TextBlock;
import io.agentscope.core.message.ToolResultBlock;
import io.agentscope.core.message.ToolUseBlock;
import io.lumina.agent.api.vo.SessionContextVO;
import io.lumina.agent.api.vo.SessionEventVO;
import io.lumina.agent.api.vo.SessionRunVO;
import io.lumina.agent.infrastructure.entity.AgentTraceDO;
import io.lumina.agent.infrastructure.entity.SessionEventDO;
import io.lumina.agent.infrastructure.entity.SessionRunDO;
import io.lumina.agent.infrastructure.mapper.AgentTraceMapper;
import io.lumina.agent.infrastructure.mapper.SessionEventMapper;
import io.lumina.agent.infrastructure.mapper.SessionRunMapper;
import io.lumina.agent.journal.JournalMsgCodec;
import io.lumina.agent.journal.SessionEventRecord;
import io.lumina.agent.journal.SessionEventType;
import io.lumina.agent.journal.SessionProjection;
import io.lumina.agent.service.SessionJournalService;
import io.lumina.agent.tracing.TraceCollector;
import io.lumina.agent.tracing.TraceContext;
import jakarta.validation.constraints.NotBlank;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;
import org.springframework.validation.annotation.Validated;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 会话事件日志 Service 实现
 *
 * <p>读取都在请求线程上（MyBatis-Plus 的 BaseMapper 方法走租户插件：跨租户的 ID 查不到任何行）。
 *
 * @author Lumina Team
 * @since 3.15.0
 */
@Service
@Validated
@RequiredArgsConstructor
public class SessionJournalServiceImpl implements SessionJournalService {

    /** 清理时单批删除的行数上限与最多批次数（一次最多 100 万行，避免长事务） */
    static final int CLEANUP_BATCH = 5_000;
    static final int CLEANUP_MAX_BATCHES = 200;
    /** 展示用的单条消息文本上限 */
    static final int DISPLAY_TEXT_MAX = 2000;
    /** 一个事件都没有的 Turn 给出的不完整原因 */
    static final String INCOMPLETE_NOT_FOUND = "not_found";

    private final SessionRunMapper runMapper;
    private final SessionEventMapper eventMapper;
    private final AgentTraceMapper traceMapper;
    private final TraceCollector traceCollector;
    private final ObjectMapper objectMapper;

    @Override
    public List<SessionRunVO> listRuns(String turnId) {
        List<SessionRunDO> runs = runMapper.selectList(Wrappers.<SessionRunDO>lambdaQuery()
                .eq(SessionRunDO::getTurnId, turnId)
                .orderByAsc(SessionRunDO::getRunNo));
        if (runs.isEmpty()) {
            return List.of();
        }
        Map<String, JsonNode> finishes = new HashMap<>();
        for (SessionEventDO finish : eventMapper.selectList(Wrappers.<SessionEventDO>lambdaQuery()
                .eq(SessionEventDO::getTurnId, turnId)
                .eq(SessionEventDO::getEventType, SessionEventType.RUN_FINISHED))) {
            finishes.put(finish.getRunId(), readPayload(finish.getPayload()));
        }
        return runs.stream().map(run -> toRunVO(run, finishes.get(run.getRunId()))).toList();
    }

    @Override
    public List<SessionEventVO> listEvents(String runId) {
        return eventMapper.selectList(Wrappers.<SessionEventDO>lambdaQuery()
                        .eq(SessionEventDO::getRunId, runId)
                        .orderByAsc(SessionEventDO::getSeq))
                .stream().map(this::toEventVO).toList();
    }

    @Override
    public SessionContextVO project(String turnId) {
        List<SessionEventRecord> events = loadEvents(turnId);
        SessionProjection.Result result;
        if (events.isEmpty()) {
            // 没有任何事件：不存在的 Turn，或还没来得及写第一个事件
            result = new SessionProjection.Result(List.of(), false, INCOMPLETE_NOT_FOUND, List.of(), 0);
        } else {
            result = SessionProjection.derive(events, codec(), isExecutionRunning(turnId));
        }

        SessionContextVO vo = new SessionContextVO();
        vo.setTurnId(turnId);
        vo.setComplete(result.complete());
        vo.setIncompleteReason(result.incompleteReason());
        vo.setDroppedBlocks(result.droppedBlocks());
        vo.setMessageCount(result.messages().size());
        vo.setMessages(result.messages().stream().map(this::toMessageVO).toList());
        vo.setGaps(result.gaps().stream().map(gap -> {
            SessionContextVO.Gap g = new SessionContextVO.Gap();
            g.setToolCallId(gap.toolCallId());
            g.setToolName(gap.toolName());
            g.setOutcome(gap.outcome());
            g.setDetail(gap.detail());
            return g;
        }).toList());
        return vo;
    }

    /**
     * 这次执行还在进行中：写了意图还没有结果的调用是"正在执行"，不是"结果未知"
     *
     * <p>以 Trace 行为准（推理链开始执行即落库），而不是 Run 行：进程死亡的 Run 行会一直停在 RUNNING，
     * Trace 行则会被对账改成已中断——那时缺口重新按"结果未知"展示。
     */
    private boolean isExecutionRunning(String turnId) {
        Long running = traceMapper.selectCount(Wrappers.<AgentTraceDO>lambdaQuery()
                .eq(AgentTraceDO::getStatus, TraceContext.STATUS_RUNNING)
                .and(w -> w.eq(AgentTraceDO::getTraceUuid, turnId).or().eq(AgentTraceDO::getTaskUuid, turnId)));
        return running != null && running > 0;
    }

    @Override
    public List<SessionEventRecord> loadEvents(String turnId) {
        return eventMapper.selectList(Wrappers.<SessionEventDO>lambdaQuery()
                        .eq(SessionEventDO::getTurnId, turnId)
                        .orderByAsc(SessionEventDO::getRunNo, SessionEventDO::getSeq))
                .stream()
                .map(row -> new SessionEventRecord(row.getSeq(), row.getEventType(), row.getMessageId(),
                        row.getToolCallId(), row.getModelVisible() != null && row.getModelVisible() == 1, row.getPayload()))
                .toList();
    }

    @Override
    public io.lumina.agent.journal.JournalResume.Plan resumePlan(String turnId) {
        return io.lumina.agent.journal.JournalResume.plan(loadEvents(turnId), codec());
    }

    @Override
    public String runOutput(String runId) {
        SessionEventDO finish = eventMapper.selectOne(Wrappers.<SessionEventDO>lambdaQuery()
                .eq(SessionEventDO::getRunId, runId)
                .eq(SessionEventDO::getEventType, SessionEventType.RUN_FINISHED)
                .last("LIMIT 1"));
        if (finish == null) {
            return null;
        }
        JsonNode payload = readPayload(finish.getPayload());
        String output = payload.path("outputText").asText(null);
        return StringUtils.hasText(output) ? output : null;
    }

    @Override
    public int cleanupExpired(int retentionDays) {
        LocalDateTime before = LocalDateTime.now().minusDays(retentionDays);
        int deleted = drain(before, eventMapper::deleteOlderThan);
        deleted += drain(before, runMapper::deleteOlderThan);
        return deleted;
    }

    /** 一批删除（返回删除行数） */
    @FunctionalInterface
    private interface BatchDeleter {
        int delete(LocalDateTime before, int limit);
    }

    private static int drain(LocalDateTime before, BatchDeleter deleter) {
        int total = 0;
        for (int i = 0; i < CLEANUP_MAX_BATCHES; i++) {
            int deleted = deleter.delete(before, CLEANUP_BATCH);
            total += deleted;
            if (deleted < CLEANUP_BATCH) {
                break;
            }
        }
        return total;
    }

    private static String truncate(String text, int max) {
        if (text == null || text.length() <= max) {
            return text;
        }
        return text.substring(0, max) + "…（共 " + text.length() + " 字符，已截断）";
    }

    private JournalMsgCodec codec() {
        return traceCollector.journalCodec();
    }

    private SessionRunVO toRunVO(SessionRunDO run, JsonNode finish) {
        SessionRunVO vo = new SessionRunVO();
        vo.setRunId(run.getRunId());
        vo.setTurnId(run.getTurnId());
        vo.setRunNo(run.getRunNo());
        vo.setKind(run.getKind());
        vo.setStatus(run.getStatus());
        vo.setIncomplete(run.getIncomplete() != null && run.getIncomplete() == 1);
        vo.setAgentId(run.getAgentId());
        vo.setAgentName(run.getAgentName());
        vo.setAgentType(run.getAgentType());
        vo.setConversationUuid(run.getConversationUuid());
        vo.setTaskUuid(run.getTaskUuid());
        vo.setUserId(run.getUserId());
        vo.setCreateTime(run.getCreateTime());
        vo.setFinishTime(run.getFinishTime());
        if (finish != null) {
            vo.setModelCalls(finish.path("modelCalls").asInt(0));
            vo.setToolCalls(finish.path("toolCalls").asInt(0));
            vo.setUnfinishedToolCalls(toolsOf(finish.path("unfinishedToolCalls")));
        }
        return vo;
    }

    private SessionEventVO toEventVO(SessionEventDO row) {
        SessionEventVO vo = new SessionEventVO();
        vo.setSeq(row.getSeq());
        vo.setRunId(row.getRunId());
        vo.setRunNo(row.getRunNo());
        vo.setEventType(row.getEventType());
        vo.setMessageId(row.getMessageId());
        vo.setToolCallId(row.getToolCallId());
        vo.setModelVisible(row.getModelVisible() != null && row.getModelVisible() == 1);
        vo.setCreateTime(row.getCreateTime());
        vo.setPayload(readPayload(row.getPayload()));
        return vo;
    }

    private SessionContextVO.Message toMessageVO(Msg message) {
        SessionContextVO.Message vo = new SessionContextVO.Message();
        vo.setRole(message.getRole() != null ? message.getRole().name() : null);
        vo.setName(message.getName());
        // 文本只取文本块：工具调用块与工具结果块另列
        StringBuilder text = new StringBuilder();
        for (TextBlock block : message.getContentBlocks(TextBlock.class)) {
            if (text.length() > 0) {
                text.append('\n');
            }
            text.append(block.getText());
        }
        vo.setText(truncate(text.toString(), DISPLAY_TEXT_MAX));
        vo.setToolCalls(toolsOf(message.getContentBlocks(ToolUseBlock.class)));
        List<ToolResultBlock> results = message.getContentBlocks(ToolResultBlock.class);
        if (!results.isEmpty()) {
            ToolResultBlock result = results.get(0);
            // 缺口标记（unknown / not_started）挂在结果块上：标明这条结果不是真实发生的
            Object gap = result.getMetadata() != null ? result.getMetadata().get(SessionProjection.METADATA_GAP) : null;
            vo.setSynthetic(gap != null ? String.valueOf(gap) : null);
            StringBuilder resultText = new StringBuilder();
            for (ContentBlock block : result.getOutput() != null ? result.getOutput() : List.<ContentBlock>of()) {
                if (resultText.length() > 0) {
                    resultText.append('\n');
                }
                resultText.append(block instanceof TextBlock textBlock && textBlock.getText() != null
                        ? textBlock.getText() : String.valueOf(block));
            }
            Map<String, Object> toolResult = new HashMap<>();
            toolResult.put("id", result.getId());
            toolResult.put("name", result.getName());
            toolResult.put("state", result.getState() != null ? result.getState().name() : null);
            toolResult.put("text", truncate(resultText.toString(), DISPLAY_TEXT_MAX));
            vo.setToolResult(toolResult);
        }
        return vo;
    }

    private static List<Map<String, Object>> toolsOf(List<ToolUseBlock> toolUses) {
        List<Map<String, Object>> calls = new ArrayList<>();
        for (ToolUseBlock toolUse : toolUses) {
            Map<String, Object> call = new HashMap<>();
            call.put("id", toolUse.getId());
            call.put("name", toolUse.getName());
            calls.add(call);
        }
        return calls;
    }

    /** RUN_FINISHED 载荷里的未完成调用清单 [{toolCallId, toolName}] */
    private List<Map<String, Object>> toolsOf(JsonNode array) {
        if (array == null || !array.isArray() || array.isEmpty()) {
            return List.of();
        }
        List<Map<String, Object>> calls = new ArrayList<>();
        for (JsonNode item : array) {
            Map<String, Object> call = new HashMap<>();
            call.put("toolCallId", item.path("toolCallId").asText());
            call.put("toolName", item.path("toolName").asText());
            calls.add(call);
        }
        return calls;
    }

    private JsonNode readPayload(String json) {
        if (json == null || json.isBlank()) {
            return objectMapper.createObjectNode();
        }
        try {
            JsonNode node = objectMapper.readTree(json);
            return node != null ? node : objectMapper.createObjectNode();
        } catch (Exception e) {
            return objectMapper.getNodeFactory().textNode(json);
        }
    }
}
