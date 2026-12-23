package io.lumina.base.audit;

import io.lumina.base.infrastructure.entity.UserDO;
import io.lumina.base.infrastructure.mapper.UserMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

/**
 * 审计操作人姓名补齐
 *
 * <p>{@code @Audit} 切面在请求线程上，直接带得出用户名；运行时事件（模型路由、工具审批……）由引擎在
 * 工作线程上发布，只带 user_id。审计行里的 username 是落库时的快照（用户改名 / 删除后仍可读），
 * 缺了它审计视图上就只能看到一个 ID 或被误标成 Agent。
 *
 * @author Lumina Team
 * @since 3.15.0
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class AuditUsernameResolver {

    private final UserMapper userMapper;

    /**
     * 按 user_id 取用户名
     *
     * @param userId   用户 ID（可空）
     * @param tenantId 事件归属的租户（可空；带上时用户必须属于该租户）
     * @return 用户名；查不到（用户已删除 / 不属于该租户）或查询失败时为 null，审计行照常落库、姓名留空
     */
    public String resolve(Long userId, Long tenantId) {
        if (userId == null) {
            return null;
        }
        try {
            UserDO user = userMapper.selectByUserId(userId);
            if (user == null || (tenantId != null && !tenantId.equals(user.getTenantId()))) {
                return null;
            }
            return user.getUsername();
        } catch (Exception e) {
            log.warn("审计操作人姓名补齐失败（审计行照常落库，姓名留空）: userId={}, error={}", userId, e.getMessage());
            return null;
        }
    }
}
