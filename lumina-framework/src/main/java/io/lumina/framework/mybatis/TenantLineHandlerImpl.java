package io.lumina.framework.mybatis;

import com.baomidou.mybatisplus.extension.plugins.handler.TenantLineHandler;
import io.lumina.common.core.BaseContext;
import jakarta.annotation.PostConstruct;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import net.sf.jsqlparser.expression.Expression;
import net.sf.jsqlparser.expression.LongValue;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.util.HashSet;
import java.util.Set;

/**
 * 租户行处理器实现
 *
 * <p>启动时自动检测包含 {@code tenant_id} 列的表，仅对这些表自动添加租户隔离条件。
 * 若检测失败则退化为全拦截模式（除 {@link #ALWAYS_IGNORE} 外全部拦截）。
 *
 * <p>放在 framework 而不是 base：租户 SQL 过滤是每个业务服务都需要的横切能力。
 * v3.15 之前它只在 base 模块，而 Agent 服务的运行时依赖里没有 base——微服务模式下 Agent 服务的
 * 查询不带任何租户条件。由 {@link TenantLineAutoConfiguration} 在有数据源时注册，
 * 并由 {@code MyBatisPlusConfig} 排在分页拦截器之前。
 *
 * @author Lumina Team
 * @since 1.0.0
 */
@Slf4j
@RequiredArgsConstructor
public class TenantLineHandlerImpl implements TenantLineHandler {

    /**
     * 不参与租户过滤的表：全局表（租户 / 权限 / 字典 / 审计），以及由异步线程写入、
     * 写入时没有 BaseContext 的表（租户条件由写入方显式携带）。
     */
    static final Set<String> ALWAYS_IGNORE = Set.of(
        "lumina_tenant",
        "lumina_permission",
        "lumina_role_permission",
        "lumina_user_role",
        "lumina_dict_type",
        "lumina_dict_item",
        "lumina_audit_log",
        "lumina_tool_usage"
    );

    private static final String DETECT_SQL =
        "SELECT table_name FROM information_schema.columns " +
        "WHERE column_name = 'tenant_id' AND table_schema = DATABASE()";

    private final DataSource dataSource;

    /** 含 tenant_id 列的表；null 表示尚未检测完成或检测失败，此时按 fail-closed 处理 */
    private volatile Set<String> tablesWithTenantId = null;

    @PostConstruct
    public void detectTenantTables() {
        Set<String> detected = new HashSet<>();
        try (Connection conn = dataSource.getConnection();
             PreparedStatement ps = conn.prepareStatement(DETECT_SQL);
             ResultSet rs = ps.executeQuery()) {
            while (rs.next()) {
                detected.add(rs.getString(1).toLowerCase());
            }
            tablesWithTenantId = detected;
            log.info("租户隔离自动检测完成，共 {} 张表包含 tenant_id 列: {}",
                detected.size(), detected);
        } catch (Exception e) {
            log.warn("租户隔离表自动检测失败，退化为全拦截模式（仅忽略 ALWAYS_IGNORE）", e);
            tablesWithTenantId = null;
        }
    }

    @Override
    public Expression getTenantId() {
        Long tenantId = BaseContext.getTenantId();
        if (tenantId == null) {
            // 没有租户上下文时按系统租户（0）过滤，而不是放弃过滤
            return new LongValue(0);
        }
        return new LongValue(tenantId);
    }

    @Override
    public String getTenantIdColumn() {
        return "tenant_id";
    }

    @Override
    public boolean ignoreTable(String tableName) {
        if (tableName == null) {
            return false;
        }
        if (ALWAYS_IGNORE.stream().anyMatch(tableName::equalsIgnoreCase)) {
            return true;
        }
        Set<String> detected = tablesWithTenantId;
        if (detected == null) {
            // 表检测未完成或失败时 fail-closed：不忽略任何非 ALWAYS_IGNORE 表
            return false;
        }
        return !detected.contains(tableName.toLowerCase());
    }
}
