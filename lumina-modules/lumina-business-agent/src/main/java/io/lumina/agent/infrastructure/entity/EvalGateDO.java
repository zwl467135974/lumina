package io.lumina.agent.infrastructure.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableLogic;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 评测门禁规则 DO（D3）
 *
 * @author Lumina Team
 * @since 3.15.0
 */
@Data
@TableName("lumina_eval_gate")
public class EvalGateDO {

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long tenantId;
    private String name;
    private Long datasetId;
    private Long agentId;
    /** 打分方式（与评测 run 的 scoring_method 同一套） */
    private String scoringMethod;
    /** 单用例通过分数线 */
    private BigDecimal thresholdValue;
    /** 门禁要求的最低通过率（0..1） */
    private BigDecimal minPassRate;
    /** 对比基线 run（空 = 用数据集当前基线） */
    private Long baselineRunId;
    /** 允许的回归用例数上限 */
    private Integer maxRegressed;
    private Integer enabled;
    private String description;
    private Long createBy;
    private LocalDateTime createTime;
    private LocalDateTime updateTime;

    @TableLogic
    @TableField(value = "is_deleted")
    private Integer isDeleted;
}
