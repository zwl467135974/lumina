package io.lumina.agent.model;

import io.agentscope.core.message.Msg;
import io.agentscope.core.model.ChatUsage;
import lombok.Data;

import java.io.Serializable;

/**
 * Agent 执行结果
 *
 * <p>封装 Agent 执行后的结果信息。
 *
 * @author Lumina Team
 * @since 1.0.0
 */
@Data
public class ExecuteResult implements Serializable {

    private static final long serialVersionUID = 1L;

    /**
     * 是否成功
     */
    private Boolean success;

    /**
     * 执行结果
     */
    private String result;

    /**
     * 错误信息
     */
    private String error;

    /**
     * 执行时长（毫秒）
     */
    private Long duration;

    /**
     * 时间戳（毫秒）
     */
    private Long timestamp;

    /**
     * Token 使用量
     */
    private TokenUsage tokenUsage;

    /**
     * 额外信息
     */
    private java.util.Map<String, Object> metadata;

    /**
     * Token 使用量
     */
    @Data
    public static class TokenUsage implements Serializable {

        private static final long serialVersionUID = 1L;

        /**
         * 输入 Token 数
         */
        private Integer promptTokens;

        /**
         * 输出 Token 数
         */
        private Integer completionTokens;

        /**
         * 总 Token 数
         */
        private Integer totalTokens;

        /**
         * 从 AgentScope 响应中提取 Token 用量
         *
         * @return 响应没有用量（或提取失败）返回 null，不影响主流程
         */
        public static TokenUsage of(Msg message) {
            try {
                ChatUsage usage = message != null ? message.getChatUsage() : null;
                if (usage == null) {
                    return null;
                }
                TokenUsage tokenUsage = new TokenUsage();
                tokenUsage.setPromptTokens(usage.getInputTokens());
                tokenUsage.setCompletionTokens(usage.getOutputTokens());
                tokenUsage.setTotalTokens(usage.getTotalTokens());
                return tokenUsage;
            } catch (Exception e) {
                return null;
            }
        }
    }

    /**
     * 创建成功结果
     */
    public static ExecuteResult success(String result) {
        ExecuteResult executeResult = new ExecuteResult();
        executeResult.setSuccess(true);
        executeResult.setResult(result);
        executeResult.setTimestamp(System.currentTimeMillis());
        return executeResult;
    }

    /**
     * 创建失败结果
     */
    public static ExecuteResult failure(String error) {
        ExecuteResult executeResult = new ExecuteResult();
        executeResult.setSuccess(false);
        executeResult.setError(error);
        executeResult.setTimestamp(System.currentTimeMillis());
        return executeResult;
    }
}
