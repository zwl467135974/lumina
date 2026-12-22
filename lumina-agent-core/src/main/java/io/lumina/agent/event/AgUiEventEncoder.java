package io.lumina.agent.event;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * AG-UI 1.0 事件编码器
 *
 * <p>有状态：一次 run 使用一个实例（非线程安全，流内顺序调用）。把 {@link AgentEvent} 编码为
 * AG-UI 协议的 JSON 字符串（每行对应一个 SSE {@code data:} 载荷），并维护消息边界状态：
 * 首个 {@code TEXT_MESSAGE_CONTENT} 自动补 {@code TEXT_MESSAGE_START}（角色 assistant），
 * 首个 {@code REASONING_MESSAGE_CONTENT} 自动补 {@code REASONING_START} +
 * {@code REASONING_MESSAGE_START}（角色 reasoning）；run 结束时闭合未结束的文本/推理消息再发
 * {@code RUN_FINISHED}。因此最小合法序列为：
 * {@code RUN_STARTED → TEXT_MESSAGE_START → TEXT_MESSAGE_CONTENT* → TEXT_MESSAGE_END → RUN_FINISHED}。
 *
 * <p>同一条流里重复出现的源消息 ID（如续跑段的最终结果）会映射为新的唯一 messageId，
 * 保证 AG-UI 客户端按 messageId 聚合消息时不串消息。
 *
 * <p>消息边界：工具调用开始（TOOL_CALL_START）即结束当前打开的推理/文本消息——AG-UI 的消息按顺序不交错，
 * 工具调用之前的正文（过程叙述）与之后的正文（最终回答）是两条消息。
 *
 * <p>终态去重：旧协议的终态文本（{@code last=true}）是对已流式输出正文的重放；同一源消息已输出的内容
 * 与终态一致时不再重复输出。
 *
 * @author Lumina Team
 * @since 3.15.0
 */
public final class AgUiEventEncoder {

    private final ObjectMapper objectMapper;

    /** 当前打开的文本消息：源 messageId → 输出的唯一 messageId */
    private final Map<String, String> openTextMessages = new LinkedHashMap<>();

    /** 当前打开的文本消息已输出内容：源 messageId → 累积文本 */
    private final Map<String, StringBuilder> textAccumulators = new LinkedHashMap<>();

    /** 当前打开的推理消息：源 messageId → 输出的唯一 messageId */
    private final Map<String, String> openReasoningMessages = new LinkedHashMap<>();

    private int messageSeq = 0;

    public AgUiEventEncoder(ObjectMapper objectMapper) {
        this.objectMapper = objectMapper.copy()
                .setSerializationInclusion(JsonInclude.Include.NON_NULL);
    }

    /**
     * run 开始事件
     */
    public List<String> start(String threadId, String runId) {
        return List.of(encode(new AgentEvent.RunStarted(threadId, runId)));
    }

    /**
     * run 正常结束：先闭合所有未结束的推理/文本消息，再发 RUN_FINISHED
     */
    public List<String> finish(String threadId, String runId) {
        List<String> out = new ArrayList<>();
        closeAllReasoning(out);
        closeAllTextMessages(out);
        out.add(encode(new AgentEvent.RunFinished(threadId, runId)));
        return out;
    }

    /**
     * run 异常结束：闭合未结束的消息后发 RUN_ERROR（不再发 RUN_FINISHED）
     */
    public List<String> error(String message, String code) {
        List<String> out = new ArrayList<>();
        closeAllReasoning(out);
        closeAllTextMessages(out);
        out.add(encode(new AgentEvent.RunError(message, code)));
        return out;
    }

    /**
     * 编码一个事件为 0..n 个 AG-UI JSON 载荷
     */
    public List<String> encodeAll(AgentEvent event) {
        if (event == null) {
            return List.of();
        }
        if (event instanceof AgentEvent.TextMessageStart start) {
            return openTextMessage(start.messageId(), start.role());
        }
        if (event instanceof AgentEvent.TextMessageContent content) {
            return textContent(content.messageId(), content.delta(), content.last());
        }
        if (event instanceof AgentEvent.TextMessageEnd end) {
            return endTextMessage(end.messageId());
        }
        if (event instanceof AgentEvent.ToolCallStart
                || event instanceof AgentEvent.ToolCallArgs
                || event instanceof AgentEvent.ToolCallEnd
                || event instanceof AgentEvent.ToolCallResult) {
            // 消息按顺序不交错：工具调用相关事件出现即闭合当前文本/推理消息
            List<String> out = new ArrayList<>(3);
            closeAllReasoning(out);
            closeAllTextMessages(out);
            out.add(encode(event));
            return out;
        }
        if (event instanceof AgentEvent.ReasoningStart start) {
            return openReasoningMessage(start.messageId());
        }
        if (event instanceof AgentEvent.ReasoningMessageStart start) {
            return openReasoningMessage(start.messageId());
        }
        if (event instanceof AgentEvent.ReasoningMessageContent content) {
            return reasoningContent(content.messageId(), content.delta());
        }
        if (event instanceof AgentEvent.ReasoningMessageEnd end) {
            return endReasoningMessage(end.messageId());
        }
        if (event instanceof AgentEvent.ReasoningEnd end) {
            return endReasoningMessage(end.messageId());
        }
        return List.of(encode(event));
    }

    private List<String> textContent(String sourceId, String delta, boolean terminal) {
        if (delta == null || delta.isEmpty()) {
            return List.of();
        }
        if (terminal && openTextMessages.containsKey(sourceId)) {
            StringBuilder accumulated = textAccumulators.get(sourceId);
            if (accumulated != null && accumulated.length() > 0
                    && AgentEventTranslator.normalize(accumulated.toString())
                    .equals(AgentEventTranslator.normalize(delta))) {
                // 终态是对已流式输出正文的重放，不重复输出
                return List.of();
            }
        }
        List<String> out = new ArrayList<>(2);
        String emittedId = openTextMessages.get(sourceId);
        if (emittedId == null) {
            // 顺序消息：新消息开始前闭合未结束的推理与其它文本消息
            closeAllReasoning(out);
            closeOtherTextMessages(out, sourceId);
            emittedId = nextMessageId("msg");
            openTextMessages.put(sourceId, emittedId);
            textAccumulators.put(sourceId, new StringBuilder());
            out.add(encode(new AgentEvent.TextMessageStart(emittedId, "assistant")));
        }
        textAccumulators.get(sourceId).append(delta);
        out.add(encode(new AgentEvent.TextMessageContent(emittedId, delta)));
        return out;
    }

    private List<String> openTextMessage(String sourceId, String role) {
        List<String> out = new ArrayList<>(2);
        if (!openTextMessages.containsKey(sourceId)) {
            closeAllReasoning(out);
            closeOtherTextMessages(out, sourceId);
            String emittedId = nextMessageId("msg");
            openTextMessages.put(sourceId, emittedId);
            textAccumulators.put(sourceId, new StringBuilder());
            out.add(encode(new AgentEvent.TextMessageStart(emittedId, role != null ? role : "assistant")));
        }
        return out;
    }

    private List<String> endTextMessage(String sourceId) {
        String emittedId = openTextMessages.remove(sourceId);
        textAccumulators.remove(sourceId);
        if (emittedId == null) {
            return List.of();
        }
        return List.of(encode(new AgentEvent.TextMessageEnd(emittedId)));
    }

    private List<String> reasoningContent(String sourceId, String delta) {
        if (delta == null || delta.isEmpty()) {
            return List.of();
        }
        List<String> out = new ArrayList<>(3);
        String emittedId = openReasoningMessages.get(sourceId);
        if (emittedId == null) {
            closeAllTextMessages(out);
            closeOtherReasoningMessages(out, sourceId);
            emittedId = nextMessageId("rsn");
            openReasoningMessages.put(sourceId, emittedId);
            out.add(encode(new AgentEvent.ReasoningStart(emittedId)));
            out.add(encode(new AgentEvent.ReasoningMessageStart(emittedId, "reasoning")));
        }
        out.add(encode(new AgentEvent.ReasoningMessageContent(emittedId, delta)));
        return out;
    }

    private List<String> openReasoningMessage(String sourceId) {
        List<String> out = new ArrayList<>(2);
        if (!openReasoningMessages.containsKey(sourceId)) {
            closeAllTextMessages(out);
            closeOtherReasoningMessages(out, sourceId);
            String emittedId = nextMessageId("rsn");
            openReasoningMessages.put(sourceId, emittedId);
            out.add(encode(new AgentEvent.ReasoningStart(emittedId)));
            out.add(encode(new AgentEvent.ReasoningMessageStart(emittedId, "reasoning")));
        }
        return out;
    }

    private List<String> endReasoningMessage(String sourceId) {
        String emittedId = openReasoningMessages.remove(sourceId);
        if (emittedId == null) {
            return List.of();
        }
        return List.of(
                encode(new AgentEvent.ReasoningMessageEnd(emittedId)),
                encode(new AgentEvent.ReasoningEnd(emittedId)));
    }

    private void closeOtherTextMessages(List<String> out, String keepSourceId) {
        List<String> others = new ArrayList<>();
        for (String sourceId : openTextMessages.keySet()) {
            if (!sourceId.equals(keepSourceId)) {
                others.add(sourceId);
            }
        }
        for (String sourceId : others) {
            String emittedId = openTextMessages.remove(sourceId);
            textAccumulators.remove(sourceId);
            if (emittedId != null) {
                out.add(encode(new AgentEvent.TextMessageEnd(emittedId)));
            }
        }
    }

    private void closeOtherReasoningMessages(List<String> out, String keepSourceId) {
        List<String> others = new ArrayList<>();
        for (String sourceId : openReasoningMessages.keySet()) {
            if (!sourceId.equals(keepSourceId)) {
                others.add(sourceId);
            }
        }
        for (String sourceId : others) {
            String emittedId = openReasoningMessages.remove(sourceId);
            if (emittedId != null) {
                out.add(encode(new AgentEvent.ReasoningMessageEnd(emittedId)));
                out.add(encode(new AgentEvent.ReasoningEnd(emittedId)));
            }
        }
    }

    private void closeAllTextMessages(List<String> out) {
        for (String emittedId : openTextMessages.values()) {
            out.add(encode(new AgentEvent.TextMessageEnd(emittedId)));
        }
        openTextMessages.clear();
        textAccumulators.clear();
    }

    private void closeAllReasoning(List<String> out) {
        for (String emittedId : openReasoningMessages.values()) {
            out.add(encode(new AgentEvent.ReasoningMessageEnd(emittedId)));
            out.add(encode(new AgentEvent.ReasoningEnd(emittedId)));
        }
        openReasoningMessages.clear();
    }

    private String nextMessageId(String prefix) {
        messageSeq++;
        return prefix + "-" + messageSeq;
    }

    /**
     * 单个 AgentEvent → AG-UI JSON（附加 type 字段）
     */
    private String encode(AgentEvent event) {
        ObjectNode node = objectMapper.valueToTree(event);
        node.put("type", event.type());
        try {
            return objectMapper.writeValueAsString(node);
        } catch (Exception e) {
            throw new IllegalStateException("AG-UI 事件编码失败: " + event.type(), e);
        }
    }
}
