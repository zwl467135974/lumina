-- V63: Agent 公开分享（公开对话页 + iframe embed 的访问令牌）
-- 背景：Agent 目前只能在管理台内使用（登录 → 详情页聊天）。公开分享让租户把 Agent 以带 token 的
-- 公开对话页 / iframe 嵌入页交付给不登录管理台的人（官网客服、内嵌助手等）。
-- 安全模型：token 为 32 字节 SecureRandom 的 base64url（43 字符）；公开端点只按 token 查询并显式
-- 解析租户（@InterceptorIgnore(tenantLine) + 显式 tenant_id 校验），执行时强制 PLAN 会话模式
-- （非只读工具构造性阻断）且只向匿名访客下发最终回答/错误，不下发推理过程与工具结果。

-- 持久化变更说明书
-- 变更: 新建表 lumina_agent_share（分享令牌、所属 Agent/租户、名称、欢迎语、启停、过期时间、创建人、逻辑删除）；
--       唯一索引 uk_agent_share_token 保证 token 全局唯一，普通索引按 agent/tenant 查询
-- 回滚: DROP TABLE IF EXISTS `lumina_agent_share`;
-- 影响: 新表包含 tenant_id 列，TenantLineHandler 自动检测并对管理端查询加租户过滤（无需加入 ALWAYS_IGNORE）；
--       公开端点按 token 查询时用 @InterceptorIgnore(tenantLine = "true") 显式跳过并校验 tenant_id。
--       无种子数据、无权限新增（分享管理复用 agent:update 权限）

CREATE TABLE IF NOT EXISTS `lumina_agent_share` (
    `id`              BIGINT NOT NULL AUTO_INCREMENT COMMENT '主键',
    `share_token`     VARCHAR(64) NOT NULL COMMENT '公开访问令牌（URL 路径中的随机 token）',
    `agent_id`        BIGINT NOT NULL COMMENT '被分享的 Agent ID',
    `tenant_id`       BIGINT NOT NULL DEFAULT 0 COMMENT '租户 ID（冗余，公开访问时显式解析）',
    `name`            VARCHAR(100) NOT NULL DEFAULT '' COMMENT '分享名称',
    `welcome_message` VARCHAR(500) NOT NULL DEFAULT '' COMMENT '公开页欢迎语',
    `enabled`         TINYINT NOT NULL DEFAULT 1 COMMENT '是否启用（0-停用，1-启用）',
    `expires_at`      DATETIME NULL COMMENT '过期时间（NULL 表示永不过期）',
    `created_by`      BIGINT NULL COMMENT '创建人用户 ID',
    `create_time`     DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    `update_time`     DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
    `deleted`         TINYINT NOT NULL DEFAULT 0 COMMENT '逻辑删除（0-未删除，1-已删除）',
    PRIMARY KEY (`id`),
    UNIQUE KEY `uk_agent_share_token` (`share_token`),
    KEY `idx_agent_share_agent` (`agent_id`),
    KEY `idx_agent_share_tenant` (`tenant_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_general_ci COMMENT='Agent 公开分享';
