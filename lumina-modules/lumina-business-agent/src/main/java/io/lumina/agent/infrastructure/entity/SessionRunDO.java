package io.lumina.agent.infrastructure.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.io.Serializable;
import java.time.LocalDateTime;

/**
 * 会话执行 Run（DO）：一个 Turn 下的每次原生执行一行
 *
 * <p>Turn = 异步任务的任务 UUID（交互式执行 = 首个 Run 的 Trace UUID）；Run = 一次原生调用（= 一次 Trace）。
 * 续跑不产生新的 Turn，只在同一个 Turn 下开新的 Run（run_no 递增）。终态写在 RUN_FINISHED 事件到达时；
 * 进程崩溃的 Run 没有 RUN_FINISHED，停留在 RUNNING。
 *
 * @author Lumina Team
 * @since 3.15.0
 */
@Data
@TableName("lumina_session_run")
public class SessionRunDO implements Serializable {

    private static final long serialVersionUID = 1L;

    @TableId(value = "id", type = IdType.AUTO)
    private Long id;

    @TableField("tenant_id")
    private Long tenantId;

    @TableField("turn_id")
    private String turnId;

    /** = 这次执行的 Trace UUID */
    @TableField("run_id")
    private String runId;

    /** Run 在 Turn 内的序号（首次 1，续跑递增） */
    @TableField("run_no")
    private Integer runNo;

    @TableField("agent_id")
    private Long agentId;

    @TableField("agent_name")
    private String agentName;

    @TableField("agent_type")
    private String agentType;

    @TableField("conversation_uuid")
    private String conversationUuid;

    @TableField("task_uuid")
    private String taskUuid;

    @TableField("user_id")
    private Long userId;

    /** INITIAL = 首次执行；RESUME = 断点续跑 */
    @TableField("kind")
    private String kind;

    @TableField("resumed_from_run_id")
    private String resumedFromRunId;

    @TableField("resumed_by")
    private Long resumedBy;

    /** RUNNING / SUCCESS / FAILED…（取 RUN_FINISHED 的状态） */
    @TableField("status")
    private String status;

    /** 轨迹不完整（有事件没能写进去）：不能用于续跑 */
    @TableField("incomplete")
    private Integer incomplete;

    @TableField("create_time")
    private LocalDateTime createTime;

    @TableField("finish_time")
    private LocalDateTime finishTime;
}
