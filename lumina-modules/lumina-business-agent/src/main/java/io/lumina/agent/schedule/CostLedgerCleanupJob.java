package io.lumina.agent.schedule;

import io.lumina.agent.service.CostLedgerService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * 成本账本清理定时任务
 *
 * <p>账本一行是一次模型调用或工具调用，只增不改。保留期要盖住最长的预算周期（月）与趋势图的最长区间
 * （90 天），所以默认 180 天——比推理链（30 天）长得多：预算与对账要往回看，推理链只是排障。
 *
 * <p>配置项：
 * <ul>
 *   <li>{@code lumina.agent.cost.cleanup.enabled} — 是否启用（默认 true）</li>
 *   <li>{@code lumina.agent.cost.retention-days} — 保留天数（默认 180；小于等于 0 不清理）</li>
 *   <li>{@code lumina.agent.cost.cleanup.cron} — 执行时间（默认每天 3:40 AM）</li>
 * </ul>
 *
 * @author Lumina Team
 * @since 3.15.0
 */
@Slf4j
@Component
@RequiredArgsConstructor
@ConditionalOnProperty(prefix = "lumina.agent.cost.cleanup", name = "enabled", havingValue = "true", matchIfMissing = true)
public class CostLedgerCleanupJob {

    private final CostLedgerService costLedgerService;

    @Value("${lumina.agent.cost.retention-days:180}")
    private int retentionDays;

    /**
     * 定时清理过期的账本明细
     */
    @Scheduled(cron = "${lumina.agent.cost.cleanup.cron:0 40 3 * * ?}")
    public void cleanup() {
        if (retentionDays <= 0) {
            return;
        }
        try {
            int deleted = costLedgerService.cleanupExpired(retentionDays);
            if (deleted > 0) {
                log.info("成本账本定时清理完成: 删除 {} 条过期记录（保留 {} 天）", deleted, retentionDays);
            }
        } catch (Throwable t) {
            log.error("成本账本定时清理异常", t);
        }
    }
}
