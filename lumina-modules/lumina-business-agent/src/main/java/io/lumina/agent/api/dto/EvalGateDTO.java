package io.lumina.agent.api.dto;

import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import lombok.Data;

/**
 * 新建 / 修改评测门禁的请求（D3）
 *
 * @author Lumina Team
 * @since 3.15.0
 */
@Data
public class EvalGateDTO {

    @NotBlank(message = "门禁名称不能为空")
    @Size(max = 100, message = "门禁名称不能超过 100 个字符")
    private String name;

    @NotNull(message = "数据集不能为空")
    private Long datasetId;

    @NotNull(message = "被测 Agent 不能为空")
    private Long agentId;

    /** 打分方式：EXACT_MATCH / CONTAINS / SEMANTIC_SIMILARITY / LLM_JUDGE */
    @NotBlank(message = "打分方式不能为空")
    private String scoringMethod;

    /** 单用例通过分数线（0..1） */
    @DecimalMin(value = "0.0", message = "通过分数线不能小于 0")
    @DecimalMax(value = "1.0", message = "通过分数线不能大于 1")
    private Double threshold;

    /** 门禁要求的最低通过率（0..1） */
    @NotNull(message = "最低通过率不能为空")
    @DecimalMin(value = "0.0", message = "最低通过率不能小于 0")
    @DecimalMax(value = "1.0", message = "最低通过率不能大于 1")
    private Double minPassRate;

    /** 对比基线 run（空 = 用数据集当前标记的基线） */
    private Long baselineRunId;

    /** 允许的回归用例数上限（默认 0） */
    @Min(value = 0, message = "允许的回归用例数不能为负")
    private Integer maxRegressed;

    private Boolean enabled;

    @Size(max = 500, message = "说明不能超过 500 个字符")
    private String description;
}
