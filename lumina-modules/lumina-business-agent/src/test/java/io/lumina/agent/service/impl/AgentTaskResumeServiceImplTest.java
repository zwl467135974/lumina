package io.lumina.agent.service.impl;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.lumina.agent.api.dto.TaskResumeRequestDTO;
import io.lumina.agent.api.vo.SessionRunVO;
import io.lumina.agent.api.vo.TaskResumePreviewVO;
import io.lumina.agent.domain.model.Agent;
import io.lumina.agent.infrastructure.entity.AgentTaskDO;
import io.lumina.agent.infrastructure.mapper.AgentTaskMapper;
import io.lumina.agent.journal.JournalResume;
import io.lumina.agent.journal.ResumeContext;
import io.lumina.agent.journal.SessionProjection;
import io.lumina.agent.service.AgentInstanceRegistry;
import io.lumina.agent.service.AgentService;
import io.lumina.agent.service.AgentTaskService;
import io.lumina.agent.service.SessionJournalService;
import io.lumina.common.core.BaseContext;
import io.lumina.common.core.ErrorCode;
import io.lumina.common.core.LoginContext;
import io.lumina.common.exception.BusinessException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 异步任务续跑服务单元测试（C5）
 *
 * <p>固定住续跑的判定与受理：哪些状态能续、结果未知的调用要不要显式授权、最近一次 Run 已成功时直接结算、
 * 受理按状态做乐观更新（状态已变化就拒绝）、执行线程取走指令之前不派发。
 *
 * @author Lumina Team
 * @since 3.15.0
 */
class AgentTaskResumeServiceImplTest {

    private AgentTaskMapper taskMapper;
    private AgentService agentService;
    private SessionJournalService journalService;
    private AgentInstanceRegistry instanceRegistry;
    private AgentTaskService taskService;
    private io.lumina.agent.infrastructure.mapper.ToolApprovalMapper approvalMapper;
    private AgentTaskResumeServiceImpl service;

    @BeforeEach
    void setUp() {
        taskMapper = Mockito.mock(AgentTaskMapper.class);
        agentService = Mockito.mock(AgentService.class);
        journalService = Mockito.mock(SessionJournalService.class);
        instanceRegistry = Mockito.mock(AgentInstanceRegistry.class);
        taskService = Mockito.mock(AgentTaskService.class);
        approvalMapper = Mockito.mock(io.lumina.agent.infrastructure.mapper.ToolApprovalMapper.class);
        service = new AgentTaskResumeServiceImpl(taskMapper, agentService, journalService, instanceRegistry, taskService,
                approvalMapper);
        BaseContext.setCurrent(new LoginContext(7L, 1L, "admin", null, null));
        Agent agent = new Agent();
        agent.setStatus(1);
        when(agentService.getAgentById(9L)).thenReturn(agent);
    }

    @AfterEach
    void tearDown() {
        BaseContext.clear();
    }

    private static AgentTaskDO task(String status) {
        AgentTaskDO task = new AgentTaskDO();
        task.setTaskUuid("task-1");
        task.setAgentId(9L);
        task.setStatus(status);
        task.setInstanceId("inst-1");
        task.setIsDeleted(0);
        task.setTenantId(7L);
        return task;
    }

    private static SessionRunVO run(String runId, int runNo, String status) {
        SessionRunVO run = new SessionRunVO();
        run.setRunId(runId);
        run.setTurnId("task-1");
        run.setRunNo(runNo);
        run.setKind(runNo == 1 ? "INITIAL" : "RESUME");
        run.setStatus(status);
        return run;
    }

    private static JournalResume.Plan plan(boolean complete, List<ResumeContext.DeniedCall> unknown) {
        SessionProjection.Result projection = new SessionProjection.Result(
                complete ? List.of(io.agentscope.core.message.Msg.builder()
                        .role(io.agentscope.core.message.MsgRole.USER).textContent("原任务").build()) : List.of(),
                complete, complete ? null : "模型输入超过存储上限", List.of(), 0);
        return new JournalResume.Plan(projection, List.of(), unknown);
    }

    private static ResumeContext.DeniedCall sendEmail() {
        return new ResumeContext.DeniedCall("sendEmail", new ObjectMapper().valueToTree(Map.of("to", "a@b.c")));
    }

    private void given(AgentTaskDO task) {
        when(taskMapper.selectOne(any())).thenReturn(task);
    }

    private void givenJournal(String lastRunStatus, JournalResume.Plan plan) {
        when(journalService.listRuns("task-1")).thenReturn(List.of(run("run-1", 1, lastRunStatus)));
        when(journalService.resumePlan("task-1")).thenReturn(plan);
    }

    @Test
    void previewForAnInterruptedTaskWithUnknownCallsNeedsAuthorization() {
        given(task("INTERRUPTED"));
        givenJournal("RUNNING", plan(true, List.of(sendEmail())));

        TaskResumePreviewVO preview = service.preview("task-1");

        assertThat(preview.isEligible()).isTrue();
        assertThat(preview.getReason()).isEqualTo(AgentTaskResumeServiceImpl.REASON_NEEDS_AUTHORIZATION);
        assertThat(preview.getMode()).isEqualTo(AgentTaskResumeServiceImpl.MODE_RESUME);
        assertThat(preview.getLastRunId()).isEqualTo("run-1");
        assertThat(preview.getLastRunStatus()).isEqualTo("RUNNING");
        assertThat(preview.getUnknownCalls()).hasSize(1);
        assertThat(preview.getUnknownCalls().get(0).getToolName()).isEqualTo("sendEmail");
        assertThat(preview.getUnknownCalls().get(0).getInput()).contains("a@b.c");
        assertThat(preview.getUnknownCalls().get(0).getDescription()).startsWith("sendEmail(");
    }

    @Test
    void previewForAnInterruptedTaskWithoutUnknownCallsIsReady() {
        given(task("INTERRUPTED"));
        givenJournal("RUNNING", plan(true, List.of()));

        TaskResumePreviewVO preview = service.preview("task-1");

        assertThat(preview.isEligible()).isTrue();
        assertThat(preview.getReason()).isEqualTo(AgentTaskResumeServiceImpl.REASON_OK);
        assertThat(preview.getMode()).isEqualTo(AgentTaskResumeServiceImpl.MODE_RESUME);
        assertThat(preview.getUnknownCalls()).isEmpty();
    }

    @Test
    void failedAndCancelledTasksAreResumable() {
        given(task("FAILED"));
        givenJournal("FAILED", plan(true, List.of()));
        assertThat(service.preview("task-1").getReason()).isEqualTo(AgentTaskResumeServiceImpl.REASON_OK);

        given(task("CANCELLED"));
        givenJournal("CANCELLED", plan(true, List.of()));
        assertThat(service.preview("task-1").isEligible()).isTrue();
    }

    @Test
    void aFinishedRunSettlesTheTaskWithoutReExecuting() {
        AgentTaskDO interrupted = task("INTERRUPTED");
        given(interrupted);
        givenJournal("SUCCESS", plan(true, List.of()));
        when(journalService.runOutput("run-1")).thenReturn("最终回复");
        when(taskMapper.settleFromJournal("task-1", "INTERRUPTED", "最终回复")).thenReturn(1);
        AgentTaskDO settled = task("COMPLETED");
        // preview 读一次、resume 受理时再读一次（仍是 INTERRUPTED），结算后回读拿到 COMPLETED
        when(taskMapper.selectOne(any())).thenReturn(interrupted, interrupted, settled);

        TaskResumePreviewVO preview = service.preview("task-1");
        assertThat(preview.isEligible()).isTrue();
        assertThat(preview.getReason()).isEqualTo(AgentTaskResumeServiceImpl.REASON_SETTLE);
        assertThat(preview.getMode()).isEqualTo(AgentTaskResumeServiceImpl.MODE_SETTLE);
        assertThat(preview.getSettleOutput()).isEqualTo("最终回复");

        AgentTaskDO result = service.resume("task-1", null);

        assertThat(result.getStatus()).isEqualTo("COMPLETED");
        verify(taskMapper).settleFromJournal("task-1", "INTERRUPTED", "最终回复");
        verify(taskMapper, never()).claimForResume(anyString(), anyString(), anyString(), anyLong(), anyInt());
        verify(taskService, never()).dispatchTask(anyString(), any());
    }

    @Test
    void unknownCallsDoNotBlockTheResumeAndTheAuthorizationIsRecorded() {
        given(task("INTERRUPTED"));
        givenJournal("RUNNING", plan(true, List.of(sendEmail())));
        // 不勾选授权也能续跑：结果未知的调用默认不重放（执行线程把它们交给续跑守卫）
        when(taskMapper.claimForResume("task-1", "INTERRUPTED", "run-1", 1L, 0)).thenReturn(1);
        when(taskMapper.selectOne(any())).thenReturn(task("INTERRUPTED"), task("QUEUED"));

        AgentTaskDO claimed = service.resume("task-1", null);

        assertThat(claimed.getStatus()).isEqualTo("QUEUED");
        verify(taskMapper).claimForResume("task-1", "INTERRUPTED", "run-1", 1L, 0);
        verify(taskService).dispatchTask(eq("task-1"), any(LoginContext.class));
        // 之前 Run 里挂着的待审批（等待它的进程已经不在了）在受理时标成已超时
        verify(approvalMapper).expirePendingByTurn(eq("task-1"), eq(7L), any());

        // 显式授权：claim 记下 allowRetryUnknown=1
        when(taskMapper.claimForResume("task-1", "INTERRUPTED", "run-1", 1L, 1)).thenReturn(1);
        when(taskMapper.selectOne(any())).thenReturn(task("INTERRUPTED"), task("QUEUED"));
        TaskResumeRequestDTO dto = new TaskResumeRequestDTO();
        dto.setAllowRetryUnknown(true);

        service.resume("task-1", dto);

        verify(taskMapper).claimForResume("task-1", "INTERRUPTED", "run-1", 1L, 1);
        verify(taskService, org.mockito.Mockito.times(2)).dispatchTask(eq("task-1"), any(LoginContext.class));
    }

    @Test
    void resumeWithoutUnknownCallsClaimsWithRetryDisabled() {
        given(task("FAILED"));
        givenJournal("FAILED", plan(true, List.of()));
        when(taskMapper.claimForResume("task-1", "FAILED", "run-1", 1L, 0)).thenReturn(1);
        when(taskMapper.selectOne(any())).thenReturn(task("FAILED"), task("QUEUED"));

        service.resume("task-1", null);

        verify(taskMapper).claimForResume("task-1", "FAILED", "run-1", 1L, 0);
        verify(taskService).dispatchTask(eq("task-1"), any(LoginContext.class));
    }

    @Test
    void aChangedStatusIsReportedAsAConflict() {
        given(task("INTERRUPTED"));
        givenJournal("RUNNING", plan(true, List.of()));
        when(taskMapper.claimForResume("task-1", "INTERRUPTED", "run-1", 1L, 0)).thenReturn(0);

        assertThatThrownBy(() -> service.resume("task-1", null))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("状态已变化");
        verify(taskService, never()).dispatchTask(anyString(), any());
    }

    @Test
    void aRunningTaskOnALiveInstanceCannotBeResumed() {
        given(task("RUNNING"));
        when(instanceRegistry.isAlive("inst-1")).thenReturn(true);

        TaskResumePreviewVO preview = service.preview("task-1");

        assertThat(preview.isEligible()).isFalse();
        assertThat(preview.getReason()).isEqualTo(AgentTaskResumeServiceImpl.REASON_RUNNING);
        assertThatThrownBy(() -> service.resume("task-1", null))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("不能续跑");
    }

    @Test
    void aRunningTaskOnADeadInstanceIsResumable() {
        given(task("RUNNING"));
        when(instanceRegistry.isAlive("inst-1")).thenReturn(false);
        givenJournal("RUNNING", plan(true, List.of()));

        TaskResumePreviewVO preview = service.preview("task-1");

        assertThat(preview.isEligible()).isTrue();
        assertThat(preview.getMode()).isEqualTo(AgentTaskResumeServiceImpl.MODE_RESUME);
    }

    @Test
    void queuedAndCompletedTasksAreNotResumable() {
        given(task("QUEUED"));
        assertThat(service.preview("task-1").getReason()).isEqualTo(AgentTaskResumeServiceImpl.REASON_QUEUED);

        given(task("COMPLETED"));
        TaskResumePreviewVO preview = service.preview("task-1");
        assertThat(preview.isEligible()).isFalse();
        assertThat(preview.getReason()).isEqualTo(AgentTaskResumeServiceImpl.REASON_COMPLETED);
    }

    @Test
    void aTaskWithoutAJournalIsNotResumable() {
        given(task("INTERRUPTED"));
        when(journalService.listRuns("task-1")).thenReturn(List.of());

        TaskResumePreviewVO preview = service.preview("task-1");

        assertThat(preview.isEligible()).isFalse();
        assertThat(preview.getReason()).isEqualTo(AgentTaskResumeServiceImpl.REASON_NO_JOURNAL);
    }

    @Test
    void anIncompleteProjectionIsNotResumable() {
        given(task("INTERRUPTED"));
        givenJournal("RUNNING", plan(false, List.of()));

        TaskResumePreviewVO preview = service.preview("task-1");

        assertThat(preview.isEligible()).isFalse();
        assertThat(preview.getReason()).isEqualTo(AgentTaskResumeServiceImpl.REASON_JOURNAL_INCOMPLETE);
        assertThat(preview.getReasonDetail()).contains("超过存储上限");
        assertThat(preview.getLastRunId()).isEqualTo("run-1");
    }

    @Test
    void anInactiveAgentIsNotResumable() {
        given(task("INTERRUPTED"));
        Agent inactive = new Agent();
        inactive.setStatus(0);
        when(agentService.getAgentById(9L)).thenReturn(inactive);

        TaskResumePreviewVO preview = service.preview("task-1");

        assertThat(preview.isEligible()).isFalse();
        assertThat(preview.getReason()).isEqualTo(AgentTaskResumeServiceImpl.REASON_AGENT_UNAVAILABLE);
    }

    @Test
    void anUnknownTaskIsNotFound() {
        when(taskMapper.selectOne(any())).thenReturn(null);

        assertThatThrownBy(() -> service.preview("task-1"))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("不存在");
        assertThat(ErrorCode.NOT_FOUND.getCode()).isNotZero();
    }
}
