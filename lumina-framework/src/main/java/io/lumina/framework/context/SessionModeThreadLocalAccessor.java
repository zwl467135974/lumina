package io.lumina.framework.context;

import io.micrometer.context.ThreadLocalAccessor;
import io.lumina.common.core.BaseContext;

/**
 * 会话执行模式（PLAN / BUILD / YOLO）的 ThreadLocalAccessor
 *
 * <p>会话模式保存在 {@link BaseContext} 的 ThreadLocal 里，由执行入口设置、工具安全管线在每个工具调用时读取。
 * Agent 的实际执行（模型流、工具调用）会切到 Reactor 的 boundedElastic 等线程，如果不随上下文传播，
 * 工具调用线程上读到的是 null——会被当成非交互入口，跳过"非只读操作需人工确认"等默认规则
 * （真实 B1 验收时发现：BUILD 模式下 util.httpRequest 未经确认直接执行）。
 *
 * @author Lumina Team
 * @since 3.15.0
 */
public class SessionModeThreadLocalAccessor implements ThreadLocalAccessor<String> {

    /** 上下文注册键 */
    public static final String KEY = "lumina.session-mode";

    @Override
    public String getValue() {
        return BaseContext.getSessionMode();
    }

    @Override
    public void setValue(String value) {
        BaseContext.setSessionMode(value);
    }

    /**
     * 线程池线程复用前清除上次残留的模式
     */
    @Override
    public void setValue() {
        BaseContext.clearSessionMode();
    }

    @Override
    public String key() {
        return KEY;
    }
}
