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

import static org.assertj.core.api.Assertions.assertThat;

/**
 * JournalResume 单元测试（C5 续跑计划）
 *
 * <p>事件由真实的 {@link RunJournal} 写出（同一个内存出口上按 Run 依次写），固定住四件事：
 * 续跑上下文去掉系统提示与旧说明、末尾带本次说明；结果未知的调用来自"写了意图、没有结果"；
 * 意图没落盘的调用不算未知；只有之后的 Run 里补上了真实结果才算解除（守卫拒绝不算）。
 *
 * @author Lumina Team
 * @since 3.15.0
 */
class JournalResumeTest {

    private final ObjectMapper mapper = new ObjectMapper();
    private final JournalMsgCodec codec = new JournalMsgCodec(mapper, 100_000);

    static final class RecordingSink implements SessionEventSink {
        final List<SessionEventRecord> events = new CopyOnWriteArrayList<>();
        int runNo;

        @Override
        public int openRun(SessionRunInfo info) {
            return ++runNo;
        }

        @Override
        public void append(SessionRunInfo info, List<SessionEventRecord> records) {
            events.addAll(records);
        }
    }

    private RecordingSink sink;

    private RunJournal run(String runId) {
        if (sink == null) {
            sink = new RecordingSink();
        }
        return RunJournal.attach(sink, codec, () -> new RunJournal.Origin(new SessionRunInfo(
                "turn-1", runId, 0, 1L, 1L, 1L, "main", "react", null, "turn-1"), "任务"), JournalSettings.defaults());
    }

    private static Msg system() {
        return Msg.builder().role(MsgRole.SYSTEM).textContent("你是助手").build();
    }

    private static Msg user(String text) {
        return Msg.builder().role(MsgRole.USER).textContent(text).build();
    }

    private static Msg assistantText(String text) {
        return Msg.builder().role(MsgRole.ASSISTANT).id("a-" + text).textContent(text).build();
    }

    private static Msg assistantCall(String id, String tool, Map<String, Object> input) {
        return Msg.builder().role(MsgRole.ASSISTANT).id("a-" + id).content(new ToolUseBlock(id, tool, input)).build();
    }

    private static ToolUseBlock call(String id, String tool, Map<String, Object> input) {
        return new ToolUseBlock(id, tool, input);
    }

    private static ToolResultBlock result(String id, String tool) {
        return new ToolResultBlock(id, tool, List.<ContentBlock>of(TextBlock.builder().text("已发送").build()));
    }

    private JournalResume.Plan plan() {
        return JournalResume.plan(sink.events, codec);
    }

    @Test
    void contextDropsLeadingSystemMessagesAndOldNotesAndAppendsTheResumeNote() {
        // 第一轮：系统提示 + 任务 → 助手回复
        RunJournal first = run("run-1");
        first.agentEntered("main");
        first.modelInput(List.of(system(), user("帮我查天气")), null);
        first.modelCallFinished(assistantText("晴天"), null, "stop", 5);
        first.finish("SUCCESS", "晴天");

        JournalResume.Plan firstPlan = plan();
        assertThat(firstPlan.contextMessages()).extracting(Msg::getRole)
                .containsExactly(MsgRole.USER, MsgRole.ASSISTANT, MsgRole.USER);
        assertThat(firstPlan.contextMessages().get(0).getTextContent()).isEqualTo("帮我查天气");
        Msg note = firstPlan.contextMessages().get(2);
        assertThat(note.getName()).isEqualTo(ResumeContext.NOTE_NAME);
        assertThat(note.getTextContent()).isEqualTo(ResumeContext.NOTE_TEXT);
        assertThat(firstPlan.unknownCalls()).isEmpty();

        // 第二轮（续跑）：模型收到的是上一次计划给的上下文（含旧说明）→ 助手回复
        RunJournal second = run("run-2");
        second.agentEntered("main");
        second.modelInput(firstPlan.contextMessages(), null);
        second.modelCallFinished(assistantText("已确认：晴天"), null, "stop", 5);
        second.finish("SUCCESS", "已确认：晴天");

        JournalResume.Plan secondPlan = plan();
        // 旧的续跑说明被丢掉，只留末尾这一条
        assertThat(secondPlan.contextMessages().stream()
                .filter(m -> ResumeContext.NOTE_NAME.equals(m.getName())).count()).isEqualTo(1);
        assertThat(secondPlan.contextMessages()).extracting(Msg::getRole).containsExactly(
                MsgRole.USER, MsgRole.ASSISTANT, MsgRole.ASSISTANT, MsgRole.USER);
        assertThat(secondPlan.contextMessages().get(3).getName()).isEqualTo(ResumeContext.NOTE_NAME);
    }

    @Test
    void unknownCallsComeFromStartedCallsWithoutAResult() {
        RunJournal first = run("run-1");
        first.agentEntered("main");
        first.modelInput(List.of(system(), user("发邮件")), null);
        first.modelCallFinished(assistantCall("call_1", "sendEmail", Map.of("to", "a@b.c")), null, "tool_calls", 5);
        first.toolCallStarted(call("call_1", "sendEmail", Map.of("to", "a@b.c")), false);
        // 进程在这里崩溃：没有结果事件，也没有 RUN_FINISHED

        JournalResume.Plan plan = plan();
        assertThat(plan.unknownCalls()).hasSize(1);
        ResumeContext.DeniedCall unknown = plan.unknownCalls().get(0);
        assertThat(unknown.toolName()).isEqualTo("sendEmail");
        assertThat(unknown.input()).isEqualTo(mapper.valueToTree(Map.of("to", "a@b.c")));
        assertThat(unknown.describe()).startsWith("sendEmail(");
        // 上下文末尾是补出的结果未知的工具消息 + 续跑说明
        List<Msg> context = plan.contextMessages();
        assertThat(context.get(context.size() - 2).getRole()).isEqualTo(MsgRole.TOOL);
        ToolResultBlock block = context.get(context.size() - 2).getContentBlocks(ToolResultBlock.class).get(0);
        assertThat(block.getState()).isEqualTo(ToolResultState.INTERRUPTED);
        assertThat(context.get(context.size() - 1).getName()).isEqualTo(ResumeContext.NOTE_NAME);
    }

    @Test
    void aCallWhoseIntentWasNeverWrittenIsNotUnknown() {
        RunJournal first = run("run-1");
        first.agentEntered("main");
        first.modelInput(List.of(system(), user("发邮件")), null);
        first.modelCallFinished(assistantCall("call_1", "sendEmail", Map.of("to", "a@b.c")), null, "tool_calls", 5);
        // 意图还没落盘就崩了（没有 TOOL_CALL_STARTED）
        first.finish("FAILED", null);

        JournalResume.Plan plan = plan();
        assertThat(plan.unknownCalls()).isEmpty();
        // 但上下文里仍然补出"调用未执行"的结果（模型输入必须成对）
        Msg tool = plan.contextMessages().stream().filter(m -> m.getRole() == MsgRole.TOOL).findFirst().orElseThrow();
        ToolResultBlock block = tool.getContentBlocks(ToolResultBlock.class).get(0);
        assertThat(block.getMetadata()).containsEntry(SessionProjection.METADATA_GAP, SessionProjection.GAP_NOT_STARTED);
        assertThat(((TextBlock) block.getOutput().get(0)).getText()).isEqualTo(SessionProjection.NOT_STARTED_RESULT_TEXT);
    }

    @Test
    void aRealResultInALaterRunResolvesTheUnknownCall() {
        RunJournal first = run("run-1");
        first.agentEntered("main");
        first.modelInput(List.of(system(), user("发邮件")), null);
        first.modelCallFinished(assistantCall("call_1", "sendEmail", Map.of("to", "a@b.c")), null, "tool_calls", 5);
        first.toolCallStarted(call("call_1", "sendEmail", Map.of("to", "a@b.c")), false);

        // 续跑（授权重试）：同样的调用重新执行并拿到了结果
        JournalResume.Plan before = plan();
        RunJournal second = run("run-2");
        second.agentEntered("main");
        second.modelInput(before.contextMessages(), null);
        second.modelCallFinished(assistantCall("call_2", "sendEmail", Map.of("to", "a@b.c")), null, "tool_calls", 5);
        second.toolCallStarted(call("call_2", "sendEmail", Map.of("to", "a@b.c")), false);
        second.toolCallFinished(call("call_2", "sendEmail", Map.of("to", "a@b.c")), result("call_2", "sendEmail"), 8);
        second.finish("SUCCESS", "已发送");

        assertThat(plan().unknownCalls()).isEmpty();
    }

    @Test
    void aFailedRetryAlsoResolvesTheUnknownCall() {
        RunJournal first = run("run-1");
        first.agentEntered("main");
        first.modelInput(List.of(system(), user("发邮件")), null);
        first.modelCallFinished(assistantCall("call_1", "sendEmail", Map.of("to", "a@b.c")), null, "tool_calls", 5);
        first.toolCallStarted(call("call_1", "sendEmail", Map.of("to", "a@b.c")), false);

        JournalResume.Plan before = plan();
        RunJournal second = run("run-2");
        second.agentEntered("main");
        second.modelInput(before.contextMessages(), null);
        second.modelCallFinished(assistantCall("call_2", "sendEmail", Map.of("to", "a@b.c")), null, "tool_calls", 5);
        second.toolCallStarted(call("call_2", "sendEmail", Map.of("to", "a@b.c")), false);
        second.toolCallFailed(call("call_2", "sendEmail", Map.of("to", "a@b.c")), new IllegalStateException("smtp down"), 8);
        second.finish("SUCCESS", "发送失败");

        assertThat(plan().unknownCalls()).isEmpty();
    }

    @Test
    void aGuardRefusalDoesNotResolveTheUnknownCall() {
        RunJournal first = run("run-1");
        first.agentEntered("main");
        first.modelInput(List.of(system(), user("发邮件")), null);
        first.modelCallFinished(assistantCall("call_1", "sendEmail", Map.of("to", "a@b.c")), null, "tool_calls", 5);
        first.toolCallStarted(call("call_1", "sendEmail", Map.of("to", "a@b.c")), false);

        // 续跑（未授权）：模型又要调同一个工具，守卫拒绝（没有写意图，记一条 DENIED 结果）
        JournalResume.Plan before = plan();
        RunJournal second = run("run-2");
        second.agentEntered("main");
        second.modelInput(before.contextMessages(), null);
        second.modelCallFinished(assistantCall("call_2", "sendEmail", Map.of("to", "a@b.c")), null, "tool_calls", 5);
        second.toolCallRefused(call("call_2", "sendEmail", Map.of("to", "a@b.c")), "resume_guard",
                ResumeContext.DENIED_RESULT_TEXT);
        second.modelCallFinished(assistantText("没法重发，请授权"), null, "stop", 5);
        second.finish("SUCCESS", "没法重发，请授权");

        JournalResume.Plan after = plan();
        // 结果未知仍然在名单里（守卫拒绝没有执行调用）
        assertThat(after.unknownCalls()).hasSize(1);
        assertThat(after.unknownCalls().get(0).toolName()).isEqualTo("sendEmail");
        // 模型看到的那条拒绝结果被还原成 DENIED 的工具消息（不是缺口）
        Msg denied = after.contextMessages().stream()
                .filter(m -> m.getRole() == MsgRole.TOOL).reduce((a, b) -> b).orElseThrow();
        ToolResultBlock block = denied.getContentBlocks(ToolResultBlock.class).get(0);
        assertThat(block.getState()).isEqualTo(ToolResultState.DENIED);
        assertThat(((TextBlock) block.getOutput().get(0)).getText()).isEqualTo(ResumeContext.DENIED_RESULT_TEXT);
        assertThat(block.getMetadata()).doesNotContainKey(SessionProjection.METADATA_GAP);
    }

    @Test
    void aCallToADifferentInputDoesNotResolveTheUnknownCall() {
        RunJournal first = run("run-1");
        first.agentEntered("main");
        first.modelInput(List.of(system(), user("发邮件")), null);
        first.modelCallFinished(assistantCall("call_1", "sendEmail", Map.of("to", "a@b.c")), null, "tool_calls", 5);
        first.toolCallStarted(call("call_1", "sendEmail", Map.of("to", "a@b.c")), false);

        // 同一个工具、不同收件人：不是同一次调用，不解除 a@b.c 的"结果未知"
        JournalResume.Plan before = plan();
        RunJournal second = run("run-2");
        second.agentEntered("main");
        second.modelInput(before.contextMessages(), null);
        second.modelCallFinished(assistantCall("call_2", "sendEmail", Map.of("to", "x@y.z")), null, "tool_calls", 5);
        second.toolCallStarted(call("call_2", "sendEmail", Map.of("to", "x@y.z")), false);
        second.toolCallFinished(call("call_2", "sendEmail", Map.of("to", "x@y.z")), result("call_2", "sendEmail"), 8);
        second.finish("SUCCESS", "已发给 x@y.z");

        JournalResume.Plan after = plan();
        assertThat(after.unknownCalls()).hasSize(1);
        assertThat(after.unknownCalls().get(0).input()).isEqualTo(mapper.valueToTree(Map.of("to", "a@b.c")));
    }

    @Test
    void anIncompleteProjectionIsNotResumable() {
        sink = new RecordingSink();
        sink.events.add(new SessionEventRecord(1, SessionEventType.RUN_STARTED, null, null, false, "{}"));
        sink.events.add(new SessionEventRecord(2, SessionEventType.MODEL_INPUT, null, null, true,
                "{\"truncated\":true,\"eventType\":\"MODEL_INPUT\",\"chars\":999999,\"limit\":512000}"));

        JournalResume.Plan plan = plan();
        assertThat(plan.projection().complete()).isFalse();
        assertThat(plan.projection().resumable()).isFalse();
        assertThat(plan.projection().incompleteReason()).contains("超过存储上限");
        // 不完整的日志仍然给出上下文（只有续跑说明），由调用方按 resumable 拒绝
        assertThat(plan.contextMessages()).hasSize(1);
    }
}
