package io.lumina.agent.manager;

import io.lumina.agent.plugin.Namespace;
import io.lumina.agent.tool.ToolDefinition;
import io.lumina.agent.tool.ToolNamespace;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.context.ApplicationContext;

import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

/**
 * 工具管理器的注册表语义：来源、同名覆盖 / 露出、变化通知、分类视图
 */
class EnhancedToolManagerRegistryTest {

    private EnhancedToolManager manager;

    private final List<Namespace.Change<ToolDefinition>> changes = new ArrayList<>();

    @BeforeEach
    void setUp() {
        manager = new EnhancedToolManager(mock(ApplicationContext.class));
        manager.registry().addListener(changes::add);
    }

    private static ToolDefinition def(String name, String category) {
        return ToolDefinition.create(name, "工具 " + name, category, params -> "ok");
    }

    @Test
    void registrationRecordsItsSource() {
        manager.registerToolDefinition(def("util.a", "util"), ToolNamespace.ANNOTATION_SCAN_SOURCE);
        manager.registerToolDefinition(def("mcp__srv__echo", "mcp.srv"), "mcp:srv");
        // 未标明来源的登记记为 api
        manager.registerToolDefinition(def("util.plain", "util"));

        // 条目按键名排序：mcp__srv__echo < util.a < util.plain
        assertThat(manager.registry().entries()).extracting(Namespace.Entry::key)
                .containsExactly("mcp__srv__echo", "util.a", "util.plain");
        assertThat(manager.registry().entries()).extracting(Namespace.Entry::source)
                .containsExactly("mcp:srv", ToolNamespace.ANNOTATION_SCAN_SOURCE, ToolNamespace.API_SOURCE);
        assertThat(manager.registry().name()).isEqualTo(ToolNamespace.NAME);
    }

    @Test
    void sameNameRegisteredTwiceTakesTheLatestAndDisposingItResurfacesTheEarlier() {
        ToolDefinition first = def("util.a", "util");
        ToolDefinition second = def("util.a", "other");
        assertThat(manager.registerToolDefinition(first, "one")).isNotNull();
        io.lumina.agent.plugin.Disposable newer = manager.registerToolDefinition(second, "two");

        assertThat(manager.getToolDefinition("util.a")).isSameAs(second);
        assertThat(manager.getToolsByCategory("other")).containsExactly("util.a");
        assertThat(manager.getToolsByCategory("util")).isEmpty();

        newer.dispose();

        assertThat(manager.getToolDefinition("util.a")).isSameAs(first);
        assertThat(manager.getToolsByCategory("util")).containsExactly("util.a");
    }

    @Test
    void registeringAndRemovingToolsNotifiesListeners() {
        manager.registerTool("util.a", "描述", "util", params -> "ok");

        assertThat(changes).extracting(Namespace.Change::type).containsExactly(Namespace.ChangeType.ADDED);

        manager.removeTool("util.a");

        assertThat(changes).extracting(Namespace.Change::type)
                .containsExactly(Namespace.ChangeType.ADDED, Namespace.ChangeType.REMOVED);
        assertThat(changes.get(1).source()).isEqualTo(ToolNamespace.API_SOURCE);
        assertThat(manager.hasTool("util.a")).isFalse();
    }

    @Test
    void removeToolClearsEveryRegistrationOfTheName() {
        manager.registerToolDefinition(def("util.a", "util"), "one");
        manager.registerToolDefinition(def("util.a", "util"), "two");

        manager.removeTool("util.a");

        assertThat(manager.getToolDefinition("util.a")).isNull();
        assertThat(manager.getAllToolNames()).isEmpty();
        assertThat(manager.registry().size()).isZero();
    }

    @Test
    void listingsAreSnapshotsSortedByName() {
        manager.registerTool("util.zeta", "描述", "util", params -> "ok");
        manager.registerTool("util.alpha", "描述", "util", params -> "ok");

        assertThat(manager.getAllToolNames()).containsExactly("util.alpha", "util.zeta");
        assertThat(manager.getAllTools()).extracting(ToolDefinition::getName)
                .containsExactly("util.alpha", "util.zeta");
        assertThat(manager.getAllCategories()).containsExactly("util");

        // 改动返回的集合不影响注册表
        manager.getAllToolNames().clear();
        assertThat(manager.hasTool("util.alpha")).isTrue();
    }

    @Test
    void simpleRegisterToolWrapsTheObjectAsATool() {
        Object raw = new Object();

        manager.registerTool("util.raw", raw);

        assertThat(manager.getTool("util.raw")).isNotNull();
        assertThat(manager.hasTool("util.raw")).isTrue();
        assertThat(manager.getToolDefinition("util.raw").getCategory()).isEqualTo("default");
    }
}
