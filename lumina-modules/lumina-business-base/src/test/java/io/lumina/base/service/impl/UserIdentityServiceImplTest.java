package io.lumina.base.service.impl;

import io.lumina.base.infrastructure.entity.TenantDO;
import io.lumina.base.infrastructure.entity.UserDO;
import io.lumina.base.infrastructure.entity.UserIdentityRow;
import io.lumina.base.infrastructure.mapper.UserIdentityMapper;
import io.lumina.base.service.TenantStateService;
import io.lumina.common.core.ErrorCode;
import io.lumina.common.core.LoginUser;
import io.lumina.common.exception.BusinessException;
import io.lumina.common.identity.IdentityCacheKeys;
import io.lumina.common.identity.IdentityDecision;
import io.lumina.common.identity.IdentityRevocationPolicy;
import io.lumina.common.identity.IdentitySnapshotCodec;
import io.lumina.common.identity.TenantState;
import io.lumina.common.identity.UserIdentitySnapshot;
import io.lumina.common.util.JwtUtil;
import io.lumina.framework.cache.RedisCacheManager;
import io.lumina.framework.config.RevocationProperties;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.Spy;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * UserIdentityServiceImpl 单元测试
 *
 * <p>用一个内存 Map 模拟 Redis（键名走 {@link IdentityCacheKeys}，与生产读写同一批键），
 * 固定身份快照的生命周期：登录建立、变更刷新、撤销会话、认证判定、存储故障时的 fail-closed。
 *
 * @author Lumina Team
 * @since 3.15.0
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class UserIdentityServiceImplTest {

    private static final long USER_ID = 10L;

    private static final long TENANT_ID = 5L;

    @Mock
    private UserIdentityMapper userIdentityMapper;

    @Mock
    private RedisCacheManager redisCacheManager;

    @Mock
    private JwtUtil jwtUtil;

    @Spy
    private RevocationProperties revocationProperties = new RevocationProperties();

    @Mock
    private TenantStateService tenantStateService;

    @InjectMocks
    private UserIdentityServiceImpl service;

    private final Map<String, String> store = new HashMap<>();

    @BeforeEach
    void emulateRedis() {
        doAnswer(inv -> store.put(IdentityCacheKeys.userIdentity(inv.getArgument(0)), inv.getArgument(1)))
                .when(redisCacheManager).cacheIdentitySnapshot(anyLong(), anyString(), any());
        when(redisCacheManager.getIdentitySnapshot(anyLong()))
                .thenAnswer(inv -> store.get(IdentityCacheKeys.userIdentity(inv.getArgument(0))));
        doAnswer(inv -> store.remove(IdentityCacheKeys.userIdentity(inv.getArgument(0))))
                .when(redisCacheManager).evictIdentitySnapshot(anyLong());
        when(redisCacheManager.getTenantState(anyLong()))
                .thenAnswer(inv -> store.get(IdentityCacheKeys.tenantState(inv.getArgument(0))));
        doAnswer(inv -> store.put(IdentityCacheKeys.tenantState(inv.getArgument(0)), inv.getArgument(1)))
                .when(redisCacheManager).cacheTenantState(anyLong(), anyString());
        when(redisCacheManager.multiGet(anyList())).thenAnswer(inv -> {
            List<String> keys = inv.getArgument(0);
            List<String> values = new ArrayList<>();
            for (String key : keys) {
                values.add(store.get(key));
            }
            return values;
        });
        when(redisCacheManager.isTokenBlacklisted(anyString()))
                .thenAnswer(inv -> store.containsKey(IdentityCacheKeys.tokenBlacklist(inv.getArgument(0))));
    }

    // ==================== 登录建立快照 ====================

    @Test
    void recordLoginStoresRolesPermissionsAndEnabledState() {
        when(userIdentityMapper.selectUserById(USER_ID)).thenReturn(user(USER_ID, TENANT_ID, 1));

        service.recordLogin(USER_ID, List.of("TENANT_ADMIN"), List.of("agent:list", "agent:execute"));

        UserIdentitySnapshot stored = storedSnapshot(USER_ID);
        assertThat(stored.getUserId()).isEqualTo(USER_ID);
        assertThat(stored.getTenantId()).isEqualTo(TENANT_ID);
        assertThat(stored.getUsername()).isEqualTo("alice");
        assertThat(stored.getRoles()).containsExactly("TENANT_ADMIN");
        assertThat(stored.getPermissions()).containsExactly("agent:list", "agent:execute");
        assertThat(stored.isEnabled()).isTrue();
        assertThat(stored.getMinIat()).isZero();
        // 快照有效期 = Token 有效期（mock 配置为 0）+ 余量，保证不会先于 Token 过期
        verify(redisCacheManager).cacheIdentitySnapshot(eq(USER_ID), anyString(), eq(Duration.ofHours(24)));
    }

    @Test
    void recordLoginRefreshesTheTenantStateSoTheGatewayCanAuthoriseTheUser() {
        when(userIdentityMapper.selectUserById(USER_ID)).thenReturn(user(USER_ID, TENANT_ID, 1));

        service.recordLogin(USER_ID, List.of("TENANT_USER"), List.of());

        verify(tenantStateService).refresh(TENANT_ID);
    }

    @Test
    void recordLoginKeepsTheSessionFloorSoRevokedSessionsStayRevoked() {
        when(userIdentityMapper.selectUserById(USER_ID)).thenReturn(user(USER_ID, TENANT_ID, 1));
        UserIdentitySnapshot revoked = new UserIdentitySnapshot();
        revoked.setUserId(USER_ID);
        revoked.setTenantId(TENANT_ID);
        revoked.setMinIat(1_000L);
        store.put(IdentityCacheKeys.userIdentity(USER_ID), IdentitySnapshotCodec.write(revoked));

        service.recordLogin(USER_ID, List.of("TENANT_USER"), List.of());

        assertThat(storedSnapshot(USER_ID).getMinIat()).isEqualTo(1_000L);
    }

    @Test
    void recordLoginForAnUnknownUserFails() {
        when(userIdentityMapper.selectUserById(USER_ID)).thenReturn(null);

        assertThatThrownBy(() -> service.recordLogin(USER_ID, List.of(), List.of()))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getErrorCode())
                .isEqualTo(ErrorCode.USER_NOT_FOUND);
        assertThat(store).isEmpty();
    }

    // ==================== 撤销会话 ====================

    @Test
    void revokeSessionsRaisesTheFloorAboveNow() {
        when(userIdentityMapper.selectUserById(USER_ID)).thenReturn(user(USER_ID, TENANT_ID, 1));
        service.recordLogin(USER_ID, List.of("TENANT_USER"), List.of());
        long before = Instant.now().getEpochSecond();

        service.revokeSessions(USER_ID);

        long floor = storedSnapshot(USER_ID).getMinIat();
        assertThat(floor).isGreaterThanOrEqualTo(before + 1);
        // 撤销前签发的 Token 失效；下限时刻及之后签发的（重新登录）不受影响
        assertThat(storedSnapshot(USER_ID).acceptsTokenIssuedAt(before)).isFalse();
        assertThat(storedSnapshot(USER_ID).acceptsTokenIssuedAt(floor)).isTrue();
    }

    @Test
    void revokeSessionsForAUserWithoutLoginStateDoesNothing() {
        when(userIdentityMapper.selectUserById(USER_ID)).thenReturn(user(USER_ID, TENANT_ID, 1));

        service.revokeSessions(USER_ID);

        assertThat(store).isEmpty();
        verify(redisCacheManager, never()).cacheIdentitySnapshot(anyLong(), anyString(), any());
    }

    @Test
    void revokeSessionsForAnUnknownUserFails() {
        when(userIdentityMapper.selectUserById(USER_ID)).thenReturn(null);

        assertThatThrownBy(() -> service.revokeSessions(USER_ID))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getErrorCode())
                .isEqualTo(ErrorCode.USER_NOT_FOUND);
    }

    @Test
    void revokeFailurePropagatesSoTheCallingTransactionRollsBack() {
        when(userIdentityMapper.selectUserById(USER_ID)).thenReturn(user(USER_ID, TENANT_ID, 1));
        service.recordLogin(USER_ID, List.of("TENANT_USER"), List.of());
        doThrow(new IllegalStateException("redis down"))
                .when(redisCacheManager).cacheIdentitySnapshot(eq(USER_ID), anyString(), any());

        // 不吞异常：停用 / 改密码的调用方在事务内调用，撤销失败必须让整个操作失败
        assertThatThrownBy(() -> service.revokeSessions(USER_ID)).isInstanceOf(IllegalStateException.class);
    }

    @Test
    void purgeRemovesTheSnapshotAfterCommit() {
        when(userIdentityMapper.selectUserById(USER_ID)).thenReturn(user(USER_ID, TENANT_ID, 1));
        service.recordLogin(USER_ID, List.of("TENANT_USER"), List.of());

        service.purgeAfterCommit(USER_ID);

        assertThat(store).doesNotContainKey(IdentityCacheKeys.userIdentity(USER_ID));
    }

    // ==================== 变更后刷新 ====================

    @Test
    void refreshReloadsGrantsFromTheDatabaseAndKeepsTheFloor() {
        when(userIdentityMapper.selectUserById(USER_ID)).thenReturn(user(USER_ID, TENANT_ID, 1));
        service.recordLogin(USER_ID, List.of("OLD_ROLE"), List.of("old:perm"));
        UserIdentitySnapshot floor = storedSnapshot(USER_ID);
        floor.setMinIat(777L);
        store.put(IdentityCacheKeys.userIdentity(USER_ID), IdentitySnapshotCodec.write(floor));

        when(userIdentityMapper.selectUsersByIds(List.of(USER_ID))).thenReturn(List.of(user(USER_ID, TENANT_ID, 1)));
        when(userIdentityMapper.selectRoleCodesByUserIds(List.of(USER_ID))).thenReturn(List.of(row(USER_ID, "NEW_ROLE")));
        when(userIdentityMapper.selectPermissionCodesByUserIds(List.of(USER_ID)))
                .thenReturn(List.of(row(USER_ID, "new:perm")));

        service.refreshAfterCommit(USER_ID);

        UserIdentitySnapshot refreshed = storedSnapshot(USER_ID);
        assertThat(refreshed.getRoles()).containsExactly("NEW_ROLE");
        assertThat(refreshed.getPermissions()).containsExactly("new:perm");
        assertThat(refreshed.getMinIat()).isEqualTo(777L);
    }

    @Test
    void refreshReflectsADisabledAccount() {
        when(userIdentityMapper.selectUserById(USER_ID)).thenReturn(user(USER_ID, TENANT_ID, 1));
        service.recordLogin(USER_ID, List.of("TENANT_USER"), List.of());
        when(userIdentityMapper.selectUsersByIds(List.of(USER_ID))).thenReturn(List.of(user(USER_ID, TENANT_ID, 0)));

        service.refreshAfterCommit(USER_ID);

        assertThat(storedSnapshot(USER_ID).isEnabled()).isFalse();
    }

    @Test
    void refreshSkipsUsersWithoutLoginState() {
        service.refreshAfterCommit(USER_ID);

        verify(userIdentityMapper, never()).selectUsersByIds(anyList());
        assertThat(store).isEmpty();
    }

    @Test
    void refreshEvictsTheSnapshotOfADeletedUser() {
        when(userIdentityMapper.selectUserById(USER_ID)).thenReturn(user(USER_ID, TENANT_ID, 1));
        service.recordLogin(USER_ID, List.of("TENANT_USER"), List.of());
        when(userIdentityMapper.selectUsersByIds(List.of(USER_ID))).thenReturn(List.of());

        service.refreshAfterCommit(USER_ID);

        assertThat(store).doesNotContainKey(IdentityCacheKeys.userIdentity(USER_ID));
    }

    @Test
    void refreshByRoleOnlyTouchesUsersHoldingTheRole() {
        when(userIdentityMapper.selectUserById(USER_ID)).thenReturn(user(USER_ID, TENANT_ID, 1));
        service.recordLogin(USER_ID, List.of("TENANT_USER"), List.of("old"));
        when(userIdentityMapper.selectUserIdsByRoleId(3L)).thenReturn(List.of(USER_ID, 11L));
        when(userIdentityMapper.selectUsersByIds(List.of(USER_ID, 11L)))
                .thenReturn(List.of(user(USER_ID, TENANT_ID, 1), user(11L, TENANT_ID, 1)));
        when(userIdentityMapper.selectRoleCodesByUserIds(anyList()))
                .thenReturn(List.of(row(USER_ID, "TENANT_ADMIN"), row(11L, "TENANT_ADMIN")));
        when(userIdentityMapper.selectPermissionCodesByUserIds(anyList())).thenReturn(List.of());

        service.refreshByRoleAfterCommit(3L);

        assertThat(storedSnapshot(USER_ID).getRoles()).containsExactly("TENANT_ADMIN");
        // 没有登录态的用户不会因为别人的角色变更而被建立快照
        assertThat(store).doesNotContainKey(IdentityCacheKeys.userIdentity(11L));
    }

    @Test
    void refreshByPermissionTouchesUsersGrantedThroughAnyRole() {
        when(userIdentityMapper.selectUserById(USER_ID)).thenReturn(user(USER_ID, TENANT_ID, 1));
        service.recordLogin(USER_ID, List.of("TENANT_USER"), List.of("agent:execute"));
        when(userIdentityMapper.selectUserIdsByPermissionId(99L)).thenReturn(List.of(USER_ID));
        when(userIdentityMapper.selectUsersByIds(List.of(USER_ID))).thenReturn(List.of(user(USER_ID, TENANT_ID, 1)));
        when(userIdentityMapper.selectRoleCodesByUserIds(anyList())).thenReturn(List.of(row(USER_ID, "TENANT_USER")));
        when(userIdentityMapper.selectPermissionCodesByUserIds(anyList())).thenReturn(List.of());

        service.refreshByPermissionAfterCommit(99L);

        assertThat(storedSnapshot(USER_ID).getPermissions()).isEmpty();
    }

    @Test
    void refreshFailureFallsBackToEvictingTheSnapshots() {
        when(redisCacheManager.multiGet(anyList())).thenThrow(new IllegalStateException("redis down"));

        service.refreshAfterCommit(USER_ID);

        // 过期快照不能继续生效：清掉，用户重新登录时重建
        verify(redisCacheManager).evictIdentitySnapshot(USER_ID);
    }

    @Test
    void refreshIsDeferredUntilTheTransactionCommits() {
        TransactionSynchronizationManager.initSynchronization();
        try {
            when(userIdentityMapper.selectUserById(USER_ID)).thenReturn(user(USER_ID, TENANT_ID, 1));
            service.recordLogin(USER_ID, List.of("TENANT_USER"), List.of());

            service.refreshAfterCommit(USER_ID);

            verify(userIdentityMapper, never()).selectUsersByIds(anyList());

            TransactionSynchronizationManager.getSynchronizations().forEach(syn -> syn.afterCommit());

            verify(userIdentityMapper).selectUsersByIds(anyList());
        } finally {
            TransactionSynchronizationManager.clearSynchronization();
        }
    }

    // ==================== 认证判定 ====================

    @Test
    void authenticateReadsBlacklistSnapshotAndTenantStateInOneRoundTrip() {
        signedIn();
        tenantEnabled();

        IdentityDecision decision = service.authenticate(tokenUser("tok", Instant.now().getEpochSecond()));

        assertThat(decision.isAllowed()).isTrue();
        assertThat(decision.getIdentity().getRoles()).containsExactly("TENANT_USER");
        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<String>> keys = ArgumentCaptor.forClass(List.class);
        verify(redisCacheManager).multiGet(keys.capture());
        assertThat(keys.getValue()).containsExactly(
                IdentityCacheKeys.tokenBlacklist("tok"),
                IdentityCacheKeys.userIdentity(USER_ID),
                IdentityCacheKeys.tenantState(TENANT_ID));
    }

    @Test
    void authenticateRejectsALoggedOutToken() {
        signedIn();
        tenantEnabled();
        store.put(IdentityCacheKeys.tokenBlacklist("tok"), "true");

        IdentityDecision decision = service.authenticate(tokenUser("tok", Instant.now().getEpochSecond()));

        assertThat(decision.getErrorCode()).isEqualTo(ErrorCode.TOKEN_INVALID);
    }

    @Test
    void authenticateRequiresReloginWhenTheSnapshotIsMissing() {
        tenantEnabled();

        IdentityDecision decision = service.authenticate(tokenUser("tok", Instant.now().getEpochSecond()));

        assertThat(decision.isRevoked()).isTrue();
        assertThat(decision.getErrorCode()).isEqualTo(ErrorCode.SESSION_REVOKED);
    }

    @Test
    void authenticateRejectsADisabledAccount() {
        signedIn();
        tenantEnabled();
        UserIdentitySnapshot disabled = storedSnapshot(USER_ID);
        disabled.setEnabled(false);
        store.put(IdentityCacheKeys.userIdentity(USER_ID), IdentitySnapshotCodec.write(disabled));

        IdentityDecision decision = service.authenticate(tokenUser("tok", Instant.now().getEpochSecond()));

        assertThat(decision.getErrorCode()).isEqualTo(ErrorCode.SESSION_ACCOUNT_DISABLED);
    }

    @Test
    void authenticateRejectsARevokedSession() {
        signedIn();
        tenantEnabled();
        long issuedAt = Instant.now().getEpochSecond() - 10;
        service.revokeSessions(USER_ID);

        IdentityDecision decision = service.authenticate(tokenUser("tok", issuedAt));

        assertThat(decision.getErrorCode()).isEqualTo(ErrorCode.SESSION_REVOKED);
    }

    @Test
    void authenticateRejectsWhenTheTenantIsDisabledOrExpired() {
        signedIn();
        store.put(IdentityCacheKeys.tenantState(TENANT_ID), tenantJson(false, null));
        assertThat(service.authenticate(tokenUser("tok", Instant.now().getEpochSecond())).getErrorCode())
                .isEqualTo(ErrorCode.TENANT_DISABLED);

        store.put(IdentityCacheKeys.tenantState(TENANT_ID), tenantJson(true, Instant.now().getEpochSecond()));
        assertThat(service.authenticate(tokenUser("tok", Instant.now().getEpochSecond())).getErrorCode())
                .isEqualTo(ErrorCode.TENANT_EXPIRED);
    }

    @Test
    void authenticateRejectsATokenWhoseTenantDiffersFromTheSnapshot() {
        signedIn();
        LoginUser forged = tokenUser("tok", Instant.now().getEpochSecond());
        forged.setTenantId(6L);

        assertThat(service.authenticate(forged).getErrorCode()).isEqualTo(ErrorCode.SESSION_REVOKED);
    }

    @Test
    void authenticateFailsClosedWhenTheStoreIsDown() {
        signedIn();
        when(redisCacheManager.multiGet(anyList())).thenThrow(new IllegalStateException("redis down"));

        IdentityDecision decision = service.authenticate(tokenUser("tok", Instant.now().getEpochSecond()));

        assertThat(decision.isUnavailable()).isTrue();
        assertThat(decision.getErrorCode()).isEqualTo(ErrorCode.SERVICE_UNAVAILABLE);
        assertThat(decision.getErrorCode().getHttpStatus()).isEqualTo(503);
    }

    @Test
    void authenticateFailsOpenOnlyWhenExplicitlyConfigured() {
        signedIn();
        when(redisCacheManager.multiGet(anyList())).thenThrow(new IllegalStateException("redis down"));
        revocationProperties.setFailMode(RevocationProperties.FailMode.OPEN);

        IdentityDecision decision = service.authenticate(tokenUser("tok", Instant.now().getEpochSecond()));

        assertThat(decision.isAllowed()).isTrue();
        assertThat(decision.isDegraded()).isTrue();
        assertThat(decision.getIdentity()).isNull();
    }

    @Test
    void authenticateRejectsATokenWithoutAUserIdWithoutTouchingTheStore() {
        IdentityDecision decision = service.authenticate(new LoginUser());

        assertThat(decision.getErrorCode()).isEqualTo(ErrorCode.SESSION_REVOKED);
        verifyNoInteractions(redisCacheManager);
    }

    // ==================== API Token 路径 ====================

    @Test
    void apiTokenAccessRejectsADisabledAccountOrAnUnusableTenant() {
        UserIdentitySnapshot disabled = new UserIdentitySnapshot();
        disabled.setUserId(USER_ID);
        disabled.setEnabled(false);
        store.put(IdentityCacheKeys.userIdentity(USER_ID), IdentitySnapshotCodec.write(disabled));
        assertThat(service.checkApiTokenAccess(USER_ID, TENANT_ID).getErrorCode())
                .isEqualTo(ErrorCode.SESSION_ACCOUNT_DISABLED);

        store.remove(IdentityCacheKeys.userIdentity(USER_ID));
        store.put(IdentityCacheKeys.tenantState(TENANT_ID), tenantJson(false, null));
        assertThat(service.checkApiTokenAccess(USER_ID, TENANT_ID).getErrorCode()).isEqualTo(ErrorCode.TENANT_DISABLED);

        store.put(IdentityCacheKeys.tenantState(TENANT_ID), tenantJson(true, null));
        assertThat(service.checkApiTokenAccess(USER_ID, TENANT_ID)).isNull();
    }

    @Test
    void apiTokenAccessIgnoresThePlatformTenantAndFailsClosedWhenTheStoreIsDown() {
        assertThat(service.checkApiTokenAccess(USER_ID, IdentityRevocationPolicy.PLATFORM_TENANT_ID)).isNull();

        when(redisCacheManager.multiGet(anyList())).thenThrow(new IllegalStateException("redis down"));
        assertThat(service.checkApiTokenAccess(USER_ID, TENANT_ID).getErrorCode())
                .isEqualTo(ErrorCode.SERVICE_UNAVAILABLE);
    }

    @Test
    void requireUsableTenantDelegatesToTheTenantStateService() {
        TenantDO tenant = new TenantDO();
        when(tenantStateService.requireUsable(TENANT_ID)).thenReturn(tenant);

        assertThat(service.requireUsableTenant(TENANT_ID)).isSameAs(tenant);
    }

    // ==================== 属主当前权限（API Token scope 收敛） ====================

    @Test
    void currentPermissionsComeFromTheIdentitySnapshotWhenPresent() {
        UserIdentitySnapshot snapshot = new UserIdentitySnapshot();
        snapshot.setUserId(USER_ID);
        snapshot.setRoles(List.of("AGENT_USER"));
        snapshot.setPermissions(List.of("agent:execute", "workflow:*"));
        store.put(IdentityCacheKeys.userIdentity(USER_ID), IdentitySnapshotCodec.write(snapshot));

        assertThat(service.currentPermissions(USER_ID)).containsExactly("agent:execute", "workflow:*");
        verifyNoInteractions(userIdentityMapper);
    }

    @Test
    void superAdminOwnerHoldsEveryPermission() {
        UserIdentitySnapshot snapshot = new UserIdentitySnapshot();
        snapshot.setUserId(USER_ID);
        snapshot.setRoles(List.of("SUPER_ADMIN"));
        snapshot.setPermissions(List.of());
        store.put(IdentityCacheKeys.userIdentity(USER_ID), IdentitySnapshotCodec.write(snapshot));

        assertThat(service.currentPermissions(USER_ID)).containsExactly("*");
    }

    @Test
    void ownerWithoutASnapshotFallsBackToTheDatabase() {
        // 没有登录态的用户没有快照，但其 API Token 仍可能在使用
        when(userIdentityMapper.selectRoleCodesByUserId(USER_ID)).thenReturn(List.of("AGENT_USER"));
        when(userIdentityMapper.selectPermissionCodesByUserId(USER_ID))
                .thenReturn(List.of("agent:execute", "agent:list"));

        assertThat(service.currentPermissions(USER_ID)).containsExactly("agent:execute", "agent:list");
        verify(redisCacheManager).getIdentitySnapshot(USER_ID);
    }

    @Test
    void snapshotReadFailureFallsBackToTheDatabaseInsteadOfGrantingNothing() {
        when(redisCacheManager.getIdentitySnapshot(USER_ID)).thenThrow(new IllegalStateException("redis down"));
        when(userIdentityMapper.selectRoleCodesByUserId(USER_ID)).thenReturn(List.of("SUPER_ADMIN"));
        when(userIdentityMapper.selectPermissionCodesByUserId(USER_ID)).thenReturn(List.of());

        assertThat(service.currentPermissions(USER_ID)).containsExactly("*");
    }

    @Test
    void ownerWithoutAnyPermissionHoldsNone() {
        when(userIdentityMapper.selectRoleCodesByUserId(USER_ID)).thenReturn(null);
        when(userIdentityMapper.selectPermissionCodesByUserId(USER_ID)).thenReturn(null);

        assertThat(service.currentPermissions(USER_ID)).isEmpty();
    }

    // ==================== helpers ====================

    private void signedIn() {
        when(userIdentityMapper.selectUserById(USER_ID)).thenReturn(user(USER_ID, TENANT_ID, 1));
        service.recordLogin(USER_ID, List.of("TENANT_USER"), List.of("agent:execute"));
    }

    private void tenantEnabled() {
        store.put(IdentityCacheKeys.tenantState(TENANT_ID), tenantJson(true, null));
    }

    private static String tenantJson(boolean enabled, Long expireTime) {
        TenantState state = new TenantState();
        state.setTenantId(TENANT_ID);
        state.setEnabled(enabled);
        state.setExpireTime(expireTime);
        return IdentitySnapshotCodec.write(state);
    }

    private UserIdentitySnapshot storedSnapshot(long userId) {
        return IdentitySnapshotCodec.read(store.get(IdentityCacheKeys.userIdentity(userId)), UserIdentitySnapshot.class);
    }

    private static LoginUser tokenUser(String token, long issuedAtEpochSecond) {
        LoginUser user = new LoginUser();
        user.setUserId(USER_ID);
        user.setUsername("alice");
        user.setTenantId(TENANT_ID);
        user.setToken(token);
        user.setLoginTime(issuedAtEpochSecond * 1000);
        return user;
    }

    private static UserDO user(long userId, long tenantId, int status) {
        UserDO user = new UserDO();
        user.setUserId(userId);
        user.setTenantId(tenantId);
        user.setUsername("alice");
        user.setStatus(status);
        return user;
    }

    private static UserIdentityRow row(long userId, String code) {
        UserIdentityRow row = new UserIdentityRow();
        row.setUserId(userId);
        row.setCode(code);
        return row;
    }
}
