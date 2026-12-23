package io.lumina.agent.journal;

/**
 * 一条会话事件（append-only 日志的一行；与存储无关，SDK 类型不出现在这里）
 *
 * @param seq          Run 内的序号，从 1 起连续（1 恒为 RUN_STARTED）
 * @param type         事件类型（{@link SessionEventType}）
 * @param messageId    消息 ID（可空）
 * @param toolCallId   工具调用 ID（工具事件必有）
 * @param modelVisible 这条事件的内容是否进入过模型可见上下文
 * @param payload      JSON 载荷（已按上限截断）
 * @author Lumina Team
 * @since 3.15.0
 */
public record SessionEventRecord(int seq, String type, String messageId, String toolCallId,
                                 boolean modelVisible, String payload) {
}
