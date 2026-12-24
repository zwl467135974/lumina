package io.lumina.agent.model;

import io.agentscope.core.model.Model;
import io.agentscope.extensions.model.openai.OpenAIChatModel;
import io.agentscope.extensions.model.openai.formatter.OpenAIChatFormatter;
import io.lumina.agent.config.LuminaAgentProperties;
import io.lumina.agent.model.AgentConfig.LLMConfig;
import lombok.extern.slf4j.Slf4j;

/**
 * OpenAI 兼容预设的提供者：按预设别名（glm / kimi / doubao / minimax / deepseek / yi / qwen 与自定义预设）
 * 填充对应平台的 base-url
 *
 * <p>用户显式配置 baseUrl 时优先用户值。
 *
 * @author Lumina Team
 * @since 3.15.0
 */
@Slf4j
public final class OpenAiCompatiblePresetProvider implements ModelProvider {

    private final String presetType;

    public OpenAiCompatiblePresetProvider(String presetType) {
        this.presetType = presetType;
    }

    @Override
    public Model create(LLMConfig config, LuminaAgentProperties.LLMConfig defaults,
                        String apiKey, String modelName) {
        String presetBaseUrl = ProviderPresets.getPresetBaseUrl(presetType);
        String effectiveBaseUrl = config.getBaseUrl() != null ? config.getBaseUrl() : presetBaseUrl;

        log.info("使用预设 Provider: {} → baseUrl={}", presetType, effectiveBaseUrl);

        OpenAIChatModel.Builder builder = OpenAIChatModel.builder()
                .apiKey(apiKey)
                .modelName(modelName)
                .stream(ChatModelFactory.resolveStream(config, defaults))
                .formatter(new OpenAIChatFormatter());

        builder.baseUrl(effectiveBaseUrl);

        if (config.getTemperature() != null) {
            builder.generateOptions(ChatModelFactory.buildGenerateOptions(config));
        }
        return builder.build();
    }
}
