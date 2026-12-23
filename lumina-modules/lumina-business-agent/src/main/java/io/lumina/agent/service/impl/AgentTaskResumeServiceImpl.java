package io.lumina.agent.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import io.lumina.agent.api.dto.TaskResumeRequestDTO;
import io.lumina.agent.api.vo.SessionRunVO;
import io.lumina.agent.api.vo.TaskResumePreviewVO;
import io.lumina.agent.domain.model.Agent;
import io.lumina.agent.infrastructure.entity.AgentTaskDO;
import io.lumina.agent.infrastructure.mapper.AgentTaskMapper;
import io.lumina.agent.infrastructure.mapper.ToolApprovalMapper;
import io.lumina.agent.journal.JournalResume;
import io.lumina.agent.journal.ResumeContext;
import io.lumina.agent.journal.SessionProjection;
import io.lumina.agent.service.AgentInstanceRegistry;
import io.lumina.agent.service.AgentService;
import io.lumina.agent.service.AgentTaskResumeService;
import io.lumina.agent.service.AgentTaskService;
import io.lumina.agent.service.SessionJournalService;
import io.lumina.common.core.BaseContext;
import io.lumina.common.core.ErrorCode;
import io.lumina.common.core.LoginContext;
import io.lumina.common.exception.BusinessException;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.validation.annotation.Validated;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

/**
 * 异步任务断点续跑实现（C5）
 *
 * <p>预检与受理用同一套判定（{@link #evaluate}）：任务状态 → Agent 可用 → 事件日志的还原结果。
 * 受理时按任务当前状态做乐观更新（{@code claimForResume}，0 行 = 状态已变化）；
 * 执行线程取走续跑指令时再清空（{@code consumeResume}）——续跑指令只消费一次。
 *
 * @author Lumina Team
 * @since 3.15.0
 */
@Slf4j
@Service
@Validated
@RequiredArgsConstructor
public class AgentTaskResumeServiceImpl implements AgentTaskResumeService {

    static final String STATUS_QUEUED = "QUEUED";
    static final String STATUS_RUNNING = "RUNNING";
    static final String STATUS_COMPLETED = "COMPLETED";
    static final String STATUS_FAILED = "FAILED";
    static final String STATUS_CANCELLED = "CANCELLED";
    static final String STATUS_INTERRUPTED = "INTERRUPTED";

    public static final String REASON_OK = "OK";
    public static final String REASON_NEEDS_AUTHORIZATION = "NEEDS_AUTHORIZATION";
    public static final String REASON_SETTLE = "SETTLE";
    public static final String REASON_QUEUED = "QUEUED";
    public static final String REASON_RUNNING = "RUNNING";
    public static final String REASON_COMPLETED = "COMPLETED";
    public static final String REASON_UNSUPPORTED_STATUS = "UNSUPPORTED_STATUS";
    public static final String REASON_AGENT_UNAVAILABLE = "AGENT_UNAVAILABLE";
    public static final String REASON_NO_JOURNAL = "NO_JOURNAL";
    public static final String REASON_JOURNAL_INCOMPLETE = "JOURNAL_INCOMPLETE";

    public static final String MODE_RESUME = "RESUME";
    public static final String MODE_SETTLE = "SETTLE";

    static final String RUN_SUCCESS = "SUCCESS";
    static final int UNKNOWN_INPUT_DISPLAY_MAX = 300;

    private final AgentTaskMapper agentTaskMapper;
    private final AgentService agentService;
    private final SessionJournalService sessionJournalService;
    private final AgentInstanceRegistry instanceRegistry;
    private final AgentTaskService agentTaskService;
    private final ToolApprovalMapper toolApprovalMapper;

    @Override
    public TaskResumePreviewVO preview(String taskUuid) {
        return evaluate(loadTask(taskUuid));
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public AgentTaskDO resume(String taskUuid, TaskResumeRequestDTO dto) {
        AgentTaskDO task = loadTask(taskUuid);
        TaskResumePreviewVO evaluation = evaluate(task);
        if (!evaluation.isEligible()) {
            throw new BusinessException(ErrorCode.CONFLICT, "当前任务不能续跑: " + evaluation.getReason());
        }
        boolean allowRetry = dto != null && Boolean.TRUE.equals(dto.getAllowRetryUnknown());

        if (MODE_SETTLE.equals(evaluation.getMode())) {
            String output = evaluation.getSettleOutput() != null ? evaluation.getSettleOutput() : "";
            int rows = agentTaskMapper.settleFromJournal(taskUuid, task.getStatus(), output);
            if (rows == 0) {
                throw new BusinessException(ErrorCode.CONFLICT, "任务状态已变化，请刷新后重试");
            }
            expireStaleApprovals(task);
            log.info("任务从事件日志落定（最近一次 Run 已成功结束，不重新执行）: taskUuid={}, runId={}",
                    taskUuid, evaluation.getLastRunId());
            return loadTask(taskUuid);
        }

        if (REASON_NEEDS_AUTHORIZATION.equals(evaluation.getReason()) && !allowRetry) {
            log.info("续跑未授权重试结果未知的工具调用，续跑守卫会拦下它们: taskUuid={}, count={}",
                    taskUuid, evaluation.getUnknownCalls() != null ? evaluation.getUnknownCalls().size() : 0);
        }

        int rows = agentTaskMapper.claimForResume(taskUuid, task.getStatus(), evaluation.getLastRunId(),
                BaseContext.getUserId(), allowRetry ? 1 : 0);
        if (rows == 0) {
            throw new BusinessException(ErrorCode.CONFLICT, "任务状态已变化，请刷新后重试");
        }
        expireStaleApprovals(task);
        LoginContext loginContext = BaseContext.current();
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    agentTaskService.dispatchTask(taskUuid, loginContext);
                }
            });
        } else {
            agentTaskService.dispatchTask(taskUuid, loginContext);
        }
        log.info("任务续跑已受理: taskUuid={}, fromRun={}, allowRetryUnknown={}, by={}",
                taskUuid, evaluation.getLastRunId(), allowRetry, BaseContext.getUserId());
        return loadTask(taskUuid);
    }

    /**
     * 续跑判定（预检与受理共用）
     */
    TaskResumePreviewVO evaluate(AgentTaskDO task) {
        TaskResumePreviewVO vo = new TaskResumePreviewVO();
        vo.setTaskUuid(task.getTaskUuid());
        vo.setStatus(task.getStatus());

        // 1. 任务状态：只有被中断的任务能续
        String status = task.getStatus();
        if (STATUS_QUEUED.equals(status)) {
            return ineligible(vo, REASON_QUEUED, "任务在排队中");
        }
        if (STATUS_RUNNING.equals(status) && instanceAlive(task)) {
            return ineligible(vo, REASON_RUNNING, "任务正在执行");
        }
        if (STATUS_COMPLETED.equals(status)) {
            return ineligible(vo, REASON_COMPLETED, "任务已完成");
        }
        boolean resumableStatus = STATUS_FAILED.equals(status) || STATUS_CANCELLED.equals(status)
                || STATUS_INTERRUPTED.equals(status) || STATUS_RUNNING.equals(status);
        if (!resumableStatus) {
            return ineligible(vo, REASON_UNSUPPORTED_STATUS, "任务状态不支持续跑: " + status);
        }

        // 2. Agent 仍可用
        Agent agent;
        try {
            agent = agentService.getAgentById(task.getAgentId());
        } catch (RuntimeException e) {
            agent = null;
        }
        if (agent == null || !agent.isActive()) {
            return ineligible(vo, REASON_AGENT_UNAVAILABLE, "Agent 不存在或未启用");
        }

        // 3. 事件日志：最近一次 Run 与还原结果
        List<SessionRunVO> runs = sessionJournalService.listRuns(task.getTaskUuid());
        if (runs.isEmpty()) {
            return ineligible(vo, REASON_NO_JOURNAL, "这个任务没有事件日志（没有进入执行，或早于会话事件轨迹上线）");
        }
        SessionRunVO last = runs.get(runs.size() - 1);
        vo.setLastRunId(last.getRunId());
        vo.setLastRunNo(last.getRunNo());
        vo.setLastRunStatus(last.getStatus());
        vo.setLastRunFinishTime(last.getFinishTime());

        JournalResume.Plan plan = sessionJournalService.resumePlan(task.getTaskUuid());
        SessionProjection.Result projection = plan.projection();
        if (!projection.complete() || !projection.resumable()) {
            String detail = projection.incompleteReason() != null ? projection.incompleteReason()
                    : "没有可重放的上下文";
            return ineligible(vo, REASON_JOURNAL_INCOMPLETE, detail);
        }

        // 最近一次 Run 已经成功结束、只是任务没来得及结算：直接结算，不重新执行
        if (RUN_SUCCESS.equals(last.getStatus())) {
            vo.setEligible(true);
            vo.setReason(REASON_SETTLE);
            vo.setMode(MODE_SETTLE);
            vo.setSettleOutput(sessionJournalService.runOutput(last.getRunId()));
            return vo;
        }

        List<TaskResumePreviewVO.UnknownCall> unknown = new ArrayList<>();
        for (ResumeContext.DeniedCall call : plan.unknownCalls()) {
            TaskResumePreviewVO.UnknownCall item = new TaskResumePreviewVO.UnknownCall();
            item.setToolName(call.toolName());
            String input = call.input() != null ? call.input().toString() : null;
            if (input != null && input.length() > UNKNOWN_INPUT_DISPLAY_MAX) {
                input = input.substring(0, UNKNOWN_INPUT_DISPLAY_MAX) + "…";
            }
            item.setInput(input);
            item.setDescription(call.describe());
            unknown.add(item);
        }
        vo.setUnknownCalls(unknown);
        vo.setEligible(true);
        vo.setMode(MODE_RESUME);
        vo.setReason(unknown.isEmpty() ? REASON_OK : REASON_NEEDS_AUTHORIZATION);
        return vo;
    }

    /** RUNNING 的任务：所属实例还活着就认为正在执行（Redis 不可用时按活着处理，fail-safe） */
    private boolean instanceAlive(AgentTaskDO task) {
        return task.getInstanceId() != null && instanceRegistry.isAlive(task.getInstanceId());
    }

    /**
     * 之前 Run 里还挂着的 PENDING 审批：等待它的进程已经不在了（任务被中断才走到续跑），标成 EXPIRED
     */
    private void expireStaleApprovals(AgentTaskDO task) {
        try {
            int expired = toolApprovalMapper.expirePendingByTurn(task.getTaskUuid(), task.getTenantId(), LocalDateTime.now());
            if (expired > 0) {
                log.info("续跑时把失效的待审批标成已超时: taskUuid={}, count={}", task.getTaskUuid(), expired);
            }
        } catch (RuntimeException e) {
            // 台账清理失败不影响续跑本身
            log.warn("清理失效的待审批失败（不影响续跑）: taskUuid={}, error={}", task.getTaskUuid(), e.getMessage());
        }
    }

    private static TaskResumePreviewVO ineligible(TaskResumePreviewVO vo, String reason, String detail) {
        vo.setEligible(false);
        vo.setReason(reason);
        vo.setReasonDetail(detail);
        vo.setUnknownCalls(List.of());
        return vo;
    }

    private AgentTaskDO loadTask(String taskUuid) {
        LambdaQueryWrapper<AgentTaskDO> wrapper = Wrappers.<AgentTaskDO>lambdaQuery()
                .eq(AgentTaskDO::getTaskUuid, taskUuid)
                .eq(AgentTaskDO::getTenantId, BaseContext.getTenantId())
                .eq(AgentTaskDO::getIsDeleted, 0)
                .last("LIMIT 1");
        AgentTaskDO task = agentTaskMapper.selectOne(wrapper);
        if (task == null) {
            throw new BusinessException(ErrorCode.NOT_FOUND, "Agent 任务不存在: " + taskUuid);
        }
        return task;
    }
}
