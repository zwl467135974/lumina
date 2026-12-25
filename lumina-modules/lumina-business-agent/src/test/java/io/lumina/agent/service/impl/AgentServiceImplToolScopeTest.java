package io.lumina.agent.service.impl;

import io.lumina.agent.model.AgentConfig;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * D5 权限范围收窄工具白名单
 *
 * <p>固定住：实际工具集 = 配置工具 ∩ 权限范围；而空白名单在引擎里的含义是"全部已发现工具"，
 * 所以收窄的结果永远不能是空列表——没配白名单的 Agent 按权限范围收窄，交集为空就是"一个工具都不要"。
 *
 * @author Lumina Team
 * @since 3.15.0
 */
class AgentServiceImplToolScopeTest {

    @Test
    void scopeNarrowsConfiguredTools() {
        List<String> effective = AgentServiceImpl.narrowToolsByScope(
                List.of("util.search", " util.write ", "util.search", "util.delete"),
                Set.of("util.search", "util.write"));

        assertThat(effective).containsExactly("util.search", "util.write");
    }

    @Test
    void noToolsSentinelSurvivesNarrowing() {
        List<String> effective = AgentServiceImpl.narrowToolsByScope(
                List.of(" none "), Set.of("util.search", "util.write"));

        // 不能变成空列表：空列表在引擎里是"全部工具"
        assertThat(effective).containsExactly(" none ");
        assertThat(AgentConfig.ToolConfig.isNoTools(effective)).isTrue();
    }

    @Test
    void anAgentWithoutAWhitelistIsNarrowedToTheScope() {
        // 没配白名单 = 全部工具：交集就是权限范围本身（顺序固定，工具注册顺序可复现）
        List<String> effective = AgentServiceImpl.narrowToolsByScope(
                List.of(), Set.of("util.getCurrentTime", "util.calculate"));

        assertThat(effective).containsExactly("util.calculate", "util.getCurrentTime");
    }

    @Test
    void anEmptyIntersectionMeansNoToolsAtAll() {
        // 配了白名单但与权限范围没有交集：不能落成空列表（那是"全部工具"），要写成显式的"不要工具"
        List<String> effective = AgentServiceImpl.narrowToolsByScope(
                List.of("util.search", "util.write"), Set.of("util.delete"));

        assertThat(effective).containsExactly("none");
        assertThat(AgentConfig.ToolConfig.isNoTools(effective)).isTrue();
    }

    @Test
    void aScopeOfNoneDisablesToolsForAnAgentWithoutAWhitelist() {
        List<String> effective = AgentServiceImpl.narrowToolsByScope(List.of(), Set.of("none"));

        assertThat(AgentConfig.ToolConfig.isNoTools(effective)).isTrue();
    }

    @Test
    void scopeTextIsParsedIntoTrimmedDistinctNames() {
        assertThat(AgentServiceImpl.parsePermissionScope(" util.search, util.write ,,util.search " ))
                .containsExactlyInAnyOrder("util.search", "util.write");
        assertThat(AgentServiceImpl.parsePermissionScope(null)).isEmpty();
        assertThat(AgentServiceImpl.parsePermissionScope("   ")).isEmpty();
        // 只有分隔符：一个有效工具名都没有，调用方按"不额外限制"处理
        assertThat(AgentServiceImpl.parsePermissionScope(" , ")).isEmpty();
    }

    @Test
    void sentinelIsRecognizedOnlyWhenAlone() {
        assertThat(AgentConfig.ToolConfig.isNoTools(null)).isFalse();
        assertThat(AgentConfig.ToolConfig.isNoTools(List.of())).isFalse();
        assertThat(AgentConfig.ToolConfig.isNoTools(List.of("None"))).isTrue();
        assertThat(AgentConfig.ToolConfig.isNoTools(List.of(" none "))).isTrue();
        assertThat(AgentConfig.ToolConfig.isNoTools(List.of("none", "util.search"))).isFalse();
        assertThat(AgentConfig.ToolConfig.isNoTools(java.util.Collections.singletonList(null))).isFalse();
    }
}
