package io.lumina.agent.plugin;

/**
 * 插件事件总线上由宿主发出的事件名
 *
 * @author Lumina Team
 * @since 3.15.0
 */
public final class PluginEvents {

    /**
     * Agent 回合生命周期（载荷 {@code io.lumina.agent.event.AgentTurnEvent}，四阶段）
     *
     * <p>宿主把 Spring 上的 {@code AgentTurnEvent} 转发到事件总线：只旁观、不能影响执行，
     * 处理器异常被隔离。要参与决策（拒绝、改写输入）走生命周期 Hook（{@code AgentLifecycleHook}）。
     */
    public static final String AGENT_TURN = "agent.turn";

    private PluginEvents() {
    }
}
