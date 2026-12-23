package io.lumina.agent.api.vo;

import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;

/**
 * 评测门禁结论 VO（D3）：每次检查一行，PASS / FAIL + 通过率 / 平均分 / 回归用例数 / 原因
 *
 * @author Lumina Team
 * @since 3.15.0
 */
@Data
public class EvalGateVerdictVO {

    private Long id;
    private Long gateId;
    private String gateName;
    private Long datasetId;
    private Long runId;
    private Long baselineRunId;
    /** PASS / FAIL */
    private String verdict;
    private BigDecimal passRate;
    private BigDecimal avgScore;
    private Integer totalCases;
    private Integer passedCases;
    private Integer regressedCases;
    private List<String> reasons;
    private String triggerSource;
    private LocalDateTime createTime;
}
