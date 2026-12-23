-- V68: 审计导出与 AI 事件关联（D1）
-- 背景：审计日志此前只有一个分页查询端点、没有导出；审计表与 Trace / 工具用量之间没有关联字段，
--   "这次执行调了哪些工具、检索了什么、经过了哪些审批"从审计面回答不了；工具审批记录只存 Redis
--   （终态 60 秒后消失），"审批记录"无法回看。本迁移：
--   1. lumina_audit_log 增加 trace_uuid / conversation_uuid（运行时 AI 事件关联到一次执行 / 一个会话）
--      与 (tenant_id, create_time) 复合索引（按时间范围筛选与导出不再跨租户扫描）
--   2. lumina_tool_usage 增加 trace_uuid / conversation_uuid（每次工具调用归属到一次执行）
--   3. 新建 lumina_tool_approval：工具审批记录的持久化台账（创建时写入，终态时更新）
--   4. 权限种子：system:audit:export（导出审计日志，挂在 system:audit 下）；授给 SUPER_ADMIN 与全部 TENANT_ADMIN

-- 持久化变更说明书
-- 变更:
--   1. ALTER TABLE lumina_audit_log 增加 trace_uuid / conversation_uuid 列、索引 idx_audit_tenant_time / idx_audit_trace
--   2. ALTER TABLE lumina_tool_usage 增加 trace_uuid / conversation_uuid 列、索引 idx_tool_usage_trace
--   3. CREATE TABLE lumina_tool_approval（主键 approval_id；带 tenant_id；台账型，不做逻辑删除）
--   4. 种子: 权限 system:audit:export（按钮级，parent=system:audit）；授 SUPER_ADMIN (role_id=1) 与全部 TENANT_ADMIN
-- 回滚:
--   DELETE rp FROM lumina_role_permission rp JOIN lumina_permission p ON p.permission_id = rp.permission_id
--     WHERE p.permission_code = 'system:audit:export';
--   DELETE FROM lumina_permission WHERE permission_code = 'system:audit:export';
--   DROP TABLE IF EXISTS `lumina_tool_approval`;
--   ALTER TABLE `lumina_tool_usage` DROP INDEX `idx_tool_usage_trace`, DROP COLUMN `conversation_uuid`, DROP COLUMN `trace_uuid`;
--   ALTER TABLE `lumina_audit_log` DROP INDEX `idx_audit_trace`, DROP INDEX `idx_audit_tenant_time`,
--     DROP COLUMN `conversation_uuid`, DROP COLUMN `trace_uuid`;
-- 影响:
--   * lumina_audit_log / lumina_tool_usage 已在 TenantLineHandler.ALWAYS_IGNORE，查询仍按 tenant_id 手动过滤；
--     lumina_tool_approval 带 tenant_id，由 TenantLineHandler 自动检测（台账在请求线程与等待线程上写入，
--     两处都显式带租户）；如后续出现无 BaseContext 的写入方，再加入 ALWAYS_IGNORE 并显式带租户
--   * 存量审计行 / 工具用量行的 trace_uuid / conversation_uuid 为 NULL = 历史事件无关联（不回填）
--   * 加列在 MySQL 8 为 INSTANT，加索引为 INPLACE（不阻塞读写）；lumina_audit_log 行数大时评估在低峰执行
--   * 导出是审计面的批量外发动作，单独授权，不随 system:audit 自动获得（未来自定义角色持有审计菜单不等于可导出）

ALTER TABLE `lumina_audit_log`
    ADD COLUMN `trace_uuid`        VARCHAR(64) NULL COMMENT '关联的执行 Trace UUID（运行时 AI 事件）' AFTER `agent_id`,
    ADD COLUMN `conversation_uuid`  VARCHAR(64) NULL COMMENT '关联的会话 UUID' AFTER `trace_uuid`,
    ADD INDEX `idx_audit_tenant_time` (`tenant_id`, `create_time`),
    ADD INDEX `idx_audit_trace` (`trace_uuid`);

ALTER TABLE `lumina_tool_usage`
    ADD COLUMN `trace_uuid`        VARCHAR(64) NULL COMMENT '所属执行 Trace UUID' AFTER `tool_name`,
    ADD COLUMN `conversation_uuid` VARCHAR(64) NULL COMMENT '所属会话 UUID' AFTER `trace_uuid`,
    ADD INDEX `idx_tool_usage_trace` (`trace_uuid`);

CREATE TABLE IF NOT EXISTS `lumina_tool_approval` (
    `approval_id`        VARCHAR(64)   NOT NULL COMMENT '审批 ID（与 Redis 记录同一个 ID）',
    `tenant_id`          BIGINT        NOT NULL DEFAULT 0 COMMENT '租户 ID',
    `agent_id`           BIGINT        NULL COMMENT '发起调用的 Agent ID',
    `trace_uuid`         VARCHAR(64)   NULL COMMENT '所属执行 Trace UUID',
    `conversation_uuid`  VARCHAR(64)   NULL COMMENT '会话 UUID（非会话入口为空）',
    `requester_user_id`  BIGINT        NULL COMMENT '发起调用的用户',
    `tool_name`          VARCHAR(128)  NOT NULL COMMENT '工具名',
    `category`           VARCHAR(64)   NULL COMMENT '工具分类',
    `reason`             VARCHAR(500)  NULL COMMENT '拦截器给出的审批原因',
    `params_preview`     VARCHAR(1000) NULL COMMENT '参数预览（已脱敏、已截断）',
    `status`             VARCHAR(16)   NOT NULL COMMENT 'PENDING / APPROVED / REJECTED / EXPIRED',
    `expires_at`         DATETIME(3)   NULL COMMENT '截止时间（超过即不可再决定）',
    `decided_by`         BIGINT        NULL COMMENT '做出决定的用户（超时为空）',
    `decided_at`         DATETIME(3)   NULL COMMENT '决定时间',
    `create_time`        DATETIME(3)   NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '发起时间',
    `update_time`        DATETIME(3)   NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3) COMMENT '更新时间',
    PRIMARY KEY (`approval_id`),
    KEY `idx_tool_approval_tenant_time` (`tenant_id`, `create_time`),
    KEY `idx_tool_approval_tenant_status` (`tenant_id`, `status`),
    KEY `idx_tool_approval_trace` (`trace_uuid`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_general_ci COMMENT='工具调用审批记录（台账）';

-- 权限：导出审计日志（按钮级，挂在审计日志菜单下）
INSERT INTO `lumina_permission` (`parent_id`, `permission_code`, `permission_name`, `permission_type`, `sort_order`)
SELECT p.`permission_id`, 'system:audit:export', '导出审计日志', 2, 1 FROM `lumina_permission` p WHERE p.`permission_code` = 'system:audit'
ON DUPLICATE KEY UPDATE `permission_name` = VALUES(`permission_name`);

-- 授权：SUPER_ADMIN (role_id=1) 与全部 TENANT_ADMIN（显式授予，不随父菜单自动获得）
INSERT IGNORE INTO `lumina_role_permission` (`role_id`, `permission_id`)
SELECT 1, `permission_id` FROM `lumina_permission` WHERE `permission_code` = 'system:audit:export';

INSERT IGNORE INTO `lumina_role_permission` (`role_id`, `permission_id`)
SELECT r.`role_id`, p.`permission_id`
FROM `lumina_role` r
JOIN `lumina_permission` p ON p.`permission_code` = 'system:audit:export'
WHERE r.`role_code` = 'TENANT_ADMIN' AND r.`deleted` = 0 AND p.`deleted` = 0;
