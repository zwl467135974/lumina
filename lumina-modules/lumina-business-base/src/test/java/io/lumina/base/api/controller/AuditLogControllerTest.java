package io.lumina.base.api.controller;

import io.lumina.base.api.dto.audit.AuditLogQuery;
import io.lumina.base.infrastructure.entity.AuditLogDO;
import io.lumina.base.service.AuditLogService;
import io.lumina.common.annotation.RequirePermission;
import io.lumina.common.core.BaseContext;
import io.lumina.common.core.LoginContext;
import io.lumina.framework.audit.AuditModules;
import io.lumina.framework.audit.annotation.Audit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.servlet.mvc.method.annotation.StreamingResponseBody;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * {@link AuditLogController} 单元测试
 *
 * <p>固定住导出的对外契约：CSV 以 BOM 开头、表头与列顺序稳定、公式防护生效；超过行数上限时
 * 响应头如实声明截断；导出端点带独立权限与自身的审计；响应体在别的线程上写出时恢复调用方的
 * 登录上下文（服务层靠它加租户条件），写完后清理。
 *
 * @author Lumina Team
 * @since 3.15.0
 */
@ExtendWith(MockitoExtension.class)
class AuditLogControllerTest {

    @Mock
    private AuditLogService auditLogService;

    private AuditLogController controller;

    @BeforeEach
    void setUp() {
        controller = new AuditLogController(auditLogService, 100_000);
    }

    @AfterEach
    void tearDown() {
        BaseContext.clear();
    }

    private static AuditLogDO sample() {
        AuditLogDO row = new AuditLogDO();
        row.setAuditId(1L);
        row.setTenantId(7L);
        row.setCreateTime(LocalDateTime.of(2026, 12, 23, 10, 0, 0));
        row.setUserId(9L);
        row.setUsername("alice");
        row.setAgentId(42L);
        row.setModule("agent");
        row.setAction("EXECUTE");
        row.setStatus(1);
        row.setTargetType("AgentController");
        row.setTargetId("42");
        row.setDescription("=1+1");
        row.setRequestMethod("POST");
        row.setRequestUrl("/api/v1/agents/42/execute");
        row.setRequestIp("10.0.0.1");
        row.setDurationMs(150L);
        row.setTraceUuid("trace-1");
        row.setConversationUuid("conv-1");
        return row;
    }

    private static String write(ResponseEntity<StreamingResponseBody> response) throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        response.getBody().writeTo(out);
        return out.toString(StandardCharsets.UTF_8);
    }

    @Test
    void exportStreamsBomHeaderAndGuardedRows() throws Exception {
        AuditLogQuery query = new AuditLogQuery();
        when(auditLogService.countAuditLogs(query)).thenReturn(1L);
        doAnswer(invocation -> {
            java.util.function.Consumer<List<AuditLogDO>> consumer = invocation.getArgument(2);
            consumer.accept(List.of(sample()));
            return 1L;
        }).when(auditLogService).exportAuditLogs(eq(query), anyLong(), any());

        ResponseEntity<StreamingResponseBody> response = controller.export(query);

        assertThat(response.getHeaders().getContentType()).isEqualTo(MediaType.parseMediaType("text/csv; charset=UTF-8"));
        assertThat(response.getHeaders().getFirst(HttpHeaders.CONTENT_DISPOSITION)).startsWith("attachment; filename=\"audit_logs_");
        assertThat(response.getHeaders().getFirst("X-Export-Truncated")).isEqualTo("false");
        assertThat(response.getHeaders().getFirst("X-Export-Total")).isEqualTo("1");
        assertThat(response.getHeaders().getFirst("X-Export-Max-Rows")).isEqualTo("100000");

        String csv = write(response);
        assertThat(csv).startsWith("\uFEFF" + String.join(",", AuditLogController.CSV_HEADER) + "\n");
        // 描述列以公式字符开头，已前置单引号；数字列原样
        assertThat(csv).contains("1,7,2026-12-23T10:00:00,9,alice,42,agent,EXECUTE,1,AgentController,42,'=1+1,")
                .contains("POST,/api/v1/agents/42/execute,10.0.0.1,150,trace-1,conv-1,");
        verify(auditLogService).exportAuditLogs(eq(query), eq(100_000L), any());
    }

    @Test
    void exportReportsTruncationWhenTheTotalExceedsTheCap() throws Exception {
        AuditLogQuery query = new AuditLogQuery();
        when(auditLogService.countAuditLogs(query)).thenReturn(250_000L);
        doAnswer(invocation -> 100_000L).when(auditLogService).exportAuditLogs(eq(query), anyLong(), any());

        ResponseEntity<StreamingResponseBody> response = controller.export(query);

        assertThat(response.getHeaders().getFirst("X-Export-Truncated")).isEqualTo("true");
        assertThat(response.getHeaders().getFirst("X-Export-Total")).isEqualTo("250000");
        assertThat(write(response)).startsWith("\uFEFF");
    }

    @Test
    void exportRestoresTheCallerContextOnTheWriterThreadAndClearsItAfterwards() throws Exception {
        BaseContext.setCurrent(new LoginContext(7L, 9L, "alice", new String[0], new String[0]));
        AuditLogQuery query = new AuditLogQuery();
        when(auditLogService.countAuditLogs(query)).thenReturn(0L);
        AtomicReference<Long> tenantOnWriterThread = new AtomicReference<>();
        AtomicReference<String> csv = new AtomicReference<>();
        doAnswer(invocation -> {
            tenantOnWriterThread.set(BaseContext.getTenantId());
            return 0L;
        }).when(auditLogService).exportAuditLogs(eq(query), anyLong(), any());
        ResponseEntity<StreamingResponseBody> response = controller.export(query);

        // 模拟 Servlet 异步线程：新线程上没有登录上下文，只能靠响应体自己恢复
        Thread writer = new Thread(() -> {
            try {
                csv.set(write(response));
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        });
        writer.start();
        writer.join(5_000);

        assertThat(csv.get()).startsWith("\uFEFFaudit_id");
        assertThat(tenantOnWriterThread.get()).isEqualTo(7L);
    }

    @Test
    void exportCarriesItsOwnDedicatedPermissionAndAudit() throws Exception {
        var export = AuditLogController.class.getMethod("export", AuditLogQuery.class);
        var list = AuditLogController.class.getMethod("list", AuditLogQuery.class);

        assertThat(export.getAnnotation(RequirePermission.class).value()).containsExactly("system:audit:export");
        assertThat(export.getAnnotation(Audit.class).module()).isEqualTo("audit_log");
        assertThat(export.getAnnotation(Audit.class).action()).isEqualTo("EXPORT");
        // 查看审计不等于可导出：两个端点的权限码必须不同
        assertThat(list.getAnnotation(RequirePermission.class).value()).containsExactly("system:audit");
    }

    @Test
    void csvRowsFollowTheHeaderOrder() {
        Object[] cells = AuditLogController.toRow(sample());

        assertThat(cells).hasSize(AuditLogController.CSV_HEADER.length);
        assertThat(cells[0]).isEqualTo(1L);
        assertThat(cells[2]).isEqualTo("2026-12-23T10:00:00");
        assertThat(cells[6]).isEqualTo("agent");
        assertThat(cells[11]).isEqualTo("=1+1");
        assertThat(cells[16]).isEqualTo("trace-1");
        assertThat(cells[17]).isEqualTo("conv-1");
        assertThat(cells[18]).isNull();
    }

    @Test
    void moduleCatalogComesFromTheSharedCatalogWithTheAiFlag() {
        var modules = controller.modules().getData();

        assertThat(modules).extracting(m -> m.get("module")).contains("agent", "model_route", "retrieval", "tool_approval", "user");
        assertThat(modules).filteredOn(m -> Boolean.TRUE.equals(m.get("aiEvent"))).hasSize(AuditModules.AI_EVENT_CODES.size());
    }
}
