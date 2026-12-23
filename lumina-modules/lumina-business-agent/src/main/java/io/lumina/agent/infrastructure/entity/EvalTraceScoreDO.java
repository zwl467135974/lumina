package io.lumina.agent.infrastructure.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 轨迹抽样评分 DO（D3）：一条生产轨迹的 LLM 评审结果
 *
 * @author Lumina Team
 * @since 3.15.0
 */
@Data
@TableName("lumina_eval_trace_score")
public class EvalTraceScoreDO {

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long tenantId;
    private String traceUuid;
    private Long agentId;
    private String agentName;
    private String inputText;
    private String outputText;
    private BigDecimal score;
    private Integer passed;
    private String reason;
    private String judgeModel;
    private Long createBy;
    private LocalDateTime createTime;
}
