-- V66: 菜单"定时触发器"更名为"触发器"（B4 入站 Webhook 触发器）
-- 背景：触发器自 V65 起支持 CRON / WEBHOOK 两种方式，菜单名仍叫"定时触发器"会让人以为只能定时触发。
--   菜单名存在 lumina_permission.permission_name：侧边栏按它显示，前端 utils/title.ts 再把它映射到 i18n。

-- 持久化变更说明书
-- 变更:
--   UPDATE lumina_permission SET permission_name = '触发器'
--     WHERE permission_code = 'agent:trigger' AND permission_name = '定时触发器' AND deleted = 0
-- 回滚:
--   UPDATE `lumina_permission` SET `permission_name` = '定时触发器' WHERE `permission_code` = 'agent:trigger';
-- 影响:
--   * 只改显示名：权限码 / 路径 / 排序 / 角色绑定都不变
--   * 带旧名条件：租户管理员自己改过菜单名的环境不会被覆盖
--   * 前端 title.ts 同时保留新旧两个名字到 menu.trigger 的映射，迁移前后显示一致

UPDATE `lumina_permission`
SET `permission_name` = '触发器'
WHERE `permission_code` = 'agent:trigger'
  AND `permission_name` = '定时触发器'
  AND `deleted` = 0;
