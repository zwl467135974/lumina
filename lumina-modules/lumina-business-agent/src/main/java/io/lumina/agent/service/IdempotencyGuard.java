package io.lumina.agent.service;

import io.lumina.common.core.BaseContext;
import io.lumina.common.core.ErrorCode;
import io.lumina.common.exception.BusinessException;
import io.lumina.framework.cache.RedisCacheManager;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.time.Duration;

/**
 * 执行请求的幂等护栏
 *
 * <p>控制台的执行类请求（同步、流式、多模态、对话、异步提交）一旦发出就会消耗模型调用、写入会话、
 * 触发工具。前端不再自动重发 POST 流，但网络抖动后的手动重试、重复点击、代理重试仍可能让同一个
 * 动作到达两次——客户端为每次发送动作生成一个 {@code Idempotency-Key}，服务端在这里保证
 * 同一个键在窗口内只执行一次。
 *
 * <p>键的维度：操作域 + 租户 + 用户 + 幂等键。不同用户、不同租户、不同操作域互不影响；
 * 复用窗口是 {@link #WINDOW}，窗口内该请求会被拒绝（{@link ErrorCode#DUPLICATE_REQUEST}），
 * 调用方重新生成一个新键（即一次新的发送动作）即可再次执行。
 *
 * <p>判定依赖 Redis 的原子 SET NX（{@link RedisCacheManager#setIfAbsent}）：多实例部署下各节点
 * 共用同一 Redis，判定结果全局一致。
 *
 * @author Lumina Team
 * @since 3.15.0
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class IdempotencyGuard {

    /** 幂等窗口：同一个幂等键在窗口内只允许执行一次 */
    public static final Duration WINDOW = Duration.ofMinutes(30);

    /** 缓存键前缀 */
    static final String KEY_PREFIX = "idempotent:request:";

    /** 幂等键最大长度（客户端生成 UUID 时只有 36 个字符） */
    static final int MAX_KEY_LENGTH = 128;

    private final RedisCacheManager redisCacheManager;

    /**
     * 取得执行权
     *
     * @param scope     操作域（如 {@code agent:execute} / {@code agent:chat} / {@code agent:execute:async}）
     * @param requestId 客户端生成的幂等键（来自 Idempotency-Key 头）；为空时不做保护，兼容不传的调用方
     * @throws BusinessException {@link ErrorCode#DUPLICATE_REQUEST}：该请求在窗口内已经执行过或正在执行
     */
    public void acquireOrThrow(String scope, String requestId) {
        if (!StringUtils.hasText(requestId)) {
            return;
        }
        String key = requestId.trim();
        if (key.length() > MAX_KEY_LENGTH) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "Idempotency-Key 长度不能超过 " + MAX_KEY_LENGTH);
        }
        String cacheKey = cacheKey(scope, key);
        if (!redisCacheManager.setIfAbsent(cacheKey, "1", WINDOW)) {
            log.warn("重复的执行请求被拒绝: scope={}, tenantId={}, userId={}, requestId={}",
                    scope, currentTenantId(), currentUserId(), key);
            throw new BusinessException(ErrorCode.DUPLICATE_REQUEST);
        }
        log.debug("执行请求取得幂等键: scope={}, userId={}, key={}", scope, currentUserId(), cacheKey);
    }

    /**
     * 幂等键的完整缓存键：操作域 + 租户 + 用户 + 幂等键
     */
    static String cacheKey(String scope, String requestId) {
        return KEY_PREFIX + scope + ":" + currentTenantId() + ":" + currentUserId() + ":" + requestId;
    }

    private static long currentTenantId() {
        Long tenantId = BaseContext.getTenantId();
        return tenantId != null ? tenantId : 0L;
    }

    private static long currentUserId() {
        Long userId = BaseContext.getUserId();
        return userId != null ? userId : 0L;
    }
}
