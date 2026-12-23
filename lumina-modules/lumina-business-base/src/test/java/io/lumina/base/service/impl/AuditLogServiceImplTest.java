package io.lumina.base.service.impl;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.conditions.Wrapper;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import io.lumina.base.api.dto.audit.AuditLogQuery;
import io.lumina.base.infrastructure.entity.AuditLogDO;
import io.lumina.base.infrastructure.mapper.AuditLogMapper;
import io.lumina.common.core.BaseContext;
import io.lumina.common.core.ErrorCode;
import io.lumina.common.core.LoginContext;
import io.lumina.common.exception.BusinessException;
import io.lumina.framework.audit.AuditModules;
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
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

/**
 * {@link AuditLogServiceImpl} 单元测试
 *
 * <p>固定住三件事：每条查询都带租户条件（审计表在租户插件忽略列表里，漏了就是跨租户）、
 * "仅 AI 事件"按模块目录过滤、导出走键集分页并在行数上限处停下。
 *
 * @author Lumina Team
 * @since 3.15.0
 */
@ExtendWith(MockitoExtension.class)
class AuditLogServiceImplTest {

    @Mock
    private AuditLogMapper auditLogMapper;

    @InjectMocks
    private AuditLogServiceImpl service;

    @BeforeAll
    static void initTableInfo() {
        // Lambda 列名解析需要实体的表信息（无 Spring 容器时手动初始化）
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(new MybatisConfiguration(), ""), AuditLogDO.class);
    }

    @BeforeEach
    void setUp() {
        BaseContext.setCurrent(new LoginContext(7L, 9L, "alice", new String[0], new String[0]));
    }

    @AfterEach
    void tearDown() {
        BaseContext.clear();
    }

    private static AuditLogDO row(long id) {
        AuditLogDO row = new AuditLogDO();
        row.setAuditId(id);
        row.setModule("agent");
        return row;
    }

    @SuppressWarnings("unchecked")
    private static LambdaQueryWrapper<AuditLogDO> capturedWrapper(ArgumentCaptor<Wrapper<AuditLogDO>> captor) {
        return (LambdaQueryWrapper<AuditLogDO>) captor.getValue();
    }

    @Test
    @SuppressWarnings("unchecked")
    void listAlwaysFiltersByTheCurrentTenantAndAppliesEveryCondition() {
        when(auditLogMapper.selectPage(any(), any())).thenAnswer(invocation -> invocation.getArgument(0));
        AuditLogQuery query = new AuditLogQuery();
        query.setAiEvent(true);
        query.setStatus(1);
        query.setAction("EXECUTE");
        query.setUsername("alice");
        query.setUserId(9L);
        query.setAgentId(42L);
        query.setStartTime(LocalDateTime.of(2026, 12, 1, 0, 0));
        query.setEndTime(LocalDateTime.of(2026, 12, 2, 0, 0));
        query.setTraceUuid("trace-1");
        query.setConversationUuid("conv-1");

        service.listAuditLogs(query);

        ArgumentCaptor<Wrapper<AuditLogDO>> captor = ArgumentCaptor.forClass(Wrapper.class);
        verify(auditLogMapper).selectPage(any(), captor.capture());
        LambdaQueryWrapper<AuditLogDO> wrapper = capturedWrapper(captor);
        String sql = wrapper.getSqlSegment();
        assertThat(sql).contains("tenant_id").contains("module").contains("action").contains("user_id")
                .contains("username").contains("agent_id").contains("status").contains("create_time")
                .contains("trace_uuid").contains("conversation_uuid");
        // 排序稳定：create_time 只到秒，再按 audit_id 倒序
        assertThat(wrapper.getSqlSegment()).contains("ORDER BY");
        java.util.Collection<Object> values = wrapper.getParamNameValuePairs().values();
        assertThat(values).contains(7L, 9L, 42L, 1, "EXECUTE", "alice", "trace-1", "conv-1");
        // AI 事件 = 模块目录里标记为 AI 的全部模块
        assertThat(values).containsAll(AuditModules.AI_EVENT_CODES);
        assertThat(values).doesNotContain("user");
    }

    @Test
    @SuppressWarnings("unchecked")
    void explicitModulesArePassedThroughAndNullTenantMeansTenantZero() {
        BaseContext.clear();
        when(auditLogMapper.selectPage(any(), any())).thenAnswer(invocation -> invocation.getArgument(0));
        AuditLogQuery query = new AuditLogQuery();
        query.setModules(List.of("user", "role"));

        service.listAuditLogs(query);

        ArgumentCaptor<Wrapper<AuditLogDO>> captor = ArgumentCaptor.forClass(Wrapper.class);
        verify(auditLogMapper).selectPage(any(), captor.capture());
        LambdaQueryWrapper<AuditLogDO> wrapper = capturedWrapper(captor);
        // 条件里的参数在生成 SQL 片段时才落到 paramNameValuePairs
        assertThat(wrapper.getSqlSegment()).contains("tenant_id").contains("module");
        assertThat(wrapper.getParamNameValuePairs().values()).contains(0L, "user", "role");
    }

    @Test
    void invertedTimeRangeIsRejected() {
        AuditLogQuery query = new AuditLogQuery();
        query.setStartTime(LocalDateTime.of(2026, 12, 2, 0, 0));
        query.setEndTime(LocalDateTime.of(2026, 12, 1, 0, 0));

        assertThatThrownBy(() -> service.listAuditLogs(query))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getErrorCode())
                .isEqualTo(ErrorCode.BAD_REQUEST);
        assertThatThrownBy(() -> service.countAuditLogs(query)).isInstanceOf(BusinessException.class);
        assertThatThrownBy(() -> service.exportAuditLogs(query, 10, rows -> {})).isInstanceOf(BusinessException.class);
    }

    @Test
    @SuppressWarnings("unchecked")
    void exportWalksByPrimaryKeyKeyCursorAndStopsAtTheRowCap() {
        List<AuditLogDO> firstBatch = new ArrayList<>();
        for (long id = 1000; id > 500; id--) {
            firstBatch.add(row(id));
        }
        List<AuditLogDO> secondBatch = new ArrayList<>();
        for (long id = 500; id > 400; id--) {
            secondBatch.add(row(id));
        }
        when(auditLogMapper.selectList(any())).thenReturn(firstBatch, secondBatch);
        List<AuditLogDO> collected = new ArrayList<>();

        long exported = service.exportAuditLogs(new AuditLogQuery(), 600, collected::addAll);

        assertThat(exported).isEqualTo(600);
        assertThat(collected).hasSize(600);
        assertThat(collected.get(0).getAuditId()).isEqualTo(1000L);
        ArgumentCaptor<Wrapper<AuditLogDO>> captor = ArgumentCaptor.forClass(Wrapper.class);
        // 第一批读 500 行（批量上限），第二批只读到上限（剩 100 行），之后不再查
        verify(auditLogMapper, times(2)).selectList(captor.capture());
        List<Wrapper<AuditLogDO>> all = captor.getAllValues();
        LambdaQueryWrapper<AuditLogDO> first = (LambdaQueryWrapper<AuditLogDO>) all.get(0);
        LambdaQueryWrapper<AuditLogDO> second = (LambdaQueryWrapper<AuditLogDO>) all.get(1);
        assertThat(first.getSqlSegment()).contains("ORDER BY audit_id DESC").contains("LIMIT 500")
                .doesNotContain("audit_id <");
        assertThat(second.getSqlSegment()).contains("LIMIT 100").contains("audit_id <");
        assertThat(second.getParamNameValuePairs().values()).contains(501L);
    }

    @Test
    void exportStopsWhenABatchComesBackShort() {
        when(auditLogMapper.selectList(any())).thenReturn(List.of(row(3), row(2), row(1)));
        List<AuditLogDO> collected = new ArrayList<>();

        long exported = service.exportAuditLogs(new AuditLogQuery(), 100_000, collected::addAll);

        assertThat(exported).isEqualTo(3);
        verify(auditLogMapper, times(1)).selectList(any());
        verifyNoMoreInteractions(auditLogMapper);
    }

    @Test
    void exportOnAnEmptyTableReadsOnceAndReturnsZero() {
        when(auditLogMapper.selectList(any())).thenReturn(List.of());

        assertThat(service.exportAuditLogs(new AuditLogQuery(), 100, rows -> { throw new IllegalStateException("不应有行"); }))
                .isZero();
    }

    @Test
    void countReturnsZeroWhenTheMapperReportsNothing() {
        when(auditLogMapper.selectCount(any())).thenReturn(null);

        assertThat(service.countAuditLogs(new AuditLogQuery())).isZero();
    }

    @Test
    void legacySignaturesDelegateToTheFullQuery() {
        Page<AuditLogDO> page = new Page<>(2, 10);
        when(auditLogMapper.selectPage(any(), any())).thenReturn(page);

        service.listAuditLogs("agent", "EXECUTE", 9L, 42L, 2, 10);

        verify(auditLogMapper).selectPage(any(), any());
    }
}
