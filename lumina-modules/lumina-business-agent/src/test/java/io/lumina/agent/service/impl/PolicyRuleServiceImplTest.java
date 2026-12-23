package io.lumina.agent.service.impl;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import io.lumina.agent.api.dto.PolicyRuleDTO;
import io.lumina.agent.infrastructure.entity.PolicyRuleDO;
import io.lumina.agent.infrastructure.mapper.PolicyRuleMapper;
import io.lumina.agent.policy.PolicyEffect;
import io.lumina.agent.policy.PolicyRule;
import io.lumina.agent.policy.PolicyRuleCompiler;
import io.lumina.common.core.BaseContext;
import io.lumina.common.exception.BusinessException;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 策略规则服务单元测试（D6）
 *
 * <p>固定住：落库前统一校验（坏效果 / 坏正则进不了库）；新建带租户与创建人；运行时读取跳过存坏了的存量行；
 * 删不存在的规则报 404。
 *
 * @author Lumina Team
 * @since 3.15.0
 */
class PolicyRuleServiceImplTest {

    private PolicyRuleMapper mapper;
    private PolicyRuleCompiler compiler;
    private PolicyRuleServiceImpl service;

    @BeforeEach
    void setUp() {
        MybatisConfiguration config = new MybatisConfiguration();
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(config, ""), PolicyRuleDO.class);
        mapper = Mockito.mock(PolicyRuleMapper.class);
        compiler = Mockito.mock(PolicyRuleCompiler.class);
        service = new PolicyRuleServiceImpl(mapper, compiler);
        BaseContext.setTenantId(7L);
        BaseContext.setUserId(42L);
    }

    @AfterEach
    void tearDown() {
        BaseContext.clear();
    }

    private static PolicyRuleDTO dto(String effect, String patternType, String pattern) {
        PolicyRuleDTO dto = new PolicyRuleDTO();
        dto.setName("规则");
        dto.setEffect(effect);
        dto.setPatternType(patternType);
        dto.setPattern(pattern);
        return dto;
    }

    private static PolicyRuleDO row(long id, String effect, String patternType, String pattern) {
        PolicyRuleDO row = new PolicyRuleDO();
        row.setId(id);
        row.setTenantId(7L);
        row.setName("r" + id);
        row.setEffect(effect);
        row.setPatternType(patternType);
        row.setPattern(pattern);
        row.setEnabled(1);
        row.setSortOrder((int) id);
        row.setDeleted(0);
        return row;
    }

    @Test
    void createValidatesAndStoresTenantAndCreator() {
        when(mapper.insert(any(PolicyRuleDO.class))).thenAnswer(inv -> {
            ((PolicyRuleDO) inv.getArgument(0)).setId(1L);
            return 1;
        });

        service.create(dto("redactOutput", "keyword", "Project-X"));

        ArgumentCaptor<PolicyRuleDO> captor = ArgumentCaptor.forClass(PolicyRuleDO.class);
        verify(mapper).insert(captor.capture());
        PolicyRuleDO saved = captor.getValue();
        assertThat(saved.getTenantId()).isEqualTo(7L);
        assertThat(saved.getCreateBy()).isEqualTo(42L);
        assertThat(saved.getEffect()).isEqualTo("REDACT_OUTPUT");
        assertThat(saved.getPatternType()).isEqualTo("KEYWORD");
        assertThat(saved.getEnabled()).isEqualTo(1);
        assertThat(saved.getDeleted()).isZero();
    }

    @Test
    void invalidEffectPatternTypeOrRegexIsRejectedWithBadRequest() {
        assertThatThrownBy(() -> service.create(dto("NOPE", "KEYWORD", "x")))
                .isInstanceOf(BusinessException.class).hasMessageContaining("不支持的策略效果");
        assertThatThrownBy(() -> service.create(dto("REDACT_OUTPUT", "NOPE", "x")))
                .isInstanceOf(BusinessException.class).hasMessageContaining("不支持的匹配方式");
        assertThatThrownBy(() -> service.create(dto("REDACT_OUTPUT", "REGEX", "([")))
                .isInstanceOf(BusinessException.class).hasMessageContaining("无法编译");
        verify(mapper, Mockito.never()).insert(any(PolicyRuleDO.class));
    }

    @Test
    void enabledForMapsRowsAndSkipsBrokenOnes() {
        when(mapper.selectEnabled(7L, 9L)).thenReturn(List.of(
                row(1, "REDACT_OUTPUT", "PII", "PHONE"),
                row(2, "REDACT_OUTPUT", "REGEX", "(["),
                row(3, "SUPPRESS_OUTPUT", "KEYWORD", "WITHHOLD")));

        List<PolicyRule> rules = service.enabledFor(7L, 9L);

        assertThat(rules).hasSize(2);
        assertThat(rules.get(0).getEffect()).isEqualTo(PolicyEffect.REDACT_OUTPUT);
        assertThat(rules.get(1).getName()).isEqualTo("r3");
    }

    @Test
    void deleteOnAMissingRuleIsNotFound() {
        when(mapper.selectById(99L)).thenReturn(null);

        assertThatThrownBy(() -> service.delete(99L))
                .isInstanceOf(BusinessException.class).hasMessageContaining("不存在");
    }

    @Test
    void compileDelegatesToTheCompiler() {
        PolicyRuleCompiler.CompileResult result = new PolicyRuleCompiler.CompileResult(List.of(), List.of("w"));
        when(compiler.compile("不要输出手机号")).thenReturn(result);

        assertThat(service.compile("不要输出手机号")).isSameAs(result);
    }
}
