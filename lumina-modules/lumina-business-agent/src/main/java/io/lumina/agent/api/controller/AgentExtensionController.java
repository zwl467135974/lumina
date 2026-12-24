package io.lumina.agent.api.controller;

import io.lumina.agent.api.vo.ExtensionRegistryVO;
import io.lumina.agent.service.ExtensionRegistryService;
import io.lumina.common.annotation.RequirePermission;
import io.lumina.common.core.R;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 插件注册表 Controller
 *
 * <p>只读总览：已加载的插件，以及工具 / Agent 类型 / 模型提供者三类扩展点的登记情况（每条带来源）。
 *
 * @author Lumina Team
 * @since 3.15.0
 */
@Slf4j
@RestController
@RequirePermission("agent:list")
@RequestMapping("/api/v1/agents/extensions")
@RequiredArgsConstructor
@Validated
@Tag(name = "插件注册表", description = "已加载的插件与扩展点的登记情况")
public class AgentExtensionController {

    private final ExtensionRegistryService extensionRegistryService;

    @GetMapping
    @Operation(summary = "查看插件注册表总览")
    public R<ExtensionRegistryVO> overview() {
        return R.success(extensionRegistryService.overview());
    }
}
