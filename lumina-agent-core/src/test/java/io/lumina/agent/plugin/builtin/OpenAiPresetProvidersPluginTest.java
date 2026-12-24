package io.lumina.agent.plugin.builtin;

import io.agentscope.core.model.Model;
import io.lumina.agent.config.LuminaAgentProperties;
import io.lumina.agent.model.AgentConfig.LLMConfig;
import io.lumina.agent.model.ModelProviderRegistry;
import io.lumina.agent.model.OpenAiCompatiblePresetProvider;
import io.lumina.agent.model.ProviderPresets;
import io.lumina.agent.plugin.Disposable;
import io.lumina.agent.plugin.Namespace;
import io.lumina.agent.plugin.PluginRegistry;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 内置插件：OpenAI 兼容预设的模型提供者
 */
class OpenAiPresetProvidersPluginTest {

    @Test
    void registersEveryPresetOnlyOnceTheRegistryServiceAppears() {
        PluginRegistry registry = new PluginRegistry();
        ModelProviderRegistry providers = new ModelProviderRegistry();

        Disposable plugin = registry.load(new OpenAiPresetProvidersPlugin());
        // 依赖（ModelProviderRegistry 服务）还没发布：一个都不登记
        assertThat(providers.size()).isZero();

        Disposable service = registry.root().provide(ModelProviderRegistry.class, providers);

        assertThat(providers.types()).containsAll(ProviderPresets.BUILTIN_PRESETS.keySet());
        assertThat(providers.entries())
                .allMatch(entry -> OpenAiPresetProvidersPlugin.NAME.equals(entry.source()));
        assertThat(providers.find("GLM")).isInstanceOf(OpenAiCompatiblePresetProvider.class);

        // 服务撤回：依赖方先排空——插件登记的提供者随之撤销
        service.dispose();

        assertThat(providers.size()).isZero();

        // 服务恢复：重新激活
        registry.root().provide(ModelProviderRegistry.class, providers);
        assertThat(providers.types()).containsAll(ProviderPresets.BUILTIN_PRESETS.keySet());

        plugin.dispose();
        assertThat(providers.size()).isZero();
    }

    @Test
    void presetProviderCreatesAnOpenAiCompatibleModel() {
        LLMConfig config = new LLMConfig();
        config.setBaseUrl("https://example.invalid/v1");
        LuminaAgentProperties.LLMConfig defaults = new LuminaAgentProperties.LLMConfig();

        Model model = new OpenAiCompatiblePresetProvider("glm").create(config, defaults, "k", "glm-4-flash");

        assertThat(model).isNotNull();
        assertThat(model.getModelName()).isEqualTo("glm-4-flash");
    }
}
