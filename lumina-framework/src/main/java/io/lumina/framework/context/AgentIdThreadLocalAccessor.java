package io.lumina.framework.context;

import io.lumina.common.core.BaseContext;
import io.micrometer.context.ThreadLocalAccessor;

/**
 * Agent 身份归因（BaseContext.getAgentId()）的 ThreadLocalAccessor
 *
 * <p>审计归因与 Agent 身份需要随 Reactor 异步线程切换传播：否则在引擎线程上写审计/执行工具时
 * 读不到发起调用的 Agent ID，按 Agent 归因会丢失。
 *
 * @author Lumina Team
 * @since 3.15.0
 */
public class AgentIdThreadLocalAccessor implements ThreadLocalAccessor<Long> {

    /** 上下文注册键 */
    public static final String KEY = "lumina.agent-id";

    @Override
    public Long getValue() {
        return BaseContext.getAgentId();
    }

    @Override
    public void setValue(Long value) {
        BaseContext.setAgentId(value);
    }

    @Override
    public void setValue() {
        BaseContext.clearAgentId();
    }

    @Override
    public String key() {
        return KEY;
    }
}
