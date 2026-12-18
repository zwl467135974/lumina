package io.lumina.agent.api.controller;

import io.lumina.agent.service.ToolApprovalService;
import io.lumina.common.annotation.RequirePermission;
import io.lumina.common.core.R;
import io.lumina.framework.audit.annotation.Audit;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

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
}
