package io.lumina.agent.tracing;

import io.lumina.agent.infrastructure.entity.AgentTraceDO;
import io.lumina.agent.infrastructure.mapper.AgentTraceMapper;
import io.lumina.agent.service.AgentInstanceRegistry;
import io.lumina.common.core.BaseContext;
import io.lumina.common.core.LoginContext;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 推理链"执行中可见"的 SQL 层（真实 MySQL，V74）
 *
 * <p>验证的不是 Mapper 能不能被调到，而是这几条手写 SQL 在真实表结构上成立：
 * <ul>
 *   <li>{@code instance_id} 列存在，且实体字段与它对得上（MP 插入）</li>
 *   <li>按 trace_uuid 更新命中已插入的那一行（同一次执行不多出一行）</li>
 *   <li>对账只动指定实例的"执行中"行：存活实例、终态行不受影响，被标记的行带收尾时间与耗时</li>
 *   <li>无实例标识的"执行中"行由启动对账兜底</li>
 * </ul>
 *
 * <p>整个测试方法在一个事务里，结束时回滚，开发库不留数据。
 *
 * @author Lumina Team
 * @since 3.15.0
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
@ActiveProfiles("test")
@Transactional
class AgentTraceLiveProgressIntegrationTest {

    @Autowired
    private AgentTraceMapper agentTraceMapper;

    @Autowired
    private AgentTraceSink agentTraceSink;

    @Autowired
    private AgentInstanceRegistry instanceRegistry;

    /** 断言读取走 JDBC：不经租户拦截器，读到的是这一行的真实状态 */
    @Autowired
    private JdbcTemplate jdbcTemplate;

    private final List<String> createdUuids = new ArrayList<>();

    @BeforeEach
    void setUp() {
        BaseContext.setCurrent(new LoginContext(0L, 99999L, "trace-it", new String[0], new String[0]));
    }

    @AfterEach
    void tearDown() {
        for (String uuid : createdUuids) {
            jdbcTemplate.update("DELETE FROM lumina_agent_trace WHERE trace_uuid = ?", uuid);
        }
        BaseContext.clear();
    }

    private String insertRow(String status, String instanceId) {
        String uuid = UUID.randomUUID().toString();
        AgentTraceDO row = new AgentTraceDO();
        row.setTraceUuid(uuid);
        row.setAgentName("trace-it");
        row.setAgentType("ReAct");
        row.setInputText("集成测试输入");
        row.setStatus(status);
        row.setStartedAt(LocalDateTime.now().minusSeconds(30));
        row.setInstanceId(instanceId);
        row.setTenantId(0L);
        agentTraceMapper.insert(row);
        createdUuids.add(uuid);
        return uuid;
    }

    private String column(String uuid, String column) {
        return jdbcTemplate.queryForObject(
                "SELECT " + column + " FROM lumina_agent_trace WHERE trace_uuid = ?", String.class, uuid);
    }

    private int rowCount(String uuid) {
        Integer count = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM lumina_agent_trace WHERE trace_uuid = ?", Integer.class, uuid);
        return count != null ? count : 0;
    }

    @Test
    void theRunningRowIsInsertedThenUpdatedNotDuplicated() {
        TraceContext ctx = new TraceContext();
        ctx.setAgentName("trace-it");
        ctx.setAgentType("ReAct");
        ctx.setInputText("开始执行");
        ctx.setTenantId(0L);
        ctx.setCreateBy(99999L);

        // 开始执行
        agentTraceSink.save(ctx);
        createdUuids.add(ctx.getTraceUuid());

        assertThat(rowCount(ctx.getTraceUuid())).isEqualTo(1);
        assertThat(column(ctx.getTraceUuid(), "status")).isEqualTo("RUNNING");
        assertThat(column(ctx.getTraceUuid(), "instance_id")).isEqualTo(instanceRegistry.selfId());

        // 执行中：记了一步
        TraceStep step = ctx.newStep("REASONING", "LLM 推理");
        step.setPromptTokens(12);
        step.setCompletionTokens(4);
        step.finish();
        ctx.addStep(step);
        agentTraceSink.save(ctx);

        assertThat(rowCount(ctx.getTraceUuid())).isEqualTo(1);
        assertThat(column(ctx.getTraceUuid(), "steps")).contains("LLM 推理");

        // 收尾
        ctx.markSuccess("完成");
        agentTraceSink.save(ctx);

        assertThat(rowCount(ctx.getTraceUuid())).isEqualTo(1);
        assertThat(column(ctx.getTraceUuid(), "status")).isEqualTo("SUCCESS");
        assertThat(column(ctx.getTraceUuid(), "output_text")).isEqualTo("完成");
        assertThat(column(ctx.getTraceUuid(), "total_tokens")).isEqualTo("16");
        assertThat(column(ctx.getTraceUuid(), "finished_at")).isNotNull();
        // 更新不会把开始执行时写入的实例标识冲掉
        assertThat(column(ctx.getTraceUuid(), "instance_id")).isEqualTo(instanceRegistry.selfId());
    }

    @Test
    void reconciliationMarksOnlyTheRunningRowsOfTheDeadInstance() {
        String deadA = insertRow("RUNNING", "dead-inst-0001");
        String deadB = insertRow("RUNNING", "dead-inst-0001");
        String alive = insertRow("RUNNING", instanceRegistry.selfId());
        String finished = insertRow("SUCCESS", "dead-inst-0001");

        assertThat(agentTraceMapper.selectRunningInstances())
                .contains("dead-inst-0001", instanceRegistry.selfId());

        int marked = agentTraceMapper.markRunningInterruptedForInstance(
                "dead-inst-0001", "执行实例心跳消失（重启/崩溃），执行中断（结果未知）");

        assertThat(marked).isEqualTo(2);
        for (String uuid : List.of(deadA, deadB)) {
            assertThat(column(uuid, "status")).isEqualTo("INTERRUPTED");
            assertThat(column(uuid, "output_text")).contains("结果未知");
            assertThat(column(uuid, "finished_at")).isNotNull();
            assertThat(column(uuid, "duration_ms")).isNotNull();
        }
        assertThat(column(alive, "status")).isEqualTo("RUNNING");
        assertThat(column(finished, "status")).isEqualTo("SUCCESS");
        // 再对账一次：已经中断的行不会被重复标记
        assertThat(agentTraceMapper.markRunningInterruptedForInstance("dead-inst-0001", "x")).isZero();
    }

    @Test
    void startupSweepClosesRunningRowsWithoutAnInstance() {
        String legacy = insertRow("RUNNING", null);
        String owned = insertRow("RUNNING", "some-inst-0002");

        // instance_id 为 NULL 的"执行中"行：没有实例可判活，启动对账直接按中断闭合
        assertThat(agentTraceMapper.markRunningInterruptedLegacyNull("无实例标识的执行中推理链")).isGreaterThanOrEqualTo(1);

        assertThat(column(legacy, "status")).isEqualTo("INTERRUPTED");
        assertThat(column(owned, "status")).isEqualTo("RUNNING");
    }
}
