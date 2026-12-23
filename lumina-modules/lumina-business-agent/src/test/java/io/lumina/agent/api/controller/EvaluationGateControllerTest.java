package io.lumina.agent.api.controller;

import io.lumina.agent.api.dto.EvalGateDTO;
import io.lumina.agent.api.dto.TraceSampleDTO;
import io.lumina.agent.api.dto.TraceToDatasetDTO;
import io.lumina.agent.api.vo.EvalDatasetCaseVO;
import io.lumina.agent.api.vo.EvalGateVerdictVO;
import io.lumina.agent.api.vo.EvalGateVO;
import io.lumina.agent.api.vo.TraceSampleVO;
import io.lumina.agent.api.vo.TraceScoreVO;
import io.lumina.agent.service.EvalGateService;
import io.lumina.agent.service.TraceScoreService;
import io.lumina.common.annotation.RequirePermission;
import io.lumina.common.core.PageResult;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.RequestMapping;

import java.util.Arrays;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * EvaluationGateController 单元测试（D3）
 *
 * <p>端点委托给服务；权限沿用评测模块的四个权限码（list / create / delete / run），不另造权限；
 * 路径挂在 /api/v1/evaluations 下（网关路由已覆盖）。
 *
 * @author Lumina Team
 * @since 3.15.0
 */
@ExtendWith(MockitoExtension.class)
class EvaluationGateControllerTest {

    @Mock
    private EvalGateService evalGateService;

    @Mock
    private TraceScoreService traceScoreService;

    @InjectMocks
    private EvaluationGateController controller;

    private static RequirePermission permissionOf(String method) {
        return Arrays.stream(EvaluationGateController.class.getDeclaredMethods())
                .filter(m -> m.getName().equals(method))
                .findFirst().orElseThrow()
                .getAnnotation(RequirePermission.class);
    }

    @Test
    void gateEndpointsDelegateToTheService() {
        List<EvalGateVO> gates = List.of(new EvalGateVO());
        when(evalGateService.list()).thenReturn(gates);
        assertThat(controller.listGates().getData()).isSameAs(gates);

        EvalGateDTO dto = new EvalGateDTO();
        EvalGateVO created = new EvalGateVO();
        when(evalGateService.create(dto)).thenReturn(created);
        assertThat(controller.createGate(dto).getData()).isSameAs(created);

        when(evalGateService.update(3L, dto)).thenReturn(created);
        assertThat(controller.updateGate(3L, dto).getData()).isSameAs(created);

        controller.deleteGate(3L);
        verify(evalGateService).delete(3L);

        EvalGateVerdictVO verdict = new EvalGateVerdictVO();
        when(evalGateService.check(3L, "ci")).thenReturn(verdict);
        assertThat(controller.checkGate(3L, "ci").getData()).isSameAs(verdict);

        PageResult<EvalGateVerdictVO> page = new PageResult<>();
        when(evalGateService.listVerdicts(3L, 1, 10)).thenReturn(page);
        assertThat(controller.listVerdicts(3L, 1, 10).getData()).isSameAs(page);
    }

    @Test
    void traceScoreEndpointsDelegateToTheService() {
        TraceSampleDTO sampleDto = new TraceSampleDTO();
        TraceSampleVO sample = new TraceSampleVO();
        when(traceScoreService.sample(sampleDto)).thenReturn(sample);
        assertThat(controller.sampleTraces(sampleDto).getData()).isSameAs(sample);

        PageResult<TraceScoreVO> page = new PageResult<>();
        when(traceScoreService.page(2L, true, 1, 10)).thenReturn(page);
        assertThat(controller.listTraceScores(2L, true, 1, 10).getData()).isSameAs(page);

        TraceToDatasetDTO toDto = new TraceToDatasetDTO();
        EvalDatasetCaseVO caseVo = new EvalDatasetCaseVO();
        when(traceScoreService.toDataset(8L, toDto)).thenReturn(caseVo);
        assertThat(controller.traceScoreToDataset(8L, toDto).getData()).isSameAs(caseVo);
    }

    @Test
    void endpointsReuseEvaluationPermissionsUnderTheEvaluationsPrefix() {
        RequestMapping mapping = EvaluationGateController.class.getAnnotation(RequestMapping.class);
        assertThat(mapping.value()).containsExactly("/api/v1/evaluations");
        assertThat(EvaluationGateController.class.getAnnotation(Validated.class)).isNotNull();

        assertThat(permissionOf("listGates").value()).containsExactly("evaluation:list");
        assertThat(permissionOf("listVerdicts").value()).containsExactly("evaluation:list");
        assertThat(permissionOf("listTraceScores").value()).containsExactly("evaluation:list");

        assertThat(permissionOf("createGate").value()).containsExactly("evaluation:create");
        assertThat(permissionOf("updateGate").value()).containsExactly("evaluation:create");

        assertThat(permissionOf("deleteGate").value()).containsExactly("evaluation:delete");

        assertThat(permissionOf("checkGate").value()).containsExactly("evaluation:run");
        assertThat(permissionOf("sampleTraces").value()).containsExactly("evaluation:run");
        assertThat(permissionOf("traceScoreToDataset").value()).containsExactly("evaluation:run");
    }
}
