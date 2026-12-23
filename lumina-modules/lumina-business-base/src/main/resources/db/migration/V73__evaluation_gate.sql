-- V73: 评测门禁 + 轨迹抽样评分（路线图 Q3：D3）
-- 背景：评测/数据集/打分器已有，缺的是"把评测变成门禁"的闭环——
--   1. lumina_eval_gate：门禁规则（数据集 + Agent + 最低通过率 + 基线 + 允许的回归用例数），管理页可增删改
--   2. lumina_eval_gate_verdict：门禁结论（每次检查一行：PASS / FAIL、通过率、平均分、回归用例数、原因），供 CI 与页面回看
--   3. lumina_eval_trace_score：生产轨迹的抽样评分（LLM 评审打分 + 理由，同一 trace 只评一次），低分样本可转成数据集用例
--   接口权限沿用既有的 evaluation:list / evaluation:create / evaluation:delete / evaluation:run；
--   只新增一个菜单可见性权限 evaluation:gate（挂在「Agent 评估」下，path = gate），授予超级管理员与
--   所有已拥有 evaluation:list 的角色。

-- 持久化变更说明书
-- 变更:
--   1. CREATE TABLE lumina_eval_gate（门禁规则；带 tenant_id；按租户 + 数据集的索引）
--   2. CREATE TABLE lumina_eval_gate_verdict（门禁结论；带 tenant_id；按租户 + 门禁 + 时间的索引）
--   3. CREATE TABLE lumina_eval_trace_score（轨迹评分；(tenant_id, trace_uuid) 唯一：同一条轨迹只评一次）
--   4. 种子: 菜单权限 evaluation:gate（permission_type = 1，挂在 evaluation 下，path = gate），
--      授予超级管理员与已拥有 evaluation:list 的角色
-- 回滚:
--   DELETE rp FROM lumina_role_permission rp JOIN lumina_permission p ON p.permission_id = rp.permission_id
--     WHERE p.permission_code = 'evaluation:gate';
--   DELETE FROM lumina_permission WHERE permission_code = 'evaluation:gate';
--   DROP TABLE IF EXISTS `lumina_eval_trace_score`;
--   DROP TABLE IF EXISTS `lumina_eval_gate_verdict`;
--   DROP TABLE IF EXISTS `lumina_eval_gate`;
-- 影响:
--   * 三张表都带 tenant_id，读写都在请求线程上（走租户插件）
--   * 门禁检查会同步执行一次数据集评估（真实调用模型），耗时随用例数与模型而定；CI 脚本一次只检查一个门禁
--   * 轨迹评分存输入 / 输出摘要（各截 4000 字符）与评分理由，供页面展示与转数据集用
--   * evaluation:gate 只控制侧边栏「评测门禁」菜单是否可见；页面路由与接口仍按 evaluation:list 校验

CREATE TABLE `lumina_eval_gate` (
    `id` BIGINT NOT NULL AUTO_INCREMENT COMMENT '主键',
    `tenant_id` BIGINT NOT NULL DEFAULT 0 COMMENT '租户',
    `name` VARCHAR(100) NOT NULL COMMENT '门禁名称',
    `dataset_id` BIGINT NOT NULL COMMENT '评测数据集',
    `agent_id` BIGINT NOT NULL COMMENT '被测 Agent',
    `scoring_method` VARCHAR(30) NOT NULL DEFAULT 'EXACT_MATCH' COMMENT '打分方式',
    `threshold_value` DECIMAL(4,2) NOT NULL DEFAULT 0.70 COMMENT '单用例通过分数线',
    `min_pass_rate` DECIMAL(5,2) NOT NULL DEFAULT 0.80 COMMENT '门禁要求的最低通过率（0..1）',
    `baseline_run_id` BIGINT NULL COMMENT '对比基线 run（空 = 用数据集当前基线）',
    `max_regressed` INT NOT NULL DEFAULT 0 COMMENT '允许的回归用例数上限',
    `enabled` TINYINT(1) NOT NULL DEFAULT 1 COMMENT '是否启用',
    `description` VARCHAR(500) NULL,
    `create_by` BIGINT NULL,
    `create_time` DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    `update_time` DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    `is_deleted` TINYINT(1) NOT NULL DEFAULT 0,
    PRIMARY KEY (`id`),
    KEY `idx_eval_gate_tenant` (`tenant_id`, `dataset_id`)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT = '评测门禁规则（D3）';

CREATE TABLE `lumina_eval_gate_verdict` (
    `id` BIGINT NOT NULL AUTO_INCREMENT COMMENT '主键',
    `tenant_id` BIGINT NOT NULL DEFAULT 0 COMMENT '租户',
    `gate_id` BIGINT NOT NULL COMMENT '门禁',
    `gate_name` VARCHAR(100) NULL COMMENT '门禁名称（留档）',
    `dataset_id` BIGINT NULL,
    `run_id` BIGINT NULL COMMENT '这次检查产生的评测 run',
    `baseline_run_id` BIGINT NULL COMMENT '对比的基线 run',
    `verdict` VARCHAR(10) NOT NULL COMMENT 'PASS / FAIL',
    `pass_rate` DECIMAL(5,2) NULL,
    `avg_score` DECIMAL(5,4) NULL,
    `total_cases` INT NULL,
    `passed_cases` INT NULL,
    `regressed_cases` INT NOT NULL DEFAULT 0,
    `reasons` TEXT NULL COMMENT '判定原因（每行一条）',
    `trigger_source` VARCHAR(20) NOT NULL DEFAULT 'MANUAL' COMMENT 'MANUAL / CI / API',
    `create_by` BIGINT NULL,
    `create_time` DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (`id`),
    KEY `idx_eval_verdict_tenant` (`tenant_id`, `gate_id`, `create_time`)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT = '评测门禁结论（D3）';

CREATE TABLE `lumina_eval_trace_score` (
    `id` BIGINT NOT NULL AUTO_INCREMENT COMMENT '主键',
    `tenant_id` BIGINT NOT NULL DEFAULT 0 COMMENT '租户',
    `trace_uuid` VARCHAR(64) NOT NULL COMMENT '被评分的执行 Trace',
    `agent_id` BIGINT NULL,
    `agent_name` VARCHAR(100) NULL,
    `input_text` TEXT NULL COMMENT '用户输入摘要（截断）',
    `output_text` TEXT NULL COMMENT 'Agent 输出摘要（截断）',
    `score` DECIMAL(5,4) NULL COMMENT '0..1',
    `passed` TINYINT(1) NULL COMMENT '是否达到及格线',
    `reason` TEXT NULL COMMENT '评审理由',
    `judge_model` VARCHAR(100) NULL COMMENT '评审模型',
    `create_by` BIGINT NULL,
    `create_time` DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (`id`),
    UNIQUE KEY `uk_eval_trace_score` (`tenant_id`, `trace_uuid`),
    KEY `idx_eval_trace_score_passed` (`tenant_id`, `passed`, `create_time`)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT = '轨迹抽样评分（D3）';

INSERT INTO `lumina_permission` (`parent_id`, `permission_code`, `permission_name`, `permission_type`, `path`, `icon`, `sort_order`)
SELECT p.`permission_id`, 'evaluation:gate', '评测门禁', 1, 'gate', 'CircleCheck', 2
FROM `lumina_permission` p WHERE p.`permission_code` = 'evaluation'
ON DUPLICATE KEY UPDATE `permission_name` = VALUES(`permission_name`), `path` = VALUES(`path`), `icon` = VALUES(`icon`);

INSERT IGNORE INTO `lumina_role_permission` (`role_id`, `permission_id`)
SELECT 1, `permission_id` FROM `lumina_permission` WHERE `permission_code` = 'evaluation:gate';

INSERT IGNORE INTO `lumina_role_permission` (`role_id`, `permission_id`)
SELECT rp.`role_id`, g.`permission_id`
FROM `lumina_role_permission` rp
JOIN `lumina_permission` e ON e.`permission_id` = rp.`permission_id` AND e.`permission_code` = 'evaluation:list'
JOIN `lumina_permission` g ON g.`permission_code` = 'evaluation:gate'
WHERE g.`deleted` = 0;
