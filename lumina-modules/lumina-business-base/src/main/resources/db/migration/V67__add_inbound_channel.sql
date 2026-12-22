-- V67: 入站通道（B5）——钉钉 / 企业微信 / 飞书作为对话入口
-- 背景：此前三大办公套件只能作为通知出口（WebhookSender），Agent 进不了员工日常对话的地方。本迁移给每个租户
-- 提供"入站通道"：一条通道 = 一个 IM 应用 / 机器人 + 一个负责应答的 Agent。平台把用户消息回调到
-- POST /api/v1/public/channels/{type}/{token}，Lumina 校验来源、识别发送者、转给 Agent 执行，再把回答主动发回去。
-- 身份模型：IM 用户默认是匿名的（可按通道放开匿名对话，强制 PLAN 会话模式）；在管理台生成一次性绑定码，
-- 在 IM 里发给机器人后，该 IM 用户的后续消息以所绑定的 Lumina 账号身份执行（权限、会话归属、审计都归到人）。

-- 持久化变更说明书
-- 变更:
--   1. 新建 lumina_inbound_channel：通道（类型、Agent、回调标识 callback_token、平台凭据密文 secrets_enc、
--      匿名策略、会话模式、会话超时、启停）；唯一索引 uk_inbound_channel_token
--   2. 新建 lumina_channel_identity：IM 用户 ↔ Lumina 账号绑定；(channel_id, platform_user_id) 唯一；
--      解绑为物理删除，不做逻辑删除（唯一键下重新绑定靠 upsert）
--   3. 新建 lumina_channel_conversation：IM 会话 ↔ Lumina 会话映射；(channel_id, platform_chat_id, platform_user_id) 唯一，
--      私聊与群聊都按（会话, 发送者）各自一轮对话（Lumina 会话有属主，群内不同成员不能共用）
--   4. 权限种子：agent:channel（菜单"通道"，挂在 Agent 管理下）；授给 SUPER_ADMIN (role_id=1) 与全部 TENANT_ADMIN
-- 回滚:
--   DELETE rp FROM lumina_role_permission rp JOIN lumina_permission p ON p.permission_id = rp.permission_id
--     WHERE p.permission_code = 'agent:channel';
--   DELETE FROM lumina_permission WHERE permission_code = 'agent:channel';
--   DROP TABLE IF EXISTS `lumina_channel_conversation`;
--   DROP TABLE IF EXISTS `lumina_channel_identity`;
--   DROP TABLE IF EXISTS `lumina_inbound_channel`;
-- 影响:
--   * 三张表都带 tenant_id：管理端查询由 TenantLineHandler 自动过滤（无需加入 ALWAYS_IGNORE）；公开回调按
--     callback_token 全局查询时显式 @InterceptorIgnore(tenantLine) 跳过，并以通道归属租户建立执行上下文
--   * secrets_enc 是平台凭据 JSON 的 AES-GCM 密文（CryptoUtil，密钥 LUMINA_CRYPTO_KEY），任何接口不下发明文
--   * 通道管理是租户级功能，所以同时授给 TENANT_ADMIN（新建租户由 createDefaultRolesForTenant 自动授全量）
--   * 绑定码只存 Redis（10 分钟、一次性），不落库

CREATE TABLE IF NOT EXISTS `lumina_inbound_channel` (
    `id`                        BIGINT NOT NULL AUTO_INCREMENT COMMENT '主键',
    `tenant_id`                 BIGINT NOT NULL DEFAULT 0 COMMENT '租户 ID（公开回调时显式解析）',
    `name`                      VARCHAR(100) NOT NULL DEFAULT '' COMMENT '通道名称',
    `channel_type`              VARCHAR(16) NOT NULL COMMENT '平台：DINGTALK / WECOM / FEISHU',
    `agent_id`                  BIGINT NOT NULL COMMENT '负责应答的 Agent ID',
    `callback_token`            VARCHAR(64) NOT NULL COMMENT '回调地址标识（URL 路径中的随机 token）',
    `secrets_enc`               TEXT NULL COMMENT '平台凭据（JSON 明文的 AES-GCM 密文）',
    `allow_unbound`             TINYINT NOT NULL DEFAULT 0 COMMENT '未绑定账号的 IM 用户是否可匿名对话',
    `session_mode`              VARCHAR(16) NOT NULL DEFAULT 'PLAN' COMMENT '已绑定用户的会话模式：PLAN / BUILD / YOLO（未绑定一律 PLAN）',
    `session_timeout_minutes`   INT NOT NULL DEFAULT 30 COMMENT '多久没有新消息就新开一轮对话',
    `welcome_message`           VARCHAR(500) NOT NULL DEFAULT '' COMMENT '绑定成功 / 首次对话时的欢迎语',
    `enabled`                   TINYINT NOT NULL DEFAULT 1 COMMENT '是否启用（0-停用，1-启用）',
    `remark`                    VARCHAR(500) NOT NULL DEFAULT '' COMMENT '备注',
    `created_by`                BIGINT NULL COMMENT '创建人用户 ID',
    `create_time`               DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    `update_time`               DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
    `deleted`                   TINYINT NOT NULL DEFAULT 0 COMMENT '逻辑删除（0-未删除，1-已删除）',
    PRIMARY KEY (`id`),
    UNIQUE KEY `uk_inbound_channel_token` (`callback_token`),
    KEY `idx_inbound_channel_tenant` (`tenant_id`),
    KEY `idx_inbound_channel_agent` (`agent_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_general_ci COMMENT='入站通道（IM 对话入口）';

CREATE TABLE IF NOT EXISTS `lumina_channel_identity` (
    `id`                  BIGINT NOT NULL AUTO_INCREMENT COMMENT '主键',
    `tenant_id`           BIGINT NOT NULL DEFAULT 0 COMMENT '租户 ID',
    `channel_id`          BIGINT NOT NULL COMMENT '通道 ID',
    `platform_user_id`    VARCHAR(128) NOT NULL COMMENT '平台侧用户标识（钉钉 senderStaffId / 企微 userid / 飞书 open_id）',
    `platform_user_name`  VARCHAR(100) NOT NULL DEFAULT '' COMMENT '平台侧昵称（仅展示）',
    `user_id`             BIGINT NOT NULL COMMENT '绑定的 Lumina 用户 ID',
    `bound_at`            DATETIME NOT NULL COMMENT '绑定时间',
    `last_seen_at`        DATETIME NULL COMMENT '最近一次以该身份发消息的时间',
    `create_time`         DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    `update_time`         DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
    PRIMARY KEY (`id`),
    UNIQUE KEY `uk_channel_identity` (`channel_id`, `platform_user_id`),
    KEY `idx_channel_identity_user` (`user_id`),
    KEY `idx_channel_identity_tenant` (`tenant_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_general_ci COMMENT='IM 用户与 Lumina 账号的绑定';

CREATE TABLE IF NOT EXISTS `lumina_channel_conversation` (
    `id`                  BIGINT NOT NULL AUTO_INCREMENT COMMENT '主键',
    `tenant_id`           BIGINT NOT NULL DEFAULT 0 COMMENT '租户 ID',
    `channel_id`          BIGINT NOT NULL COMMENT '通道 ID',
    `platform_chat_id`    VARCHAR(128) NOT NULL COMMENT '平台侧会话标识（单聊 / 群聊 ID）',
    `platform_user_id`    VARCHAR(128) NOT NULL COMMENT '发送者标识；私聊与群聊都按（会话, 发送者）各自一轮对话',
    `conversation_uuid`   VARCHAR(64) NOT NULL COMMENT 'Lumina 会话 UUID',
    `message_count`       INT NOT NULL DEFAULT 0 COMMENT '本轮对话已处理的消息数',
    `last_active_at`      DATETIME NOT NULL COMMENT '最近一条消息的时间（超时后新开一轮）',
    `create_time`         DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    `update_time`         DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
    PRIMARY KEY (`id`),
    UNIQUE KEY `uk_channel_conversation` (`channel_id`, `platform_chat_id`, `platform_user_id`),
    KEY `idx_channel_conversation_uuid` (`conversation_uuid`),
    KEY `idx_channel_conversation_tenant` (`tenant_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_general_ci COMMENT='IM 会话与 Lumina 会话的映射';

-- 菜单：通道（挂在 Agent 管理下，参考 V41 agent:trigger 模式）
INSERT INTO `lumina_permission` (`parent_id`, `permission_code`, `permission_name`, `permission_type`, `path`, `sort_order`)
SELECT p.`permission_id`, 'agent:channel', '通道', 1, 'channels', 9 FROM `lumina_permission` p WHERE p.`permission_code` = 'agent'
ON DUPLICATE KEY UPDATE `permission_name` = VALUES(`permission_name`);

-- 授权：SUPER_ADMIN (role_id=1) 与全部 TENANT_ADMIN（通道是租户级功能）
INSERT IGNORE INTO `lumina_role_permission` (`role_id`, `permission_id`)
SELECT 1, `permission_id` FROM `lumina_permission` WHERE `permission_code` = 'agent:channel';

INSERT IGNORE INTO `lumina_role_permission` (`role_id`, `permission_id`)
SELECT r.`role_id`, p.`permission_id`
FROM `lumina_role` r
JOIN `lumina_permission` p ON p.`permission_code` = 'agent:channel'
WHERE r.`role_code` = 'TENANT_ADMIN' AND r.`deleted` = 0 AND p.`deleted` = 0;
