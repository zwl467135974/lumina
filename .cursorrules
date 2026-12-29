<!-- AI Rules Sync: This file mirrors .cursorrules content. Keep .cursorrules / CLAUDE.md / AGENTS.md / .github/copilot-instructions.md in sync.
# Lumina 项目开发规则

本文件定义了 Lumina 框架项目的开发规范和 AI 助手应遵循的规则。

## 项目技能包 (Skills)

本项目包含多个开发技能包，位于 `.agents/skills/` 目录下。AI 助手应根据上下文自动识别并使用相关技能包：

### 1. lumina_code_style
- **用途**: 代码风格和命名规范
- **路径**: `.agents/skills/lumina_code_style/SKILL.md`
- **触发条件**: 编写 Java 代码、创建新类、代码审查时

### 2. lumina_architecture
- **用途**: 简化分层架构规范
- **路径**: `.agents/skills/lumina_architecture/SKILL.md`
- **触发条件**: 设计模块结构、创建新模块、组织代码层次时

### 3. lumina_mybatis_plus
- **用途**: MyBatis-Plus 使用规范
- **路径**: `.agents/skills/lumina_mybatis_plus/SKILL.md`
- **触发条件**: 编写数据库访问代码、创建 Mapper、编写 SQL 时

### 4. lumina_api_design
- **用途**: API 接口设计规范
- **路径**: `.agents/skills/lumina_api_design/SKILL.md`
- **触发条件**: 设计 REST API、创建 Controller、定义 DTO 时

### 5. lumina_domain_model
- **用途**: 领域模型实践规范
- **路径**: `.agents/skills/lumina_domain_model/SKILL.md`
- **触发条件**: 设计领域实体、创建业务逻辑、实现领域方法时

### 6. lumina_json_serialization
- **用途**: JSON 序列化规范
- **路径**: `.agents/skills/lumina_json_serialization/SKILL.md`
- **触发条件**: 处理 JSON 序列化、创建 DTO、配置 Jackson 时

### 7. lumina_git_commit
- **用途**: Git Commit 信息生成规范
- **路径**: `.agents/skills/lumina_git_commit/SKILL.md`
- **触发条件**: 生成 Git 暂存区变更的提交信息时

### 8. lumina_testing
- **用途**: 测试规范（单元/集成）
- **路径**: `.agents/skills/lumina_testing/SKILL.md`
- **触发条件**: 编写测试、创建测试类、验证业务逻辑时

### 9. lumina_observability
- **用途**: 可观测性规范（日志/审计/指标）
- **路径**: `.agents/skills/lumina_observability/SKILL.md`
- **触发条件**: 添加日志、审计标注、指标埋点时

### 10. lumina_conversation
- **用途**: 会话与记忆管理规范
- **路径**: `.agents/skills/lumina_conversation/SKILL.md`
- **触发条件**: 处理多轮对话、记忆管理、流式输出时

### 11. lumina_frontend_design
- **用途**: 前端 UI 设计规范与设计系统（自进化）
- **路径**: `.agents/skills/lumina_frontend_design/SKILL.md`
- **触发条件**: 创建/修改 Vue 组件、CSS/SCSS、布局、主题、动画时
- **自进化**: 每次使用后更新 `lumina-frontend/DESIGN.md` 和 `.agents/ui-learnings.md`

### 12. lumina_redis
- **用途**: Redis 操作规范
- **路径**: `.agents/skills/lumina_redis/SKILL.md`
- **触发条件**: 任何涉及 Redis 读写的后端代码（禁止直接用 RedisTemplate/RedissonClient，必须走 RedisCacheManager）

### 13. lumina_flyway
- **用途**: Flyway 迁移规范
- **路径**: `.agents/skills/lumina_flyway/SKILL.md`
- **触发条件**: 创建数据库迁移文件、INSERT 种子数据、ALTER TABLE 时

## 技能包使用说明

1. **自动识别**: AI 助手应根据用户请求和代码上下文自动识别需要使用的技能包
2. **按需加载**: 优先加载技能包的元数据，需要时再加载完整内容
3. **引用规范**: 使用 `@.agents/skills/lumina_xxx/SKILL.md` 或 `.agents/skills/lumina_xxx/SKILL.md` 来引用特定技能包

## 项目结构规范

- **基础包名**: `io.lumina`
- **模块包名**: `io.lumina.{domain}`
- **模块划分**: 
  - `lumina-common`: 公共工具类
  - `lumina-framework`: 框架配置
  - `lumina-agent-core`: Agent 核心（执行引擎、Flowable 工作流引擎、配置加载、工具管理、Resilience4j 熔断器）
  - `lumina-gateway`: 网关模块
  - `lumina-business-base`: 业务基础模块
  - `lumina-business-agent`: Agent 业务模块
  - `lumina-frontend`: 前端模块

## 代码规范要点

1. **命名规范**: 遵循 Lumina 代码风格规范（见 `lumina_code_style` skill）
2. **架构规范**: 遵循简化分层架构（见 `lumina_architecture` skill）
3. **API 设计**: 遵循 RESTful 规范（见 `lumina_api_design` skill）
4. **数据库操作**: 使用 MyBatis-Plus（见 `lumina_mybatis_plus` skill）
5. **JSON 处理**: 使用 Jackson（见 `lumina_json_serialization` skill）
6. **领域建模**: 遵循领域模型实践（见 `lumina_domain_model` skill）
7. **Redis 操作**: 必须走 RedisCacheManager（见 `lumina_redis` skill）
8. **Flyway 迁移**: 写 SQL 前先检查已有约定（见 `lumina_flyway` skill）

## 后端编码前置检查清单（Pre-Delivery Checklist）

每次新增后端模块/功能时，必须执行以下检查：

- [ ] **加载技能包**: 写代码前 load `lumina_architecture` + `lumina_api_design` + `lumina_mybatis_plus` + `lumina_redis`(如涉及Redis) + `lumina_flyway`(如涉及SQL)
- [ ] **先读已有代码**: 读一个同类已有模块（如 Tenant）作为模板，确认 import 路径、基类、命名约定
- [ ] **分层完整**: Controller → Service → ServiceImpl → Mapper（禁止 Controller 直接注入 Mapper）
- [ ] **Domain 层**: 有业务逻辑的模块必须有 Domain Entity（参考 Agent/Tenant）
- [ ] **写操作事务**: Service 的 create/update/delete 方法标注 `@Transactional(rollbackFor = Exception.class)`
- [ ] **异常用 ErrorCode**: `throw new BusinessException(ErrorCode.XXX)` 而非硬编码字符串
- [ ] **校验注解**: DTO 用 `@NotBlank`/`@Size`/`@Min`/`@Max`，Controller 用 `@Valid`
- [ ] **Controller 注解**: `@Slf4j` + `@Validated` + `@RequiredArgsConstructor`
- [ ] **Controller 权限**: 写操作 Controller 必须加 `@RequirePermission`（参考 base 模块）
- [ ] **@Audit 规范**: module 用小写（如 `"llm_provider"`），action 用标准枚举（CREATE/UPDATE/DELETE）
- [ ] **Redis 操作**: 通过 `RedisCacheManager`，禁止直接用 `RedisTemplate`/`RedissonClient`
- [ ] **新表检查**: 确认是否需要加入 ALWAYS_IGNORE（系统表/全局表），TenantLineHandler 会自动检测 tenant_id 列
- [ ] **工作流**: 工作流引擎使用 Flowable (@Primary)，DefaultWorkflowEngine 保留为 fallback
- [ ] **SQL 列名**: INSERT/ALTER 前必须 DESCRIBE 查实际表结构（禁止凭记忆写列名）— 见 `lumina_flyway` 技能包
- [ ] **调用链完整**: 修改 Service 方法签名后，必须 grep 所有调用方确认不 break（如 executeAgent → executeAgentForResult）
- [ ] **数据持久化**: 新采集的数据（token/metadata/usage）必须确认写入 DB，不能只留在内存或 ExecuteResult
- [ ] **API 路径**: RESTful 命名 + 检查 Gateway 路由是否覆盖
- [ ] **编译验证**: `mvn compile` 通过
- [ ] **线程池 Bean 声明类型**: 新增线程池 Bean 的声明返回类型保持 `Executor`（与 auditExecutor / agentTaskExecutor 一致）；声明成 `ThreadPoolTaskExecutor` 会让 Spring Boot 不再创建 `applicationTaskExecutor`，Flowable 流程引擎按名强依赖它，应用起不来
- [ ] **Lombok 实体的便捷方法**: `@Data` 实体不要手写 `isXxx()` 与字段 getter 同名（如 `isEnabled()` 撞 `getEnabled()`）——MyBatis 反射抛 ambiguous getter，插入 / 查询全失败；用 `ChannelEntityMappingTest` 里的 `Reflector` 方式在单测里守护
- [ ] **下载 / 导出类接口**: 新增的响应头要同时加进单体 `WebMvcConfig` 与网关 `GatewayConfig` 的 CORS 暴露清单，否则跨域下前端读不到
- [ ] **运行时审计事件**: 在工作线程上发布的 `AuditEvent` 带 `user_id` + `traceUuid`（操作人姓名落库时补齐）；agent-core 只依赖 `ExecutionAuditPort`，不依赖业务模块
- [ ] **Tracer / 事件日志**: 主 Agent 只认引擎经 Reactor Context 交接 Trace 的那一次调用；内部 LLM（`InternalLlmClient`）与编排里的子 Agent 经 ThreadLocal 兜底进入，不记事件日志。改 `LuminaTraceTracer` 后跑 `ReActLoopJournalTest`（真实 `ReActAgent` 循环）——只直接调 Tracer 方法的单测覆盖不到"内部 LLM 先进入"这条路径
- [ ] **提示词模板 = 系统提示**: `promptTemplate` 只走 `sysPrompt`（`{task}` / `{0}` 运行时换成指向文字，用户输入不进系统角色），用户任务始终是独立的用户消息；会话历史只由引擎（`MemoryManager`）加载——不接 SDK 的 `AgentStateStore`（会把持久化的完整上下文叠加在入参前面）、`ReActAgent` 实例不跨调用复用（同一实例第二次 call 会带上第一次的输入）；进入 SDK 前把 SYSTEM 消息折进系统提示（`call()` 入参里带 SYSTEM 会直接抛异常）；解析后的模板写进配置副本，不改 `ConfigLoader` 缓存的共享实例；`DefaultAgentExecutionEngineModelInputTest` 守护
- [ ] **会话历史排序**: `lumina_message.create_time` 只到秒，回复与紧跟着的下一句常落在同一秒——按它排序必须追加 `message_id` 定序，否则冷启还原 / 消息列表会错位
- [ ] **真实进程冒烟脚本**: 自建的数据自己清（表按开工前记下的最大 id 删、Redis 键按开工前快照的差集删）；脚本的期望值同样要复核——期望写错既会误报，也会把真问题带过去。Windows 版 `redis-cli --scan` 不输出任何东西，取键用 `KEYS`；Windows 版 Git Bash 给 curl 传中文要走文件（`--data-urlencode name@文件`，路径用 `cygpath -m`）——走命令行参数会变成乱码，模型要花大量推理去猜原题（推理撑满输出上限时正文为空）；登录审计是异步落库的——基线在登录之前记、清理分两遍，清理语句的报错不能被吞掉；在 bash 的 `printf` 格式串里拼 JSON 时 `\\n` 会变成真换行（请求体 400）——请求体用 `node -e JSON.stringify` 从文件生成；`grep` 判断 JSON 片段用 `-F`（`[` `{` 是正则元字符）；`mysql -B` 里 `CHAR(9)` 打印成字面量 `\t`，取主键时分成两列输出
- [ ] **回基线用 `scripts/dev/db-baseline.sh`，不要凭记忆重写清理脚本**: `snapshot`（开工前）→ `plan`（收尾先看，只读）→ `restore --yes`；只动与基线不一致的表，条件恒为"主键 > 基线最大值"，主键列名以基线文件 + `information_schema` 为准，非数字主键的表只报告不自动删。教训：临时脚本被凭记忆重写过一次，把基线里的"行数"当成"最大主键"，按"主键 > 行数"删掉 21 张表 1191 行真实数据（权限 / 角色权限 / 用户 / 数字员工），靠 binlog 才还原。误删后的还原路径：`mysqlbinlog --base64-output=DECODE-ROWS -v` 取出 DELETE 事件生成 INSERT，先在临时库演练，写回后逐行逐列与解码结果核对；本机 mysqlbinlog 8.0.21 的转义是 `\xNN`、`\b \t \n \f \r`、`\\ \'`（用全字节探针实测），JSON 里的字符串叶子可能打印成 `base64:type15:…`（无法还原，出现要先确认）
- [ ] **跨执行的指令列**: 请求线程写下、执行线程消费（如续跑的 `resume_from_run_id` / `resume_by` / `resume_allow_retry_unknown`）：受理按当前状态乐观更新（0 行 = 状态已变化 → 409），执行线程取走时清空（只消费一次）；run_id 类列一律 `VARCHAR(64)`（Trace UUID 36 位，V70 的 32 位就在真实进程里报过 Data too long）
- [ ] **续跑守卫 / 事件日志语义**: 结果未知的工具调用默认不重放（`LuminaTraceTracer` 在写前日志之前拦下、记 DENIED、不发起审批），只读工具豁免，显式授权才重试；名单从事件日志单调推导，不另存标记。改 `LuminaTraceTracer` / `RunJournal` 后跑 `ReActLoopJournalTest`、`JournalResumeTest`
- [ ] **策略护栏（D6）**: 规则落库前统一走 `PolicyRule.of` 校验（效果 / 匹配方式 / 正则当场编译）；运行时按租户 + Agent 现读库、不缓存；命中记审计（`policy / APPLY`）只记规则与命中次数、**不记原文**；流式输出策略必须同时覆盖思考增量（`REASONING_CHUNK`）——它同样会流到客户端（真实进程冒烟抓到过思考分片把关键词带出去）；流式脱敏靠回扣缓冲（`lumina.policy.holdback-chars`），正则规则的最长匹配不要超过它
- [ ] **评测门禁（D3）**: 评测 / 门禁执行走 `AgentService.buildExecutionConfig(agentId)`（与在线执行同一套：DB 生效 Prompt / LLM / 工具 / 知识库）——不要自建精简 `AgentConfig`（会跑成 classpath 默认提示词，真实进程冒烟抓到过）；门禁判定用纯函数 `EvalGateServiceImpl.evaluate`，回归口径与批量回归共用 `compareRegressed`（5 个百分点）；轨迹抽样跳过 `agent_type = INTERNAL_LLM`（复杂度路由等内部调用不是面向用户的执行）；业务错误是 HTTP 200 + 响应体 `code`（CI 脚本与冒烟按 body `code` 断言，不要只看 HTTP 状态）
- [ ] **评测记录的配置与删除**: 评测记录落库前必须写好模型 / 协议 / 提示词版本（`EvaluationServiceImpl.fillRunContext`，与在线执行同一套解析：模型先专属、没有读全局；提示词先请求指定、没有读当前生效版本）——新增执行路径（同步 / 异步占位行）都要过它；删评测集连带评测记录、删门禁连带结论，正在执行 / 被当基线 / 被引用的一律 409 并点名引用方——新增引用评测记录或评测集的表时要加进 `baselineReferrers` / `datasetReferrers`，否则删完留下悬空引用。单测断言 wrapper 条件时先调 `getSqlSegment()`（MyBatis-Plus 的参数在那之后才注册）。改 `EvaluationServiceImpl` 的落库 / 删除后跑 `EvaluationRunLifecycleTest`、`EvaluationServiceIntegrationTest`；真实进程冒烟 `scripts/eval/run_lifecycle_smoke.sh`
- [ ] **Trace 落库时机**: Trace 行开始执行即落库（`TraceCollector.traceRunning`，状态 RUNNING、带 `instance_id`），收尾必须有终态——新增的执行路径绕过 `finishTrace` / 不标 `markSuccess` / `markFailed` 的，那一行会被闭合为 INTERRUPTED 或一直"执行中"到实例心跳过期被对账；主执行的 Trace UUID 就是 Run ID，按 `task_uuid` 取"最新一条"会取到内部 LLM 调用（复杂度路由）的行。改 `TraceCollector` / `LuminaTraceTracer` 后跑 `TraceCollectorLiveProgressTest`、`DefaultAgentExecutionEngineTraceTest`；真实进程冒烟 `scripts/journal/trace_live_smoke.sh`
- [ ] **事件日志缺口的两种含义**: "写了意图没有结果"对已中断的执行是"结果未知"（续跑守卫用），对还在执行的执行是"正在执行"——查看路径 `SessionProjection.derive(…, inFlight)` 以 Trace 行状态为准，续跑（`JournalResume`）一律按中断处理；`lumina_session_run` 的状态语义不变（进程死亡的 Run 行停在 RUNNING，续跑预检依赖它）
- [ ] **扩展点走注册表（C1）**: 新增模型协议 = 实现一个 `ModelProvider` 并登记（插件经 `ModelProviderRegistry`，模块代码经 `ChatModelFactory.registerProvider`）；新增 Agent 类型 = 实现 `AgentTypeHandler` 并登记——同步 / 流式两条路径共用同一张分发注册表，不要在引擎里加类型分支；自定义类型经 `AgentRuntime` 拿模型 / 工具集 / 调用（带缓存、熔断、Trace），不直连模型；工具集变化由 `ToolNamespace` 的事件统一清 Toolkit 缓存，不要另加失效接口。改内核（`io.lumina.agent.plugin`）后跑 `PluginRegistryTest`、`PluginHostTest`；真实进程冒烟 `scripts/plugin/registry_smoke.sh`
- [ ] **同步结果转流式的空值**: `Mono.fromCallable` 返回 null 的语义是"没有值"——得到的是一个空流，既没有分片也没有错误；同步执行的结果转成流式时要显式把 null 转成错误（`AgentTypeHandler.stream` 的默认实现），否则调用方拿到一个静默的空流
- [ ] **成本账本口径（D7）**: 成本 / 预算 / 趋势 / 归因只读 `lumina_cost_span`（一次模型调用 / 工具调用一行，写入时计价并留下单价快照）——不要在查询时按任务行现算，也不要在 SQL 里用方言函数截日期（`cost_date` 写入时在 Java 侧取好）；估算值（工具的 `est_tokens`）不进成本（ADR-004）。改 `DbCostSpanSink` / `CostLedgerServiceImpl` 后跑 `DbCostSpanSinkTest`、`CostLedgerServiceImplTest`；真实进程冒烟 `scripts/cost/cost_ledger_smoke.sh`
- [ ] **流式路径上的同步桥**: 编排器（多 Agent 的主管、规划器）用 `agent.call().block()` 另起 Reactor 链，Trace 经 Reactor Context 传不过去；同步段落落到工作线程之前用 `TraceCollector.withCurrentContext` 把 Trace 绑到那个线程——不绑的话 Tracer 一条都记不到（推理链没有步骤、账本没有行、预算不计），而同步路径是好的，单测用同一个线程也测不出来。新增 Agent 类型 / 编排器时跑 `AgentTypeHandlerStreamContextTest`、`PlanExecuteAgentTest`，并在真实进程里看流式执行的步骤数不为 0
- [ ] **Trace 的线程绑定只清自己的**: 流式路径 `startTrace` 在启动线程上设绑定、`finishTrace` 在流结束的线程上跑——`finishTrace` 只清"是自己这一次的"绑定（`releaseThreadBinding`），流装配完成（`contextWrite` 之后）用 `detachFromThread` 把启动线程解绑（只解 `CURRENT`，`BaseContext.traceUuid` 留给在调用线程上阻塞订阅的同步路径）。不要改回无条件 `CURRENT.remove()`：既清不掉启动线程上那一份（线程池线程带着一次已结束的执行直到下一次 `startTrace`，期间走 ThreadLocal 兜底的调用会记到它名下），又会清掉别的执行落在同一线程上的绑定。改 `TraceCollector` 的绑定逻辑后跑 `TraceCollectorContextBindingTest`、`DefaultAgentExecutionEngineTraceTest`
- [ ] **主 Agent 的认定不依赖事件日志**: `LuminaTraceTracer.callAgent` 开日志看 `RunJournal.agentEntered`、关日志看名字是否等于这次执行的归属 Agent；编排器在组合流里自己起的子 Agent 打 `ORCHESTRATED_SUB_AGENT`（成本按子 Agent 记，事件日志的"主"不变）。改 Tracer 后跑 `LuminaTraceTracerAttributionTest`
- [ ] **租户表探测跑在 Flyway 之前**: 升级后首次启动时，这次迁移刚建的租户表不在启动检测结果里——`TenantLineHandlerImpl` 对检测结果里没有的表名按表名现查 `information_schema`（查不了库按含租户列处理，fail-closed）；不要改回"探测不到就放过"。新表自带 `tenant_id` 列即被租户插件接管
- [ ] **测试上下文的租户过滤**: 集成测试用的 `AgentServiceOnlyApplication` 的 `@ComponentScan` 排除过滤器必须带 `AutoConfigurationExcludeFilter`——少了它，框架的自动配置类被当成普通配置提前注册、`@ConditionalOnBean(DataSource)` 被跳过，所有基于 `LuminaAgentApplication` 的集成测试都跑在"没有租户 SQL 过滤"的状态下
- [ ] **冒烟脚本读库**: `mysql -B` 批量模式会把值里的反斜杠再转义一层（JSON 列解析不了，`--raw` 才行）、`CONCAT_WS` 会跳过 NULL（列数变少，可空列要 `COALESCE` 成空串）；核对脚本里"比较永远是假"的写法（NaN、拆不开的列）要把那种情况算成对不上，否则是一个空转的 PASS；Redis 快照同样先看内容——`redis-cli` 的输出是一行报错（命令名被吃掉几个字母，`KEYS` 成了 `KES`）时两份快照 diff 永远为空，取键写 `"/d/Redis/redis-cli.exe" -n 0 KEYS '*'`，核对前先对 `dbsize`
- [ ] **没人值守的执行要配工具白名单**: 异步任务 / 流式入口里模型会去调要审批的非只读工具（`util.httpRequest`、`a2a.callAgent`），卡在审批等待里直到超时；冒烟脚本建的 Agent 显式配只读白名单（`tools: ["util.calculate"]`），业务上无人值守的 Agent 同理；完全不需要工具的配 `["none"]`
- [ ] **事件流不被反向代理缓冲（信创 / 内网部署）**: 响应 Content-Type 是 `text/event-stream` 的接口由 `EventStreamBufferingFilter` 自动带 `X-Accel-Buffering: no`——新增流式接口只要 `produces = TEXT_EVENT_STREAM_VALUE`，不要各自手写响应头，也不要给普通接口加这个头；代理那一层（nginx / 东方通 / 宝兰德）还要关响应缓冲、调大空闲读超时（见 `docs/zh/deployment/信创环境适配指南.md` 3.2）
- [ ] **SQL 不写方言（信创迁移的成本都在这里）**: 不要用 MySQL 专有函数（`NOW()` / `DATE_SUB` / `DATE_FORMAT` / `IFNULL` / `FIND_IN_SET` / `MATCH … AGAINST`）、`.last("LIMIT …")`、`DELETE … LIMIT`、多表 `UPDATE … JOIN`——日期范围在 Java 侧算好当参数传、分页走插件、批删走可改写的 `id IN (SELECT …)`；迁移脚本里的 `ON DUPLICATE KEY UPDATE` / `INSERT IGNORE` / `ON UPDATE CURRENT_TIMESTAMP` / `ADD COLUMN … AFTER` 同理能不用就不用。现有存量见 `docs/zh/deployment/信创环境适配指南.md` 第 4 节
- [ ] **工具白名单的"空"与"全部"**: 空白名单在引擎里 = 全部已发现工具；只做问答的 Agent 配 `["none"]`（一个工具都不注册）。权限范围收窄（`narrowToolsByScope`）的结果里不能出现空列表——没配白名单按范围收窄、交集为空写成 `none`（空列表会把"收窄"变成"全部工具"）。改这两处后跑 `AgentServiceImplToolScopeTest`、`DefaultAgentExecutionEngineToolkitTest`，并在真实进程里看引擎日志「工具注册完成: 成功注册 N 个」
- [ ] **逻辑删除 + 唯一键**: 唯一键不看 `is_deleted`——"删除后重建同名"的版本号 / 编号要接着已删除的最大值往下走（Prompt 的 `selectMaxVersionIncludingDeleted`；固定写 1 会撞在已删除的行上，接口表现为"数据库操作失败"）。给带业务唯一键的表设计逻辑删除时先想清楚这一点
- [ ] **回包与请求体不对称的字段**: `AgentVO.tools`（逗号文本）/ `llmConfig`（JSON 文本，Key 已脱敏）与请求 DTO（数组 / 对象）不对称——前端在 `views/agent/formModel.ts` 换算，不要把回包直接塞给表单（表现为"编辑页一个工具都没勾上"）；更新时没重新输入 Key 要沿用已保存的 Key（`AgentController.keepSavedApiKey`）。单测的 mock 按接口真实形态写——mock 成数组时表单"看起来"是对的
- [ ] **Agent 模型配置的"继承"与"清空"**: 不带 `llmConfig`（null）= 不改 / 继承全局，`llmConfig: {}` = 清掉专属配置回到继承；备选 Provider（`fallbackProviders`，最多 5 个）的 Key 逐个脱敏，更新时只沿用"同协议 + 模型 + 地址"的已保存 Key；表单「使用全局默认模型配置」开关开着时不要提交表单默认值（全局默认从 `GET /api/v1/agents/model-defaults` 读）。改 `CreateAgentDTO` / `keepSavedApiKeys` 后跑 `AgentControllerUpdateTest`，前端跑 `views/agent/__tests__/form.test.ts`、`formModel.test.ts`
- [ ] **主备切换的两条路径**: 同步（`executeWithFailoverChain`）与流式（`streamWithFailoverChain`）共用同一条链，每个 Provider 都走完整的 `createReActAgent(config, llmConfig, systemPrompt)`——不要为链上单独写精简构建（此前不带迭代上限 / 结构化输出 / 知识库、名字固定）；流式只在"一个分片都还没发出去"时切换（`ProviderFailover.streamWithFailover`，发了一半再切客户端会收到两段拼接的答案）；切换只对连接 / 超时 / 限流 / 网关类错误生效，鉴权 / 参数错误直接失败。改 `ProviderFailover` 或引擎主备链后跑 `ProviderFailoverTest`、`DefaultAgentExecutionEngineFailoverTest`；真实进程冒烟 `scripts/agent/model_source_smoke.sh`（主 Provider 指向 `http://127.0.0.1:9/v1`，流式与同步都要从备选答出）
- [ ] **行业包**: `scripts/packs/pack.sh install|check|uninstall|list`，包格式见 `packs/README.md`。系统提示的名称 = Agent 类型（小写）；评测关键词是区分大小写的字面包含（数值只断言数字，`60%` 匹配不上 `60.00%`）；`minPassRate` 要能用整数条用例达到（3 条用例配 0.67 永远过不了）；装 / 卸载后的数据自己清——卸载先删门禁 / 预算规则再删其余（评测记录、门禁结论走删除接口），冒烟里接口删不掉的（审计 / 账本 / 通知等异步行）按开工前的基线删表。包级 `knowledge` 随包建知识库、挂给每个数字员工（进程要开着 RAG，否则 `--no-knowledge`）；知识文档里只写业务事实——写给运维的说明同样会被检索到、注入模型
- [ ] **范围检索走候选池**: 向量库的 top-K 发生在范围过滤之前——先按 limit 取、再按挂载的知识库 / 租户过滤，前 K 个若是别的知识库里内容相同的片段（两个租户装同一个包），过滤后就空了（真实进程抓到过本应 3 条只剩 1 条、诱饵先入库时 0 条）。按范围的检索一律走 `ScopedRetrieval`（候选池 `lumina.rag.retrieve.pool-size` → 过滤 → 截回 limit），不要在 `Knowledge` 的包装里直接 `retrieve` 后过滤。改 `ScopedRetrieval` / 引擎的 `scopedKnowledge` 后跑 `ScopedRetrievalTest`、`DefaultAgentExecutionEngineRagTest`；真实进程冒烟 `scripts/kb/knowledge_smoke.sh`
- [ ] **知识文档三处同删 + 内存向量库重启重建**: 一份文档 = 向量 + `lumina_knowledge_chunk` 原文 + `lumina_knowledge_document` 记录，删除要三处一起（删文档不清 chunk，混合检索照样搜到已删除的内容）；删除知识库连带删文档（`deleteDocumentsOfKnowledgeBase`）。默认的 `RAG_STORE_TYPE=memory` 重启即丢——文档仍显示"已完成"、Agent 悄悄不再带知识：`KnowledgeIndexStartup` 启动时按 chunk 原文重建，只补"用当前向量模型入库、文档与知识库都没删"的（换了向量模型要重新上传），重建后的向量 id 回写（`Document.id` 由内容与元数据派生，重建会变，不回写删除就找不到向量）。RAG 未启用时入库要当场报 `RAG_NOT_ENABLED`，不能记一条"已完成"。改 `KnowledgeServiceImpl` 的落库 / 删除 / 重建后跑 `KnowledgeServiceImplTest`、`KnowledgeServiceIntegrationTest`、`KnowledgeBaseServiceIntegrationTest`
- [ ] **跨表比较字符串先看排序规则**: 库里的表混用四种排序规则，`lumina_knowledge_document`（utf8mb4_unicode_ci）与 `lumina_knowledge_chunk`（utf8mb4_0900_ai_ci）按 uuid JOIN 会报 "Illegal mix of collations"——单测的 mock 看不出来，真实进程一启动就报。跨这两张表取数改成两步（先取文档 uuid，再按页传给 chunk 表），键一律当参数传；新语句在集成测试里过一遍真实库
- [ ] **两段式冒烟不要重跑 setup**: 验"重启后还在"的冒烟分 `setup` / `verify-restart` 两段，中间真的重启进程（内存向量库只有重启才丢）；`setup` 会覆盖自己的基线——重跑前先用原基线清一遍、再重启进程，否则第二次 `setup` 的"回基线"永远差第一批数据
- [ ] **列名 / 实体字段名不能撞 JSqlParser 的保留字**（如 `output`）: `TenantLineInnerInterceptor` 对每条 SQL 先解析一遍再追加租户条件（忽略租户的表也要解析），撞上保留字的表在真实进程里 SELECT / INSERT / UPDATE 全部失败（"Failed to process, Error SQL"）——工作流实例 / 节点日志表就这样坏了很久：单测 mock 了 Mapper，一条真实 SQL 都不跑。`EntitySqlParsableTest` 把每个实体的列清单交给 JSqlParser 解析，新表 / 新列撞上在 CI 就失败；别指望只加 `@TableField` 绕过——MyBatis-Plus 生成的 `列 AS 字段` 别名同样要能解析，字段名要一起改。新表的读写路径要在真实进程里走一遍（只 mock 的单测证明不了"SQL 能跑"）

## 前端收尾检查清单

- [ ] **真实数据目检**: 新增 / 修改的组件在亮 / 暗两套主题下、用真实数据目检一遍——测试夹具里看不出的（占位符、空态、长文本折行）只有真实数据会暴露；**弹层 / 对话框里嵌入的组件也要看**（嵌进续跑对话框时才发现 `unfinishedToolCalls` 在中断的 Run 上是 null）
- [ ] **新增受控路由**: 新页面路由加进 `router/modules/index.ts` 后，`router/__tests__/permissions.test.ts` 的受控路由清单要补一行（`RouteName: ['权限码']`），否则全量单测报"受控路由清单与实际路由一一对应"失败；菜单权限 `permission_type = 1` 挂在 `system` 下、path 与路由子路径一致（侧边栏按权限表渲染）
- [ ] **可空字段**: 后端只在某个条件下才填的数组 / 对象（如 `unfinishedToolCalls` 只在 RUN_FINISHED 到达后才有）按可空处理：模板里 `x ?? []` 兜底，类型写 `| null`，单测给一条缺省数据的用例；没有数据的统计不要显示成 0
- [ ] **占位符**: 按"这条数据有没有内容"判断，不只看主文本字段（只带工具调用的消息，调用块就是内容）
- [ ] **状态相关文案**: 提示 / 无障碍名称与视觉状态同步（图标换了，文案也要换）
- [ ] **进行中的数据**: "执行中"是会被读到的状态——详情随执行刷新时用静默刷新（不转圈、不收起已展开的内容、保留选中项），定时器只对着进行中的数据转，keep-alive 页面切走要停表（`onDeactivated`；`onBeforeUnmount` 不触发）；同一份数据在"进行中"与"已中断"下的文案分开（目检才发现执行中的工具调用被显示成"结果未知"）
- [ ] **带任务归属的内部调用**: 内部 LLM 调用的 Trace 行带 `task_uuid`，详情按它挂事件轨迹面板会把主执行的事件挂在内部调用名下——`agent_type = INTERNAL_LLM` 不挂面板
- [ ] **改名后的模板引用**: 重命名 script 里的计算属性后，模板还在用旧名不报错、只是永远为假（`vue-tsc` 也不报）——靠单测抓
- [ ] **`el-button` link / plain**: 设计系统给 `primary / success / danger` 设了实心底色，新增后在两套主题下目检
- [ ] **下载类接口**: `responseType: 'blob'` 的响应先过 `readJsonBlob`，后端按统一响应体回的错误不能当文件下载
- [ ] **表格列宽**: 1440 视口下表格容器 1064px，先算总账再分配
- [ ] **i18n key 存在性**: 新页面用到的 key 先确认在 zh-CN / en 里真的存在——缺失的 key 页面上直接显示原始 key（`common.close` 不存在，检查结果对话框的关闭按钮目检才发现），单测的"键一致"发现不了；较高的表单对话框设 `top="5vh"` 适配 1440x900 视口
- [ ] **语义色当文字**: 亮色下用基础色、`.dark` 下换 `-light`（`el-alert` / `el-tag` 已按此实现）；每个语义色只用自己的 token——`el-tag--warning` / `el-alert--warning` 的文字曾写成品牌浅色，警示一直显示成靛蓝，单测不管样式
- [ ] **数字不折行**: 统计卡片里的金额 `white-space: nowrap` + `tabular-nums`，金额与币种符号之间不留空格；1440 视口下目检（`¥ 0.0123` 折成两行，单测断言文本看不出折行）
- [ ] **没有内容的副行不渲染**: 名称 / 详情两行的列表项，详情为空（或 `default` / `default` 这种占位值）时不输出那一行，给一个有意义的名称（「未知模型」）
- [ ] **分组 / 归因的身份用后端 key**: 展示层不要假设名字唯一（`Summarizer` / `Planner` 各个 Agent 下都有）——身份用后端给的稳定 `key`，`name` 只是显示名
- [ ] **复制到剪贴板**: 用 `copyText`（`@/utils/clipboard`），不要直接 `navigator.clipboard`——它只在 HTTPS / localhost 下存在，企业内网的纯 HTTP 部署下是 undefined（8 处复制按钮曾经全部失效，只提示"复制失败"）
- [ ] **站内绝对地址**: 拼"完整的站内地址"（分享链接、嵌入地址、回调 / Webhook 地址、`location.href` 跳转）用 `appUrl` / `appOrigin`，不要 `window.location.origin + 路径`——应用部署在子路径下（`VITE_BASE_PATH`）时少了前缀；路由跳转用 `router.push`（自动带 base）
- [ ] **经 Git Bash 传构建变量**: `VITE_BASE_PATH=/lumina/` 这类以 `/` 开头的值会被 MSYS 改写成 Windows 路径（`C:/Program Files/Git/lumina/`），构建出来 404——前面加 `MSYS_NO_PATHCONV=1`，或到 Linux / CI 上构建
- [ ] **按接口真实形态写测试数据**: 回包是字符串的字段（Agent 的 `tools` 逗号文本、`llmConfig` JSON 文本）在单测里也 mock 成字符串——mock 成数组 / 对象时表单"看起来"是对的，真实页面上一个工具都没勾上、模型配置全是默认值
- [ ] **编辑表单"没改过就不提交"**: 接口回显的是脱敏值 / 表单默认值的字段（API Key、没有专属配置的模型配置一节），提交时只带用户改过的；必填规则按创建 / 编辑分开（编辑时 Key 留空 = 沿用已保存的）。否则一次普通的编辑就把已保存的模型换成表单默认值、把 Key 清空
- [ ] **与多选组互斥的"都不选"选项**: 放在组的第一项，选中后禁用其余项，并在选项下写清两种"空"的语义（"不使用任何工具" vs "一项都不勾选 = 全部"）；回填后要保持原值，不能被归一化成空数组
- [ ] **`<style scoped>` 里是纯 CSS**: 不写 `//` 注释（那是 SCSS 的），Vite 会报 Unknown word、页面起不来——单测不编译样式，只有真实进程的目检才发现；要用行注释就声明 `lang="scss"`
- [ ] **表格副行里的长标识符**: `overflow-wrap: anywhere / break-word` 在 Chromium 下仍会把没有空格的标识符（模型名）从中间断开去填满一行——按内容给列宽（评测历史的评测集列 240px 起），让折行落在空格上；`YYYY-MM-DD HH:mm` 的时间列要 146px。单测断言文本看不出折行，1440 视口下目检
- [ ] **开关控制显隐的表单段落**: 开关改变必填规则时 `el-form` 加 `:validate-on-rule-change="false"`，`watch` 开关后 `clearValidate`（否则一打开开关就满屏红字）；`shallowMount` 里 `el-form` 的桩没有 `validate` / `clearValidate`，要换成带这两个方法的桩；`el-switch` 上 role=switch 的元素是隐藏 input，浏览器自动化用 `getByTestId(...).evaluate(el => el.click())`
- [ ] **删除类操作收进「更多」**: 一行里操作按钮 ≥4 个时收进下拉（设计系统规则），删除项单独 `v-permission` 并用 danger 色区分——下拉菜单挂在 body 下，传送过去的菜单项拿不到本组件的 scoped 属性，样式要写 `:global(...)`（写完用计算色 + 截图核对）；确认框取消不是失败（catch 里不报错），后端拒绝（409 + 原因）才提示
- [ ] **前端依赖审计是 CI 门禁**: GitHub 的 `Security Scan`（`.github/workflows/security.yml`）跑 `pnpm audit --audit-level high`，高危 / 严重即失败——新增 / 升级前端依赖后本地先跑 `pnpm audit`。传递依赖的修复版本不在原大版本内时，升直接依赖或抬高 `pnpm.overrides`（跨大版本先核对项目用到的 API），不要用忽略清单绕过。gitee 同步到 GitHub 才触发，本机只能读结果：`gh run list -R zwl467135974/lumina --workflow "Security Scan"`——`CI` 工作流是绿的不代表它是绿的（曾连续失败几天没人发现）。同一工作流的 `Secret Leak Scan`（Gitleaks）在 `schedule` 触发时扫全量历史、`push` 只扫新提交——定时任务红而 push 绿就是历史提交里有被报的"密钥"：逐条看（`gh run view <id> --job <job> --log`，Gitleaks 自己会把值 REDACTED），测试夹具 / 占位符按指纹写进 `.gitleaksignore`（带类别注释）；测试里用一眼能认出的假值（`test-secret-key-…`、`sec_0123…`），别用看起来像真的随机串。真实密钥进了历史 = 轮换密钥 + 清理历史，不是加豁免
- [ ] **lint / stylelint 是 CI 门禁**: 提交前跑 `pnpm lint`（ESLint 10 扁平配置 + typescript-eslint + eslint-plugin-vue，`--max-warnings 0`）与 `pnpm stylelint`（含模板里的内联 style）；业务代码不写 `any`——`any` 曾掩盖权限 / 菜单页按不存在的字段创建、下载接口类型错误、评测 tooltip 的存储型 XSS 一整批契约漂移。`catch (e)` 后用 `utils/error.ts` 的 `errorMessage` / `serverMessage`；API 类型照后端 DTO / VO 的字段名声明，回包与请求体不对称的字段（Agent 的 `tools` 逗号文本、`llmConfig` JSON 文本）在 `views/agent/formModel.ts` 换算
- [ ] **新增路由 = 五件事**: 路由（`router/modules`）+ 权限表菜单 + `titleKeyMap`（标题 → 语言键，英文模式下侧边栏按它翻译）+ 两份语言包 + 两个清单测试（`permissions.test.ts` 的受控路由清单、`keep-alive.test.ts`）。keepAlive 路由的页面组件必须 `defineOptions({ name })` 且等于路由 `name`——对不上时 `<keep-alive :include>` 静默不缓存（推理追踪 / 技能 / 分享中心曾因此从未缓存）；标签页标题由 `router/guards.ts` 按 `meta.title` 取语言包并随语言切换，不用手写
- [ ] **vue-i18n 消息里的特殊字符**: `{` `}` `@` `|` 是语法——JSON 示例、`{变量名}`、`@BotFather`、正则 `{2}` 要写成 `{'{'}`…`{'}'}` / `{'@'}`（用模板字符串），没给参数的 `{variable}` 会渲染成空；`keys.test.ts` 守护"每条消息可编译、字面量键都存在、英文里没有中文"。组件测试里 mock `vue-i18n` 要 partial（`importOriginal` 展开 + 只替换 `useI18n`，`utils/i18n.ts` 模块加载时要真的 `createI18n`）；把 `t` mock 成 `t => key` 的测试看不出文案问题（页面上显示原始 key 时它照样绿）
- [ ] **时间显示**: 接口回的 `LocalDateTime` 是 ISO（后端 `JacksonConfig` 配的格式没生效），axios 拦截器已统一归一化成 `YYYY-MM-DD HH:mm:ss`——列表列用 `formatDate(value, 'YYYY-MM-DD HH:mm')` + 146px，不要再在页面里 `replace('T', ' ')`。列宽按**英文**表头算（大写 11px + 字距：`PERMISSION TYPE` 约 100px），表单 `label-width="auto"`，状态标签用 Enabled / Disabled（`common.enabled`）——中 / 英 × 亮 / 暗都要目检，单测看不出折行与盖住
- [ ] **状态映射的键要照接口常量**: 任务 / 工作流实例的状态是大写（`QUEUED` / `RUNNING` / `COMPLETED`…），映射表写小写键时标签显示原始值、颜色恒为 info（仪表盘曾如此）；认识的状态走语言包（`task.*` / `workflow.instanceStatus.*`），其它的原样显示

## Git 推送规则

- **只推 origin（gitee）**：`git push origin master` 即可。**不需要、也不要推 GitHub**——gitee 仓库会自动同步到 GitHub 并触发其 CI
- 本机 gh 凭据（wyler1）对 GitHub 仓库只有读权限，直接推会 403

## Git Commit 规范

生成 Git Commit 信息时，遵循 `lumina_git_commit` skill 中的规范：

- 格式: `<type>(<scope>): <subject>`
- 类型: feat, fix, docs, style, refactor, perf, test, chore, build
- 使用中文描述
- 详细描述大型变更

## 开发工作流

1. 创建新功能时，先检查相关技能包
2. 编写代码时，自动应用相关规范
3. 提交代码前，生成符合规范的 Commit 信息
4. 代码审查时，检查是否符合项目规范

## 上下文管理（长会话）

- **阶段性 checkpoint**：每完成一个独立任务并提交后，做一个简短的 3 行总结（做了什么/改了哪些文件/下一步），便于上下文压缩后恢复
- **新会话承接**：大型任务完成后，建议新开 ZCode 会话，保持上下文精简
- **当前进度快查**：`git log --oneline -10` 快速恢复最近工作上下文

