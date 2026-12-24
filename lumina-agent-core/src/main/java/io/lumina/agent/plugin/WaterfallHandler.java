package io.lumina.agent.plugin;

import java.util.function.Function;

/**
 * waterfall 模式的事件处理器：围绕式中间件
 *
 * <p>处理器拿到输入与 {@code next}：调用 {@code next.apply(值)} 把（可以改过的）值交给下游，下游的返回值
 * 就是本次调用的返回值；<b>不调用 next 直接返回</b>即短路——后面的处理器不再执行。
 * 需要拦截的策略处理器靠短路生效，只旁观的处理器必须把 next 的返回值原样交回去。
 *
 * <p>异常向上传播（决策链不能悄悄少一环）。
 *
 * @param <T> 流经处理器的值类型
 * @author Lumina Team
 * @since 3.15.0
 */
@FunctionalInterface
public interface WaterfallHandler<T> {

    T handle(T input, Function<T, T> next) throws Exception;
}
