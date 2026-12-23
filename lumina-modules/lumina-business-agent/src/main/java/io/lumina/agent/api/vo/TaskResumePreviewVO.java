package io.lumina.agent.api.vo;

import lombok.Data;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 异步任务续跑的预检结果（C5）：能不能续、从哪次 Run 续、续之前要不要显式授权
 *
 * @author Lumina Team
 * @since 3.15.0
 */
@Data
public class TaskResumePreviewVO {

    private String taskUuid;
    /** 任务当前状态 */
    private String status;
    /** 是否可续跑 */
    private boolean eligible;
    /**
     * 结论代码：OK（可直接续跑）/ NEEDS_AUTHORIZATION（有结果未知的工具调用，需显式授权）/
     * SETTLE（上一次 Run 已成功结束、只差结算，不重新执行）/ QUEUED / RUNNING / COMPLETED（任务状态不允许）/
     * UNSUPPORTED_STATUS / AGENT_UNAVAILABLE / NO_JOURNAL（没有事件日志）/ JOURNAL_INCOMPLETE（日志不完整）
     */
    private String reason;
    /** 不可续跑或日志不完整时的说明（可空） */
    private String reasonDetail;
    /** 续跑方式：RESUME（开一个新的 Run 继续）/ SETTLE（直接结算）；不可续跑时为空 */
    private String mode;

    /** 最近一次 Run */
    private String lastRunId;
    private Integer lastRunNo;
    private String lastRunStatus;
    private LocalDateTime lastRunFinishTime;

    /** 结果未知的工具调用（上一次写了调用意图、没有结果的调用） */
    private List<UnknownCall> unknownCalls;
    /** SETTLE 时会写回任务结果的文本（最近一次 Run 的最终回复） */
    private String settleOutput;

    /** 一次结果未知的工具调用 */
    @Data
    public static class UnknownCall {
        private String toolName;
        /** 入参 JSON（截断展示） */
        private String input;
        /** 一句话描述：toolName(input) */
        private String description;
    }
}
