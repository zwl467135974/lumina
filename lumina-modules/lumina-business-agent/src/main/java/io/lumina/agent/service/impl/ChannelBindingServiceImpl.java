package io.lumina.agent.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import io.lumina.agent.api.vo.ChannelBindCodeVO;
import io.lumina.agent.api.vo.ChannelIdentityVO;
import io.lumina.agent.channel.ChannelCrypto;
import io.lumina.agent.config.InboundChannelProperties;
import io.lumina.agent.infrastructure.entity.ChannelIdentityDO;
import io.lumina.agent.infrastructure.entity.InboundChannelDO;
import io.lumina.agent.infrastructure.mapper.ChannelIdentityMapper;
import io.lumina.agent.infrastructure.mapper.InboundChannelMapper;
import io.lumina.agent.service.ChannelBindingService;
import io.lumina.agent.service.ChannelConversationService;
import io.lumina.common.core.BaseContext;
import io.lumina.common.core.ErrorCode;
import io.lumina.common.core.LoginContext;
import io.lumina.common.exception.BusinessException;
import io.lumina.common.identity.IdentitySnapshotCodec;
import io.lumina.common.identity.UserIdentitySnapshot;
import io.lumina.framework.cache.RedisCacheManager;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import java.security.SecureRandom;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * IM 用户 ↔ Lumina 账号绑定服务实现
 *
 * @author Lumina Team
 * @since 3.15.0
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ChannelBindingServiceImpl implements ChannelBindingService {

    static final String BIND_KEY_PREFIX = "lumina:channel:bind:code:";

    static final String ATTEMPT_KEY_PREFIX = "lumina:channel:bind:attempts:";

    static final String SUPER_ADMIN = "SUPER_ADMIN";

    /** 去掉 I / O 的 32 字符字母表：8 位绑定码约 40 bit，配合 10 分钟有效期与尝试次数上限 */
    private static final char[] ALPHABET = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789".toCharArray();

    private static final int CODE_CHARS = 8;

    private static final int CODE_GROUP = 4;

    private static final SecureRandom SECURE_RANDOM = new SecureRandom();

    private final ChannelIdentityMapper identityMapper;

    private final InboundChannelMapper channelMapper;

    private final RedisCacheManager redisCacheManager;

    private final InboundChannelProperties properties;

    private final ChannelConversationService conversationService;

    @Override
    public List<ChannelIdentityVO> listMine() {
        Long userId = BaseContext.getUserId();
        if (userId == null) {
            return List.of();
        }
        List<ChannelIdentityDO> identities = identityMapper.selectList(
                new LambdaQueryWrapper<ChannelIdentityDO>().eq(ChannelIdentityDO::getUserId, userId));
        if (identities.isEmpty()) {
            return List.of();
        }
        Map<Long, InboundChannelDO> channels = channelMapper.selectBatchIds(
                        identities.stream().map(ChannelIdentityDO::getChannelId).distinct().toList())
                .stream().collect(Collectors.toMap(InboundChannelDO::getId, Function.identity()));
        return identities.stream().map(identity -> {
            InboundChannelDO channel = channels.get(identity.getChannelId());
            ChannelIdentityVO vo = new ChannelIdentityVO();
            vo.setId(identity.getId());
            vo.setChannelId(identity.getChannelId());
            vo.setChannelName(channel == null ? "" : channel.getName());
            vo.setChannelType(channel == null ? "" : channel.getChannelType());
            vo.setPlatformUserId(identity.getPlatformUserId());
            vo.setPlatformUserName(identity.getPlatformUserName());
            vo.setUserId(identity.getUserId());
            vo.setBoundAt(identity.getBoundAt());
            vo.setLastSeenAt(identity.getLastSeenAt());
            return vo;
        }).toList();
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void unbindMine(Long identityId) {
        ChannelIdentityDO identity = identityId == null ? null : identityMapper.selectById(identityId);
        if (identity == null || !Objects.equals(identity.getUserId(), BaseContext.getUserId())) {
            throw new BusinessException(ErrorCode.NOT_FOUND, "绑定不存在");
        }
        InboundChannelDO channel = channelMapper.selectById(identity.getChannelId());
        identityMapper.deleteById(identityId);
        if (channel != null) {
            conversationService.dropAll(channel, identity.getPlatformUserId());
        }
        log.info("用户自助解绑 IM 账号: channelId={}, identityId={}, userId={}",
                identity.getChannelId(), identityId, identity.getUserId());
    }

    @Override
    public ChannelBindCodeVO issueBindCode(Long channelId) {
        Long userId = BaseContext.getUserId();
        if (userId == null) {
            throw new BusinessException(ErrorCode.UNAUTHORIZED);
        }
        InboundChannelDO channel = channelId == null ? null : channelMapper.selectById(channelId);
        if (channel == null || !channel.enabledNow()) {
            throw new BusinessException(ErrorCode.CHANNEL_NOT_FOUND, "通道不存在或已停用");
        }
        String code = generateCode();
        int ttl = bindTtlSeconds();
        // 值 = 签发人：绑定码只能绑到签发它的账号上
        redisCacheManager.set(BIND_KEY_PREFIX + channel.getId() + ":" + code,
                userId + ":" + channel.getTenantId(), Duration.ofSeconds(ttl));
        log.info("签发 IM 绑定码: channelId={}, userId={}, ttl={}s", channel.getId(), userId, ttl);
        return new ChannelBindCodeVO(channel.getId(), channel.getName(), channel.getChannelType(), code, ttl,
                "绑定 " + code);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public BindOutcome bind(InboundChannelDO channel, String code, String platformUserId, String platformUserName) {
        String normalized = code == null ? "" : code.trim().toUpperCase(java.util.Locale.ROOT);
        String key = BIND_KEY_PREFIX + channel.getId() + ":" + normalized;
        String value = normalized.isEmpty() ? null : redisCacheManager.get(key);
        if (value == null) {
            return lockedOrInvalid(channel, platformUserId);
        }
        String[] parts = value.split(":");
        Long userId;
        Long tenantId;
        try {
            userId = Long.parseLong(parts[0]);
            tenantId = parts.length > 1 ? Long.parseLong(parts[1]) : null;
        } catch (NumberFormatException e) {
            log.error("绑定码内容非法: channelId={}", channel.getId());
            return BindOutcome.INVALID;
        }
        if (tenantId == null || !tenantId.equals(channel.getTenantId())) {
            return BindOutcome.INVALID;
        }
        // 一次性：消费即删（同一用户并发重复提交最多多绑一次同一账号，无害）
        redisCacheManager.delete(key);
        redisCacheManager.delete(attemptKey(channel, platformUserId));

        upsertBinding(channel, platformUserId, platformUserName, userId);
        conversationService.dropAll(channel, platformUserId);
        log.info("IM 用户已绑定 Lumina 账号: channelId={}, userId={}", channel.getId(), userId);
        return BindOutcome.BOUND;
    }

    @Override
    public Resolved resolve(InboundChannelDO channel, String platformUserId) {
        ChannelIdentityDO binding = identityMapper.selectBinding(channel.getTenantId(), channel.getId(), platformUserId);
        if (binding == null || binding.getUserId() == null) {
            return Resolved.UNBOUND;
        }
        Long userId = binding.getUserId();
        // 身份快照（登录态缓存）优先；用户从未登录或快照过期时回源数据库
        UserIdentitySnapshot snapshot = IdentitySnapshotCodec.read(
                redisCacheManager.getIdentitySnapshot(userId), UserIdentitySnapshot.class);
        if (snapshot == null || !Objects.equals(snapshot.getTenantId(), channel.getTenantId())) {
            snapshot = loadFromDatabase(userId, channel.getTenantId());
        }
        if (snapshot == null) {
            log.warn("IM 绑定的 Lumina 账号不可用: channelId={}, userId={}", channel.getId(), userId);
            return new Resolved(null, "绑定的 Lumina 账号不存在、已停用或不属于当前租户，请联系管理员");
        }
        if (!snapshot.isEnabled()) {
            return new Resolved(null, "绑定的 Lumina 账号已停用，请联系管理员");
        }
        List<String> roles = snapshot.getRoles() == null ? List.of() : snapshot.getRoles();
        List<String> permissions = snapshot.getPermissions() == null ? List.of() : snapshot.getPermissions();
        return new Resolved(new LoginContext(channel.getTenantId(), userId, snapshot.getUsername(),
                roles.toArray(new String[0]), permissions.toArray(new String[0])), null);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void unbind(InboundChannelDO channel, String platformUserId) {
        int removed = identityMapper.delete(new LambdaQueryWrapper<ChannelIdentityDO>()
                .eq(ChannelIdentityDO::getTenantId, channel.getTenantId())
                .eq(ChannelIdentityDO::getChannelId, channel.getId())
                .eq(ChannelIdentityDO::getPlatformUserId, platformUserId));
        conversationService.dropAll(channel, platformUserId);
        if (removed > 0) {
            log.info("IM 用户解绑: channelId={}, platformUserId={}", channel.getId(), platformUserId);
        }
    }

    @Override
    public void touchLastSeen(InboundChannelDO channel, String platformUserId) {
        try {
            identityMapper.update(null, new LambdaUpdateWrapper<ChannelIdentityDO>()
                    .eq(ChannelIdentityDO::getTenantId, channel.getTenantId())
                    .eq(ChannelIdentityDO::getChannelId, channel.getId())
                    .eq(ChannelIdentityDO::getPlatformUserId, platformUserId)
                    .set(ChannelIdentityDO::getLastSeenAt, LocalDateTime.now()));
        } catch (Exception e) {
            log.warn("刷新 IM 用户最近活跃时间失败: channelId={}", channel.getId());
        }
    }

    // ==================== 内部方法 ====================

    private BindOutcome lockedOrInvalid(InboundChannelDO channel, String platformUserId) {
        // 只在输错时计数：正确的绑定码不会被别人猜错所连累
        long attempts = redisCacheManager.incrementAndGetWithExpire(attemptKey(channel, platformUserId),
                Duration.ofSeconds(bindTtlSeconds()));
        int max = Math.max(1, properties.getBindMaxAttempts());
        if (attempts >= max) {
            log.warn("IM 绑定码尝试次数达到上限: channelId={}", channel.getId());
            return BindOutcome.LOCKED;
        }
        return BindOutcome.INVALID;
    }

    private String attemptKey(InboundChannelDO channel, String platformUserId) {
        return ATTEMPT_KEY_PREFIX + channel.getId() + ":" + ChannelCrypto.sha256Hex(platformUserId);
    }

    private void upsertBinding(InboundChannelDO channel, String platformUserId, String platformUserName, Long userId) {
        LocalDateTime now = LocalDateTime.now();
        ChannelIdentityDO existing = identityMapper.selectBinding(channel.getTenantId(), channel.getId(), platformUserId);
        if (existing != null) {
            existing.setUserId(userId);
            existing.setPlatformUserName(StringUtils.hasText(platformUserName) ? platformUserName : "");
            existing.setBoundAt(now);
            existing.setLastSeenAt(now);
            identityMapper.updateById(existing);
            return;
        }
        ChannelIdentityDO identity = new ChannelIdentityDO();
        identity.setTenantId(channel.getTenantId());
        identity.setChannelId(channel.getId());
        identity.setPlatformUserId(platformUserId);
        identity.setPlatformUserName(StringUtils.hasText(platformUserName) ? platformUserName : "");
        identity.setUserId(userId);
        identity.setBoundAt(now);
        identity.setLastSeenAt(now);
        try {
            identityMapper.insert(identity);
        } catch (DuplicateKeyException e) {
            existing = identityMapper.selectBinding(channel.getTenantId(), channel.getId(), platformUserId);
            if (existing == null) {
                throw e;
            }
            existing.setUserId(userId);
            existing.setPlatformUserName(identity.getPlatformUserName());
            existing.setBoundAt(now);
            existing.setLastSeenAt(now);
            identityMapper.updateById(existing);
        }
    }

    /** 回源数据库：账号存在、属于通道租户、未停用；角色与权限口径与登录态一致 */
    private UserIdentitySnapshot loadFromDatabase(Long userId, Long tenantId) {
        String username = identityMapper.selectActiveUsername(userId, tenantId);
        if (username == null) {
            return null;
        }
        List<String> roles = identityMapper.selectRoleCodes(userId);
        List<String> permissions = roles.contains(SUPER_ADMIN) ? List.of("*") : identityMapper.selectPermissionCodes(userId);
        UserIdentitySnapshot snapshot = new UserIdentitySnapshot();
        snapshot.setUserId(userId);
        snapshot.setTenantId(tenantId);
        snapshot.setUsername(username);
        snapshot.setRoles(roles);
        snapshot.setPermissions(permissions);
        snapshot.setEnabled(true);
        return snapshot;
    }

    static String generateCode() {
        StringBuilder code = new StringBuilder(CODE_CHARS + 1);
        for (int i = 0; i < CODE_CHARS; i++) {
            if (i == CODE_GROUP) {
                code.append('-');
            }
            code.append(ALPHABET[SECURE_RANDOM.nextInt(ALPHABET.length)]);
        }
        return code.toString();
    }

    private int bindTtlSeconds() {
        return Math.max(30, properties.getBindCodeTtlSeconds());
    }
}
