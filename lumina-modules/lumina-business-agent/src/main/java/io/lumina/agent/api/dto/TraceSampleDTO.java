package io.lumina.agent.api.dto;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import lombok.Data;

/**
 * 轨迹抽样评分请求（D3）
 *
 * @author Lumina Team
 * @since 3.15.0
 */
@Data
public class TraceSampleDTO {

    /** 只看某个 Agent（空 = 全部） */
    private Long agentId;

    /** 这次最多评几条（默认 5，1..50） */
    @Min(value = 1, message = "抽样条数至少 1")
    @Max(value = 50, message = "一次最多抽 50 条")
    private Integer limit;

    /** 只评失败的执行（默认 false：成功与失败都评） */
    private Boolean onlyFailed;
}
