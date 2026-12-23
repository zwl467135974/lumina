package io.lumina.agent.journal;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.lumina.agent.infrastructure.entity.SessionEventDO;
import io.lumina.agent.infrastructure.entity.SessionRunDO;
import io.lumina.agent.infrastructure.mapper.SessionEventMapper;
import io.lumina.agent.infrastructure.mapper.SessionRunMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.transaction.annotation.Transactional;

import java.lang.reflect.Method;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 会话事件日志落盘出口单元测试
 *
 * <p>固定住三件事：Run 序号的分配与并发冲突重试；事件到表行的映射（一批一条 INSERT）；
 * RUN_FINISHED 到达时把 Run 行写成终态。写前日志依赖"append 返回即已持久化"，所以写入失败必须原样上抛。
 *
 * @author Lumina Team
 * @since 3.15.0
 */
class DbSessionEventSinkTest {

    private SessionRunMapper runMapper;
    private SessionEventMapper eventMapper;
    private DbSessionEventSink sink;

    @BeforeEach
    void setUp() {
        runMapper = Mockito.mock(SessionRunMapper.class);
        eventMapper = Mockito.mock(SessionEventMapper.class);
        sink = new DbSessionEventSink(runMapper, eventMapper, new ObjectMapper());
    }

    private static SessionRunInfo info(Long tenantId) {
        return new SessionRunInfo("turn-1", "run-1", 0, tenantId, 5L, 9L, "助手", "react", "conv-1", "task-1");
    }

    private static SessionEventRecord event(int seq, String type) {
        return new SessionEventRecord(seq, type, null, null, false, "{}");
    }

    @Test
    void openRunAllocatesNextRunNumber() {
        when(runMapper.selectMaxRunNo("turn-1", 7L)).thenReturn(2);

        int runNo = sink.openRun(info(7L));

        assertThat(runNo).isEqualTo(3);
        ArgumentCaptor<SessionRunDO> captor = ArgumentCaptor.forClass(SessionRunDO.class);
        verify(runMapper).insertRun(captor.capture());
        SessionRunDO row = captor.getValue();
        assertThat(row.getTenantId()).isEqualTo(7L);
        assertThat(row.getTurnId()).isEqualTo("turn-1");
        assertThat(row.getRunId()).isEqualTo("run-1");
        assertThat(row.getRunNo()).isEqualTo(3);
        assertThat(row.getKind()).isEqualTo(DbSessionEventSink.KIND_INITIAL);
        assertThat(row.getStatus()).isEqualTo(DbSessionEventSink.STATUS_RUNNING);
        assertThat(row.getIncomplete()).isZero();
        assertThat(row.getAgentId()).isEqualTo(9L);
        assertThat(row.getAgentName()).isEqualTo("助手");
        assertThat(row.getAgentType()).isEqualTo("react");
        assertThat(row.getUserId()).isEqualTo(5L);
        assertThat(row.getConversationUuid()).isEqualTo("conv-1");
        assertThat(row.getTaskUuid()).isEqualTo("task-1");
    }

    @Test
    void openRunOnFirstRunGetsNumberOne() {
        when(runMapper.selectMaxRunNo("turn-1", 7L)).thenReturn(0);

        assertThat(sink.openRun(info(7L))).isEqualTo(1);
    }

    @Test
    void aResumedRunIsRecordedAsResumeWithItsOrigin() {
        when(runMapper.selectMaxRunNo("turn-1", 7L)).thenReturn(1);
        SessionRunInfo resumed = new SessionRunInfo("turn-1", "run-2", 0, 7L, 5L, 9L, "助手", "react",
                "conv-1", "task-1", "run-1", 6L);

        int runNo = sink.openRun(resumed);

        assertThat(runNo).isEqualTo(2);
        ArgumentCaptor<SessionRunDO> captor = ArgumentCaptor.forClass(SessionRunDO.class);
        verify(runMapper).insertRun(captor.capture());
        SessionRunDO row = captor.getValue();
        assertThat(row.getKind()).isEqualTo(DbSessionEventSink.KIND_RESUME);
        assertThat(row.getResumedFromRunId()).isEqualTo("run-1");
        assertThat(row.getResumedBy()).isEqualTo(6L);
        assertThat(row.getRunNo()).isEqualTo(2);
    }

    @Test
    void openRunWithoutTenantFallsBackToPlatformTenant() {
        when(runMapper.selectMaxRunNo("turn-1", 0L)).thenReturn(0);

        int runNo = sink.openRun(info(null));

        assertThat(runNo).isEqualTo(1);
        // 列 NOT NULL：归属始终带租户，没有登录上下文的线程按 0（平台租户），不留 NULL
        ArgumentCaptor<SessionRunDO> captor = ArgumentCaptor.forClass(SessionRunDO.class);
        verify(runMapper).insertRun(captor.capture());
        assertThat(captor.getValue().getTenantId()).isZero();
    }

    @Test
    void openRunRetriesWhenAnotherRunTookTheSameNumber() {
        when(runMapper.selectMaxRunNo("turn-1", 7L)).thenReturn(1, 2);
        when(runMapper.insertRun(any(SessionRunDO.class)))
                .thenThrow(new DuplicateKeyException("uk_turn_run"))
                .thenReturn(1);

        int runNo = sink.openRun(info(7L));

        // 同一 Turn 的另一个 Run 抢先落了序号 2：换下一个序号重试
        assertThat(runNo).isEqualTo(3);
        verify(runMapper, times(2)).insertRun(any(SessionRunDO.class));
    }

    @Test
    void openRunGivesUpAfterRepeatedConflicts() {
        when(runMapper.selectMaxRunNo("turn-1", 7L)).thenReturn(1);
        when(runMapper.insertRun(any(SessionRunDO.class)))
                .thenThrow(new DuplicateKeyException("uk_turn_run"));

        assertThatThrownBy(() -> sink.openRun(info(7L)))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("turn-1")
                .hasCauseInstanceOf(DuplicateKeyException.class);
        verify(runMapper, times(DbSessionEventSink.MAX_RUN_NO_ATTEMPTS)).insertRun(any(SessionRunDO.class));
    }

    @Test
    @SuppressWarnings("unchecked")
    void appendMapsEventsIntoOneBatch() {
        SessionEventRecord started = new SessionEventRecord(2, SessionEventType.TOOL_CALL_STARTED,
                "msg-1", "call-1", true, "{\"toolName\":\"echo\"}");

        sink.append(info(7L), List.of(event(1, SessionEventType.RUN_STARTED), started));

        ArgumentCaptor<List<SessionEventDO>> captor = ArgumentCaptor.forClass(List.class);
        verify(eventMapper).insertBatch(captor.capture());
        List<SessionEventDO> rows = captor.getValue();
        assertThat(rows).hasSize(2);
        SessionEventDO first = rows.get(0);
        assertThat(first.getTenantId()).isEqualTo(7L);
        assertThat(first.getTurnId()).isEqualTo("turn-1");
        assertThat(first.getRunId()).isEqualTo("run-1");
        assertThat(first.getRunNo()).isZero(); // 出口不改写序号：以归属里带的为准
        assertThat(first.getSeq()).isEqualTo(1);
        assertThat(first.getEventType()).isEqualTo(SessionEventType.RUN_STARTED);
        assertThat(first.getModelVisible()).isZero();
        assertThat(first.getPayload()).isEqualTo("{}");
        assertThat(first.getAgentId()).isEqualTo(9L);
        assertThat(first.getConversationUuid()).isEqualTo("conv-1");
        assertThat(first.getTaskUuid()).isEqualTo("task-1");
        assertThat(first.getUserId()).isEqualTo(5L);
        SessionEventDO second = rows.get(1);
        assertThat(second.getSeq()).isEqualTo(2);
        assertThat(second.getEventType()).isEqualTo(SessionEventType.TOOL_CALL_STARTED);
        assertThat(second.getMessageId()).isEqualTo("msg-1");
        assertThat(second.getToolCallId()).isEqualTo("call-1");
        assertThat(second.getModelVisible()).isEqualTo(1);
        assertThat(second.getPayload()).isEqualTo("{\"toolName\":\"echo\"}");
        // 没有 RUN_FINISHED：Run 行不动
        verify(runMapper, never()).finishRun(anyString(), anyLong(), anyString(), anyInt());
    }

    @Test
    void appendFinishesRunWhenRunFinishedArrives() {
        SessionEventRecord finished = new SessionEventRecord(6, SessionEventType.RUN_FINISHED, null, null, false,
                "{\"status\":\"FAILED\",\"modelCalls\":2,\"toolCalls\":1,\"incomplete\":true,"
                        + "\"unfinishedToolCalls\":[{\"toolCallId\":\"call-1\",\"toolName\":\"echo\"}]}");

        sink.append(info(7L), List.of(event(5, SessionEventType.CHECKPOINT), finished));

        verify(eventMapper).insertBatch(any());
        verify(runMapper).finishRun("run-1", 7L, "FAILED", 1);
    }

    @Test
    void appendCleanFinishWritesZeroIncompleteFlag() {
        SessionEventRecord finished = new SessionEventRecord(4, SessionEventType.RUN_FINISHED, null, null, false,
                "{\"status\":\"SUCCESS\",\"modelCalls\":1,\"toolCalls\":0,\"incomplete\":false}");

        sink.append(info(7L), List.of(finished));

        verify(runMapper).finishRun(eq("run-1"), eq(7L), eq("SUCCESS"), eq(0));
    }

    @Test
    void appendIsTransactional() throws Exception {
        Method append = DbSessionEventSink.class.getMethod("append", SessionRunInfo.class, List.class);
        Transactional transactional = append.getAnnotation(Transactional.class);

        // 事件与 Run 终态要么一起落库、要么都不落
        assertThat(transactional).isNotNull();
        assertThat(transactional.rollbackFor()).contains(Exception.class);
    }

    @Test
    void insertFailurePropagatesSoWriteAheadLogCanRefuseTheTool() {
        Mockito.when(eventMapper.insertBatch(any()))
                .thenThrow(new DataAccessResourceFailureException("连接断开"));

        // 不吞异常：写前日志靠这个异常判定"意图没落盘"，从而不执行工具
        assertThatThrownBy(() -> sink.append(info(7L), List.of(event(2, SessionEventType.TOOL_CALL_STARTED))))
                .isInstanceOf(DataAccessResourceFailureException.class);
        verify(runMapper, never()).finishRun(anyString(), anyLong(), anyString(), anyInt());
    }
}
