package io.lumina.agent.service;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.conditions.Wrapper;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import io.lumina.agent.api.vo.ToolApprovalVO;
import io.lumina.agent.domain.enums.ToolApprovalStatusEnum;
import io.lumina.agent.domain.model.ToolApprovalRecord;
import io.lumina.agent.infrastructure.entity.ToolApprovalDO;
import io.lumina.agent.infrastructure.mapper.ToolApprovalMapper;
import io.lumina.common.core.BaseContext;
import io.lumina.common.core.LoginContext;
import io.lumina.framework.audit.event.AuditEvent;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.LocalDateTime;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * {@link ToolApprovalLedger} 单元测试
 *
 * <p>固定住四件事：发起即落台账并记 CREATE 审计；终态只更新 PENDING 行、只有超时才另记审计
 * （人工批准 / 拒绝已由决定端点记）；台账故障不影响审批；查询恒带租户条件。
 *
 * @author Lumina Team
 * @since 3.15.0
 */
@ExtendWith(MockitoExtension.class)
class ToolApprovalLedgerTest {

    @Mock
    private ToolApprovalMapper approvalMapper;

    @Mock
    private org.springframework.context.ApplicationEventPublisher eventPublisher;

    @InjectMocks
    private ToolApprovalLedger ledger;

    @BeforeAll
    static void initTableInfo() {
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(new MybatisConfiguration(), ""), ToolApprovalDO.class);
    }

    @BeforeEach
    void setUp() {
        BaseContext.setCurrent(new LoginContext(7L, 9L, "alice", new String[0], new String[0]));
    }

    @AfterEach
    void tearDown() {
        BaseContext.clear();
    }

    private static ToolApprovalRecord pending() {
        ToolApprovalRecord record = new ToolApprovalRecord();
        record.setApprovalId("a1");
        record.setTenantId(7L);
        record.setAgentId(42L);
        record.setTraceUuid("trace-1");
        record.setConversationId("conv-1");
        record.setRequesterUserId(9L);
        record.setToolName("sendEmail");
        record.setCategory("notification");
        record.setReason("外发类工具需要确认");
        record.setParamsPreview("{\"to\":\"***@example.com\"}");
        record.setStatus(ToolApprovalStatusEnum.PENDING.name());
        record.setCreatedAt(1_700_000_000_000L);
        record.setExpiresAt(1_700_000_300_000L);
        return record;
    }

    @Test
    void createdInsertsTheLedgerRowAndAuditsTheRequest() {
        ledger.created(pending());

        ArgumentCaptor<ToolApprovalDO> row = ArgumentCaptor.forClass(ToolApprovalDO.class);
        verify(approvalMapper).insertLedger(row.capture());
        assertThat(row.getValue().getApprovalId()).isEqualTo("a1");
        assertThat(row.getValue().getTenantId()).isEqualTo(7L);
        assertThat(row.getValue().getAgentId()).isEqualTo(42L);
        assertThat(row.getValue().getTraceUuid()).isEqualTo("trace-1");
        assertThat(row.getValue().getConversationUuid()).isEqualTo("conv-1");
        assertThat(row.getValue().getRequesterUserId()).isEqualTo(9L);
        assertThat(row.getValue().getToolName()).isEqualTo("sendEmail");
        assertThat(row.getValue().getStatus()).isEqualTo("PENDING");
        assertThat(row.getValue().getExpiresAt()).isNotNull();

        ArgumentCaptor<AuditEvent> audit = ArgumentCaptor.forClass(AuditEvent.class);
        verify(eventPublisher).publishEvent(audit.capture());
        assertThat(audit.getValue().getModule()).isEqualTo("tool_approval");
        assertThat(audit.getValue().getAction()).isEqualTo("CREATE");
        assertThat(audit.getValue().getTargetId()).isEqualTo("a1");
        assertThat(audit.getValue().getUserId()).isEqualTo(9L);
        assertThat(audit.getValue().getTenantId()).isEqualTo(7L);
        assertThat(audit.getValue().getAgentId()).isEqualTo(42L);
        assertThat(audit.getValue().getTraceUuid()).isEqualTo("trace-1");
        assertThat(audit.getValue().getConversationUuid()).isEqualTo("conv-1");
        assertThat(audit.getValue().getRequestMethod()).isEqualTo("ENGINE");
    }

    @Test
    void settledUpdatesOnlyPendingRowsAndAuditsOnlyWhenExpired() {
        ToolApprovalRecord approved = pending();
        approved.settle(ToolApprovalStatusEnum.APPROVED, 3L, 1_700_000_100_000L);

        ledger.settled(approved);

        verify(approvalMapper).settleLedger("a1", 7L, "APPROVED", 3L,
                java.time.LocalDateTime.ofInstant(java.time.Instant.ofEpochMilli(1_700_000_100_000L),
                        java.time.ZoneId.systemDefault()));
        // 人工决定由决定端点的 @Audit 记录，台账不重复
        verify(eventPublisher, never()).publishEvent(any());
    }

    @Test
    void expiryIsAuditedByTheLedgerBecauseNoEndpointIsInvolved() {
        ToolApprovalRecord expired = pending();
        expired.settle(ToolApprovalStatusEnum.EXPIRED, null, 1_700_000_300_000L);

        ledger.settled(expired);

        verify(approvalMapper).settleLedger("a1", 7L, "EXPIRED", null,
                java.time.LocalDateTime.ofInstant(java.time.Instant.ofEpochMilli(1_700_000_300_000L),
                        java.time.ZoneId.systemDefault()));
        ArgumentCaptor<Object> audit = ArgumentCaptor.forClass(Object.class);
        verify(eventPublisher).publishEvent(audit.capture());
        assertThat(audit.getValue()).isInstanceOf(AuditEvent.class);
        AuditEvent event = (AuditEvent) audit.getValue();
        assertThat(event.getAction()).isEqualTo("UPDATE");
        assertThat(event.getDescription()).contains("超时").contains("sendEmail");
        // 没有人做出决定：事件归到发起这次调用的用户（"谁的调用超时了"）
        assertThat(event.getUserId()).isEqualTo(9L);
        assertThat(event.getTraceUuid()).isEqualTo("trace-1");
    }

    @Test
    void ledgerFailuresNeverBreakTheApprovalFlow() {
        when(approvalMapper.insertLedger(any())).thenThrow(new IllegalStateException("db down"));
        when(approvalMapper.settleLedger(any(), any(), any(), any(), any())).thenThrow(new IllegalStateException("db down"));

        assertThatCode(() -> ledger.created(pending())).doesNotThrowAnyException();
        ToolApprovalRecord approved = pending();
        approved.settle(ToolApprovalStatusEnum.APPROVED, 3L, 1L);
        assertThatCode(() -> ledger.settled(approved)).doesNotThrowAnyException();
        // 台账写不进去，审计事件照发
        verify(eventPublisher).publishEvent(any(AuditEvent.class));
    }

    @Test
    void longReasonsAreTruncatedToTheColumnLimit() {
        ToolApprovalRecord record = pending();
        record.setReason("原因".repeat(400));

        ledger.created(record);

        ArgumentCaptor<ToolApprovalDO> row = ArgumentCaptor.forClass(ToolApprovalDO.class);
        verify(approvalMapper).insertLedger(row.capture());
        assertThat(row.getValue().getReason().length()).isEqualTo(500);
        assertThat(row.getValue().getReason()).endsWith("…");
    }

    @Test
    @SuppressWarnings("unchecked")
    void pageAlwaysFiltersByTheCurrentTenantAndAppliesTheConditions() {
        when(approvalMapper.selectPage(any(), any())).thenAnswer(invocation -> invocation.getArgument(0));

        ledger.page("pending", "sendEmail", 42L, "trace-1",
                LocalDateTime.of(2026, 12, 1, 0, 0), LocalDateTime.of(2026, 12, 2, 0, 0), 1, 20);

        ArgumentCaptor<Wrapper<ToolApprovalDO>> captor = ArgumentCaptor.forClass(Wrapper.class);
        verify(approvalMapper).selectPage(any(), captor.capture());
        LambdaQueryWrapper<ToolApprovalDO> wrapper = (LambdaQueryWrapper<ToolApprovalDO>) captor.getValue();
        assertThat(wrapper.getSqlSegment()).contains("tenant_id").contains("status").contains("tool_name")
                .contains("agent_id").contains("trace_uuid").contains("create_time");
        assertThat(wrapper.getParamNameValuePairs().values()).contains(7L, "PENDING", "sendEmail", 42L, "trace-1");
    }

    @Test
    @SuppressWarnings("unchecked")
    void pageMapsRowsAndReturnsPagingTotals() {
        ToolApprovalDO row = new ToolApprovalDO();
        row.setApprovalId("a1");
        row.setStatus("APPROVED");
        Page<ToolApprovalDO> page = new Page<>(1, 20);
        page.setRecords(java.util.List.of(row));
        page.setTotal(31);
        when(approvalMapper.selectPage(any(), any())).thenReturn(page);

        var result = ledger.page(null, null, null, null, null, null, 1, 20);

        assertThat(result.getTotal()).isEqualTo(31);
        assertThat(result.getList()).extracting(ToolApprovalVO::getApprovalId).containsExactly("a1");
        assertThat(result.getList().get(0).getStatus()).isEqualTo("APPROVED");
    }

    @Test
    @SuppressWarnings("unchecked")
    void findReturnsNullWhenTheRecordIsAbsentOrBelongsToAnotherTenant() {
        when(approvalMapper.selectOne(any())).thenReturn(null);

        assertThat(ledger.find("a1")).isNull();

        ArgumentCaptor<Wrapper<ToolApprovalDO>> captor = ArgumentCaptor.forClass(Wrapper.class);
        verify(approvalMapper).selectOne(captor.capture());
        LambdaQueryWrapper<ToolApprovalDO> wrapper = (LambdaQueryWrapper<ToolApprovalDO>) captor.getValue();
        assertThat(wrapper.getSqlSegment()).contains("tenant_id").contains("approval_id");
        assertThat(wrapper.getParamNameValuePairs().values()).contains("a1", 7L);
    }

    @Test
    void blankIdsAreIgnored() {
        ledger.created(null);
        ledger.created(new ToolApprovalRecord());
        ledger.settled(new ToolApprovalRecord());

        verify(approvalMapper, never()).insertLedger(any());
        verify(approvalMapper, never()).settleLedger(any(), any(), any(), any(), any());
        assertThat(ledger.find(" ")).isNull();
    }
}
