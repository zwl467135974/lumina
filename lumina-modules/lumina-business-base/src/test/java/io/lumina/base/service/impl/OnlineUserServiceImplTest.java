package io.lumina.base.service.impl;

import io.lumina.base.api.vo.user.OnlineUserVO;
import io.lumina.base.service.UserIdentityService;
import io.lumina.common.util.JwtUtil;
import io.lumina.common.exception.BusinessException;
import io.lumina.common.core.ErrorCode;
import io.lumina.framework.cache.RedisCacheManager;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InOrder;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.Collection;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * OnlineUserServiceImpl 单元测试
 *
 * <p>强制下线的关键是让 Token 真正失效（撤销会话），在线列表只是展示；两者的先后与容错在这里固定。
 *
 * @author Lumina Team
 * @since 3.15.0
 */
@ExtendWith(MockitoExtension.class)
class OnlineUserServiceImplTest {

    private static final String ONLINE_KEY = "online:users";

    @Mock
    private RedisCacheManager redisCacheManager;

    @Mock
    private UserIdentityService userIdentityService;

    @Mock
    private JwtUtil jwtUtil;

    private static final long DAY = 24L * 60 * 60 * 1000;

    @BeforeEach
    void tokenLifetime() {
        lenient().when(jwtUtil.getExpirationTime()).thenReturn(7 * DAY);
    }

    @InjectMocks
    private OnlineUserServiceImpl service;

    @Test
    void sessionsOlderThanATokenLifetimeAreNoLongerListedAsOnline() {
        // 被删除 / 被强制下线又没走登出的用户：记录会一直留在 ZSET 里，读取时按 Token 有效期判定已下线并清掉
        long now = System.currentTimeMillis();
        when(redisCacheManager.zRange(ONLINE_KEY)).thenReturn(List.of("1:admin", "10:ghost", "11:bob"));
        when(redisCacheManager.zScore(ONLINE_KEY, "1:admin")).thenReturn((double) now);
        when(redisCacheManager.zScore(ONLINE_KEY, "10:ghost")).thenReturn((double) (now - 8 * DAY));
        when(redisCacheManager.zScore(ONLINE_KEY, "11:bob")).thenReturn((double) (now - 6 * DAY));

        List<OnlineUserVO> online = service.listOnline(null);

        assertThat(online).extracting(OnlineUserVO::getUserId).containsExactly(1L, 11L);
        verify(redisCacheManager).zRemove(ONLINE_KEY, "10:ghost");
        verify(redisCacheManager, never()).zRemove(ONLINE_KEY, "11:bob");
    }

    @Test
    void forceLogoutRevokesSessionsBeforeTouchingTheOnlineList() {
        when(redisCacheManager.zRange(ONLINE_KEY)).thenReturn(List.of("10:alice", "11:bob"));

        service.forceLogout(10L);

        InOrder inOrder = inOrder(userIdentityService, redisCacheManager);
        inOrder.verify(userIdentityService).revokeSessions(10L);
        inOrder.verify(redisCacheManager).zRemove(ONLINE_KEY, "10:alice");
    }

    @Test
    void forceLogoutStillRevokesWhenTheUserIsNotListedAsOnline() {
        // 在线记录可能已过期或丢失，但 Token 仍然有效——下线不能因此失败
        when(redisCacheManager.zRange(ONLINE_KEY)).thenReturn(List.of());

        assertThatCode(() -> service.forceLogout(10L)).doesNotThrowAnyException();

        verify(userIdentityService).revokeSessions(10L);
    }

    @Test
    void forceLogoutForAnUnknownUserFailsWithoutTouchingRedis() {
        doThrow(new BusinessException(ErrorCode.USER_NOT_FOUND)).when(userIdentityService).revokeSessions(99L);

        assertThatThrownBy(() -> service.forceLogout(99L))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getErrorCode())
                .isEqualTo(ErrorCode.USER_NOT_FOUND);
        verify(redisCacheManager, never()).zRemove(anyString(), anyString());
    }

    @Test
    void forceLogoutSucceedsWhenTheOnlineListIsUnavailable() {
        // 会话已经撤销，在线列表读不出来不能把整个操作判为失败
        when(redisCacheManager.zRange(ONLINE_KEY)).thenThrow(new IllegalStateException("redis down"));

        assertThatCode(() -> service.forceLogout(10L)).doesNotThrowAnyException();

        verify(userIdentityService).revokeSessions(10L);
    }

    @Test
    void forceLogoutOnlyRemovesTheTargetUsersEntry() {
        Collection<String> members = List.of("1:admin", "10:alice");
        when(redisCacheManager.zRange(ONLINE_KEY)).thenReturn(members);

        service.forceLogout(10L);

        verify(redisCacheManager).zRemove(ONLINE_KEY, "10:alice");
        verify(redisCacheManager, never()).zRemove(ONLINE_KEY, "1:admin");
    }
}
