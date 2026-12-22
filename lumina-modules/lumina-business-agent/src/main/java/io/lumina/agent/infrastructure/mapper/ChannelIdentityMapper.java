package io.lumina.agent.infrastructure.mapper;

import com.baomidou.mybatisplus.annotation.InterceptorIgnore;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import io.lumina.agent.infrastructure.entity.ChannelIdentityDO;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.List;

/**
 * IM 用户与 Lumina 账号绑定 Mapper
 *
 * @author Lumina Team
 * @since 3.15.0
 */
@Mapper
public interface ChannelIdentityMapper extends BaseMapper<ChannelIdentityDO> {

    /**
     * 按通道 + 平台用户查询绑定。入站消息在异步线程上处理，此时还没有用户上下文，
     * 显式跳过租户插件并用通道归属租户约束
     *
     * @param tenantId       通道归属租户
     * @param channelId      通道 ID
     * @param platformUserId 平台侧用户标识
     * @return 绑定记录，未绑定返回 null
     */
    @InterceptorIgnore(tenantLine = "true")
    @Select("SELECT * FROM lumina_channel_identity WHERE tenant_id = #{tenantId} AND channel_id = #{channelId} "
            + "AND platform_user_id = #{platformUserId} LIMIT 1")
    ChannelIdentityDO selectBinding(@Param("tenantId") Long tenantId, @Param("channelId") Long channelId,
                                    @Param("platformUserId") String platformUserId);

    /**
     * 绑定账号是否仍可用：存在、未删除、属于通道租户、状态正常（status = 1）
     *
     * <p>身份快照缓存里没有这个用户（从未登录、快照过期）时回源数据库；与 base 模块 UserIdentityService
     * 判定 enabled 的口径一致。
     *
     * @return 可用返回用户名，否则 null
     */
    @InterceptorIgnore(tenantLine = "true")
    @Select("SELECT username FROM lumina_user WHERE user_id = #{userId} AND tenant_id = #{tenantId} "
            + "AND deleted = 0 AND status = 1 LIMIT 1")
    String selectActiveUsername(@Param("userId") Long userId, @Param("tenantId") Long tenantId);

    @InterceptorIgnore(tenantLine = "true")
    @Select("SELECT username FROM lumina_user WHERE user_id = #{userId} AND deleted = 0 LIMIT 1")
    String selectUsername(@Param("userId") Long userId);

    /** 与 base 模块 UserIdentityMapper.selectRoleCodesByUserId 同一口径（SQL 与 UserIdentityMapper 一致） */
    @InterceptorIgnore(tenantLine = "true")
    @Select("SELECT r.role_code FROM lumina_role r "
            + "INNER JOIN lumina_user_role ur ON r.role_id = ur.role_id "
            + "WHERE ur.user_id = #{userId} AND r.deleted = 0 AND r.status <> 0 "
            + "ORDER BY r.sort_order, r.role_id")
    List<String> selectRoleCodes(@Param("userId") Long userId);

    /** 与 base 模块 UserIdentityMapper.selectPermissionCodesByUserId 同一口径 */
    @InterceptorIgnore(tenantLine = "true")
    @Select("SELECT DISTINCT p.permission_code FROM lumina_permission p "
            + "INNER JOIN lumina_role_permission rp ON rp.permission_id = p.permission_id "
            + "INNER JOIN lumina_user_role ur ON ur.role_id = rp.role_id "
            + "INNER JOIN lumina_role r ON r.role_id = ur.role_id "
            + "WHERE ur.user_id = #{userId} AND p.deleted = 0 AND p.status = 1 "
            + "AND r.deleted = 0 AND r.status <> 0 "
            + "ORDER BY p.permission_code")
    List<String> selectPermissionCodes(@Param("userId") Long userId);
}
