package io.lumina.agent.domain.model;

import io.lumina.common.core.ErrorCode;
import io.lumina.common.exception.BusinessException;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Agent 生命周期领域逻辑测试（D5）
 *
 * @author Lumina Team
 * @since 3.15.0
 */
class AgentLifecycleTest {

    private Agent agent(int status, String lifecycle) {
        Agent agent = new Agent();
        agent.setAgentId(1L);
        agent.setStatus(status);
        agent.setLifecycleStatus(lifecycle);
        return agent;
    }

    @Test
    void activeEnabledAgentIsExecutable() {
        agent(1, null).ensureExecutable();
        agent(1, "ACTIVE").ensureExecutable();
    }

    @Test
    void disabledAgentReportsNotActive() {
        assertThatThrownBy(() -> agent(0, "ACTIVE").ensureExecutable())
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getErrorCode())
                .isEqualTo(ErrorCode.AGENT_NOT_ACTIVE);
    }

    @Test
    void draftSuspendedRetiredAgentsAreNotExecutable() {
        assertThatThrownBy(() -> agent(1, "DRAFT").ensureExecutable())
                .extracting(e -> ((BusinessException) e).getErrorCode()).isEqualTo(ErrorCode.AGENT_DRAFT);
        assertThatThrownBy(() -> agent(1, "SUSPENDED").ensureExecutable())
                .extracting(e -> ((BusinessException) e).getErrorCode()).isEqualTo(ErrorCode.AGENT_SUSPENDED);
        assertThatThrownBy(() -> agent(1, "RETIRED").ensureExecutable())
                .extracting(e -> ((BusinessException) e).getErrorCode()).isEqualTo(ErrorCode.AGENT_RETIRED);
    }

    @Test
    void draftToActiveRegistersTheIdentity() {
        Agent agent = agent(1, "DRAFT");
        String reason = "上线评审通过";

        agent.changeLifecycle("active", reason);

        assertThat(agent.getLifecycleStatus()).isEqualTo("ACTIVE");
        assertThat(agent.getLifecycleReason()).isEqualTo(reason);
        assertThat(agent.getRegisteredAt()).isNotNull();
    }

    @Test
    void activeToSuspendedAndBackIsAllowed() {
        Agent agent = agent(1, "ACTIVE");
        agent.setRegisteredAt(java.time.LocalDateTime.now().minusDays(1));

        agent.changeLifecycle("SUSPENDED", "违规使用");
        assertThat(agent.getLifecycleStatus()).isEqualTo("SUSPENDED");
        assertThat(agent.effectiveLifecycleStatus()).isEqualTo("SUSPENDED");

        agent.changeLifecycle("ACTIVE", "整改完成");
        assertThat(agent.getLifecycleStatus()).isEqualTo("ACTIVE");
    }

    @Test
    void retiredIsTerminal() {
        Agent agent = agent(1, "RETIRED");

        assertThatThrownBy(() -> agent.changeLifecycle("ACTIVE", "恢复"))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getErrorCode())
                .isEqualTo(ErrorCode.AGENT_LIFECYCLE_TRANSITION_INVALID);
        assertThatThrownBy(() -> agent.changeLifecycle("SUSPENDED", null))
                .extracting(e -> ((BusinessException) e).getErrorCode())
                .isEqualTo(ErrorCode.AGENT_LIFECYCLE_TRANSITION_INVALID);
    }

    @Test
    void draftCannotGoStraightToSuspended() {
        Agent agent = agent(1, "DRAFT");

        assertThatThrownBy(() -> agent.changeLifecycle("SUSPENDED", null))
                .extracting(e -> ((BusinessException) e).getErrorCode())
                .isEqualTo(ErrorCode.AGENT_LIFECYCLE_TRANSITION_INVALID);
    }

    @Test
    void unknownLifecycleTargetIsRejected() {
        assertThatThrownBy(() -> agent(1, "ACTIVE").changeLifecycle("ZOMBIE", null))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getErrorCode())
                .isEqualTo(ErrorCode.BAD_REQUEST);
    }

    @Test
    void sameStatusOnlyUpdatesTheReason() {
        Agent agent = agent(1, "ACTIVE");
        agent.setRegisteredAt(java.time.LocalDateTime.of(2026, 1, 1, 0, 0));

        agent.changeLifecycle("ACTIVE", "例行复核");

        assertThat(agent.getLifecycleReason()).isEqualTo("例行复核");
        assertThat(agent.getRegisteredAt()).isEqualTo(java.time.LocalDateTime.of(2026, 1, 1, 0, 0));
    }
}
