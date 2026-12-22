package io.lumina.agent.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.lumina.agent.api.dto.CreateInboundChannelDTO;
import io.lumina.agent.api.dto.UpdateInboundChannelDTO;
import io.lumina.agent.api.vo.ChannelConversationVO;
import io.lumina.agent.api.vo.ChannelIdentityVO;
import io.lumina.agent.api.vo.ChannelOptionVO;
import io.lumina.agent.api.vo.ChannelVerifyVO;
import io.lumina.agent.api.vo.InboundChannelVO;
import io.lumina.agent.channel.ChannelVerifyResult;
import io.lumina.agent.channel.InboundChannel;
import io.lumina.agent.channel.InboundChannelRegistry;
import io.lumina.agent.infrastructure.entity.AgentDO;
import io.lumina.agent.infrastructure.entity.ChannelConversationDO;
import io.lumina.agent.infrastructure.entity.ChannelIdentityDO;
import io.lumina.agent.infrastructure.entity.InboundChannelDO;
import io.lumina.agent.infrastructure.mapper.AgentMapper;
import io.lumina.agent.infrastructure.mapper.ChannelConversationMapper;
import io.lumina.agent.infrastructure.mapper.ChannelIdentityMapper;
import io.lumina.agent.infrastructure.mapper.InboundChannelMapper;
import io.lumina.agent.service.ChannelConversationService;
import io.lumina.agent.service.InboundChannelService;
import io.lumina.common.core.BaseContext;
import io.lumina.common.core.ErrorCode;
import io.lumina.common.core.PageResult;
import io.lumina.common.exception.BusinessException;
import io.lumina.common.util.CryptoUtil;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import java.security.SecureRandom;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * 入站通道管理服务实现
 *
 * <p>租户隔离：管理端查询全部走租户插件自动过滤（表带 tenant_id）；只有公开回调的
 * {@link #locateByCallbackToken} 显式跳过租户插件，并以返回记录的 tenant_id 建立上下文。
 *
 * @author Lumina Team
 * @since 3.15.0
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class InboundChannelServiceImpl implements InboundChannelService {

    static final String CALLBACK_PATH_PREFIX = "/api/v1/public/channels/";

    /** 回调标识 32 字节 base64url（43 字符），与 Webhook 触发器同一强度 */
    private static final int TOKEN_BYTES = 32;

    private static final int TOKEN_COLLISION_RETRIES = 5;

    private static final int MAX_PAGE_SIZE = 100;

    private static final int DEFAULT_SESSION_TIMEOUT_MINUTES = 30;

    private static final SecureRandom SECURE_RANDOM = new SecureRandom();

    private final InboundChannelMapper channelMapper;

    private final ChannelIdentityMapper identityMapper;

    private final ChannelConversationMapper conversationMapper;

    private final AgentMapper agentMapper;

    private final InboundChannelRegistry registry;

    private final ChannelConversationService conversationService;

    private final ObjectMapper objectMapper;

    @Override
    @Transactional(rollbackFor = Exception.class)
    public InboundChannelVO create(CreateInboundChannelDTO dto) {
        String type = InboundChannelRegistry.normalize(dto.getChannelType());
        InboundChannel adapter = requireAdapter(type);
        JsonNode secrets = normalizeSecrets(adapter, dto.getSecrets());
        requireUsableAgent(dto.getAgentId());

        InboundChannelDO channel = new InboundChannelDO();
        channel.setTenantId(currentTenant());
        channel.setName(dto.getName().trim());
        channel.setChannelType(type);
        channel.setAgentId(dto.getAgentId());
        channel.setSecretsEnc(CryptoUtil.encrypt(secrets.toString()));
        channel.setAllowUnbound(Boolean.TRUE.equals(dto.getAllowUnbound()) ? 1 : 0);
        String sessionMode = normalizeSessionMode(dto.getSessionMode());
        channel.setSessionMode(sessionMode.isEmpty() ? InboundChannelDO.ANONYMOUS_SESSION_MODE : sessionMode);
        channel.setSessionTimeoutMinutes(sessionTimeout(dto.getSessionTimeoutMinutes(), DEFAULT_SESSION_TIMEOUT_MINUTES));
        channel.setWelcomeMessage(textOrEmpty(dto.getWelcomeMessage()));
        channel.setRemark(textOrEmpty(dto.getRemark()));
        channel.setEnabled(Boolean.FALSE.equals(dto.getEnabled()) ? 0 : 1);
        channel.setCreatedBy(BaseContext.getUserId());
        channel.setCreateTime(LocalDateTime.now());
        channel.setUpdateTime(LocalDateTime.now());
        channel.setDeleted(0);
        insertWithFreshToken(channel);

        log.info("入站通道已创建: id={}, name={}, type={}, agentId={}, allowUnbound={}",
                channel.getId(), channel.getName(), type, channel.getAgentId(), channel.getAllowUnbound());
        return toVO(channel, null);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public InboundChannelVO update(Long id, UpdateInboundChannelDTO dto) {
        InboundChannelDO channel = requireOwned(id);
        requireUsableAgent(dto.getAgentId());
        if (dto.getSecrets() != null) {
            InboundChannel adapter = requireAdapter(channel.getChannelType());
            channel.setSecretsEnc(CryptoUtil.encrypt(normalizeSecrets(adapter, dto.getSecrets()).toString()));
        }
        channel.setName(dto.getName().trim());
        channel.setAgentId(dto.getAgentId());
        if (dto.getAllowUnbound() != null) {
            channel.setAllowUnbound(dto.getAllowUnbound() ? 1 : 0);
        }
        String mode = normalizeSessionMode(dto.getSessionMode());
        if (!mode.isEmpty()) {
            channel.setSessionMode(mode);
        }
        if (dto.getSessionTimeoutMinutes() != null) {
            channel.setSessionTimeoutMinutes(sessionTimeout(dto.getSessionTimeoutMinutes(),
                    channel.getSessionTimeoutMinutes()));
        }
        if (dto.getWelcomeMessage() != null) {
            channel.setWelcomeMessage(dto.getWelcomeMessage().trim());
        }
        if (dto.getRemark() != null) {
            channel.setRemark(dto.getRemark().trim());
        }
        if (dto.getEnabled() != null) {
            channel.setEnabled(dto.getEnabled() ? 1 : 0);
        }
        channel.setUpdateTime(LocalDateTime.now());
        channelMapper.updateById(channel);
        log.info("入站通道已更新: id={}, agentId={}, secretsChanged={}", id, dto.getAgentId(), dto.getSecrets() != null);
        return toVO(channel, null);
    }

    @Override
    public InboundChannelVO get(Long id) {
        return toVO(requireOwned(id), null);
    }

    @Override
    public PageResult<InboundChannelVO> page(int pageNum, int pageSize, String channelType, Boolean enabled) {
        LambdaQueryWrapper<InboundChannelDO> wrapper = new LambdaQueryWrapper<>();
        if (StringUtils.hasText(channelType)) {
            String type = InboundChannelRegistry.normalize(channelType);
            if (registry.find(type).isEmpty()) {
                throw new BusinessException(ErrorCode.CHANNEL_TYPE_INVALID, "不支持的通道类型: " + channelType);
            }
            wrapper.eq(InboundChannelDO::getChannelType, type);
        }
        if (enabled != null) {
            wrapper.eq(InboundChannelDO::getEnabled, enabled ? 1 : 0);
        }
        wrapper.orderByDesc(InboundChannelDO::getCreateTime);
        Page<InboundChannelDO> page = channelMapper.selectPage(
                new Page<>(Math.max(1, pageNum), Math.min(Math.max(1, pageSize), MAX_PAGE_SIZE)), wrapper);
        Map<Long, String> agentNames = agentNames(page.getRecords());
        List<InboundChannelVO> list = page.getRecords().stream()
                .map(channel -> toVO(channel, agentNames)).toList();
        return PageResult.of(list, page.getTotal(), pageNum, pageSize);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void delete(Long id) {
        requireOwned(id);
        channelMapper.deleteById(id);
        // 绑定与会话映射是通道的从属数据：通道删了就没有意义，物理清掉
        identityMapper.delete(new LambdaQueryWrapper<ChannelIdentityDO>().eq(ChannelIdentityDO::getChannelId, id));
        conversationMapper.delete(new LambdaQueryWrapper<ChannelConversationDO>().eq(ChannelConversationDO::getChannelId, id));
        log.info("入站通道已删除: id={}", id);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public InboundChannelVO rotateCallbackToken(Long id) {
        InboundChannelDO channel = requireOwned(id);
        String previous = channel.getCallbackToken();
        for (int attempt = 0; ; attempt++) {
            channel.setCallbackToken(randomToken());
            channel.setUpdateTime(LocalDateTime.now());
            try {
                channelMapper.updateById(channel);
                break;
            } catch (DuplicateKeyException e) {
                if (attempt >= TOKEN_COLLISION_RETRIES - 1) {
                    throw new BusinessException(ErrorCode.INTERNAL_ERROR, "回调地址生成冲突，请重试");
                }
            }
        }
        log.info("入站通道回调地址已轮换: id={}, previous={}", id, previous);
        return toVO(channel, null);
    }

    @Override
    public ChannelVerifyVO verify(Long id) {
        InboundChannelDO channel = requireOwned(id);
        InboundChannel adapter = requireAdapter(channel.getChannelType());
        ChannelVerifyResult result = adapter.verify(decryptSecrets(channel));
        log.info("入站通道凭据验证: id={}, type={}, verified={}, detail={}",
                id, channel.getChannelType(), result.verified(), result.detail());
        return new ChannelVerifyVO(result.verified(), result.detail());
    }

    @Override
    public PageResult<ChannelIdentityVO> pageIdentities(Long channelId, int pageNum, int pageSize) {
        InboundChannelDO channel = requireOwned(channelId);
        Page<ChannelIdentityDO> page = identityMapper.selectPage(
                new Page<>(Math.max(1, pageNum), Math.min(Math.max(1, pageSize), MAX_PAGE_SIZE)),
                new LambdaQueryWrapper<ChannelIdentityDO>().eq(ChannelIdentityDO::getChannelId, channelId)
                        .orderByDesc(ChannelIdentityDO::getBoundAt));
        List<ChannelIdentityVO> list = page.getRecords().stream().map(identity -> toVO(identity, channel)).toList();
        return PageResult.of(list, page.getTotal(), pageNum, pageSize);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void unbind(Long channelId, Long identityId) {
        InboundChannelDO channel = requireOwned(channelId);
        ChannelIdentityDO identity = identityMapper.selectById(identityId);
        if (identity == null || !channelId.equals(identity.getChannelId())) {
            throw new BusinessException(ErrorCode.NOT_FOUND, "绑定不存在");
        }
        identityMapper.deleteById(identityId);
        conversationService.dropAll(channel, identity.getPlatformUserId());
        log.info("入站通道解绑: channelId={}, platformUserId={}, by={}",
                channelId, identity.getPlatformUserId(), BaseContext.getUserId());
    }

    @Override
    public PageResult<ChannelConversationVO> pageConversations(Long channelId, int pageNum, int pageSize) {
        requireOwned(channelId);
        Page<ChannelConversationDO> page = conversationMapper.selectPage(
                new Page<>(Math.max(1, pageNum), Math.min(Math.max(1, pageSize), MAX_PAGE_SIZE)),
                new LambdaQueryWrapper<ChannelConversationDO>().eq(ChannelConversationDO::getChannelId, channelId)
                        .orderByDesc(ChannelConversationDO::getLastActiveAt));
        List<ChannelConversationVO> list = page.getRecords().stream().map(mapping -> {
            ChannelConversationVO vo = new ChannelConversationVO();
            vo.setId(mapping.getId());
            vo.setChannelId(mapping.getChannelId());
            vo.setPlatformChatId(mapping.getPlatformChatId());
            vo.setPlatformUserId(mapping.getPlatformUserId());
            vo.setConversationUuid(mapping.getConversationUuid());
            vo.setMessageCount(mapping.getMessageCount());
            vo.setLastActiveAt(mapping.getLastActiveAt());
            vo.setCreateTime(mapping.getCreateTime());
            return vo;
        }).toList();
        return PageResult.of(list, page.getTotal(), pageNum, pageSize);
    }

    @Override
    public List<ChannelOptionVO> listOptions() {
        List<InboundChannelDO> channels = channelMapper.selectList(new LambdaQueryWrapper<InboundChannelDO>()
                .eq(InboundChannelDO::getEnabled, 1)
                .orderByAsc(InboundChannelDO::getName));
        if (channels.isEmpty()) {
            return List.of();
        }
        Long userId = BaseContext.getUserId();
        Set<Long> boundChannelIds = userId == null ? Set.of() : identityMapper.selectList(
                        new LambdaQueryWrapper<ChannelIdentityDO>().eq(ChannelIdentityDO::getUserId, userId))
                .stream().map(ChannelIdentityDO::getChannelId).collect(Collectors.toSet());
        return channels.stream().map(channel -> new ChannelOptionVO(channel.getId(), channel.getName(),
                channel.getChannelType(), channel.getAllowUnbound(), boundChannelIds.contains(channel.getId()))).toList();
    }

    @Override
    public InboundChannelDO locateByCallbackToken(String channelType, String callbackToken) {
        if (!StringUtils.hasText(callbackToken) || callbackToken.length() > 64) {
            return null;
        }
        InboundChannelDO channel = channelMapper.selectByTokenIgnoreTenant(callbackToken.trim());
        if (channel == null) {
            return null;
        }
        // 地址里的类型必须与通道一致：否则同一段回调可能被另一类适配器解析
        return InboundChannelRegistry.normalize(channelType).equals(channel.getChannelType()) ? channel : null;
    }

    @Override
    public JsonNode decryptSecrets(InboundChannelDO channel) {
        if (!StringUtils.hasText(channel.getSecretsEnc())) {
            throw new BusinessException(ErrorCode.CHANNEL_SECRETS_INVALID, "通道未配置平台凭据");
        }
        try {
            JsonNode node = objectMapper.readTree(CryptoUtil.decrypt(channel.getSecretsEnc()));
            if (node == null || !node.isObject()) {
                throw new IllegalStateException("凭据不是 JSON 对象");
            }
            return node;
        } catch (Exception e) {
            log.error("入站通道平台凭据无法解密，请重新保存: channelId={}", channel.getId());
            throw new BusinessException(ErrorCode.CHANNEL_SECRETS_INVALID, "通道平台凭据无法解密，请重新保存");
        }
    }

    // ==================== 内部方法 ====================

    private void insertWithFreshToken(InboundChannelDO channel) {
        for (int attempt = 0; ; attempt++) {
            channel.setCallbackToken(randomToken());
            try {
                channelMapper.insert(channel);
                return;
            } catch (DuplicateKeyException e) {
                if (attempt >= TOKEN_COLLISION_RETRIES - 1) {
                    throw new BusinessException(ErrorCode.INTERNAL_ERROR, "回调地址生成冲突，请重试");
                }
            }
        }
    }

    private InboundChannel requireAdapter(String type) {
        return registry.find(type).orElseThrow(() -> new BusinessException(
                ErrorCode.CHANNEL_TYPE_INVALID, "不支持的通道类型: " + type));
    }

    /**
     * 凭据规范化 + 按适配器校验：键名去空白、值去首尾空白、未知键拒绝（防拼写错误）
     */
    private JsonNode normalizeSecrets(InboundChannel adapter, Map<String, String> secrets) {
        ObjectNode node = objectMapper.createObjectNode();
        if (secrets != null) {
            secrets.forEach((key, value) -> {
                if (StringUtils.hasText(key)) {
                    node.put(key.trim(), value == null ? "" : value.trim());
                }
            });
        }
        List<String> problems = adapter.validateSecrets(node);
        if (!problems.isEmpty()) {
            throw new BusinessException(ErrorCode.CHANNEL_SECRETS_INVALID, String.join("；", problems));
        }
        return node;
    }

    /** 创建 / 改绑的 Agent 必须存在、属于当前租户、已启用且生命周期为 ACTIVE */
    private void requireUsableAgent(Long agentId) {
        AgentDO agent = agentMapper.selectById(agentId);
        boolean usable = agent != null
                && Objects.equals(currentTenant(), agent.getTenantId())
                && agent.getStatus() != null && agent.getStatus() == 1
                && (agent.getLifecycleStatus() == null || "ACTIVE".equals(agent.getLifecycleStatus()));
        if (!usable) {
            throw new BusinessException(ErrorCode.AGENT_NOT_FOUND, "Agent 不存在、未启用或尚未激活");
        }
    }

    private InboundChannelDO requireOwned(Long id) {
        InboundChannelDO channel = id == null ? null : channelMapper.selectById(id);
        if (channel == null) {
            throw new BusinessException(ErrorCode.CHANNEL_NOT_FOUND);
        }
        return channel;
    }

    private InboundChannelVO toVO(InboundChannelDO channel, Map<Long, String> agentNames) {
        InboundChannelVO vo = new InboundChannelVO();
        vo.setId(channel.getId());
        vo.setName(channel.getName());
        vo.setChannelType(channel.getChannelType());
        vo.setAgentId(channel.getAgentId());
        vo.setAgentName(agentNames != null ? agentNames.get(channel.getAgentId())
                : agentNames(List.of(channel)).get(channel.getAgentId()));
        vo.setCallbackToken(channel.getCallbackToken());
        vo.setCallbackPath(CALLBACK_PATH_PREFIX + channel.getChannelType() + "/" + channel.getCallbackToken());
        vo.setSecretKeys(secretKeys(channel));
        vo.setAllowUnbound(channel.getAllowUnbound());
        vo.setSessionMode(channel.getSessionMode());
        vo.setSessionTimeoutMinutes(channel.getSessionTimeoutMinutes());
        vo.setWelcomeMessage(channel.getWelcomeMessage());
        vo.setEnabled(channel.getEnabled());
        vo.setRemark(channel.getRemark());
        vo.setCreatedBy(channel.getCreatedBy());
        vo.setCreateTime(channel.getCreateTime());
        vo.setUpdateTime(channel.getUpdateTime());
        return vo;
    }

    private ChannelIdentityVO toVO(ChannelIdentityDO identity, InboundChannelDO channel) {
        ChannelIdentityVO vo = new ChannelIdentityVO();
        vo.setId(identity.getId());
        vo.setChannelId(identity.getChannelId());
        vo.setChannelName(channel.getName());
        vo.setChannelType(channel.getChannelType());
        vo.setPlatformUserId(identity.getPlatformUserId());
        vo.setPlatformUserName(identity.getPlatformUserName());
        vo.setUserId(identity.getUserId());
        vo.setUsername(identityMapper.selectUsername(identity.getUserId()));
        vo.setBoundAt(identity.getBoundAt());
        vo.setLastSeenAt(identity.getLastSeenAt());
        return vo;
    }

    /** 只取键名：凭据明文不出服务层 */
    private List<String> secretKeys(InboundChannelDO channel) {
        if (!StringUtils.hasText(channel.getSecretsEnc())) {
            return List.of();
        }
        try {
            JsonNode node = objectMapper.readTree(CryptoUtil.decrypt(channel.getSecretsEnc()));
            Set<String> keys = new LinkedHashSet<>();
            node.fieldNames().forEachRemaining(keys::add);
            return new ArrayList<>(keys);
        } catch (Exception e) {
            log.error("读取入站通道凭据键名失败: channelId={}", channel.getId());
            return List.of();
        }
    }

    private Map<Long, String> agentNames(List<InboundChannelDO> channels) {
        List<Long> agentIds = channels.stream().map(InboundChannelDO::getAgentId)
                .filter(Objects::nonNull).distinct().toList();
        if (agentIds.isEmpty()) {
            return Map.of();
        }
        return agentMapper.selectBatchIds(agentIds).stream()
                .collect(Collectors.toMap(AgentDO::getAgentId, AgentDO::getAgentName, (first, second) -> first));
    }

    /** 空串表示不改（更新）；创建时空串按 PLAN */
    private static String normalizeSessionMode(String mode) {
        if (!StringUtils.hasText(mode)) {
            return "";
        }
        return mode.trim().toUpperCase(Locale.ROOT);
    }

    private static int sessionTimeout(Integer requested, Integer fallback) {
        return requested != null && requested > 0 ? requested : fallback == null || fallback <= 0
                ? DEFAULT_SESSION_TIMEOUT_MINUTES : fallback;
    }

    private static String textOrEmpty(String value) {
        return value == null ? "" : value.trim();
    }

    private static Long currentTenant() {
        return BaseContext.getTenantId() != null ? BaseContext.getTenantId() : 0L;
    }

    static String randomToken() {
        byte[] bytes = new byte[TOKEN_BYTES];
        SECURE_RANDOM.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }
}
