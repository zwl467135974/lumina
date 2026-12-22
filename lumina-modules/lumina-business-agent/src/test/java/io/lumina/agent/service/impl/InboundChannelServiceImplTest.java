package io.lumina.agent.service.impl;

import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.lumina.agent.api.dto.CreateInboundChannelDTO;
import io.lumina.agent.api.dto.UpdateInboundChannelDTO;
import io.lumina.agent.api.vo.ChannelIdentityVO;
import io.lumina.agent.api.vo.ChannelOptionVO;
import io.lumina.agent.api.vo.ChannelVerifyVO;
import io.lumina.agent.api.vo.InboundChannelVO;
import io.lumina.agent.channel.InboundChannel;
import io.lumina.agent.channel.InboundChannelRegistry;
import io.lumina.agent.infrastructure.entity.AgentDO;
import io.lumina.agent.infrastructure.entity.ChannelIdentityDO;
import io.lumina.agent.infrastructure.entity.InboundChannelDO;
import io.lumina.agent.infrastructure.mapper.AgentMapper;
import io.lumina.agent.infrastructure.mapper.ChannelConversationMapper;
import io.lumina.agent.infrastructure.mapper.ChannelIdentityMapper;
import io.lumina.agent.infrastructure.mapper.InboundChannelMapper;
import io.lumina.agent.service.ChannelConversationService;
import io.lumina.common.core.BaseContext;
import io.lumina.common.core.ErrorCode;
import io.lumina.common.core.LoginContext;
import io.lumina.common.exception.BusinessException;
import io.lumina.common.util.CryptoUtil;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.dao.DuplicateKeyException;

import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * InboundChannelServiceImpl 单元测试
 *
 * <p>固定住凭据只进不出（明文加密入库、校验交给适配器、响应只给键名）、Agent 必须可用、
 * 删除级联清理、回调标识的形状与类型匹配、以及凭据无法解密时的拒绝。
 *
 * @author Lumina Team
 * @since 3.15.0
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class InboundChannelServiceImplTest {

    private static final String APP_SECRET = "sec_0123456789abcdefghijklmnopqrstuv";

    @Mock
    private InboundChannelMapper channelMapper;

    @Mock
    private ChannelIdentityMapper identityMapper;

    @Mock
    private ChannelConversationMapper conversationMapper;

    @Mock
    private AgentMapper agentMapper;

    @Mock
    private InboundChannel adapter;

    @Mock
    private ChannelConversationService conversationService;

    private final ObjectMapper mapper = new ObjectMapper().findAndRegisterModules();

    private InboundChannelServiceImpl service;

    private AgentDO agent;

    @BeforeEach
    void setUp() {
        // 注册表在构造时读取 adapter.type()：先打桩再装配
        when(adapter.type()).thenReturn("DINGTALK");
        service = new InboundChannelServiceImpl(channelMapper, identityMapper, conversationMapper, agentMapper,
                new InboundChannelRegistry(List.of(adapter)), conversationService, mapper);
        BaseContext.setCurrent(new LoginContext(3L, 42L, "alice", new String[]{"TENANT_ADMIN"}, new String[]{"agent:channel"}));
        when(adapter.requiredSecretKeys()).thenReturn(Set.of("appSecret"));
        when(adapter.optionalSecretKeys()).thenReturn(Set.of("appKey"));
        when(adapter.validateSecrets(any())).thenReturn(List.of());
        agent = new AgentDO();
        agent.setAgentId(100L);
        agent.setAgentName("售后助手");
        agent.setTenantId(3L);
        agent.setStatus(1);
        agent.setLifecycleStatus("ACTIVE");
        when(agentMapper.selectById(100L)).thenReturn(agent);
    }

    @AfterEach
    void tearDown() {
        BaseContext.clear();
    }

    private static CreateInboundChannelDTO createDto() {
        CreateInboundChannelDTO dto = new CreateInboundChannelDTO();
        dto.setName("钉钉售后");
        dto.setChannelType("dingtalk");
        dto.setAgentId(100L);
        dto.setSecrets(Map.of("appSecret", " " + APP_SECRET + " ", "appKey", "ding123"));
        return dto;
    }

    private InboundChannelDO stored() {
        ArgumentCaptor<InboundChannelDO> stored = ArgumentCaptor.forClass(InboundChannelDO.class);
        verify(channelMapper).insert(stored.capture());
        return stored.getValue();
    }

    @Test
    void createEncryptsTheSecretsAndNeverEchoesThem() throws Exception {
        when(agentMapper.selectBatchIds(anyList())).thenReturn(List.of(agent));

        InboundChannelVO vo = service.create(createDto());

        InboundChannelDO stored = stored();
        assertThat(stored.getTenantId()).isEqualTo(3L);
        assertThat(stored.getCreatedBy()).isEqualTo(42L);
        assertThat(stored.getChannelType()).isEqualTo("DINGTALK");
        assertThat(stored.getCallbackToken()).hasSize(43).matches("[A-Za-z0-9_-]+");
        // 库里是密文；解出来是规范化后的 JSON（值已去首尾空白）
        assertThat(stored.getSecretsEnc()).doesNotContain(APP_SECRET);
        assertThat(mapper.readTree(CryptoUtil.decrypt(stored.getSecretsEnc())).path("appSecret").asText())
                .isEqualTo(APP_SECRET);
        // 默认值：不允许匿名、PLAN、30 分钟、启用
        assertThat(stored.getAllowUnbound()).isZero();
        assertThat(stored.getSessionMode()).isEqualTo("PLAN");
        assertThat(stored.getSessionTimeoutMinutes()).isEqualTo(30);
        assertThat(stored.getEnabled()).isEqualTo(1);

        assertThat(vo.getAgentName()).isEqualTo("售后助手");
        assertThat(vo.getCallbackPath()).isEqualTo("/api/v1/public/channels/DINGTALK/" + stored.getCallbackToken());
        assertThat(vo.getSecretKeys()).containsExactlyInAnyOrder("appSecret", "appKey");
        assertThat(mapper.writeValueAsString(vo)).doesNotContain(APP_SECRET).doesNotContain("secretsEnc");
        verify(adapter).validateSecrets(any());
    }

    @Test
    void createHonoursTheOptionalSwitches() {
        when(agentMapper.selectBatchIds(anyList())).thenReturn(List.of(agent));
        CreateInboundChannelDTO dto = createDto();
        dto.setAllowUnbound(true);
        dto.setSessionMode("build");
        dto.setSessionTimeoutMinutes(120);
        dto.setEnabled(false);
        dto.setWelcomeMessage(" 欢迎咨询 ");
        dto.setRemark(" 试用 ");

        service.create(dto);

        InboundChannelDO stored = stored();
        assertThat(stored.getAllowUnbound()).isEqualTo(1);
        assertThat(stored.getSessionMode()).isEqualTo("BUILD");
        assertThat(stored.getSessionTimeoutMinutes()).isEqualTo(120);
        assertThat(stored.getEnabled()).isZero();
        assertThat(stored.getWelcomeMessage()).isEqualTo("欢迎咨询");
        assertThat(stored.getRemark()).isEqualTo("试用");
    }

    @Test
    void createRejectsSecretsTheAdapterDoesNotAccept() {
        when(adapter.validateSecrets(any())).thenReturn(List.of("钉钉 凭据缺少 appSecret", "钉钉 凭据不认识键 appSecrett"));

        assertThatThrownBy(() -> service.create(createDto()))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("缺少 appSecret")
                .hasMessageContaining("appSecrett")
                .extracting(e -> ((BusinessException) e).getErrorCode()).isEqualTo(ErrorCode.CHANNEL_SECRETS_INVALID);
        verify(channelMapper, never()).insert(any(InboundChannelDO.class));
    }

    @Test
    void createRejectsUnknownTypesAndUnusableAgents() {
        CreateInboundChannelDTO unknown = createDto();
        unknown.setChannelType("SLACK");
        assertThatThrownBy(() -> service.create(unknown)).extracting(e -> ((BusinessException) e).getErrorCode())
                .isEqualTo(ErrorCode.CHANNEL_TYPE_INVALID);

        CreateInboundChannelDTO dto = createDto();
        agent.setStatus(0);
        assertThatThrownBy(() -> service.create(dto)).extracting(e -> ((BusinessException) e).getErrorCode())
                .isEqualTo(ErrorCode.AGENT_NOT_FOUND);

        agent.setStatus(1);
        agent.setLifecycleStatus("DRAFT");
        assertThatThrownBy(() -> service.create(dto)).extracting(e -> ((BusinessException) e).getErrorCode())
                .isEqualTo(ErrorCode.AGENT_NOT_FOUND);

        agent.setLifecycleStatus("ACTIVE");
        agent.setTenantId(9L);
        assertThatThrownBy(() -> service.create(dto)).extracting(e -> ((BusinessException) e).getErrorCode())
                .isEqualTo(ErrorCode.AGENT_NOT_FOUND);

        verify(channelMapper, never()).insert(any(InboundChannelDO.class));
    }

    @Test
    void updateReplacesSecretsOnlyWhenProvided() throws Exception {
        InboundChannelDO channel = channel();
        when(channelMapper.selectById(5L)).thenReturn(channel);
        when(agentMapper.selectBatchIds(anyList())).thenReturn(List.of(agent));
        String originalCipher = channel.getSecretsEnc();

        UpdateInboundChannelDTO unchanged = new UpdateInboundChannelDTO();
        unchanged.setName("改名");
        unchanged.setAgentId(100L);
        unchanged.setAllowUnbound(true);
        unchanged.setSessionMode("YOLO");
        unchanged.setSessionTimeoutMinutes(60);
        unchanged.setWelcomeMessage(null);
        service.update(5L, unchanged);

        assertThat(channel.getName()).isEqualTo("改名");
        assertThat(channel.getAllowUnbound()).isEqualTo(1);
        assertThat(channel.getSessionMode()).isEqualTo("YOLO");
        assertThat(channel.getSessionTimeoutMinutes()).isEqualTo(60);
        assertThat(channel.getWelcomeMessage()).isEqualTo("旧欢迎语");
        assertThat(channel.getSecretsEnc()).isEqualTo(originalCipher);
        verify(adapter, never()).validateSecrets(any());

        UpdateInboundChannelDTO rotated = new UpdateInboundChannelDTO();
        rotated.setName("改名");
        rotated.setAgentId(100L);
        rotated.setSecrets(Map.of("appSecret", "sec_9876543210abcdefghijklmnopqrstu"));
        service.update(5L, rotated);

        assertThat(channel.getSecretsEnc()).isNotEqualTo(originalCipher);
        assertThat(mapper.readTree(CryptoUtil.decrypt(channel.getSecretsEnc())).path("appSecret").asText())
                .isEqualTo("sec_9876543210abcdefghijklmnopqrstu");
        // 整体替换：旧的 appKey 没了
        assertThat(mapper.readTree(CryptoUtil.decrypt(channel.getSecretsEnc())).has("appKey")).isFalse();
    }

    @Test
    void updateRefusesAnUnusableAgent() {
        when(channelMapper.selectById(5L)).thenReturn(channel());
        agent.setStatus(0);
        UpdateInboundChannelDTO dto = new UpdateInboundChannelDTO();
        dto.setName("改名");
        dto.setAgentId(100L);

        assertThatThrownBy(() -> service.update(5L, dto)).extracting(e -> ((BusinessException) e).getErrorCode())
                .isEqualTo(ErrorCode.AGENT_NOT_FOUND);
        verify(channelMapper, never()).updateById(any(InboundChannelDO.class));
    }

    @Test
    void getAndUpdateRequireAChannelOfTheCurrentTenant() {
        when(channelMapper.selectById(99L)).thenReturn(null);

        assertThatThrownBy(() -> service.get(99L)).extracting(e -> ((BusinessException) e).getErrorCode())
                .isEqualTo(ErrorCode.CHANNEL_NOT_FOUND);
        UpdateInboundChannelDTO dto = new UpdateInboundChannelDTO();
        dto.setName("改名");
        dto.setAgentId(100L);
        assertThatThrownBy(() -> service.update(99L, dto)).isInstanceOf(BusinessException.class);
    }

    @Test
    void listOptionsOnlyExposeWhatARegularUserNeeds() {
        InboundChannelDO first = channel();
        first.setId(5L);
        first.setName("钉钉售后");
        InboundChannelDO second = channel();
        second.setId(6L);
        second.setName("企微客服");
        second.setAllowUnbound(1);
        when(channelMapper.selectList(any())).thenReturn(List.of(first, second));
        ChannelIdentityDO mine = new ChannelIdentityDO();
        mine.setChannelId(5L);
        when(identityMapper.selectList(any())).thenReturn(List.of(mine));

        List<ChannelOptionVO> options = service.listOptions();

        assertThat(options).hasSize(2);
        assertThat(options.get(0).getId()).isEqualTo(5L);
        assertThat(options.get(0).getName()).isEqualTo("钉钉售后");
        assertThat(options.get(0).isBound()).isTrue();
        assertThat(options.get(1).isBound()).isFalse();
        assertThat(options.get(1).getAllowUnbound()).isEqualTo(1);
        // 不带回调标识、不带凭据键名
        assertThat(options.get(0).getChannelType()).isEqualTo("DINGTALK");
    }

    @Test
    void pageRejectsUnknownTypesAndResolvesAgentNames() {
        assertThatThrownBy(() -> service.page(1, 20, "SLACK", null)).extracting(e -> ((BusinessException) e).getErrorCode())
                .isEqualTo(ErrorCode.CHANNEL_TYPE_INVALID);

        InboundChannelDO first = channel();
        Page<InboundChannelDO> page = new Page<>(1, 20);
        page.setRecords(List.of(first));
        page.setTotal(1);
        when(channelMapper.selectPage(any(), any())).thenReturn(page);
        when(agentMapper.selectBatchIds(anyList())).thenReturn(List.of(agent));

        assertThat(service.page(1, 20, "dingtalk", true).getList()).singleElement()
                .extracting(InboundChannelVO::getAgentName, InboundChannelVO::getChannelType)
                .containsExactly("售后助手", "DINGTALK");
    }

    @Test
    void deleteCascadesToBindingsAndConversations() {
        when(channelMapper.selectById(5L)).thenReturn(channel());

        service.delete(5L);

        verify(channelMapper).deleteById(5L);
        verify(identityMapper).delete(any());
        verify(conversationMapper).delete(any());
    }

    @Test
    void rotateIssuesAFreshTokenAndRetriesOnCollision() {
        InboundChannelDO channel = channel();
        when(channelMapper.selectById(5L)).thenReturn(channel);
        doThrow(new DuplicateKeyException("dup")).doReturn(1).when(channelMapper).updateById(any(InboundChannelDO.class));

        InboundChannelVO vo = service.rotateCallbackToken(5L);

        assertThat(channel.getCallbackToken()).hasSize(43).isNotEqualTo("tok_0123456789abcdefghijklmnopqrstuvwxyzABCDEFG");
        assertThat(vo.getCallbackPath()).isEqualTo("/api/v1/public/channels/DINGTALK/" + channel.getCallbackToken());
        verify(channelMapper, times(2)).updateById(channel);
    }

    @Test
    void verifyDelegatesToTheAdapterWithTheDecryptedSecrets() {
        InboundChannelDO channel = channel();
        when(channelMapper.selectById(5L)).thenReturn(channel);
        when(adapter.verify(any())).thenReturn(new io.lumina.agent.channel.ChannelVerifyResult(true, "已获取 accessToken"));

        ChannelVerifyVO vo = service.verify(5L);

        assertThat(vo.isVerified()).isTrue();
        assertThat(vo.getDetail()).isEqualTo("已获取 accessToken");
        ArgumentCaptor<com.fasterxml.jackson.databind.JsonNode> secrets = ArgumentCaptor.forClass(com.fasterxml.jackson.databind.JsonNode.class);
        verify(adapter).verify(secrets.capture());
        assertThat(secrets.getValue().path("appSecret").asText()).isEqualTo(APP_SECRET);
    }

    @Test
    void unbindOnlyRemovesBindingsOfThatChannel() {
        when(channelMapper.selectById(5L)).thenReturn(channel());
        ChannelIdentityDO identity = new ChannelIdentityDO();
        identity.setId(77L);
        identity.setChannelId(6L);
        when(identityMapper.selectById(77L)).thenReturn(identity);
        assertThatThrownBy(() -> service.unbind(5L, 77L)).extracting(e -> ((BusinessException) e).getErrorCode())
                .isEqualTo(ErrorCode.NOT_FOUND);

        identity.setChannelId(5L);
        identity.setPlatformUserId("staff-1");
        service.unbind(5L, 77L);
        verify(identityMapper).deleteById(77L);
        verify(conversationService).dropAll(any(), eq("staff-1"));
    }

    @Test
    void identitiesPageResolvesTheBoundUsernames() {
        when(channelMapper.selectById(5L)).thenReturn(channel());
        ChannelIdentityDO identity = new ChannelIdentityDO();
        identity.setId(77L);
        identity.setUserId(42L);
        identity.setPlatformUserId("staff-1");
        Page<ChannelIdentityDO> page = new Page<>(1, 20);
        page.setRecords(List.of(identity));
        when(identityMapper.selectPage(any(), any())).thenReturn(page);
        when(identityMapper.selectUsername(42L)).thenReturn("alice");

        List<ChannelIdentityVO> list = service.pageIdentities(5L, 1, 20).getList();

        assertThat(list).singleElement().extracting(ChannelIdentityVO::getUsername, ChannelIdentityVO::getChannelName)
                .containsExactly("alice", "钉钉售后");
    }

    @Test
    void locateByCallbackTokenEnforcesShapeAndType() {
        when(channelMapper.selectByTokenIgnoreTenant(anyString())).thenReturn(channel());

        assertThat(service.locateByCallbackToken("dingtalk", "tok_abc")).isNotNull();
        assertThat(service.locateByCallbackToken("wecom", "tok_abc")).isNull();
        assertThat(service.locateByCallbackToken("DINGTALK", "")).isNull();
        assertThat(service.locateByCallbackToken("DINGTALK", "x".repeat(65))).isNull();
        verify(channelMapper, never()).selectByTokenIgnoreTenant(eq("wecom"));
    }

    @Test
    void decryptSecretsRefusesMissingOrCorruptCiphertexts() {
        InboundChannelDO channel = channel();

        channel.setSecretsEnc(null);
        assertThatThrownBy(() -> service.decryptSecrets(channel))
                .extracting(e -> ((BusinessException) e).getErrorCode()).isEqualTo(ErrorCode.CHANNEL_SECRETS_INVALID);

        channel.setSecretsEnc("not-a-valid-ciphertext");
        assertThatThrownBy(() -> service.decryptSecrets(channel))
                .extracting(e -> ((BusinessException) e).getErrorCode()).isEqualTo(ErrorCode.CHANNEL_SECRETS_INVALID);
    }

    private static InboundChannelDO channel() {
        InboundChannelDO channel = new InboundChannelDO();
        channel.setId(5L);
        channel.setTenantId(3L);
        channel.setName("钉钉售后");
        channel.setChannelType("DINGTALK");
        channel.setAgentId(100L);
        channel.setCallbackToken("tok_0123456789abcdefghijklmnopqrstuvwxyzABCDEFG");
        channel.setSecretsEnc(CryptoUtil.encrypt("{\"appSecret\":\"" + APP_SECRET + "\",\"appKey\":\"ding123\"}"));
        channel.setAllowUnbound(0);
        channel.setSessionMode("PLAN");
        channel.setSessionTimeoutMinutes(30);
        channel.setWelcomeMessage("旧欢迎语");
        channel.setEnabled(1);
        return channel;
    }
}
