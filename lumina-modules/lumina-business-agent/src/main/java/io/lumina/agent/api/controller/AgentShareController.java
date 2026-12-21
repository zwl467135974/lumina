package io.lumina.agent.api.controller;

import io.lumina.agent.api.dto.CreateAgentShareDTO;
import io.lumina.agent.api.dto.UpdateAgentShareDTO;
import io.lumina.agent.api.vo.AgentShareVO;
import io.lumina.agent.service.AgentShareService;
import io.lumina.common.annotation.RequirePermission;
import io.lumina.common.core.R;
import io.lumina.framework.audit.annotation.Audit;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * Agent 公开分享管理 Controller
 *
 * <p>分享管理属于 Agent 编辑操作，统一要求 {@code agent:update} 权限（令牌是 bearer 凭据，
 * 只读用户不应看到）；公开访问端点见 {@link PublicShareController}。
 *
 * @author Lumina Team
 * @since 3.15.0
 */
@Slf4j
@Tag(name = "Agent 公开分享", description = "生成公开对话页 / iframe 嵌入链接（凭 token 匿名访问）")
@RestController
@RequestMapping("/api/v1/agents/{agentId}/shares")
@RequirePermission("agent:update")
@Validated
@RequiredArgsConstructor
public class AgentShareController {

    private final AgentShareService agentShareService;

    @Operation(summary = "分享列表")
    @GetMapping
    public R<List<AgentShareVO>> list(@PathVariable("agentId") Long agentId) {
        return R.success(agentShareService.listShares(agentId));
    }

    @Audit(module = "agent_share", action = "CREATE", description = "创建Agent分享")
    @Operation(summary = "创建分享")
    @PostMapping
    public R<AgentShareVO> create(@PathVariable("agentId") Long agentId,
                                  @Valid @RequestBody CreateAgentShareDTO dto) {
        log.info("创建 Agent 分享: agentId={}, name={}", agentId, dto.getName());
        return R.success(agentShareService.createShare(agentId, dto));
    }

    @Audit(module = "agent_share", action = "UPDATE", description = "更新Agent分享")
    @Operation(summary = "更新分享")
    @PutMapping("/{shareId}")
    public R<AgentShareVO> update(@PathVariable("agentId") Long agentId,
                                  @PathVariable("shareId") Long shareId,
                                  @Valid @RequestBody UpdateAgentShareDTO dto) {
        log.info("更新 Agent 分享: agentId={}, shareId={}", agentId, shareId);
        return R.success(agentShareService.updateShare(agentId, shareId, dto));
    }

    @Audit(module = "agent_share", action = "DELETE", description = "删除Agent分享")
    @Operation(summary = "删除分享")
    @DeleteMapping("/{shareId}")
    public R<Void> delete(@PathVariable("agentId") Long agentId,
                          @PathVariable("shareId") Long shareId) {
        log.info("删除 Agent 分享: agentId={}, shareId={}", agentId, shareId);
        agentShareService.deleteShare(agentId, shareId);
        return R.success();
    }

    @Audit(module = "agent_share", action = "UPDATE", description = "重置Agent分享令牌")
    @Operation(summary = "重置分享令牌（旧链接立即失效）")
    @PostMapping("/{shareId}/rotate")
    public R<AgentShareVO> rotate(@PathVariable("agentId") Long agentId,
                                  @PathVariable("shareId") Long shareId) {
        log.info("重置 Agent 分享令牌: agentId={}, shareId={}", agentId, shareId);
        return R.success(agentShareService.rotateToken(agentId, shareId));
    }
}
