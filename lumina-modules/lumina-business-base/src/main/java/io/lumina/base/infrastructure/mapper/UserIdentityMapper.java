package io.lumina.base.infrastructure.mapper;

import com.baomidou.mybatisplus.annotation.InterceptorIgnore;
import io.lumina.base.infrastructure.entity.TenantDO;
import io.lumina.base.infrastructure.entity.UserDO;
import io.lumina.base.infrastructure.entity.UserIdentityRow;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.List;

/**
 * 身份快照 Mapper
 *
 * <p>认证链路的数据入口：登录装载、快照刷新、会话撤销、租户状态同步。调用发生在身份建立之前，
 * 或由另一个租户的管理员触发（例如平台管理员停用账号），线程上的租户上下文与被查询的数据
 * 不一定一致——所以这里所有查询都跳过租户插件，按主键精确取数，不以"当前租户"推断可见范围。
 *
 * <p>只读。写入一律走各自的业务 Service。
 *
 * @author Lumina Team
 * @since 3.15.0
 */
@Mapper
@InterceptorIgnore(tenantLine = "true")
public interface UserIdentityMapper {

    /**
     * 按主键查询未删除的用户
     */
    @Select("SELECT * FROM lumina_user WHERE user_id = #{userId} AND deleted = 0")
    UserDO selectUserById(@Param("userId") Long userId);

    /**
     * 按主键批量查询未删除的用户
     */
    @Select("<script>" +
            "SELECT * FROM lumina_user WHERE deleted = 0 AND user_id IN " +
            "<foreach collection='userIds' item='id' open='(' separator=',' close=')'>#{id}</foreach>" +
            "</script>")
    List<UserDO> selectUsersByIds(@Param("userIds") List<Long> userIds);

    /**
     * 用户的角色编码（不含已删除、已停用的角色）
     */
    @Select("SELECT r.role_code FROM lumina_role r " +
            "INNER JOIN lumina_user_role ur ON r.role_id = ur.role_id " +
            "WHERE ur.user_id = #{userId} AND r.deleted = 0 AND r.status <> 0 " +
            "ORDER BY r.sort_order, r.role_id")
    List<String> selectRoleCodesByUserId(@Param("userId") Long userId);

    /**
     * 用户的权限编码（经由启用中的角色授予，不含已删除、已停用的权限）
     */
    @Select("SELECT DISTINCT p.permission_code FROM lumina_permission p " +
            "INNER JOIN lumina_role_permission rp ON rp.permission_id = p.permission_id " +
            "INNER JOIN lumina_user_role ur ON ur.role_id = rp.role_id " +
            "INNER JOIN lumina_role r ON r.role_id = ur.role_id " +
            "WHERE ur.user_id = #{userId} AND p.deleted = 0 AND p.status = 1 " +
            "AND r.deleted = 0 AND r.status <> 0 " +
            "ORDER BY p.permission_code")
    List<String> selectPermissionCodesByUserId(@Param("userId") Long userId);

    /**
     * 多个用户的角色编码：每行 (userId, code)
     */
    @Select("<script>" +
            "SELECT ur.user_id AS userId, r.role_code AS code FROM lumina_user_role ur " +
            "INNER JOIN lumina_role r ON r.role_id = ur.role_id " +
            "WHERE r.deleted = 0 AND r.status &lt;&gt; 0 AND ur.user_id IN " +
            "<foreach collection='userIds' item='id' open='(' separator=',' close=')'>#{id}</foreach>" +
            " ORDER BY ur.user_id, r.sort_order, r.role_id" +
            "</script>")
    List<UserIdentityRow> selectRoleCodesByUserIds(@Param("userIds") List<Long> userIds);

    /**
     * 多个用户的权限编码：每行 (userId, code)
     */
    @Select("<script>" +
            "SELECT DISTINCT ur.user_id AS userId, p.permission_code AS code FROM lumina_user_role ur " +
            "INNER JOIN lumina_role r ON r.role_id = ur.role_id " +
            "INNER JOIN lumina_role_permission rp ON rp.role_id = ur.role_id " +
            "INNER JOIN lumina_permission p ON p.permission_id = rp.permission_id " +
            "WHERE r.deleted = 0 AND r.status &lt;&gt; 0 AND p.deleted = 0 AND p.status = 1 AND ur.user_id IN " +
            "<foreach collection='userIds' item='id' open='(' separator=',' close=')'>#{id}</foreach>" +
            " ORDER BY ur.user_id, p.permission_code" +
            "</script>")
    List<UserIdentityRow> selectPermissionCodesByUserIds(@Param("userIds") List<Long> userIds);

    /**
     * 拥有指定角色的用户（角色变更后需要刷新快照的范围）
     */
    @Select("SELECT DISTINCT ur.user_id FROM lumina_user_role ur WHERE ur.role_id = #{roleId}")
    List<Long> selectUserIdsByRoleId(@Param("roleId") Long roleId);

    /**
     * 经由任意角色获得指定权限的用户（权限变更后需要刷新快照的范围）
     */
    @Select("SELECT DISTINCT ur.user_id FROM lumina_user_role ur " +
            "INNER JOIN lumina_role_permission rp ON rp.role_id = ur.role_id " +
            "WHERE rp.permission_id = #{permissionId}")
    List<Long> selectUserIdsByPermissionId(@Param("permissionId") Long permissionId);

    /**
     * 租户下未删除的用户
     */
    @Select("SELECT user_id FROM lumina_user WHERE tenant_id = #{tenantId} AND deleted = 0")
    List<Long> selectUserIdsByTenantId(@Param("tenantId") Long tenantId);

    /**
     * 按主键查询未删除的租户
     */
    @Select("SELECT * FROM lumina_tenant WHERE tenant_id = #{tenantId} AND deleted = 0")
    TenantDO selectTenantById(@Param("tenantId") Long tenantId);

    /**
     * 按租户编码查询未删除的租户（大小写不敏感：登录页输入 acme 与 ACME 等价）
     */
    @Select("SELECT * FROM lumina_tenant WHERE UPPER(tenant_code) = UPPER(#{tenantCode}) AND deleted = 0 LIMIT 1")
    TenantDO selectTenantByCode(@Param("tenantCode") String tenantCode);

    /**
     * 全部未删除租户的 ID（启动时同步租户状态）
     */
    @Select("SELECT tenant_id FROM lumina_tenant WHERE deleted = 0")
    List<Long> selectAllTenantIds();
}
