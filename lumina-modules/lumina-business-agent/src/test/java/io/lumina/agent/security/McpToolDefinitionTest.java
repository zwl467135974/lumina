package io.lumina.agent.security;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.lumina.agent.mcp.server.LuminaMcpTool;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.beans.factory.config.BeanDefinition;
import org.springframework.context.annotation.ClassPathScanningCandidateComponentProvider;
import org.springframework.core.type.filter.AnnotationTypeFilter;
import org.springframework.stereotype.Component;

import java.lang.reflect.Constructor;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * MCP 工具定义回归测试
 *
 * <p>MCP 服务端不走 Spring MVC，{@code ControllerPermissionTest} 的权限扫描与权限拦截器都覆盖不到它，
 * 所以这里对全部 {@link LuminaMcpTool} 做同样的对账：每个工具都声明权限、只读提示与权限层级一致、
 * 入参 Schema 是合法的 object。新增工具漏了任何一项，这里会先红。
 *
 * @author Lumina Team
 * @since 3.15.0
 */
class McpToolDefinitionTest {

    private static final String TOOL_PACKAGE = "io.lumina.agent.mcp.server.tool";

    private static final Pattern NAME = Pattern.compile("lumina_[a-z][a-z0-9_]*");

    private static final Set<String> EXECUTE_SUFFIXES = Set.of(":execute");

    /**
     * 包里全部工具的实现实例（依赖用 Mockito 占位——这里只读定义，不执行）
     */
    static List<LuminaMcpTool> allTools() {
        ClassPathScanningCandidateComponentProvider scanner = new ClassPathScanningCandidateComponentProvider(false);
        scanner.addIncludeFilter(new AnnotationTypeFilter(Component.class));
        List<LuminaMcpTool> tools = new ArrayList<>();
        for (BeanDefinition definition : scanner.findCandidateComponents(TOOL_PACKAGE)) {
            tools.add(instantiate(load(definition.getBeanClassName())));
        }
        tools.sort(Comparator.comparing(LuminaMcpTool::name));
        return tools;
    }

    @Test
    void everyToolDeclaresAPermissionAndAUniqueProtocolName() {
        List<LuminaMcpTool> tools = allTools();
        assertThat(tools).as("扫描到的工具数量异常，classpath 可能有问题").hasSizeGreaterThanOrEqualTo(6);

        Set<String> names = new HashSet<>();
        for (LuminaMcpTool tool : tools) {
            assertThat(tool.name()).as("%s 的工具名", tool.getClass().getSimpleName()).matches(NAME);
            assertThat(names.add(tool.name())).as("工具名重复: %s", tool.name()).isTrue();
            assertThat(tool.title()).isNotBlank();
            assertThat(tool.description()).isNotBlank();
            String[] permissions = tool.requiredPermissions();
            assertThat(permissions).as("%s 必须声明权限；确实只要认证即可的，需在工具类注释里写明理由",
                    tool.name()).isNotEmpty();
            assertThat(new HashSet<>(Arrays.asList(permissions))).as("%s 的权限码重复", tool.name())
                    .hasSameSizeAs(permissions);
        }
    }

    @Test
    void readOnlyHintsMatchThePermissionLevel() {
        for (LuminaMcpTool tool : allTools()) {
            List<String> permissions = Arrays.asList(tool.requiredPermissions());
            if (tool.readOnly()) {
                // 只读工具只应要求查看类权限；唯一的例外是发现类工具同时接受执行权限（能执行者必须能发现）
                for (String permission : permissions) {
                    boolean readCode = isReadCode(permission);
                    boolean pairedWithList = EXECUTE_SUFFIXES.stream()
                            .anyMatch(suffix -> permission.endsWith(suffix)
                                    && permissions.contains(permission.replaceAll(":execute$", ":list")));
                    assertThat(readCode || pairedWithList)
                            .as("%s 标了 readOnlyHint，却要求非查看类权限 %s", tool.name(), permission).isTrue();
                }
                assertThat(tool.destructive()).as("%s 只读工具不能标 destructiveHint", tool.name()).isFalse();
                assertThat(tool.idempotent()).as("%s 只读工具应标 idempotentHint", tool.name()).isTrue();
                assertThat(tool.audited()).as("%s 只读工具不写审计", tool.name()).isFalse();
            } else {
                assertThat(permissions).as("%s 会改变状态，必须要求至少一个非查看类权限", tool.name())
                        .anyMatch(permission -> !isReadCode(permission));
                assertThat(tool.idempotent()).as("%s 会改变状态，不应标 idempotentHint", tool.name()).isFalse();
                assertThat(tool.audited()).as("%s 会改变状态，必须写审计", tool.name()).isTrue();
                if (tool.destructive()) {
                    assertThat(tool.description()).as("%s 标了 destructiveHint，描述里要让客户端模型知道可能有副作用",
                            tool.name()).contains("may");
                }
            }
        }
    }

    @Test
    void everyInputSchemaIsAClosedObject() throws Exception {
        ObjectMapper mapper = new ObjectMapper();
        for (LuminaMcpTool tool : allTools()) {
            JsonNode schema = mapper.readTree(tool.inputSchema());
            assertThat(schema.path("type").asText()).as("%s 的 inputSchema 类型", tool.name()).isEqualTo("object");
            assertThat(schema.path("additionalProperties").asBoolean(true))
                    .as("%s 的 inputSchema 必须关闭额外属性，避免客户端塞进未声明的参数", tool.name()).isFalse();
            assertThat(schema.path("properties").isObject()).as("%s 缺少 properties", tool.name()).isTrue();
            Set<String> declared = new TreeSet<>();
            schema.path("properties").fieldNames().forEachRemaining(declared::add);
            for (JsonNode required : schema.path("required")) {
                assertThat(declared).as("%s 的 required 引用了未声明的参数 %s", tool.name(), required.asText())
                        .contains(required.asText());
            }
            for (JsonNode property : schema.path("properties")) {
                assertThat(property.path("type").asText()).as("%s 参数缺少类型", tool.name()).isNotBlank();
            }
        }
    }

    @Test
    void theCatalogCoversTheFourAssetClassesOfTheRoadmap() {
        assertThat(allTools()).extracting(LuminaMcpTool::name)
                .contains("lumina_execute_agent", "lumina_run_workflow", "lumina_search_knowledge",
                        "lumina_list_skills", "lumina_list_agents", "lumina_list_workflows");
    }

    /** 页面级的查看权限码（与 ControllerPermissionTest 同口径） */
    private static boolean isReadCode(String code) {
        return code.endsWith(":list") || code.endsWith(":view");
    }

    private static Class<?> load(String name) {
        try {
            return Class.forName(name);
        } catch (ClassNotFoundException e) {
            throw new IllegalStateException(e);
        }
    }

    private static LuminaMcpTool instantiate(Class<?> type) {
        try {
            Constructor<?> constructor = type.getDeclaredConstructors()[0];
            Object[] dependencies = Arrays.stream(constructor.getParameterTypes())
                    .map(parameter -> parameter.isPrimitive() ? defaultOf(parameter) : Mockito.mock(parameter))
                    .toArray();
            return (LuminaMcpTool) constructor.newInstance(dependencies);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("无法实例化 MCP 工具 " + type.getName(), e);
        }
    }

    private static Object defaultOf(Class<?> primitive) {
        if (primitive == boolean.class) {
            return false;
        }
        if (primitive == long.class) {
            return 0L;
        }
        if (primitive == int.class) {
            return 0;
        }
        throw new IllegalStateException("不支持的原始类型参数: " + primitive);
    }
}
