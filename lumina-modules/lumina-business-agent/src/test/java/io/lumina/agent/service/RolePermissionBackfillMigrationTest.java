package io.lumina.agent.service;

import io.lumina.agent.BaseIntegrationTest;
import io.lumina.base.service.impl.TenantServiceImpl;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.io.ClassPathResource;
import org.springframework.core.io.support.EncodedResource;
import org.springframework.jdbc.core.ConnectionCallback;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.datasource.init.ScriptUtils;
import org.springframework.jdbc.support.rowset.SqlRowSet;
import org.springframework.jdbc.core.simple.SimpleJdbcInsert;
import org.springframework.transaction.annotation.Transactional;

import javax.sql.DataSource;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * V61 迁移测试：权限校验生效前回填默认角色的授权
 *
 * <p>测试内直接执行迁移文件（事务回滚），不依赖迁移在别的环境是否已跑过。
 *
 * @author Lumina Team
 * @since 3.15.0
 */
@Transactional
class RolePermissionBackfillMigrationTest extends BaseIntegrationTest {

    private static final String MIGRATION = "db/migration/V61__backfill_role_permissions_for_enforcement.sql";

    private static final List<String> TENANT_FEATURE_CODES = List.of("agent:trigger", "ab-test", "ab-test:view");

    private static final List<String> BASIC_USER_CODES = TenantServiceImpl.TENANT_USER_BASIC_PERMISSIONS;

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

    private void grant(long roleId, String permissionCode) {
        jdbcTemplate.update("INSERT INTO lumina_role_permission (role_id, permission_id) "
                + "SELECT ?, permission_id FROM lumina_permission WHERE permission_code = ?", roleId, permissionCode);
    }

    private void runMigration() {
        jdbcTemplate.execute((ConnectionCallback<Void>) connection -> {
            ScriptUtils.executeSqlScript(connection, new EncodedResource(new ClassPathResource(MIGRATION)));
            return null;
        });
    }

    private List<String> grantedCodes(long roleId) {
        SqlRowSet rows = jdbcTemplate.queryForRowSet(
                "SELECT p.permission_code FROM lumina_role_permission rp "
                        + "JOIN lumina_permission p ON p.permission_id = rp.permission_id "
                        + "WHERE rp.role_id = ? ORDER BY p.permission_code",
                roleId);
        List<String> codes = new ArrayList<>();
        while (rows.next()) {
            codes.add(rows.getString(1));
        }
        return codes;
    }

    @Test
    void legacyTenantAdminGetsTenantFeaturePermissionsAndMigrationIsIdempotent() {
        long admin = insertRole(9331L, "TENANT_ADMIN", 0);
        assertThat(grantedCodes(admin)).as("模拟 V34 / V41 之后创建、尚未回填的角色").isEmpty();

        runMigration();

        assertThat(grantedCodes(admin)).containsExactlyInAnyOrderElementsOf(TENANT_FEATURE_CODES);

        runMigration();

        assertThat(grantedCodes(admin)).as("重复执行不产生重复行")
                .containsExactlyInAnyOrderElementsOf(TENANT_FEATURE_CODES);
    }

    @Test
    void tenantUserWithoutAnyPermissionGetsTheBasicSet() {
        long user = insertRole(9332L, "TENANT_USER", 0);

        runMigration();

        assertThat(grantedCodes(user))
                .as("通过接口创建的租户里，普通用户角色原本一个权限都没有")
                .containsExactlyInAnyOrderElementsOf(BASIC_USER_CODES);
    }

    @Test
    void tenantUserThatWasAlreadyConfiguredIsLeftAlone() {
        long configured = insertRole(9333L, "TENANT_USER", 0);
        grant(configured, "agent:list");

        runMigration();

        assertThat(grantedCodes(configured)).as("已手动配置过的角色不被改写").containsExactly("agent:list");
    }

    @Test
    void deletedRolesAreNotBackfilled() {
        long deletedAdmin = insertRole(9334L, "TENANT_ADMIN", 1);
        long deletedUser = insertRole(9334L, "TENANT_USER", 1);

        runMigration();

        assertThat(grantedCodes(deletedAdmin)).isEmpty();
        assertThat(grantedCodes(deletedUser)).isEmpty();
    }

    @Test
    void existingTenantAdminRolesAllHoldTheTenantFeaturePermissions() {
        // 库里的存量租户管理员角色：迁移之后应全部持有（开发库由 Flyway 执行 V61）
        List<Long> missing = jdbcTemplate.queryForList(
                "SELECT r.role_id FROM lumina_role r "
                        + "WHERE r.role_code = 'TENANT_ADMIN' AND r.deleted = 0 "
                        + "AND NOT EXISTS (SELECT 1 FROM lumina_role_permission rp "
                        + "JOIN lumina_permission p ON p.permission_id = rp.permission_id "
                        + "WHERE rp.role_id = r.role_id AND p.permission_code = 'agent:trigger')",
                Long.class);

        assertThat(missing).as("缺少 agent:trigger 的租户管理员角色").isEmpty();
    }
}
