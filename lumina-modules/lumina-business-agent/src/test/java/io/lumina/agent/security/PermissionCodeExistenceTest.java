package io.lumina.agent.security;

import io.lumina.agent.BaseIntegrationTest;
import io.lumina.agent.mcp.server.LuminaMcpTool;
import io.lumina.common.annotation.RequirePermission;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.config.BeanDefinition;
import org.springframework.context.annotation.ClassPathScanningCandidateComponentProvider;
import org.springframework.core.annotation.AnnotatedElementUtils;
import org.springframework.core.type.filter.AnnotationTypeFilter;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import javax.sql.DataSource;
import java.lang.reflect.AnnotatedElement;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 注解引用的权限码必须存在于权限表
 *
 * <p>注解里写了一个权限表里没有的权限码，等于把端点变成"仅超级管理员"——角色管理页面里
 * 根本勾不到这个权限，谁也无法被授权。v3.15 扩大拦截范围时就撞上了两个：
 * {@code system:menu:list}（所有租户角色的侧边栏只剩仪表盘）与 {@code system:audit:list}；
 * base 模块另有 17 个历史遗留，已由 V62 补齐。
 *
 * @author Lumina Team
 * @since 3.15.0
 */
class PermissionCodeExistenceTest extends BaseIntegrationTest {

    private static final List<String> CONTROLLER_PACKAGES = List.of(
            "io.lumina.agent.api.controller",
            "io.lumina.base.api.controller",
            "io.lumina.notification.api.controller");

    @Autowired
    private DataSource dataSource;

    private static String[] permissionCodes(AnnotatedElement element) {
        RequirePermission annotation = AnnotatedElementUtils.findMergedAnnotation(element, RequirePermission.class);
        return annotation != null ? annotation.value() : new String[0];
    }

    @Test
    void everyPermissionCodeUsedByControllersExistsInThePermissionTable() {
        Set<String> used = new TreeSet<>();
        for (String pkg : CONTROLLER_PACKAGES) {
            ClassPathScanningCandidateComponentProvider scanner = new ClassPathScanningCandidateComponentProvider(false);
            scanner.addIncludeFilter(new AnnotationTypeFilter(RestController.class));
            for (BeanDefinition definition : scanner.findCandidateComponents(pkg)) {
                Class<?> controller;
                try {
                    controller = Class.forName(definition.getBeanClassName());
                } catch (ClassNotFoundException e) {
                    throw new IllegalStateException(e);
                }
                used.addAll(Arrays.asList(permissionCodes(controller)));
                for (Method method : controller.getDeclaredMethods()) {
                    if (Modifier.isPublic(method.getModifiers())
                            && AnnotatedElementUtils.hasAnnotation(method, RequestMapping.class)) {
                        used.addAll(Arrays.asList(permissionCodes(method)));
                    }
                }
            }
        }

        JdbcTemplate jdbcTemplate = new JdbcTemplate(dataSource);
        Set<String> existing = new LinkedHashSet<>(jdbcTemplate.queryForList(
                "SELECT permission_code FROM lumina_permission WHERE deleted = 0", String.class));
        Set<String> missing = new TreeSet<>(used);
        missing.removeAll(existing);

        assertThat(used).as("扫描到的权限码数量异常，classpath 可能有问题").hasSizeGreaterThan(40);
        assertThat(missing)
                .as("注解引用了权限表里不存在的权限码；新权限必须先补种子迁移，再在注解里使用")
                .isEmpty();
    }

    @Test
    void everyPermissionCodeUsedByMcpToolsExistsInThePermissionTable() {
        // MCP 工具不走 @RequirePermission，权限码以字符串声明在工具类里：同样必须能在角色管理里被授权
        Set<String> used = new TreeSet<>();
        for (LuminaMcpTool tool : McpToolDefinitionTest.allTools()) {
            used.addAll(Arrays.asList(tool.requiredPermissions()));
        }

        JdbcTemplate jdbcTemplate = new JdbcTemplate(dataSource);
        Set<String> existing = new LinkedHashSet<>(jdbcTemplate.queryForList(
                "SELECT permission_code FROM lumina_permission WHERE deleted = 0", String.class));
        Set<String> missing = new TreeSet<>(used);
        missing.removeAll(existing);

        assertThat(used).hasSizeGreaterThanOrEqualTo(5);
        assertThat(missing)
                .as("MCP 工具声明了权限表里不存在的权限码（写错了权限码等于把工具变成仅超级管理员可用）")
                .isEmpty();
    }
}
