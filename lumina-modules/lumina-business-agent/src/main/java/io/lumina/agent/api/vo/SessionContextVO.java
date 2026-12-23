package io.lumina.agent.api.vo;

import lombok.Data;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * 从事件日志还原出的模型可见上下文（VO）：轨迹回看与续跑前的确认共用
 *
 * @author Lumina Team
 * @since 3.15.0
 */
@Data
public class SessionContextVO {

    /** 还原出的一条消息（展示用：长文本截断） */
    @Data
    public static class Message {
        private String role;
        private String name;
        /** 文本内容（超过 2000 字符截断） */
        private String text;
        /** 这条消息里的工具调用 [{id, name}] */
        private List<Map<String, Object>> toolCalls = new ArrayList<>();
        /** 工具结果：id / name / state / text（截断） */
        private Map<String, Object> toolResult;
        /** 这条消息是补出来的（不是真实发生的）：值是缺口类型 unknown / not_started */
        private String synthetic;
    }

    /** 缺口：结果未知的工具调用 */
    @Data
    public static class Gap {
        private String toolCallId;
        private String toolName;
        /** unknown = 意图已落盘、没有任何结果事件；not_started = 意图没有落盘，调用未执行 */
        private String outcome;
        private String detail;
    }

    private String turnId;
    /** 轨迹是否完整到可以原样重放 */
    private Boolean complete;
    private String incompleteReason;
    private Integer droppedBlocks;
    private Integer messageCount;
    private List<Message> messages;
    private List<Gap> gaps;
}
