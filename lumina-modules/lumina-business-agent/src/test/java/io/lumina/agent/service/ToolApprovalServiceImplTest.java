package io.lumina.agent.service;

import io.lumina.agent.config.LuminaAgentProperties;
import io.lumina.agent.domain.enums.ToolApprovalStatusEnum;
import io.lumina.agent.domain.model.ToolApprovalRecord;
import io.lumina.agent.service.impl.ToolApprovalServiceImpl;
import io.lumina.common.core.BaseContext;
import io.lumina.common.core.ErrorCode;
import io.lumina.common.exception.BusinessException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.Spy;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.Duration;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 工具调用审批服务单元测试：决定端点的三条授权规则 + 抢占语义
 *
 * @author Lumina Team
 * @since 3.15.0
 */
@ExtendWith(MockitoExtension.class)
class ToolApprovalServiceImplTest {

    private static final String APPROVAL_ID = "appr-01";

    private static final Long TENANT = 9301L;

    private static final Long OTHER_TENANT = 9302L;

    private static final Long REQUESTER = 93011L;

    private static final Long OTHER_USER = 93012L;

    @Mock
    private ToolApprovalRegistry registry;

    /** 真实配置对象：审批人名单从这里读 */
    @Spy
    private LuminaAgentProperties agentProperties = new LuminaAgentProperties();

    @InjectMocks
    private ToolApprovalServiceImpl service;

    @BeforeEach
    void setUp() {
        BaseContext.setTenantId(TENANT);
        BaseContext.setUserId(REQUESTER);
    }

    @AfterEach
    void tearDown() {
        BaseContext.clear();
    }

    private ToolApprovalRecord record(ToolApprovalStatusEnum status, long expiresInMillis) {
        ToolApprovalRecord record = new ToolApprovalRecord();
        record.setApprovalId(APPROVAL_ID);
        record.setTenantId(TENANT);
        record.setRequesterUserId(REQUESTER);
        record.setToolName("util.httpRequest");
        record.setStatus(status.name());
        record.setCreatedAt(System.currentTimeMillis() - 2000L);
        record.setExpiresAt(System.currentTimeMillis() + expiresInMillis);
        return record;
    }

    private ToolApprovalRecord pending() {
        return record(ToolApprovalStatusEnum.PENDING, 60000L);
    }

    // ==================== 发起人本人 ====================

    @Test
    void requesterCanApproveOwnCall() {
        when(registry.find(APPROVAL_ID)).thenReturn(pending());
        when(registry.claim(anyString(), any(Duration.class))).thenReturn(true);
        when(registry.update(any(), any(Duration.class))).thenReturn(true);

        assertThat(service.decide(APPROVAL_ID, true)).isTrue();

        verify(registry).update(argThat(r -> ToolApprovalStatusEnum.APPROVED.name().equals(r.getStatus())
                && REQUESTER.equals(r.getDecidedBy())
                && r.getDecidedAt() != null), any(Duration.class));
        verify(registry).wake(APPROVAL_ID, true);
    }

    @Test
    void requesterCanRejectOwnCall() {
        when(registry.find(APPROVAL_ID)).thenReturn(pending());
        when(registry.claim(anyString(), any(Duration.class))).thenReturn(true);
        when(registry.update(any(), any(Duration.class))).thenReturn(true);

        assertThat(service.decide(APPROVAL_ID, false)).isTrue();

        verify(registry).update(argThat(r -> ToolApprovalStatusEnum.REJECTED.name().equals(r.getStatus())),
                any(Duration.class));
        verify(registry).wake(APPROVAL_ID, false);
    }

    // ==================== 拥有审批权限的用户 ====================

    @Test
    void approverWithPermissionCanDecideOthersCall() {
        BaseContext.setUserId(OTHER_USER);
        BaseContext.setPermissions(new String[]{ToolApprovalService.APPROVAL_PERMISSION});
        when(registry.find(APPROVAL_ID)).thenReturn(pending());
        when(registry.claim(anyString(), any(Duration.class))).thenReturn(true);
        when(registry.update(any(), any(Duration.class))).thenReturn(true);

        assertThat(service.decide(APPROVAL_ID, true)).isTrue();

        verify(registry).update(argThat(r -> OTHER_USER.equals(r.getDecidedBy())), any(Duration.class));
    }

    @Test
    void userWithoutPermissionCannotDecideOthersCall() {
        BaseContext.setUserId(OTHER_USER);
        BaseContext.setPermissions(new String[]{"agent:execute"});
        when(registry.find(APPROVAL_ID)).thenReturn(pending());

        assertThatThrownBy(() -> service.decide(APPROVAL_ID, true))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining(ErrorCode.FORBIDDEN.getMessage());

        verify(registry, never()).claim(anyString(), any(Duration.class));
        verify(registry, never()).update(any(), any(Duration.class));
        verify(registry, never()).wake(anyString(), org.mockito.ArgumentMatchers.anyBoolean());
    }

    // ==================== 配置了审批人：职责分离 ====================

    @Test
    void requesterCannotApproveOwnCallOnceApproversAreConfigured() {
        agentProperties.getTool().getSecurity().setApproverUserIds(List.of(OTHER_USER));
        when(registry.find(APPROVAL_ID)).thenReturn(pending());

        assertThatThrownBy(() -> service.decide(APPROVAL_ID, true))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining(ErrorCode.FORBIDDEN.getMessage());

        verify(registry, never()).claim(anyString(), any(Duration.class));
        verify(registry, never()).wake(anyString(), org.mockito.ArgumentMatchers.anyBoolean());
    }

    @Test
    void listedApproverCanDecideWithoutTheApprovalPermission() {
        agentProperties.getTool().getSecurity().setApproverUserIds(List.of(OTHER_USER));
        BaseContext.setUserId(OTHER_USER);
        BaseContext.setPermissions(new String[]{"agent:execute"});
        when(registry.find(APPROVAL_ID)).thenReturn(pending());
        when(registry.claim(anyString(), any(Duration.class))).thenReturn(true);
        when(registry.update(any(), any(Duration.class))).thenReturn(true);

        assertThat(service.decide(APPROVAL_ID, true)).isTrue();

        verify(registry).update(argThat(r -> OTHER_USER.equals(r.getDecidedBy())), any(Duration.class));
    }

    @Test
    void requesterWhoIsAlsoListedApproverCanDecideOwnCall() {
        agentProperties.getTool().getSecurity().setApproverUserIds(List.of(OTHER_USER, REQUESTER));
        when(registry.find(APPROVAL_ID)).thenReturn(pending());
        when(registry.claim(anyString(), any(Duration.class))).thenReturn(true);
        when(registry.update(any(), any(Duration.class))).thenReturn(true);

        assertThat(service.decide(APPROVAL_ID, true)).isTrue();
    }

    @Test
    void permissionHolderCanDecideEvenWhenNotOnTheApproverList() {
        BaseContext.setUserId(93099L);
        BaseContext.setPermissions(new String[]{ToolApprovalService.APPROVAL_PERMISSION});
        when(registry.find(APPROVAL_ID)).thenReturn(pending());
        when(registry.claim(anyString(), any(Duration.class))).thenReturn(true);
        when(registry.update(any(), any(Duration.class))).thenReturn(true);

        assertThat(service.decide(APPROVAL_ID, true)).isTrue();
    }

    // ==================== 租户隔离 ====================

    @Test
    void crossTenantDecideThrowsEvenForApprover() {
        BaseContext.setTenantId(OTHER_TENANT);
        BaseContext.setUserId(OTHER_USER);
        BaseContext.setPermissions(new String[]{ToolApprovalService.APPROVAL_PERMISSION});
        when(registry.find(APPROVAL_ID)).thenReturn(pending());

        assertThatThrownBy(() -> service.decide(APPROVAL_ID, true))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining(ErrorCode.FORBIDDEN.getMessage());

        verify(registry, never()).claim(anyString(), any(Duration.class));
    }

    // ==================== 不存在 / 已处理 / 已过期 ====================

    @Test
    void unknownOrAlreadyDecidedRecordReturnsFalse() {
        assertThat(service.decide("no-such-approval", true)).isFalse();

        when(registry.find(APPROVAL_ID)).thenReturn(record(ToolApprovalStatusEnum.APPROVED, 60000L));
        assertThat(service.decide(APPROVAL_ID, false)).isFalse();

        verify(registry, never()).claim(anyString(), any(Duration.class));
    }

    @Test
    void expiredRecordIsSettledAsExpiredAndReturnsFalse() {
        when(registry.find(APPROVAL_ID)).thenReturn(record(ToolApprovalStatusEnum.PENDING, -1000L));
        when(registry.claim(anyString(), any(Duration.class))).thenReturn(true);
        when(registry.update(any(), any(Duration.class))).thenReturn(true);

        assertThat(service.decide(APPROVAL_ID, true)).isFalse();

        // 过期的记录顺手结算，避免一直挂着待确认
        verify(registry).update(argThat(r -> ToolApprovalStatusEnum.EXPIRED.name().equals(r.getStatus())),
                any(Duration.class));
        verify(registry).wake(APPROVAL_ID, false);
    }

    @Test
    void crossTenantCallerCannotEvenSettleExpiredRecord() {
        // 授权先于过期处理：越权调用不能改动别的租户的记录状态
        BaseContext.setTenantId(OTHER_TENANT);
        when(registry.find(APPROVAL_ID)).thenReturn(record(ToolApprovalStatusEnum.PENDING, -1000L));

        assertThatThrownBy(() -> service.decide(APPROVAL_ID, true))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining(ErrorCode.FORBIDDEN.getMessage());

        verify(registry, never()).claim(anyString(), any(Duration.class));
    }

    // ==================== 多人同时决定 ====================

    @Test
    void lostRaceReturnsFalseWithoutTouchingEffectiveDecision() {
        when(registry.find(APPROVAL_ID)).thenReturn(pending());
        when(registry.claim(anyString(), any(Duration.class))).thenReturn(false);

        assertThat(service.decide(APPROVAL_ID, true)).isFalse();

        verify(registry, never()).update(any(), any(Duration.class));
        verify(registry, never()).wake(anyString(), org.mockito.ArgumentMatchers.anyBoolean());
    }

    @Test
    void recordWriteFailureAfterClaimIsNotReportedAsEffective() {
        when(registry.find(APPROVAL_ID)).thenReturn(pending());
        when(registry.claim(anyString(), any(Duration.class))).thenReturn(true);
        when(registry.update(any(), any(Duration.class))).thenReturn(false);

        assertThat(service.decide(APPROVAL_ID, true)).isFalse();

        verify(registry, never()).wake(anyString(), org.mockito.ArgumentMatchers.anyBoolean());
    }

    @Test
    void settleExpiredMarksPendingRecord() {
        when(registry.find(APPROVAL_ID)).thenReturn(pending());
        when(registry.claim(anyString(), any(Duration.class))).thenReturn(true);
        when(registry.update(any(), any(Duration.class))).thenReturn(true);

        assertThat(service.settleExpired(APPROVAL_ID)).isTrue();

        verify(registry).update(argThat(r -> ToolApprovalStatusEnum.EXPIRED.name().equals(r.getStatus())
                && r.getDecidedBy() == null), any(Duration.class));
        verify(registry).wake(APPROVAL_ID, false);
    }

    @Test
    void settleExpiredOnDecidedRecordIsFalse() {
        when(registry.find(APPROVAL_ID)).thenReturn(record(ToolApprovalStatusEnum.REJECTED, 60000L));

        assertThat(service.settleExpired(APPROVAL_ID)).isFalse();

        verify(registry, never()).claim(anyString(), any(Duration.class));
    }
}
