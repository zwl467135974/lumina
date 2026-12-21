package io.lumina.base.service;

import io.lumina.base.infrastructure.entity.TenantDO;

/**
 * 租户状态服务
 *
 * <p>维护认证链路读取的租户状态缓存（{@code tenant:state:{tenantId}}）：租户被停用或到期后，
 * 其下所有用户的会话与 API Token 立即失效。租户数量有限、用户数量不限，所以租户状态单独缓存，
 * 而不是逐个刷新每个用户的身份快照。
 *
 * @author Lumina Team
 * @since 3.15.0
 */
public interface TenantStateService {

    /**
     * 以数据库为准刷新租户状态缓存；租户不存在或已删除时清除缓存
     *
     * @param tenantId 租户 ID；平台租户（0）不受租户状态约束，直接返回
     */
    void refresh(Long tenantId);

    /**
     * 事务提交后刷新（租户信息更新、启停后使用）
     *
     * @param tenantId 租户 ID
     */
    void refreshAfterCommit(Long tenantId);

    /**
     * 用已读取的租户记录刷新缓存（登录时使用，避免重复查询）
     *
     * @param tenant 租户记录；为 null 或平台租户时不处理
     */
    void record(TenantDO tenant);

    /**
     * 清除租户状态缓存（租户被删除后使用）
     *
     * @param tenantId 租户 ID
     */
    void evict(Long tenantId);

    /**
     * 启动时全量同步：升级前创建的租户也要有状态缓存，否则其用户无法通过认证
     */
    void syncAll();

    /**
     * 校验租户当前可否使用（以数据库为准，登录时调用）
     *
     * @param tenantId 租户 ID；平台租户（0）直接返回 null
     * @return 租户记录；平台租户返回 null
     * @throws io.lumina.common.exception.BusinessException 租户不存在 / 已停用 / 已到期
     */
    TenantDO requireUsable(Long tenantId);
}
