package io.lumina.agent.service;

import io.lumina.agent.domain.model.Agent;
import io.lumina.agent.model.AgentConfig;
import io.lumina.agent.model.MultimodalImage;
import io.lumina.agent.model.StreamChunk;
import io.lumina.common.core.PageResult;
import reactor.core.publisher.Flux;

import java.util.List;

/**
 * Agent 服务接口
 *
 * @author Lumina Team
 * @since 1.0.0
 */
public interface AgentService {

    /**
     * 创建 Agent
     *
     * @param agent Agent 领域实体
     * @return 创建后的 Agent
     */
    Agent createAgent(Agent agent);

    /**
     * 更新 Agent
     *
     * @param agentId Agent ID
     * @param agent  Agent 领域实体
     * @return 更新后的 Agent
     */
    Agent updateAgent(Long agentId, Agent agent);

    /**
     * 删除 Agent
     *
     * @param agentId Agent ID
     */
    void deleteAgent(Long agentId);

    /**
     * 根据 ID 获取 Agent
     *
     * @param agentId Agent ID
     * @return Agent 领域实体
     */
    Agent getAgentById(Long agentId);

    /**
     * 分页查询 Agent 列表
     *
     * @param agentName Agent 名称（模糊查询）
     * @param agentType Agent 类型
     * @param pageNum    页码
     * @param pageSize   每页数量
     * @return 分页结果
     */
    PageResult<Agent> pageAgents(String agentName, String agentType, Integer pageNum, Integer pageSize);

    /**
     * 执行 Agent 任务（带会话上下文）
     *
     * @param agentId          Agent ID
     * @param task             任务描述
     * @param conversationUuid 会话 UUID（null 表示无会话上下文，即单轮无状态）
     * @return 执行结果
     */
    String executeAgent(Long agentId, String task, String conversationUuid);

    /**
     * 执行 Agent 任务并返回完整执行结果（含 Token 用量与耗时）
     *
     * <p>与 {@link #executeAgent(Long, String, String)} 走同一执行管线
     * （限流/预算/Prompt 注入检测/审计/输出脱敏），供 OpenAI 兼容层等需要 usage 的调用方使用。
     *
     * @param agentId          Agent ID
     * @param task             任务描述
     * @param conversationUuid 会话 UUID（null 表示无会话上下文）
     * @return 完整执行结果（result 字段为脱敏后文本）
     */
    io.lumina.agent.model.ExecuteResult executeAgentForResult(
            Long agentId, String task, String conversationUuid, String sessionMode);

    /** 执行 Agent 任务并返回完整执行结果（不指定会话模式：异步任务、工作流等非交互入口使用，不进入默认确认） */
    default io.lumina.agent.model.ExecuteResult executeAgentForResult(Long agentId, String task, String conversationUuid) {
        return executeAgentForResult(agentId, task, conversationUuid, null);
    }

    /**
     * 续跑一次中断的执行（C5，异步任务用）：走与 {@link #executeAgentForResult} 相同的执行管线
     * （限流 / 预算 / 注入检测 / 输出护栏与脱敏），但上下文用事件日志还原的结果，不重复保存用户消息
     *
     * @param agentId          Agent ID
     * @param task             原任务描述（追踪、模型路由用）
     * @param conversationUuid 会话 UUID（null 表示无会话）
     * @param resume           续跑上下文（上次中断处的还原 + 续跑说明 + 结果未知不重放的调用）
     * @return 完整执行结果（result 字段为脱敏后文本）
     */
    io.lumina.agent.model.ExecuteResult resumeAgentForResult(Long agentId, String task, String conversationUuid,
                                                             io.lumina.agent.journal.ResumeContext resume);

    /**
     * 执行多模态 Agent 任务（文本 + 图片，带会话上下文）
     *
     * @param agentId          Agent ID
     * @param task             任务描述
     * @param fileUuids        图片文件 UUID 列表
     * @param conversationUuid 会话 UUID（null 表示无会话上下文）
     * @return 执行结果
     */
    String executeAgentMultimodal(Long agentId, String task, List<String> fileUuids, String conversationUuid);

    /**
     * 执行多模态 Agent 任务并返回完整执行结果（含 Token 用量与耗时）
     *
     * <p>与 {@link #executeAgentMultimodal(Long, String, List, String)} 走同一执行管线，
     * 供需要 usage 数据的调用方（如异步任务统计）使用。
     *
     * @param agentId          Agent ID
     * @param task             任务描述
     * @param fileUuids        文件 UUID 列表
     * @param conversationUuid 会话 UUID（null 表示无会话上下文）
     * @return 完整执行结果（result 字段为脱敏后文本）
     */
    io.lumina.agent.model.ExecuteResult executeAgentMultimodalForResult(
            Long agentId, String task, List<String> fileUuids, String conversationUuid, String sessionMode);

    /** 执行多模态 Agent 任务并返回完整执行结果（不指定会话模式：非交互入口使用） */
    default io.lumina.agent.model.ExecuteResult executeAgentMultimodalForResult(
            Long agentId, String task, List<String> fileUuids, String conversationUuid) {
        return executeAgentMultimodalForResult(agentId, task, fileUuids, conversationUuid, null);
    }

    /**
     * 流式执行 Agent 任务（带会话上下文）
     *
     * @param conversationUuid 会话 UUID（null 表示无会话上下文）
     */
    /** 流式执行 Agent 任务（带会话模式，v3.13） */
    Flux<StreamChunk> executeAgentStream(Long agentId, String task, String conversationUuid, String sessionMode);

    /** 流式执行 Agent 任务（不指定会话模式：OpenAI 兼容等非交互入口使用，不进入默认确认） */
    default Flux<StreamChunk> executeAgentStream(Long agentId, String task, String conversationUuid) {
        return executeAgentStream(agentId, task, conversationUuid, null);
    }

    /**
     * 流式执行多模态 Agent 任务（文本 + 图片，SSE 流式返回）
     *
     * @param agentId         Agent ID
     * @param task            任务描述
     * @param fileUuids       图片文件 UUID 列表
     * @param conversationUuid 会话 UUID（null 表示无会话上下文）
     */
    /** 流式执行多模态 Agent 任务（带会话模式，v3.13） */
    Flux<StreamChunk> executeAgentMultimodalStream(Long agentId, String task, List<String> fileUuids,
                                                   String conversationUuid, String sessionMode);

    /** 流式执行多模态 Agent 任务（不指定会话模式：非交互入口使用） */
    default Flux<StreamChunk> executeAgentMultimodalStream(Long agentId, String task, List<String> fileUuids, String conversationUuid) {
        return executeAgentMultimodalStream(agentId, task, fileUuids, conversationUuid, null);
    }

    /** 兼容重载：执行 Agent（无会话上下文） */
    default String executeAgent(Long agentId, String task) {
        return executeAgent(agentId, task, null);
    }

    /** 兼容重载：流式执行 Agent（无会话上下文） */
    default Flux<StreamChunk> executeAgentStream(Long agentId, String task) {
        return executeAgentStream(agentId, task, null);
    }

    /**
     * 构建 Agent 的完整执行配置（Agent ID / DB 生效 Prompt / LLM / 工具 / 权限范围 / 子 Agent / 知识库），
     * 与在线执行同一套装配；评测等离线入口用它执行被测 Agent（之前评测自建的精简配置缺 Prompt 与工具，
     * 实际跑的是 classpath 默认提示词，不是被测 Agent）
     */
    AgentConfig buildExecutionConfig(Long agentId);
}
