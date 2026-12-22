package io.lumina.base.service;

import io.lumina.base.infrastructure.entity.TenantDO;
import io.lumina.common.core.LoginUser;
import io.lumina.common.identity.IdentityDecision;

import java.util.Collection;
import java.util.List;

/**
 * 用户身份服务
 *
 * <p>维护认证链路每个请求读取的身份快照（{@code user:identity:{userId}}）：
 * 角色、权限、启用状态、会话下限。网关与单体过滤器只读这份快照，不再各自回源。
 *
 * <p>写穿规则：
 * <ul>
 *   <li>登录：写入快照，保留已有的会话下限（被撤销的旧会话不会因为重新登录而复活）</li>
 *   <li>角色 / 权限 / 账号变更：事务提交后刷新受影响用户的快照</li>
 *   <li>停用、删除、重置密码、强制下线：在事务内撤销会话——撤销失败则整个操作失败，
 *       不会出现"密码已改但旧会话仍有效"</li>
 * </ul>
 *
 * @author Lumina Team
 * @since 3.15.0
 */
public interface UserIdentityService {

    /**
     * 登录成功后写入身份快照
     *
     * @param userId      用户 ID
     * @param roles       角色编码
     * @param permissions 权限编码
     */
    void recordLogin(Long userId, List<String> roles, List<String> permissions);

    /**
     * 事务提交后刷新用户的身份快照（资料、角色、权限、启用状态以数据库为准）
     *
     * @param userId 用户 ID
     */
    void refreshAfterCommit(Long userId);

    /**
     * 事务提交后刷新拥有指定角色的用户（角色信息、状态、权限分配变更后使用）
     *
     * @param roleId 角色 ID
     */
    void refreshByRoleAfterCommit(Long roleId);

    /**
     * 事务提交后刷新经由任意角色获得指定权限的用户（权限停用、删除后使用）
     *
     * @param permissionId 权限 ID
     */
    void refreshByPermissionAfterCommit(Long permissionId);

    /**
     * 撤销用户的全部会话：当前时刻及之前签发的 JWT 立即失效，之后签发的不受影响。
     * 在事务内调用——撤销失败时事务回滚，调用方的变更不会生效。
     *
     * @param userId 用户 ID
     */
    void revokeSessions(Long userId);

    /**
     * 事务提交后清除用户的身份快照（用户被删除后使用：之后任何 Token 都无法通过认证）
     *
     * @param userId 用户 ID
     */
    void purgeAfterCommit(Long userId);

    /**
     * 认证判定：Token 的签名与有效期已校验通过，判断会话、账号与租户现在是否仍然有效
     *
     * @param tokenUser 从 Token 解析出的用户信息
     * @return 判定结果；放行时携带权威身份（角色、权限以快照为准）
     */
    IdentityDecision authenticate(LoginUser tokenUser);

    /**
     * API Token 路径的即时校验：账号未停用、租户可用。API Token 的校验结果另有 5 分钟缓存，
     * 这里补上缓存窗口内的停用 / 到期判断
     *
     * @param userId   用户 ID
     * @param tenantId Token 所属租户
     * @return 可用返回 null，否则为拒绝判定
     */
    IdentityDecision checkApiTokenAccess(Long userId, Long tenantId);

    /**
     * 用户当前的有效权限，用于把 API Token 的 scope 收敛到属主权限之内
     *
     * <p>与 {@code BaseContext.hasPermission} 同语义：超级管理员返回 {@code ["*"]}，其余返回权限码
     * （可含通配前缀，如 {@code agent:*}）。优先读身份快照；没有快照（无登录态）时回源数据库。
     * 读取失败时抛出异常，由调用方按其失败策略处理。
     *
     * @param userId 用户 ID
     * @return 有效权限码；没有权限返回空列表
     */
    List<String> currentPermissions(Long userId);

    /**
     * 把身份快照里的权威身份（用户名、租户、角色、权限）覆盖到 Token 解析结果上；没有快照时保持原样
     *
     * @param loginUser 从 Token 解析出的用户信息（需已设置 token）
     * @return 是否已应用快照
     */
    boolean applyCurrentIdentity(LoginUser loginUser);

    /**
     * 登录时校验租户可用（以数据库为准），并刷新租户状态缓存
     *
     * @param tenantId 用户所属租户
     * @return 可用的租户记录；平台租户返回 null
     */
    TenantDO requireUsableTenant(Long tenantId);
}
