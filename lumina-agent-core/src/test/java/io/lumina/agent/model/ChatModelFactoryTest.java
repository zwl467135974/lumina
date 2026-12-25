package io.lumina.agent.model;

import io.agentscope.core.model.Model;
import io.lumina.agent.config.LuminaAgentProperties;
import io.lumina.agent.model.AgentConfig.LLMConfig;
import io.lumina.agent.plugin.Disposable;
import io.lumina.agent.plugin.Namespace;
import io.lumina.common.exception.SystemException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;

/**
 * ChatModelFactory 单元测试
 *
 * <p>覆盖 Provider 路由逻辑、不支持的类型异常、预设 Provider 路由。
 * 不验证实际模型创建（需 AgentScope 运行时 + API Key），仅测试分支逻辑。
 *
 * @author Lumina Team
 * @since 2.0.0
 */
class ChatModelFactoryTest {

    private ChatModelFactory factory;
    private LuminaAgentProperties.LLMConfig defaults;

    @BeforeEach
    void setUp() {
        LuminaAgentProperties props = new LuminaAgentProperties();
        factory = new ChatModelFactory(props);
        defaults = new LuminaAgentProperties.LLMConfig();
        defaults.setType("dashscope");
        defaults.setModel("qwen-max");
        defaults.setStream(false);
        defaults.setEnableThinking(false);
    }

    @Test
    void unsupportedTypeThrowsSystemException() {
        LLMConfig config = new LLMConfig();
        config.setModelType("nonexistent-provider");

        assertThatThrownBy(() -> factory.create(config, defaults, "test-key"))
                .isInstanceOf(SystemException.class)
                .hasMessageContaining("不支持的模型类型")
                .hasMessageContaining("nonexistent-provider");
    }

    @Test
    void unsupportedTypeErrorMessageListsSupportedProviders() {
        LLMConfig config = new LLMConfig();
        config.setModelType("bad-type");

        assertThatThrownBy(() -> factory.create(config, defaults, "key"))
                .hasMessageContaining("dashscope")
                .hasMessageContaining("openai")
                .hasMessageContaining("anthropic")
                .hasMessageContaining("ollama")
                .hasMessageContaining("glm")
                .hasMessageContaining("kimi");
    }

    @Test
    void nullModelTypeFallsBackToDefaults() {
        LLMConfig config = new LLMConfig();
        config.setModelType(null);

        // When type is null, falls back to defaults.getType() = "dashscope"
        // This should create a DashScope model (needs API key but that's OK for creation)
        // We just verify it doesn't throw SystemException for unsupported type
        try {
            factory.create(config, defaults, "dummy-key");
        } catch (SystemException e) {
            assertThat(e.getMessage()).doesNotContain("不支持的模型类型");
        } catch (Exception e) {
            // Other exceptions (e.g. network/API key validation) are OK - we only care about routing
        }
    }

    @Test
    void createDashScopeSucceedsWithApiKey() {
        LLMConfig config = new LLMConfig();
        config.setModelType("dashscope");
        config.setModelName("qwen-plus");
        config.setTemperature(0.5);
        config.setMaxTokens(1000);

        // Should not throw
        var model = factory.create(config, defaults, "sk-dummy");
        assertThat(model).isNotNull();
    }

    @Test
    void createOllamaSucceedsWithoutApiKey() {
        LLMConfig config = new LLMConfig();
        config.setModelType("ollama");
        config.setModelName("llama3");
        config.setBaseUrl("http://localhost:11434");

        var model = factory.create(config, defaults, null);
        assertThat(model).isNotNull();
    }

    @Test
    void createOpenAIWithBaseUrl() {
        LLMConfig config = new LLMConfig();
        config.setModelType("openai");
        config.setModelName("gpt-4o");
        config.setBaseUrl("https://api.openai.com/v1");
        config.setApiKey("sk-test");
        config.setTemperature(0.7);

        var model = factory.create(config, defaults, "fallback-key");
        assertThat(model).isNotNull();
    }

    @Test
    void createClaudeTypeRoutesToAnthropic() {
        LLMConfig config = new LLMConfig();
        config.setModelType("claude");
        config.setModelName("claude-3-opus");
        config.setApiKey("sk-ant-test");

        // "claude" is an alias for "anthropic" — routing should reach Anthropic model builder.
        // Anthropic SDK may not be on test classpath, so we only verify it doesn't throw
        // SystemException("不支持的模型类型").
        try {
            factory.create(config, defaults, "key");
        } catch (SystemException e) {
            assertThat(e.getMessage()).doesNotContain("不支持的模型类型");
        } catch (Error | Exception e) {
            // NoClassDefFoundError or similar — routing is correct, SDK just not available
        }
    }

    @Test
    void createGlmPresetRoutesToOpenAICompatible() {
        LLMConfig config = new LLMConfig();
        config.setModelType("glm");
        config.setModelName("glm-4-flash");
        config.setApiKey("test-glm-key");

        // Should route through createOpenAICompatiblePreset, not throw unsupported
        try {
            factory.create(config, defaults, "fallback");
        } catch (SystemException e) {
            assertThat(e.getMessage()).doesNotContain("不支持的模型类型");
        } catch (Exception e) {
            // Acceptable — routing worked, other errors OK
        }
    }

    @Test
    void createDeepSeekPresetRoutesToOpenAICompatible() {
        LLMConfig config = new LLMConfig();
        config.setModelType("deepseek");
        config.setModelName("deepseek-chat");
        config.setApiKey("test-ds-key");

        try {
            factory.create(config, defaults, "fallback");
        } catch (SystemException e) {
            assertThat(e.getMessage()).doesNotContain("不支持的模型类型");
        } catch (Exception e) {
            // OK
        }
    }

    @Test
    void agentLevelStreamOverridesGlobalDefault() {
        // 全局 stream=false，Agent 级 stream=true，应创建成功且不报路由错误
        LLMConfig config = new LLMConfig();
        config.setModelType("dashscope");
        config.setModelName("qwen-plus");
        config.setStream(true);
        config.setEnableThinking(true);
        config.setApiKey("sk-dummy");

        var model = factory.create(config, defaults, "fallback-key");
        assertThat(model).isNotNull();
    }

    @Test
    void agentLevelStreamNullFallsBackToGlobal() {
        // Agent 级 stream=null（未设置），应回退到全局默认（false）
        LLMConfig config = new LLMConfig();
        config.setModelType("dashscope");
        config.setModelName("qwen-plus");
        // 不设置 stream / enableThinking
        config.setApiKey("sk-dummy");

        var model = factory.create(config, defaults, "fallback-key");
        assertThat(model).isNotNull();
    }

    @Test
    void reasoningModelOptionsAreAccepted() {
        // thinkingBudget + reasoningEffort 应能传入 GenerateOptions 而不报错
        LLMConfig config = new LLMConfig();
        config.setModelType("dashscope");
        config.setModelName("qwen-plus");
        config.setApiKey("sk-dummy");
        config.setTemperature(0.5);  // 触发 buildGenerateOptions
        config.setThinkingBudget(4096);
        config.setReasoningEffort("medium");

        var model = factory.create(config, defaults, "fallback-key");
        assertThat(model).isNotNull();
    }

    // ==================== 模型提供者注册表 ====================

    @Test
    void builtinProtocolsAreRegisteredAtConstruction() {
        assertThat(factory.providers().types()).containsExactlyInAnyOrder(
                "anthropic", "claude", "dashscope", "gemini", "google", "ollama", "openai");
        assertThat(factory.providers().entries())
                .allMatch(entry -> ModelProviderRegistry.BUILTIN_SOURCE.equals(entry.source()));
        // 别名与正名共用同一个提供者
        assertThat(factory.providers().find("CLAUDE")).isSameAs(factory.providers().find("anthropic"));
        assertThat(factory.providers().find("google")).isSameAs(factory.providers().find("GEMINI"));
    }

    @Test
    void registeredProviderRoutesItsTypeCaseInsensitively() {
        Model custom = mock(Model.class);
        factory.registerProvider("acme", (config, defaults, apiKey, modelName) -> {
            assertThat(apiKey).isEqualTo("k1");
            assertThat(modelName).isEqualTo("acme-1");
            return custom;
        }, "test-plugin");
        LLMConfig config = new LLMConfig();
        config.setModelType("Acme");
        config.setModelName("acme-1");

        assertThat(factory.create(config, defaults, "k1")).isSameAs(custom);
        assertThat(factory.providers().entries()).filteredOn(entry -> entry.key().equals("acme"))
                .extracting(Namespace.Entry::source).containsExactly("test-plugin");
    }

    @Test
    void disposingAProviderRemovesItsType() {
        Disposable handle = factory.registerProvider("acme", (config, defaults, apiKey, modelName) -> mock(Model.class),
                "test-plugin");
        LLMConfig config = new LLMConfig();
        config.setModelType("acme");
        assertThat(factory.create(config, defaults, "k")).isNotNull();

        handle.dispose();

        assertThatThrownBy(() -> factory.create(config, defaults, "k"))
                .isInstanceOf(SystemException.class)
                .hasMessageContaining("不支持的模型类型: acme");
        handle.dispose();
    }

    @Test
    void providerCanOverrideABuiltinAndTheBuiltinResurfaces() {
        Model replacement = mock(Model.class);
        Disposable handle = factory.registerProvider("ollama",
                (config, defaults, apiKey, modelName) -> replacement, "test-plugin");
        LLMConfig config = new LLMConfig();
        config.setModelType("Ollama");
        config.setModelName("llama3");
        config.setBaseUrl("http://localhost:11434");

        assertThat(factory.create(config, defaults, "k")).isSameAs(replacement);

        handle.dispose();

        Model builtin = factory.create(config, defaults, "k");
        assertThat(builtin).isNotSameAs(replacement);
        assertThat(builtin.getModelName()).isEqualTo("llama3");
    }

    @Test
    void presetAliasIsAdoptedOnFirstUse() {
        LLMConfig config = new LLMConfig();
        config.setModelType("GLM");
        config.setModelName("glm-4-flash");
        config.setApiKey("k");
        assertThat(factory.providers().find("glm")).isNull();

        Model model = factory.create(config, defaults, "fallback");

        assertThat(model).isNotNull();
        assertThat(factory.providers().find("glm")).isInstanceOf(OpenAiCompatiblePresetProvider.class);
        assertThat(factory.providers().entries()).filteredOn(entry -> entry.key().equals("glm"))
                .extracting(Namespace.Entry::source).containsExactly(ModelProviderRegistry.PRESET_SOURCE);
        // 已登记的预设不再重复登记
        assertThat(factory.create(config, defaults, "fallback")).isNotNull();
        assertThat(factory.providers().entries()).filteredOn(entry -> entry.key().equals("glm")).hasSize(1);
    }

    @Test
    void providerOfReturnsTheProtocolTheInstanceWasCreatedWith() {
        // 成本归因按"协议 + 模型名"查价：Tracer 拿到的是模型实例，工厂记得它按哪种协议创建
        LLMConfig config = new LLMConfig();
        config.setModelType("OpenAI");
        config.setModelName("gpt-x");
        Model model = factory.create(config, defaults, "key");
        assertThat(factory.providerOf(model)).contains("openai");

        // 预设别名按别名的类型记
        config.setModelType("glm");
        Model preset = factory.create(config, defaults, "key");
        assertThat(factory.providerOf(preset)).contains("glm");

        // 不是工厂创建的实例查不到
        assertThat(factory.providerOf(mock(Model.class))).isEmpty();
        assertThat(factory.providerOf(null)).isEmpty();
    }

    @Test
    void unknownTypeListsRegisteredAndPresetTypesInOrder() {
        LLMConfig config = new LLMConfig();
        config.setModelType("bad-type");

        assertThatThrownBy(() -> factory.create(config, defaults, "key"))
                .satisfies(error -> {
                    String message = error.getMessage();
                    assertThat(message).contains("可用的类型: ");
                    String listed = message.substring(message.indexOf("可用的类型: ") + "可用的类型: ".length());
                    List<String> types = List.of(listed.split("/"));
                    // 排序去重后的清单：内置协议与预设别名都在
                    assertThat(types).isSorted().doesNotHaveDuplicates();
                    assertThat(types).contains("anthropic", "claude", "dashscope", "ollama", "openai",
                            "glm", "kimi", "deepseek");
                });
    }
}
