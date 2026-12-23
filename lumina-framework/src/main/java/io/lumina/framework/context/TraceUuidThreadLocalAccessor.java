package io.lumina.framework.context;

import io.lumina.common.core.BaseContext;
import io.micrometer.context.ThreadLocalAccessor;

/**
 * 执行 Trace UUID 的 ThreadLocalAccessor
 *
 * <p>把 {@link BaseContext} 的 traceUuid ThreadLocal 接入 Micrometer Context Propagation：
 * 工具调用可能发生在 Reactor 切换后的线程上，审批记录、工具用量、运行时审计事件
 * 要在那里读到当前执行的 Trace UUID，才能关联到这次执行。
 *
 * @author Lumina Team
 * @since 3.15.0
 */
public class TraceUuidThreadLocalAccessor implements ThreadLocalAccessor<String> {

    public static final String KEY = "lumina.trace-uuid";

    @Override
    public String getValue() {
        return BaseContext.getTraceUuid();
    }

    @Override
    public void setValue(String value) {
        BaseContext.setTraceUuid(value);
    }

    @Override
    public void setValue() {
        BaseContext.clearTraceUuid();
    }

    @Override
    public String key() {
        return KEY;
    }
}
