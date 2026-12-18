package io.lumina.agent.service;

import io.lumina.agent.BaseIntegrationTest;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.io.ClassPathResource;
import org.springframework.core.io.support.EncodedResource;
import org.springframework.jdbc.core.ConnectionCallback;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.simple.SimpleJdbcInsert;
import org.springframework.jdbc.datasource.init.ScriptUtils;
import org.springframework.transaction.annotation.Transactional;

import javax.sql.DataSource;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * V60 迁移测试：给存量 TENANT_ADMIN 角色回填 agent:tool-approval
 *
 * <p>测试内直接执行迁移文件（事务回滚），不依赖迁移在别的环境是否已跑过。
 *
 * @author Lumina Team
 * @since 3.15.0
 */
@Transactional
class ToolApprovalBackfillMigrationTest extends BaseIntegrationTest {

    private static final String MIGRATION = "db/migration/V60__backfill_tool_approval_permission.sql";

    private static final String APPROVAL_PERMISSION = "agent:tool-approval";

    @Autowired
    private DataSource dataSource;

    private JdbcTemplate jdbcTemplate;

    @BeforeEach
    void setUp() {
        jdbcTemplate = new JdbcTemplate(dataSource);
    }

    private long insertRole(long tenantId, String roleCode, int deleted) {
        Map<String, Object> row = new HashMap<>();
        row.put("tenant_id", tenantId);
        row.put("role_code", roleCode);
        row.put("role_name", "迁移测试角色");
        row.put("deleted", deleted);
        Number key = new SimpleJdbcInsert(jdbcTemplate)
                .withTableName("lumina_role")
                .usingColumns("tenant_id", "role_code", "role_name", "deleted")
                .usingGeneratedKeyColumns("role_id")
                .executeAndReturnKey(new MapSqlParameterSource(row));
        return key.longValue();
    }

    private void runMigration() {
        jdbcTemplate.execute((ConnectionCallback<Void>) connection -> {
            ScriptUtils.executeSqlScript(connection, new EncodedResource(new ClassPathResource(MIGRATION)));
            return null;
        });
    }

    private int approvalGrantCount(long roleId) {
        Integer count = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM lumina_role_permission rp "
                        + "JOIN lumina_permission p ON p.permission_id = rp.permission_id "
                        + "WHERE rp.role_id = ? AND p.permission_code = ?",
                Integer.class, roleId, APPROVAL_PERMISSION);
        return count != null ? count : 0;
    }

    @Test
    void legacyTenantAdminRoleGetsApprovalPermissionAndMigrationIsIdempotent() {
        long legacyAdmin = insertRole(9321L, "TENANT_ADMIN", 0);
        long tenantUser = insertRole(9321L, "TENANT_USER", 0);
        assertThat(approvalGrantCount(legacyAdmin)).as("模拟 V50 之前创建的角色").isZero();

        runMigration();

        assertThat(approvalGrantCount(legacyAdmin)).isEqualTo(1);
        assertThat(approvalGrantCount(tenantUser)).as("普通用户角色不被授予").isZero();

        runMigration();

        assertThat(approvalGrantCount(legacyAdmin)).as("重复执行不产生重复行").isEqualTo(1);
    }

    @Test
    void deletedTenantAdminRoleIsNotBackfilled() {
        long deletedAdmin = insertRole(9322L, "TENANT_ADMIN", 1);

        runMigration();

        assertThat(approvalGrantCount(deletedAdmin)).isZero();
    }

    @Test
    void existingTenantAdminRolesAllHoldApprovalPermission() {
        // 库里的存量租户管理员角色：迁移之后应全部持有审批权限（开发库由 Flyway 执行 V60）
        List<Long> missing = jdbcTemplate.queryForList(
                "SELECT r.role_id FROM lumina_role r "
                        + "WHERE r.role_code = 'TENANT_ADMIN' AND r.deleted = 0 "
                        + "AND NOT EXISTS (SELECT 1 FROM lumina_role_permission rp "
                        + "JOIN lumina_permission p ON p.permission_id = rp.permission_id "
                        + "WHERE rp.role_id = r.role_id AND p.permission_code = ?)",
                Long.class, APPROVAL_PERMISSION);

        assertThat(missing).as("缺少 agent:tool-approval 的租户管理员角色").isEmpty();
    }
}
