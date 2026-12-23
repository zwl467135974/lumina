package io.lumina.agent.service.impl;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.conditions.Wrapper;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import io.lumina.agent.api.vo.PolicyWithheldVO;
import io.lumina.agent.infrastructure.entity.PolicyWithheldDO;
import io.lumina.agent.infrastructure.mapper.PolicyWithheldMapper;
import io.lumina.agent.policy.PolicyContext;
import io.lumina.agent.policy.PolicyEffect;
import io.lumina.agent.policy.PolicyPatternType;
import io.lumina.agent.policy.PolicyRule;
import io.lumina.common.core.BaseContext;
import io.lumina.common.core.ErrorCode;
import io.lumina.common.exception.BusinessException;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 扣留复核服务单元测试（D6 suppressOutput）
 *
 * <p>固定住：扣留台账写入带租户 / 属主 / Trace 并截断超长原文；复核决定是乐观更新（已处理过的报冲突）；
 * 属主只在复核通过后能取回原文，复核人随时可看，陌生人 403。
 *
 * @author Lumina Team
 * @since 3.15.0
 */
class PolicyWithheldServiceImplTest {

    private PolicyWithheldMapper mapper;
    private PolicyWithheldServiceImpl service;

    @BeforeEach
    void setUp() {
        MybatisConfiguration config = new MybatisConfiguration();
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(config, ""), PolicyWithheldDO.class);
        mapper = Mockito.mock(PolicyWithheldMapper.class);
        service = new PolicyWithheldServiceImpl(mapper);
        BaseContext.setTenantId(7L);
        BaseContext.setUserId(42L);
    }

    @AfterEach
    void tearDown() {
        BaseContext.clear();
    }

    private static PolicyRule suppressRule() {
        return PolicyRule.of(5L, 7L, "扣留规则", null, PolicyEffect.SUPPRESS_OUTPUT, PolicyPatternType.KEYWORD,
                "WITHHOLD", null, null, null, true, 1);
    }

    private static PolicyWithheldDO row(String status, Long userId) {
        PolicyWithheldDO row = new PolicyWithheldDO();
        row.setTenantId(7L);
        row.setReviewId("review-1");
        row.setAgentId(9L);
        row.setUserId(userId);
        row.setRuleId(5L);
        row.setRuleName("扣留规则");
        row.setReason("命中扣留规则「扣留规则」");
        row.setContent("完整原文 WITHHOLD");
        row.setStatus(status);
        return row;
    }

    @Test
    void recordStoresTenantOwnerTraceAndTruncatesOversizedContent() {
        ReflectionTestUtils.setField(service, "maxContentChars", 100);
        String big = "x".repeat(300);

        String reviewId = service.record(suppressRule(), big, new PolicyContext(9L, "conv-1", 43L, "trace-1"));

        assertThat(reviewId).isNotBlank();
        ArgumentCaptor<PolicyWithheldDO> captor = ArgumentCaptor.forClass(PolicyWithheldDO.class);
        verify(mapper).insertWithheld(captor.capture());
        PolicyWithheldDO saved = captor.getValue();
        assertThat(saved.getTenantId()).isEqualTo(7L);
        assertThat(saved.getUserId()).isEqualTo(43L);
        assertThat(saved.getTraceUuid()).isEqualTo("trace-1");
        assertThat(saved.getConversationUuid()).isEqualTo("conv-1");
        assertThat(saved.getAgentId()).isEqualTo(9L);
        assertThat(saved.getRuleId()).isEqualTo(5L);
        assertThat(saved.getRuleName()).isEqualTo("扣留规则");
        assertThat(saved.getStatus()).isEqualTo("PENDING");
        assertThat(saved.getReviewId()).isEqualTo(reviewId);
        assertThat(saved.getContent()).hasSize(100).endsWith("…（内容超长已截断）");
    }

    @Test
    @SuppressWarnings("unchecked")
    void decideIsAnOptimisticTransitionAndReturnsTheReloadedRecord() {
        when(mapper.selectOne(any(Wrapper.class))).thenReturn(row("PENDING", 42L), row("APPROVED", 42L));
        when(mapper.decide(eq("review-1"), eq(7L), eq("APPROVED"), eq(42L), eq("看过了"), any())).thenReturn(1);

        PolicyWithheldVO vo = service.decide("review-1", true, "看过了");

        assertThat(vo.getStatus()).isEqualTo("APPROVED");
        assertThat(vo.getContent()).isEqualTo("完整原文 WITHHOLD");
        verify(mapper).decide(eq("review-1"), eq(7L), eq("APPROVED"), eq(42L), eq("看过了"), any());
    }

    @Test
    @SuppressWarnings("unchecked")
    void decidingAnAlreadyDecidedRecordIsAConflict() {
        when(mapper.selectOne(any(Wrapper.class))).thenReturn(row("PENDING", 42L));
        when(mapper.decide(anyString(), any(), anyString(), any(), any(), any())).thenReturn(0);

        assertThatThrownBy(() -> service.decide("review-1", false, null))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("已经处理过");
    }

    @Test
    @SuppressWarnings("unchecked")
    void ownerCanOnlyReadTheContentAfterApproval() {
        when(mapper.selectOne(any(Wrapper.class))).thenReturn(row("PENDING", 42L));
        assertThatThrownBy(() -> service.content("review-1"))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("还没有复核通过");

        when(mapper.selectOne(any(Wrapper.class))).thenReturn(row("APPROVED", 42L));
        assertThat(service.content("review-1").getContent()).isEqualTo("完整原文 WITHHOLD");
    }

    @Test
    @SuppressWarnings("unchecked")
    void reviewerCanReadTheContentAtAnyTimeAndAStrangerIsForbidden() {
        when(mapper.selectOne(any(Wrapper.class))).thenReturn(row("PENDING", 42L));
        BaseContext.setUserId(99L);
        assertThatThrownBy(() -> service.content("review-1"))
                .isInstanceOf(BusinessException.class)
                .extracting("code").isEqualTo(ErrorCode.FORBIDDEN.getCode());

        BaseContext.setPermissions(new String[]{"system:policy:review"});
        assertThat(service.content("review-1").getContent()).isEqualTo("完整原文 WITHHOLD");
    }

    @Test
    @SuppressWarnings("unchecked")
    void mineReturnsOnlyOwnRecordsAndContentOnlyWhenApproved() {
        PolicyWithheldDO pending = row("PENDING", 42L);
        pending.setReviewId("review-p");
        PolicyWithheldDO approved = row("APPROVED", 42L);
        approved.setReviewId("review-a");
        when(mapper.selectList(any(Wrapper.class))).thenReturn(List.of(pending, approved));

        List<PolicyWithheldVO> mine = service.mine(10);

        assertThat(mine).hasSize(2);
        assertThat(mine.get(0).getContent()).isNull();
        assertThat(mine.get(0).getContentPreview()).contains("完整原文");
        assertThat(mine.get(1).getContent()).isEqualTo("完整原文 WITHHOLD");
    }

    @Test
    @SuppressWarnings("unchecked")
    void detailIncludesContentAndUnknownReviewIdIsNotFound() {
        when(mapper.selectOne(any(Wrapper.class))).thenReturn(row("PENDING", 42L));
        assertThat(service.detail("review-1").getContent()).isEqualTo("完整原文 WITHHOLD");

        when(mapper.selectOne(any(Wrapper.class))).thenReturn(null);
        assertThatThrownBy(() -> service.detail("review-x"))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("不存在");
        verify(mapper, never()).insertWithheld(any());
    }
}
