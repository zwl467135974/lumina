package io.lumina.agent.service.impl;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.conditions.Wrapper;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import io.lumina.agent.api.dto.TraceSampleDTO;
import io.lumina.agent.api.dto.TraceToDatasetDTO;
import io.lumina.agent.api.vo.AgentTraceVO;
import io.lumina.agent.api.vo.EvalDatasetCaseVO;
import io.lumina.agent.api.vo.TraceSampleVO;
import io.lumina.agent.config.LuminaAgentProperties;
import io.lumina.agent.infrastructure.entity.EvalTraceScoreDO;
import io.lumina.agent.infrastructure.entity.EvaluationDatasetDO;
import io.lumina.agent.infrastructure.mapper.EvalTraceScoreMapper;
import io.lumina.agent.infrastructure.mapper.EvaluationDatasetMapper;
import io.lumina.agent.service.AgentTraceService;
import io.lumina.agent.service.support.InternalLlmClient;
import io.lumina.common.core.BaseContext;
import io.lumina.common.core.ErrorCode;
import io.lumina.common.core.PageResult;
import io.lumina.common.exception.BusinessException;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;

import java.math.BigDecimal;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 轨迹抽样评分实现单元测试（D3）
 *
 * <p>固定住评审解析（1-5 分归一化成 0..1、越界钳制、缺分数报错）、抽样去重（已评过 / 无输出跳过）、
 * 首条失败直接报错、以及 bad case 转数据集（YAML 追加、case_count 更新、重复转换冲突）。
 *
 * @author Lumina Team
 * @since 3.15.0
 */
class TraceScoreServiceImplTest {

    private EvalTraceScoreMapper scoreMapper;
    private AgentTraceService agentTraceService;
    private EvaluationDatasetMapper datasetMapper;
    private InternalLlmClient llmClient;
    private TraceScoreServiceImpl service;

    @BeforeEach
    void setUp() {
        MybatisConfiguration config = new MybatisConfiguration();
        MapperBuilderAssistant assistant = new MapperBuilderAssistant(config, "");
        TableInfoHelper.initTableInfo(assistant, EvalTraceScoreDO.class);
        scoreMapper = Mockito.mock(EvalTraceScoreMapper.class);
        agentTraceService = Mockito.mock(AgentTraceService.class);
        datasetMapper = Mockito.mock(EvaluationDatasetMapper.class);
        llmClient = Mockito.mock(InternalLlmClient.class);
        service = new TraceScoreServiceImpl(scoreMapper, agentTraceService, datasetMapper, llmClient,
                new LuminaAgentProperties());
        BaseContext.setTenantId(1L);
        BaseContext.setUserId(10L);
    }

    @AfterEach
    void tearDown() {
        BaseContext.clear();
    }

    private static AgentTraceVO trace(String uuid, String input, String output) {
        AgentTraceVO vo = new AgentTraceVO();
        vo.setTraceUuid(uuid);
        vo.setAgentId(2L);
        vo.setAgentName("客服助手");
        vo.setInputText(input);
        vo.setOutputText(output);
        vo.setStatus("SUCCESS");
        return vo;
    }

    private static PageResult<AgentTraceVO> pageOf(AgentTraceVO... traces) {
        PageResult<AgentTraceVO> page = new PageResult<>();
        page.setList(List.of(traces));
        page.setTotal((long) traces.length);
        return page;
    }

    private void stubJudge(String text) {
        when(llmClient.complete(any())).thenReturn(new InternalLlmClient.Result(text, 10, 5, 15, 100));
    }

    @Test
    void parseJudgeNormalizesTheOneToFiveScaleIntoZeroToOne() {
        var parsed = TraceScoreServiceImpl.parseJudge("分数：4.5\n理由：回答完整，略啰嗦");

        assertThat(parsed.score()).isEqualTo(0.875);
        assertThat(parsed.reason()).isEqualTo("分数：4.5\n理由：回答完整，略啰嗦");
    }

    @Test
    void parseJudgeClampsOutOfRangeScoresAndAcceptsHalfWidthColon() {
        assertThat(TraceScoreServiceImpl.parseJudge("分数: 9").score()).isEqualTo(1.0);
        assertThat(TraceScoreServiceImpl.parseJudge("分数：0").score()).isEqualTo(0.0);
        assertThat(TraceScoreServiceImpl.parseJudge("分数：1").score()).isEqualTo(0.0);
    }

    @Test
    void parseJudgeRejectsEmptyOrScorelessOutput() {
        assertThatThrownBy(() -> TraceScoreServiceImpl.parseJudge(null))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("没有返回内容");
        assertThatThrownBy(() -> TraceScoreServiceImpl.parseJudge("我觉得还行"))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("没有给出分数");
    }

    @Test
    void sampleJudgesUnscoredTracesAndSkipsScoredOrEmptyOnes() {
        AgentTraceVO fresh = trace("uuid-fresh-1111", "怎么退款", "请在订单页申请退款");
        AgentTraceVO scored = trace("uuid-scored-2222", "你好", "你好");
        AgentTraceVO empty = trace("uuid-empty-3333", "你好", "");
        when(agentTraceService.list(eq(2L), isNull(), eq(1), eq(20)))
                .thenReturn(pageOf(scored, empty, fresh));
        EvalTraceScoreDO existing = new EvalTraceScoreDO();
        existing.setTraceUuid("uuid-scored-2222");
        when(scoreMapper.selectList(any(Wrapper.class))).thenReturn(List.of(existing));
        stubJudge("分数：4\n理由：准确");
        when(scoreMapper.insert(any(EvalTraceScoreDO.class))).thenReturn(1);

        TraceSampleDTO dto = new TraceSampleDTO();
        dto.setAgentId(2L);
        TraceSampleVO result = service.sample(dto);

        assertThat(result.getSampled()).isEqualTo(1);
        assertThat(result.getSkipped()).isEqualTo(2);
        assertThat(result.getFailed()).isZero();
        assertThat(result.getScores()).hasSize(1);
        assertThat(result.getScores().get(0).getTraceUuid()).isEqualTo("uuid-fresh-1111");
        assertThat(result.getScores().get(0).getScore()).isEqualByComparingTo("0.75");
        assertThat(result.getScores().get(0).getPassed()).isTrue();
        assertThat(result.getScores().get(0).getJudgeModel()).isEqualTo("qwen-plus");

        ArgumentCaptor<EvalTraceScoreDO> captor = ArgumentCaptor.forClass(EvalTraceScoreDO.class);
        verify(scoreMapper).insert(captor.capture());
        EvalTraceScoreDO saved = captor.getValue();
        assertThat(saved.getTenantId()).isEqualTo(1L);
        assertThat(saved.getCreateBy()).isEqualTo(10L);
        assertThat(saved.getInputText()).isEqualTo("怎么退款");
        assertThat(saved.getOutputText()).isEqualTo("请在订单页申请退款");
        assertThat(saved.getPassed()).isEqualTo(1);
        assertThat(saved.getReason()).contains("准确");
    }

    @Test
    void sampleStopsAtTheLimitAndOnlyFailedFiltersFailedTraces() {
        AgentTraceVO t1 = trace("uuid-1-aaaa", "a", "b");
        AgentTraceVO t2 = trace("uuid-2-bbbb", "c", "d");
        when(agentTraceService.list(eq(null), eq("FAILED"), eq(1), eq(20))).thenReturn(pageOf(t1, t2));
        when(scoreMapper.selectList(any(Wrapper.class))).thenReturn(List.of());
        stubJudge("分数：2\n理由：失败");
        when(scoreMapper.insert(any(EvalTraceScoreDO.class))).thenReturn(1);

        TraceSampleDTO dto = new TraceSampleDTO();
        dto.setOnlyFailed(true);
        dto.setLimit(1);
        TraceSampleVO result = service.sample(dto);

        assertThat(result.getSampled()).isEqualTo(1);
        verify(llmClient, times(1)).complete(any());
        verify(agentTraceService).list(isNull(), eq("FAILED"), eq(1), eq(20));
        ArgumentCaptor<EvalTraceScoreDO> captor = ArgumentCaptor.forClass(EvalTraceScoreDO.class);
        verify(scoreMapper).insert(captor.capture());
        assertThat(captor.getValue().getPassed()).isZero();
        assertThat(captor.getValue().getScore()).isEqualByComparingTo("0.25");
    }

    @Test
    void sampleSkipsInternalLlmTracesSuchAsTheComplexityRouter() {
        AgentTraceVO internal = trace("uuid-router-9999", "[complexity-router] 判断复杂度", "SIMPLE");
        internal.setAgentType(InternalLlmClient.AGENT_TYPE);
        AgentTraceVO real = trace("uuid-real-1111", "怎么退款", "请在订单页申请退款");
        when(agentTraceService.list(any(), any(), eq(1), eq(20))).thenReturn(pageOf(internal, real));
        when(scoreMapper.selectList(any(Wrapper.class))).thenReturn(List.of());
        stubJudge("分数：5\n理由：好");
        when(scoreMapper.insert(any(EvalTraceScoreDO.class))).thenReturn(1);

        TraceSampleVO result = service.sample(new TraceSampleDTO());

        assertThat(result.getSampled()).isEqualTo(1);
        assertThat(result.getSkipped()).isEqualTo(1);
        assertThat(result.getScores().get(0).getTraceUuid()).isEqualTo("uuid-real-1111");
        verify(llmClient, times(1)).complete(any());
    }

    @Test
    void sampleReportsTheFirstJudgeFailureInsteadOfReturningZeroScores() {
        when(agentTraceService.list(any(), any(), eq(1), eq(20)))
                .thenReturn(pageOf(trace("uuid-fresh-1111", "怎么退款", "不知道")));
        when(scoreMapper.selectList(any(Wrapper.class))).thenReturn(List.of());
        when(llmClient.complete(any())).thenThrow(new IllegalStateException("未配置模型 API Key"));

        assertThatThrownBy(() -> service.sample(new TraceSampleDTO()))
                .isInstanceOf(BusinessException.class).hasMessageContaining("轨迹评审调用失败").hasMessageContaining("API Key");
        verify(scoreMapper, never()).insert(any(EvalTraceScoreDO.class));
    }

    @Test
    void sampleSkipsLaterJudgeFailuresAndCountsThem() {
        when(agentTraceService.list(any(), any(), eq(1), eq(20)))
                .thenReturn(pageOf(trace("uuid-1-aaaa", "a", "b"), trace("uuid-2-bbbb", "c", "d")));
        when(scoreMapper.selectList(any(Wrapper.class))).thenReturn(List.of());
        when(llmClient.complete(any()))
                .thenReturn(new InternalLlmClient.Result("分数：5\n理由：好", 1, 1, 2, 1))
                .thenThrow(new IllegalStateException("超时"));
        when(scoreMapper.insert(any(EvalTraceScoreDO.class))).thenReturn(1);

        TraceSampleVO result = service.sample(new TraceSampleDTO());

        assertThat(result.getSampled()).isEqualTo(1);
        assertThat(result.getFailed()).isEqualTo(1);
        assertThat(result.getScores()).hasSize(1);
    }

    @Test
    void pageMapsRowsAndFiltersByPassed() {
        EvalTraceScoreDO row = new EvalTraceScoreDO();
        row.setId(5L);
        row.setTraceUuid("uuid-1-aaaa");
        row.setScore(new BigDecimal("0.75"));
        row.setPassed(1);
        row.setReason("好");
        Page<EvalTraceScoreDO> page = new Page<>(1, 10);
        page.setRecords(List.of(row));
        page.setTotal(1);
        when(scoreMapper.selectPage(any(), any(Wrapper.class))).thenReturn(page);

        PageResult<io.lumina.agent.api.vo.TraceScoreVO> result = service.page(2L, true, 1, 10);

        assertThat(result.getTotal()).isEqualTo(1L);
        assertThat(result.getList()).hasSize(1);
        assertThat(result.getList().get(0).getPassed()).isTrue();
        assertThat(result.getList().get(0).getScore()).isEqualByComparingTo("0.75");
        assertThat(ErrorCode.NOT_FOUND.getCode()).isNotZero();
    }

    @Test
    void toDatasetAppendsTheCaseToTheYamlAndUpdatesTheCaseCount() {
        EvalTraceScoreDO score = new EvalTraceScoreDO();
        score.setId(8L);
        score.setTenantId(1L);
        score.setTraceUuid("abcd1234-5678-90ab-cdef");
        score.setInputText("帮我查订单 123");
        EvaluationDatasetDO dataset = new EvaluationDatasetDO();
        dataset.setId(3L);
        dataset.setTenantId(1L);
        dataset.setName("客服基础集");
        dataset.setCasesYaml("""
                cases:
                - id: case-1
                  input: 你好
                  expected: 你好呀
                  category: greet
                """);
        dataset.setCaseCount(1);
        when(scoreMapper.selectById(8L)).thenReturn(score);
        when(datasetMapper.selectById(3L)).thenReturn(dataset);

        TraceToDatasetDTO dto = new TraceToDatasetDTO();
        dto.setDatasetId(3L);
        dto.setExpected("订单 123 已发货");
        EvalDatasetCaseVO vo = service.toDataset(8L, dto);

        assertThat(vo.getDatasetId()).isEqualTo(3L);
        assertThat(vo.getCaseId()).isEqualTo("trace-abcd1234");
        assertThat(vo.getCaseCount()).isEqualTo(2);
        ArgumentCaptor<EvaluationDatasetDO> captor = ArgumentCaptor.forClass(EvaluationDatasetDO.class);
        verify(datasetMapper).updateById(captor.capture());
        EvaluationDatasetDO updated = captor.getValue();
        assertThat(updated.getCaseCount()).isEqualTo(2);
        assertThat(updated.getCasesYaml())
                .contains("case-1").contains("你好呀")
                .contains("trace-abcd1234").contains("帮我查订单 123").contains("订单 123 已发货")
                .contains("bad_case").contains("trace_score").contains("abcd1234-5678-90ab-cdef");
    }

    @Test
    void toDatasetRejectsDuplicatesMissingScoresAndForeignDatasets() {
        EvalTraceScoreDO score = new EvalTraceScoreDO();
        score.setId(8L);
        score.setTenantId(1L);
        score.setTraceUuid("abcd1234-5678");
        score.setInputText("问题");
        EvaluationDatasetDO dataset = new EvaluationDatasetDO();
        dataset.setId(3L);
        dataset.setTenantId(1L);
        dataset.setCasesYaml("cases:\n- id: trace-abcd1234\n  input: x\n  expected: y\n");
        when(scoreMapper.selectById(8L)).thenReturn(score);
        when(datasetMapper.selectById(3L)).thenReturn(dataset);

        TraceToDatasetDTO dto = new TraceToDatasetDTO();
        dto.setDatasetId(3L);
        dto.setExpected("期望");
        assertThatThrownBy(() -> service.toDataset(8L, dto))
                .isInstanceOf(BusinessException.class).hasMessageContaining("已经转成过");

        when(scoreMapper.selectById(99L)).thenReturn(null);
        assertThatThrownBy(() -> service.toDataset(99L, dto))
                .isInstanceOf(BusinessException.class).hasMessageContaining("轨迹评分不存在");

        EvaluationDatasetDO foreign = new EvaluationDatasetDO();
        foreign.setId(4L);
        foreign.setTenantId(2L);
        when(datasetMapper.selectById(4L)).thenReturn(foreign);
        dto.setDatasetId(4L);
        assertThatThrownBy(() -> service.toDataset(8L, dto))
                .isInstanceOf(BusinessException.class).hasMessageContaining("数据集不存在");
        verify(datasetMapper, never()).updateById(any(EvaluationDatasetDO.class));
    }
}
