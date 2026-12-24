-- V74: 推理链执行中可见（补 Q3 的已知边界：进行中 / 中途死亡的执行在推理链页不可达）
-- 背景：lumina_agent_trace 的行在执行结束时才写（TraceCollector.finishTrace）。执行进行中（审批等待、长工具循环）
--   推理链页看不到它，挂在详情页下的事件轨迹面板也就打不开；进程中途死亡时这一行永远不会写。
--   改为开始执行即落一行 RUNNING，执行中按步骤刷新进度，收尾时更新为终态；执行线程消失后（进程被杀 / 崩溃）
--   由 AgentTaskStartupReconciler 按实例心跳把残留的 RUNNING 改成 INTERRUPTED（与异步任务同一套对账）。

-- 持久化变更说明书
-- 变更:
--   1. ALTER TABLE lumina_agent_trace ADD COLUMN instance_id（执行实例标识，对账按它判活）
--   2. ALTER TABLE lumina_agent_trace ADD INDEX idx_status_instance (status, instance_id)（对账按状态 + 实例扫描）
--   3. status 列注释补上 INTERRUPTED（列类型与默认值不变）
-- 回滚:
--   ALTER TABLE `lumina_agent_trace` DROP INDEX `idx_status_instance`, DROP COLUMN `instance_id`;
--   UPDATE `lumina_agent_trace` SET `status` = 'FAILED' WHERE `status` IN ('RUNNING', 'INTERRUPTED');  -- 可选：回到"只有终态"的旧语义
-- 影响:
--   * 存量行 instance_id = NULL（旧版本不写实例标识；它们的 status 都已是终态，不参与对账）
--   * 写入量：每次执行从 1 次 INSERT 变为 1 次 INSERT + 按步骤的进度 UPDATE（节流，默认 2 秒一次）+ 1 次收尾 UPDATE；
--     lumina.agent.trace.live-progress=false 可关闭（回到只在结束时落库）
--   * 大表 ADD COLUMN / ADD INDEX 需评估锁表时间（MySQL 8.0 InnoDB 多为在线 DDL）

-- 执行实例标识：进程死亡后对账据此判活（心跳消失的实例，其执行中的推理链改为 INTERRUPTED）
ALTER TABLE `lumina_agent_trace`
    ADD COLUMN `instance_id` VARCHAR(64) DEFAULT NULL COMMENT '执行实例标识（对账用；NULL = 旧版本写入的行）' AFTER `tenant_id`;

-- 对账扫描：WHERE status = 'RUNNING' [AND instance_id = ?]
ALTER TABLE `lumina_agent_trace`
    ADD INDEX `idx_status_instance` (`status`, `instance_id`);

-- 状态取值补上 INTERRUPTED（连接断开 / 被取消 / 进程死亡：结果未知）
ALTER TABLE `lumina_agent_trace`
    MODIFY COLUMN `status` VARCHAR(20) NOT NULL DEFAULT 'RUNNING' COMMENT 'RUNNING/SUCCESS/FAILED/INTERRUPTED';
