package io.lumina.base.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import io.lumina.base.api.dto.apitoken.CreateApiTokenDTO;
import io.lumina.base.api.vo.apitoken.ApiTokenUserVO;
import io.lumina.base.api.vo.apitoken.ApiTokenVO;
import io.lumina.base.infrastructure.entity.ApiTokenDO;
import io.lumina.base.infrastructure.entity.UserDO;
import io.lumina.base.infrastructure.mapper.ApiTokenMapper;
import io.lumina.base.infrastructure.mapper.UserMapper;
import io.lumina.base.service.ApiTokenService;
import io.lumina.base.service.UserIdentityService;
import io.lumina.common.core.BaseContext;
import io.lumina.common.core.ErrorCode;
import io.lumina.common.exception.BusinessException;
import io.lumina.common.identity.IdentityDecision;
import io.lumina.framework.cache.RedisCacheManager;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.BeanUtils;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.Executor;
import java.util.stream.Collectors;

/**
 * API Token 服务实现
 *
 * <p>明文格式：{@code sk-} + 32 位 Base62 随机串；DB 仅存 SHA-256 哈希。
 * 校验结果经 {@link RedisCacheManager} 缓存 5 分钟，撤销时立即失效。
 *
 * <p>最小权限：Token 的 scope 不能超过属主自己的权限——签发时逐项校验，校验时再与属主当前权限取交集。
 * 否则任何能建 Token 的用户都能给自己签任意 scope，而 scope 在开放协议面（/v1/**、/mcp）上就是权限。
 *
 * @author Lumina Team
 * @since 3.4.0
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ApiTokenServiceImpl implements ApiTokenService {

    /**
     * Token 明文前缀
     */
    private static final String TOKEN_PREFIX = "sk-";

    /**
     * 随机部分长度（Base62 字符数）
     */
    private static final int TOKEN_RANDOM_LENGTH = 32;

    /**
     * Base62 字符表
     */
    private static final String BASE62_ALPHABET =
            "0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz";

    /**
     * 校验缓存 Key 前缀
     */
    private static final String TOKEN_CACHE_KEY_PREFIX = "api_token:";

    /**
     * 校验缓存 TTL
     */
    private static final Duration TOKEN_CACHE_TTL = Duration.ofMinutes(5);

    /**
     * Token 用户默认角色（避免赋予管理角色）
     */
    private static final String DEFAULT_TOKEN_ROLE = "API_CLIENT";

    /**
     * Agent 凭据默认角色（独立主体，非管理员）
     */
    private static final String AGENT_TOKEN_ROLE = "AGENT_CLIENT";

    /**
     * 默认权限范围
     */
    private static final String DEFAULT_SCOPES = "agent:execute";

    private static final SecureRandom SECURE_RANDOM = new SecureRandom();

    private final ApiTokenMapper apiTokenMapper;

    private final UserMapper userMapper;

    private final RedisCacheManager redisCacheManager;

    private final UserIdentityService userIdentityService;

    /** Agent 短期凭据校验（D5 身份） */
    private final io.lumina.base.infrastructure.mapper.AgentCredentialValidationMapper agentCredentialValidationMapper;

    /**
     * 异步更新 last_used_at 用线程池（复用审计线程池，写失败不影响主流程）
     */
    @org.springframework.beans.factory.annotation.Autowired
    @Qualifier("auditExecutor")
    private Executor auditExecutor;

    @Override
    @Transactional(rollbackFor = Exception.class)
    public ApiTokenVO createToken(CreateApiTokenDTO dto) {
        Long userId = BaseContext.getUserId();
        if (userId == null) {
            throw new BusinessException(ErrorCode.UNAUTHORIZED);
        }
        Long tenantId = BaseContext.getTenantId() != null ? BaseContext.getTenantId() : 0L;

        // 生成明文并哈希（明文只在本次返回，DB 不存）
        String cleartext = TOKEN_PREFIX + randomBase62(TOKEN_RANDOM_LENGTH);
        String hash = sha256Hex(cleartext);

        ApiTokenDO tokenDO = new ApiTokenDO();
        tokenDO.setTokenHash(hash);
        tokenDO.setUserId(userId);
        tokenDO.setTenantId(tenantId);
        tokenDO.setName(dto.getName());
        tokenDO.setScopes(resolveRequestedScopes(dto.getScopes()));
        tokenDO.setStatus(1);
        if (dto.getExpiresInDays() != null) {
            tokenDO.setExpiresAt(LocalDateTime.now().plusDays(dto.getExpiresInDays()));
        }
        apiTokenMapper.insert(tokenDO);

        log.info("创建 API Token: id={}, userId={}, name={}", tokenDO.getId(), userId, dto.getName());

        ApiTokenVO vo = toVO(tokenDO);
        vo.setToken(cleartext);
        return vo;
    }

    @Override
    public ApiTokenUserVO validateToken(String cleartext) {
        if (!StringUtils.hasText(cleartext) || !cleartext.startsWith(TOKEN_PREFIX)) {
            return null;
        }
        String hash = sha256Hex(cleartext);
        String cacheKey = TOKEN_CACHE_KEY_PREFIX + hash;

        // 先查 Redis 缓存（命中时仍需二次校验过期时间）
        ApiTokenUserVO cached = redisCacheManager.get(cacheKey);
        if (cached != null) {
            if (isExpired(cached.getExpiresAt())) {
                redisCacheManager.delete(cacheKey);
                return null;
            }
            // 缓存窗口内账号可能已被停用、租户可能已停用或到期：每次校验都补一次即时判断
            if (accessDenied(cached)) {
                redisCacheManager.delete(cacheKey);
                return null;
            }
            return withOwnerPermissions(cached);
        }

        // 回源 DB
        ApiTokenDO tokenDO = apiTokenMapper.selectValidByHash(hash);
        if (tokenDO == null) {
            // 不是用户 API Token：尝试 Agent 短期凭据（D5，每次回源 DB，撤销/暂停立即生效）
            return validateAgentCredential(hash);
        }
        if (isExpired(tokenDO.getExpiresAt())) {
            return null;
        }

        UserDO userDO = userMapper.selectByUserId(tokenDO.getUserId());
        if (userDO == null || userDO.getStatus() == null || userDO.getStatus() != 1) {
            log.warn("API Token 关联用户不存在或已禁用: tokenId={}, userId={}", tokenDO.getId(), tokenDO.getUserId());
            return null;
        }

        ApiTokenUserVO userVO = new ApiTokenUserVO();
        userVO.setUserId(userDO.getUserId());
        userVO.setUsername(userDO.getUsername());
        userVO.setTenantId(tokenDO.getTenantId());
        userVO.setScopes(tokenDO.getScopes());
        userVO.setRoles(DEFAULT_TOKEN_ROLE);
        userVO.setExpiresAt(tokenDO.getExpiresAt());

        if (accessDenied(userVO)) {
            return null;
        }

        // 缓存里保存 Token 自身申请的 scope；下发给调用方的是与属主当前权限的交集（见 withOwnerPermissions）
        redisCacheManager.set(cacheKey, userVO, TOKEN_CACHE_TTL);

        // 异步更新最后使用时间（不阻塞校验；缓存命中期间不重复更新，粒度约 5 分钟）
        Long tokenId = tokenDO.getId();
        if (auditExecutor != null) {
            auditExecutor.execute(() -> {
                try {
                    apiTokenMapper.updateLastUsedAt(tokenId);
                } catch (Exception e) {
                    log.debug("更新 API Token 最后使用时间失败（不影响校验）: id={}, error={}",
                            tokenId, e.getMessage());
                }
            });
        }

        return withOwnerPermissions(userVO);
    }

    /**
     * 规范化并校验申请的 scope：去空白、去重，且每一项都不能超过创建者自己的权限
     *
     * <p>Token 是属主的延伸，不能成为提权通道：scope 会在开放协议面（{@code /v1/**}）与 MCP 端点
     * （{@code /mcp}）上直接作为权限生效，签发一个超出自己权限的 Token 等于绕过角色授权。
     */
    private String resolveRequestedScopes(String requested) {
        List<String> scopes = StringUtils.hasText(requested)
                ? Arrays.stream(requested.split(",")).map(String::trim)
                        .filter(scope -> !scope.isEmpty()).distinct().toList()
                : List.of(DEFAULT_SCOPES);
        if (scopes.isEmpty()) {
            throw new BusinessException(ErrorCode.API_TOKEN_SCOPE_EXCEEDS_OWNER, "权限范围不能为空");
        }
        List<String> exceeded = scopes.stream().filter(scope -> !BaseContext.hasPermission(scope)).toList();
        if (!exceeded.isEmpty()) {
            throw new BusinessException(ErrorCode.API_TOKEN_SCOPE_EXCEEDS_OWNER,
                    "你没有以下权限，无法授予 Token: " + String.join(", ", exceeded));
        }
        return String.join(",", scopes);
    }

    /**
     * 把 Token 的 scope 收敛到属主当前权限之内，返回收敛后的副本
     *
     * <p>每次校验都做（含缓存命中）：属主的权限被收回后 Token 立即失去对应的 scope，不必等 5 分钟缓存过期。
     * Agent 凭据不走这里——它的 scope 由凭据签发规则约束，没有"属主用户"可收敛。
     */
    private ApiTokenUserVO withOwnerPermissions(ApiTokenUserVO userVO) {
        if (userVO.getUserId() == null || !StringUtils.hasText(userVO.getScopes())) {
            return userVO;
        }
        ApiTokenUserVO effective = new ApiTokenUserVO();
        BeanUtils.copyProperties(userVO, effective);
        List<String> granted = userIdentityService.currentPermissions(userVO.getUserId());
        String scopes = Arrays.stream(userVO.getScopes().split(","))
                .map(String::trim).filter(scope -> !scope.isEmpty())
                .filter(scope -> grantsAny(granted, scope))
                .collect(Collectors.joining(","));
        if (!scopes.equals(userVO.getScopes())) {
            log.info("API Token scope 已按属主当前权限收敛: userId={}, requested={}, effective={}",
                    userVO.getUserId(), userVO.getScopes(), scopes);
        }
        effective.setScopes(scopes);
        return effective;
    }

    /**
     * granted 是否授予 scope：精确相等，或以 {@code *} 结尾的前缀匹配（与 {@code BaseContext.hasPermission} 一致）
     */
    static boolean grantsAny(List<String> granted, String scope) {
        return granted != null && granted.stream().anyMatch(code -> code.equals(scope)
                || (code.endsWith("*") && scope.startsWith(code.substring(0, code.length() - 1))));
    }

    /**
     * 校验 Agent 短期凭据（sk-agent-...）
     *
     * <p>每次回源 DB（不缓存）：凭据撤销、过期、Agent 停用/暂停/退役、租户不一致都会立即失败。
     * 通过后返回的身份 userId 为空、agentId 非空——Agent 作为独立主体参与鉴权与审计归因。
     */
    private ApiTokenUserVO validateAgentCredential(String hash) {
        if (agentCredentialValidationMapper == null) {
            return null;
        }
        io.lumina.base.infrastructure.entity.AgentCredentialValidationRow row =
                agentCredentialValidationMapper.selectByHash(hash);
        if (row == null) {
            return null;
        }
        if (row.getRevoked() != null && row.getRevoked() != 0) {
            return null;
        }
        if (row.getExpiresAt() == null || !row.getExpiresAt().isAfter(LocalDateTime.now())) {
            return null;
        }
        if (row.getAgentStatus() == null || row.getAgentStatus() != 1) {
            log.warn("Agent 凭据所属 Agent 已停用: credentialId={}, agentId={}",
                    row.getCredentialId(), row.getAgentId());
            return null;
        }
        if (!"ACTIVE".equals(row.getLifecycleStatus())) {
            log.warn("Agent 凭据所属 Agent 非 ACTIVE 生命周期: credentialId={}, agentId={}, lifecycle={}",
                    row.getCredentialId(), row.getAgentId(), row.getLifecycleStatus());
            return null;
        }
        if (row.getTenantId() == null || !row.getTenantId().equals(row.getAgentTenantId())) {
            log.warn("Agent 凭据租户与 Agent 不一致: credentialId={}, credentialTenant={}, agentTenant={}",
                    row.getCredentialId(), row.getTenantId(), row.getAgentTenantId());
            return null;
        }

        ApiTokenUserVO userVO = new ApiTokenUserVO();
        userVO.setAgentId(row.getAgentId());
        userVO.setUserId(null);
        userVO.setUsername(row.getAgentName() != null ? row.getAgentName() : "agent-" + row.getAgentId());
        userVO.setTenantId(row.getTenantId());
        userVO.setScopes(row.getScopes() != null ? row.getScopes() : DEFAULT_SCOPES);
        userVO.setRoles(AGENT_TOKEN_ROLE);
        userVO.setExpiresAt(row.getExpiresAt());

        // 异步更新最后使用时间（写失败不影响校验）
        if (auditExecutor != null) {
            String credentialId = row.getCredentialId();
            auditExecutor.execute(() -> {
                try {
                    agentCredentialValidationMapper.updateLastUsedAt(credentialId);
                } catch (Exception e) {
                    log.debug("更新 Agent 凭据最后使用时间失败（不影响校验）: id={}, error={}",
                            credentialId, e.getMessage());
                }
            });
        }
        return userVO;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void revokeToken(Long id) {
        Long userId = BaseContext.getUserId();
        ApiTokenDO tokenDO = apiTokenMapper.selectById(id);
        if (tokenDO == null) {
            throw new BusinessException(ErrorCode.NOT_FOUND, "API Token 不存在 id=" + id);
        }
        if (userId == null || !userId.equals(tokenDO.getUserId())) {
            throw new BusinessException(ErrorCode.FORBIDDEN, "只能撤销自己的 API Token");
        }

        apiTokenMapper.deleteById(id);
        // 立即失效缓存，保证撤销后下一次调用返回 401
        redisCacheManager.delete(TOKEN_CACHE_KEY_PREFIX + tokenDO.getTokenHash());

        log.info("撤销 API Token: id={}, userId={}", id, userId);
    }

    @Override
    public List<ApiTokenVO> listTokens(Long userId) {
        LambdaQueryWrapper<ApiTokenDO> wrapper = new LambdaQueryWrapper<>();
        wrapper.eq(ApiTokenDO::getUserId, userId);
        wrapper.orderByDesc(ApiTokenDO::getCreateTime);
        return apiTokenMapper.selectList(wrapper).stream()
                .map(this::toVO)
                .collect(Collectors.toList());
    }

    @Override
    public void evictCachesForUser(Long userId) {
        List<ApiTokenDO> tokens = apiTokenMapper.selectList(new LambdaQueryWrapper<ApiTokenDO>()
                .eq(ApiTokenDO::getUserId, userId));
        for (ApiTokenDO token : tokens) {
            redisCacheManager.delete(TOKEN_CACHE_KEY_PREFIX + token.getTokenHash());
        }
        log.info("清除用户 API Token 校验缓存: userId={}, count={}", userId, tokens.size());
    }

    /**
     * 账号或租户当前不可用
     */
    private boolean accessDenied(ApiTokenUserVO userVO) {
        IdentityDecision decision = userIdentityService.checkApiTokenAccess(
                userVO.getUserId(), userVO.getTenantId());
        if (decision == null) {
            return false;
        }
        log.warn("API Token 访问被拒绝: userId={}, tenantId={}, reason={}",
                userVO.getUserId(), userVO.getTenantId(), decision.getReason());
        return true;
    }

    /**
     * DO → VO 转换（不含哈希与明文）
     */
    private ApiTokenVO toVO(ApiTokenDO tokenDO) {
        ApiTokenVO vo = new ApiTokenVO();
        BeanUtils.copyProperties(tokenDO, vo);
        return vo;
    }

    /**
     * 判断是否已过期（null=永不过期）
     */
    private boolean isExpired(LocalDateTime expiresAt) {
        return expiresAt != null && !expiresAt.isAfter(LocalDateTime.now());
    }

    /**
     * 生成 Base62 随机串
     */
    private String randomBase62(int length) {
        StringBuilder sb = new StringBuilder(length);
        for (int i = 0; i < length; i++) {
            sb.append(BASE62_ALPHABET.charAt(SECURE_RANDOM.nextInt(BASE62_ALPHABET.length())));
        }
        return sb.toString();
    }

    /**
     * SHA-256 哈希（hex 小写，64 字符）
     */
    private String sha256Hex(String input) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] bytes = digest.digest(input.getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder(bytes.length * 2);
            for (byte b : bytes) {
                sb.append(Character.forDigit((b >> 4) & 0xF, 16));
                sb.append(Character.forDigit(b & 0xF, 16));
            }
            return sb.toString();
        } catch (NoSuchAlgorithmException e) {
            throw new BusinessException(ErrorCode.CRYPTO_FAILED, "SHA-256 算法不可用", e);
        }
    }
}
