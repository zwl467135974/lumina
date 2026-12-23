package io.lumina.agent.journal;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.agentscope.core.message.ContentBlock;
import io.agentscope.core.message.Msg;
import io.agentscope.core.message.MsgRole;
import io.agentscope.core.message.TextBlock;
import io.agentscope.core.message.ToolResultBlock;
import io.agentscope.core.message.ToolResultState;
import io.agentscope.core.message.ToolUseBlock;
import io.agentscope.core.model.ChatUsage;
import io.agentscope.core.model.ToolSchema;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Function;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * RunJournal 单元测试
 *
 * <p>固定住四件事：事件顺序与 seq 连续；模型输入按公共前缀做增量；写前日志的失败语义
 * （落不了盘就不执行、只读豁免、日志坏了之后的调用一律拒绝）；轨迹不完整的标记。
 *
 * @author Lumina Team
 * @since 3.15.0
 */
class RunJournalTest {

    private final ObjectMapper mapper = new ObjectMapper();

    /** 内存出口：记录事件；可指定某类事件写入失败或变慢 */
    static final class RecordingSink implements SessionEventSink {
        final List<SessionEventRecord> events = new CopyOnWriteArrayList<>();
        final List<SessionRunInfo> runs = new CopyOnWriteArrayList<>();
        volatile Function<SessionEventRecord, RuntimeException> failOn = record -> null;

        @Override
        public int openRun(SessionRunInfo info) {
            runs.add(info);
            return runs.size();
        }

        @Override
        public void append(SessionRunInfo info, List<SessionEventRecord> records) {
            for (SessionEventRecord record : records) {
                RuntimeException failure = failOn.apply(record);
                if (failure != null) {
                    throw failure;
                }
                events.add(record);
            }
        }

        List<String> types() {
            return events.stream().map(SessionEventRecord::type).toList();
        }

        SessionEventRecord event(String type) {
            return events.stream().filter(e -> e.type().equals(type)).findFirst().orElseThrow();
        }
    }

    private RecordingSink sink;
    /** 归属里的 Agent 名：测试在挂载之后、首个事件之前才填，验证归属是首次落盘时取的 */
    private String agentName;

    private RunJournal journal(JournalSettings settings) {
        sink = new RecordingSink();
        JournalMsgCodec codec = new JournalMsgCodec(mapper, 100_000);
        return RunJournal.attach(sink, codec, () -> new RunJournal.Origin(new SessionRunInfo(
                "turn-1", "run-1", 0, 7L, 42L, 3L, agentName, "react", "conv-1", null), "帮我查天气"), settings);
    }

    private RunJournal mainJournal(JournalSettings settings) {
        RunJournal journal = journal(settings);
        agentName = "main";
        return journal;
    }

    private List<Msg> conversation(String... texts) {
        java.util.List<Msg> messages = new java.util.ArrayList<>();
        messages.add(Msg.builder().role(MsgRole.SYSTEM).textContent("system").build());
        for (String text : texts) {
            messages.add(Msg.builder().role(MsgRole.USER).textContent(text).build());
        }
        return messages;
    }

    private static ToolUseBlock call(String id, String name) {
        return new ToolUseBlock(id, name, Map.of("q", "x"));
    }

    private static ToolResultBlock result(String id) {
        return new ToolResultBlock(id, "tool", List.<ContentBlock>of(TextBlock.builder().text("ok").build()));
    }

    private static List<ToolSchema> tools() {
        return List.of(ToolSchema.builder().name("tool").description("does things").build());
    }

    private JsonNode payload(SessionEventRecord record) throws Exception {
        return mapper.readTree(record.payload());
    }

    @Test
    void aTypicalRunProducesAContinuousOrderedEventStream() throws Exception {
        RunJournal journal = mainJournal(JournalSettings.defaults());

        assertThat(journal.agentEntered("main")).isTrue();
        journal.modelInput(conversation("first"), tools());
        journal.modelCallFinished(Msg.builder().role(MsgRole.ASSISTANT).id("a1")
                .content(call("call_1", "tool")).build(), new ChatUsage(10, 5, 15), "tool_calls", 120);
        journal.toolCallStarted(call("call_1", "tool"), false);
        journal.toolCallFinished(call("call_1", "tool"), result("call_1"), 30);
        journal.modelInput(conversation("first"), tools());
        journal.modelCallFinished(Msg.builder().role(MsgRole.ASSISTANT).id("a2").textContent("done").build(),
                new ChatUsage(20, 7, 27), "stop", 80);
        journal.finish("SUCCESS", "done");

        assertThat(sink.types()).containsExactly(
                SessionEventType.RUN_STARTED, SessionEventType.MODEL_INPUT, SessionEventType.MODEL_CALL_FINISHED,
                SessionEventType.TOOL_CALL_STARTED, SessionEventType.TOOL_CALL_FINISHED, SessionEventType.CHECKPOINT,
                SessionEventType.MODEL_INPUT, SessionEventType.MODEL_CALL_FINISHED, SessionEventType.CHECKPOINT,
                SessionEventType.RUN_FINISHED);
        assertThat(sink.events).extracting(SessionEventRecord::seq).containsExactly(1, 2, 3, 4, 5, 6, 7, 8, 9, 10);
        // 归属在首次落盘时取 + runNo 由出口分配
        assertThat(sink.runs).hasSize(1);
        assertThat(sink.runs.get(0).agentName()).isEqualTo("main");
        JsonNode started = payload(sink.event(SessionEventType.RUN_STARTED));
        assertThat(started.path("agent").path("name").asText()).isEqualTo("main");
        assertThat(started.path("agent").path("id").asText()).isEqualTo("3");
        assertThat(started.path("inputText").asText()).isEqualTo("帮我查天气");
        assertThat(sink.event(SessionEventType.TOOL_CALL_STARTED).toolCallId()).isEqualTo("call_1");
        assertThat(sink.event(SessionEventType.TOOL_CALL_STARTED).messageId()).isEqualTo("a1");
        assertThat(sink.event(SessionEventType.TOOL_CALL_FINISHED).modelVisible()).isTrue();
        assertThat(payload(sink.event(SessionEventType.TOOL_CALL_FINISHED)).path("resultText").asText()).isEqualTo("ok");
        JsonNode finished = payload(sink.event(SessionEventType.RUN_FINISHED));
        assertThat(finished.path("status").asText()).isEqualTo("SUCCESS");
        assertThat(finished.path("modelCalls").asInt()).isEqualTo(2);
        assertThat(finished.path("toolCalls").asInt()).isEqualTo(1);
        assertThat(finished.path("incomplete").asBoolean()).isFalse();
        assertThat(journal.runNo()).isEqualTo(1);
        assertThat(journal.isIncomplete()).isFalse();
    }

    @Test
    void modelInputIsDeltaEncodedAgainstThePreviousCall() throws Exception {
        RunJournal journal = journal(JournalSettings.defaults());

        journal.agentEntered("main");
        journal.modelInput(conversation("first"), tools());
        journal.modelInput(conversation("first", "second"), tools());
        journal.modelInput(conversation("first", "second"), tools());
        journal.finish("SUCCESS", null);

        List<SessionEventRecord> inputs = sink.events.stream()
                .filter(e -> e.type().equals(SessionEventType.MODEL_INPUT)).toList();
        assertThat(inputs).hasSize(3);
        JsonNode first = payload(inputs.get(0));
        assertThat(first.path("call").asInt()).isEqualTo(1);
        assertThat(first.path("keep").asInt()).isZero();
        assertThat(first.path("messages")).hasSize(2);
        assertThat(first.path("tools").path("schemas").get(0).path("name").asText()).isEqualTo("tool");

        JsonNode second = payload(inputs.get(1));
        assertThat(second.path("call").asInt()).isEqualTo(2);
        assertThat(second.path("keep").asInt()).isEqualTo(2);
        assertThat(second.path("messages")).hasSize(1);
        assertThat(second.path("messages").get(0).get("blocks").get(0).get("text").asText()).isEqualTo("second");
        // 工具清单没变就不再带
        assertThat(second.has("tools")).isFalse();

        JsonNode third = payload(inputs.get(2));
        assertThat(third.path("keep").asInt()).isEqualTo(3);
        assertThat(third.path("messages")).isEmpty();
    }

    @Test
    void nestedAgentsAreToldApartFromTheMainAgent() {
        RunJournal journal = journal(JournalSettings.defaults());

        assertThat(journal.agentEntered("planner")).isTrue();
        assertThat(journal.agentEntered("planner")).isTrue();
        assertThat(journal.agentEntered("executor-1")).isFalse();
        assertThat(journal.agentEntered("executor-2")).isFalse();
    }

    @Test
    void toolIntentIsDurableBeforeTheCallAndAFailedWriteRefusesTheCall() {
        RunJournal journal = journal(JournalSettings.defaults());
        sink.failOn = record -> record.type().equals(SessionEventType.TOOL_CALL_STARTED)
                ? new IllegalStateException("db down") : null;
        journal.agentEntered("main");

        assertThatThrownBy(() -> journal.toolCallStarted(call("call_1", "sendEmail"), false))
                .isInstanceOf(RunJournal.WriteAheadFailed.class)
                .hasMessageContaining("sendEmail");

        // 日志已不可写：之后的非只读调用一律拒绝，不再尝试
        assertThatThrownBy(() -> journal.toolCallStarted(call("call_2", "sendEmail"), false))
                .isInstanceOf(RunJournal.WriteAheadFailed.class);
        assertThat(sink.types()).containsExactly(SessionEventType.RUN_STARTED);
        assertThat(journal.isIncomplete()).isTrue();
    }

    @Test
    void aReadOnlyToolStillRunsWhenTheIntentCannotBeLogged() {
        RunJournal journal = journal(JournalSettings.defaults());
        sink.failOn = record -> record.type().equals(SessionEventType.TOOL_CALL_STARTED)
                ? new IllegalStateException("db down") : null;
        journal.agentEntered("main");

        journal.toolCallStarted(call("call_1", "getCurrentTime"), true);

        assertThat(sink.types()).containsExactly(SessionEventType.RUN_STARTED);
        assertThat(journal.isIncomplete()).isTrue();
        // 只读豁免不改变"日志坏了"的事实：非只读调用仍然被拒绝
        assertThatThrownBy(() -> journal.toolCallStarted(call("call_2", "sendEmail"), false))
                .isInstanceOf(RunJournal.WriteAheadFailed.class);
    }

    @Test
    void aWriteNobodyWaitsForStillPoisonsTheJournal() throws Exception {
        RunJournal journal = journal(JournalSettings.defaults());
        sink.failOn = record -> record.type().equals(SessionEventType.MODEL_CALL_FINISHED)
                ? new IllegalStateException("db down") : null;
        journal.agentEntered("main");
        journal.modelInput(conversation("first"), tools());
        journal.modelCallFinished(Msg.builder().role(MsgRole.ASSISTANT).textContent("x").build(),
                new ChatUsage(1, 1, 2), "stop", 5);
        // 异步写入在链上执行：等它落地
        await(() -> journal.isIncomplete());

        // 否则缺口之后的写前日志会被当成可靠
        assertThatThrownBy(() -> journal.toolCallStarted(call("call_1", "sendEmail"), false))
                .isInstanceOf(RunJournal.WriteAheadFailed.class);
        assertThat(sink.types()).doesNotContain(SessionEventType.TOOL_CALL_STARTED);
    }

    @Test
    void aTimedOutWriteAheadLogRefusesTheCall() {
        RunJournal journal = journal(new JournalSettings(100_000, 512_000, 20_000, 50L, 1_000L));
        sink.failOn = record -> {
            if (record.type().equals(SessionEventType.TOOL_CALL_STARTED)) {
                try {
                    Thread.sleep(400);
                } catch (InterruptedException ignored) {
                    Thread.currentThread().interrupt();
                }
            }
            return null;
        };
        journal.agentEntered("main");

        assertThatThrownBy(() -> journal.toolCallStarted(call("call_1", "sendEmail"), false))
                .isInstanceOf(RunJournal.WriteAheadFailed.class)
                .hasMessageContaining("超时")
                .hasMessageContaining("sendEmail");
    }

    @Test
    void noCheckpointWhileAToolCallIsUnfinishedAndItIsNamedInTheFinishEvent() throws Exception {
        RunJournal journal = journal(JournalSettings.defaults());
        journal.agentEntered("main");
        journal.modelInput(conversation("first"), tools());
        journal.toolCallStarted(call("call_1", "sendEmail"), false);

        journal.finish("FAILED", null);

        assertThat(sink.types()).doesNotContain(SessionEventType.CHECKPOINT);
        JsonNode finished = payload(sink.event(SessionEventType.RUN_FINISHED));
        assertThat(finished.path("unfinishedToolCalls").get(0).path("toolCallId").asText()).isEqualTo("call_1");
        assertThat(finished.path("unfinishedToolCalls").get(0).path("toolName").asText()).isEqualTo("sendEmail");
        // Run 结束后不再接收事件
        journal.modelCallFinished(Msg.builder().role(MsgRole.ASSISTANT).textContent("late").build(),
                null, null, 1);
        assertThat(sink.types()).doesNotContain(SessionEventType.MODEL_CALL_FINISHED);
    }

    @Test
    void oversizedEventsDegradeAndMarkTheRunIncomplete() throws Exception {
        // 工具清单占满上限：先丢工具清单；上限再小到消息都放不下：整条降级
        RunJournal dropTools = journal(new JournalSettings(100_000, 320, 20_000, 1_000L, 1_000L));
        dropTools.agentEntered("main");
        dropTools.modelInput(conversation("hi"), List.of(ToolSchema.builder().name("tool")
                .description("d".repeat(300)).build()));

        JsonNode withoutTools = payload(sink.event(SessionEventType.MODEL_INPUT));
        assertThat(withoutTools.has("tools")).isFalse();
        assertThat(withoutTools.path("toolsOmitted").asBoolean()).isTrue();
        assertThat(dropTools.isIncomplete()).isFalse();

        sink = new RecordingSink();
        RunJournal degraded = RunJournal.attach(sink, new JournalMsgCodec(mapper, 100_000),
                () -> new RunJournal.Origin(new SessionRunInfo("turn", "run", 0, 1L, 1L, 1L, "main", "react", null, null), null),
                new JournalSettings(100_000, 60, 20_000, 1_000L, 1_000L));
        degraded.agentEntered("main");
        degraded.modelInput(conversation("a much longer user message that cannot fit"), null);

        JsonNode marked = payload(sink.event(SessionEventType.MODEL_INPUT));
        assertThat(marked.path(RunJournal.TRUNCATED_FIELD).asBoolean()).isTrue();
        assertThat(degraded.isIncomplete()).isTrue();
    }

    @Test
    void aFailedToolCallIsRecordedWithWhatTheModelWillSee() throws Exception {
        RunJournal journal = journal(JournalSettings.defaults());
        journal.agentEntered("main");
        journal.toolCallStarted(call("call_1", "sendEmail"), false);

        journal.toolCallFailed(call("call_1", "sendEmail"), new IllegalStateException("smtp down"), 12);
        await(() -> sink.types().contains(SessionEventType.TOOL_CALL_FAILED));

        JsonNode failed = payload(sink.event(SessionEventType.TOOL_CALL_FAILED));
        assertThat(failed.path("error").asText()).contains("IllegalStateException").contains("smtp down");
        assertThat(failed.path("resultText").asText()).contains("smtp down");
        assertThat(failed.path("executed").asBoolean()).isTrue();
    }

    @Test
    void toolResultTextIsCappedAndTheStateIsKept() throws Exception {
        RunJournal journal = journal(new JournalSettings(100_000, 512_000, 40, 1_000L, 1_000L));
        journal.agentEntered("main");
        journal.toolCallStarted(call("call_1", "tool"), false);
        ToolResultBlock big = new ToolResultBlock("call_1", "tool",
                List.<ContentBlock>of(TextBlock.builder().text("y".repeat(500)).build()), null, ToolResultState.ERROR);

        journal.toolCallFinished(call("call_1", "tool"), big, 5);
        await(() -> sink.types().contains(SessionEventType.TOOL_CALL_FINISHED));

        JsonNode finished = payload(sink.event(SessionEventType.TOOL_CALL_FINISHED));
        assertThat(finished.path("resultText").asText()).hasSize(40).endsWith("…");
        assertThat(finished.path("state").asText()).isEqualTo("ERROR");
    }

    @Test
    void nothingIsWrittenBeforeTheFirstEventAndFinishAloneWritesNothing() {
        sink = new RecordingSink();
        RunJournal quiet = RunJournal.attach(sink, new JournalMsgCodec(mapper, 1000),
                () -> new RunJournal.Origin(new SessionRunInfo("turn", "run", 0, 1L, 1L, 1L, "main", "react", null, null), null),
                JournalSettings.defaults());

        quiet.finish("SUCCESS", null);

        assertThat(sink.events).isEmpty();
        assertThat(sink.runs).isEmpty();
    }

    @Test
    void aResumedRunStartsWithRunResumedAndRecordsWhereItCameFrom() throws Exception {
        sink = new RecordingSink();
        RunJournal resumed = RunJournal.attach(sink, new JournalMsgCodec(mapper, 100_000),
                () -> new RunJournal.Origin(new SessionRunInfo("turn-1", "run-2", 0, 7L, 42L, 3L, "main", "react",
                        null, "task-1", "run-1", 9L), "帮我查天气"), JournalSettings.defaults());

        assertThat(resumed.agentEntered("main")).isTrue();
        await(() -> sink.events.size() >= 1);

        assertThat(sink.types().get(0)).isEqualTo(SessionEventType.RUN_RESUMED);
        JsonNode payload = payload(sink.events.get(0));
        assertThat(payload.path("resumedFromRunId").asText()).isEqualTo("run-1");
        assertThat(payload.path("resumedBy").asText()).isEqualTo("9");
        // 落给 Sink 的归属带着续跑来源（Run 行写 kind=RESUME 与 resumed_from_run_id / resumed_by）
        assertThat(sink.runs.get(0).resumedFromRunId()).isEqualTo("run-1");
        assertThat(sink.runs.get(0).resumedBy()).isEqualTo(9L);
    }

    @Test
    void aRefusedToolCallIsRecordedAsDeniedWithoutWriteAhead() throws Exception {
        RunJournal journal = mainJournal(JournalSettings.defaults());
        journal.modelInput(conversation("发邮件"), tools());
        journal.modelCallFinished(Msg.builder().role(MsgRole.ASSISTANT).id("a1")
                .content(call("call_1", "sendEmail")).build(), new ChatUsage(10, 5, 15), "tool_calls", 120);

        journal.toolCallRefused(call("call_1", "sendEmail"), "resume_guard", "续跑守卫拒绝了这次调用");
        journal.finish("SUCCESS", "没法重试，已告知用户");

        assertThat(sink.types()).doesNotContain(SessionEventType.TOOL_CALL_STARTED);
        JsonNode refused = payload(sink.event(SessionEventType.TOOL_CALL_FINISHED));
        assertThat(refused.path("state").asText()).isEqualTo("DENIED");
        assertThat(refused.path("executed").asBoolean(true)).isFalse();
        assertThat(refused.path("reason").asText()).isEqualTo("resume_guard");
        assertThat(refused.path("resultText").asText()).isEqualTo("续跑守卫拒绝了这次调用");
        // 被拒绝的调用没有留在"未完成"里：收尾写了 CHECKPOINT 与 RUN_FINISHED
        assertThat(sink.types()).contains(SessionEventType.CHECKPOINT, SessionEventType.RUN_FINISHED);
    }

    private static void await(java.util.function.BooleanSupplier condition) {
        long deadline = System.currentTimeMillis() + 5_000;
        while (!condition.getAsBoolean() && System.currentTimeMillis() < deadline) {
            try {
                Thread.sleep(20);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            }
        }
    }
}
