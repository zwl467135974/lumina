package io.lumina.agent.api.controller;

import io.lumina.agent.api.dto.PolicyCompileDTO;
import io.lumina.agent.api.dto.PolicyDecideDTO;
import io.lumina.agent.api.dto.PolicyRuleDTO;
import io.lumina.agent.api.vo.PolicyRuleVO;
import io.lumina.agent.api.vo.PolicyWithheldVO;
import io.lumina.agent.policy.PolicyRuleCompiler;
import io.lumina.agent.service.PolicyRuleService;
import io.lumina.agent.service.PolicyWithheldService;
import io.lumina.common.annotation.RequirePermission;
import io.lumina.common.core.ErrorCode;
import io.lumina.common.core.PageResult;
import io.lumina.common.exception.BusinessException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.web.bind.annotation.RequestMapping;

import java.util.Arrays;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * PolicyController 单元测试（D6）
 *
 * <p>端点委托给服务；权限按端点分开：看规则 system:policy、改规则与编译 system:policy:manage、
 * 复核 system:policy:review、属主取回（agent:execute / agent:list / system:policy:review）。
 * 编译的模型调用失败翻译成 400。
 *
 * @author Lumina Team
 * @since 3.15.0
 */
@ExtendWith(MockitoExtension.class)
class PolicyControllerTest {

    @Mock
    private PolicyRuleService policyRuleService;

    @Mock
    private PolicyWithheldService policyWithheldService;

    @InjectMocks
    private PolicyController controller;

    private static RequirePermission permissionOf(String method) throws Exception {
        return Arrays.stream(PolicyController.class.getDeclaredMethods())
                .filter(m -> m.getName().equals(method))
                .findFirst().orElseThrow()
                .getAnnotation(RequirePermission.class);
    }

    @Test
    void ruleEndpointsDelegateToTheService() {
        PageResult<PolicyRuleVO> page = new PageResult<>();
        when(policyRuleService.page(eq("REDACT_OUTPUT"), eq(true), eq("手机"), eq(1), eq(10))).thenReturn(page);
        assertThat(controller.pageRules("REDACT_OUTPUT", true, "手机", 1, 10).getData()).isSameAs(page);

        PolicyRuleVO vo = new PolicyRuleVO();
        PolicyRuleDTO dto = new PolicyRuleDTO();
        when(policyRuleService.create(dto)).thenReturn(vo);
        assertThat(controller.createRule(dto).getData()).isSameAs(vo);
        when(policyRuleService.update(3L, dto)).thenReturn(vo);
        assertThat(controller.updateRule(3L, dto).getData()).isSameAs(vo);

        controller.deleteRule(3L);
        verify(policyRuleService).delete(3L);
    }

    @Test
    void compileReturnsDraftsAndWarningsAndTranslatesModelFailuresToBadRequest() {
        PolicyRuleCompiler.CompileResult result = new PolicyRuleCompiler.CompileResult(
                List.of(new PolicyRuleCompiler.Draft("手机号脱敏", null, "REDACT_OUTPUT", "PII", "PHONE", null)),
                List.of("一条被丢弃"));
        when(policyRuleService.compile("不要输出手机号")).thenReturn(result);

        PolicyCompileDTO dto = new PolicyCompileDTO();
        dto.setText("不要输出手机号");
        var data = controller.compileRules(dto).getData();
        assertThat(data.getDrafts()).hasSize(1);
        assertThat(data.getDrafts().get(0).patternType()).isEqualTo("PII");
        assertThat(data.getWarnings()).containsExactly("一条被丢弃");

        when(policyRuleService.compile("坏的")).thenThrow(new IllegalStateException("模型不可用"));
        PolicyCompileDTO bad = new PolicyCompileDTO();
        bad.setText("坏的");
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> controller.compileRules(bad))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("策略编译失败");
    }

    @Test
    void withheldEndpointsDelegateToTheService() {
        PageResult<PolicyWithheldVO> page = new PageResult<>();
        when(policyWithheldService.page("PENDING", 1, 10)).thenReturn(page);
        assertThat(controller.pageWithheld("PENDING", 1, 10).getData()).isSameAs(page);

        PolicyWithheldVO detail = new PolicyWithheldVO();
        when(policyWithheldService.detail("review-1")).thenReturn(detail);
        assertThat(controller.withheldDetail("review-1").getData()).isSameAs(detail);

        when(policyWithheldService.decide("review-1", true, "ok")).thenReturn(detail);
        PolicyDecideDTO decide = new PolicyDecideDTO();
        decide.setApproved(true);
        decide.setComment("ok");
        assertThat(controller.decideWithheld("review-1", decide).getData()).isSameAs(detail);

        when(policyWithheldService.mine(20)).thenReturn(List.of());
        assertThat(controller.myWithheld(20).getData()).isEmpty();
        when(policyWithheldService.content("review-1")).thenReturn(detail);
        assertThat(controller.withheldContent("review-1").getData()).isSameAs(detail);
    }

    @Test
    void endpointsDeclarePerEndpointPermissionsUnderThePolicyPrefix() throws Exception {
        RequestMapping mapping = PolicyController.class.getAnnotation(RequestMapping.class);
        assertThat(mapping.value()).containsExactly("/api/v1/policy");

        assertThat(permissionOf("pageRules").value()).containsExactly("system:policy");
        for (String manage : List.of("createRule", "updateRule", "deleteRule", "compileRules")) {
            assertThat(permissionOf(manage).value()).as(manage).containsExactly("system:policy:manage");
        }
        for (String review : List.of("pageWithheld", "withheldDetail", "decideWithheld")) {
            assertThat(permissionOf(review).value()).as(review).containsExactly("system:policy:review");
        }
        assertThat(permissionOf("myWithheld").value()).contains("agent:execute", "system:policy:review");
        assertThat(permissionOf("withheldContent").value()).contains("agent:execute", "system:policy:review");
        assertThat(ErrorCode.FORBIDDEN.getCode()).isNotZero();
    }
}
