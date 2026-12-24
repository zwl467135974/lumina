package io.lumina.agent.plugin;

/**
 * 插件运行时异常：事件处理器 / 插件回调抛出的受检异常的包装
 *
 * @author Lumina Team
 * @since 3.15.0
 */
public class PluginException extends RuntimeException {

    public PluginException(String message, Throwable cause) {
        super(message, cause);
    }
}
