package io.lumina.agent.infrastructure.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * Agent 异步任务 DO
 *
 * @author Lumina Team
 * @since 2.0.0
 */
@Data
@TableName("lumina_agent_task")
public class AgentTaskDO {

    @TableId(type = IdType.AUTO)
    private Long id;

    private String taskUuid;
    private Long agentId;
    private String conversationUuid;
    /** 所属批次父任务（分治模式子任务专用） */
    private String parentUuid;
    /** 分片序号（从 0 起） */
    private Integer bundleIndex;
    /** 批次总分片数 */
    private Integer bundleCount;
    private String inputText;
    private String fileIds;
    private String status;
    private String result;
    private String errorMessage;
    private Integer promptTokens;
    private Integer completionTokens;
    private Integer totalTokens;
    private String modelName;
    private String provider;
    private Long durationMs;

    /**
     * 触发来源（定时 trigger 的 id，手动提交为 null）
     */
    private Long triggerId;

    /**
     * 提交实例标识（AgentInstanceRegistry 生成；多实例对账只处理
     * 心跳已消失的死亡实例任务，NULL 为存量遗留行）
     *
     * @since 3.12.1
     */
    private String instanceId;

    /**
     * 续跑（C5）：从哪次 Run 续（被中断 Run 的 run_id）。
     * 续跑受理时写入（任务回到 QUEUED），执行线程取走续跑指令时清空——只消费一次
     *
     * @since 3.15.0
     */
    private String resumeFromRunId;

    /**
     * 续跑（C5）：发起续跑的用户 ID
     *
     * @since 3.15.0
     */
    private Long resumeBy;

    /**
     * 续跑（C5）：是否显式授权重试结果未知的工具调用（0 否 / 1 是）
     *
     * @since 3.15.0
     */
    private Integer resumeAllowRetryUnknown;

    private Long tenantId;
    private Long createBy;
    private LocalDateTime createTime;
    private LocalDateTime updateTime;

    @TableField("is_deleted")
    private Integer isDeleted;
}
