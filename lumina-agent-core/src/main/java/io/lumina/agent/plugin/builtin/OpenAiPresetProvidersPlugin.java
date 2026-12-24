package io.lumina.agent.plugin.builtin;

import io.lumina.agent.model.ModelProviderRegistry;
import io.lumina.agent.model.OpenAiCompatiblePresetProvider;
import io.lumina.agent.model.ProviderPresets;
import io.lumina.agent.plugin.Plugin;
import io.lumina.agent.plugin.PluginContext;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.TreeSet;

/**
 * 内置插件：OpenAI 兼容预设的模型提供者
 *
 * <p>预设表（内置的 glm / kimi / doubao / minimax / deepseek / yi / qwen 加上配置
 * {@code lumina.agent.llm.presets} 里的自定义预设）逐个别名登记成一个模型提供者，来源记为本插件。
 * 它依赖 {@link ModelProviderRegistry}：宿主发布这个服务时才激活——这是"依赖到齐再登记"的用法示例。
 *
 * <p>启动之后新增的预设别名不经过本插件，由模型工厂按需补登记。
 *
 * @author Lumina Team
 * @since 3.15.0
 */
@Slf4j
@Component
public class OpenAiPresetProvidersPlugin implements Plugin {

    public static final String NAME = "openai-preset-providers";

    @Override
    public String name() {
        return NAME;
    }

    @Override
    public void apply(PluginContext context) {
        context.inject(ModelProviderRegistry.class, (ctx, providers) -> {
            for (String type : new TreeSet<>(ProviderPresets.OPENAI_COMPATIBLE_PRESETS.keySet())) {
                ctx.register(providers, type, new OpenAiCompatiblePresetProvider(type));
            }
            log.info("已登记 OpenAI 兼容预设的模型提供者: {} 个", ProviderPresets.OPENAI_COMPATIBLE_PRESETS.size());
        });
    }
}
