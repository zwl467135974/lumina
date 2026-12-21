-- V61: 权限校验生效前的角色授权回填（v3.15.0 权限拦截器修复）
-- 背景：PermissionCheckInterceptor 此前只拦 /api/v1/base/**，agent 模块的 @RequirePermission 从未被执行。
-- v3.15 起拦截范围扩大到 /api/**，注解声明的权限开始真正生效，所以要先补齐默认角色的授权，
-- 否则下面两类角色会被挡在自己本来在用的页面之外：
--   1. 存量 TENANT_ADMIN：V34（A/B 测试）与 V41（定时触发器）新增权限时只授给了 SUPER_ADMIN，
--      但 lumina_ab_* 与 lumina_agent_trigger 都带 tenant_id、页面也在租户端菜单里，属于租户级功能。
--   2. 通过接口创建的租户的 TENANT_USER：TenantServiceImpl.createDefaultRolesForTenant 只给
--      TENANT_ADMIN 授全量权限，TENANT_USER 一个权限都没有（种子租户的角色由 V17 授了基础权限）。
--      校验生效后这类角色连 Agent 列表都打不开。只回填"一个权限都没有"的角色，不动已手动配置过的。
-- 新建租户不受影响——createDefaultRolesForTenant 自 v3.15 起给 TENANT_USER 授同一套基础权限。

-- 持久化变更说明书
-- 变更: 种子: (1) 给存量 role_code = 'TENANT_ADMIN' 的角色补 agent:trigger / ab-test / ab-test:view；
--       (2) 给"没有任何权限"的 role_code = 'TENANT_USER' 的角色补 V17 的 14 个基础权限
-- 回滚: DELETE rp FROM lumina_role_permission rp
--       JOIN lumina_role r ON r.role_id = rp.role_id
--       JOIN lumina_permission p ON p.permission_id = rp.permission_id
--       WHERE (r.role_code = 'TENANT_ADMIN'
--              AND p.permission_code IN ('agent:trigger', 'ab-test', 'ab-test:view'))
--          OR (r.role_code = 'TENANT_USER'
--              AND p.permission_code IN ('agent', 'agent:list', 'agent:execute', 'agent:tasks',
--                  'workflow', 'workflow:list', 'knowledge', 'knowledge:list', 'knowledge:search',
--                  'prompt', 'prompt:list', 'cost', 'cost:view', 'evaluation', 'evaluation:list'))
--         AND rp.create_time >= '<本迁移在该环境的执行时间>';
-- 影响: ALWAYS_IGNORE 无需改动；只增不改，uk_role_permission 保证不重复；
--       回填的权限在用户的权限缓存（最长 30 分钟）到期或重新登录后生效

-- 1. 存量 TENANT_ADMIN：补租户级功能的权限
INSERT IGNORE INTO `lumina_role_permission` (`role_id`, `permission_id`)
SELECT r.`role_id`, p.`permission_id`
FROM `lumina_role` r
JOIN `lumina_permission` p ON p.`permission_code` IN ('agent:trigger', 'ab-test', 'ab-test:view')
WHERE r.`role_code` = 'TENANT_ADMIN' AND r.`deleted` = 0 AND p.`deleted` = 0;

-- 2. 没有任何权限的 TENANT_USER：补 V17 定义的基础权限（查看 + 执行）
INSERT IGNORE INTO `lumina_role_permission` (`role_id`, `permission_id`)
SELECT r.`role_id`, p.`permission_id`
FROM `lumina_role` r
JOIN `lumina_permission` p ON p.`permission_code` IN (
    'agent', 'agent:list', 'agent:execute', 'agent:tasks',
    'workflow', 'workflow:list',
    'knowledge', 'knowledge:list', 'knowledge:search',
    'prompt', 'prompt:list',
    'cost', 'cost:view',
    'evaluation', 'evaluation:list'
) AND p.`deleted` = 0
WHERE r.`role_code` = 'TENANT_USER' AND r.`deleted` = 0
  AND NOT EXISTS (SELECT 1 FROM `lumina_role_permission` rp WHERE rp.`role_id` = r.`role_id`);
