package io.lumina.agent.journal;

import com.fasterxml.jackson.databind.JsonNode;
import io.agentscope.core.message.Msg;

import java.util.List;
import java.util.Objects;

/**
 * 续跑上下文（C5）：从一次中断的 Run 继续执行时，交给引擎与 Tracer 的续跑信息
 *
 * <p>引擎用它替换常规的上下文构建（还原出的模型可见上下文 + 续跑说明），Tracer 用它执行续跑守卫：
 * 上一次执行里结果未知的工具调用默认不重放（显式授权后 {@code deniedCalls} 为空）。
 *
 * @param resumedFromRunId 从哪里续（被中断的那次 Run 的 run_id）
 * @param resumedBy        发起续跑的用户 ID
 * @param contextMessages  续跑用的模型可见上下文（上次执行走到哪一步的还原 + 续跑说明）
 * @param deniedCalls      结果未知、默认不重放的工具调用（按工具名 + 入参比对）
 * @author Lumina Team
 * @since 3.15.0
 */
public record ResumeContext(String resumedFromRunId, Long resumedBy, List<Msg> contextMessages,
                            List<DeniedCall> deniedCalls) {

    /** 续跑说明消息的名字：同一个 Turn 多次续跑时，旧说明在生成新计划时被丢掉 */
    public static final String NOTE_NAME = "lumina_resume_note";

    /** 续跑说明：接在还原出的上下文后面，作为本轮的用户消息 */
    public static final String NOTE_TEXT =
            "【续跑】上一次执行在这里中断，上面是中断前模型实际看到的全部上下文。标为结果未知的工具调用不要假设已经成功："
                    + "这次执行不会自动重试它们（除非用户显式授权），需要时请告知用户。"
                    + "请从中断处继续完成原任务，不要重复已经完成的工作。";

    /** 续跑守卫拒绝一次结果未知的工具调用时，模型收到的结果文本 */
    public static final String DENIED_RESULT_TEXT =
            "【续跑守卫】上一次执行在调用这个工具时中断，那次调用的结果未知（可能已经执行、也可能没有）。"
                    + "为避免重复产生副作用，这次没有执行。请基于已有信息继续；确实必须重新执行时，"
                    + "请告知用户需要在续跑时显式授权“允许重试结果未知的工具调用”。";

    /** 结果未知的一次工具调用：工具名 + 与事件日志里一致的规范化入参（可为 null = 调用没有入参） */
    public record DeniedCall(String toolName, JsonNode input) {

        /** 展示用的一句话描述（入参截断） */
        public String describe() {
            String json = input == null ? "" : input.toString();
            return toolName + "(" + (json.length() > 160 ? json.substring(0, 160) + "…" : json) + ")";
        }
    }

    public ResumeContext {
        contextMessages = contextMessages == null ? List.of() : List.copyOf(contextMessages);
        deniedCalls = deniedCalls == null ? List.of() : List.copyOf(deniedCalls);
    }

    /**
     * 这次调用是不是被守卫拦下的那一次：工具名相同、入参树相等
     *
     * @return 命中时返回对应的条目，否则 null
     */
    public DeniedCall deny(String toolName, JsonNode input) {
        for (DeniedCall call : deniedCalls) {
            if (Objects.equals(call.toolName(), toolName) && Objects.equals(call.input(), input)) {
                return call;
            }
        }
        return null;
    }
}
