package io.lumina.agent.journal;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.agentscope.core.message.ContentBlock;
import io.agentscope.core.message.Msg;
import io.agentscope.core.message.MsgRole;
import io.agentscope.core.message.TextBlock;
import io.agentscope.core.message.ToolResultBlock;
import io.agentscope.core.message.ToolResultState;
import io.agentscope.core.message.ToolUseBlock;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.BooleanSupplier;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * SessionProjection 单元测试
 *
 * <p>事件由真实的 {@link RunJournal} 写出（内存出口），验证"日志里有什么，就能还原出什么"：
 * 完整一轮、工具执行中崩溃留下的缺口、被降级存储的模型输入、同一 Turn 的多次 Run。
 *
 * @author Lumina Team
 * @since 3.15.0
 */
class SessionProjectionTest {

    private final ObjectMapper mapper = new ObjectMapper();
    private final JournalMsgCodec codec = new JournalMsgCodec(mapper, 100_000);

    static final class RecordingSink implements SessionEventSink {
        final List<SessionEventRecord> events = new CopyOnWriteArrayList<>();

        @Override
        public int openRun(SessionRunInfo info) {
            return 1;
        }

        @Override
        public void append(SessionRunInfo info, List<SessionEventRecord> records) {
            events.addAll(records);
        }
    }

    private RecordingSink sink;

    private RunJournal journal() {
        sink = new RecordingSink();
        return RunJournal.attach(sink, codec, () -> new RunJournal.Origin(new SessionRunInfo(
                "turn-1", "run-1", 0, 1L, 1L, 1L, "main", "react", null, null), "查天气"), JournalSettings.defaults());
    }

    @Test
    void aCompleteRoundProjectsTheFullModelVisibleContext() {
        RunJournal journal = journal();
        List<Msg> first = List.of(system(), user("上海天气怎么样？"));
        Msg assistant = Msg.builder().role(MsgRole.ASSISTANT).id("a1")
                .content(new ToolUseBlock("call_1", "weather", Map.of("city", "上海"))).build();
        Msg toolMsg = Msg.builder().role(MsgRole.TOOL).name("weather").content(new ToolResultBlock("call_1", "weather",
                List.<ContentBlock>of(TextBlock.builder().text("晴，18 度").build()))).build();
        List<Msg> second = List.of(system(), user("上海天气怎么样？"), assistant, toolMsg);

        journal.agentEntered("main");
        journal.modelInput(first, null);
        journal.modelCallFinished(assistant, null, "tool_calls", 10);
        journal.toolCallStarted(new ToolUseBlock("call_1", "weather", Map.of("city", "上海")), false);
        journal.toolCallFinished(new ToolUseBlock("call_1", "weather", Map.of("city", "上海")),
                (ToolResultBlock) toolMsg.getContent().get(0), 5);
        journal.modelInput(second, null);
        journal.modelCallFinished(Msg.builder().role(MsgRole.ASSISTANT).id("a2").textContent("上海今天晴，18 度。").build(),
                null, "stop", 20);
        journal.finish("SUCCESS", "上海今天晴，18 度。");

        SessionProjection.Result result = SessionProjection.derive(sink.events, codec);

        assertThat(result.complete()).as(result.incompleteReason()).isTrue();
        assertThat(result.gaps()).isEmpty();
        assertThat(result.resumable()).isTrue();
        assertThat(result.messages()).extracting(Msg::getRole).containsExactly(
                MsgRole.SYSTEM, MsgRole.USER, MsgRole.ASSISTANT, MsgRole.TOOL, MsgRole.ASSISTANT);
        assertThat(result.messages().get(3).getName()).isEqualTo("weather");
        ToolResultBlock toolResult = result.messages().get(3).getContentBlocks(ToolResultBlock.class).get(0);
        assertThat(toolResult.getId()).isEqualTo("call_1");
        assertThat(((TextBlock) toolResult.getOutput().get(0)).getText()).isEqualTo("晴，18 度");
        assertThat(result.messages().get(4).getTextContent()).isEqualTo("上海今天晴，18 度。");
    }

    @Test
    void aCrashDuringAToolCallLeavesAnUnknownResultAndAGap() {
        RunJournal journal = journal();
        Msg assistant = Msg.builder().role(MsgRole.ASSISTANT).id("a1")
                .content(new ToolUseBlock("call_1", "sendEmail", Map.of("to", "a@b.c"))).build();

        journal.agentEntered("main");
        journal.modelInput(List.of(system(), user("发邮件")), null);
        journal.modelCallFinished(assistant, null, "tool_calls", 10);
        journal.toolCallStarted(new ToolUseBlock("call_1", "sendEmail", Map.of("to", "a@b.c")), false);
        // 进程在这里崩溃：没有 TOOL_CALL_FINISHED / FAILED，也没有 RUN_FINISHED
        await(() -> sink.events.size() >= 4);

        SessionProjection.Result result = SessionProjection.derive(sink.events, codec);

        assertThat(result.complete()).isTrue();
        assertThat(result.gaps()).hasSize(1);
        assertThat(result.gaps().get(0).toolCallId()).isEqualTo("call_1");
        assertThat(result.gaps().get(0).toolName()).isEqualTo("sendEmail");
        assertThat(result.gaps().get(0).outcome()).isEqualTo(SessionProjection.GAP_UNKNOWN);
        // 助手消息里的工具调用块后面必须跟一条结果消息，模型输入才合法
        assertThat(result.messages()).hasSize(4);
        Msg synthesized = result.messages().get(3);
        assertThat(synthesized.getRole()).isEqualTo(MsgRole.TOOL);
        ToolResultBlock block = synthesized.getContentBlocks(ToolResultBlock.class).get(0);
        assertThat(block.getId()).isEqualTo("call_1");
        assertThat(block.getState()).isEqualTo(ToolResultState.INTERRUPTED);
        assertThat(((TextBlock) block.getOutput().get(0)).getText()).isEqualTo(SessionProjection.UNKNOWN_RESULT_TEXT);
        assertThat(block.getMetadata()).containsEntry(SessionProjection.METADATA_GAP, SessionProjection.GAP_UNKNOWN);
    }

    @Test
    void theSameEventsReadWhileTheExecutionIsStillRunningShowTheCallAsInFlight() {
        RunJournal journal = journal();
        Msg assistant = Msg.builder().role(MsgRole.ASSISTANT).id("a1")
                .content(new ToolUseBlock("call_1", "sendEmail", Map.of("to", "a@b.c"))).build();

        journal.agentEntered("main");
        journal.modelInput(List.of(system(), user("发邮件")), null);
        journal.modelCallFinished(assistant, null, "tool_calls", 10);
        journal.toolCallStarted(new ToolUseBlock("call_1", "sendEmail", Map.of("to", "a@b.c")), false);
        await(() -> sink.events.size() >= 4);

        // 推理链页看的是执行中的 Trace：日志与崩溃后一模一样，但工具是真的还在跑
        SessionProjection.Result live = SessionProjection.derive(sink.events, codec, true);

        assertThat(live.gaps()).hasSize(1);
        assertThat(live.gaps().get(0).outcome()).isEqualTo(SessionProjection.GAP_IN_FLIGHT);
        ToolResultBlock block = live.messages().get(3).getContentBlocks(ToolResultBlock.class).get(0);
        assertThat(block.getState()).isEqualTo(ToolResultState.RUNNING);
        assertThat(((TextBlock) block.getOutput().get(0)).getText()).isEqualTo(SessionProjection.IN_FLIGHT_RESULT_TEXT);
        assertThat(block.getMetadata()).containsEntry(SessionProjection.METADATA_GAP, SessionProjection.GAP_IN_FLIGHT);

        // 续跑一律按中断处理：不带 inFlight 的入口照旧给出"结果未知"
        SessionProjection.Result interrupted = SessionProjection.derive(sink.events, codec);
        assertThat(interrupted.gaps().get(0).outcome()).isEqualTo(SessionProjection.GAP_UNKNOWN);
    }

    @Test
    void inFlightNeverTurnsACallThatNeverStartedIntoAPendingOne() {
        RunJournal journal = journal();
        Msg assistant = Msg.builder().role(MsgRole.ASSISTANT).id("a1")
                .content(new ToolUseBlock("call_1", "sendEmail", Map.of("to", "a@b.c"))).build();

        journal.agentEntered("main");
        journal.modelInput(List.of(system(), user("发邮件")), null);
        journal.modelCallFinished(assistant, null, "tool_calls", 10);
        await(() -> sink.events.size() >= 3);

        SessionProjection.Result result = SessionProjection.derive(sink.events, codec, true);

        // 写前日志里没有这次调用的意图：执行还在进行中，它也只是"还没开始"，不是"正在执行"
        assertThat(result.gaps()).hasSize(1);
        assertThat(result.gaps().get(0).outcome()).isEqualTo(SessionProjection.GAP_NOT_STARTED);
        ToolResultBlock block = result.messages().get(3).getContentBlocks(ToolResultBlock.class).get(0);
        assertThat(block.getState()).isEqualTo(ToolResultState.INTERRUPTED);
    }

    @Test
    void aCrashBeforeTheIntentWasLoggedMeansTheCallNeverRan() {
        RunJournal journal = journal();
        Msg assistant = Msg.builder().role(MsgRole.ASSISTANT).id("a1")
                .content(new ToolUseBlock("call_1", "sendEmail", Map.of("to", "a@b.c"))).build();

        journal.agentEntered("main");
        journal.modelInput(List.of(system(), user("发邮件")), null);
        journal.modelCallFinished(assistant, null, "tool_calls", 10);
        await(() -> sink.events.size() >= 3);

        SessionProjection.Result result = SessionProjection.derive(sink.events, codec);

        // 意图是写前日志：日志里没有 TOOL_CALL_STARTED，这次调用就确定没执行过——续跑可以直接重发
        assertThat(result.gaps()).hasSize(1);
        assertThat(result.gaps().get(0).outcome()).isEqualTo(SessionProjection.GAP_NOT_STARTED);
        ToolResultBlock block = result.messages().get(3).getContentBlocks(ToolResultBlock.class).get(0);
        assertThat(((TextBlock) block.getOutput().get(0)).getText()).isEqualTo(SessionProjection.NOT_STARTED_RESULT_TEXT);
    }

    @Test
    void aFailedToolCallIsReplayedAsAnErrorResult() {
        RunJournal journal = journal();
        ToolUseBlock toolUse = new ToolUseBlock("call_1", "sendEmail", Map.of("to", "a@b.c"));
        Msg assistant = Msg.builder().role(MsgRole.ASSISTANT).id("a1").content(toolUse).build();

        journal.agentEntered("main");
        journal.modelInput(List.of(system(), user("发邮件")), null);
        journal.modelCallFinished(assistant, null, "tool_calls", 10);
        journal.toolCallStarted(toolUse, false);
        journal.toolCallFailed(toolUse, new IllegalStateException("smtp down"), 3);
        await(() -> sink.events.size() >= 5);

        SessionProjection.Result result = SessionProjection.derive(sink.events, codec);

        assertThat(result.gaps()).isEmpty();
        ToolResultBlock block = result.messages().get(3).getContentBlocks(ToolResultBlock.class).get(0);
        assertThat(block.getState()).isEqualTo(ToolResultState.ERROR);
        assertThat(((TextBlock) block.getOutput().get(0)).getText()).contains("smtp down");
    }

    @Test
    void aDegradedModelInputMakesTheTrajectoryUnusableForReplay() {
        RunJournal journal = journal();
        journal.agentEntered("main");
        journal.modelInput(List.of(system(), user("一段足够长的用户消息")), null);
        // 把已写入的模型输入改成"被降级存储"的样子
        SessionEventRecord input = sink.events.stream()
                .filter(e -> e.type().equals(SessionEventType.MODEL_INPUT)).findFirst().orElseThrow();
        sink.events.remove(input);
        sink.events.add(new SessionEventRecord(input.seq(), input.type(), null, null, true,
                "{\"truncated\":true,\"eventType\":\"MODEL_INPUT\"}"));

        SessionProjection.Result result = SessionProjection.derive(sink.events, codec);

        assertThat(result.complete()).isFalse();
        assertThat(result.incompleteReason()).contains("无法原样重放");
        assertThat(result.resumable()).isFalse();
    }

    @Test
    void aResumedRunStartsFromItsOwnFullModelInput() {
        RunJournal first = journal();
        first.agentEntered("main");
        first.modelInput(List.of(system(), user("第一段")), null);
        first.modelCallFinished(Msg.builder().role(MsgRole.ASSISTANT).textContent("第一段的回答").build(),
                null, "stop", 5);
        first.finish("FAILED", null);

        // 续跑：同一个 Turn 下新的 Run，首个模型输入是全量的
        RunJournal second = RunJournal.attach(sink, codec, () -> new RunJournal.Origin(new SessionRunInfo(
                "turn-1", "run-2", 0, 1L, 1L, 1L, "main", "react", null, null), null), JournalSettings.defaults());
        second.agentEntered("main");
        second.modelInput(List.of(system(), user("第一段"), user("补充说明")), null);
        second.finish("SUCCESS", null);

        SessionProjection.Result result = SessionProjection.derive(sink.events, codec);

        assertThat(result.complete()).as(result.incompleteReason()).isTrue();
        assertThat(result.messages()).extracting(Msg::getTextContent)
                .containsExactly("system", "第一段", "补充说明");
    }

    @Test
    void emptyJournalProjectsToNothing() {
        SessionProjection.Result result = SessionProjection.derive(List.of(), codec);

        assertThat(result.messages()).isEmpty();
        assertThat(result.resumable()).isFalse();
    }

    private static Msg system() {
        return Msg.builder().role(MsgRole.SYSTEM).textContent("system").build();
    }

    private static Msg user(String text) {
        return Msg.builder().role(MsgRole.USER).textContent(text).build();
    }

    private static void await(BooleanSupplier condition) {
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
