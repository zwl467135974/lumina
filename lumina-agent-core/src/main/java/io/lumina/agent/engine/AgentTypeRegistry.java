package io.lumina.agent.engine;

import io.lumina.agent.plugin.Disposable;
import io.lumina.agent.plugin.Namespace;

import java.util.List;

/**
 * Agent 类型分发注册表（命名空间 {@value #NAME}，类型名不区分大小写）
 *
 * <p>执行引擎在同步与流式两条路径上都从这里取执行器：登记即生效，撤销登记后该类型回到默认。
 * 没有登记的类型名（含空值、"Explore" / "RAG" 这类靠配置而非独立执行方式区分的类型）
 * 一律走默认的 {@value #DEFAULT_TYPE}——与注册表出现之前的行为一致。
 *
 * @author Lumina Team
 * @since 3.15.0
 */
public final class AgentTypeRegistry extends Namespace<AgentTypeHandler> {

    public static final String NAME = "agentType";

    /**
     * 默认类型：其它类型名没有登记时走它
     */
    public static final String DEFAULT_TYPE = "react";

    /**
     * 内置类型的登记来源
     */
    public static final String BUILTIN_SOURCE = "engine";

    public AgentTypeRegistry() {
        super(NAME, AgentTypeHandler.class, Namespace::lowercase);
    }

    /**
     * 取类型对应的执行器；类型名为空或没有登记时取默认
     */
    public AgentTypeHandler resolve(String agentType) {
        AgentTypeHandler handler = agentType == null || agentType.isBlank() ? null : get(agentType);
        if (handler != null) {
            return handler;
        }
        AgentTypeHandler defaultHandler = get(DEFAULT_TYPE);
        if (defaultHandler == null) {
            throw new IllegalStateException("未注册默认 Agent 类型: " + DEFAULT_TYPE);
        }
        return defaultHandler;
    }

    /**
     * 类型名是否有登记（不含默认兜底）
     */
    public boolean isRegistered(String agentType) {
        return agentType != null && get(agentType) != null;
    }

    /**
     * 已登记的类型（按键名排序）
     */
    public List<String> types() {
        return keys();
    }

    /**
     * 登记执行器
     *
     * @param type    类型名（不区分大小写）
     * @param handler 执行器
     * @param source  来源（插件名 / 模块名）
     * @return 撤销登记的句柄
     */
    public Disposable register(String type, AgentTypeHandler handler, String source) {
        return super.register(type, handler, source);
    }
}
