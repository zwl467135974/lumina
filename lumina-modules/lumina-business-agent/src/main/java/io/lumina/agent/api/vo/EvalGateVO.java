package io.lumina.agent.api.vo;

import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 评测门禁 VO（D3）
 *
 * @author Lumina Team
 * @since 3.15.0
 */
@Data
public class EvalGateVO {

    private Long id;
    private String name;
    private Long datasetId;
    private String datasetName;
    private Long agentId;
    private String scoringMethod;
    private BigDecimal threshold;
    private BigDecimal minPassRate;
    private Long baselineRunId;
    private Integer maxRegressed;
    private Boolean enabled;
    private String description;
    private LocalDateTime createTime;
    private LocalDateTime updateTime;
}
