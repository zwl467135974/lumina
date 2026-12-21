package io.lumina.agent.event;

import io.agentscope.core.agent.Event;
import io.agentscope.core.agent.EventType;
import io.agentscope.core.message.ContentBlock;
import io.agentscope.core.message.Msg;
import io.agentscope.core.message.TextBlock;
import io.agentscope.core.message.ToolResultBlock;
import io.agentscope.core.model.ChatUsage;
import io.lumina.agent.model.ExecuteResult;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * AgentScope Event → AgentEvent 翻译器
 *
 * <p>唯一翻译点：AgentScope 的事件只在这里被翻译成 Lumina 自己的 {@link AgentEvent} 词汇，
 * 下游协议（旧 SSE 的 {@code StreamChunk}、AG-UI）都从 AgentEvent 投影，不再各自解析 SDK 枚举。
 *
 * <p>映射：REASONING → REASONING_MESSAGE_CONTENT（last=true 时追加 REASONING_MESSAGE_END + REASONING_END）；
 * AGENT_RESULT → TEXT_MESSAGE_CONTENT（携带旧协议的 last / tokenUsage 提示）；
 * TOOL_RESULT → TOOL_CALL_START / TOOL_CALL_END / TOOL_CALL_RESULT（从 ToolResultBlock 提取工具输出文本）；
 * SUMMARY / HINT / ALL / 未知类型 → CUSTOM（name 为原事件类型名）。
 *
 * @author Lumina Team
 * @since 3.15.0
 */
public final class AgentEventTranslator {

    private AgentEventTranslator() {
    }

    /**
     * 翻译一个 AgentScope 事件为 1..n 个 AgentEvent
     */
    public static List<AgentEvent> translate(Event event) {
        if (event == null) {
            return List.of();
        }
        EventType type = event.getType();
        Msg message = event.getMessage();
        String messageId = resolveMessageId(event);
        boolean last = event.isLast();

        if (type == null) {
            return List.of(new AgentEvent.Custom("CHUNK", textContent(message), last));
        }
        return switch (type) {
            case REASONING -> translateReasoning(messageId, message, last);
            case AGENT_RESULT -> List.of(new AgentEvent.TextMessageContent(
                    messageId, textContent(message), last, extractTokenUsage(message)));
            case TOOL_RESULT -> translateToolResult(messageId, message, last);
            case SUMMARY -> List.of(new AgentEvent.Custom("SUMMARY", textContent(message), last));
            case HINT -> List.of(new AgentEvent.Custom("HINT", textContent(message), last));
            case ALL -> List.of(new AgentEvent.Custom("ALL", textContent(message), last));
        };
    }

    private static List<AgentEvent> translateReasoning(String messageId, Msg message, boolean last) {
        List<AgentEvent> events = new ArrayList<>(3);
        events.add(new AgentEvent.ReasoningMessageContent(messageId, textContent(message), last));
        if (last) {
            events.add(new AgentEvent.ReasoningMessageEnd(messageId));
            events.add(new AgentEvent.ReasoningEnd(messageId));
        }
        return events;
    }

    private static List<AgentEvent> translateToolResult(String messageId, Msg message, boolean last) {
        List<ToolResultBlock> results = toolResults(message);
        if (results.isEmpty()) {
            return List.of(new AgentEvent.Custom("TOOL_RESULT", textContent(message), last));
        }
        List<AgentEvent> events = new ArrayList<>(results.size() * 3);
        for (ToolResultBlock block : results) {
            String toolCallId = hasText(block.getId()) ? block.getId() : messageId;
            String toolName = block.getName() != null ? block.getName() : "";
            String output = toolOutputText(block);
            events.add(new AgentEvent.ToolCallStart(toolCallId, toolName));
            events.add(new AgentEvent.ToolCallEnd(toolCallId));
            events.add(new AgentEvent.ToolCallResult(messageId, toolCallId, output));
        }
        return events;
    }

    /**
     * 消息 ID：优先事件自带的 messageId，其次消息 ID，最后按事件类型兜底
     */
    private static String resolveMessageId(Event event) {
        Msg message = event.getMessage();
        if (message != null) {
            try {
                if (hasText(event.getMessageId())) {
                    return event.getMessageId();
                }
            } catch (Exception ignored) {
                // Event.getMessageId() 内部解引用 message，异常时走兜底
            }
            try {
                if (hasText(message.getId())) {
                    return message.getId();
                }
            } catch (Exception ignored) {
                // mock 或异常消息对象，走兜底
            }
        }
        EventType type = event.getType();
        return type != null ? type.name().toLowerCase(Locale.ROOT) : "chunk";
    }

    private static String textContent(Msg message) {
        if (message == null) {
            return "";
        }
        try {
            String text = message.getTextContent();
            return text != null ? text : "";
        } catch (Exception e) {
            return "";
        }
    }

    private static List<ToolResultBlock> toolResults(Msg message) {
        if (message == null) {
            return List.of();
        }
        try {
            List<ContentBlock> blocks = message.getContent();
            if (blocks == null || blocks.isEmpty()) {
                return List.of();
            }
            List<ToolResultBlock> results = new ArrayList<>();
            for (ContentBlock block : blocks) {
                if (block instanceof ToolResultBlock toolResult) {
                    results.add(toolResult);
                }
            }
            return results;
        } catch (Exception e) {
            return List.of();
        }
    }

    /**
     * 工具结果输出文本（只取文本块，避免把任意载荷序列化进正文/事件）
     */
    private static String toolOutputText(ToolResultBlock block) {
        try {
            List<ContentBlock> output = block.getOutput();
            if (output == null || output.isEmpty()) {
                return "";
            }
            StringBuilder text = new StringBuilder();
            for (ContentBlock outputBlock : output) {
                if (outputBlock instanceof TextBlock textBlock && textBlock.getText() != null) {
                    text.append(textBlock.getText());
                }
            }
            return text.toString();
        } catch (Exception e) {
            return "";
        }
    }

    /**
     * 从 AgentScope 响应中提取 Token 用量
     */
    static ExecuteResult.TokenUsage extractTokenUsage(Msg message) {
        try {
            ChatUsage usage = message != null ? message.getChatUsage() : null;
            if (usage != null) {
                ExecuteResult.TokenUsage tokenUsage = new ExecuteResult.TokenUsage();
                tokenUsage.setPromptTokens(usage.getInputTokens());
                tokenUsage.setCompletionTokens(usage.getOutputTokens());
                tokenUsage.setTotalTokens(usage.getTotalTokens());
                return tokenUsage;
            }
        } catch (Exception e) {
            // 提取失败不影响主流程
        }
        return null;
    }

    private static boolean hasText(String value) {
        return value != null && !value.isBlank();
    }
}
