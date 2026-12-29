-- V76: 工作流实例 / 执行日志表的 output 列改名（租户拦截器解析失败的修复）
-- 背景：TenantLineInnerInterceptor 对每条 SQL 先用 JSqlParser 解析一遍再追加租户条件，而 OUTPUT 是 JSqlParser 的保留字
--   （SQL Server 的 INSERT … OUTPUT 子句）。lumina_workflow_instance 与 lumina_workflow_execution_log 都有名为 output 的列，
--   真实进程里这两张表的 SELECT / INSERT / UPDATE 一律解析失败（"Failed to process, Error SQL"）：
--   工作流执行写不进实例与节点日志，实例列表 / 节点日志接口返回 500。单测全部 mock 了 Mapper，没有一条真实 SQL，所以一直没暴露。
--   实体字段改名 outputData（别名也不能叫 output：MyBatis-Plus 会生成 "output_data AS output"，同样解析不了）；对外接口字段不变。

-- 持久化变更说明书
-- 变更:
--   1. ALTER TABLE lumina_workflow_instance RENAME COLUMN output TO output_data
--   2. ALTER TABLE lumina_workflow_execution_log RENAME COLUMN output TO output_data
-- 回滚:
--   ALTER TABLE lumina_workflow_instance RENAME COLUMN output_data TO output;
--   ALTER TABLE lumina_workflow_execution_log RENAME COLUMN output_data TO output;
--   （回滚后真实进程里这两张表的读写会重新失败——只能连同代码一起回滚）
-- 影响:
--   - 纯改名，列类型（text）/ 可空性与数据原样保留，不锁表copy（MySQL 8 的 RENAME COLUMN 只改元数据）
--   - 用 RENAME COLUMN（MySQL 8.0.3+ / PostgreSQL 都支持），不要写成 MySQL 专有的 CHANGE COLUMN；其余库的差异见《信创环境适配指南》第 4 节
--   - 对外接口字段仍叫 output（WorkflowInstanceVO / WorkflowExecutionLogVO），前端与 MCP 工具无感
--   - 守护：EntitySqlParsableTest 逐个实体把 MyBatis-Plus 生成的列清单交给 JSqlParser 解析，再有保留字列在 CI 就失败

ALTER TABLE lumina_workflow_instance RENAME COLUMN `output` TO `output_data`;
ALTER TABLE lumina_workflow_execution_log RENAME COLUMN `output` TO `output_data`;
