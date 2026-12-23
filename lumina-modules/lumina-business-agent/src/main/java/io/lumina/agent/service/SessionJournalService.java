package io.lumina.agent.service;

import io.lumina.agent.api.vo.SessionContextVO;
import io.lumina.agent.api.vo.SessionEventVO;
import io.lumina.agent.api.vo.SessionRunVO;
import io.lumina.agent.journal.SessionEventRecord;
import jakarta.validation.constraints.NotBlank;

import java.util.List;

/**
 * 会话事件日志：读取、轨迹还原、保留期清理
 *
 * <p>写入由 {@code DbSessionEventSink} 负责（在执行的线程上）；这里的读取都在请求线程上，走租户插件。
 *
 * @author Lumina Team
 * @since 3.15.0
 */
public interface SessionJournalService {

    /** 一个 Turn 下的全部 Run（按序号升序） */
    List<SessionRunVO> listRuns(@NotBlank String turnId);

    /** 一个 Run 的全部事件（按 seq 升序） */
    List<SessionEventVO> listEvents(@NotBlank String runId);

    /** 从事件日志还原模型可见上下文（展示用） */
    SessionContextVO project(@NotBlank String turnId);

    /** 一个 Turn 的全部事件（内部用：续跑时还原上下文；按 run_no、seq 升序） */
    List<SessionEventRecord> loadEvents(@NotBlank String turnId);

    /**
     * 续跑计划（C5）：从 Turn 的全部事件推导——还原出的上下文 + 续跑说明、结果未知不重放的调用、投影完整性
     *
     * @param turnId Turn ID（异步任务 = taskUuid）
     */
    io.lumina.agent.journal.JournalResume.Plan resumePlan(@NotBlank String turnId);

    /**
     * 一次 Run 的最终回复（RUN_FINISHED 载荷里的 outputText；没有则 null）——续跑落定时用
     *
     * @param runId Run ID（= Trace UUID）
     */
    String runOutput(@NotBlank String runId);

    /** 删除保留期之前的事件与 Run 行，返回删除行数 */
    int cleanupExpired(int retentionDays);
}
