package io.lumina.agent.service;

import io.lumina.agent.api.dto.TaskResumeRequestDTO;
import io.lumina.agent.api.vo.TaskResumePreviewVO;
import io.lumina.agent.infrastructure.entity.AgentTaskDO;

/**
 * 异步任务断点续跑（C5）
 *
 * <p>被中断的任务（INTERRUPTED：服务重启 / 进程死亡；FAILED：明确失败；CANCELLED：用户取消）可以从事件日志还原出的
 * 模型可见上下文继续：同一个 Turn（taskUuid）下开一个新的 Run（kind = RESUME、首事件 RUN_RESUMED）。
 * 结果未知的工具调用默认不重放——续跑守卫在 Tracer 里拦下它们（模型收到"结果未知、这次没有执行"的拒绝结果，
 * 可证明只读的工具除外）；显式授权（allowRetryUnknown）后才允许重试。
 *
 * @author Lumina Team
 * @since 3.15.0
 */
public interface AgentTaskResumeService {

    /** 预检：任务能不能续跑、从哪次 Run 续、有没有结果未知的工具调用（只读） */
    TaskResumePreviewVO preview(String taskUuid);

    /**
     * 受理续跑：任务回到 QUEUED 并派发执行（执行线程取走续跑指令后清空，只消费一次）
     *
     * @throws io.lumina.common.exception.BusinessException 状态不允许 / 日志不完整 / 状态已变化
     */
    AgentTaskDO resume(String taskUuid, TaskResumeRequestDTO dto);
}
