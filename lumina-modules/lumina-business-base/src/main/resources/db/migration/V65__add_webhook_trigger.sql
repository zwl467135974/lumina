-- V65: 入站 Webhook 触发器（B4）
-- 背景：触发器此前只有 cron 一种方式，只能按时间表触发；外部系统（CI、监控告警、ERP、工单）
--   的事件到达时需要立即触发 Agent。本迁移给 lumina_agent_trigger 增加 WEBHOOK 类型：
--   每个触发器有对外公开的地址标识（webhook_token）与签名密钥（只存密文），并可用模板把
--   入站报文渲染成任务输入。

-- 持久化变更说明书
-- 变更:
--   1. ALTER TABLE lumina_agent_trigger 增加 trigger_type（CRON / WEBHOOK，存量默认 'CRON'）、
--      webhook_token（公开地址标识）、webhook_secret_enc（HMAC 密钥的 AES-GCM 密文）、
--      payload_template（入站报文 → 任务输入的模板）
--   2. ALTER TABLE lumina_agent_trigger MODIFY cron_expr 为可空（Webhook 触发器没有 cron）
--   3. 唯一索引 uk_trigger_webhook_token（webhook_token；CRON 触发器为 NULL，不参与唯一性）
-- 回滚:
--   -- 回滚前需先删除或改回 WEBHOOK 类型的行：DELETE FROM lumina_agent_trigger WHERE trigger_type = 'WEBHOOK';
--   ALTER TABLE `lumina_agent_trigger`
--     DROP INDEX `uk_trigger_webhook_token`,
--     DROP COLUMN `payload_template`,
--     DROP COLUMN `webhook_secret_enc`,
--     DROP COLUMN `webhook_token`,
--     DROP COLUMN `trigger_type`;
--   ALTER TABLE `lumina_agent_trigger` MODIFY `cron_expr` VARCHAR(64) NOT NULL;
-- 影响:
--   * 存量触发器全部按 CRON 处理（行为不变），poller 只扫描 trigger_type = 'CRON'
--   * webhook_secret_enc 用 CryptoUtil（AES-GCM，密钥来自 LUMINA_CRYPTO_KEY）加密，与 LLM Provider
--     的 API Key 同一机制；明文只在创建 / 轮换时返回一次
--   * 公开端点按 webhook_token 全局唯一查询，显式跳过租户插件后以触发器归属租户执行
--   * 无权限 / 菜单种子变更（管理复用 agent:trigger）

ALTER TABLE `lumina_agent_trigger`
    ADD COLUMN `trigger_type` VARCHAR(16) NOT NULL DEFAULT 'CRON'
        COMMENT '触发方式：CRON=定时 / WEBHOOK=入站回调' AFTER `workflow_id`,
    ADD COLUMN `webhook_token` VARCHAR(64) NULL
        COMMENT 'Webhook 公开地址标识（仅 WEBHOOK）' AFTER `trigger_type`,
    ADD COLUMN `webhook_secret_enc` VARCHAR(256) NULL
        COMMENT 'Webhook HMAC 密钥（AES-GCM 密文，仅 WEBHOOK）' AFTER `webhook_token`,
    ADD COLUMN `payload_template` TEXT NULL
        COMMENT '入站报文 → 任务输入的模板（为空则原样附带报文）' AFTER `webhook_secret_enc`,
    MODIFY COLUMN `cron_expr` VARCHAR(64) NULL
        COMMENT 'Spring 6 字段 cron：秒 分 时 日 月 周（CRON 必填，WEBHOOK 为空）',
    ADD UNIQUE INDEX `uk_trigger_webhook_token` (`webhook_token`);
