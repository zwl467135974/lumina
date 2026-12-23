package io.lumina.agent.infrastructure.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 评测门禁结论 DO（D3）：每次检查一行
 *
 * @author Lumina Team
 * @since 3.15.0
 */
@Data
@TableName("lumina_eval_gate_verdict")
public class EvalGateVerdictDO {

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long tenantId;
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
    /** 判定原因（每行一条） */
    private String reasons;
    /** MANUAL / CI / API */
    private String triggerSource;
    private Long createBy;
    private LocalDateTime createTime;
}
