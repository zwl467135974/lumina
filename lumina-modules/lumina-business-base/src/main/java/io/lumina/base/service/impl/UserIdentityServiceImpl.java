package io.lumina.base.service.impl;

import io.lumina.base.infrastructure.entity.TenantDO;
import io.lumina.base.infrastructure.entity.UserDO;
import io.lumina.base.infrastructure.entity.UserIdentityRow;
import io.lumina.base.infrastructure.mapper.UserIdentityMapper;
import io.lumina.base.service.TenantStateService;
import io.lumina.base.service.UserIdentityService;
import io.lumina.common.core.ErrorCode;
import io.lumina.common.core.LoginUser;
import io.lumina.common.exception.BusinessException;
import io.lumina.common.identity.IdentityCacheKeys;
import io.lumina.common.identity.IdentityDecision;
import io.lumina.common.identity.IdentityRevocationPolicy;
import io.lumina.common.identity.IdentitySnapshotCodec;
import io.lumina.common.identity.UserIdentitySnapshot;
import io.lumina.common.util.JwtUtil;
import io.lumina.framework.cache.RedisCacheManager;
import io.lumina.framework.config.RevocationProperties;
import io.lumina.framework.tx.AfterCommitExecutor;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * 用户身份服务实现
 *
 * <p>快照的生命周期见 {@link UserIdentityService}。读取侧只做一次 Redis 往返
 * （黑名单 + 身份快照 + 租户状态用 MGET 一起取），判定本身在
 * {@link IdentityRevocationPolicy} 里，与网关共用同一段规则。
 *
 * @author Lumina Team
 * @since 3.15.0
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class UserIdentityServiceImpl implements UserIdentityService {

    /** 快照在 Token 有效期之外多保留的时间：覆盖各节点时钟偏差与滚动升级 */
    static final Duration SNAPSHOT_TTL_MARGIN = Duration.ofHours(24);

    /** IN 列表分片大小 */
    private static final int CHUNK_SIZE = 500;

    private final UserIdentityMapper userIdentityMapper;

    private final RedisCacheManager redisCacheManager;

    private final JwtUtil jwtUtil;

    private final RevocationProperties revocationProperties;

    private final TenantStateService tenantStateService;

    @Override
    public void recordLogin(Long userId, List<String> roles, List<String> permissions) {
        UserDO user = requireUser(userId);
        save(build(user, roles, permissions, readSnapshot(userId)));
        // 登录是租户状态最自然的续期点：网关只认缓存里的租户状态，缺失时用户无法通过认证
        tenantStateService.refresh(user.getTenantId());
    }

    @Override
    public void refreshAfterCommit(Long userId) {
        AfterCommitExecutor.execute(() -> safeRefresh(List.of(userId)));
    }

    @Override
    public void refreshByRoleAfterCommit(Long roleId) {
        if (roleId == null) {
            return;
        }
        AfterCommitExecutor.execute(() -> safeRefresh(userIdentityMapper.selectUserIdsByRoleId(roleId)));
    }

    @Override
    public void refreshByPermissionAfterCommit(Long permissionId) {
        if (permissionId == null) {
            return;
        }
        AfterCommitExecutor.execute(() ->
                safeRefresh(userIdentityMapper.selectUserIdsByPermissionId(permissionId)));
    }

    @Override
    public void revokeSessions(Long userId) {
        requireUser(userId);
        UserIdentitySnapshot existing = readSnapshot(userId);
        if (existing == null) {
            // 没有快照就没有能通过认证的会话（快照有效期不短于 Token 有效期）
            log.info("撤销会话：用户没有登录态: userId={}", userId);
            return;
        }
        existing.setMinIat(Instant.now().getEpochSecond() + 1);
        save(existing);
        log.info("撤销用户全部会话: userId={}, minIat={}", userId, existing.getMinIat());
    }

    @Override
    public void purgeAfterCommit(Long userId) {
        AfterCommitExecutor.execute(() -> {
            try {
                redisCacheManager.evictIdentitySnapshot(userId);
            } catch (Exception e) {
                // 撤销已在事务内完成（会话下限已抬高），这里只是清理残留
                log.error("清除身份快照失败: userId={}", userId, e);
            }
        });
    }

    @Override
    public IdentityDecision authenticate(LoginUser tokenUser) {
        if (tokenUser == null || tokenUser.getUserId() == null) {
            return IdentityDecision.revoked(ErrorCode.SESSION_REVOKED, "Token 缺少用户标识");
        }
        boolean failClosed = revocationProperties.isFailClosed();
        long now = Instant.now().getEpochSecond();
        long issuedAt = tokenUser.getLoginTime() != null ? tokenUser.getLoginTime() / 1000 : 0L;

        IdentityRevocationPolicy.Evidence evidence;
        try {
            evidence = loadEvidence(tokenUser);
        } catch (Exception e) {
            log.error("读取会话撤销状态失败: userId={}, failMode={}",
                    tokenUser.getUserId(), revocationProperties.getFailMode(), e);
            return IdentityRevocationPolicy.evaluate(issuedAt, tokenUser.getTenantId(),
                    IdentityRevocationPolicy.Evidence.unavailable(), failClosed, now);
        }
        return IdentityRevocationPolicy.evaluate(issuedAt, tokenUser.getTenantId(), evidence, failClosed, now);
    }

    @Override
    public boolean applyCurrentIdentity(LoginUser loginUser) {
        if (loginUser == null || loginUser.getUserId() == null) {
            return false;
        }
        UserIdentitySnapshot identity;
        try {
            identity = readSnapshot(loginUser.getUserId());
        } catch (Exception e) {
            // 只影响展示（菜单 / 权限按钮）：读不到快照就沿用 JWT claims，接口权限仍由认证链路把关
            log.warn("读取身份快照失败，沿用 JWT claims: userId={}", loginUser.getUserId(), e);
            return false;
        }
        if (identity == null) {
            return false;
        }
        loginUser.setUsername(identity.getUsername());
        loginUser.setTenantId(identity.getTenantId());
        loginUser.setRoles(identity.getRoles().toArray(new String[0]));
        loginUser.setPermissions(identity.getPermissions().toArray(new String[0]));
        return true;
    }

    @Override
    public IdentityDecision checkApiTokenAccess(Long userId, Long tenantId) {
        boolean failClosed = revocationProperties.isFailClosed();
        List<String> values;
        try {
            values = redisCacheManager.multiGet(List.of(
                    IdentityCacheKeys.userIdentity(userId), IdentityCacheKeys.tenantState(tenantId)));
        } catch (Exception e) {
            log.error("读取 API Token 访问状态失败: userId={}, tenantId={}", userId, tenantId, e);
            return failClosed ? IdentityDecision.unavailable("撤销状态存储不可用（fail-closed）") : null;
        }
        UserIdentitySnapshot identity = IdentitySnapshotCodec.read(values.get(0), UserIdentitySnapshot.class);
        if (identity != null && !identity.isEnabled()) {
            return IdentityDecision.revoked(ErrorCode.SESSION_ACCOUNT_DISABLED, "账号已停用");
        }
        return IdentityRevocationPolicy.checkTenant(tenantId, values.get(1), Instant.now().getEpochSecond());
    }

    @Override
    public List<String> currentPermissions(Long userId) {
        UserIdentitySnapshot snapshot = null;
        try {
            snapshot = readSnapshot(userId);
        } catch (Exception e) {
            // 快照只是缓存：读不到就回源，属主权限以数据库为准
            log.warn("读取身份快照失败，属主权限回源数据库: userId={}", userId, e);
        }
        if (snapshot != null) {
            return effectivePermissions(snapshot.getRoles(), snapshot.getPermissions());
        }
        // 没有登录态的用户没有快照，但其 API Token 仍可能在使用
        return effectivePermissions(userIdentityMapper.selectRoleCodesByUserId(userId),
                userIdentityMapper.selectPermissionCodesByUserId(userId));
    }

    /**
     * 超级管理员折叠为通配符，其余保持权限码原样（含通配前缀）
     */
    static List<String> effectivePermissions(List<String> roles, List<String> permissions) {
        if (roles != null && roles.contains("SUPER_ADMIN")) {
            return List.of("*");
        }
        return permissions != null ? List.copyOf(permissions) : List.of();
    }

    @Override
    public TenantDO requireUsableTenant(Long tenantId) {
        return tenantStateService.requireUsable(tenantId);
    }

    /**
     * 一次往返取齐黑名单、身份快照、租户状态
     */
    private IdentityRevocationPolicy.Evidence loadEvidence(LoginUser tokenUser) {
        Long tenantId = tokenUser.getTenantId() != null ? tokenUser.getTenantId() : IdentityRevocationPolicy.PLATFORM_TENANT_ID;
        List<String> values = redisCacheManager.multiGet(List.of(
                IdentityCacheKeys.tokenBlacklist(tokenUser.getToken()),
                IdentityCacheKeys.userIdentity(tokenUser.getUserId()),
                IdentityCacheKeys.tenantState(tenantId)));
        // 黑名单只看键是否存在；平台租户没有租户状态，对应位置恒为 null
        return new IdentityRevocationPolicy.Evidence(true, values.get(0) != null, values.get(1), values.get(2));
    }

    /**
     * 提交后的刷新失败不能影响已成功的请求；但也不能让过期快照继续生效——退而清除快照，
     * 相关用户重新登录时即以最新数据重建
     */
    private void safeRefresh(List<Long> userIds) {
        if (userIds == null || userIds.isEmpty()) {
            return;
        }
        try {
            refreshAll(userIds);
        } catch (Exception e) {
            log.error("刷新身份快照失败，改为清除快照（相关用户需重新登录）: count={}", userIds.size(), e);
            for (Long userId : userIds) {
                try {
                    redisCacheManager.evictIdentitySnapshot(userId);
                } catch (Exception ex) {
                    log.error("清除身份快照失败: userId={}", userId, ex);
                }
            }
        }
    }

    /**
     * 刷新一批用户的快照：只处理已有登录态的用户；每批用三条 SQL 取齐数据
     */
    private void refreshAll(Collection<Long> userIds) {
        List<Long> targets = userIds.stream().filter(Objects::nonNull).distinct().toList();
        for (int from = 0; from < targets.size(); from += CHUNK_SIZE) {
            List<Long> chunk = targets.subList(from, Math.min(from + CHUNK_SIZE, targets.size()));
            refreshChunk(chunk);
        }
    }

    private void refreshChunk(List<Long> userIds) {
        List<String> stored = redisCacheManager.multiGet(
                userIds.stream().map(IdentityCacheKeys::userIdentity).toList());

        Map<Long, UserIdentitySnapshot> previous = new LinkedHashMap<>();
        for (int i = 0; i < userIds.size(); i++) {
            UserIdentitySnapshot snapshot = IdentitySnapshotCodec.read(stored.get(i), UserIdentitySnapshot.class);
            if (snapshot != null) {
                previous.put(userIds.get(i), snapshot);
            }
        }
        if (previous.isEmpty()) {
            // 没有登录态的用户不需要快照：登录时会按最新数据建立
            return;
        }

        Map<Long, UserDO> users = userIdentityMapper.selectUsersByIds(userIds).stream()
                .collect(Collectors.toMap(UserDO::getUserId, Function.identity()));
        Map<Long, List<String>> roles = groupByUser(userIdentityMapper.selectRoleCodesByUserIds(userIds));
        Map<Long, List<String>> permissions = groupByUser(userIdentityMapper.selectPermissionCodesByUserIds(userIds));

        for (Long userId : previous.keySet()) {
            UserDO user = users.get(userId);
            if (user == null) {
                // 用户已被删除（可能绕过本服务直接改库）：清掉快照，会话随之失效
                redisCacheManager.evictIdentitySnapshot(userId);
                continue;
            }
            save(build(user, roles.getOrDefault(userId, List.of()),
                    permissions.getOrDefault(userId, List.of()), previous.get(userId)));
        }
        log.debug("刷新身份快照: requested={}, refreshed={}", userIds.size(), users.size());
    }

    private static Map<Long, List<String>> groupByUser(List<UserIdentityRow> rows) {
        Map<Long, List<String>> grouped = new LinkedHashMap<>();
        for (UserIdentityRow row : rows) {
            grouped.computeIfAbsent(row.getUserId(), id -> new ArrayList<>()).add(row.getCode());
        }
        return grouped;
    }

    private UserIdentitySnapshot build(UserDO user, List<String> roles, List<String> permissions,
                                       UserIdentitySnapshot previous) {
        UserIdentitySnapshot snapshot = new UserIdentitySnapshot();
        snapshot.setUserId(user.getUserId());
        snapshot.setTenantId(user.getTenantId());
        snapshot.setUsername(user.getUsername());
        snapshot.setRoles(roles != null ? new ArrayList<>(roles) : new ArrayList<>());
        snapshot.setPermissions(permissions != null ? new ArrayList<>(permissions) : new ArrayList<>());
        snapshot.setEnabled(user.getStatus() != null && user.getStatus() == 1);
        // 会话下限只能保持或抬高：刷新、重新登录都不能让被撤销的会话复活
        snapshot.setMinIat(previous != null ? previous.getMinIat() : 0L);
        snapshot.setRefreshedAt(Instant.now().getEpochSecond());
        return snapshot;
    }

    private void save(UserIdentitySnapshot snapshot) {
        redisCacheManager.cacheIdentitySnapshot(snapshot.getUserId(),
                IdentitySnapshotCodec.write(snapshot), snapshotTtl());
    }

    /** 快照有效期不短于 Token 有效期，否则仍然有效的会话会被要求重新登录 */
    private Duration snapshotTtl() {
        return Duration.ofMillis(jwtUtil.getExpirationTime()).plus(SNAPSHOT_TTL_MARGIN);
    }

    private UserIdentitySnapshot readSnapshot(Long userId) {
        return IdentitySnapshotCodec.read(redisCacheManager.getIdentitySnapshot(userId), UserIdentitySnapshot.class);
    }

    private UserDO requireUser(Long userId) {
        UserDO user = userIdentityMapper.selectUserById(userId);
        if (user == null) {
            throw new BusinessException(ErrorCode.USER_NOT_FOUND);
        }
        return user;
    }
}
