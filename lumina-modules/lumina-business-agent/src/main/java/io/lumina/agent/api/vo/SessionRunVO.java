package io.lumina.agent.api.vo;

import lombok.Data;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

/**
 * 会话执行 Run（VO）
 *
 * @author Lumina Team
 * @since 3.15.0
 */
@Data
public class SessionRunVO {
    /** Run ID（= 这次执行的 Trace UUID） */
    private String runId;
    /** Turn ID（异步任务 = 任务 UUID；交互式 = 首个 Run 的 Trace UUID） */
    private String turnId;
    /** Run 在 Turn 内的序号（首次 1，续跑递增） */
    private Integer runNo;
    /** INITIAL = 首次执行；RESUME = 断点续跑 */
    private String kind;
    /** RUNNING / SUCCESS / FAILED…；进程崩溃的 Run 停留在 RUNNING */
    private String status;
    /** 轨迹不完整（有事件没能写进去）：不能用于续跑 */
    private Boolean incomplete;
    private Long agentId;
    private String agentName;
    private String agentType;
    private String conversationUuid;
    private String taskUuid;
    private Long userId;
    private LocalDateTime createTime;
    private LocalDateTime finishTime;
    /** 取自 RUN_FINISHED：模型调用次数 */
    private Integer modelCalls;
    /** 取自 RUN_FINISHED：工具调用次数 */
    private Integer toolCalls;
    /** 取自 RUN_FINISHED：Run 结束时仍未结束的工具调用 [{toolCallId, toolName}] */
    private List<Map<String, Object>> unfinishedToolCalls;
}
