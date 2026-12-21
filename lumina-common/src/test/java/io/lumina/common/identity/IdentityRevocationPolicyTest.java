package io.lumina.common.identity;

import io.lumina.common.core.ErrorCode;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * IdentityRevocationPolicy 单元测试
 *
 * <p>判定是纯函数，这里把每条拒绝规则与降级分支逐个固定下来——网关与单体共用这段逻辑，
 * 改动任何一条都会在这里暴露。
 *
 * @author Lumina Team
 * @since 3.15.0
 */
class IdentityRevocationPolicyTest {

    private static final long NOW = 1_800_000_000L;

    private static final long TENANT = 5L;

    @Test
    void freshSnapshotWithUsableTenantIsAllowed() {
        IdentityDecision decision = evaluate(NOW - 60, TENANT,
                evidence(false, enabled(10L, TENANT, 0L), tenant(true, null)), true);

        assertThat(decision.isAllowed()).isTrue();
        assertThat(decision.isDegraded()).isFalse();
        assertThat(decision.getIdentity()).isNotNull();
        assertThat(decision.getIdentity().getUserId()).isEqualTo(10L);
    }

    @Test
    void storeUnavailableFailsClosedByDefault() {
        IdentityDecision decision = evaluate(NOW, TENANT, IdentityRevocationPolicy.Evidence.unavailable(), true);

        assertThat(decision.isUnavailable()).isTrue();
        assertThat(decision.getErrorCode()).isEqualTo(ErrorCode.SERVICE_UNAVAILABLE);
        assertThat(decision.getErrorCode().getHttpStatus()).isEqualTo(503);
    }

    @Test
    void storeUnavailableDegradesToJwtClaimsOnlyWhenExplicitlyAllowed() {
        IdentityDecision decision = evaluate(NOW, TENANT, IdentityRevocationPolicy.Evidence.unavailable(), false);

        assertThat(decision.isAllowed()).isTrue();
        assertThat(decision.isDegraded()).isTrue();
        assertThat(decision.getIdentity()).isNull();
    }

    @Test
    void blacklistedTokenIsRevokedBeforeAnythingElse() {
        IdentityDecision decision = evaluate(NOW, TENANT,
                evidence(true, null, tenant(true, null)), true);

        assertThat(decision.isRevoked()).isTrue();
        assertThat(decision.getErrorCode()).isEqualTo(ErrorCode.TOKEN_INVALID);
    }

    @Test
    void missingSnapshotRequiresRelogin() {
        IdentityDecision decision = evaluate(NOW, TENANT,
                evidence(false, null, tenant(true, null)), true);

        assertThat(decision.isRevoked()).isTrue();
        assertThat(decision.getErrorCode()).isEqualTo(ErrorCode.SESSION_REVOKED);
        assertThat(decision.getErrorCode().getHttpStatus()).isEqualTo(401);
    }

    @Test
    void corruptSnapshotIsRejected() {
        IdentityDecision decision = IdentityRevocationPolicy.evaluate(NOW, TENANT,
                new IdentityRevocationPolicy.Evidence(true, false, "{not json", tenant(true, null)), true, NOW);

        assertThat(decision.isRevoked()).isTrue();
        assertThat(decision.getErrorCode()).isEqualTo(ErrorCode.SESSION_REVOKED);
    }

    @Test
    void snapshotFromANewerFormatIsRejectedInsteadOfGuessed() {
        UserIdentitySnapshot newer = enabled(10L, TENANT, 0L);
        newer.setVersion(UserIdentitySnapshot.FORMAT_VERSION + 1);

        IdentityDecision decision = evaluate(NOW, TENANT, evidence(false, newer, tenant(true, null)), true);

        assertThat(decision.isRevoked()).isTrue();
        assertThat(decision.getErrorCode()).isEqualTo(ErrorCode.SESSION_REVOKED);
    }

    @Test
    void disabledAccountIsRejectedWithItsOwnCode() {
        UserIdentitySnapshot disabled = enabled(10L, TENANT, 0L);
        disabled.setEnabled(false);

        IdentityDecision decision = evaluate(NOW, TENANT, evidence(false, disabled, tenant(true, null)), true);

        assertThat(decision.isRevoked()).isTrue();
        assertThat(decision.getErrorCode()).isEqualTo(ErrorCode.SESSION_ACCOUNT_DISABLED);
        assertThat(decision.getErrorCode().getHttpStatus()).isEqualTo(401);
    }

    @Test
    void tokenIssuedBeforeTheSessionFloorIsRevoked() {
        IdentityDecision decision = evaluate(1_000L, TENANT,
                evidence(false, enabled(10L, TENANT, 1_001L), tenant(true, null)), true);

        assertThat(decision.isRevoked()).isTrue();
        assertThat(decision.getErrorCode()).isEqualTo(ErrorCode.SESSION_REVOKED);
    }

    @Test
    void tokenIssuedExactlyAtTheFloorSurvivesARevocation() {
        IdentityDecision decision = evaluate(1_001L, TENANT,
                evidence(false, enabled(10L, TENANT, 1_001L), tenant(true, null)), true);

        assertThat(decision.isAllowed()).isTrue();
    }

    @Test
    void tenantInTokenMustMatchTheSnapshot() {
        IdentityDecision decision = evaluate(NOW, 6L,
                evidence(false, enabled(10L, TENANT, 0L), tenant(true, null)), true);

        assertThat(decision.isRevoked()).isTrue();
        assertThat(decision.getErrorCode()).isEqualTo(ErrorCode.SESSION_REVOKED);
    }

    @Test
    void platformTenantNeedsNoTenantState() {
        IdentityDecision decision = evaluate(NOW, IdentityRevocationPolicy.PLATFORM_TENANT_ID,
                evidence(false, enabled(1L, IdentityRevocationPolicy.PLATFORM_TENANT_ID, 0L), null), true);

        assertThat(decision.isAllowed()).isTrue();
    }

    @Test
    void missingTenantIdInTheTokenCountsAsPlatform() {
        assertThat(evaluate(NOW, null, evidence(false, enabled(1L, 0L, 0L), null), true).isAllowed()).isTrue();
        assertThat(evaluate(NOW, null, evidence(false, enabled(1L, TENANT, 0L), null), true).isRevoked()).isTrue();
    }

    @Test
    void disabledTenantIsForbidden() {
        IdentityDecision decision = evaluate(NOW, TENANT,
                evidence(false, enabled(10L, TENANT, 0L), tenant(false, null)), true);

        assertThat(decision.isRevoked()).isTrue();
        assertThat(decision.getErrorCode()).isEqualTo(ErrorCode.TENANT_DISABLED);
        assertThat(decision.getErrorCode().getHttpStatus()).isEqualTo(403);
    }

    @Test
    void expiredTenantIsForbidden() {
        IdentityDecision decision = evaluate(NOW, TENANT,
                evidence(false, enabled(10L, TENANT, 0L), tenant(true, NOW)), true);

        assertThat(decision.isRevoked()).isTrue();
        assertThat(decision.getErrorCode()).isEqualTo(ErrorCode.TENANT_EXPIRED);
    }

    @Test
    void missingTenantStateRequiresRelogin() {
        IdentityDecision decision = evaluate(NOW, TENANT,
                evidence(false, enabled(10L, TENANT, 0L), null), true);

        assertThat(decision.isRevoked()).isTrue();
        assertThat(decision.getErrorCode()).isEqualTo(ErrorCode.SESSION_REVOKED);
    }

    @Test
    void tenantOnlyCheckReturnsNullWhenUsable() {
        assertThat(IdentityRevocationPolicy.checkTenant(TENANT, tenant(true, NOW + 3600), NOW)).isNull();
        assertThat(IdentityRevocationPolicy.checkTenant(IdentityRevocationPolicy.PLATFORM_TENANT_ID, null, NOW)).isNull();
        assertThat(IdentityRevocationPolicy.checkTenant(null, "garbage", NOW)).isNull();
    }

    @Test
    void tenantOnlyCheckFlagsDisabledExpiredAndMissing() {
        assertThat(IdentityRevocationPolicy.checkTenant(TENANT, tenant(false, null), NOW).getErrorCode())
                .isEqualTo(ErrorCode.TENANT_DISABLED);
        assertThat(IdentityRevocationPolicy.checkTenant(TENANT, tenant(true, NOW), NOW).getErrorCode())
                .isEqualTo(ErrorCode.TENANT_EXPIRED);
        assertThat(IdentityRevocationPolicy.checkTenant(TENANT, null, NOW).getErrorCode())
                .isEqualTo(ErrorCode.SESSION_REVOKED);
    }

    private static IdentityDecision evaluate(long iat, Long tenantId,
                                             IdentityRevocationPolicy.Evidence evidence, boolean failClosed) {
        return IdentityRevocationPolicy.evaluate(iat, tenantId, evidence, failClosed, NOW);
    }

    private static IdentityRevocationPolicy.Evidence evidence(boolean blacklisted, UserIdentitySnapshot snapshot,
                                                              String tenantJson) {
        return new IdentityRevocationPolicy.Evidence(true, blacklisted,
                snapshot != null ? IdentitySnapshotCodec.write(snapshot) : null, tenantJson);
    }

    private static UserIdentitySnapshot enabled(long userId, long tenantId, long minIat) {
        UserIdentitySnapshot snapshot = new UserIdentitySnapshot();
        snapshot.setUserId(userId);
        snapshot.setTenantId(tenantId);
        snapshot.setUsername("user" + userId);
        snapshot.setRoles(List.of("TENANT_USER"));
        snapshot.setPermissions(List.of("agent:list"));
        snapshot.setEnabled(true);
        snapshot.setMinIat(minIat);
        snapshot.setRefreshedAt(NOW);
        return snapshot;
    }

    private static String tenant(boolean enabled, Long expireTime) {
        TenantState state = new TenantState();
        state.setTenantId(TENANT);
        state.setEnabled(enabled);
        state.setExpireTime(expireTime);
        return IdentitySnapshotCodec.write(state);
    }
}
