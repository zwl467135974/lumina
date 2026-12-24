package io.lumina.agent.plugin;

/**
 * 插件：一个可装卸的扩展单元
 *
 * <p>{@link #apply(PluginContext)} 里只做注册——工具、Agent 类型、模型提供者、事件监听、
 * 对其它服务的依赖都经 {@link PluginContext} 登记，全部是可逆 effect；卸载时按登记的逆序撤销，
 * 插件不需要（也不应该）自己保存"注销"的簿记。
 *
 * <p>{@code apply} 在注册表的锁内同步执行：不要在里面做阻塞调用（连接外部服务、拉取清单等放到
 * 依赖注入的回调或应用就绪之后），一个插件卡住会挡住其它插件的装卸。
 *
 * @author Lumina Team
 * @since 3.15.0
 */
public interface Plugin {

    /**
     * 插件名（注册表内唯一；卸载、查看状态时用它定位）
     *
     * <p>默认取类名。作为 Spring Bean 被代理时类名带代理后缀，宿主加载时会显式传入去代理后的名字。
     */
    default String name() {
        return getClass().getSimpleName();
    }

    /**
     * 登记插件的全部 effect
     *
     * @param context 插件专属的注册上下文，登记的 effect 归属本插件
     */
    void apply(PluginContext context);
}
