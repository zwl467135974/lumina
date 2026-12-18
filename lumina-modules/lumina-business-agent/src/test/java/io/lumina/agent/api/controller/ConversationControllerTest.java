package io.lumina.agent.api.controller;

import io.lumina.agent.api.dto.SteeringMessageDTO;
import io.lumina.agent.config.LuminaAgentProperties;
import io.lumina.agent.infrastructure.entity.ConversationDO;
import io.lumina.agent.service.ConversationService;
import io.lumina.agent.steering.SteeringMessageStore;
import io.lumina.common.core.ErrorCode;
import io.lumina.common.core.R;
import io.lumina.common.exception.BusinessException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * ConversationController 单元测试
 *
 * <p>验证转向消息接口的访问控制：先经会话服务的租户与属主校验，通过才入队。
 *
 * @author Lumina Team
 * @since 3.15.0
 */
@ExtendWith(MockitoExtension.class)
class ConversationControllerTest {

    private static final String CONVERSATION_ID = "conv-0d5f3c2a-steering";

    @Mock
    private ConversationService conversationService;

    @Mock
    private SteeringMessageStore steeringMessageStore;

    @Mock
    private LuminaAgentProperties agentProperties;

    @InjectMocks
    private ConversationController controller;

    @Test
    void steerOffersMessageAfterAccessCheck() {
        when(agentProperties.getSteering()).thenReturn(steeringConfig(true));
        when(conversationService.getByUuid(CONVERSATION_ID)).thenReturn(new ConversationDO());

        R<Void> result = controller.steer(CONVERSATION_ID, steeringDto("先查资料再动手"));

        assertThat(result.isSuccess()).isTrue();
        verify(steeringMessageStore).offer(CONVERSATION_ID, "先查资料再动手");
    }

    @Test
    void steerRejectsWhenConversationNotAccessible() {
        when(agentProperties.getSteering()).thenReturn(steeringConfig(true));
        when(conversationService.getByUuid(CONVERSATION_ID))
                .thenThrow(new BusinessException(ErrorCode.FORBIDDEN));

        assertThatThrownBy(() -> controller.steer(CONVERSATION_ID, steeringDto("越权投递")))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining(ErrorCode.FORBIDDEN.getMessage());

        verify(steeringMessageStore, never()).offer(anyString(), anyString());
    }

    @Test
    void steerFailsWithoutAccessCheckWhenDisabled() {
        when(agentProperties.getSteering()).thenReturn(steeringConfig(false));

        R<Void> result = controller.steer(CONVERSATION_ID, steeringDto("任意消息"));

        assertThat(result.isSuccess()).isFalse();
        verify(conversationService, never()).getByUuid(anyString());
        verify(steeringMessageStore, never()).offer(anyString(), anyString());
    }

    private SteeringMessageDTO steeringDto(String message) {
        SteeringMessageDTO dto = new SteeringMessageDTO();
        dto.setMessage(message);
        return dto;
    }

    private LuminaAgentProperties.SteeringConfig steeringConfig(boolean enabled) {
        LuminaAgentProperties.SteeringConfig config = new LuminaAgentProperties.SteeringConfig();
        config.setEnabled(enabled);
        return config;
    }
}
