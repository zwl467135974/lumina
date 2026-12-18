-- V60: 工具调用审批权限回填（v3.15.0 工具审批可用化）
-- 背景：V50 新增 agent:tool-approval 时只授给了 SUPER_ADMIN。存量租户的 TENANT_ADMIN
-- 角色没有这一权限，租户管理员无法审批本租户的工具调用。新建租户不受影响——
-- TenantServiceImpl.createDefaultRolesForTenant 创建角色时已授全部权限。

-- 持久化变更说明书
-- 变更: 种子: 给存量 role_code = 'TENANT_ADMIN' 的角色补 agent:tool-approval
-- 回滚: DELETE rp FROM lumina_role_permission rp
--       JOIN lumina_role r ON r.role_id = rp.role_id
--       JOIN lumina_permission p ON p.permission_id = rp.permission_id
--       WHERE r.role_code = 'TENANT_ADMIN' AND p.permission_code = 'agent:tool-approval'
--         AND r.create_time < '<本迁移在该环境的执行时间>';
-- 影响: ALWAYS_IGNORE 无需改动；只增不改，uk_role_permission 保证不重复；
--       回填的权限在用户的权限缓存（最长 30 分钟）到期或重新登录后生效

INSERT IGNORE INTO `lumina_role_permission` (`role_id`, `permission_id`)
SELECT r.`role_id`, p.`permission_id`
FROM `lumina_role` r
JOIN `lumina_permission` p ON p.`permission_code` = 'agent:tool-approval'
WHERE r.`role_code` = 'TENANT_ADMIN' AND r.`deleted` = 0;
