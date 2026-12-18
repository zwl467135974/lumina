package io.lumina.agent.service;

import io.lumina.agent.domain.model.ToolApprovalRecord;
import io.lumina.framework.cache.RedisCacheManager;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.lang.Nullable;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 工具审批登记表（v3.15.0，替代进程内的 ApprovalPendingRegistry）
 *
 * <p>两层：
 * <ul>
 *   <li><b>Redis 记录</b>（{@code lumina:tool:approval:{approvalId}}）：待审批记录的权威状态，
 *       多实例都读得到。决定权另用 {@code lumina:tool:approval:decision:{approvalId}} 做
 *       SET NX 抢占——两个人同时点，只有一人生效</li>
 *   <li><b>本实例等待方</b>：按 approvalId 持有 future，本实例上的决定立即唤醒；
 *       其他实例上的决定由等待方轮询 Redis 得知（{@code RedisCacheManager} 没有发布订阅能力）</li>
 * </ul>
 *
 * <p>fail-closed：Redis 读写异常时登记返回 false、读取返回 null、抢占返回 false，
 * 调用方一律按未获批准处理，绝不因登记表故障放行调用。
 *
 * @author Lumina Team
 * @since 3.15.0
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class ToolApprovalRegistry {

    /** 审批记录键前缀 */
    static final String RECORD_KEY_PREFIX = "lumina:tool:approval:";

    /** 决定权标记键前缀 */
    static final String DECISION_KEY_PREFIX = "lumina:tool:approval:decision:";

    /** 截止时间之后记录与决定权标记的保留时长（供界面回看、日志追查） */
    static final Duration RETENTION = Duration.ofSeconds(60);

    private final RedisCacheManager redisCacheManager;

    /** 本实例的等待方：approvalId → 审批结果（true=批准） */
    private final Map<String, CompletableFuture<Boolean>> waiters = new ConcurrentHashMap<>();

    /**
     * 新建一条待审批记录的存活时间
     *
     * @param approvalTimeoutSeconds 审批等待超时（秒）
     * @return 超时时长加保留时长
     */
    public static Duration ttlFor(long approvalTimeoutSeconds) {
        return Duration.ofSeconds(approvalTimeoutSeconds).plus(RETENTION);
    }

    /**
     * 距截止时间为止记录的存活时间（已过截止时间则只保留 {@link #RETENTION}）
     *
     * @param expiresAt 截止时间（epoch 毫秒）
     * @param now       当前时间（epoch 毫秒）
     */
    public static Duration ttlUntil(long expiresAt, long now) {
        return Duration.ofMillis(Math.max(0, expiresAt - now)).plus(RETENTION);
    }

    /**
     * 登记一条待审批记录
     *
     * @return false=登记失败（fail-closed）
     */
    public boolean create(ToolApprovalRecord record, Duration ttl) {
        try {
            redisCacheManager.set(recordKey(record.getApprovalId()), record, ttl);
            return true;
        } catch (Exception e) {
            log.warn("审批记录登记失败（fail-closed）: approvalId={}, error={}",
                    record.getApprovalId(), e.getMessage());
            return false;
        }
    }

    /**
     * 读取审批记录
     *
     * @return 记录；不存在或读取异常返回 null（按不存在处理）
     */
    @Nullable
    public ToolApprovalRecord find(String approvalId) {
        try {
            return redisCacheManager.get(recordKey(approvalId));
        } catch (Exception e) {
            log.warn("审批记录读取失败（按不存在处理）: approvalId={}, error={}", approvalId, e.getMessage());
            return null;
        }
    }

    /**
     * 登记本实例的等待方
     *
     * @return 审批结果 future（true=allow-once，false=拒绝），完成或丢弃后自动清理
     */
    public CompletableFuture<Boolean> await(String approvalId) {
        CompletableFuture<Boolean> future = new CompletableFuture<>();
        future.whenComplete((result, error) -> waiters.remove(approvalId));
        waiters.put(approvalId, future);
        log.debug("审批等待方登记: approvalId={}, 当前等待={}", approvalId, waiters.size());
        return future;
    }

    /**
     * 抢占决定权（SET NX，原子）
     *
     * @return true=抢占成功，本次决定生效；false=已被决定或抢占失败
     */
    public boolean claim(String approvalId, Duration ttl) {
        try {
            return redisCacheManager.setIfAbsent(decisionKey(approvalId), Boolean.TRUE, ttl);
        } catch (Exception e) {
            log.warn("审批决定权抢占失败（按已被决定处理）: approvalId={}, error={}", approvalId, e.getMessage());
            return false;
        }
    }

    /**
     * 写入记录的终态
     *
     * @return false=写入失败
     */
    public boolean update(ToolApprovalRecord record, Duration ttl) {
        try {
            redisCacheManager.set(recordKey(record.getApprovalId()), record, ttl);
            return true;
        } catch (Exception e) {
            log.warn("审批记录写入失败: approvalId={}, status={}, error={}",
                    record.getApprovalId(), record.getStatus(), e.getMessage());
            return false;
        }
    }

    /**
     * 唤醒本实例的等待方
     *
     * @return true=唤醒成功；false=本实例没有在等这条记录
     */
    public boolean wake(String approvalId, boolean approved) {
        CompletableFuture<Boolean> future = waiters.remove(approvalId);
        return future != null && future.complete(approved);
    }

    /**
     * 丢弃本实例的等待方（等待方自己超时、被中断或登记失败时调用，避免残留）
     */
    public void discard(String approvalId) {
        waiters.remove(approvalId);
    }

    private static String recordKey(String approvalId) {
        return RECORD_KEY_PREFIX + approvalId;
    }

    private static String decisionKey(String approvalId) {
        return DECISION_KEY_PREFIX + approvalId;
    }
}
