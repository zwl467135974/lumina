package io.lumina.framework.mybatis;

import io.lumina.common.core.BaseContext;
import net.sf.jsqlparser.expression.LongValue;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 租户行处理器单元测试
 *
 * <p>核心是 fail-closed：拿不准的表一律过滤，宁可多加条件也不能漏掉隔离。
 * 启动检测之后才建出来的租户表（升级后首次启动）也要被过滤到。
 *
 * @author Lumina Team
 * @since 3.15.0
 */
class TenantLineHandlerImplTest {

    private final DataSource dataSource = mock(DataSource.class);

    private final Connection connection = mock(Connection.class);

    /** 启动时的全表检测 */
    private final PreparedStatement bulkStatement = mock(PreparedStatement.class);

    private final ResultSet bulkResultSet = mock(ResultSet.class);

    /** 按表名确认有没有 tenant_id 列的现查 */
    private final PreparedStatement singleStatement = mock(PreparedStatement.class);

    private final ResultSet singleResultSet = mock(ResultSet.class);

    /** 现查的回答：这张表有没有 tenant_id 列 */
    private boolean singleHasTenantColumn;

    private int singleLookups;

    @AfterEach
    void clearContext() {
        BaseContext.clear();
    }

    /** 构造一个"已完成表检测"的处理器，检测结果就是传入的表名 */
    private TenantLineHandlerImpl detected(String... tables) throws Exception {
        when(dataSource.getConnection()).thenReturn(connection);
        when(connection.prepareStatement(anyString())).thenAnswer(invocation ->
                invocation.getArgument(0, String.class).contains("table_name = ?") ? singleStatement : bulkStatement);
        when(bulkStatement.executeQuery()).thenReturn(bulkResultSet);
        AtomicInteger index = new AtomicInteger();
        when(bulkResultSet.next()).thenAnswer(invocation -> index.get() < tables.length);
        when(bulkResultSet.getString(1)).thenAnswer(invocation -> tables[index.getAndIncrement()]);
        when(singleStatement.executeQuery()).thenAnswer(invocation -> {
            singleLookups++;
            return singleResultSet;
        });
        when(singleResultSet.next()).thenAnswer(invocation -> singleHasTenantColumn);

        TenantLineHandlerImpl handler = new TenantLineHandlerImpl(dataSource);
        handler.detectTenantTables();
        return handler;
    }

    @Test
    void onlyTablesWithoutTenantIdColumnAreSkipped() throws Exception {
        TenantLineHandlerImpl handler = detected("LUMINA_AGENT", "lumina_user");

        // 含 tenant_id 的表：过滤（大小写不敏感），不用现查
        assertThat(handler.ignoreTable("lumina_agent")).isFalse();
        assertThat(handler.ignoreTable("LUMINA_AGENT")).isFalse();
        assertThat(handler.ignoreTable("lumina_user")).isFalse();
        assertThat(singleLookups).isZero();
        // 不含 tenant_id 的表：现查确认一次后跳过
        assertThat(handler.ignoreTable("lumina_task")).isTrue();
        assertThat(singleLookups).isEqualTo(1);
        // null 表名不过滤也不报错
        assertThat(handler.ignoreTable(null)).isFalse();
    }

    @Test
    void globalTablesStayIgnoredEvenWhenTheyCarryTenantId() throws Exception {
        // 这几张表确实有 tenant_id 列，但按属主过滤会误伤（跨租户的角色-权限关联）
        TenantLineHandlerImpl handler = detected("lumina_user_role", "lumina_role_permission", "lumina_audit_log");

        assertThat(handler.ignoreTable("lumina_user_role")).isTrue();
        assertThat(handler.ignoreTable("lumina_role_permission")).isTrue();
        assertThat(handler.ignoreTable("lumina_audit_log")).isTrue();
    }

    @Test
    void tablesCreatedAfterStartupDetectionAreFiltered() throws Exception {
        // 升级后首次启动：这次迁移刚建的租户表不在启动检测结果里（Flyway 的建表排在启动检测之后）
        singleHasTenantColumn = true;
        TenantLineHandlerImpl handler = detected("lumina_agent");

        assertThat(handler.ignoreTable("lumina_cost_span")).as("建得晚的租户表必须过滤").isFalse();
        // 结论记下来了：之后按检测结果走，不再查库
        assertThat(handler.ignoreTable("LUMINA_COST_SPAN")).isFalse();
        assertThat(singleLookups).isEqualTo(1);
        verify(singleStatement).setString(1, "lumina_cost_span");
    }

    @Test
    void tablesWithoutTenantColumnAreLookedUpOnlyOnce() throws Exception {
        TenantLineHandlerImpl handler = detected("lumina_agent");

        assertThat(handler.ignoreTable("lumina_task")).isTrue();
        assertThat(handler.ignoreTable("lumina_task")).isTrue();
        assertThat(handler.ignoreTable("lumina_other")).isTrue();

        assertThat(singleLookups).isEqualTo(2);
    }

    @Test
    void lookupFailureFiltersTheTable() throws Exception {
        TenantLineHandlerImpl handler = detected("lumina_agent");
        when(dataSource.getConnection()).thenThrow(new SQLException("database down"));

        // 确认不了就按含租户列处理：宁可多加条件，不能漏掉隔离
        assertThat(handler.ignoreTable("lumina_new_table")).isFalse();
    }

    @Test
    void beforeDetectionNothingIsSkipped() {
        TenantLineHandlerImpl handler = new TenantLineHandlerImpl(dataSource);

        assertThat(handler.ignoreTable("lumina_task")).as("未检测时必须过滤").isFalse();
        assertThat(handler.ignoreTable("lumina_dict_item")).as("全局表始终跳过").isTrue();
    }

    @Test
    void detectionFailureDegradesToFilteringEverything() throws Exception {
        when(dataSource.getConnection()).thenThrow(new SQLException("database down"));
        TenantLineHandlerImpl handler = new TenantLineHandlerImpl(dataSource);

        handler.detectTenantTables();

        assertThat(handler.ignoreTable("lumina_task")).isFalse();
        assertThat(handler.ignoreTable("lumina_permission")).isTrue();
        verify(singleStatement, times(0)).executeQuery();
    }

    @Test
    void tenantIdFallsBackToSystemTenantInsteadOfDroppingTheFilter() {
        TenantLineHandlerImpl handler = new TenantLineHandlerImpl(dataSource);

        assertThat(handler.getTenantId()).isEqualTo(new LongValue(0));

        BaseContext.setTenantId(7L);
        assertThat(handler.getTenantId()).isEqualTo(new LongValue(7));
    }
}
