-- V69: 会话事件日志（C2 SessionEvent 轨迹 + C5 断点续跑的数据底座）
-- 背景：推理链（lumina_agent_trace）存的是给人看的步骤摘要（输入 / 输出各截 500 字），
--   回答不了"模型每一轮到底看到了什么、工具调用的意图有没有先于执行落盘"。
--   断点续跑需要一份能原样重放模型上下文的事件日志，且工具调用意图必须先于执行落盘（写前日志）。
--   本迁移新建两张 append-only 表，术语与上游 AgentScope Durable 对齐：
--   1. lumina_session_run：一个 Turn 下的每次原生执行（Run）一行——序号、归属、终态；
--      续跑不产生新的 Turn，只在同一个 Turn 下开新的 Run（run_no 递增）
--   2. lumina_session_event：事件行（seq 在 Run 内从 1 起连续）：
--      RUN_STARTED → [MODEL_INPUT → MODEL_CALL_FINISHED → (TOOL_CALL_STARTED → TOOL_CALL_FINISHED|FAILED)+
--      → CHECKPOINT]* → RUN_FINISHED；续跑的 Run 以 RUN_RESUMED 开头

-- 持久化变更说明书
-- 变更:
--   1. CREATE TABLE lumina_session_run（主键 id；uk run_id；uk (turn_id, run_no)；带 tenant_id）
--   2. CREATE TABLE lumina_session_event（主键 id；uk (run_id, seq)；按 Turn / 会话 / 任务 / 租户时间的索引；带 tenant_id）
-- 回滚:
--   DROP TABLE IF EXISTS `lumina_session_event`;
--   DROP TABLE IF EXISTS `lumina_session_run`;
-- 影响:
--   * 两张表都带 tenant_id，由 TenantLineHandler 自动检测；写入发生在执行线程与 ForkJoinPool 公共池上
--     （没有请求线程的租户上下文），Mapper 的写方法标注 @InterceptorIgnore(tenantLine) 并显式带 tenant_id；
--     读取在请求线程上，走租户插件
--   * 事件行只追加、不更新（Run 的终态写在 lumina_session_run 上）；体积取决于执行量，
--     由 lumina.agent.journal.retention-days 定期清理（默认 90 天，按 create_time 索引分批删除）
--   * payload 为 JSON 类型：单条事件超过上限时降级存储并在 Run 上标记 incomplete，不影响执行
--   * 进程崩溃的 Run 没有 RUN_FINISHED：run 行停留在 RUNNING，据此识别可续跑的 Turn

CREATE TABLE IF NOT EXISTS `lumina_session_run` (
    `id`                  BIGINT        NOT NULL AUTO_INCREMENT COMMENT '主键',
    `tenant_id`           BIGINT        NOT NULL DEFAULT 0 COMMENT '租户 ID',
    `turn_id`             VARCHAR(64)   NOT NULL COMMENT 'Turn ID（异步任务 = task_uuid；交互式 = 首个 Run 的 Trace UUID）',
    `run_id`              VARCHAR(64)   NOT NULL COMMENT 'Run ID（= 这次执行的 Trace UUID）',
    `run_no`              INT           NOT NULL COMMENT 'Run 在 Turn 内的序号（首次 1，续跑递增）',
    `agent_id`            BIGINT        NULL COMMENT 'Agent ID',
    `agent_name`          VARCHAR(100)  NULL COMMENT 'Agent 名称',
    `agent_type`          VARCHAR(50)   NULL COMMENT 'Agent 类型',
    `conversation_uuid`   VARCHAR(64)   NULL COMMENT '会话 UUID（非会话入口为空）',
    `task_uuid`           VARCHAR(64)   NULL COMMENT '异步任务 UUID（非任务入口为空）',
    `user_id`             BIGINT        NULL COMMENT '发起人用户 ID',
    `kind`                VARCHAR(16)   NOT NULL DEFAULT 'INITIAL' COMMENT 'INITIAL = 首次执行；RESUME = 断点续跑',
    `resumed_from_run_id` VARCHAR(64)   NULL COMMENT '续跑来源 Run（kind=RESUME 时）',
    `resumed_by`          BIGINT        NULL COMMENT '发起续跑的用户',
    `status`              VARCHAR(20)   NOT NULL DEFAULT 'RUNNING' COMMENT '终态（取 RUN_FINISHED 的状态）；进程崩溃的 Run 停留在 RUNNING',
    `incomplete`          TINYINT       NOT NULL DEFAULT 0 COMMENT '轨迹不完整（有事件没能写进去）：不能用于续跑',
    `create_time`         DATETIME(3)   NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '开始时间',
    `finish_time`         DATETIME(3)   NULL COMMENT '结束时间',
    PRIMARY KEY (`id`),
    UNIQUE KEY `uk_session_run_id` (`run_id`),
    UNIQUE KEY `uk_session_run_turn_no` (`turn_id`, `run_no`),
    KEY `idx_session_run_task` (`task_uuid`),
    KEY `idx_session_run_conversation` (`conversation_uuid`),
    KEY `idx_session_run_tenant_time` (`tenant_id`, `create_time`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_general_ci COMMENT='会话执行 Run（一个 Turn 下的每次原生执行）';

CREATE TABLE IF NOT EXISTS `lumina_session_event` (
    `id`                BIGINT        NOT NULL AUTO_INCREMENT COMMENT '主键',
    `tenant_id`         BIGINT        NOT NULL DEFAULT 0 COMMENT '租户 ID',
    `turn_id`           VARCHAR(64)   NOT NULL COMMENT 'Turn ID',
    `run_id`            VARCHAR(64)   NOT NULL COMMENT 'Run ID',
    `run_no`            INT           NOT NULL DEFAULT 1 COMMENT 'Run 在 Turn 内的序号',
    `seq`               INT           NOT NULL COMMENT 'Run 内的事件序号，从 1 起连续',
    `event_type`        VARCHAR(32)   NOT NULL COMMENT '事件类型',
    `message_id`        VARCHAR(64)   NULL COMMENT '关联的消息 ID',
    `tool_call_id`      VARCHAR(64)   NULL COMMENT '关联的工具调用 ID（工具事件必有）',
    `model_visible`     TINYINT       NOT NULL DEFAULT 0 COMMENT '内容是否进入过模型可见上下文',
    `payload`           JSON          NULL COMMENT '事件载荷（已按上限截断）',
    `agent_id`          BIGINT        NULL COMMENT 'Agent ID',
    `conversation_uuid` VARCHAR(64)   NULL COMMENT '会话 UUID',
    `task_uuid`         VARCHAR(64)   NULL COMMENT '异步任务 UUID',
    `user_id`           BIGINT        NULL COMMENT '发起人用户 ID',
    `create_time`       DATETIME(3)   NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '写入时间',
    PRIMARY KEY (`id`),
    UNIQUE KEY `uk_session_event_run_seq` (`run_id`, `seq`),
    KEY `idx_session_event_turn` (`turn_id`, `run_no`, `seq`),
    KEY `idx_session_event_conversation` (`conversation_uuid`),
    KEY `idx_session_event_task` (`task_uuid`),
    KEY `idx_session_event_tenant_time` (`tenant_id`, `create_time`),
    KEY `idx_session_event_time` (`create_time`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_general_ci COMMENT='会话事件日志（append-only）';
