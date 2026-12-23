package io.lumina.agent.service;

import io.lumina.agent.BaseIntegrationTest;
import io.lumina.agent.service.impl.NotificationToolApprovalPort;
import io.lumina.agent.tool.security.ToolExecutionContext;
import io.lumina.common.core.BaseContext;
import io.lumina.framework.cache.RedisCacheManager;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import javax.sql.DataSource;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 工具审批全链路集成测试（真实 Bean：审批端口 → 通知落库 → 决定 → 等待方放行）
 *
 * <p>通知由异步监听器写入并提交，不在测试事务内，所以本类不使用 {@code @Transactional}，
 * 结束后按用户清理通知行与 Redis 记录。
 *
 * @author Lumina Team
 * @since 3.15.0
 */
class ToolApprovalFlowIntegrationTest extends BaseIntegrationTest {

    private static final Long TENANT = 9341L;

    private static final Long REQUESTER = 93411L;

    private static final String CONVERSATION = "conv-batch2-flow";

    private static final String REASON = "该操作会修改数据或对外发起请求";

    @Autowired
    private NotificationToolApprovalPort port;

    @Autowired
    private ToolApprovalService approvalService;

    @Autowired
    private DataSource dataSource;

    @Autowired
    private RedisCacheManager redisCacheManager;

    private org.springframework.jdbc.core.JdbcTemplate jdbcTemplate;

    @BeforeEach
    void setUp() {
        jdbcTemplate = new org.springframework.jdbc.core.JdbcTemplate(dataSource);
    }

    @AfterEach
    void tearDown() {
        BaseContext.clear();
        jdbcTemplate.update("DELETE FROM lumina_notification WHERE user_id = ? AND ref_type = 'TOOL_APPROVAL'",
                REQUESTER);
        redisCacheManager.deleteByPattern("lumina:tool:approval:*");
        // 审批台账与"等待审批 / 决定"的审计是真实落库的（集成测试连的是开发库）：这两个用例自己发起的审批不能留在库里。
        // 用例等到决定生效才结束，异步写出的审计行此时已经落库
        jdbcTemplate.update("DELETE FROM lumina_tool_approval WHERE tenant_id = ? AND conversation_uuid = ?",
                TENANT, CONVERSATION);
        jdbcTemplate.update("DELETE FROM lumina_audit_log WHERE tenant_id = ? AND conversation_uuid = ?",
                TENANT, CONVERSATION);
    }

    /** 等异步监听器把通知落库，返回最新一条 */
    private Map<String, Object> awaitNotice() throws InterruptedException {
        long deadline = System.currentTimeMillis() + 5000L;
        while (System.currentTimeMillis() < deadline) {
            java.util.List<Map<String, Object>> rows = jdbcTemplate.queryForList(
                    "SELECT ref_id, title, content, severity FROM lumina_notification "
                            + "WHERE user_id = ? AND ref_type = 'TOOL_APPROVAL' AND content LIKE ? "
                            + "ORDER BY id DESC LIMIT 1",
                    REQUESTER, "%" + CONVERSATION + "%");
            if (!rows.isEmpty()) {
                return rows.get(0);
            }
            Thread.sleep(50L);
        }
        throw new AssertionError("通知未在 5 秒内落库");
    }

    @Test
    void approvalRequestBecomesActionableNotificationAndDecisionUnblocksCall() throws Exception {
        ExecutorService executor = Executors.newSingleThreadExecutor();
        try {
            Future<Boolean> waiting = executor.submit(() -> {
                BaseContext.setTenantId(TENANT);
                BaseContext.setUserId(REQUESTER);
                try {
                    return port.requestApproval(new ToolExecutionContext("util.httpRequest", "util.http",
                            "{\"url\":\"https://x\",\"token\":\"secret-value\"}", CONVERSATION, TENANT, REQUESTER, null),
                            REASON);
                } finally {
                    BaseContext.clear();
                }
            });

            // 通知落库：带审批 ID 与面向用户的文案，前端据此渲染"批准 / 拒绝"
            Map<String, Object> notice = awaitNotice();
            String approvalId = (String) notice.get("ref_id");
            assertThat(approvalId).isNotBlank();
            assertThat(notice.get("title")).isEqualTo("工具调用确认：util.httpRequest");
            assertThat((String) notice.get("content"))
                    .contains("原因：" + REASON, "******", "会话：" + CONVERSATION, "秒内确认")
                    .doesNotContain("secret-value", "POST");
            assertThat(notice.get("severity")).isEqualTo("WARN");
            assertThat(waiting.isDone()).as("确认之前调用一直等待").isFalse();

            // 发起人本人在通知弹层点"批准"
            BaseContext.setTenantId(TENANT);
            BaseContext.setUserId(REQUESTER);
            BaseContext.setPermissions(new String[]{"agent:execute"});
            assertThat(approvalService.decide(approvalId, true)).isTrue();

            assertThat(waiting.get(5, TimeUnit.SECONDS)).isTrue();
            // 再点一次不生效
            assertThat(approvalService.decide(approvalId, false)).isFalse();
        } finally {
            executor.shutdownNow();
        }
    }

    @Test
    void rejectedDecisionReturnsNotApprovedToTheToolCall() throws Exception {
        ExecutorService executor = Executors.newSingleThreadExecutor();
        try {
            Future<Boolean> waiting = executor.submit(() -> {
                BaseContext.setTenantId(TENANT);
                BaseContext.setUserId(REQUESTER);
                try {
                    return port.requestApproval(new ToolExecutionContext("util.httpRequest", "util.http",
                            "{\"url\":\"https://x\"}", CONVERSATION, TENANT, REQUESTER, null), REASON);
                } finally {
                    BaseContext.clear();
                }
            });

            String approvalId = (String) awaitNotice().get("ref_id");
            BaseContext.setTenantId(TENANT);
            BaseContext.setUserId(REQUESTER);
            assertThat(approvalService.decide(approvalId, false)).isTrue();

            assertThat(waiting.get(5, TimeUnit.SECONDS)).isFalse();
        } finally {
            executor.shutdownNow();
        }
    }
}
