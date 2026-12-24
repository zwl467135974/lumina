package io.lumina.agent.tracing;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.lumina.agent.infrastructure.entity.AgentTraceDO;
import io.lumina.agent.infrastructure.mapper.AgentTraceMapper;
import io.lumina.agent.service.AgentInstanceRegistry;
import io.lumina.common.core.BaseContext;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.List;

/**
 * TraceSink 实现——将 TraceContext 持久化到 lumina_agent_trace 表
 *
 * <p>一次执行落库多次：开始执行时插入一行"执行中"，之后按步骤更新进度，收尾时更新为终态
 * （{@code trace_uuid} 唯一，先按它更新、没有命中再插入）。
 *
 * @author Lumina Team
 * @since 3.7.0
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class AgentTraceSink implements TraceSink {

    private final AgentTraceMapper agentTraceMapper;
    private final ObjectMapper objectMapper;

    /** 本实例标识（写进执行中的那一行；进程死亡后对账据此判活）。可选：没有注册表时行上不带实例 */
    @Autowired(required = false)
    private AgentInstanceRegistry instanceRegistry;

    @Override
    public void save(TraceContext ctx) {
        try {
            AgentTraceDO row = toRow(ctx);
            // 这一行已经在了（开始执行时落的 / 上一次进度刷新）→ 更新；没有 → 插入
            if (agentTraceMapper.updateByTraceUuid(row) > 0) {
                return;
            }
            agentTraceMapper.insert(row);
        } catch (DuplicateKeyException e) {
            // 撞了唯一键：这一行已经在了，按更新再写一次
            log.debug("Trace 已存在，改为更新: uuid={}", ctx.getTraceUuid());
            updateQuietly(ctx);
        } catch (Exception e) {
            log.warn("Trace 落库失败: {}", e.getMessage());
        }
    }

    private void updateQuietly(TraceContext ctx) {
        try {
            agentTraceMapper.updateByTraceUuid(toRow(ctx));
        } catch (Exception e) {
            log.warn("Trace 落库失败: {}", e.getMessage());
        }
    }

    private AgentTraceDO toRow(TraceContext ctx) throws com.fasterxml.jackson.core.JsonProcessingException {
        AgentTraceDO trace = new AgentTraceDO();
        trace.setTraceUuid(ctx.getTraceUuid());
        trace.setAgentName(ctx.getAgentName());
        trace.setAgentType(ctx.getAgentType());
        trace.setAgentId(ctx.getAgentId());
        trace.setConversationUuid(ctx.getConversationUuid());
        trace.setTaskUuid(ctx.getTaskUuid());
        trace.setInputText(ctx.getInputText());
        trace.setOutputText(ctx.getOutputText());
        trace.setStatus(ctx.getStatus());
        trace.setPromptTokens(ctx.getTotalPromptTokens());
        trace.setCompletionTokens(ctx.getTotalCompletionTokens());
        trace.setTotalTokens(ctx.getTotalTokens());
        trace.setDurationMs(ctx.getDurationMs());
        trace.setStartedAt(toLocalDateTime(ctx.getStartedAt()));
        trace.setFinishedAt(ctx.getFinishedAt() > 0 ? toLocalDateTime(ctx.getFinishedAt()) : null);
        // 序列化 steps 为 JSON：执行线程还在往后追加，读快照
        List<TraceStep> steps = ctx.snapshotSteps();
        if (!steps.isEmpty()) {
            trace.setSteps(objectMapper.writeValueAsString(steps));
        }
        // 归属优先用启动线程捕获在 ctx 上的值：save 跑在异步线程上，BaseContext 为空——
        // 此前直接读 BaseContext 导致所有 Trace 的 tenant_id 都落成 0、create_by 为 null
        Long tenantId = ctx.getTenantId() != null ? ctx.getTenantId() : BaseContext.getTenantId();
        trace.setTenantId(tenantId != null ? tenantId : 0L);
        Long createBy = ctx.getCreateBy() != null ? ctx.getCreateBy() : BaseContext.getUserId();
        trace.setCreateBy(createBy);
        trace.setInstanceId(instanceRegistry != null ? instanceRegistry.selfId() : null);
        trace.setCreateTime(LocalDateTime.now());
        return trace;
    }

    private LocalDateTime toLocalDateTime(long epochMillis) {
        return LocalDateTime.ofInstant(Instant.ofEpochMilli(epochMillis), ZoneId.systemDefault());
    }
}
