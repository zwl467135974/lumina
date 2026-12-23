package io.lumina.agent.schedule;

import io.lumina.agent.service.SessionJournalService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * 会话事件日志清理定时任务
 *
 * <p>每天凌晨 3:20 分批删除超过保留期的事件与 Run 行（默认保留 90 天）。删除是幂等的分批 DELETE，
 * 多实例同时触发只会各自删到不同的行。
 *
 * <p>配置项：
 * <ul>
 *   <li>{@code lumina.agent.journal.cleanup.enabled} — 是否启用（默认 true）</li>
 *   <li>{@code lumina.agent.journal.retention-days} — 保留天数（默认 90；≤ 0 表示永久保留）</li>
 *   <li>{@code lumina.agent.journal.cleanup.cron} — 执行时间（默认每天 3:20 AM）</li>
 * </ul>
 *
 * @author Lumina Team
 * @since 3.15.0
 */
@Slf4j
@Component
@RequiredArgsConstructor
@ConditionalOnProperty(prefix = "lumina.agent.journal.cleanup", name = "enabled", havingValue = "true", matchIfMissing = true)
public class SessionEventCleanupJob {

    private final SessionJournalService sessionJournalService;

    @Value("${lumina.agent.journal.retention-days:90}")
    private int retentionDays;

    /**
     * 定时清理过期事件
     */
    @Scheduled(cron = "${lumina.agent.journal.cleanup.cron:0 20 3 * * ?}")
    public void cleanup() {
        if (retentionDays <= 0) {
            log.info("会话事件日志保留期设为 {}，跳过清理", retentionDays);
            return;
        }
        try {
            int deleted = sessionJournalService.cleanupExpired(retentionDays);
            if (deleted > 0) {
                log.info("会话事件日志定时清理完成: 删除 {} 行过期记录（保留 {} 天）", deleted, retentionDays);
            }
        } catch (Throwable t) {
            log.error("会话事件日志定时清理异常", t);
        }
    }
}
