package io.lumina.agent.service.impl;

import com.baomidou.mybatisplus.core.conditions.Wrapper;
import io.lumina.agent.api.vo.ChannelBindCodeVO;
import io.lumina.agent.api.vo.ChannelIdentityVO;
import io.lumina.agent.config.InboundChannelProperties;
import io.lumina.agent.infrastructure.entity.ChannelIdentityDO;
import io.lumina.agent.infrastructure.entity.InboundChannelDO;
import io.lumina.agent.infrastructure.mapper.ChannelIdentityMapper;
import io.lumina.agent.infrastructure.mapper.InboundChannelMapper;
import io.lumina.agent.service.ChannelConversationService;
import io.lumina.common.core.BaseContext;
import io.lumina.common.core.ErrorCode;
import io.lumina.common.core.LoginContext;
import io.lumina.common.exception.BusinessException;
import io.lumina.common.identity.IdentitySnapshotCodec;
import io.lumina.common.identity.UserIdentitySnapshot;
import io.lumina.framework.cache.RedisCacheManager;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;

import java.time.Duration;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * ChannelBindingServiceImpl 单元测试
 *
 * <p>固定住绑定码的一次性与归属（只能绑到签发人、签发租户）、输错计数与锁定、身份解析的快照优先 +
 * 数据库回源、账号不可用时的拒绝。
 *
 * @author Lumina Team
 * @since 3.15.0
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class ChannelBindingServiceImplTest {

    @Mock
    private ChannelIdentityMapper identityMapper;

    @Mock
    private InboundChannelMapper channelMapper;

    @Mock
    private RedisCacheManager redisCacheManager;

    @Mock
    private ChannelConversationService conversationService;

    private ChannelBindingServiceImpl service;

    private InboundChannelDO channel;

    @BeforeAll
    static void initTableInfo() {
        // 纯单测环境无 MyBatis 上下文：LambdaUpdateWrapper.set() 会立即解析列名，需要 TableInfo
        com.baomidou.mybatisplus.core.MybatisConfiguration configuration = new com.baomidou.mybatisplus.core.MybatisConfiguration();
        com.baomidou.mybatisplus.core.metadata.TableInfoHelper.initTableInfo(
                new org.apache.ibatis.builder.MapperBuilderAssistant(configuration, ""), ChannelIdentityDO.class);
    }

    @BeforeEach
    void setUp() {
        service = new ChannelBindingServiceImpl(identityMapper, channelMapper, redisCacheManager,
                new InboundChannelProperties(), conversationService);
        channel = new InboundChannelDO();
        channel.setId(5L);
        channel.setTenantId(3L);
        channel.setName("钉钉助手");
        channel.setChannelType("DINGTALK");
        channel.setEnabled(1);
        BaseContext.setCurrent(new LoginContext(3L, 42L, "alice", new String[]{"TENANT_USER"}, new String[]{"agent:execute"}));
        when(channelMapper.selectById(5L)).thenReturn(channel);
    }

    @AfterEach
    void tearDown() {
        BaseContext.clear();
    }

    // ==================== 签发 ====================

    @Test
    void issueBindCodeStoresTheIssuerAndReturnsThePlaintextOnce() {
        ChannelBindCodeVO vo = service.issueBindCode(5L);

        assertThat(vo.getCode()).matches("[A-Z2-9]{4}-[A-Z2-9]{4}");
        assertThat(vo.getChannelId()).isEqualTo(5L);
        assertThat(vo.getChannelName()).isEqualTo("钉钉助手");
        assertThat(vo.getChannelType()).isEqualTo("DINGTALK");
        assertThat(vo.getExpiresInSeconds()).isEqualTo(600);
        assertThat(vo.getInstruction()).isEqualTo("绑定 " + vo.getCode());
        // 值里只有签发人：绑定码只能绑到签发它的账号与租户
        verify(redisCacheManager).set("lumina:channel:bind:code:5:" + vo.getCode(), "42:3", Duration.ofSeconds(600));
    }

    @Test
    void issueBindCodeRequiresLoginAndAnEnabledChannel() {
        BaseContext.clear();
        assertThatThrownBy(() -> service.issueBindCode(5L))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getErrorCode()).isEqualTo(ErrorCode.UNAUTHORIZED);

        BaseContext.setCurrent(new LoginContext(3L, 42L, "alice", new String[0], new String[0]));
        channel.setEnabled(0);
        assertThatThrownBy(() -> service.issueBindCode(5L))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getErrorCode()).isEqualTo(ErrorCode.CHANNEL_NOT_FOUND);
        assertThatThrownBy(() -> service.issueBindCode(99L))
                .isInstanceOf(BusinessException.class);
        verify(redisCacheManager, never()).set(anyString(), any(), any());
    }

    @Test
    void generatedCodesAvoidAmbiguousCharacters() {
        for (int i = 0; i < 200; i++) {
            String code = ChannelBindingServiceImpl.generateCode();
            assertThat(code).hasSize(9).matches("[A-Z2-9]{4}-[A-Z2-9]{4}").doesNotContain("I").doesNotContain("O");
        }
    }

    // ==================== 消费 ====================

    @Test
    void bindConsumesTheCodeOnceAndCreatesTheBinding() {
        when(redisCacheManager.get(contains("lumina:channel:bind:code:5:"))).thenReturn("42:3");
        when(redisCacheManager.get(contains("lumina:channel:bind:attempts:"))).thenReturn(null);

        ChannelBindingServiceImpl.BindOutcome outcome = service.bind(channel, " ab2c-de3f ", "staff-1", "张三");

        assertThat(outcome).isEqualTo(ChannelBindingServiceImpl.BindOutcome.BOUND);
        ArgumentCaptor<ChannelIdentityDO> inserted = ArgumentCaptor.forClass(ChannelIdentityDO.class);
        verify(identityMapper).insert(inserted.capture());
        assertThat(inserted.getValue().getTenantId()).isEqualTo(3L);
        assertThat(inserted.getValue().getChannelId()).isEqualTo(5L);
        assertThat(inserted.getValue().getPlatformUserId()).isEqualTo("staff-1");
        assertThat(inserted.getValue().getPlatformUserName()).isEqualTo("张三");
        assertThat(inserted.getValue().getUserId()).isEqualTo(42L);
        assertThat(inserted.getValue().getBoundAt()).isNotNull();
        // 消费即删 + 清空输错计数 + 旧会话作废（会话属主变了）
        verify(redisCacheManager).delete("lumina:channel:bind:code:5:AB2C-DE3F");
        verify(redisCacheManager).delete("lumina:channel:bind:attempts:5:"
                + io.lumina.agent.channel.ChannelCrypto.sha256Hex("staff-1"));
        verify(conversationService).dropAll(channel, "staff-1");
    }

    @Test
    void rebindMovesAnExistingIdentityToTheNewUser() {
        when(redisCacheManager.get(anyString())).thenReturn("43:3");
        ChannelIdentityDO existing = new ChannelIdentityDO();
        existing.setId(77L);
        existing.setUserId(42L);
        when(identityMapper.selectBinding(3L, 5L, "staff-1")).thenReturn(existing);

        service.bind(channel, "AB2C-DE3F", "staff-1", "");

        verify(identityMapper).updateById(existing);
        assertThat(existing.getUserId()).isEqualTo(43L);
        verify(identityMapper, never()).insert(any(ChannelIdentityDO.class));
    }

    @Test
    void aConcurrentFirstBindFallsBackToTheRowThatWon() {
        when(redisCacheManager.get(anyString())).thenReturn("42:3");
        when(identityMapper.selectBinding(3L, 5L, "staff-1")).thenReturn(null)
                .thenReturn(new ChannelIdentityDO());
        org.mockito.Mockito.doThrow(new org.springframework.dao.DuplicateKeyException("dup"))
                .when(identityMapper).insert(any(ChannelIdentityDO.class));

        assertThat(service.bind(channel, "AB2C-DE3F", "staff-1", "")).isEqualTo(ChannelBindingServiceImpl.BindOutcome.BOUND);

        verify(identityMapper).updateById(any(ChannelIdentityDO.class));
    }

    @Test
    void invalidCodesAreCountedAndThenLocked() {
        when(redisCacheManager.incrementAndGetWithExpire(contains("lumina:channel:bind:attempts:"), any(Duration.class)))
                .thenReturn(1L, 2L, 3L, 4L, 5L, 6L);

        for (int i = 0; i < 4; i++) {
            assertThat(service.bind(channel, "AAAA-BBBB", "staff-1", "")).isEqualTo(ChannelBindingServiceImpl.BindOutcome.INVALID);
        }
        assertThat(service.bind(channel, "AAAA-BBBB", "staff-1", "")).isEqualTo(ChannelBindingServiceImpl.BindOutcome.LOCKED);
        assertThat(service.bind(channel, "AAAA-BBBB", "staff-1", "")).isEqualTo(ChannelBindingServiceImpl.BindOutcome.LOCKED);
        verify(identityMapper, never()).insert(any(ChannelIdentityDO.class));
    }

    @Test
    void aCodeFromAnotherTenantOrGarbageValueIsRejected() {
        when(redisCacheManager.get(contains("lumina:channel:bind:code:"))).thenReturn("42:9", "garbage");
        when(redisCacheManager.incrementAndGetWithExpire(anyString(), any(Duration.class))).thenReturn(1L);

        assertThat(service.bind(channel, "AB2C-DE3F", "staff-1", "")).isEqualTo(ChannelBindingServiceImpl.BindOutcome.INVALID);
        assertThat(service.bind(channel, "AB2C-DE3F", "staff-1", "")).isEqualTo(ChannelBindingServiceImpl.BindOutcome.INVALID);
        verify(identityMapper, never()).insert(any(ChannelIdentityDO.class));
        verify(conversationService, never()).dropAll(any(), anyString());
    }

    // ==================== 身份解析 ====================

    @Test
    void unboundSendersResolveToUnbound() {
        when(identityMapper.selectBinding(3L, 5L, "staff-1")).thenReturn(null);

        ChannelBindingServiceImpl.Resolved resolved = service.resolve(channel, "staff-1");

        assertThat(resolved.bound()).isFalse();
        assertThat(resolved.unavailableReason()).isNull();
    }

    @Test
    void identitySnapshotFromTheLoginCacheIsUsedFirst() {
        ChannelIdentityDO binding = binding(42L);
        when(identityMapper.selectBinding(3L, 5L, "staff-1")).thenReturn(binding);
        UserIdentitySnapshot snapshot = new UserIdentitySnapshot();
        snapshot.setUserId(42L);
        snapshot.setTenantId(3L);
        snapshot.setUsername("alice");
        snapshot.setRoles(List.of("TENANT_USER"));
        snapshot.setPermissions(List.of("agent:execute"));
        snapshot.setEnabled(true);
        when(redisCacheManager.getIdentitySnapshot(42L)).thenReturn(IdentitySnapshotCodec.write(snapshot));

        ChannelBindingServiceImpl.Resolved resolved = service.resolve(channel, "staff-1");

        assertThat(resolved.bound()).isTrue();
        assertThat(resolved.context().userId()).isEqualTo(42L);
        assertThat(resolved.context().username()).isEqualTo("alice");
        assertThat(resolved.context().roles()).containsExactly("TENANT_USER");
        assertThat(resolved.context().permissions()).containsExactly("agent:execute");
        verify(identityMapper, never()).selectActiveUsername(any(), any());
    }

    @Test
    void missingSnapshotFallsBackToTheDatabaseWithTheLoginRoleModel() {
        when(identityMapper.selectBinding(3L, 5L, "staff-1")).thenReturn(binding(42L));
        when(redisCacheManager.getIdentitySnapshot(42L)).thenReturn(null);
        when(identityMapper.selectActiveUsername(42L, 3L)).thenReturn("bob");
        when(identityMapper.selectRoleCodes(42L)).thenReturn(List.of("TENANT_USER"));
        when(identityMapper.selectPermissionCodes(42L)).thenReturn(List.of("agent:execute", "agent:list"));

        ChannelBindingServiceImpl.Resolved resolved = service.resolve(channel, "staff-1");

        assertThat(resolved.context().username()).isEqualTo("bob");
        assertThat(resolved.context().permissions()).containsExactly("agent:execute", "agent:list");
    }

    @Test
    void superAdminsFoldToTheWildcardPermission() {
        when(identityMapper.selectBinding(3L, 5L, "staff-1")).thenReturn(binding(1L));
        when(redisCacheManager.getIdentitySnapshot(1L)).thenReturn(null);
        when(identityMapper.selectActiveUsername(1L, 3L)).thenReturn("admin");
        when(identityMapper.selectRoleCodes(1L)).thenReturn(List.of("SUPER_ADMIN"));

        ChannelBindingServiceImpl.Resolved resolved = service.resolve(channel, "staff-1");

        assertThat(resolved.context().permissions()).containsExactly("*");
        verify(identityMapper, never()).selectPermissionCodes(any());
    }

    @Test
    void disabledMissingOrCrossTenantAccountsAreRefused() {
        when(identityMapper.selectBinding(3L, 5L, "staff-1")).thenReturn(binding(42L));

        UserIdentitySnapshot disabled = new UserIdentitySnapshot();
        disabled.setUserId(42L);
        disabled.setTenantId(3L);
        disabled.setEnabled(false);
        when(redisCacheManager.getIdentitySnapshot(42L)).thenReturn(IdentitySnapshotCodec.write(disabled));
        assertThat(service.resolve(channel, "staff-1").unavailableReason()).contains("已停用");

        // 快照属于别的租户：不信任，回源数据库；数据库里（通道租户内）也没有 → 拒绝
        UserIdentitySnapshot foreign = new UserIdentitySnapshot();
        foreign.setUserId(42L);
        foreign.setTenantId(9L);
        foreign.setEnabled(true);
        when(redisCacheManager.getIdentitySnapshot(42L)).thenReturn(IdentitySnapshotCodec.write(foreign));
        when(identityMapper.selectActiveUsername(42L, 3L)).thenReturn(null);
        ChannelBindingServiceImpl.Resolved resolved = service.resolve(channel, "staff-1");
        assertThat(resolved.bound()).isFalse();
        assertThat(resolved.unavailableReason()).contains("不存在、已停用或不属于当前租户");
    }

    // ==================== 解绑 / 自助 ====================

    @Test
    void unbindRemovesTheBindingAndInvalidatesItsConversations() {
        service.unbind(channel, "staff-1");

        verify(identityMapper).delete(any(Wrapper.class));
        verify(conversationService).dropAll(channel, "staff-1");
    }

    @Test
    void unbindMineOnlyAcceptsYourOwnBindings() {
        ChannelIdentityDO identity = new ChannelIdentityDO();
        identity.setId(77L);
        identity.setUserId(42L);
        identity.setChannelId(5L);
        identity.setPlatformUserId("staff-1");
        when(identityMapper.selectById(77L)).thenReturn(identity);

        service.unbindMine(77L);

        verify(identityMapper).deleteById(77L);
        verify(conversationService).dropAll(channel, "staff-1");

        identity.setUserId(43L);
        assertThatThrownBy(() -> service.unbindMine(77L))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getErrorCode()).isEqualTo(ErrorCode.NOT_FOUND);
        assertThatThrownBy(() -> service.unbindMine(99L)).isInstanceOf(BusinessException.class);
    }

    @Test
    void listMineReturnsTheBindingsOfTheCurrentUser() {
        ChannelIdentityDO identity = new ChannelIdentityDO();
        identity.setId(77L);
        identity.setUserId(42L);
        identity.setChannelId(5L);
        identity.setPlatformUserId("staff-1");
        when(identityMapper.selectList(any(Wrapper.class))).thenReturn(List.of(identity));
        when(channelMapper.selectBatchIds(any())).thenReturn(List.of(channel));

        List<ChannelIdentityVO> mine = service.listMine();

        assertThat(mine).hasSize(1);
        assertThat(mine.get(0).getChannelName()).isEqualTo("钉钉助手");
        assertThat(mine.get(0).getUserId()).isEqualTo(42L);
    }

    @Test
    void touchLastSeenNeverBreaksMessageProcessing() {
        org.mockito.Mockito.doThrow(new IllegalStateException("db down"))
                .when(identityMapper).update(any(), any(Wrapper.class));

        service.touchLastSeen(channel, "staff-1");

        verify(identityMapper).update(eq(null), any(Wrapper.class));
    }

    private static ChannelIdentityDO binding(Long userId) {
        ChannelIdentityDO binding = new ChannelIdentityDO();
        binding.setId(1L);
        binding.setUserId(userId);
        return binding;
    }
}
