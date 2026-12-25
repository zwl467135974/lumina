package io.lumina.agent.api.vo;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.io.Serializable;
import java.math.BigDecimal;
import java.time.LocalDate;

/**
 * 每日消费趋势的一个点
 *
 * @author Lumina Team
 * @since 2.0.0
 */
@Data
@NoArgsConstructor
@AllArgsConstructor
public class CostTrendPointVO implements Serializable {

    private static final long serialVersionUID = 1L;

    private LocalDate date;

    /** 模型调用次数 */
    private Long modelCalls;

    private Long promptTokens;

    private Long completionTokens;

    private Long totalTokens;

    /** 当天模型调用费用（元） */
    private BigDecimal cost;
}
