package io.lumina.agent.api.controller;

import io.lumina.agent.api.dto.AgentIdentityDTO;
import io.lumina.agent.api.dto.CreateAgentCredentialDTO;
import io.lumina.agent.api.vo.AgentCredentialVO;
import io.lumina.agent.api.vo.AgentIdentityVO;
import io.lumina.agent.service.AgentCredentialService;
import io.lumina.agent.service.AgentIdentityService;
import io.lumina.common.annotation.RequirePermission;
import io.lumina.common.core.R;
import io.lumina.framework.audit.annotation.Audit;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * Agent 身份与注册表 Controller（D5）
 *
 * <p>身份/注册表与短期凭据管理：读取身份需 agent:list，变更身份/管理凭据需 agent:update。
 * 凭据明文只在签发响应里返回一次。
 *
 * @author Lumina Team
 * @since 3.15.0
 */
@Slf4j
@Tag(name = "Agent 身份与注册表", description = "Agent 数字员工身份：负责人/用途/权限范围/生命周期与短期可撤销凭据")
@RestController
@RequestMapping("/api/v1/agents/{agentId}")
@Validated
@RequiredArgsConstructor
public class AgentIdentityController {

    private final AgentIdentityService agentIdentityService;

    private final AgentCredentialService agentCredentialService;

    @Operation(summary = "查询 Agent 身份与注册表")
    @GetMapping("/identity")
    @RequirePermission("agent:list")
    public R<AgentIdentityVO> getIdentity(@PathVariable("agentId") Long agentId) {
        return R.success(agentIdentityService.getIdentity(agentId));
    }

    @Audit(module = "agent_identity", action = "UPDATE", description = "更新Agent身份与生命周期")
    @Operation(summary = "更新 Agent 身份与注册表（含生命周期状态迁移）")
    @PutMapping("/identity")
    @RequirePermission("agent:update")
    public R<AgentIdentityVO> updateIdentity(@PathVariable("agentId") Long agentId,
                                             @Valid @RequestBody AgentIdentityDTO dto) {
        log.info("更新 Agent 身份: agentId={}, lifecycleStatus={}", agentId, dto.getLifecycleStatus());
        return R.success(agentIdentityService.updateIdentity(agentId, dto));
    }

    @Operation(summary = "Agent 凭据列表")
    @GetMapping("/credentials")
    @RequirePermission("agent:update")
    public R<List<AgentCredentialVO>> listCredentials(@PathVariable("agentId") Long agentId) {
        return R.success(agentCredentialService.listCredentials(agentId));
    }

    @Audit(module = "agent_identity", action = "CREATE", description = "签发Agent短期凭据")
    @Operation(summary = "签发 Agent 短期凭据（明文只返回一次）")
    @PostMapping("/credentials")
    @RequirePermission("agent:update")
    public R<AgentCredentialVO> issueCredential(@PathVariable("agentId") Long agentId,
                                                @Valid @RequestBody CreateAgentCredentialDTO dto) {
        log.info("签发 Agent 凭据: agentId={}, name={}, ttlSeconds={}",
                agentId, dto.getName(), dto.getTtlSeconds());
        return R.success(agentCredentialService.issueCredential(agentId, dto));
    }

    @Audit(module = "agent_identity", action = "UPDATE", description = "撤销Agent凭据")
    @Operation(summary = "撤销 Agent 凭据（立即生效）")
    @PostMapping("/credentials/{credentialId}/revoke")
    @RequirePermission("agent:update")
    public R<Void> revokeCredential(@PathVariable("agentId") Long agentId,
                                    @PathVariable("credentialId") String credentialId) {
        log.info("撤销 Agent 凭据: agentId={}, credentialId={}", agentId, credentialId);
        agentCredentialService.revokeCredential(agentId, credentialId);
        return R.success();
    }
}
