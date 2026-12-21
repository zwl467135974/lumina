package io.lumina.agent.api.dto;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import lombok.Data;

import java.util.List;
import java.util.Map;

/**
 * AG-UI 1.0 RunAgentInput 请求体（最小子集）
 *
 * <p>AG-UI 客户端每次携带完整对话历史（messages）与服务端无状态交互，与 OpenAI 兼容入口一致。
 * 字段命名遵循 AG-UI 协议：{@code threadId} / {@code runId} / {@code messages} / {@code state} /
 * {@code forwardedProps}；未识别的扩展字段忽略。
 *
 * @author Lumina Team
 * @since 3.15.0
 */
@Data
@JsonIgnoreProperties(ignoreUnknown = true)
public class AgUiRunRequest {

    /** 会话线程 ID（贯穿 RUN_STARTED/RUN_FINISHED；缺省生成） */
    private String threadId;

    /** 本次运行 ID（贯穿 RUN_STARTED/RUN_FINISHED；缺省生成） */
    private String runId;

    /** 对话消息列表（按时间顺序，至少包含一条带内容的用户消息） */
    private List<Message> messages;

    /** 客户端状态（透传字段，当前不参与执行） */
    private Map<String, Object> state;

    /** 透传属性（当前不参与执行） */
    private Map<String, Object> forwardedProps;

    /**
     * AG-UI 消息
     */
    @Data
    @JsonIgnoreProperties(ignoreUnknown = true)
    public static class Message {

        /** 消息 ID */
        private String id;

        /** 角色：user / assistant / system / developer / tool */
        private String role;

        /** 文本内容 */
        private String content;

        /** 工具调用 ID（role=tool 时） */
        private String toolCallId;
    }
}
