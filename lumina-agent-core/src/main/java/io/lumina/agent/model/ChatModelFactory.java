package io.lumina.agent.model;

import io.agentscope.core.model.GenerateOptions;
import io.agentscope.core.model.Model;
import io.agentscope.extensions.model.anthropic.AnthropicChatModel;
import io.agentscope.extensions.model.anthropic.formatter.AnthropicChatFormatter;
import io.agentscope.extensions.model.dashscope.DashScopeChatModel;
import io.agentscope.extensions.model.dashscope.formatter.DashScopeChatFormatter;
import io.agentscope.extensions.model.gemini.GeminiChatModel;
import io.agentscope.extensions.model.gemini.formatter.GeminiChatFormatter;
import io.agentscope.extensions.model.ollama.OllamaChatModel;
import io.agentscope.extensions.model.ollama.formatter.OllamaChatFormatter;
import io.agentscope.extensions.model.openai.OpenAIChatModel;
import io.agentscope.extensions.model.openai.formatter.OpenAIChatFormatter;
import io.lumina.agent.config.LuminaAgentProperties;
import io.lumina.agent.plugin.Disposable;
import io.lumina.agent.model.AgentConfig.LLMConfig;
import io.lumina.common.core.ErrorCode;
import io.lumina.common.exception.SystemException;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.Locale;
import java.util.TreeSet;

/**
 * 聊天模型工厂
 *
 * <p>按 {@link LLMConfig#getModelType()} 从 {@link ModelProviderRegistry} 取 {@link ModelProvider} 创建
 * AgentScope {@link Model}：内置 DashScope / OpenAI / Anthropic / Gemini / Ollama 五类协议，
 * 以及 GLM/Kimi/豆包/DeepSeek 等 OpenAI 兼容预设。
 *
 * <p>新增一种模型协议 = 实现一个 {@link ModelProvider} 并登记（见 {@link #registerProvider}），
 * 本类不用改。
 *
 * @author Lumina Team
 * @since 1.0.0
 */
@Slf4j
@Component
public class ChatModelFactory {

    private final LuminaAgentProperties agentProperties;

    /**
     * 模型提供者注册表（内置协议在构造时登记；插件与模块代码可继续登记）
     */
    private final ModelProviderRegistry providers = new ModelProviderRegistry();

    /** 模型实例 → 协议类型：Trace 步骤按实例归因计价（{@link #providerOf}）；弱引用键，按实例身份比较 */
    private final com.github.benmanes.caffeine.cache.Cache<Model, String> modelTypes =
            com.github.benmanes.caffeine.cache.Caffeine.newBuilder().weakKeys().maximumSize(10_000).build();

    public ChatModelFactory(LuminaAgentProperties agentProperties) {
        this.agentProperties = agentProperties;
        registerBuiltinProviders();
    }

    /**
     * 内置协议的登记：类型 → 创建方式
     */
    private void registerBuiltinProviders() {
        String source = ModelProviderRegistry.BUILTIN_SOURCE;
        providers.register("dashscope", ChatModelFactory::createDashScope, source);
        providers.register("openai", ChatModelFactory::createOpenAI, source);
        // 别名与正名共用同一个提供者实例
        ModelProvider anthropic = ChatModelFactory::createAnthropic;
        providers.register("anthropic", anthropic, source);
        providers.register("claude", anthropic, source);
        providers.register("ollama", (config, defaults, apiKey, modelName) -> createOllama(config, modelName), source);
        ModelProvider gemini = ChatModelFactory::createGemini;
        providers.register("gemini", gemini, source);
        providers.register("google", gemini, source);
    }

    /**
     * 模型提供者注册表
     */
    public ModelProviderRegistry providers() {
        return providers;
    }

    /**
     * 登记一个模型提供者（新增模型协议的入口）
     *
     * @param type     模型类型（不区分大小写）
     * @param provider 创建方式
     * @param source   来源（插件名 / 模块名）
     * @return 撤销登记的句柄
     */
    public Disposable registerProvider(String type, ModelProvider provider, String source) {
        return providers.register(type, provider, source);
    }

    /**
     * 启动时注册自定义 OpenAI 兼容预设（从 lumina.agent.llm.presets 配置读取）
     */
    @jakarta.annotation.PostConstruct
    public void registerCustomPresets() {
        if (agentProperties.getLlm() != null && agentProperties.getLlm().getPresets() != null) {
            ProviderPresets.registerAll(agentProperties.getLlm().getPresets());
            log.info("已注册自定义 LLM 预设: {}", agentProperties.getLlm().getPresets().keySet());
        }
    }

    /**
     * 创建聊天模型
     *
     * @param config        LLM 配置（来自 Agent 或默认）
     * @param defaults      全局默认 LLM 配置
     * @param defaultApiKey 默认 API Key（config 未提供时使用）
     * @return AgentScope Model 实例
     */
    public Model create(LLMConfig config, LuminaAgentProperties.LLMConfig defaults, String defaultApiKey) {
        String type = (config.getModelType() != null ? config.getModelType() : defaults.getType())
                .toLowerCase(Locale.ROOT);
        String apiKey = config.getApiKey() != null ? config.getApiKey() : defaultApiKey;
        String modelName = config.getModelName() != null ? config.getModelName() : defaults.getModel();

        ModelProvider provider = providers.find(type);
        if (provider == null) {
            provider = adoptPresetProvider(type);
        }
        if (provider == null) {
            throw new SystemException(ErrorCode.AGENT_CONFIG_ERROR, "不支持的模型类型: " + type
                    + "。可用的类型: " + supportedTypes());
        }

        Model model = provider.create(config, defaults, apiKey, modelName);
        modelTypes.put(model, type);

        log.info("创建聊天模型: type={}, model={}", type, modelName);
        return model;
    }

    /**
     * 这个模型实例是按哪种协议类型创建的（计价按"协议 + 模型名"查价）
     *
     * <p>工厂创建过的实例都记得；不是工厂创建的（测试替身、被别的包装器包了一层的）返回空。
     * 弱引用键：实例被回收，记录随之消失。
     *
     * @param model 模型实例
     * @return 协议类型（小写，如 {@code openai}）；不是本工厂创建的返回空
     */
    public java.util.Optional<String> providerOf(Model model) {
        if (model == null) {
            return java.util.Optional.empty();
        }
        return java.util.Optional.ofNullable(modelTypes.getIfPresent(model));
    }

    /**
     * 可用的模型类型：注册表里已登记的，加上预设表里还没被登记的别名（用到的时会按需补登记）
     */
    private String supportedTypes() {
        TreeSet<String> types = new TreeSet<>(providers.types());
        ProviderPresets.OPENAI_COMPATIBLE_PRESETS.keySet()
                .forEach(preset -> types.add(preset.toLowerCase(Locale.ROOT)));
        return String.join("/", types);
    }

    /**
     * 预设表里有、注册表里还没有的别名按需补登记
     *
     * <p>应用内预设由插件 openai-preset-providers 在启动时登记；这里兜住两种情况——脱离插件宿主
     * 单独使用工厂（测试 / 嵌入），以及启动之后又往 {@link ProviderPresets} 里新增了预设。
     *
     * @return 补登记后的提供者；不是预设返回 null
     */
    private ModelProvider adoptPresetProvider(String type) {
        if (!ProviderPresets.isOpenAICompatible(type)) {
            return null;
        }
        ModelProvider existing = providers.find(type);
        if (existing != null) {
            return existing;
        }
        providers.register(type, new OpenAiCompatiblePresetProvider(type), ModelProviderRegistry.PRESET_SOURCE);
        return providers.find(type);
    }

    /**
     * DashScope（通义千问）
     */
    private static Model createDashScope(LLMConfig config, LuminaAgentProperties.LLMConfig defaults,
                                  String apiKey, String modelName) {
        DashScopeChatModel.Builder builder = DashScopeChatModel.builder()
                .apiKey(apiKey)
                .modelName(modelName)
                .stream(resolveStream(config, defaults))
                .enableThinking(resolveEnableThinking(config, defaults))
                .formatter(new DashScopeChatFormatter());

        if (config.getTemperature() != null) {
            builder.defaultOptions(buildGenerateOptions(config));
        }
        return builder.build();
    }

    /**
     * OpenAI 及其兼容 API（DeepSeek、GLM、Moonshot 等，通过 baseUrl 适配）
     *
     * <p>baseUrl 回退链：config → 全局默认（lumina.agent.llm.base-url）。
     * 反思记忆/记忆整理等"空 LLMConfig 直连工厂"的调用方依赖该回退——
     * 缺失时 OpenAIChatModel 落到 api.openai.com，兼容平台 Key 必 401。
     */
    private static Model createOpenAI(LLMConfig config, LuminaAgentProperties.LLMConfig defaults,
                               String apiKey, String modelName) {
        OpenAIChatModel.Builder builder = OpenAIChatModel.builder()
                .apiKey(apiKey)
                .modelName(modelName)
                .stream(resolveStream(config, defaults))
                .formatter(new OpenAIChatFormatter());

        String baseUrl = config.getBaseUrl() != null ? config.getBaseUrl() : defaults.getBaseUrl();
        if (baseUrl != null && !baseUrl.isBlank()) {
            builder.baseUrl(baseUrl);
        }
        if (config.getTemperature() != null) {
            builder.generateOptions(buildGenerateOptions(config));
        }
        return builder.build();
    }

    /**
     * Anthropic（Claude）
     */
    private static Model createAnthropic(LLMConfig config, LuminaAgentProperties.LLMConfig defaults,
                                  String apiKey, String modelName) {
        AnthropicChatModel.Builder builder = AnthropicChatModel.builder()
                .apiKey(apiKey)
                .modelName(modelName)
                .stream(resolveStream(config, defaults))
                .formatter(new AnthropicChatFormatter());

        if (config.getBaseUrl() != null) {
            builder.baseUrl(config.getBaseUrl());
        } else if (defaults.getBaseUrl() != null && !defaults.getBaseUrl().isBlank()) {
            builder.baseUrl(defaults.getBaseUrl());
        }
        if (config.getTemperature() != null) {
            builder.defaultOptions(buildGenerateOptions(config));
        }
        return builder.build();
    }

    /**
     * Ollama（本地模型，无需 API Key）
     */
    private static Model createOllama(LLMConfig config, String modelName) {
        OllamaChatModel.Builder builder = OllamaChatModel.builder()
                .modelName(modelName)
                .formatter(new OllamaChatFormatter());

        if (config.getBaseUrl() != null) {
            builder.baseUrl(config.getBaseUrl());
        }
        return builder.build();
    }

    /**
     * Google Gemini（通过 Google Gen AI SDK，支持 AI Studio 和 Vertex AI 两种模式）
     *
     * <p>AI Studio 模式（默认）：仅需 apiKey。
     * <p>Vertex AI 模式：需配置 vertex-ai=true + project-id + location，
     * 并设置环境变量 GOOGLE_APPLICATION_CREDENTIALS 指向服务账号 JSON。
     *
     * @since 3.3.0
     */
    private static Model createGemini(LLMConfig config, LuminaAgentProperties.LLMConfig defaults,
                                String apiKey, String modelName) {
        GeminiChatModel.Builder builder = GeminiChatModel.builder()
                .modelName(modelName)
                .streamEnabled(resolveStream(config, defaults))
                .formatter(new GeminiChatFormatter());

        // Vertex AI 模式 vs AI Studio 模式
        boolean useVertexAi = Boolean.TRUE.equals(config.getVertexAi() != null
                ? config.getVertexAi() : defaults.getVertexAi());
        if (useVertexAi) {
            String projectId = config.getProjectId() != null ? config.getProjectId() : defaults.getProjectId();
            String location = config.getLocation() != null ? config.getLocation() : defaults.getLocation();
            if (projectId == null || projectId.isBlank()) {
                throw new SystemException(ErrorCode.AGENT_CONFIG_ERROR,
                        "Gemini Vertex AI 模式需要配置 project-id（lumina.agent.llm.project-id）");
            }
            builder.vertexAI(true)
                    .project(projectId)
                    .location(location != null ? location : "us-central1");
            log.info("Gemini Vertex AI 模式: project={}, location={}", projectId, location);
        } else {
            builder.apiKey(apiKey);
        }

        if (config.getTemperature() != null) {
            builder.defaultOptions(buildGenerateOptions(config));
        }
        return builder.build();
    }

    /**
     * 解析流式开关：Agent 级配置优先，未设置时回退全局默认
     */
    static boolean resolveStream(LLMConfig config, LuminaAgentProperties.LLMConfig defaults) {
        return Boolean.TRUE.equals(config.getStream() != null ? config.getStream() : defaults.getStream());
    }

    /**
     * 解析思考模式开关：Agent 级配置优先，未设置时回退全局默认
     */
    private static boolean resolveEnableThinking(LLMConfig config, LuminaAgentProperties.LLMConfig defaults) {
        return Boolean.TRUE.equals(config.getEnableThinking() != null ? config.getEnableThinking() : defaults.getEnableThinking());
    }

    /**
     * 构建 GenerateOptions（temperature + maxTokens + topP + penalties + seed + topK）
     */
    static GenerateOptions buildGenerateOptions(LLMConfig config) {
        GenerateOptions.Builder ob = GenerateOptions.builder();
        if (config.getTemperature() != null) {
            ob.temperature(config.getTemperature().doubleValue());
        }
        if (config.getMaxTokens() != null) {
            ob.maxTokens(config.getMaxTokens());
        }
        if (config.getTopP() != null) {
            ob.topP(config.getTopP());
        }
        if (config.getFrequencyPenalty() != null) {
            ob.frequencyPenalty(config.getFrequencyPenalty());
        }
        if (config.getPresencePenalty() != null) {
            ob.presencePenalty(config.getPresencePenalty());
        }
        if (config.getSeed() != null) {
            ob.seed(config.getSeed());
        }
        if (config.getTopK() != null) {
            ob.topK(config.getTopK());
        }
        if (config.getThinkingBudget() != null) {
            ob.thinkingBudget(config.getThinkingBudget());
        }
        if (config.getReasoningEffort() != null && !config.getReasoningEffort().isBlank()) {
            ob.reasoningEffort(config.getReasoningEffort());
        }
        return ob.build();
    }
}
