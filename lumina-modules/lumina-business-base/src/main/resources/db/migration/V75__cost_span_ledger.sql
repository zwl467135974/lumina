-- V75: 成本账本（路线图 Q4：D7 span 级成本归因）
-- 背景：成本从来没有落过库——只有异步任务表（且仅 COMPLETED）在查询时现算。会话里的消耗、内部 LLM 调用、
--   子 Agent 的模型调用都没进过成本与预算；Trace 上没有模型名，步骤里没有"是谁发起的"。
--   账本与推理链步骤同源同链：一次执行里每一次模型调用 / 工具调用一行，写入时按当时的价格计价并留下快照。

-- 持久化变更说明书
-- 变更:
--   1. 新增表 lumina_cost_span（成本账本：一次模型调用 / 工具调用一行，带执行者归因与计价快照）
--   2. ALTER TABLE lumina_model_pricing ADD COLUMN cached_price（缓存命中 token 的单价；为空按输入价计）
--   3. 回填 lumina_cost_span：升级前已有用量的异步任务，每个任务一行（caller_type = TASK_BACKFILL、seq = 0），
--      让升级当月的成本与预算不归零
-- 回滚:
--   DELETE FROM lumina_cost_span WHERE caller_type = 'TASK_BACKFILL';（只想撤回填）
--   DROP TABLE IF EXISTS lumina_cost_span;
--   ALTER TABLE lumina_model_pricing DROP COLUMN cached_price;
-- 影响:
--   - lumina_cost_span 带 tenant_id：租户插件自动接管，ALWAYS_IGNORE 不用加
--   - 存量回填行：用量取任务行上的值（只有最后一次模型调用的用量，低于真实消耗）；升级前的会话消耗此前从未计价，不回填
--   - lumina_model_pricing 是配置小表，加列即时完成
--   - 账本保留期由 lumina.agent.cost.retention-days 控制（默认 180 天），到期由定时任务分批删除

CREATE TABLE IF NOT EXISTS `lumina_cost_span` (
    `id`             BIGINT        NOT NULL AUTO_INCREMENT COMMENT '主键',
    `trace_uuid`     VARCHAR(64)   NOT NULL COMMENT '所属执行的 Trace UUID（回填行是任务 UUID）',
    `seq`            INT           NOT NULL DEFAULT 0 COMMENT '执行内的步骤序号（回填行为 0）',
    `span_type`      VARCHAR(16)   NOT NULL COMMENT 'MODEL 模型调用 / TOOL 工具调用',
    `caller_type`    VARCHAR(16)   NOT NULL COMMENT '发起者类型：MAIN 主 Agent / SUB_AGENT 子 Agent / INTERNAL_LLM 内部调用 / TASK_BACKFILL 回填',
    `caller_name`    VARCHAR(128)  DEFAULT NULL COMMENT '发起者名称（Agent 名；主 Agent 与回填行为空）',
    `tool_name`      VARCHAR(128)  DEFAULT NULL COMMENT '工具名（仅 TOOL）',
    `agent_id`       BIGINT        DEFAULT NULL COMMENT '归属 Agent（内部调用可能没有）',
    `agent_name`     VARCHAR(128)  DEFAULT NULL COMMENT '归属 Agent 名称',
    `conversation_uuid` VARCHAR(64) DEFAULT NULL COMMENT '归属会话',
    `task_uuid`      VARCHAR(64)   DEFAULT NULL COMMENT '归属异步任务',
    `provider`       VARCHAR(50)   DEFAULT NULL COMMENT '模型协议 / 提供者类型（计价键之一）',
    `model_name`     VARCHAR(128)  DEFAULT NULL COMMENT '模型名称（计价键之二）',
    `input_tokens`   INT           NOT NULL DEFAULT 0 COMMENT '输入 token（含缓存命中）',
    `cached_tokens`  INT           NOT NULL DEFAULT 0 COMMENT '其中缓存命中的输入 token',
    `output_tokens`  INT           NOT NULL DEFAULT 0 COMMENT '输出 token',
    `input_chars`    INT           DEFAULT NULL COMMENT '工具入参字符数（截断前）',
    `result_chars`   INT           DEFAULT NULL COMMENT '工具结果字符数（截断前）',
    `est_tokens`     INT           DEFAULT NULL COMMENT '工具结果占用上下文的估算 token（不进成本）',
    `success`        TINYINT       NOT NULL DEFAULT 1 COMMENT '1 成功 / 0 失败',
    `duration_ms`    BIGINT        NOT NULL DEFAULT 0 COMMENT '耗时（毫秒）',
    `input_price`    DECIMAL(10,6) DEFAULT NULL COMMENT '计价快照：输入单价（元 / 千 token）',
    `cached_price`   DECIMAL(10,6) DEFAULT NULL COMMENT '计价快照：缓存命中单价（元 / 千 token）',
    `output_price`   DECIMAL(10,6) DEFAULT NULL COMMENT '计价快照：输出单价（元 / 千 token）',
    `cost`           DECIMAL(16,8) NOT NULL DEFAULT 0 COMMENT '本次费用（元）',
    `pricing_source` VARCHAR(16)   NOT NULL DEFAULT 'NOT_APPLICABLE' COMMENT 'MATCHED 按模型定价 / DEFAULT 兜底价 / FALLBACK 内置价 / NOT_APPLICABLE 工具',
    `cost_date`      DATE          NOT NULL COMMENT '发生日期（按天汇总用，写入时在 Java 侧取）',
    `tenant_id`      BIGINT        NOT NULL DEFAULT 0 COMMENT '租户',
    `user_id`        BIGINT        DEFAULT NULL COMMENT '发起人',
    `create_time`    DATETIME      NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    PRIMARY KEY (`id`),
    UNIQUE KEY `uk_trace_seq` (`trace_uuid`, `seq`),
    KEY `idx_tenant_date` (`tenant_id`, `cost_date`),
    KEY `idx_tenant_agent_date` (`tenant_id`, `agent_id`, `cost_date`),
    KEY `idx_tenant_user_date` (`tenant_id`, `user_id`, `cost_date`),
    KEY `idx_conversation` (`conversation_uuid`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='成本账本：一次模型调用 / 工具调用一行';

-- 缓存命中 token 的单价：各家对缓存命中的输入按折扣计价，策略文档引用的数据里缓存读取占比过半。
-- 为空 = 没配，按输入价计（与此前口径一致）
ALTER TABLE lumina_model_pricing
    ADD COLUMN `cached_price` DECIMAL(10,6) DEFAULT NULL COMMENT '缓存命中 token 单价（元 / 千 token；为空按输入价计）' AFTER `output_price`;

-- 回填：升级前已有用量的异步任务。定价顺序与运行时一致——按（协议 + 模型）精确匹配 → default 兜底行 → 内置价；
-- 单价快照与费用算法也同运行时（缓存命中价未配置时按输入价；每一段四舍五入到 6 位再相加）
INSERT INTO `lumina_cost_span` (`trace_uuid`, `seq`, `span_type`, `caller_type`, `agent_id`, `agent_name`, `conversation_uuid`,
                                `task_uuid`, `provider`, `model_name`, `input_tokens`, `cached_tokens`, `output_tokens`,
                                `success`, `duration_ms`, `input_price`, `cached_price`, `output_price`, `cost`, `pricing_source`,
                                `cost_date`, `tenant_id`, `user_id`, `create_time`)
SELECT t.task_uuid,
       0,
       'MODEL',
       'TASK_BACKFILL',
       t.agent_id,
       a.agent_name,
       t.conversation_uuid,
       t.task_uuid,
       t.provider,
       t.model_name,
       COALESCE(t.prompt_tokens, 0),
       0,
       COALESCE(t.completion_tokens, 0),
       1,
       COALESCE(t.duration_ms, 0),
       COALESCE(p.input_price, d.input_price, 0.002000),
       COALESCE(p.cached_price, p.input_price, d.cached_price, d.input_price, 0.002000),
       COALESCE(p.output_price, d.output_price, 0.006000),
       ROUND(COALESCE(p.input_price, d.input_price, 0.002000) * COALESCE(t.prompt_tokens, 0) / 1000, 6)
           + ROUND(COALESCE(p.output_price, d.output_price, 0.006000) * COALESCE(t.completion_tokens, 0) / 1000, 6),
       CASE WHEN p.id IS NOT NULL
                 AND NOT (COALESCE(t.provider, 'default') = 'default' AND COALESCE(t.model_name, 'default') = 'default')
            THEN 'MATCHED' WHEN d.id IS NOT NULL THEN 'DEFAULT' ELSE 'FALLBACK' END,
       DATE(t.create_time),
       t.tenant_id,
       t.create_by,
       t.create_time
FROM lumina_agent_task t
         LEFT JOIN lumina_agent a ON a.agent_id = t.agent_id
         LEFT JOIN lumina_model_pricing p
                   ON p.provider = COALESCE(t.provider, 'default') AND p.model_name = COALESCE(t.model_name, 'default')
                       AND p.is_active = 1
         LEFT JOIN lumina_model_pricing d ON d.provider = 'default' AND d.model_name = 'default' AND d.is_active = 1
WHERE t.is_deleted = 0
  AND COALESCE(t.total_tokens, 0) > 0;
