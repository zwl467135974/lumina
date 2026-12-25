package io.lumina.agent.api.controller;

import io.lumina.agent.api.vo.CostAttributionVO;
import io.lumina.agent.api.vo.CostSpanVO;
import io.lumina.agent.api.vo.CostSummaryVO;
import io.lumina.agent.api.vo.CostTrendPointVO;
import io.lumina.agent.service.CostLedgerService;
import io.lumina.agent.service.CostService;
import io.lumina.common.annotation.RequirePermission;
import io.lumina.common.core.R;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * 成本管理 Controller
 *
 * <p>汇总、趋势、归因、单次执行的明细都读成本账本——口径与预算一致。
 *
 * @author Lumina Team
 * @since 2.0.0
 */
@Slf4j
@Tag(name = "成本管理", description = "租户消费汇总、每日趋势与 span 级成本归因")
@RestController
@Validated
@RequirePermission("cost:view")
@RequestMapping("/api/v1/cost")
@RequiredArgsConstructor
public class CostController {

    private final CostService costService;
    private final CostLedgerService costLedgerService;

    /**
     * 查询租户消费汇总
     *
     * @param days 最近 N 天（今天在内）；不传表示全部
     */
    @Operation(summary = "查询租户消费汇总")
    @GetMapping("/summary")
    public R<CostSummaryVO> getCostSummary(
            @RequestParam(value = "days", required = false)
            @Min(value = 1, message = "天数必须大于0") @Max(value = 365, message = "天数不能超过365") Integer days) {
        return R.success(costService.getTenantCostSummary(days));
    }

    /**
     * 查询租户每日消费趋势
     *
     * @param days 查询天数（默认 30 天，最大 365 天）
     */
    @Operation(summary = "查询租户每日消费趋势")
    @GetMapping("/trend")
    public R<List<CostTrendPointVO>> getCostTrend(
            @RequestParam(value = "days", defaultValue = "30")
            @Min(value = 1, message = "天数必须大于0") @Max(value = 365, message = "天数不能超过365") int days) {
        return R.success(costService.getCostTrend(days));
    }

    /**
     * 成本归因：每个 Agent、每次会话、每个工具与子 Agent 各花了多少
     *
     * @param days  最近 N 天（今天在内，默认 30）
     * @param limit 每个维度取前 N（默认 10，最大 100）
     */
    @Operation(summary = "成本归因（按 Agent / 会话 / 子 Agent / 工具 / 模型）")
    @GetMapping("/attribution")
    public R<CostAttributionVO> getAttribution(
            @RequestParam(value = "days", defaultValue = "30")
            @Min(value = 1, message = "天数必须大于0") @Max(value = 365, message = "天数不能超过365") int days,
            @RequestParam(value = "limit", defaultValue = "10")
            @Min(value = 1, message = "条数必须大于0") @Max(value = 100, message = "条数不能超过100") int limit) {
        return R.success(costLedgerService.getAttribution(days, limit));
    }

    /**
     * 某次执行的账本明细（推理链页的步骤成本）
     *
     * <p>有成本权限或推理链权限即可看：推理链详情页要展示每一步的费用。
     */
    @Operation(summary = "某次执行的成本明细")
    @GetMapping("/spans")
    @RequirePermission({"cost:view", "agent:trace"})
    public R<List<CostSpanVO>> listSpans(
            @RequestParam("traceUuid") @NotBlank(message = "traceUuid 不能为空")
            @Size(max = 64, message = "traceUuid 不能超过64个字符") String traceUuid) {
        return R.success(costLedgerService.listSpans(traceUuid));
    }
}
