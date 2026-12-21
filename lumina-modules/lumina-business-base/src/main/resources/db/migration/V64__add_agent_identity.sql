-- V64: Agent 身份与注册表（D5）
-- 背景：Agent 目前借用创建人/用户的身份或长期 sk- API Token 对外调用，缺少"数字员工"式的独立身份：
--   没有负责人、用途、权限范围与生命周期，审计也无法归因到具体 Agent。
-- 本迁移补齐：
--   1. lumina_agent 增加注册表字段（负责人、用途、权限范围、生命周期状态/原因、注册时间）
--   2. lumina_audit_log 增加 agent_id，审计可按 Agent 归因查询
--   3. 新建 lumina_agent_credential：Agent 绑定的短期可撤销凭据（sk-agent-...，DB 仅存 SHA-256，
--      每次校验回源 DB 并校验 Agent 状态/生命周期，撤销与暂停立即生效）

-- 持久化变更说明书
-- 变更:
--   1. ALTER TABLE lumina_agent 增加 owner_user_id / purpose / permission_scope / lifecycle_status /
--      lifecycle_reason / registered_at；存量记录 lifecycle_status 默认 'ACTIVE'，registered_at 回填为 create_time
--   2. ALTER TABLE lumina_audit_log 增加 agent_id 列与索引 idx_audit_agent
--   3. CREATE TABLE lumina_agent_credential（含 tenant_id，唯一索引 credential_id / token_hash）
-- 回滚:
--   DROP TABLE IF EXISTS `lumina_agent_credential`;
--   ALTER TABLE `lumina_audit_log` DROP INDEX `idx_audit_agent`, DROP COLUMN `agent_id`;
--   ALTER TABLE `lumina_agent` DROP COLUMN `registered_at`, DROP COLUMN `lifecycle_reason`,
--     DROP COLUMN `lifecycle_status`, DROP COLUMN `permission_scope`, DROP COLUMN `purpose`,
--     DROP COLUMN `owner_user_id`;
-- 影响:
--   * 存量 Agent 全部按 ACTIVE 处理（行为不变）；registered_at 回填为 create_time（存量身份视为创建时注册）
--   * lumina_audit_log 在 TenantLineHandler.ALWAYS_IGNORE 中，无租户插件自动过滤，查询仍按 tenant_id 手动过滤，
--     新增 agent_id 过滤为可选条件
--   * lumina_agent_credential 含 tenant_id，TenantLineHandler 自动检测；校验路径（ApiTokenServiceImpl）
--     使用 @InterceptorIgnore(tenantLine = "true") 显式跳过并按 token_hash 全局唯一查询
--   * 无权限/菜单种子变更（身份管理复用 agent:list / agent:update）

ALTER TABLE `lumina_agent`
    ADD COLUMN `owner_user_id`     BIGINT       NULL COMMENT '负责人用户 ID（数字员工的人类负责人）' AFTER `max_concurrent`,
    ADD COLUMN `purpose`           VARCHAR(500) NULL COMMENT '用途说明' AFTER `owner_user_id`,
    ADD COLUMN `permission_scope`  VARCHAR(500) NULL COMMENT '权限范围：允许使用的工具名白名单（逗号分隔，NULL=不额外限制）' AFTER `purpose`,
    ADD COLUMN `lifecycle_status`  VARCHAR(16)  NOT NULL DEFAULT 'ACTIVE' COMMENT '生命周期状态：DRAFT/ACTIVE/SUSPENDED/RETIRED' AFTER `permission_scope`,
    ADD COLUMN `lifecycle_reason`  VARCHAR(500) NULL COMMENT '最近一次生命周期变更原因' AFTER `lifecycle_status`,
    ADD COLUMN `registered_at`     DATETIME     NULL COMMENT '身份注册（首次激活）时间' AFTER `lifecycle_reason`;

UPDATE `lumina_agent` SET `registered_at` = `create_time` WHERE `registered_at` IS NULL;

ALTER TABLE `lumina_audit_log`
    ADD COLUMN `agent_id` BIGINT NULL COMMENT '发起调用的 Agent ID（Agent 凭据调用或 Agent 执行链路归因）' AFTER `user_id`,
    ADD INDEX `idx_audit_agent` (`agent_id`);

CREATE TABLE IF NOT EXISTS `lumina_agent_credential` (
    `id`            BIGINT       NOT NULL AUTO_INCREMENT COMMENT '主键',
    `credential_id` VARCHAR(64)  NOT NULL COMMENT '凭据对外 ID（UUID）',
    `agent_id`      BIGINT       NOT NULL COMMENT '所属 Agent ID',
    `tenant_id`     BIGINT       NOT NULL DEFAULT 0 COMMENT '租户 ID',
    `name`          VARCHAR(100) NOT NULL DEFAULT '' COMMENT '凭据名称',
    `token_hash`    VARCHAR(64)  NOT NULL COMMENT 'SHA-256(明文)，查询用',
    `token_prefix`  VARCHAR(24)  NOT NULL DEFAULT '' COMMENT '明文前缀（仅展示用）',
    `scopes`        VARCHAR(256) NOT NULL DEFAULT 'agent:execute' COMMENT '权限范围（逗号分隔，当前仅支持 agent:execute）',
    `expires_at`    DATETIME     NOT NULL COMMENT '过期时间（短期凭据，最长 24 小时）',
    `revoked`       TINYINT      NOT NULL DEFAULT 0 COMMENT '是否已撤销（0-否，1-是）',
    `revoked_at`    DATETIME     NULL COMMENT '撤销时间',
    `revoked_by`    BIGINT       NULL COMMENT '撤销人用户 ID',
    `last_used_at`  DATETIME     NULL COMMENT '最后使用时间',
    `issued_by`     BIGINT       NULL COMMENT '签发人用户 ID',
    `create_time`   DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    `update_time`   DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
    `deleted`       TINYINT      NOT NULL DEFAULT 0 COMMENT '逻辑删除（0-未删除，1-已删除）',
    PRIMARY KEY (`id`),
    UNIQUE KEY `uk_agent_credential_id` (`credential_id`),
    UNIQUE KEY `uk_agent_credential_hash` (`token_hash`),
    KEY `idx_agent_credential_agent` (`agent_id`),
    KEY `idx_agent_credential_tenant` (`tenant_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_general_ci COMMENT='Agent 短期凭据（D5 身份）';
