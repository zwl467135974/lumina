package io.lumina.agent.api.controller;

import io.lumina.common.annotation.RequirePermission;
import io.lumina.agent.api.dto.CreateAgentTriggerDTO;
import io.lumina.agent.api.vo.AgentTriggerVO;
import io.lumina.agent.service.AgentTriggerService;
import io.lumina.common.core.PageResult;
import io.lumina.common.core.R;
import io.lumina.framework.audit.annotation.Audit;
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
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;
import io.swagger.v3.oas.annotations.tags.Tag;
import io.swagger.v3.oas.annotations.Operation;

/**
 * Agent 触发器 Controller
 *
 * <p>定时（CRON）与 Webhook 两类触发器的管理入口；Webhook 的入站回调在 {@link WebhookTriggerController}（匿名，凭签名）。
 * 密钥明文只在创建与轮换的响应里出现一次，日志不输出。
 *
 * @author Lumina Team
 * @since 3.5.0
 */
@Slf4j
@Tag(name = "Agent 触发器", description = "Agent 触发器（定时 / Webhook）：创建/暂停/恢复/手动触发/轮换 Webhook 密钥与地址")
@RestController
@RequirePermission("agent:trigger")
@RequestMapping("/api/v1/agents/triggers")
@Validated
@RequiredArgsConstructor
public class AgentTriggerController {

    private final AgentTriggerService agentTriggerService;

    /**
     * 创建触发器
     */
    @Operation(summary = "创建触发器（triggerType：CRON 定时 / WEBHOOK 入站回调）")
    @PostMapping
    @Audit(module = "agent_trigger", action = "CREATE", description = "创建触发器")
    public R<AgentTriggerVO> createTrigger(@Valid @RequestBody CreateAgentTriggerDTO dto) {
        log.info("创建触发器: name={}, type={}, agentId={}, cron={}",
                dto.getName(), dto.getTriggerType(), dto.getAgentId(), dto.getCronExpr());
        return R.success(agentTriggerService.createTrigger(dto));
    }

    /**
     * 分页查询当前租户的触发器列表
     */
    @Operation(summary = "分页查询触发器列表")
    @GetMapping
    public R<PageResult<AgentTriggerVO>> pageTriggers(
            @RequestParam(value = "pageNum", defaultValue = "1") int pageNum,
            @RequestParam(value = "pageSize", defaultValue = "20") int pageSize) {
        return R.success(agentTriggerService.pageTriggers(pageNum, pageSize));
    }

    /**
     * 查询触发器详情
     */
    @Operation(summary = "查询触发器详情")
    @GetMapping("/{id}")
    public R<AgentTriggerVO> getTrigger(@PathVariable("id") Long id) {
        return R.success(agentTriggerService.getTrigger(id));
    }

    /**
     * 删除触发器
     */
    @Operation(summary = "删除触发器")
    @DeleteMapping("/{id}")
    @Audit(module = "agent_trigger", action = "DELETE", description = "删除触发器", targetIdParam = "id")
    public R<Void> deleteTrigger(@PathVariable("id") Long id) {
        log.info("删除触发器: id={}", id);
        agentTriggerService.deleteTrigger(id);
        return R.success();
    }

    /**
     * 暂停触发器
     */
    @Operation(summary = "暂停触发器")
    @PutMapping("/{id}/pause")
    @Audit(module = "agent_trigger", action = "UPDATE", description = "暂停触发器", targetIdParam = "id")
    public R<Void> pause(@PathVariable("id") Long id) {
        log.info("暂停触发器: id={}", id);
        agentTriggerService.pause(id);
        return R.success();
    }

    /**
     * 恢复触发器（重算下次触发时间）
     */
    @Operation(summary = "恢复触发器")
    @PutMapping("/{id}/resume")
    @Audit(module = "agent_trigger", action = "UPDATE", description = "恢复触发器", targetIdParam = "id")
    public R<Void> resume(@PathVariable("id") Long id) {
        log.info("恢复触发器: id={}", id);
        agentTriggerService.resume(id);
        return R.success();
    }

    /**
     * 手动立即触发一次
     */
    @Operation(summary = "手动立即触发一次")
    @PostMapping("/{id}/trigger-now")
    @Audit(module = "agent_trigger", action = "EXECUTE", description = "手动触发触发器", targetIdParam = "id")
    public R<Map<String, Boolean>> triggerNow(@PathVariable("id") Long id) {
        log.info("手动触发触发器: id={}", id);
        return R.success(Map.of("submitted", agentTriggerService.triggerNow(id)));
    }

    /**
     * 轮换 Webhook 签名密钥（新密钥明文只在本次响应里出现；旧密钥立即失效）
     */
    @Operation(summary = "轮换 Webhook 签名密钥")
    @PostMapping("/{id}/webhook-secret/rotate")
    @Audit(module = "agent_trigger", action = "UPDATE", description = "轮换 Webhook 签名密钥", targetIdParam = "id")
    public R<AgentTriggerVO> rotateWebhookSecret(@PathVariable("id") Long id) {
        log.info("轮换 Webhook 签名密钥: id={}", id);
        return R.success(agentTriggerService.rotateWebhookSecret(id));
    }

    /**
     * 轮换 Webhook 地址标识（旧地址立即 404）
     */
    @Operation(summary = "轮换 Webhook 地址标识")
    @PostMapping("/{id}/webhook-token/rotate")
    @Audit(module = "agent_trigger", action = "UPDATE", description = "轮换 Webhook 地址标识", targetIdParam = "id")
    public R<AgentTriggerVO> rotateWebhookToken(@PathVariable("id") Long id) {
        log.info("轮换 Webhook 地址标识: id={}", id);
        return R.success(agentTriggerService.rotateWebhookToken(id));
    }
}
