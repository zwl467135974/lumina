package io.lumina.agent.tracing;

import io.agentscope.core.tracing.TracerRegistry;
import jakarta.annotation.PostConstruct;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * Trace 全局注册配置
 *
 * <p>启动时将 {@link LuminaTraceTracer} 注册到 AgentScope 的 {@link TracerRegistry}，
 * 之后所有 ReActAgent 的 Agent/Model/Tool 调用自动被拦截采集。
 *
 * <p>可通过配置 {@code lumina.agent.trace.enabled=false} 关闭。
 *
 * <p>会话事件日志（v3.15）挂在同一批 Tracer 边界上：事件日志启用时即使关了推理链采集，Tracer 也要注册。
 *
 * @author Lumina Team
 * @since 3.7.0
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class TraceConfig {

    private final TraceCollector traceCollector;

    /** 模型工厂：Tracer 按模型实例查出协议类型，记在步骤上供计价（没有这个 Bean 时不记） */
    private final org.springframework.beans.factory.ObjectProvider<io.lumina.agent.model.ChatModelFactory> chatModelFactory;

    @Value("${lumina.agent.trace.enabled:true}")
    private boolean traceEnabled;

    @PostConstruct
    public void init() {
        boolean journalEnabled = traceCollector.isJournalEnabled();
        if (traceEnabled || journalEnabled) {
            io.lumina.agent.model.ChatModelFactory factory = chatModelFactory.getIfAvailable();
            LuminaTraceTracer tracer = factory != null
                    ? new LuminaTraceTracer(traceCollector, model -> factory.providerOf(model).orElse(null))
                    : new LuminaTraceTracer(traceCollector);
            TracerRegistry.register(tracer);
            TracerRegistry.enableTracingHook();
            log.info("推理链 Tracer 已注册 + Hook 已启用（lumina.agent.trace.enabled={}，会话事件日志={}）",
                    traceEnabled, journalEnabled ? "启用" : "未启用");
        } else {
            log.info("推理链 Tracer 已禁用（lumina.agent.trace.enabled=false，会话事件日志未启用）");
        }
    }
}
