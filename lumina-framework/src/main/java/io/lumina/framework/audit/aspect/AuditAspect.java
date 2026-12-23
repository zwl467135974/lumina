package io.lumina.framework.audit.aspect;

import io.lumina.common.core.BaseContext;
import io.lumina.framework.audit.annotation.Audit;
import io.lumina.framework.audit.event.AuditEvent;
import io.lumina.framework.config.RocketMQConfig;
import jakarta.servlet.http.HttpServletRequest;
import lombok.extern.slf4j.Slf4j;
import org.aspectj.lang.ProceedingJoinPoint;
import org.aspectj.lang.annotation.Around;
import org.aspectj.lang.annotation.Aspect;
import org.aspectj.lang.reflect.MethodSignature;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Component;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

import java.lang.reflect.Method;
import java.lang.reflect.Parameter;

/**
 * 审计日志切面
 *
 * <p>拦截标注 {@link Audit} 的方法，记录执行结果并发布 {@link AuditEvent}。
 *
 * <p>发布策略（自动降级）：
 * <ol>
 *   <li>RocketMQ 可用时 → 发送到 {@link RocketMQConfig#TOPIC_AUDIT_LOG}，由 AuditLogConsumer 异步消费持久化</li>
 *   <li>RocketMQ 不可用时 → 降级为 Spring ApplicationEvent，由 AuditLogEventListener @Async 持久化</li>
 * </ol>
 *
 * @author Lumina Team
 * @since 1.1.0
 */
@Slf4j
@Aspect
@Component
public class AuditAspect {

    private final ApplicationEventPublisher eventPublisher;

    @Autowired(required = false)
    private org.apache.rocketmq.spring.core.RocketMQTemplate rocketMQTemplate;

    public AuditAspect(ApplicationEventPublisher eventPublisher) {
        this.eventPublisher = eventPublisher;
    }

    @Around("@annotation(audit)")
    public Object around(ProceedingJoinPoint pjp, Audit audit) throws Throwable {
        long start = System.currentTimeMillis();
        boolean success = true;
        String errorMsg = null;
        Object result = null;
        try {
            result = pjp.proceed();
            return result;
        } catch (Throwable e) {
            success = false;
            errorMsg = e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName();
            throw e;
        } finally {
            long duration = System.currentTimeMillis() - start;
            try {
                publishAuditEvent(pjp, audit, result, success, errorMsg, duration);
            } catch (Exception e) {
                log.warn("发布审计事件失败", e);
            }
        }
    }

    /**
     * 构建并发布审计事件
     */
    private void publishAuditEvent(ProceedingJoinPoint pjp, Audit audit, Object result,
                                   boolean success, String errorMsg, long duration) {
        MethodSignature signature = (MethodSignature) pjp.getSignature();
        Method method = signature.getMethod();

        // 提取目标信息（方法名作为 targetType，参数或返回值的 ID 作为 targetId）
        String targetType = method.getDeclaringClass().getSimpleName();
        String targetId = extractTargetId(method, pjp.getArgs(), result, audit);

        HttpServletRequest request = getCurrentRequest();

        AuditEvent event = AuditEvent.builder()
                .module(audit.module())
                .action(audit.action())
                .description(audit.description())
                .targetType(targetType)
                .targetId(targetId)
                .success(success)
                .errorMsg(errorMsg)
                .durationMs(duration)
                .tenantId(BaseContext.getTenantId())
                .userId(BaseContext.getUserId())
                .username(BaseContext.getUsername())
                .agentId(BaseContext.getAgentId())
                .requestMethod(request != null ? request.getMethod() : null)
                .requestUrl(request != null ? request.getRequestURI() : null)
                .requestIp(request != null ? getClientIp(request) : null)
                .conversationUuid(extractConversationId(method, pjp.getArgs()))
                .build();

        // 优先走 MQ（跨实例消费、削峰），降级走 Spring ApplicationEvent（@Async 本地异步）
        if (rocketMQTemplate != null) {
            try {
                rocketMQTemplate.convertAndSend(RocketMQConfig.TOPIC_AUDIT_LOG, event);
                return;
            } catch (Exception e) {
                log.warn("审计事件发送 MQ 失败，降级为本地事件: {}", e.getMessage());
            }
        }
        eventPublisher.publishEvent(event);
    }

    /**
     * 从方法参数或返回值中提取目标 ID（启发式：id/agentId/uuid 参数或返回值字段）
     */
    private String extractTargetId(Method method, Object[] args, Object result, Audit audit) {
        Parameter[] params = method.getParameters();
        String param = audit.targetIdParam();
        if (param != null && !param.isEmpty()) {
            for (int i = 0; i < params.length && i < args.length; i++) {
                if (param.equals(params[i].getName()) && args[i] != null) {
                    return String.valueOf(args[i]);
                }
            }
        }
        for (int i = 0; i < params.length && i < args.length; i++) {
            String name = params[i].getName().toLowerCase();
            if (name.contains("id") && args[i] != null) {
                return String.valueOf(args[i]);
            }
            if (name.contains("uuid") && args[i] != null) {
                return String.valueOf(args[i]);
            }
        }
        // 尝试从返回值提取 id 字段（反射）
        if (result != null) {
            try {
                java.lang.reflect.Field idField = findField(result.getClass(), "id");
                if (idField == null) {
                    idField = findField(result.getClass(), "agentId");
                }
                if (idField != null) {
                    idField.setAccessible(true);
                    Object idVal = idField.get(result);
                    if (idVal != null) {
                        return String.valueOf(idVal);
                    }
                }
            } catch (Exception ignored) {
                // 忽略反射异常
            }
        }
        return null;
    }

    /**
     * 从方法参数里取会话 ID（约定参数名 {@code conversationId}），取不到回退 BaseContext
     *
     * <p>执行类端点在方法返回时才发布审计（流式端点此时流还没开始跑），会话 ID 只能从入参拿；
     * 运行时事件（模型路由、检索、审批）由发布方自己带上 traceUuid / conversationUuid。
     */
    private String extractConversationId(Method method, Object[] args) {
        Parameter[] params = method.getParameters();
        for (int i = 0; i < params.length && i < args.length; i++) {
            if ("conversationId".equals(params[i].getName()) && args[i] != null) {
                return String.valueOf(args[i]);
            }
        }
        return BaseContext.getConversationId();
    }

    private java.lang.reflect.Field findField(Class<?> clazz, String name) {
        Class<?> current = clazz;
        while (current != null && current != Object.class) {
            try {
                return current.getDeclaredField(name);
            } catch (NoSuchFieldException e) {
                current = current.getSuperclass();
            }
        }
        return null;
    }

    /**
     * 获取当前 HTTP 请求（Web MVC 场景）
     */
    private HttpServletRequest getCurrentRequest() {
        ServletRequestAttributes attrs =
                (ServletRequestAttributes) RequestContextHolder.getRequestAttributes();
        return attrs != null ? attrs.getRequest() : null;
    }

    /**
     * 获取客户端 IP
     */
    private String getClientIp(HttpServletRequest request) {
        String ip = request.getHeader("X-Forwarded-For");
        if (ip == null || ip.isEmpty() || "unknown".equalsIgnoreCase(ip)) {
            ip = request.getHeader("X-Real-IP");
        }
        if (ip == null || ip.isEmpty() || "unknown".equalsIgnoreCase(ip)) {
            ip = request.getRemoteAddr();
        }
        // 多级代理取第一个
        if (ip != null && ip.contains(",")) {
            ip = ip.split(",")[0].trim();
        }
        return ip;
    }
}
