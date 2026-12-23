package io.lumina.framework.context;

import io.micrometer.context.ContextRegistry;
import jakarta.annotation.PostConstruct;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import reactor.core.publisher.Hooks;

/**
 * 上下文传播自动配置
 *
 * <p>启用 Reactor 全局自动上下文传播（{@link Hooks#enableAutomaticContextPropagation()}），
 * 并注册 {@link LoginContextThreadLocalAccessor}，使 {@link io.lumina.common.core.LoginContext}
 * 在 Reactor 异步线程切换时自动透传。
 *
 * <p>仅在 Reactor 存在的服务（如 agent-service）生效；不含 Reactor 的服务（如 base-service）
 * 不会加载此配置，保持原有同步行为。
 *
 * @author Lumina Team
 * @since 1.0.0
 */
@Slf4j
@AutoConfiguration
@ConditionalOnClass({ContextRegistry.class, Hooks.class})
public class ContextPropagationAutoConfiguration {

    @PostConstruct
    public void init() {
        ContextRegistry registry = ContextRegistry.getInstance();
        registry.registerThreadLocalAccessor(new LoginContextThreadLocalAccessor());
        registry.registerThreadLocalAccessor(new ConversationIdThreadLocalAccessor());
        // 会话模式（PLAN/BUILD/YOLO）必须随上下文传播：工具调用线程上读到 null 会被当成非交互入口，
        // 跳过"非只读操作需人工确认"的默认规则
        registry.registerThreadLocalAccessor(new SessionModeThreadLocalAccessor());
        // Agent 身份归因：工具调用/审计在异步线程上也要能读到当前 Agent ID
        registry.registerThreadLocalAccessor(new AgentIdThreadLocalAccessor());
        // 执行 Trace UUID：工具调用可能发生在别的线程上，审批记录 / 工具用量 / 运行时审计要能关联到这次执行
        registry.registerThreadLocalAccessor(new TraceUuidThreadLocalAccessor());
        Hooks.enableAutomaticContextPropagation();
        log.info("已启用 Reactor 自动上下文传播并注册 LoginContextThreadLocalAccessor, "
                + "ConversationIdThreadLocalAccessor, SessionModeThreadLocalAccessor, AgentIdThreadLocalAccessor, "
                + "TraceUuidThreadLocalAccessor");
    }
}
