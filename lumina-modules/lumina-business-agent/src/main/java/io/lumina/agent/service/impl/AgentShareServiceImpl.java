package io.lumina.agent.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import io.lumina.agent.api.dto.CreateAgentShareDTO;
import io.lumina.agent.api.dto.UpdateAgentShareDTO;
import io.lumina.agent.api.vo.AgentShareVO;
import io.lumina.agent.domain.model.Agent;
import io.lumina.agent.infrastructure.entity.AgentShareDO;
import io.lumina.agent.infrastructure.mapper.AgentShareMapper;
import io.lumina.agent.service.AgentService;
import io.lumina.agent.service.AgentShareService;
import io.lumina.common.core.BaseContext;
import io.lumina.common.core.ErrorCode;
import io.lumina.common.exception.BusinessException;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import java.security.SecureRandom;
import java.time.LocalDateTime;
import java.util.Base64;
import java.util.List;

/**
 * Agent 公开分享管理服务实现
 *
 * @author Lumina Team
 * @since 3.15.0
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class AgentShareServiceImpl implements AgentShareService {

    /** token 随机字节数（base64url 编码后 43 字符） */
    private static final int TOKEN_BYTES = 32;

    private static final SecureRandom SECURE_RANDOM = new SecureRandom();

    private final AgentShareMapper agentShareMapper;

    private final AgentService agentService;

    @Override
    public List<AgentShareVO> listShares(Long agentId) {
        // 校验 Agent 存在且属于当前租户
        agentService.getAgentById(agentId);
        List<AgentShareDO> shares = agentShareMapper.selectList(new LambdaQueryWrapper<AgentShareDO>()
                .eq(AgentShareDO::getAgentId, agentId)
                .eq(AgentShareDO::getTenantId, currentTenantId())
                .orderByDesc(AgentShareDO::getCreateTime));
        return shares.stream().map(this::toVO).toList();
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public AgentShareVO createShare(Long agentId, CreateAgentShareDTO dto) {
        Agent agent = agentService.getAgentById(agentId);
        if (dto.getExpiresAt() != null && !dto.getExpiresAt().isAfter(LocalDateTime.now())) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "过期时间必须晚于当前时间");
        }
        AgentShareDO share = new AgentShareDO();
        share.setShareToken(generateToken());
        share.setAgentId(agentId);
        share.setTenantId(currentTenantId());
        share.setName(StringUtils.hasText(dto.getName()) ? dto.getName().trim() : agent.getAgentName());
        share.setWelcomeMessage(dto.getWelcomeMessage() != null ? dto.getWelcomeMessage().trim() : "");
        share.setEnabled(dto.getEnabled() == null || dto.getEnabled() ? 1 : 0);
        share.setExpiresAt(dto.getExpiresAt());
        share.setCreatedBy(BaseContext.getUserId());
        agentShareMapper.insert(share);
        log.info("创建 Agent 分享: agentId={}, shareId={}", agentId, share.getId());
        return toVO(share);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public AgentShareVO updateShare(Long agentId, Long shareId, UpdateAgentShareDTO dto) {
        AgentShareDO share = requireOwnedShare(agentId, shareId);
        if (dto.getName() != null) {
            if (!StringUtils.hasText(dto.getName())) {
                throw new BusinessException(ErrorCode.BAD_REQUEST, "分享名称不能为空");
            }
            share.setName(dto.getName().trim());
        }
        if (dto.getWelcomeMessage() != null) {
            share.setWelcomeMessage(dto.getWelcomeMessage().trim());
        }
        if (dto.getEnabled() != null) {
            share.setEnabled(dto.getEnabled() ? 1 : 0);
        }
        if (Boolean.TRUE.equals(dto.getClearExpiresAt())) {
            share.setExpiresAt(null);
        } else if (dto.getExpiresAt() != null) {
            if (!dto.getExpiresAt().isAfter(LocalDateTime.now())) {
                throw new BusinessException(ErrorCode.BAD_REQUEST, "过期时间必须晚于当前时间");
            }
            share.setExpiresAt(dto.getExpiresAt());
        }
        // expires_at 配置了 updateStrategy=ALWAYS，updateById 也能写入 null（清空过期时间）
        agentShareMapper.updateById(share);
        log.info("更新 Agent 分享: agentId={}, shareId={}, enabled={}", agentId, shareId, share.getEnabled());
        return toVO(share);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void deleteShare(Long agentId, Long shareId) {
        AgentShareDO share = requireOwnedShare(agentId, shareId);
        agentShareMapper.deleteById(share.getId());
        log.info("删除 Agent 分享: agentId={}, shareId={}", agentId, shareId);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public AgentShareVO rotateToken(Long agentId, Long shareId) {
        AgentShareDO share = requireOwnedShare(agentId, shareId);
        share.setShareToken(generateToken());
        agentShareMapper.updateById(share);
        log.info("重置 Agent 分享令牌: agentId={}, shareId={}", agentId, shareId);
        return toVO(share);
    }

    private AgentShareDO requireOwnedShare(Long agentId, Long shareId) {
        AgentShareDO share = agentShareMapper.selectOne(new LambdaQueryWrapper<AgentShareDO>()
                .eq(AgentShareDO::getId, shareId)
                .eq(AgentShareDO::getAgentId, agentId)
                .eq(AgentShareDO::getTenantId, currentTenantId()));
        if (share == null) {
            throw new BusinessException(ErrorCode.AGENT_SHARE_NOT_FOUND);
        }
        return share;
    }

    private AgentShareVO toVO(AgentShareDO share) {
        AgentShareVO vo = new AgentShareVO();
        vo.setId(share.getId());
        vo.setAgentId(share.getAgentId());
        vo.setShareToken(share.getShareToken());
        vo.setName(share.getName());
        vo.setWelcomeMessage(share.getWelcomeMessage());
        vo.setEnabled(share.getEnabled() != null && share.getEnabled() == 1);
        vo.setExpiresAt(share.getExpiresAt());
        vo.setExpired(share.getExpiresAt() != null && LocalDateTime.now().isAfter(share.getExpiresAt()));
        vo.setSharePath("/share/" + share.getShareToken());
        vo.setEmbedPath("/embed/" + share.getShareToken());
        vo.setCreateTime(share.getCreateTime());
        vo.setUpdateTime(share.getUpdateTime());
        return vo;
    }

    static String generateToken() {
        byte[] bytes = new byte[TOKEN_BYTES];
        SECURE_RANDOM.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    private Long currentTenantId() {
        return BaseContext.getTenantId() != null ? BaseContext.getTenantId() : 0L;
    }
}
