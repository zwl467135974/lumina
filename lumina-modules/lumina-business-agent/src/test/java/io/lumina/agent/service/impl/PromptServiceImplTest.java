package io.lumina.agent.service.impl;

import io.lumina.agent.api.dto.PromptDTO;
import io.lumina.agent.infrastructure.entity.PromptDO;
import io.lumina.agent.infrastructure.mapper.PromptMapper;
import io.lumina.common.core.BaseContext;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * PromptServiceImpl 单元测试
 *
 * @author Lumina Team
 * @since 2.0.0
 */
@ExtendWith(MockitoExtension.class)
class PromptServiceImplTest {

    @InjectMocks
    private PromptServiceImpl promptService;

    @Mock
    private PromptMapper promptMapper;

    @AfterEach
    void tearDown() {
        BaseContext.clear();
    }

    @Test
    void getActiveFallsBackToGlobalPrompt() {
        BaseContext.setTenantId(1L);
        PromptDO globalPrompt = new PromptDO();
        globalPrompt.setName("react");
        globalPrompt.setTenantId(0L);
        globalPrompt.setContent("global prompt");

        when(promptMapper.selectList(any()))
                .thenReturn(java.util.List.of())
                .thenReturn(java.util.List.of(globalPrompt));

        PromptDO result = promptService.getActive("react");

        assertThat(result).isSameAs(globalPrompt);
        verify(promptMapper, times(2)).selectList(any());
    }

    @Test
    void getActivePrefersTenantPrompt() {
        BaseContext.setTenantId(1L);
        PromptDO tenantPrompt = new PromptDO();
        tenantPrompt.setName("react");
        tenantPrompt.setTenantId(1L);
        tenantPrompt.setContent("tenant prompt");

        when(promptMapper.selectList(any())).thenReturn(java.util.List.of(tenantPrompt));

        PromptDO result = promptService.getActive("react");

        assertThat(result).isSameAs(tenantPrompt);
        verify(promptMapper, times(1)).selectList(any());
    }

    @Test
    void getActiveTakesTheFirstOneWhenDuplicatedInsteadOfFailing() {
        // 查询不再写 LIMIT 1 + selectOne：生效版本多出一条时取第一条，执行不因此失败
        BaseContext.setTenantId(1L);
        PromptDO first = new PromptDO();
        PromptDO second = new PromptDO();
        when(promptMapper.selectList(any())).thenReturn(java.util.List.of(first, second));

        assertThat(promptService.getActive("react")).isSameAs(first);
    }

    @Test
    void createContinuesTheVersionNumberAfterDeletedVersions() {
        BaseContext.setTenantId(1L);
        // 同名 Prompt 曾经有过 v3（已删除）：唯一键 (name, version) 不看删除标记，重建时要落到 v4
        when(promptMapper.selectMaxVersionIncludingDeleted("react")).thenReturn(3);

        PromptDO result = promptService.create(promptDto("react"));

        assertThat(result.getVersion()).isEqualTo(4);
    }

    @Test
    void aNewVersionSkipsDeletedVersions() {
        BaseContext.setTenantId(1L);
        PromptDO v2 = new PromptDO();
        v2.setId(11L);
        v2.setName("react");
        v2.setVersion(2);
        v2.setTenantId(1L);
        v2.setIsDeleted(0);
        when(promptMapper.selectById(11L)).thenReturn(v2);
        // v3 被删掉以后从 v2 新建版本：不能撞回 v3
        when(promptMapper.selectMaxVersionIncludingDeleted("react")).thenReturn(3);

        PromptDO result = promptService.newVersion(11L, promptDto("react"));

        assertThat(result.getVersion()).isEqualTo(4);
        assertThat(result.getName()).isEqualTo("react");
    }

    private static PromptDTO promptDto(String name) {
        PromptDTO dto = new PromptDTO();
        dto.setName(name);
        dto.setContent("content");
        return dto;
    }
}
