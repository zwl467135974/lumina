package io.lumina.agent.journal;

/**
 * 事件日志的运行参数
 *
 * @param maxInlineChars      单个字符串字段的原样上限，超过的部分换成带标记的前缀
 *                            （媒体 base64、超大工具结果）。设得比系统提示词大得多：
 *                            模型输入里的正文要能原样重放
 * @param maxPayloadChars     单条事件 JSON 的上限，超过即降级（这条轨迹不能用于续跑）
 * @param maxToolOutputChars  工具结果进入模型可见文本的上限（截断后的文本仍是可重放的完整消息）
 * @param walTimeoutMs        写前日志（工具调用意图）等待落盘的上限，超时按未落盘处理
 * @param finishTimeoutMs     Run 结束事件等待落盘的上限
 * @author Lumina Team
 * @since 3.15.0
 */
public record JournalSettings(int maxInlineChars, int maxPayloadChars, int maxToolOutputChars,
                              long walTimeoutMs, long finishTimeoutMs) {

    public static JournalSettings defaults() {
        return new JournalSettings(200_000, 512_000, 20_000, 5_000L, 5_000L);
    }
}
