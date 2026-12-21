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
import static org.mockito.Mockito.when;

/**
 * 租户行处理器单元测试
 *
 * <p>核心是 fail-closed：拿不准的表一律过滤，宁可多加条件也不能漏掉隔离。
 *
 * @author Lumina Team
 * @since 3.15.0
 */
class TenantLineHandlerImplTest {

    private final DataSource dataSource = mock(DataSource.class);

    private final Connection connection = mock(Connection.class);

    private final PreparedStatement statement = mock(PreparedStatement.class);

    private final ResultSet resultSet = mock(ResultSet.class);

    @AfterEach
    void clearContext() {
        BaseContext.clear();
    }

    /** 构造一个"已完成表检测"的处理器，检测结果就是传入的表名 */
    private TenantLineHandlerImpl detected(String... tables) throws Exception {
        when(dataSource.getConnection()).thenReturn(connection);
        when(connection.prepareStatement(anyString())).thenReturn(statement);
        when(statement.executeQuery()).thenReturn(resultSet);
        AtomicInteger index = new AtomicInteger();
        when(resultSet.next()).thenAnswer(invocation -> index.get() < tables.length);
        when(resultSet.getString(1)).thenAnswer(invocation -> tables[index.getAndIncrement()]);

        TenantLineHandlerImpl handler = new TenantLineHandlerImpl(dataSource);
        handler.detectTenantTables();
        return handler;
    }

    @Test
    void onlyTablesWithoutTenantIdColumnAreSkipped() throws Exception {
        TenantLineHandlerImpl handler = detected("LUMINA_AGENT", "lumina_user");

        // 含 tenant_id 的表：过滤（大小写不敏感）
        assertThat(handler.ignoreTable("lumina_agent")).isFalse();
        assertThat(handler.ignoreTable("LUMINA_AGENT")).isFalse();
        assertThat(handler.ignoreTable("lumina_user")).isFalse();
        // 不含 tenant_id 的表：跳过
        assertThat(handler.ignoreTable("lumina_task")).isTrue();
        // 不带引号的表名前缀也按原样比较，不会被误判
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
    }

    @Test
    void tenantIdFallsBackToSystemTenantInsteadOfDroppingTheFilter() {
        TenantLineHandlerImpl handler = new TenantLineHandlerImpl(dataSource);

        assertThat(handler.getTenantId()).isEqualTo(new LongValue(0));

        BaseContext.setTenantId(7L);
        assertThat(handler.getTenantId()).isEqualTo(new LongValue(7));
    }
}
