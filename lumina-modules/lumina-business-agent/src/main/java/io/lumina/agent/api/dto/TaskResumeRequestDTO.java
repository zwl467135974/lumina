package io.lumina.agent.api.dto;

import lombok.Data;

/**
 * 续跑异步任务的请求（C5）
 *
 * @author Lumina Team
 * @since 3.15.0
 */
@Data
public class TaskResumeRequestDTO {

    /**
     * 是否显式授权重试"结果未知"的工具调用（默认 false：上一次执行里写了调用意图、没有结果的工具调用默认不重放，
     * 可证明只读的工具除外）。授权后可能重复产生副作用，需要调用方明确知道这一点
     */
    private Boolean allowRetryUnknown;
}
