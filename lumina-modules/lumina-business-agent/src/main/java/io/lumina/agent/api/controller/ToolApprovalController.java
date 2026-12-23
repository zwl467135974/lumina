package io.lumina.agent.api.controller;

import io.lumina.agent.api.vo.ToolApprovalVO;
import io.lumina.agent.service.ToolApprovalService;
import io.lumina.common.annotation.RequirePermission;
import io.lumina.common.core.PageResult;
import io.lumina.common.core.ErrorCode;
import io.lumina.common.core.R;
import io.lumina.common.exception.BusinessException;
import io.lumina.framework.audit.annotation.Audit;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDateTime;

/**
 * 工具调用审批控制器
 *
 * <p>发起调用的用户本人，或拥有 {@code agent:tool-approval} 的审批人，
 * 通过此端点对高危工具调用做出 allow-once 决定。接口只要求 {@code agent:execute}
 * （租户普通用户默认拥有），"发起人或审批人"的判定在服务层完成。
 *
 * <p>路径（v3.15.0 迁移）：原 {@code /agents/tools/approvals} 不在 {@code /api} 前缀下，
 * 既不在网关路由与前端代理范围内，也不经过初始化登录上下文的拦截器，从未真正可用。
 *
 * @author Lumina Team
 * @since 3.11.0
 */
@Slf4j
@RestController
@RequestMapping("/api/v1/agents/tools/approvals")
@Validated
@RequiredArgsConstructor
@RequirePermission("agent:execute")
public class ToolApprovalController {

    private final ToolApprovalService toolApprovalService;

    /**
     * 处理一条待审批的工具调用
     *
     * @param approvalId 审批 ID（通知中携带）
     * @param approved   true=本次放行（allow-once）；false=拒绝
     * @return true=本次决定生效；false=审批不存在或已处理/超时
     */
    @Audit(module = "tool_approval", action = "UPDATE", description = "处理工具调用审批")
    @PostMapping("/{approvalId}")
    public R<Boolean> decideApproval(@PathVariable("approvalId") String approvalId,
                                     @RequestParam("approved") boolean approved) {
        boolean handled = toolApprovalService.decide(approvalId, approved);
        if (!handled) {
            log.warn("审批处理失败（不存在或已处理/超时）: approvalId={}, approved={}", approvalId, approved);
        }
        return R.success(handled);
    }

    /**
     * 分页查询审批记录（台账：发起、原因、参数预览、最终由谁在何时批准 / 拒绝 / 超时）
     *
     * <p>审批记录含参数预览与发起人，只对持有 {@code agent:tool-approval} 的审批人 / 管理员开放。
     */
    @GetMapping
    @RequirePermission("agent:tool-approval")
    @Operation(summary = "分页查询工具审批记录")
    public R<PageResult<ToolApprovalVO>> listApprovals(
            @RequestParam(required = false) String status,
            @RequestParam(required = false) String toolName,
            @RequestParam(required = false) Long agentId,
            @RequestParam(required = false) String traceUuid,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) LocalDateTime startTime,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) LocalDateTime endTime,
            @RequestParam(defaultValue = "1") @Min(1) Integer pageNum,
            @RequestParam(defaultValue = "20") @Min(1) @Max(200) Integer pageSize) {
        return R.success(toolApprovalService.listApprovals(status, toolName, agentId, traceUuid,
                startTime, endTime, pageNum, pageSize));
    }

    /**
     * 查询一条审批记录；不存在或跨租户返回 404（不泄露存在性）
     */
    @GetMapping("/{approvalId}")
    @RequirePermission("agent:tool-approval")
    @Operation(summary = "查询工具审批记录详情")
    public R<ToolApprovalVO> getApproval(@PathVariable("approvalId") String approvalId) {
        ToolApprovalVO approval = toolApprovalService.getApproval(approvalId);
        if (approval == null) {
            throw new BusinessException(ErrorCode.NOT_FOUND, "审批记录不存在");
        }
        return R.success(approval);
    }
}
