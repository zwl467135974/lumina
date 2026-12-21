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
import org.springframework.jdbc.datasource.init.ScriptUtils;
import org.springframework.jdbc.core.simple.SimpleJdbcInsert;
import org.springframework.transaction.annotation.Transactional;

import javax.sql.DataSource;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * V62 迁移测试：补齐缺失的权限码，并把写操作细化到按钮级
 *
 * <p>测试内直接执行迁移文件（事务回滚），不依赖迁移在别的环境是否已跑过。
 *
 * @author Lumina Team
 * @since 3.15.0
 */
@Transactional
class WriteLevelPermissionMigrationTest extends BaseIntegrationTest {

    private static final String MIGRATION = "db/migration/V62__add_write_level_permissions.sql";

    /** V62 新增的 29 个权限码 */
    private static final List<String> NEW_CODES = List.of(
            "system:dict:list", "system:dict:create", "system:dict:update", "system:dict:delete",
            "system:dict-item:list", "system:dict-item:create", "system:dict-item:update", "system:dict-item:delete",
            "system:online:list", "system:online:force_logout",
            "system:permission:list", "system:permission:query", "system:permission:delete",
            "system:role:query", "system:tenant:query", "system:user:query", "system:user:reset",
            "prompt:update", "prompt:delete",
            "workflow:update", "workflow:publish", "workflow:delete",
            "knowledge-base:delete", "evaluation:delete", "budget:delete",
            "ab-test:create", "ab-test:run",
            "monitor:mcp:manage", "monitor:tools:clear");

    @Autowired
    private DataSource dataSource;

    private JdbcTemplate jdbcTemplate;

    @BeforeEach
    void setUp() {
        jdbcTemplate = new JdbcTemplate(dataSource);
    }

    private long insertRole(long tenantId, String roleCode) {
        Map<String, Object> row = new HashMap<>();
        row.put("tenant_id", tenantId);
        row.put("role_code", roleCode);
        row.put("role_name", "迁移测试角色");
        row.put("deleted", 0);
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
        return jdbcTemplate.queryForList(
                "SELECT p.permission_code FROM lumina_role_permission rp "
                        + "JOIN lumina_permission p ON p.permission_id = rp.permission_id "
                        + "WHERE rp.role_id = ? ORDER BY p.permission_code",
                String.class, roleId);
    }

    @Test
    void everyNewCodeExistsAsAButtonUnderItsMenu() {
        runMigration();

        List<Map<String, Object>> rows = jdbcTemplate.queryForList(
                "SELECT p.permission_code, p.permission_type, parent.permission_code AS parent_code "
                        + "FROM lumina_permission p "
                        + "LEFT JOIN lumina_permission parent ON parent.permission_id = p.parent_id "
                        + "WHERE p.permission_code IN ("
                        + String.join(",", NEW_CODES.stream().map(c -> "?").toList()) + ") AND p.deleted = 0",
                NEW_CODES.toArray());

        assertThat(rows).hasSize(NEW_CODES.size());
        for (Map<String, Object> row : rows) {
            assertThat(((Number) row.get("permission_type")).intValue())
                    .as("%s 应是按钮权限", row.get("permission_code"))
                    .isEqualTo(2);
            assertThat((String) row.get("parent_code")).as("%s 应挂在菜单权限下", row.get("permission_code")).isNotBlank();
        }
    }

    @Test
    void roleHoldingTheParentMenuGetsTheNewChildrenAndOthersDoNot() {
        long promptManager = insertRole(9341L, "TENANT_ADMIN");
        grant(promptManager, "prompt");
        long viewer = insertRole(9341L, "TENANT_USER");

        runMigration();

        assertThat(grantedCodes(promptManager))
                .contains("prompt:update", "prompt:delete")
                .doesNotContain("workflow:delete", "system:user:reset");
        assertThat(grantedCodes(viewer)).as("没有父菜单权限的角色不被授予").isEmpty();
    }

    @Test
    void migrationIsIdempotent() {
        long role = insertRole(9342L, "TENANT_ADMIN");
        grant(role, "workflow");
        runMigration();
        List<String> first = grantedCodes(role);

        runMigration();

        assertThat(grantedCodes(role)).isEqualTo(first);
        assertThat(jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM lumina_permission WHERE permission_code IN ('prompt:update', 'workflow:delete', 'system:user:reset')",
                Integer.class)).isEqualTo(3);
    }

    @Test
    void existingSeededTenantAdminHoldsTheBusinessWritePermissions() {
        // 库里的存量租户管理员角色：迁移之后应持有业务模块的写权限（开发库由 Flyway 执行 V62）
        List<String> expected = List.of("prompt:update", "workflow:publish", "budget:delete",
                "evaluation:delete", "system:user:reset", "system:role:query");
        Integer held = jdbcTemplate.queryForObject(
                "SELECT COUNT(DISTINCT p.permission_code) FROM lumina_role r "
                        + "JOIN lumina_role_permission rp ON rp.role_id = r.role_id "
                        + "JOIN lumina_permission p ON p.permission_id = rp.permission_id "
                        + "WHERE r.role_code = 'TENANT_ADMIN' AND r.deleted = 0 AND r.tenant_id = 1 "
                        + "AND p.permission_code IN ("
                        + String.join(",", expected.stream().map(c -> "?").toList()) + ")",
                Integer.class, expected.toArray());

        assertThat(held).as("种子租户管理员应持有全部 %d 个抽样的新增写权限", expected.size()).isEqualTo(expected.size());
    }
}
