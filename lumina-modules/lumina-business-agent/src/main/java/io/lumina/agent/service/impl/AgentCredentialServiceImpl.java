package io.lumina.agent.service.impl;

import io.lumina.agent.api.dto.CreateAgentCredentialDTO;
import io.lumina.agent.api.vo.AgentCredentialVO;
import io.lumina.agent.domain.model.Agent;
import io.lumina.agent.infrastructure.entity.AgentCredentialDO;
import io.lumina.agent.infrastructure.mapper.AgentCredentialMapper;
import io.lumina.agent.service.AgentCredentialService;
import io.lumina.agent.service.AgentService;
import io.lumina.common.core.BaseContext;
import io.lumina.common.core.ErrorCode;
import io.lumina.common.exception.BusinessException;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/**
 * Agent 短期凭据服务实现（D5）
 *
 * @author Lumina Team
 * @since 3.15.0
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class AgentCredentialServiceImpl implements AgentCredentialService {

    /** 明文前缀（仍以 sk- 开头，复用现有 API Token 认证链路） */
    static final String TOKEN_PREFIX = "sk-agent-";

    /** 随机部分长度（Base62） */
    private static final int TOKEN_RANDOM_LENGTH = 32;

    private static final String BASE62_ALPHABET =
            "0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz";

    private static final String DEFAULT_SCOPE = "agent:execute";

    private static final Set<String> ALLOWED_SCOPES = Set.of("agent:execute");

    private static final int DEFAULT_TTL_SECONDS = 3600;

    private static final int MIN_TTL_SECONDS = 60;

    private static final int MAX_TTL_SECONDS = 86400;

    private static final SecureRandom SECURE_RANDOM = new SecureRandom();

    private final AgentService agentService;

    private final AgentCredentialMapper agentCredentialMapper;

    @Override
    public List<AgentCredentialVO> listCredentials(Long agentId) {
        Agent agent = agentService.getAgentById(agentId);
        Long tenantId = tenantIdOf(agent);
        List<AgentCredentialVO> list = new ArrayList<>();
        for (AgentCredentialDO credential : agentCredentialMapper.selectByAgent(agentId, tenantId)) {
            list.add(toVO(credential));
        }
        return list;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public AgentCredentialVO issueCredential(Long agentId, CreateAgentCredentialDTO dto) {
        Agent agent = agentService.getAgentById(agentId);
        // 仅 ACTIVE 且启用的 Agent 可签发凭据
        agent.ensureExecutable();

        int ttlSeconds = dto != null && dto.getTtlSeconds() != null ? dto.getTtlSeconds() : DEFAULT_TTL_SECONDS;
        if (ttlSeconds < MIN_TTL_SECONDS || ttlSeconds > MAX_TTL_SECONDS) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "凭据有效期必须在 60 ~ 86400 秒之间");
        }
        String scopes = normalizeScopes(dto != null ? dto.getScopes() : null);

        String cleartext = TOKEN_PREFIX + randomBase62(TOKEN_RANDOM_LENGTH);
        LocalDateTime now = LocalDateTime.now();
        AgentCredentialDO credential = new AgentCredentialDO();
        credential.setCredentialId(UUID.randomUUID().toString());
        credential.setAgentId(agentId);
        credential.setTenantId(tenantIdOf(agent));
        credential.setName(dto != null && StringUtils.hasText(dto.getName())
                ? dto.getName().trim() : "agent-credential");
        credential.setTokenHash(sha256Hex(cleartext));
        credential.setTokenPrefix(cleartext.substring(0, Math.min(cleartext.length(), 16)));
        credential.setScopes(scopes);
        credential.setExpiresAt(now.plusSeconds(ttlSeconds));
        credential.setRevoked(0);
        credential.setIssuedBy(BaseContext.getUserId());
        agentCredentialMapper.insert(credential);

        log.info("签发 Agent 短期凭据: agentId={}, credentialId={}, ttlSeconds={}",
                agentId, credential.getCredentialId(), ttlSeconds);
        AgentCredentialVO vo = toVO(credential);
        vo.setToken(cleartext);
        return vo;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void revokeCredential(Long agentId, String credentialId) {
        Agent agent = agentService.getAgentById(agentId);
        Long tenantId = tenantIdOf(agent);
        AgentCredentialDO credential = agentCredentialMapper.selectByCredentialId(credentialId, agentId, tenantId);
        if (credential == null) {
            throw new BusinessException(ErrorCode.AGENT_CREDENTIAL_NOT_FOUND);
        }
        if (credential.getRevoked() != null && credential.getRevoked() == 1) {
            return; // 幂等
        }
        agentCredentialMapper.revokeOne(credentialId, agentId, tenantId, BaseContext.getUserId());
        log.info("撤销 Agent 凭据: agentId={}, credentialId={}", agentId, credentialId);
    }

    /**
     * 凭据权限范围归一化：当前仅支持 agent:execute
     */
    static String normalizeScopes(String raw) {
        if (!StringUtils.hasText(raw)) {
            return DEFAULT_SCOPE;
        }
        Set<String> scopes = new LinkedHashSet<>();
        for (String item : raw.split(",")) {
            String scope = item.trim();
            if (scope.isEmpty()) {
                continue;
            }
            if (!ALLOWED_SCOPES.contains(scope)) {
                throw new BusinessException(ErrorCode.AGENT_CREDENTIAL_INVALID_SCOPE);
            }
            scopes.add(scope);
        }
        if (scopes.isEmpty()) {
            throw new BusinessException(ErrorCode.AGENT_CREDENTIAL_INVALID_SCOPE);
        }
        return String.join(",", scopes);
    }

    private AgentCredentialVO toVO(AgentCredentialDO credential) {
        AgentCredentialVO vo = new AgentCredentialVO();
        vo.setCredentialId(credential.getCredentialId());
        vo.setAgentId(credential.getAgentId());
        vo.setName(credential.getName());
        vo.setTokenPrefix(credential.getTokenPrefix());
        vo.setScopes(credential.getScopes());
        vo.setExpiresAt(credential.getExpiresAt());
        vo.setRevoked(credential.getRevoked() != null && credential.getRevoked() == 1);
        vo.setExpired(credential.getExpiresAt() != null && !credential.getExpiresAt().isAfter(LocalDateTime.now()));
        vo.setRevokedAt(credential.getRevokedAt());
        vo.setLastUsedAt(credential.getLastUsedAt());
        vo.setCreateTime(credential.getCreateTime());
        return vo;
    }

    private Long tenantIdOf(Agent agent) {
        if (agent.getTenantId() != null) {
            return agent.getTenantId();
        }
        return BaseContext.getTenantId() != null ? BaseContext.getTenantId() : 0L;
    }

    static String randomBase62(int length) {
        StringBuilder sb = new StringBuilder(length);
        for (int i = 0; i < length; i++) {
            sb.append(BASE62_ALPHABET.charAt(SECURE_RANDOM.nextInt(BASE62_ALPHABET.length())));
        }
        return sb.toString();
    }

    static String sha256Hex(String value) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] hash = digest.digest(value.getBytes(StandardCharsets.UTF_8));
            StringBuilder hex = new StringBuilder(hash.length * 2);
            for (byte b : hash) {
                hex.append(Character.forDigit((b >> 4) & 0xF, 16));
                hex.append(Character.forDigit(b & 0xF, 16));
            }
            return hex.toString();
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 不可用", e);
        }
    }
}
