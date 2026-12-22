package io.lumina.agent.service;

import io.lumina.agent.api.dto.CreateAgentTriggerDTO;
import io.lumina.agent.api.vo.AgentTriggerVO;
import io.lumina.agent.infrastructure.entity.AgentTriggerDO;
import io.lumina.common.core.PageResult;

/**
 * Agent 触发器服务
 *
 * <p>两种触发方式：CRON 按 cron 表达式（Spring 6 字段：秒 分 时 日 月 周）定时向目标 Agent 提交异步任务；
 * WEBHOOK 由外部系统回调触发（入站校验与报文渲染在 {@link WebhookTriggerService}）。两者都复用
 * {@link AgentTaskService#executeTask} 完整执行管线（SSE 进度/通知/预算/限流/审计）。
 *
 * @author Lumina Team
 * @since 3.5.0
 */
public interface AgentTriggerService {

    /** 创建触发器（校验类型相关参数与目标 Agent 可用性；Webhook 触发器的密钥明文只在响应里出现一次） */
    AgentTriggerVO createTrigger(CreateAgentTriggerDTO dto);

    /** 查询触发器详情 */
    AgentTriggerVO getTrigger(Long id);

    /** 分页查询当前租户的触发器 */
    PageResult<AgentTriggerVO> pageTriggers(int pageNum, int pageSize);

    /** 删除触发器（逻辑删除） */
    void deleteTrigger(Long id);

    /** 暂停触发器（enabled=0） */
    void pause(Long id);

    /** 恢复触发器（enabled=1；CRON 触发器从当前时间重算 next_fire_at） */
    void resume(Long id);

    /** 手动立即触发一次（异步执行，不走分布式锁） */
    boolean triggerNow(Long id);

    /** 扫描并触发所有到时间的 CRON 触发器（poller 调用，跨租户） */
    void fireDueTriggers();

    /** 轮换 Webhook 签名密钥（仅 WEBHOOK；明文只在响应里出现一次） */
    AgentTriggerVO rotateWebhookSecret(Long id);

    /** 轮换 Webhook 地址标识（仅 WEBHOOK；旧地址立即失效） */
    AgentTriggerVO rotateWebhookToken(Long id);

    /**
     * 以指定输入异步触发一次（Webhook 入站调用），返回任务 UUID
     *
     * <p>任务在 {@code agentTaskExecutor} 上执行，调用线程只负责落任务记录——入站请求不必等 Agent 跑完。
     */
    String fireWithInput(AgentTriggerDO trigger, String input);
}
