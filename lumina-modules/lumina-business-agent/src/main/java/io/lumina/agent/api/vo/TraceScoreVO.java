package io.lumina.agent.api.vo;

import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 轨迹抽样评分 VO（D3）
 *
 * @author Lumina Team
 * @since 3.15.0
 */
@Data
public class TraceScoreVO {

    private Long id;
    private String traceUuid;
    private Long agentId;
    private String agentName;
    private String inputText;
    private String outputText;
    /** 0..1 */
    private BigDecimal score;
    private Boolean passed;
    private String reason;
    private String judgeModel;
    private LocalDateTime createTime;
}
