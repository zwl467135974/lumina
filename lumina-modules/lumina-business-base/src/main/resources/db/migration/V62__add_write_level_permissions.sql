-- V62: 补齐权限表里缺失的权限码，并把写操作细化到按钮级（v3.15.0 权限模型对齐）
-- 背景：权限校验自 v3.15 起对 /api/** 生效（见 V61），对齐时发现两类缺口：
--   1. 注解在用、权限表里却没有的权限码（17 个，全部在 base 模块）：这些端点实际只有超级管理员可用，
--      角色管理里根本勾不到。前端系统管理页用的还是不带 system: 前缀的旧码（user:view 等），同样对不上。
--   2. 写操作只有类级别的页面权限：能看 Prompt 列表就能改、能删。权限表里缺的是这些写权限码
--      （prompt:update / workflow:delete / budget:delete 等），本迁移补齐，Controller 侧同步改为方法级注解。
-- 授权规则：已经持有"父菜单权限"的角色自动获得新增的子权限。于是——
--   种子租户的 TENANT_ADMIN 持有 system:user / system:role / prompt / workflow 等，拿到对应的写权限，
--   但拿不到 system:dict / system:online / system:tenant / monitor:* 下的新码（它本来就没有这些菜单）；
--   通过接口创建的租户的 TENANT_ADMIN 持有全部菜单，拿到全部新码；SUPER_ADMIN 同理。
-- 新建租户不受影响——TENANT_ADMIN 授全部权限，TENANT_USER 授 V17 的基础权限（不含写权限）。

-- 持久化变更说明书
-- 变更: 种子: 新增 29 个按钮权限（permission_type = 2），挂到各自的菜单权限下；
--       并授予所有已持有对应父菜单权限的角色
-- 回滚: DELETE rp FROM lumina_role_permission rp
--       JOIN lumina_permission p ON p.permission_id = rp.permission_id
--       WHERE p.permission_code IN (下面 29 个码) AND rp.create_time >= '<本迁移在该环境的执行时间>';
--       DELETE FROM lumina_permission
--       WHERE permission_code IN (下面 29 个码) AND create_time >= '<本迁移在该环境的执行时间>';
-- 影响: ALWAYS_IGNORE 无需改动；uk_permission_code 保证权限行不重复、uk_role_permission 保证授权不重复；
--       回填的权限在用户的权限缓存（最长 30 分钟）到期或重新登录后生效；
--       行为变化——TENANT_USER 不再能新建 / 修改 / 删除 Agent、Prompt、工作流、评估数据集等（V17 定义它只有查看与执行）

-- 1. 新增权限码
INSERT INTO `lumina_permission` (`parent_id`, `permission_code`, `permission_name`, `permission_type`, `sort_order`)
SELECT p.`permission_id`, s.`code`, s.`name`, 2, s.`sort`
FROM (
    -- 系统管理：补齐注解在用、表里没有的码
    SELECT 'system:dict' AS parent, 'system:dict:list' AS code, '字典查询' AS name, 1 AS sort
    UNION ALL SELECT 'system:dict', 'system:dict:create', '新增字典', 2
    UNION ALL SELECT 'system:dict', 'system:dict:update', '编辑字典', 3
    UNION ALL SELECT 'system:dict', 'system:dict:delete', '删除字典', 4
    UNION ALL SELECT 'system:dict', 'system:dict-item:list', '字典项查询', 5
    UNION ALL SELECT 'system:dict', 'system:dict-item:create', '新增字典项', 6
    UNION ALL SELECT 'system:dict', 'system:dict-item:update', '编辑字典项', 7
    UNION ALL SELECT 'system:dict', 'system:dict-item:delete', '删除字典项', 8
    UNION ALL SELECT 'system:online', 'system:online:list', '在线用户查询', 1
    UNION ALL SELECT 'system:online', 'system:online:force_logout', '强制下线', 2
    UNION ALL SELECT 'system:permission', 'system:permission:list', '权限列表', 1
    UNION ALL SELECT 'system:permission', 'system:permission:query', '权限详情', 2
    UNION ALL SELECT 'system:permission', 'system:permission:delete', '删除权限', 5
    UNION ALL SELECT 'system:role', 'system:role:query', '角色详情', 1
    UNION ALL SELECT 'system:tenant', 'system:tenant:query', '租户详情', 1
    UNION ALL SELECT 'system:user', 'system:user:query', '用户查询', 5
    UNION ALL SELECT 'system:user', 'system:user:reset', '重置密码', 6
    -- 业务模块：写操作需要的按钮权限
    UNION ALL SELECT 'prompt', 'prompt:update', '编辑 Prompt', 4
    UNION ALL SELECT 'prompt', 'prompt:delete', '删除 Prompt', 5
    UNION ALL SELECT 'workflow', 'workflow:update', '编辑工作流', 4
    UNION ALL SELECT 'workflow', 'workflow:publish', '发布工作流', 5
    UNION ALL SELECT 'workflow', 'workflow:delete', '删除工作流', 6
    UNION ALL SELECT 'knowledge-base', 'knowledge-base:delete', '删除知识库', 4
    UNION ALL SELECT 'evaluation', 'evaluation:delete', '删除数据集', 4
    UNION ALL SELECT 'budget', 'budget:delete', '删除预算规则', 3
    UNION ALL SELECT 'ab-test', 'ab-test:create', '创建 / 删除实验', 2
    UNION ALL SELECT 'ab-test', 'ab-test:run', '启停实验', 3
    UNION ALL SELECT 'monitor:mcp', 'monitor:mcp:manage', '注册 / 注销 MCP 服务', 1
    UNION ALL SELECT 'monitor:tools', 'monitor:tools:clear', '清空调用记录', 1
) s
JOIN `lumina_permission` p ON p.`permission_code` = s.`parent` AND p.`deleted` = 0
ON DUPLICATE KEY UPDATE `parent_id` = VALUES(`parent_id`), `permission_name` = VALUES(`permission_name`), `permission_type` = VALUES(`permission_type`);

-- 2. 授权：已持有父菜单权限的角色，自动获得新增的子权限
INSERT IGNORE INTO `lumina_role_permission` (`role_id`, `permission_id`)
SELECT rp.`role_id`, p.`permission_id`
FROM `lumina_permission` p
JOIN `lumina_permission` parent ON parent.`permission_id` = p.`parent_id`
JOIN `lumina_role_permission` rp ON rp.`permission_id` = parent.`permission_id`
JOIN `lumina_role` r ON r.`role_id` = rp.`role_id` AND r.`deleted` = 0
WHERE p.`permission_code` IN (
    'system:dict:list', 'system:dict:create', 'system:dict:update', 'system:dict:delete',
    'system:dict-item:list', 'system:dict-item:create', 'system:dict-item:update', 'system:dict-item:delete',
    'system:online:list', 'system:online:force_logout',
    'system:permission:list', 'system:permission:query', 'system:permission:delete',
    'system:role:query', 'system:tenant:query', 'system:user:query', 'system:user:reset',
    'prompt:update', 'prompt:delete',
    'workflow:update', 'workflow:publish', 'workflow:delete',
    'knowledge-base:delete', 'evaluation:delete', 'budget:delete',
    'ab-test:create', 'ab-test:run',
    'monitor:mcp:manage', 'monitor:tools:clear'
);
