package io.lumina.agent.service.impl;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.conditions.Wrapper;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.agentscope.core.message.ContentBlock;
import io.agentscope.core.message.Msg;
import io.agentscope.core.message.MsgRole;
import io.agentscope.core.message.TextBlock;
import io.agentscope.core.message.ToolResultBlock;
import io.agentscope.core.message.ToolResultState;
import io.agentscope.core.message.ToolUseBlock;import io.lumina.agent.api.vo.SessionContextVO;
import io.lumina.agent.api.vo.SessionEventVO;
import io.lumina.agent.api.vo.SessionRunVO;
import io.lumina.agent.infrastructure.entity.AgentTraceDO;
import io.lumina.agent.infrastructure.entity.SessionEventDO;
import io.lumina.agent.infrastructure.entity.SessionRunDO;
import io.lumina.agent.infrastructure.mapper.AgentTraceMapper;
import io.lumina.agent.infrastructure.mapper.SessionEventMapper;
import io.lumina.agent.infrastructure.mapper.SessionRunMapper;
import io.lumina.agent.journal.JournalMsgCodec;
import io.lumina.agent.journal.JournalSettings;
import io.lumina.agent.journal.RunJournal;
import io.lumina.agent.journal.SessionEventRecord;
import io.lumina.agent.journal.SessionEventType;
import io.lumina.agent.journal.SessionProjection;
import io.lumina.agent.journal.SessionRunInfo;
import io.lumina.agent.journal.SessionEventSink;
import io.lumina.agent.tracing.TraceCollector;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 会话事件日志 Service 单元测试
 *
 * <p>轨迹还原用真实的 {@link RunJournal} 写出事件再读回来（写与读走同一套编解码），固定住：
 * Run 列表带上 RUN_FINISHED 里的统计；悬空的工具调用被标成缺口；不存在的 Turn 明确说不完整；
 * 清理按批进行且有上限。
 *
 * @author Lumina Team
 * @since 3.15.0
 */
class SessionJournalServiceImplTest {

    private final ObjectMapper objectMapper = new ObjectMapper();
    private final JournalMsgCodec codec = new JournalMsgCodec(objectMapper, 200_000);

    private SessionRunMapper runMapper;
    private SessionEventMapper eventMapper;
    private AgentTraceMapper traceMapper;
    private SessionJournalServiceImpl service;

    @BeforeEach
    void setUp() {
        // 纯单测环境无 MyBatis 上下文：手动初始化 TableInfo，否则 LambdaQueryWrapper 解析不了列名
        MybatisConfiguration mpConfig = new MybatisConfiguration();
        MapperBuilderAssistant assistant = new MapperBuilderAssistant(mpConfig, "");
        TableInfoHelper.initTableInfo(assistant, SessionRunDO.class);
        TableInfoHelper.initTableInfo(assistant, SessionEventDO.class);
        TableInfoHelper.initTableInfo(assistant, AgentTraceDO.class);
        runMapper = Mockito.mock(SessionRunMapper.class);
        eventMapper = Mockito.mock(SessionEventMapper.class);
        traceMapper = Mockito.mock(AgentTraceMapper.class);
        TraceCollector traceCollector = Mockito.mock(TraceCollector.class);
        when(traceCollector.journalCodec()).thenReturn(codec);
        service = new SessionJournalServiceImpl(runMapper, eventMapper, traceMapper, traceCollector, objectMapper);
    }

    private static SessionRunDO run(String runId, int runNo, String status) {
        SessionRunDO run = new SessionRunDO();
        run.setId((long) runNo);
        run.setTenantId(7L);
        run.setTurnId("turn-1");
        run.setRunId(runId);
        run.setRunNo(runNo);
        run.setKind("INITIAL");
        run.setStatus(status);
        run.setIncomplete(0);
        run.setAgentId(9L);
        run.setAgentName("助手");
        run.setAgentType("react");
        run.setConversationUuid("conv-1");
        run.setTaskUuid("turn-1");
        run.setUserId(5L);
        run.setCreateTime(LocalDateTime.of(2026, 12, 23, 10, 0));
        return run;
    }

    private static SessionEventDO event(String runId, int runNo, int seq, String type, String payload) {
        SessionEventDO event = new SessionEventDO();
        event.setId((long) seq);
        event.setTenantId(7L);
        event.setTurnId("turn-1");
        event.setRunId(runId);
        event.setRunNo(runNo);
        event.setSeq(seq);
        event.setEventType(type);
        event.setPayload(payload);
        event.setModelVisible(0);
        event.setCreateTime(LocalDateTime.of(2026, 12, 23, 10, 0, seq));
        return event;
    }

    @SuppressWarnings("unchecked")
    private void stubRuns(SessionRunDO... runs) {
        when(runMapper.selectList(any(Wrapper.class))).thenReturn(List.of(runs));
    }

    @SuppressWarnings("unchecked")
    private void stubEvents(SessionEventDO... events) {
        when(eventMapper.selectList(any(Wrapper.class))).thenReturn(List.of(events));
    }

    // ==================== Run 列表 ====================

    @Test
    void listRunsCarriesFinishStats() {
        stubRuns(run("run-1", 1, "FAILED"), run("run-2", 2, "RUNNING"));
        stubEvents(event("run-1", 1, 7, SessionEventType.RUN_FINISHED,
                        "{\"status\":\"FAILED\",\"modelCalls\":3,\"toolCalls\":2,\"incomplete\":false,"
                                + "\"unfinishedToolCalls\":[{\"toolCallId\":\"call-9\",\"toolName\":\"send_mail\"}]}"),
                event("run-2", 2, 4, SessionEventType.TOOL_CALL_STARTED, "{\"toolName\":\"echo\"}"));

        List<SessionRunVO> runs = service.listRuns("turn-1");

        assertThat(runs).hasSize(2);
        SessionRunVO first = runs.get(0);
        assertThat(first.getRunId()).isEqualTo("run-1");
        assertThat(first.getRunNo()).isEqualTo(1);
        assertThat(first.getKind()).isEqualTo("INITIAL");
        assertThat(first.getStatus()).isEqualTo("FAILED");
        assertThat(first.getIncomplete()).isFalse();
        assertThat(first.getAgentName()).isEqualTo("助手");
        assertThat(first.getCreateTime()).isEqualTo(LocalDateTime.of(2026, 12, 23, 10, 0));
        assertThat(first.getModelCalls()).isEqualTo(3);
        assertThat(first.getToolCalls()).isEqualTo(2);
        assertThat(first.getUnfinishedToolCalls()).hasSize(1);
        assertThat(first.getUnfinishedToolCalls().get(0)).containsEntry("toolName", "send_mail");
        // 崩溃的 Run：没有 RUN_FINISHED，停留在 RUNNING，也没有统计
        SessionRunVO second = runs.get(1);
        assertThat(second.getStatus()).isEqualTo("RUNNING");
        assertThat(second.getFinishTime()).isNull();
        assertThat(second.getModelCalls()).isZero();
        assertThat(second.getUnfinishedToolCalls()).isEmpty();
    }

    @Test
    void listRunsWithoutRunsSkipsTheEventQuery() {
        stubRuns();

        assertThat(service.listRuns("turn-404")).isEmpty();
        verify(eventMapper, never()).selectList(any());
    }

    // ==================== 事件列表 ====================

    @Test
    @SuppressWarnings("unchecked")
    void listEventsMapsRowsAndParsesPayload() {
        SessionEventDO started = event("run-1", 1, 4, SessionEventType.TOOL_CALL_STARTED,
                "{\"toolName\":\"echo\",\"input\":{\"text\":\"hi\"},\"assistantMessageId\":\"msg-1\"}");
        started.setToolCallId("call-1");
        started.setMessageId("msg-1");
        started.setModelVisible(1);
        stubEvents(event("run-1", 1, 3, SessionEventType.MODEL_CALL_FINISHED, "{\"call\":1}"), started);

        List<SessionEventVO> events = service.listEvents("run-1");

        assertThat(events).hasSize(2);
        SessionEventVO second = events.get(1);
        assertThat(second.getSeq()).isEqualTo(4);
        assertThat(second.getRunId()).isEqualTo("run-1");
        assertThat(second.getRunNo()).isEqualTo(1);
        assertThat(second.getEventType()).isEqualTo(SessionEventType.TOOL_CALL_STARTED);
        assertThat(second.getMessageId()).isEqualTo("msg-1");
        assertThat(second.getToolCallId()).isEqualTo("call-1");
        assertThat(second.getModelVisible()).isTrue();
        assertThat(second.getCreateTime()).isEqualTo(LocalDateTime.of(2026, 12, 23, 10, 0, 4));
        assertThat(second.getPayload().path("toolName").asText()).isEqualTo("echo");
        assertThat(second.getPayload().path("input").path("text").asText()).isEqualTo("hi");
    }

    @Test
    @SuppressWarnings("unchecked")
    void listEventsKeepsUnparsablePayloadAsRawText() {
        stubEvents(event("run-1", 1, 1, SessionEventType.RUN_STARTED, "not-json"),
                event("run-1", 1, 2, SessionEventType.CHECKPOINT, null));

        List<SessionEventVO> events = service.listEvents("run-1");

        // 坏载荷不丢：原样给出去，页面上还能看到存的是什么
        assertThat(events.get(0).getPayload().isTextual()).isTrue();
        assertThat(events.get(0).getPayload().asText()).isEqualTo("not-json");
        assertThat(events.get(1).getPayload().isObject()).isTrue();
    }

    // ==================== 轨迹还原 ====================

    /** 内存出口：真实 RunJournal 写出的事件 */
    private static final class RecordingSink implements SessionEventSink {
        final List<SessionEventRecord> events = new ArrayList<>();

        @Override
        public int openRun(SessionRunInfo info) {
            return 1;
        }

        @Override
        public synchronized void append(SessionRunInfo info, List<SessionEventRecord> records) {
            events.addAll(records);
        }
    }

    /** 一个挂着内存出口的 RunJournal，首个 Run 已开 */
    private record Opened(RecordingSink sink, RunJournal journal) {
        /**
         * 写出的事件转成表行。先收尾（RUN_FINISHED 会等待落盘）：日志的写入是串行的异步链，
         * 收尾事件落盘即意味着它前面的事件都已落盘，读的时候才不会再有线程往里追加
         */
        List<SessionEventDO> rows() {
            journal.finish("SUCCESS", null);
            List<SessionEventDO> rows = new ArrayList<>();
            synchronized (sink) {
                for (SessionEventRecord record : sink.events) {
                    SessionEventDO row = event("run-1", 1, record.seq(), record.type(), record.payload());
                    row.setMessageId(record.messageId());
                    row.setToolCallId(record.toolCallId());
                    row.setModelVisible(record.modelVisible() ? 1 : 0);
                    rows.add(row);
                }
            }
            return rows;
        }
    }

    private Opened newJournal(String inputText) {
        RecordingSink sink = new RecordingSink();
        SessionRunInfo info = new SessionRunInfo("turn-1", "run-1", 1, 7L, 5L, 9L, "助手", "react", "conv-1", null);
        RunJournal journal = RunJournal.attach(sink, codec, () -> new RunJournal.Origin(info, inputText),
                JournalSettings.defaults());
        journal.agentEntered("助手");
        return new Opened(sink, journal);
    }

    private static final ToolUseBlock ECHO_CALL = new ToolUseBlock("call-1", "echo", Map.of("text", "hi"));

    /** 写到"模型要调工具、意图已落盘"为止 */
    private Opened journalThroughToolCallStart() {
        Opened opened = newJournal("查一下天气");
        opened.journal().modelInput(List.of(
                Msg.builder().role(MsgRole.SYSTEM).name("system").textContent("你是助手").build(),
                Msg.builder().role(MsgRole.USER).name("user").textContent("查一下天气").build()), List.of());
        opened.journal().modelCallFinished(Msg.builder().role(MsgRole.ASSISTANT).name("助手")
                .content(List.<ContentBlock>of(ECHO_CALL)).build(), null, "tool-calls", 12);
        opened.journal().toolCallStarted(ECHO_CALL, false);
        return opened;
    }

    @Test
    @SuppressWarnings("unchecked")
    void projectMarksDanglingToolCallAsUnknownGap() {
        Opened opened = journalThroughToolCallStart();
        stubEvents(opened.rows().toArray(new SessionEventDO[0]));

        SessionContextVO vo = service.project("turn-1");

        assertThat(vo.getTurnId()).isEqualTo("turn-1");
        assertThat(vo.getComplete()).isTrue();
        assertThat(vo.getDroppedBlocks()).isZero();
        assertThat(vo.getMessageCount()).isEqualTo(4);
        List<SessionContextVO.Message> messages = vo.getMessages();
        assertThat(messages).extracting(SessionContextVO.Message::getRole)
                .containsExactly("SYSTEM", "USER", "ASSISTANT", "TOOL");
        assertThat(messages.get(0).getText()).isEqualTo("你是助手");
        assertThat(messages.get(1).getText()).isEqualTo("查一下天气");
        assertThat(messages.get(2).getToolCalls()).hasSize(1);
        assertThat(messages.get(2).getToolCalls().get(0)).containsEntry("id", "call-1").containsEntry("name", "echo");
        assertThat(messages.get(2).getSynthetic()).isNull();
        // 意图已落盘、没有结果事件：补一条标明缺口的结果，不冒充真实发生
        SessionContextVO.Message tool = messages.get(3);
        assertThat(tool.getName()).isEqualTo("echo");
        assertThat(tool.getSynthetic()).isEqualTo(SessionProjection.GAP_UNKNOWN);
        assertThat(tool.getToolResult()).containsEntry("state", "INTERRUPTED")
                .containsEntry("text", SessionProjection.UNKNOWN_RESULT_TEXT);
        assertThat(vo.getGaps()).hasSize(1);
        assertThat(vo.getGaps().get(0).getToolCallId()).isEqualTo("call-1");
        assertThat(vo.getGaps().get(0).getToolName()).isEqualTo("echo");
        assertThat(vo.getGaps().get(0).getOutcome()).isEqualTo(SessionProjection.GAP_UNKNOWN);
    }

    @Test
    @SuppressWarnings("unchecked")
    void projectOfARunningExecutionShowsTheDanglingCallAsInFlightNotUnknown() {
        Opened opened = journalThroughToolCallStart();
        stubEvents(opened.rows().toArray(new SessionEventDO[0]));
        // 推理链页正在看一次执行中的 Trace（Trace 行还是"执行中"）
        when(traceMapper.selectCount(any(Wrapper.class))).thenReturn(1L);

        SessionContextVO vo = service.project("turn-1");

        // 工具确实还在跑：按"正在执行"补位，不把它说成"结果未知"
        SessionContextVO.Message tool = vo.getMessages().get(3);
        assertThat(tool.getSynthetic()).isEqualTo(SessionProjection.GAP_IN_FLIGHT);
        assertThat(tool.getToolResult()).containsEntry("state", "RUNNING")
                .containsEntry("text", SessionProjection.IN_FLIGHT_RESULT_TEXT);
        assertThat(vo.getGaps()).hasSize(1);
        assertThat(vo.getGaps().get(0).getOutcome()).isEqualTo(SessionProjection.GAP_IN_FLIGHT);
        assertThat(vo.getGaps().get(0).getDetail()).contains("结果还没有返回");
    }

    @Test
    @SuppressWarnings("unchecked")
    void inFlightIsDecidedByARunningTraceOfThisTurn() {
        Opened opened = journalThroughToolCallStart();
        stubEvents(opened.rows().toArray(new SessionEventDO[0]));

        // Trace 行已被对账成"已中断"（进程死亡）：没有"执行中"的行 → 缺口回到"结果未知"
        when(traceMapper.selectCount(any(Wrapper.class))).thenReturn(0L);
        assertThat(service.project("turn-1").getGaps().get(0).getOutcome())
                .isEqualTo(SessionProjection.GAP_UNKNOWN);

        // 没有任何事件时不查 Trace（不存在的 Turn 没有缺口可判）
        stubEvents();
        service.project("turn-404");
        verify(traceMapper, times(1)).selectCount(any());
    }

    @Test
    @SuppressWarnings("unchecked")
    void projectWithFinishedToolCallHasNoGap() {
        Opened opened = journalThroughToolCallStart();
        opened.journal().toolCallFinished(ECHO_CALL, new ToolResultBlock("call-1", "echo",
                List.<ContentBlock>of(TextBlock.builder().text("晴天 25 度").build()), Map.of(), ToolResultState.SUCCESS), 5);
        stubEvents(opened.rows().toArray(new SessionEventDO[0]));

        SessionContextVO vo = service.project("turn-1");

        assertThat(vo.getComplete()).isTrue();
        assertThat(vo.getGaps()).isEmpty();
        SessionContextVO.Message tool = vo.getMessages().get(3);
        assertThat(tool.getRole()).isEqualTo("TOOL");
        assertThat(tool.getSynthetic()).isNull();
        assertThat(tool.getToolResult()).containsEntry("state", "SUCCESS").containsEntry("text", "晴天 25 度");
    }

    @Test
    @SuppressWarnings("unchecked")
    void projectOfUnknownTurnIsExplicitlyNotFound() {
        stubEvents();

        SessionContextVO vo = service.project("turn-404");

        assertThat(vo.getComplete()).isFalse();
        assertThat(vo.getIncompleteReason()).isEqualTo(SessionJournalServiceImpl.INCOMPLETE_NOT_FOUND);
        assertThat(vo.getMessageCount()).isZero();
        assertThat(vo.getMessages()).isEmpty();
        assertThat(vo.getGaps()).isEmpty();
    }

    @Test
    @SuppressWarnings("unchecked")
    void displayTextIsCapped() {
        Opened opened = newJournal("长".repeat(3000));
        opened.journal().modelInput(List.of(
                Msg.builder().role(MsgRole.USER).name("user").textContent("长".repeat(3000)).build()), List.of());
        stubEvents(opened.rows().toArray(new SessionEventDO[0]));

        SessionContextVO vo = service.project("turn-1");

        assertThat(vo.getMessages()).hasSize(1);
        String text = vo.getMessages().get(0).getText();
        assertThat(text).startsWith("长".repeat(100));
        assertThat(text).endsWith("已截断）");
        assertThat(text.length()).isLessThan(SessionJournalServiceImpl.DISPLAY_TEXT_MAX + 40);
    }

    // ==================== 保留期清理 ====================

    @Test
    void cleanupDeletesInBatchesUntilFewerThanABatchRemain() {
        when(eventMapper.deleteOlderThan(any(), anyInt())).thenReturn(5_000, 5_000, 12);
        when(runMapper.deleteOlderThan(any(), anyInt())).thenReturn(3);

        int deleted = service.cleanupExpired(90);

        assertThat(deleted).isEqualTo(5_000 + 5_000 + 12 + 3);
        verify(eventMapper, times(3)).deleteOlderThan(any(), Mockito.eq(SessionJournalServiceImpl.CLEANUP_BATCH));
        verify(runMapper, times(1)).deleteOlderThan(any(), Mockito.eq(SessionJournalServiceImpl.CLEANUP_BATCH));
        ArgumentCaptor<LocalDateTime> before = ArgumentCaptor.forClass(LocalDateTime.class);
        verify(eventMapper, times(3)).deleteOlderThan(before.capture(), anyInt());
        assertThat(Duration.between(before.getValue(), LocalDateTime.now()).toDays()).isEqualTo(90);
        assertThat(Duration.between(before.getValue(), LocalDateTime.now()).toMinutes()).isGreaterThanOrEqualTo(90L * 24 * 60);
    }

    @Test
    void cleanupStopsAtTheBatchCap() {
        when(eventMapper.deleteOlderThan(any(), anyInt())).thenReturn(5_000);
        when(runMapper.deleteOlderThan(any(), anyInt())).thenReturn(0);

        int deleted = service.cleanupExpired(90);

        // 单次最多删 100 万行，剩下的留给下一次：避免一个长事务把库拖住
        assertThat(deleted).isEqualTo(SessionJournalServiceImpl.CLEANUP_BATCH * SessionJournalServiceImpl.CLEANUP_MAX_BATCHES);
        verify(eventMapper, times(SessionJournalServiceImpl.CLEANUP_MAX_BATCHES)).deleteOlderThan(any(), anyInt());
    }

    @Test
    void cleanupWithNothingExpiredDeletesOncePerTable() {
        when(eventMapper.deleteOlderThan(any(), anyInt())).thenReturn(0);
        when(runMapper.deleteOlderThan(any(), anyInt())).thenReturn(0);

        assertThat(service.cleanupExpired(90)).isZero();
        verify(eventMapper, times(1)).deleteOlderThan(any(), anyInt());
        verify(runMapper, times(1)).deleteOlderThan(any(), anyInt());
    }

    // ==================== 续跑计划（C5） ====================

    @Test
    @SuppressWarnings("unchecked")
    void resumePlanDerivesTheContextAndTheUnknownCallsFromTheTurnEvents() {
        Msg system = Msg.builder().role(MsgRole.SYSTEM).textContent("你是助手").build();
        Msg user = Msg.builder().role(MsgRole.USER).textContent("帮我发邮件").build();
        Msg assistant = Msg.builder().role(MsgRole.ASSISTANT).id("a1")
                .content(new ToolUseBlock("call_1", "sendEmail", Map.of("to", "a@b.c"))).build();
        String modelInput = "{\"call\":1,\"count\":2,\"keep\":0,\"messages\":" + codec.toJson(List.of(system, user)) + "}";
        String callFinished = "{\"call\":1,\"finishReason\":\"tool_calls\",\"message\":" + codec.toJson(assistant) + "}";
        SessionEventDO started = event("run-1", 1, 4, SessionEventType.TOOL_CALL_STARTED,
                "{\"toolName\":\"sendEmail\",\"input\":{\"to\":\"a@b.c\"}}");
        started.setToolCallId("call_1");
        stubEvents(event("run-1", 1, 1, SessionEventType.RUN_STARTED, "{\"agent\":{\"name\":\"助手\"}}"),
                event("run-1", 1, 2, SessionEventType.MODEL_INPUT, modelInput),
                event("run-1", 1, 3, SessionEventType.MODEL_CALL_FINISHED, callFinished),
                started);

        io.lumina.agent.journal.JournalResume.Plan plan = service.resumePlan("turn-1");

        assertThat(plan.projection().complete()).isTrue();
        assertThat(plan.unknownCalls()).hasSize(1);
        assertThat(plan.unknownCalls().get(0).toolName()).isEqualTo("sendEmail");
        // 上下文：去掉了系统提示，末尾补出结果未知的工具消息 + 续跑说明
        assertThat(plan.contextMessages()).extracting(Msg::getRole).containsExactly(
                MsgRole.USER, MsgRole.ASSISTANT, MsgRole.TOOL, MsgRole.USER);
        assertThat(plan.contextMessages().get(3).getName()).isEqualTo(io.lumina.agent.journal.ResumeContext.NOTE_NAME);
    }

    @Test
    @SuppressWarnings("unchecked")
    void runOutputReadsTheFinalReplyFromRunFinished() {
        when(eventMapper.selectOne(any())).thenReturn(event("run-1", 1, 9, SessionEventType.RUN_FINISHED,
                "{\"status\":\"SUCCESS\",\"outputText\":\"最终回复\"}"));

        assertThat(service.runOutput("run-1")).isEqualTo("最终回复");
    }

    @Test
    @SuppressWarnings("unchecked")
    void runOutputIsNullWhenTheRunNeverFinished() {
        when(eventMapper.selectOne(any())).thenReturn(null);

        assertThat(service.runOutput("run-1")).isNull();
    }
}
