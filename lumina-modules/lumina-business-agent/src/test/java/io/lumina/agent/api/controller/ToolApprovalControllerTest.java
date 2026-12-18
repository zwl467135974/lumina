package io.lumina.agent.api.controller;

import io.lumina.agent.service.ToolApprovalService;
import io.lumina.common.annotation.RequirePermission;
import io.lumina.framework.audit.annotation.Audit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.lang.reflect.Method;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * ToolApprovalController 单元测试
 *
 * <p>验证端点委托给服务层，以及授权入口的接线：接口只要求 agent:execute（发起人本人即可调用），
 * 决定操作写审计。
 *
 * @author Lumina Team
 * @since 3.15.0
 */
@ExtendWith(MockitoExtension.class)
class ToolApprovalControllerTest {

    private static final String APPROVAL_ID = "appr-01";

    @Mock
    private ToolApprovalService toolApprovalService;

    @InjectMocks
    private ToolApprovalController controller;

    @Test
    void decideDelegatesToServiceAndReturnsOutcome() {
        when(toolApprovalService.decide(APPROVAL_ID, true)).thenReturn(true);

        assertThat(controller.decideApproval(APPROVAL_ID, true).getData()).isTrue();

        when(toolApprovalService.decide(APPROVAL_ID, false)).thenReturn(false);
        assertThat(controller.decideApproval(APPROVAL_ID, false).getData()).isFalse();
    }

    @Test
    void unknownApprovalReturnsFalseWithoutThrowing() {
        assertThat(controller.decideApproval("no-such", true).getData()).isFalse();
    }

    @Test
    void endpointRequiresOnlyExecutePermissionAndIsAudited() throws Exception {
        RequirePermission permission = ToolApprovalController.class.getAnnotation(RequirePermission.class);
        assertThat(permission.value()).containsExactly("agent:execute");

        // 路径必须在 /api 前缀下：网关路由、前端代理、登录上下文拦截器都只覆盖 /api/**
        org.springframework.web.bind.annotation.RequestMapping mapping =
                ToolApprovalController.class.getAnnotation(org.springframework.web.bind.annotation.RequestMapping.class);
        assertThat(mapping.value()).containsExactly("/api/v1/agents/tools/approvals");

        Method decide = ToolApprovalController.class.getMethod("decideApproval", String.class, boolean.class);
        Audit audit = decide.getAnnotation(Audit.class);
        assertThat(audit.module()).isEqualTo("tool_approval");
        assertThat(audit.action()).isEqualTo("UPDATE");
    }

    @Test
    void decideDoesNotBypassService() {
        controller.decideApproval(APPROVAL_ID, true);

        verify(toolApprovalService).decide(APPROVAL_ID, true);
        verify(toolApprovalService, never()).settleExpired(APPROVAL_ID);
    }
}
