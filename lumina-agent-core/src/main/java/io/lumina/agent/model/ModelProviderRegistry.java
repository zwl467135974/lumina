package io.lumina.agent.model;

import io.lumina.agent.plugin.Disposable;
import io.lumina.agent.plugin.Namespace;

import java.util.List;

/**
 * 模型提供者注册表（命名空间 {@value #NAME}，键不区分大小写）
 *
 * <p>{@link ChatModelFactory} 在构造时登记内置协议（dashscope / openai / anthropic、claude / ollama /
 * gemini、google）；OpenAI 兼容预设由插件或工厂的按需补登记贡献；新增协议登记即可生效，
 * 撤销登记后该类型回到"不支持的模型类型"。
 *
 * @author Lumina Team
 * @since 3.15.0
 */
public final class ModelProviderRegistry extends Namespace<ModelProvider> {

    public static final String NAME = "modelProvider";

    /**
     * 内置协议的登记来源
     */
    public static final String BUILTIN_SOURCE = "chat-model-factory";

    /**
     * 预设提供者按需补登记时的来源
     */
    public static final String PRESET_SOURCE = "chat-model-factory-preset";

    public ModelProviderRegistry() {
        super(NAME, ModelProvider.class, Namespace::lowercase);
    }

    /**
     * 已登记的类型（按键名排序）
     */
    public List<String> types() {
        return keys();
    }

    /**
     * 查找类型对应的提供者；没有登记返回 null
     */
    public ModelProvider find(String type) {
        return type == null ? null : get(type);
    }

    /**
     * 登记提供者
     *
     * @param type     模型类型（不区分大小写）
     * @param provider 提供者
     * @param source   来源（插件名 / 模块名）
     * @return 撤销登记的句柄
     */
    public Disposable register(String type, ModelProvider provider, String source) {
        return super.register(type, provider, source);
    }
}
