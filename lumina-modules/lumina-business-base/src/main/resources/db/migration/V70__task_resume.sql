-- V70: 异步任务断点续跑（路线图 Q3：C5）
-- 背景：lumina_session_run / lumina_session_event（V69）已经能把一次执行还原成"模型可见上下文 + 结果未知的工具调用"。
--   任务被中断后可以从中断处续跑：任务被服务重启 / 进程死亡打断（INTERRUPTED）、明确失败（FAILED）或被取消（CANCELLED）时，
--   在同一个 Turn（taskUuid）下开一个新的 Run（kind = RESUME、首事件 RUN_RESUMED）：不重做已完成的工作，
--   结果未知的工具调用默认不重放（可证明只读的工具除外；显式授权后允许重试）。
--   本迁移给任务表加上续跑指令的三列（只消费一次：执行线程取走后清空），并新增权限码 agent:task-resume。

-- 持久化变更说明书
-- 变更:
--   1. ALTER TABLE lumina_agent_task ADD COLUMN resume_from_run_id VARCHAR(32) NULL,
--      resume_by BIGINT NULL, resume_allow_retry_unknown TINYINT(1) NOT NULL DEFAULT 0
--   2. 种子: 新增按钮权限 agent:task-resume（permission_type = 2，挂在 agent 菜单下），授予已持有 agent 菜单的角色
-- 回滚:
--   DELETE rp FROM lumina_role_permission rp JOIN lumina_permission p ON p.permission_id = rp.permission_id
--     WHERE p.permission_code = 'agent:task-resume';
--   DELETE FROM lumina_permission WHERE permission_code = 'agent:task-resume';
--   ALTER TABLE lumina_agent_task DROP COLUMN resume_from_run_id, DROP COLUMN resume_by, DROP COLUMN resume_allow_retry_unknown;
-- 影响:
--   * lumina_agent_task 带 tenant_id，走租户插件；新列全部可空或带默认值，存量行不受影响
--   * 续跑指令只在 QUEUED 状态下被受理（乐观更新），执行线程取走时清空；任务历次续跑记录在 lumina_session_run 上
--     （kind / resumed_from_run_id / resumed_by）
--   * 新权限码在用户的权限缓存（最长 30 分钟）到期或重新登录后生效

ALTER TABLE `lumina_agent_task`
    ADD COLUMN `resume_from_run_id` VARCHAR(32) NULL COMMENT '续跑：从哪次 Run 续（被中断 Run 的 run_id）；执行线程取走后清空' AFTER `instance_id`,
    ADD COLUMN `resume_by` BIGINT NULL COMMENT '续跑：发起续跑的用户 ID' AFTER `resume_from_run_id`,
    ADD COLUMN `resume_allow_retry_unknown` TINYINT(1) NOT NULL DEFAULT 0 COMMENT '续跑：是否显式授权重试结果未知的工具调用' AFTER `resume_by`;

INSERT INTO `lumina_permission` (`parent_id`, `permission_code`, `permission_name`, `permission_type`, `sort_order`)
SELECT p.`permission_id`, 'agent:task-resume', '续跑异步任务', 2, 10
FROM `lumina_permission` p WHERE p.`permission_code` = 'agent'
ON DUPLICATE KEY UPDATE `permission_name` = VALUES(`permission_name`);

INSERT IGNORE INTO `lumina_role_permission` (`role_id`, `permission_id`)
SELECT rp.`role_id`, p.`permission_id`
FROM `lumina_permission` p
JOIN `lumina_permission` parent ON parent.`permission_id` = p.`parent_id`
JOIN `lumina_role_permission` rp ON rp.`permission_id` = parent.`permission_id`
JOIN `lumina_role` r ON r.`role_id` = rp.`role_id` AND r.`deleted` = 0
WHERE p.`permission_code` = 'agent:task-resume';
