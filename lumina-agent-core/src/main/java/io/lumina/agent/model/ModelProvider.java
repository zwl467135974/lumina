package io.lumina.agent.model;

import io.agentscope.core.model.Model;
import io.lumina.agent.config.LuminaAgentProperties;
import io.lumina.agent.model.AgentConfig.LLMConfig;

/**
 * 模型提供者：一种模型协议 / 预设的 {@link Model} 创建方式
 *
 * <p>新增一种模型协议 = 实现本接口并登记到 {@link ModelProviderRegistry}（插件经
 * {@code io.lumina.agent.plugin.PluginContext#register}，模块代码经
 * {@link ChatModelFactory#registerProvider}），不需要改 {@link ChatModelFactory}。
 *
 * @author Lumina Team
 * @since 3.15.0
 */
@FunctionalInterface
public interface ModelProvider {

    /**
     * 创建模型
     *
     * @param config        Agent 级 LLM 配置
     * @param defaults      全局默认 LLM 配置（Agent 级未给出的字段回退到它）
     * @param apiKey        已解析的 API Key
     * @param modelName     已解析的模型名
     * @return AgentScope Model 实例
     */
    Model create(LLMConfig config, LuminaAgentProperties.LLMConfig defaults, String apiKey, String modelName);
}
