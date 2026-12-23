package io.lumina.agent.journal;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.agentscope.core.message.Msg;
import io.agentscope.core.message.MsgRole;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 从一个 Turn 的事件日志推导续跑计划（纯函数）
 *
 * <p>上下文取 {@link SessionProjection} 的还原结果：去掉开头的系统消息（引擎会带上自己的系统提示）、
 * 去掉此前续跑留下的说明消息，末尾追加本次的续跑说明。
 *
 * <p>结果未知的调用（续跑守卫的名单）按"单调"规则从全部 Run 推出来，不依赖任何额外标记：
 * 一个 Run 里写了调用意图（{@code TOOL_CALL_STARTED}）却没有任何结果事件，它就是结果未知的；
 * 之后哪个 Run 里同一次调用（工具名 + 入参相同）有了真实结果（成功、失败或其它非 DENIED 状态）才算补上。
 * 守卫拒绝的记录（{@code TOOL_CALL_FINISHED}、state=DENIED、executed=false）没有执行调用，不改变"结果未知"。
 * 意图没落盘的调用（{@code not_started}）确定没有执行，不在名单里。
 *
 * @author Lumina Team
 * @since 3.15.0
 */
public final class JournalResume {

    /**
     * @param projection      模型可见上下文的还原结果（含完整性与缺口）
     * @param contextMessages 续跑时要交给引擎的上下文（去系统提示与旧说明，末尾带本次续跑说明）
     * @param unknownCalls    结果未知、默认不重放的工具调用
     */
    public record Plan(SessionProjection.Result projection, List<Msg> contextMessages,
                       List<ResumeContext.DeniedCall> unknownCalls) {
    }

    private JournalResume() {
    }

    /**
     * 推导续跑计划
     *
     * @param turnEvents 一个 Turn 的全部事件（按 run_no、seq 升序：{@code SessionJournalService.loadEvents}）
     * @param codec      消息编解码（与写入同一套规则）
     */
    public static Plan plan(List<SessionEventRecord> turnEvents, JournalMsgCodec codec) {
        List<SessionEventRecord> events = turnEvents == null ? List.of() : turnEvents;
        SessionProjection.Result projection = SessionProjection.derive(events, codec);
        List<ResumeContext.DeniedCall> unknown = unknownCalls(events, codec.mapper());

        List<Msg> context = new ArrayList<>();
        List<Msg> projected = projection.messages();
        int start = 0;
        while (start < projected.size() && projected.get(start).getRole() == MsgRole.SYSTEM) {
            start++;
        }
        for (int i = start; i < projected.size(); i++) {
            Msg message = projected.get(i);
            if (message.getRole() == MsgRole.USER && ResumeContext.NOTE_NAME.equals(message.getName())) {
                continue;
            }
            context.add(message);
        }
        context.add(Msg.builder().role(MsgRole.USER).name(ResumeContext.NOTE_NAME)
                .textContent(ResumeContext.NOTE_TEXT).build());
        return new Plan(projection, List.copyOf(context), unknown);
    }

    static List<ResumeContext.DeniedCall> unknownCalls(List<SessionEventRecord> events, ObjectMapper mapper) {
        // 当前 Run：toolCallId → 这次调用（工具名 + 入参）
        Map<String, ResumeContext.DeniedCall> started = new HashMap<>();
        // 当前 Run：写了意图、还没有结果的调用
        Map<String, ResumeContext.DeniedCall> pending = new LinkedHashMap<>();
        // 跨 Run：结果未知的调用（同一 key 只留一份，顺序按首次出现）
        Map<ResumeContext.DeniedCall, Boolean> unknown = new LinkedHashMap<>();
        for (SessionEventRecord event : events) {
            switch (event.type()) {
                case SessionEventType.RUN_STARTED, SessionEventType.RUN_RESUMED -> {
                    flush(pending, unknown);
                    started.clear();
                    pending.clear();
                }
                case SessionEventType.TOOL_CALL_STARTED -> {
                    JsonNode payload = parse(mapper, event.payload());
                    if (payload == null || event.toolCallId() == null) {
                        break;
                    }
                    ResumeContext.DeniedCall call = new ResumeContext.DeniedCall(
                            payload.path("toolName").asText("unknown"), payload.get("input"));
                    started.put(event.toolCallId(), call);
                    pending.put(event.toolCallId(), call);
                }
                case SessionEventType.TOOL_CALL_FINISHED -> {
                    ResumeContext.DeniedCall call = event.toolCallId() != null ? started.get(event.toolCallId()) : null;
                    if (call == null) {
                        // 没有对应意图的 FINISHED（含守卫拒绝：它不写意图，state=DENIED）：不改变名单
                        break;
                    }
                    started.remove(event.toolCallId());
                    pending.remove(event.toolCallId());
                    JsonNode payload = parse(mapper, event.payload());
                    boolean denied = payload != null && "DENIED".equals(payload.path("state").asText("SUCCESS"));
                    if (!denied) {
                        unknown.remove(call);
                    }
                }
                case SessionEventType.TOOL_CALL_FAILED -> {
                    ResumeContext.DeniedCall call = event.toolCallId() != null ? started.get(event.toolCallId()) : null;
                    if (call == null) {
                        break;
                    }
                    started.remove(event.toolCallId());
                    pending.remove(event.toolCallId());
                    unknown.remove(call);
                }
                default -> {
                    // 其它事件不改变调用状态
                }
            }
        }
        flush(pending, unknown);
        return List.copyOf(unknown.keySet());
    }

    private static void flush(Map<String, ResumeContext.DeniedCall> pending,
                              Map<ResumeContext.DeniedCall, Boolean> unknown) {
        for (ResumeContext.DeniedCall call : pending.values()) {
            unknown.putIfAbsent(call, Boolean.TRUE);
        }
    }

    private static JsonNode parse(ObjectMapper mapper, String json) {
        try {
            JsonNode node = json != null ? mapper.readTree(json) : null;
            return node != null && node.isObject() ? node : null;
        } catch (Exception e) {
            return null;
        }
    }
}
