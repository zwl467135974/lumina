package io.lumina.base.audit;

import io.lumina.base.infrastructure.entity.AuditLogDO;
import io.lumina.base.infrastructure.mapper.AuditLogMapper;
import io.lumina.framework.audit.event.AuditEvent;
import lombok.extern.slf4j.Slf4j;

import java.util.function.BiFunction;

/**
 * 审计日志持久化辅助类
 *
 * <p>提取 AuditEvent → AuditLogDO 的转换逻辑，供 {@link AuditLogEventListener}（降级路径）
 * 和 {@link AuditLogConsumer}（MQ 路径）共用。
 *
 * @author Lumina Team
 * @since 3.3.1
 */
@Slf4j
public final class AuditLogPersistenceHelper {

    private AuditLogPersistenceHelper() {}

    /**
     * 将 AuditEvent 转换为 AuditLogDO 并持久化
     */
    public static void persist(AuditEvent event, AuditLogMapper auditLogMapper) {
        persist(event, auditLogMapper, null);
    }

    /**
     * 将 AuditEvent 转换为 AuditLogDO 并持久化
     *
     * @param usernameResolver 操作人姓名补齐：(userId, tenantId) → 用户名。事件没带用户名但带了 user_id 时调用
     *                         （运行时事件由引擎在工作线程上发布，拿不到请求线程的用户名）；可为 null
     */
    public static void persist(AuditEvent event, AuditLogMapper auditLogMapper,
                               BiFunction<Long, Long, String> usernameResolver) {
        try {
            AuditLogDO auditLog = new AuditLogDO();
            auditLog.setTenantId(event.getTenantId());
            auditLog.setUserId(event.getUserId());
            auditLog.setAgentId(event.getAgentId());
            auditLog.setUsername(event.getUsername() != null ? event.getUsername()
                    : resolveUsername(usernameResolver, event.getUserId(), event.getTenantId()));
            auditLog.setModule(event.getModule());
            auditLog.setAction(event.getAction());
            auditLog.setTargetType(event.getTargetType());
            auditLog.setTargetId(event.getTargetId());
            auditLog.setDescription(event.getDescription());
            auditLog.setRequestMethod(event.getRequestMethod());
            auditLog.setRequestUrl(event.getRequestUrl());
            auditLog.setRequestIp(event.getRequestIp());
            auditLog.setStatus(event.isSuccess() ? 1 : 0);
            auditLog.setErrorMsg(event.getErrorMsg());
            auditLog.setDurationMs(event.getDurationMs());
            auditLog.setTraceUuid(event.getTraceUuid());
            auditLog.setConversationUuid(event.getConversationUuid());

            auditLogMapper.insert(auditLog);
        } catch (Exception e) {
            log.warn("审计日志写入失败: module={}, action={}", event.getModule(), event.getAction(), e);
        }
    }

    /** 姓名补齐失败不影响审计落库 */
    private static String resolveUsername(BiFunction<Long, Long, String> resolver, Long userId, Long tenantId) {
        if (resolver == null || userId == null) {
            return null;
        }
        try {
            return resolver.apply(userId, tenantId);
        } catch (Exception e) {
            log.warn("审计操作人姓名补齐失败: userId={}, error={}", userId, e.getMessage());
            return null;
        }
    }
}
