-- V72: 输出侧策略效果（路线图 Q3：D6）
-- 背景：对标 AWS AgentCore Policy 的四种效果——redactInput（脱敏输入）、redactOutput（脱敏输出）、
--   suppressOutput（扣留整段响应待复核）、interruptOutput（中断进行中的输出）。策略规则落库、确定性执行；
--   自然语言书写的策略经 LLM 编译成规则草稿后再保存，运行时只跑确定性检查。
--   1. lumina_policy_rule：策略规则（效果 + 匹配方式 KEYWORD / REGEX / PII + 匹配内容 + 替换文本 + 可选 Agent 范围）
--   2. lumina_policy_withheld：被扣留的响应（待复核：PENDING → APPROVED / REJECTED），复核通过后属主可按复核单号取回原文
--   3. 种子权限：菜单 system:policy（挂在「系统管理」下，path = policy）+ 按钮 system:policy:manage / system:policy:review

-- 持久化变更说明书
-- 变更:
--   1. CREATE TABLE lumina_policy_rule（策略规则；带 tenant_id；按租户 + 效果 + 启用的索引）
--   2. CREATE TABLE lumina_policy_withheld（扣留复核台账；review_id 唯一；按租户 + 状态 + 时间、租户 + 属主的索引）
--   3. 种子: 菜单权限 system:policy（permission_type = 1）+ 两个按钮权限（permission_type = 2），授予 SUPER_ADMIN 与 TENANT_ADMIN
-- 回滚:
--   DELETE rp FROM lumina_role_permission rp JOIN lumina_permission p ON p.permission_id = rp.permission_id
--     WHERE p.permission_code IN ('system:policy', 'system:policy:manage', 'system:policy:review');
--   DELETE FROM lumina_permission WHERE permission_code IN ('system:policy:manage', 'system:policy:review', 'system:policy');
--   DROP TABLE IF EXISTS `lumina_policy_withheld`;
--   DROP TABLE IF EXISTS `lumina_policy_rule`;
-- 影响:
--   * 两张表都带 tenant_id：请求线程上的读写走租户插件；策略求值发生在执行线程上（异步任务线程有登录上下文，
--     分享 / 匿名入口按平台租户 0），运行时读取规则与写入扣留台账的 Mapper 方法标注 @InterceptorIgnore 并显式带 tenant_id
--   * lumina_policy_withheld.content 存被扣留的原文（复核要用）：用策略权限 system:policy:review 保护；
--     属主按复核单号取回时只在 APPROVED 后返回原文
--   * 新权限在用户的权限缓存（最长 30 分钟）到期或重新登录后生效；新菜单路径 policy 需要前端 system 路由下有同名页面

CREATE TABLE `lumina_policy_rule` (
    `id` BIGINT NOT NULL AUTO_INCREMENT COMMENT '主键',
    `tenant_id` BIGINT NOT NULL DEFAULT 0 COMMENT '租户',
    `name` VARCHAR(100) NOT NULL COMMENT '规则名称',
    `description` VARCHAR(500) NULL COMMENT '说明',
    `effect` VARCHAR(20) NOT NULL COMMENT 'REDACT_INPUT / REDACT_OUTPUT / SUPPRESS_OUTPUT / INTERRUPT_OUTPUT',
    `pattern_type` VARCHAR(10) NOT NULL COMMENT 'KEYWORD / REGEX / PII',
    `pattern` VARCHAR(1000) NOT NULL COMMENT '匹配内容：关键字 / 正则 / PII 实体码',
    `replacement` VARCHAR(100) NULL COMMENT '脱敏替换文本（空则 ******）',
    `agent_id` BIGINT NULL COMMENT '只作用于这个 Agent（空 = 全部）',
    `source_text` VARCHAR(1000) NULL COMMENT '自然语言编译来源（手工建的为空）',
    `enabled` TINYINT(1) NOT NULL DEFAULT 1 COMMENT '是否启用',
    `sort_order` INT NOT NULL DEFAULT 0 COMMENT '顺序（小的先评估）',
    `create_by` BIGINT NULL COMMENT '创建人',
    `create_time` DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    `update_time` DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    `deleted` TINYINT(1) NOT NULL DEFAULT 0,
    PRIMARY KEY (`id`),
    KEY `idx_policy_rule_tenant` (`tenant_id`, `effect`, `enabled`)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT = '策略规则（D6 输出侧策略效果）';

CREATE TABLE `lumina_policy_withheld` (
    `id` BIGINT NOT NULL AUTO_INCREMENT COMMENT '主键',
    `tenant_id` BIGINT NOT NULL DEFAULT 0 COMMENT '租户',
    `review_id` VARCHAR(36) NOT NULL COMMENT '复核单号（占位文本里给调用方的那个）',
    `agent_id` BIGINT NULL COMMENT 'Agent',
    `conversation_uuid` VARCHAR(64) NULL COMMENT '会话',
    `user_id` BIGINT NULL COMMENT '发起人',
    `trace_uuid` VARCHAR(64) NULL COMMENT '执行 Trace',
    `rule_id` BIGINT NULL COMMENT '命中的规则 ID',
    `rule_name` VARCHAR(100) NULL COMMENT '命中的规则名',
    `reason` VARCHAR(500) NULL COMMENT '扣留原因',
    `content` MEDIUMTEXT NULL COMMENT '被扣留的完整响应原文',
    `status` VARCHAR(20) NOT NULL DEFAULT 'PENDING' COMMENT 'PENDING / APPROVED / REJECTED',
    `reviewer_id` BIGINT NULL COMMENT '复核人',
    `review_comment` VARCHAR(500) NULL COMMENT '复核意见',
    `decided_at` DATETIME NULL COMMENT '复核时间',
    `create_time` DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    `update_time` DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    PRIMARY KEY (`id`),
    UNIQUE KEY `uk_policy_withheld_review` (`review_id`),
    KEY `idx_policy_withheld_status` (`tenant_id`, `status`, `create_time`),
    KEY `idx_policy_withheld_user` (`tenant_id`, `user_id`, `create_time`)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT = '策略扣留复核台账（D6 suppressOutput）';

INSERT INTO `lumina_permission` (`parent_id`, `permission_code`, `permission_name`, `permission_type`, `path`, `icon`, `sort_order`)
SELECT p.`permission_id`, 'system:policy', '策略护栏', 1, 'policy', 'Lock', 60
FROM `lumina_permission` p WHERE p.`permission_code` = 'system'
ON DUPLICATE KEY UPDATE `permission_name` = VALUES(`permission_name`), `path` = VALUES(`path`), `icon` = VALUES(`icon`);

INSERT INTO `lumina_permission` (`parent_id`, `permission_code`, `permission_name`, `permission_type`, `sort_order`)
SELECT p.`permission_id`, 'system:policy:manage', '管理策略规则', 2, 1
FROM `lumina_permission` p WHERE p.`permission_code` = 'system:policy'
ON DUPLICATE KEY UPDATE `permission_name` = VALUES(`permission_name`);

INSERT INTO `lumina_permission` (`parent_id`, `permission_code`, `permission_name`, `permission_type`, `sort_order`)
SELECT p.`permission_id`, 'system:policy:review', '复核被扣留的响应', 2, 2
FROM `lumina_permission` p WHERE p.`permission_code` = 'system:policy'
ON DUPLICATE KEY UPDATE `permission_name` = VALUES(`permission_name`);

INSERT IGNORE INTO `lumina_role_permission` (`role_id`, `permission_id`)
SELECT 1, `permission_id` FROM `lumina_permission`
WHERE `permission_code` IN ('system:policy', 'system:policy:manage', 'system:policy:review');

INSERT IGNORE INTO `lumina_role_permission` (`role_id`, `permission_id`)
SELECT r.`role_id`, p.`permission_id`
FROM `lumina_role` r JOIN `lumina_permission` p
  ON p.`permission_code` IN ('system:policy', 'system:policy:manage', 'system:policy:review')
WHERE r.`role_code` = 'TENANT_ADMIN' AND r.`deleted` = 0 AND p.`deleted` = 0;
