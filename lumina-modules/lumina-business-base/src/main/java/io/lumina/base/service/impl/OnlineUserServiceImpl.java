package io.lumina.base.service.impl;

import io.lumina.base.api.vo.user.OnlineUserVO;
import io.lumina.base.service.OnlineUserService;
import io.lumina.base.service.UserIdentityService;
import io.lumina.common.util.JwtUtil;
import io.lumina.framework.cache.RedisCacheManager;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;

/**
 * 在线用户业务服务实现
 * <p>
 * 基于 RedisCacheManager 的 ZSET 方法维护在线状态。
 *
 * @author Lumina Team
 * @since 1.0.0
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class OnlineUserServiceImpl implements OnlineUserService {

    private static final String ONLINE_KEY = "online:users";

    private final RedisCacheManager redisCacheManager;

    private final UserIdentityService userIdentityService;

    private final JwtUtil jwtUtil;

    @Override
    public List<OnlineUserVO> listOnline(String username) {
        Collection<String> members = redisCacheManager.zRange(ONLINE_KEY);
        if (members == null || members.isEmpty()) {
            return List.of();
        }

        // 在线记录没有逐成员的过期时间：登录时间早于一个 Token 有效期的会话必然已失效，读取时顺手清掉，
        // 否则被删除、被强制下线（未走登出）的用户会永远显示为在线
        long staleBefore = System.currentTimeMillis() - jwtUtil.getExpirationTime();

        List<OnlineUserVO> result = new ArrayList<>();
        for (String entry : members) {
            String[] parts = entry.split(":", 2);
            if (parts.length < 2) continue;

            Long userId;
            try {
                userId = Long.parseLong(parts[0]);
            } catch (NumberFormatException e) {
                log.warn("在线用户记录格式异常，跳过: entry={}", entry);
                continue;
            }
            String uname = parts[1];

            Double score = redisCacheManager.zScore(ONLINE_KEY, entry);
            if (score != null && score.longValue() < staleBefore) {
                redisCacheManager.zRemove(ONLINE_KEY, entry);
                continue;
            }

            if (StringUtils.hasText(username) && !uname.toLowerCase().contains(username.toLowerCase())) {
                continue;
            }

            LocalDateTime loginTime = null;
            if (score != null) {
                loginTime = LocalDateTime.ofInstant(
                        Instant.ofEpochMilli(score.longValue()), ZoneId.systemDefault());
            }

            OnlineUserVO vo = new OnlineUserVO();
            vo.setUserId(userId);
            vo.setUsername(uname);
            vo.setLoginTime(loginTime);
            result.add(vo);
        }
        return result;
    }

    @Override
    public void forceLogout(Long userId) {
        // 先撤销会话：只从在线列表里移除并不能让 Token 失效。用户不存在时抛 USER_NOT_FOUND
        userIdentityService.revokeSessions(userId);

        // 再移除在线记录（展示用，失败不影响下线结果）
        try {
            Collection<String> members = redisCacheManager.zRange(ONLINE_KEY);
            if (members != null) {
                for (String entry : members) {
                    if (entry.startsWith(userId + ":")) {
                        redisCacheManager.zRemove(ONLINE_KEY, entry);
                        break;
                    }
                }
            }
        } catch (Exception e) {
            log.warn("移除在线记录失败（不影响强制下线）: userId={}, error={}", userId, e.getMessage());
        }
        log.info("强制下线用户: userId={}", userId);
    }

    @Override
    public void recordLogin(Long userId, String username) {
        redisCacheManager.zAdd(ONLINE_KEY, System.currentTimeMillis(), userId + ":" + username);
        log.info("记录用户登录: userId={}, username={}", userId, username);
    }

    @Override
    public void recordLogout(Long userId) {
        Collection<String> members = redisCacheManager.zRange(ONLINE_KEY);
        if (members != null) {
            for (String entry : members) {
                if (entry.startsWith(userId + ":")) {
                    redisCacheManager.zRemove(ONLINE_KEY, entry);
                    break;
                }
            }
        }
    }
}
