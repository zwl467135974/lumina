-- V71: 修正 V70 的 resume_from_run_id 长度（C5 断点续跑）
-- 背景：V70 把 lumina_agent_task.resume_from_run_id 定成 VARCHAR(32)，而 Run ID = Trace UUID 是 36 个字符（8-4-4-4-12），
--   受理续跑写这个列时 MySQL 报 Data too long（真实进程冒烟抓到）。改成与其余 run_id 列一致的 VARCHAR(64)。

-- 持久化变更说明书
-- 变更: ALTER TABLE lumina_agent_task MODIFY COLUMN resume_from_run_id VARCHAR(64) NULL
-- 回滚: ALTER TABLE lumina_agent_task MODIFY COLUMN resume_from_run_id VARCHAR(32) NULL
--       （仅当这一列里没有超过 32 字符的值：它是续跑受理与执行线程之间的短命指令，任务跑完即清空）
-- 影响: 只放宽长度，不改语义；存量行不受影响

ALTER TABLE `lumina_agent_task`
    MODIFY COLUMN `resume_from_run_id` VARCHAR(64) NULL
        COMMENT '续跑：从哪次 Run 续（被中断 Run 的 run_id = Trace UUID，36 位）；执行线程取走后清空';
