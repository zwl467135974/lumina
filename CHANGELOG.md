# Changelog

本文件记录 Lumina 项目的版本变更历史。

格式基于 [Keep a Changelog](https://keepachangelog.com/)，版本号遵循 [Semantic Versioning](https://semver.org/)。

## [Unreleased]

### 修复：工作流实例 / 节点日志在真实进程里读写全部失败（`output` 是 JSqlParser 的保留字）

- **现象**：真实进程里 `GET /api/v1/workflows/instances`、`GET /api/v1/workflows/instances/{id}/logs` 一律返回 500
  （"执行实例列表操作失败"），工作流"实例"抽屉是空的；更进一步，工作流执行时实例行与节点日志根本写不进去——
  也就是说线上跑工作流不会留下任何执行记录。单测全部 mock 了 Mapper，一条真实 SQL 都不跑，所以一直没暴露
- **根因**：`TenantLineInnerInterceptor` 对每条 SQL 先用 JSqlParser 解析一遍再追加租户条件（忽略租户的表也要解析），
  而 `OUTPUT` 是 JSqlParser 的保留字（SQL Server 的 `INSERT … OUTPUT` 子句）。`lumina_workflow_instance` 与
  `lumina_workflow_execution_log` 都有名为 `output` 的列，这两张表的 SELECT / INSERT / UPDATE 在解析阶段就抛
  `MybatisPlusException: Failed to process, Error SQL`（用 4.9 与 5.2 两个版本实测确认）
- **修复**：
  - V76 把两张表的 `output` 列改名为 `output_data`（`RENAME COLUMN`，只改元数据，数据原样保留；带"持久化变更说明书"头）
  - 实体字段改名 `outputData`——不能只加 `@TableField("output_data")`：MyBatis-Plus 会生成 `output_data AS output`，
    别名 `output` 同样解析不过（守护测试当场抓到）。对外接口字段仍叫 `output`（`WorkflowInstanceVO` / `WorkflowExecutionLogVO`），
    前端与 MCP 工具无感
  - 新增 `EntitySqlParsableTest`：扫描 `io.lumina` 下全部 `@TableName` 实体（50+ 个，覆盖 base / agent / notification / framework），
    把 MyBatis-Plus 生成的 SELECT 列清单与 UPDATE 的 SET 子句原样交给 JSqlParser 解析，再有保留字列在 CI 就失败；
    修复前运行它准确报出这两个实体
- **验证**：重打包后真实进程——Flyway 记录 V76 成功、`SHOW COLUMNS` 两张表都只剩 `output_data`；实例列表 / 日志接口 200；
  用单节点工作流 `e2e-wf-verify` 真实执行一次：实例行 `COMPLETED`、`output` 落库、节点日志落库（`durationMs` 2517），
  前端"实例"抽屉中英文都能列出；测试数据按基线清回
- **Affects**：`lumina_workflow_instance`、`lumina_workflow_execution_log`；`WorkflowInstanceDO` / `WorkflowExecutionLogDO` 的
  `getOutput()/setOutput()` 改为 `getOutputData()/setOutputData()`（内部 API）。**有数据库迁移**（V76，纯改名）

### 工程：前端 lint 工具链落地并进 CI 门禁（ESLint 扁平配置 + typescript-eslint + eslint-plugin-vue + Stylelint）

- **ESLint 10**（`eslint.config.mjs`：`defineConfigWithVueTs` + `eslint-plugin-vue` `flat/recommended` + `vueTsConfigs.recommended`，
  `@vue/eslint-config-prettier/skip-formatting` 只关掉与格式化冲突的规则、不引入格式化；`no-explicit-any` 只在 `__tests__` 里放开）
  与 **Stylelint 16**（`stylelint-config-standard-scss` + `stylelint-config-recommended-vue/scss` + `postcss-html`，连模板里的
  内联 `style=""` 一起查）；`pnpm lint` / `pnpm stylelint` 都是 `--max-warnings 0`，并提供 `:fix`
- **修到全量通过**：业务代码里的 `any` 清零（`catch (e: any)` → `catch (e)` + `utils/error.ts` 的 `errorMessage` / `errorName` /
  `serverMessage`；`request.ts` 泛型默认 `unknown`；`LumTablePanel` 改 `defineModel`；工作流设计器 `yaml-sync` 重写并补单测）；
  样式按 stylelint 自动修复排版（46 个文件：`rgb(0 0 0 / 15%)` 记法、单行规则展开、keyframes 改 kebab-case、`sass:map` 模块函数），
  并修掉两处本来就无效的 CSS（设计器里的 `rows: 16`、重复的 `font-size`）
- **`any` 掩盖掉的真问题顺带修掉**：`system-permission.ts` / `workflow.ts` / `agent-trace.ts` / `evaluation.ts` / `dashboard.ts`
  的类型与后端 DTO / VO 对齐（`getAllPermissions` 指向不存在的接口，删除；blob 下载接口的返回类型）；
  **权限管理 / 菜单管理页按后端契约重写**（之前创建权限缺 `permissionType` 必失败、菜单树用错了字段恒为空）；
  评测图表的 tooltip 把分类名拼进 HTML（存储型 XSS，补 `escapeHtml`）
- **CI**（`.github/workflows/ci.yml`）：前端 job 改为 Lint → Stylelint → Build → Test，Node 22（ESLint 10 与 postcss-html 2 的下限）；
  `engines.node` 提到 `>=22.12.0`，README / 快速开始 / 教程里的 Node 版本同步
- **Security Scan 的定时任务一直是红的**（`schedule` 触发、扫全量历史；push 触发只扫新提交，所以之前看不出来）：Gitleaks 对 28 处
  报了泄漏——逐条看过，全部是单测里的假密钥 / 假 appSecret、测试 profile 的固定 `secret-key`、`docker-compose.yml` 里 Nacos 文档的
  公开示例 token、教程占位符（`sk-…-lumina-token`），以及已删除文档（`docs/guides`、`TESTING.md` 旧版本）里开发期登录拿到的
  admin JWT（旧格式没有 `exp`，当前的 `validateToken` 直接判无效）。加 `.gitleaksignore` 逐条豁免（指纹原样取自日志，按类别注释），
  定时任务恢复为绿，新提交里的真密钥仍会被拦。真实密钥泄漏的处理是轮换 + 清理历史，不是加豁免
- **验证**：`pnpm lint` 0、`pnpm stylelint` 0、`vue-tsc` 0、`pnpm test` 61 个文件 / 571 个用例、`pnpm build` 通过、
  `pnpm audit` 无漏洞、`pnpm install --frozen-lockfile` 通过（与 CI 同步骤）
- **行为变化**：Node 下限 22.12；`LumTablePanel` 的 `searchModel` / `pagination` 改为 `v-model` 绑定（10 个列表页随之调整）；
  `src/types/common.ts` 删除。无数据库迁移

### 前端：英文模式翻译缺口补齐、标签页标题随路由与语言更新、三道守护测试

- **补齐**：来自权限表的侧边栏菜单名在英文下按"标题 → 语言键"映射翻译（Trace / Policy Guardrails / Skill Management /
  Share Center / Evaluation Gate / Profile / Notification List 等）；详情页对话区（Chat / Conversations / Plan / ReAct / Auto /
  Attachment / Voice Input / Send / Debug）；MCP 管理页原本是硬编码英文、中文下也显示英文；确认框标题曾直接显示键名 `common.tips`
- **标签页标题**：`router/guards.ts` 按路由 `meta.title` 取语言包并监听语言切换（`applyDocumentTitle` + `watch(locale)`），
  不再固定为"登录"；路由 `name` 与页面组件 `defineOptions({ name })` 对齐（Login → LoginPage、Dashboard → DashboardOverview 等 11 个），
  **keep-alive 真正生效**——推理追踪 / 技能管理 / 分享中心此前因为名字对不上从未被缓存
- **语言包里会炸的消息**：vue-i18n 11 把 `{` `}` `@` `|` 当语法——JSON 示例占位符、`{变量名}`、`@BotFather`、正则 `{2}` 要写成
  `{'{'}`…`{'}'}` / `{'@'}`；英文里没给参数的 `{variable}` 之前直接渲染成空。`keys.test.ts` 扫全部字面量键、校验每条消息可编译、
  英文里没有中文；`title.test.ts` 守护每个路由标题中英文都有；`keep-alive.test.ts` 守护 keepAlive 路由的组件名规则
- **真实进程目检（中 / 英 × 亮 / 暗，1440×900）顺带修掉的存量缺陷**：
  - 接口回的 `LocalDateTime` 实际是 ISO 格式（`2026-12-23T18:10:02`），20 张列表的时间列直接显示、带着一个 T。后端
    `JacksonConfig` 配的 `yyyy-MM-dd HH:mm:ss` 并没有生效（Spring 的 `Jackson2ObjectMapperBuilder` 已把 `JavaTimeModule` 当知名模块
    注册过，再注册同类型模块会被 Jackson 跳过）。前端在 axios 响应拦截器里统一归一化（`normalizeDateTimes`：只认没有时区的
    ISO 本地时间，带 `Z` / 偏移量的原样保留），各页面各自 `replace('T', ' ')` 的 workaround 不再必要；列表时间列按规范
    `YYYY-MM-DD HH:mm` / 146px
  - 仪表盘"近期任务"的状态映射写的是小写键（接口回大写），状态标签一直显示原始的 `COMPLETED` 且颜色恒为 info；
    "今日任务"实际是任务总数（列表接口没有日期筛选），改名"任务总数"；Agent 列只显示数字 ID，改为显示名称
  - 英文下表头折行 / 时间列被固定操作列盖住（Agent 列表 / 权限 / Prompt / Webhook / 推理追踪 / 工作流 / 策略护栏）——按
    1440 视口 1064px 的总账重新分配列宽；表单对话框的 `label-width` 写死 100px，英文标签（Permission Type / Parent Permission）
    折成两行，统一改 `auto`；状态标签 Enable / Disable（动词）改为 Enabled / Disabled；工作流实例 / 节点状态补中英文文案
  - 登录页英文占位符 `Tenant code (blank for platform admin)` 不再被截断
- **验证**：菜单管理 / 权限管理对真实接口走通新建与删除（英文界面）；登录页、仪表盘、Agent 列表 / 详情、MCP、Prompt（含
  `{变量名}` 占位符）、Webhook、策略护栏（正则占位符 `[A-Z]{2}\d{4}`）、推理追踪、工作流列表与实例抽屉在中 / 英 × 亮 / 暗
  下目检，控制台无报错（只有 Element Plus 常见的 ResizeObserver 提示）
- **Affects**：`src/locales/*`、`src/router/*`、`src/api/request.ts`、`src/utils/format.ts`、`src/components/common/LumFormDialog.vue`、
  `LumTablePanel.vue`、各列表页。**行为变化**：路由 / 组件 `name` 改名（`router.push` 用 path 的调用不受影响）；
  `LumTablePanel` 用 `v-model:search-model` / `v-model:pagination`；权限 / 菜单页按后端契约；列表时间列为 `YYYY-MM-DD HH:mm`
  （后端接口本身仍回 ISO，未改）。无数据库迁移

### 安全：GitHub Security Scan 的前端依赖审计修复（pnpm audit 69 → 0）

- **现象**：gitee 同步到 GitHub 后 `Security Scan`（`.github/workflows/security.yml`）的 `pnpm audit --audit-level high` 失败——
  69 个已知漏洞（4 严重 / 31 高危 / 29 中危 / 5 低危），从 12-25 起的提交都在失败（用户 12-28 反馈后处理）。CodeQL、密钥扫描与
  `CI` 工作流是通过的
- **根因**：几条依赖链停在有已知漏洞的版本上，其中两条在原大版本内没有修复——`vue-i18n` 9.14.5 的修复只在 11.4.14+
  （9.x 不再出补丁）；`vitest` 3 依赖的 `tinypool`（严重：原型污染 → 远程代码执行）自 vitest 4 起不再使用
- **直接依赖升级**（`lumina-frontend/package.json` 的声明下限抬到修复版本，锁文件随之更新）：

  | 包 | 之前 | 现在 | 修掉的 |
  |---|---|---|---|
  | vite | 6.4.3 | 6.4.6 | 严重：开发服务器网络暴露可远程执行；launch-editor（高危 / 中危） |
  | axios | 1.18.1 | 1.23.0 | 14 条（ReDoS、原型污染、HTTP/2 / fetch 适配器） |
  | vue | 3.5.39 | 3.5.48 | `@vue/server-renderer` XSS（高危） |
  | vue-i18n | 9.14.5 | 11.7.1 | 翻译消息 XSS（`srcdoc` / `sanitizeTranslatedHtml`）、`mergeLocaleMessage` 原型污染（高危 ×4） |
  | vitest | 3.2.7 | 4.1.12 | 不再依赖 tinypool（严重 ×2）；`@vitest/mocker` 路径穿越 / 代码注入 |
  | @vue/test-utils | 2.4.11 | 2.6.0 | 带入 js-beautify 2，去掉 cross-spawn 7.0.x 这条链 |

- **传递依赖**：`eslint > cross-spawn` 7.0.6 → 7.1.2（严重：Windows 批处理命令注入）、`jsdom > parse5` 8.0.1 → 8.1.1、
  `jsdom > css-tree > source-map-js` 1.2.1 → 1.3.0、`typescript-estree > semver` 7.8.5 → 7.8.6；`pnpm.overrides` 抬高
  `undici@7` ^7.30.1、`fast-uri@3` ^3.1.9，新增 `glob@13` ^14.0.6（替换已无匹配的 `glob@10`）、`minimatch@9` / `minimatch@10`
  ^11.0.1——后两组只在开发工具链里被调到（js-beautify 的 CLI、typescript-estree 的 projectService 模式、editorconfig），已确认加载与调用正常
- **跨大版本升级的评估**：项目对 vue-i18n 只用组合式 API（`useI18n`、模板 `$t`；没有 `v-t` / `tc` / legacy 模式），v11 只是把
  legacy 模式与 `v-t` 标为弃用（v12 才移除，仍在 alpha）；vitest 配置只有 jsdom + globals，用到的 `vi.*` 在 v4 里语义不变，
  v4 的破坏性变更（`restoreAllMocks` 只还原 spy、automock 的取值器返回 undefined 等）项目没有踩到
- **验证**：`pnpm audit` → No known vulnerabilities found；按 CI 同样的步骤——`pnpm install --frozen-lockfile`、`pnpm build`
  （vue-tsc + vite build，2525 个模块）、`pnpm test` 56 个文件 / 541 个用例全过（与升级前一致），测试日志里没有 vue-i18n 告警；
  浏览器 1440×900 亮 / 暗：登录页中英文、登录后的仪表盘 / 数字员工列表 / 详情在中英文下文案与切换正常，整个过程控制台没有告警
- **行为变化**：`engines.node` 从 `>=18.19.0` 提到 `>=20.0.0`（vitest 4 的要求；CI 用 Node 20 构建、Node 24 审计）。无数据库迁移。
  进入前端产物的变化只有 `vue` 补丁版本与 `axios` / `vue-i18n` 的升级，其余是构建 / 测试工具链
- **记下来的**：`eslint` 8.57.1 已停止维护（上游提示），且仓库里没有 eslint / stylelint 的配置文件（`lint` / `stylelint` 脚本
  跑不起来）——升到 typescript-eslint 8 需要连带 `@vue/eslint-config-typescript` 14 与 ESLint 9（扁平配置），是单独的一次迁移；
  英文模式下侧边栏里来自权限表的菜单名（技能管理 / 分享中心 / 推理追踪）、详情页的对话区、浏览器标签页标题仍是中文，属既有的翻译缺口

### 路线图 Q1：协议主权 + 补最后一公里（A1 / B1 残余 / B2 / B3 / D5）

#### A1 事件信封与 AG-UI 1.0 适配

- **统一事件信封**（`lumina-agent-core`）：`io.lumina.agent.event.AgentEvent`（sealed interface + record，18 种事件，
  语义对齐 AG-UI）：`RUN_*`、`STEP_*`、`TEXT_MESSAGE_*`、`TOOL_CALL_START/ARGS/END/RESULT`、`REASONING_*`、`CUSTOM`；
  旧协议提示（last / tokenUsage）以 `@JsonIgnore` 携带，不进入 AG-UI 线格式
- **单一翻译点**：`AgentEventTranslator.translate(Event)` 把 AgentScope 事件翻译为 `AgentEvent`（`REASONING` / `AGENT_RESULT` /
  `TOOL_RESULT` 的 `ToolResultBlock` 输出提取 / `SUMMARY`/`HINT`/`ALL` / 未知类型），引擎与 `PlanExecuteAgent` 统一走
  `translate → StreamChunkProjector.project`；旧 SSE 类型改用 Lumina 自有 `StreamEventType`（`REASONING_CHUNK` / `FINAL` /
  `TOOL_RESULT` 等，`StreamEventType` 新增 `TOOL_RESULT`）
- **AG-UI 编码器** `AgUiEventEncoder`：有状态（一次 run 一个实例），自动补 `TEXT_MESSAGE_START/END`、`REASONING_*` 边界，
  源消息 ID 重复时生成新的唯一 messageId，`finish` 闭合消息后发 `RUN_FINISHED`，`error` 闭合后发 `RUN_ERROR`（不再发
  `RUN_FINISHED`），空 delta 不产生内容事件
- **AG-UI 端点** `POST /api/v1/agents/{id}/agui/run`（`AgUiController`，`@RequirePermission("agent:execute")`）：请求体为
  AG-UI `RunAgentInput` 最小子集（threadId/runId/messages/state/forwardedProps），SSE 每条 `data:` 为 AG-UI 事件 JSON；
  复用 `AgentService.executeAgentStream` 完整管线，无状态执行（客户端携带历史）
- **OpenAI 兼容端点修复**：`ACTING_*` 过程信息映射到 `delta.reasoning_content`（此前静默丢弃），无法映射的事件显式 debug 日志；
  `POST_ACTING` 归入 reasoning 系列
- **前端**：`AgentChat.handleChunk` 显式分支（`FINAL`/`AGENT_RESULT` 落正文，`SUMMARY`/`HINT` 进思考区，`TOOL_RESULT`/`ALL`
  忽略，未知事件不再进 `finalText`）
- 测试：agent-core +19（翻译器 10、编码器 9），business-agent +8（AG-UI 服务 6、OpenAI 流映射 2；`ControllerPermissionTest`
  将 `AgUiController` 纳入开放协议端点校验）；docs/zh/design/A1-事件信封与AG-UI适配设计方案.md

#### A1 加固：事件源切换到 AgentScope 细粒度事件（真实模型验收发现）

- **问题**（真实模型验收暴露，合成事件单测看不出）：引擎与 `PlanExecuteAgent` 订阅的 `agent.stream(...)` 是 AgentScope 2.0.0
  已整体 `@Deprecated(forRemoval = true)` 的粗粒度流，其 `StreamingHook` 在每段推理结束时用完整消息重发一遍，且思考与正文
  混在同一种 `REASONING` 事件里——最终答案在推理区出现两遍，AG-UI 把回答标成推理、工具调用只有结果没有
  `TOOL_CALL_START/ARGS/END`，OpenAI 兼容的 `reasoning_content` 同样重复
- **事件源切换**：`DefaultAgentExecutionEngine` 与 `PlanExecuteAgent` 改订阅 `ReActAgent#streamEvents()`（文本块 / 思考块 /
  工具调用 / 工具结果各自独立的 START/DELTA/END），主代码不再引用已废弃的 `Event` / `StreamOptions`；`AgentEventTranslator`
  改为有状态实例（一次流式执行一个），翻译仍是唯一入口
- **旧协议分片**：新增 `TEXT_CHUNK`（正文增量）、`TOOL_CALL_START/ARGS/END`、`TOOL_RESULT_CHUNK`；`TOOL_RESULT` 改为 JSON 载荷
  （`toolCallId` / `content`，与 `TOOL_APPROVAL_*` 同一做法）；`REASONING_CHUNK` 只承载思考增量；`FINAL` 仍是该段完整终态
  （落库 / 记忆 / 成本 / 公开分享过滤等读 `FINAL` 的逻辑不变）；AgentScope 块 ID 是常量（`"text"` / `"thinking"`），
  翻译器为每个块实例生成唯一 messageId；子 Agent 事件（带 `source`）归入过程，结果不会被当作最终回答
- **AG-UI**：`StreamChunkEventMapper` 还原类型化工具生命周期（`TOOL_CALL_START/ARGS/END/RESULT`）；`AgUiEventEncoder`
  工具调用出现即闭合当前消息（叙述与回答是两条消息）、终态不重复输出
- **OpenAI 兼容**：`TEXT_CHUNK` 与工具生命周期不下发，正文只随终态 `FINAL` 输出（流式与非流式 `content` 一致）；
  `reasoning_content` 只含思考增量
- **前端 `AgentChat`**：正文增量实时进入答案区（真正的打字机效果），`TOOL_CALL_START` 到达时把此前的叙述移入思考区、
  工具名进入工具调用区，`FINAL` 对已显示的增量不重复追加，多段终态逐段保留，流中断时保留已输出正文；
  `stream-events.ts` 新增类型常量、`parseToolEventPayload` 与 `isStreamedTerminal`（与后端编码器同一去重规则）
- 测试：agent-core 翻译器 10 → 18、编码器 9 → 17，引擎单测 +3；business-agent AG-UI 服务 6 → 7、OpenAI 流映射 2 → 3；
  前端新增 `AgentChat.stream.test.ts`（7）与 `stream-events` 用例（257 → 272 项）

#### B1 残余：审批等待与工具执行移出 boundedElastic

- `ToolDefinitionToAgentToolAdapter` 的审批等待与工具执行改到专用虚拟线程调度器（`Thread.ofVirtual()` 每任务一虚拟线程，
  named `tool-vthread-`）——此前两者占用 Reactor `boundedElastic`，人工审批等待（最长 120s）会把公共线程池耗尽，
  饿死其它阻塞调用；前置段仍不计入工具执行超时，取消时中断等待
- 测试：`ToolDefinitionToAgentToolAdapterApprovalTest` 新增审批等待与工具执行均在虚拟线程运行的断言；
  `ContextPropagationTest` 新增虚拟线程上的上下文传播用例（framework 116 → 119）

#### B2 EMAIL / Slack 通知通道

- 新增 `EmailSender`（`lumina.notification.email.*`：enabled/host/port/username/password/from/starttls/ssl/timeouts；
  `EMAIL` 类 webhook 的 url 为收件人邮箱；主题 `[Lumina] 标题`；30 封/分钟按收件人限频；未启用或未配置 SMTP 时记录失败原因）
  与 `SlackSender`（Incoming Webhook，`{"text": ...}` mrkdwn，HTTP 200 且正文 `ok` 才成功，20 条/分钟限频）
- `NotificationChannel` 新增 `EMAIL` / `SLACK`；`CreateWebhookDTO` 校验放宽 url 支持邮箱或 http(s) URL；
  `WebhookDispatcher` / `WebhookServiceImpl.testWebhook` 路由与测试发送支持两种渠道
- 配置：`lumina-standalone/src/main/resources/application.yml`、`nacos-config/lumina-business-base.yaml` 新增
  `lumina.notification.email.*` 块；`.env.example` / `nacos-config/README.md` / `docs/zh/deployment/配置说明.md` 补充说明
- 前端：webhook 订阅页新增 EMAIL / SLACK 渠道选项、按渠道切换 URL 占位与校验规则、i18n 中英文案
- 测试：notification +17（`EmailSenderTest` 8、`SlackSenderTest` 6、`WebhookDispatcherTest` 3）

#### B3 公开分享页 + iframe embed

- **迁移 V63**（含持久化变更说明书）：新建 `lumina_agent_share`（share_token 唯一、agent_id/tenant_id、name、welcome_message、
  enabled、expires_at、created_by、逻辑删除）；无种子/权限变更（管理复用 `agent:update`）
- **管理端** `AgentShareController`（`/api/v1/agents/{agentId}/shares`，`agent:update`）：列表、创建（令牌 32 字节 SecureRandom
  base64url 43 字符）、更新（启停/过期时间，`clearExpiresAt` 可清空）、删除、重置令牌；写操作 `@Audit module=agent_share`
- **公开端** `PublicShareController`（`/api/v1/public/shares`，无权限注解，加入 `ControllerPermissionTest.EXEMPT`）：
  `GET /{token}` 展示信息（不暴露内部 ID/配置/工具）、`POST /{token}/chat` SSE（响应头 `X-Conversation-Id`）；
  安全模型：跳过租户插件按 token 查询后显式校验租户、Agent 启用且 `ACTIVE`、分享启用/未过期、租户状态可用；
  匿名上下文（`userId=null`、角色 `PUBLIC`、无权限）；**强制 PLAN 会话模式**；只下发 `FINAL`/`ERROR` 分片；
  匿名会话 `user_id=NULL` 且只能续聊同一 Agent 的匿名会话；按 分享+IP 限频（`lumina.share.rate-limit-per-minute`，默认 20）
- **接入**：standalone 与 gateway 白名单加入 `/api/v1/public/shares/**`；`nacos-config/lumina-gateway.yaml` 新增
  `lumina-agent-public-share-route`（`/api/v1/public/**`）；`WebMvcConfig` CORS 暴露 `X-Conversation-Id` 响应头
- **前端**：公开页 `/share/:token`、嵌入页 `/embed/:token`（`basicRoutes`，`requiresAuth: false`，`permissions.test.ts`
  的 `intentionallyOpen` 写明理由）；`public-share.ts` 匿名 API（不用带登录拦截器的 axios、不自动重试、
  `PublicShareHttpError`）、`views/share/public-share.vue`（欢迎语、多轮、流式、新对话、失效态）；Agent 详情页新增
  "公开分享"面板 `AgentSharePanel.vue`（列表/复制链接/iframe 嵌入代码弹窗/新建编辑/启停/重置令牌/删除）；
  `nginx.conf` 为 `/embed/` 单独设置 `Content-Security-Policy: frame-ancestors *`（其它页面保持 `X-Frame-Options: SAMEORIGIN`）
- 测试：business-agent +24（`AgentShareServiceImplTest` 10、`PublicShareServiceImplTest` 14），前端 +19
  （API 5、`public-share` 视图 5、`AgentSharePanel` 7 及路由权限清单）

#### D5 Agent 身份与注册表

- **迁移 V64**（含持久化变更说明书）：`lumina_agent` 新增 owner_user_id / purpose / permission_scope / lifecycle_status /
  lifecycle_reason / registered_at（存量默认 `ACTIVE`，`registered_at` 回填 create_time）；`lumina_audit_log` 新增 `agent_id`；
  新建 `lumina_agent_credential`（短期可撤销凭据，SHA-256 唯一索引）
- **生命周期**：`Agent.changeLifecycle` / `ensureExecutable` 领域方法实现状态机
  `DRAFT→ACTIVE/RETIRED`、`ACTIVE→SUSPENDED/RETIRED`、`SUSPENDED→ACTIVE/RETIRED`、`RETIRED` 终态；
  `buildExecutionConfig` 统一强制（同步/流式/多模态/异步/触发器/工作流），DRAFT/SUSPENDED/RETIRED 分别返回
  `errCode` 20012/20013/20014，非法转换 20015；转为 SUSPENDED/RETIRED 时撤销全部凭据并清缓存
- **权限范围**：`permission_scope` 非空时工具集与白名单取交集（`buildExecutionConfig`），空=不额外限制
- **管理接口** `AgentIdentityController`：`GET/PUT /api/v1/agents/{agentId}/identity`（`agent:list`/`agent:update`）、
  `GET/POST /api/v1/agents/{agentId}/credentials`、`POST /api/v1/agents/{agentId}/credentials/{credentialId}/revoke`
  （`agent:update`，统一 `@Audit module=agent_identity`）；负责人校验同租户用户；新建 Agent 默认负责人=创建人
- **短期凭据**：`sk-agent-<32 位 Base62>`（明文只返回一次，DB 存 SHA-256 + 前缀）；TTL 60~86400s（默认 3600）；
  scope 仅 `agent:execute`；`ApiTokenServiceImpl.validateToken` 哈希未命中时回源 JOIN `lumina_agent` 校验（**不缓存**，
  撤销/过期/停用/暂停/退役立即生效）；返回独立主体（`agentId` 非空、`userId` 为空、角色 `AGENT_CLIENT`）；
  网关与单体过滤器注入 `X-Agent-Id`，`BaseContext` 新增 AGENT_ID（审计归因，注册 `AgentIdThreadLocalAccessor` 传播）
  与 CALLER_AGENT_ID（最小权限边界：Agent 凭据只能调用自身绑定的 Agent，跨 Agent 调用 403）；
  `PermissionCheckInterceptor` 接受 `userId==null && agentId!=null` 的已认证主体
- **按 Agent 归因审计**：`AuditEvent` / `AuditLogDO` / `AuditLogVO` 增加 `agentId`，`AuditAspect` 读取 `BaseContext.getAgentId()`；
  `GET /api/v1/audit-logs?agentId=` 过滤；前端审计页新增 Agent 列与 Agent ID 过滤
- **前端**：Agent 详情页"Agent 身份"面板 `AgentIdentityPanel.vue`（身份/生命周期/负责人/用途/权限范围、生命周期操作带原因提示、
  凭据列表、签发一次性明文弹窗、撤销）+ `agent-identity.ts` + 中英文 i18n；`agent.identity` 等 60+ 文案
- **WAG 形状说明**：设计文档给出与 WAG（工作负载独立身份/短期凭据/受限 scope）的对应关系与刻意差异（不实现 OAuth 交换端点，
  不绑定个人草案；撤销能力超出草案）
- 测试：business-agent +24（`AgentLifecycleTest` 9、`AgentIdentityServiceImplTest` 8、`AgentCredentialServiceImplTest` 7），
  base +8（`ApiTokenServiceImplAgentCredentialTest`），gateway +1、standalone +1、framework +1（agentId 传播），前端 +8
- 设计文档：`docs/zh/design/D5-Agent身份与注册表设计方案.md`

#### Q1 验收记录（单体模式真实进程，18:02–18:05）

- 迁移 V63/V64 启动自动执行成功；`GET /api/v1/agents/{id}/identity` 返回默认 ACTIVE/registeredAt/owner=创建人；PUT 身份成功
  （负责人不属于当前租户 400）；签发凭据 → `/v1/models` 200、`/v1/chat/completions` 调用其它 Agent 返回 403
  "Agent 凭据只能调用自身绑定的 Agent"、调用自身进入执行管线（无 LLM Key 返回 500 并写审计）；凭据列表不含明文
- 公开分享：创建成功（中文名/欢迎语/过期时间），匿名 `GET /api/v1/public/shares/{token}` 返回展示信息；匿名 `POST .../chat` 返回
  `X-Conversation-Id` 且仅 `ERROR` 分片（无 LLM Key）；带 `conversationId` 续聊复用同一会话；停用 Agent 后凭据 `/v1/models` 401、
  执行 403 `errCode=20013`、公开分享 `errCode=20071`、活跃凭据数变 0；重新激活后旧凭据仍 401（已撤销），新凭据可用，显式撤销后
  立即 401；scope 超限 `errCode=20081`、TTL 越界 400；分享停用返回 20071，清空过期时间 `expiresAt=null`，重置令牌后旧 token
  20070/新 token 200；退役 Agent 执行 403 `errCode=20014`，退役后恢复 400 `errCode=20015`
- AG-UI：`POST /api/v1/agents/{id}/agui/run` 返回 SSE：`data:{"type":"RUN_STARTED",...}` → `data:{"type":"RUN_ERROR",...}`
  （无 LLM Key 场景）；审计按 `agentId` 查到 4 条归因记录（公开分享 `public-share#1`、用户执行 `admin`、Agent 凭据执行
  Agent 名称）
- WEBHOOK：EMAIL 渠道创建成功（url=邮箱），非法邮箱被参数校验拒绝并提示
- 数据清理：smoke Agent/凭据/分享/会话/审计/Webhook 与 Redis 限频键全部清除，验证无残留

#### Q1 真实模型验收记录（单体模式真实进程，2026-12-22 10:10–10:20）

模型 `deepseek-v4.1-flash-1214`（OpenAI 兼容，取最便宜的 flash 档），模型 Key 仅经环境变量传入、不落仓库/库/日志：

- 主聊天流（`/execute/stream`，PLAN，带只读工具）：`REASONING_CHUNK`（思考增量）→ `TOOL_CALL_START` → `TOOL_CALL_ARGS` →
  `TOOL_CALL_END` → `TOOL_RESULT_CHUNK` → `TOOL_RESULT` → `TEXT_CHUNK`（回答增量）→ `FINAL`（`last=true`，tokenUsage 1123）；
  思考、工具调用、正文、终态各出现一次，无重复
- Plan-Execute 流（5 个子任务）：计划列表 → 每个子任务 `ACTING_CHUNK` 进度 + 思考 + 叙述 + 33 组工具调用生命周期
  （START/ARGS/END/RESULT 计数一致）+ `FINAL`（last=true），汇总 `FINAL`；每段终态与其增量一致
- AG-UI（`/agui/run`）：`RUN_STARTED → TOOL_CALL_START → TOOL_CALL_ARGS → TOOL_CALL_END → TOOL_CALL_RESULT →
  TEXT_MESSAGE_START → TEXT_MESSAGE_CONTENT → TEXT_MESSAGE_END → RUN_FINISHED`，最终回答只出现一次、类型正确
- OpenAI 兼容（`sk-agent-` 凭据调用自身 Agent，`stream=true`）：`content` 一个终态增量 + `finish_reason=stop` + `[DONE]`，
  无重复的 `reasoning_content`；凭据随后撤销（200）
- 公开分享（匿名，两轮）：首轮仅 `FINAL` 分片 + `X-Conversation-Id`，带 `conversationId` 续聊上下文生效（540 → 691 tokens）；
  会话 `user_id=NULL`，消息落库带 token 用量
- 审计：AG-UI 执行与 Agent 凭据执行、公开分享执行均带 `agent_id` 归因（凭据主体 `user_id=NULL`、用户名为 Agent 名称）
- 数据清理：smoke Agent ×2、凭据、分享、会话与消息、工具用量、Trace、审计记录全部清除，Redis 无残留，临时文件（含 Key）已删除

#### 汇总

- 后端全量回归：1609 项通过（14 跳过，0 失败；Q1 初版 1589 + A1 加固 20），前端 272 项通过（29 文件），`vue-tsc --noEmit` 与 `pnpm build` 通过

### 路线图 Q2：供给方定位（A2 / B4）

#### 安全修复：API Token 的 scope 不能超过属主权限

- **问题**：`ApiTokenServiceImpl.createToken` 把 DTO 里的 `scopes` 原样落库、校验时原样下发——任何能建 Token 的用户都能给自己签任意
  scope。此前 sk- 令牌只被 `/v1/**` 认可（只看 `agent:execute`），影响面有限；MCP 服务端把 `workflow:execute` 等更多权限带到 sk- 面之后，
  这个缺口就成了提权路径
- **签发**：scope 去空白、去重，逐项校验不超过创建者自己的权限（`BaseContext.hasPermission`，支持通配），否则 403
  `API_TOKEN_SCOPE_EXCEEDS_OWNER`（`errCode=1008`）并列出超出的项
- **校验**：每次校验（含缓存命中）都与属主当前权限取交集——`UserIdentityService.currentPermissions`（优先身份快照，无快照回源数据库，
  超级管理员折叠为 `*`）。缓存里始终保存 Token 自身申请的 scope；属主权限被收回则 Token 立即失去对应 scope，不等 5 分钟缓存过期；
  属主重新获得权限后自动恢复。Agent 凭据不走属主收敛（scope 由凭据签发规则约束）
- **存量 Token**：升级前签发、超出属主权限的不会沿用，也不会整体作废——收敛为交集（可能为空）
- 测试：base +13（`ApiTokenServiceImplScopeTest` 13）、`UserIdentityServiceImplTest` +5

#### 依赖对齐：MCP SDK 0.11.3 → 0.17.0

- **原因**：AgentScope 2.0.0 自己声明 `json-schema-validator 2.0.0`（`ToolValidator` 用 2.x API），MCP SDK 0.11.3 的服务端路径依赖
  1.5.7（`SpecVersion$VersionFlag`）——同一类路径上二者只能活一个：服务端 Bean 构造时 `NoClassDefFoundError`；把 networknt 钉回 1.x
  会打断 AgentScope 的工具参数校验（核心执行路径）。对齐到 AgentScope 声明的 0.17.0 后冲突消失（`mcp-json-jackson2` → networknt 2.0.0）
- **差异**：客户端仅 `StdioClientTransport` 构造器改为 `(ServerParameters, McpJsonMapper)`；服务端 `McpTransportContext` 迁到
  `io.modelcontextprotocol.common` 且不可变、`Tool.builder().inputSchema(..)` 接收 `JsonSchema` 记录、传输构建器用 `jsonMapper(McpJsonMapper)`
- 这是修正现状类路径的不一致，不是路线图里的依赖升级窗口（AgentScope 2.1 / MCP SDK 2.x / A2A 1.0），后者仍按原触发条件评估

#### A2 MCP 服务端化（Lumina 作为 MCP Server）

- **端点** `POST /mcp`（`lumina.mcp.server.*`，默认开启）：Streamable HTTP **无状态**（SDK `HttpServletStatelessServerTransport`）——
  网关后多实例轮询不需要粘性会话、每个请求独立认证、服务端不保留会话状态；`GET /mcp` 返回 405（无服务端主动通知）。
  工具在请求线程内联执行，`BaseContext`（租户隔离 / 权限）在调用期间始终有效；JSON 走应用统一的 `ObjectMapper`
- **守卫** `McpGuardFilter`（原生 Servlet 不经过 MVC 拦截器链，SDK 传输自身不认证、不校验 Origin）：方法白名单（`OPTIONS` 405）、
  `allowed-origins`（带 `Origin` 必须命中，403）、`allowed-hosts`、网关信任（复用 `GatewayTrustInterceptor.isTrusted`，伪造身份头 401）、
  认证（`TenantIsolationInterceptor.populateContext` 恢复上下文并固化为 `McpCaller`，匿名 401 JSON-RPC `-32001`）
- **响应护栏** `McpTransportShieldFilter`：SDK 0.17.0 在处理失败时把 `McpError` 异常对象连同 `stackTrace` 序列化给客户端（500），
  对未声明能力的方法也是这条路径。护栏缓冲响应并只改写这类报文：未支持方法 → 200 + `-32601 Method not found`；其它服务端失败 →
  500 + `-32603`（只带查日志用的 reference）；请求格式问题 → 保留 4xx + `-32600`
- **工具目录** `McpToolCatalog` / `LuminaMcpTool`（6 个）：

  | 工具 | 权限（任一） | 注解 | 审计 |
  |---|---|---|---|
  | `lumina_list_agents` | `agent:list` / `agent:execute` | 只读 | 否 |
  | `lumina_execute_agent` | `agent:execute` | 非只读、开放世界 | 是 |
  | `lumina_list_workflows` | `workflow:list` / `workflow:execute` | 只读 | 否 |
  | `lumina_run_workflow` | `workflow:execute` | 非只读、destructiveHint | 是 |
  | `lumina_search_knowledge` | `knowledge:list` | 只读 | 否 |
  | `lumina_list_skills` | `skill:list` | 只读 | 否 |

  发现类工具同时接受执行权限（与 `/v1/models` 口径一致，默认 scope 的 Token 才能用起来）；权限按 OR 校验，注解与
  `ReadOnlyToolClassifier` 同语义；参数按声明的 Schema 做结构校验（未声明 / 缺失必填在进工具前拦下，Schema 装配期解析）；
  未预期异常的 message 不下发（只给 reference）；会改变状态的工具无论成败都写审计（`module=mcp_server`，权限拒绝同样记录，
  Agent 凭据按 `agentId` 归因）；会话模式只开放 PLAN / BUILD；Agent 凭据不能调用 `lumina_execute_agent`（恒为自执行）
- **网关 / 单体**：`ApiTokenAuthGlobalFilter.isOpenApiPath` 覆盖 `/mcp`（`/mcpx` 这类前缀相似路径不算）；`nacos-config/lumina-gateway.yaml`
  新增路由 `lumina-agent-mcp-server-route`、JWT 白名单 `/mcp`（网关模式 `/mcp` 只接受 sk- Token）；`GatewayTrustInterceptor.isTrusted` /
  `TenantIsolationInterceptor.populateContext` 抽为可复用入口；配置块与 `.env.example` / `.env.standalone.example` /
  `nacos-config/README.md` / `docs/zh/deployment/配置说明.md` 说明；冒烟脚本 `scripts/mcp/mcp_server_smoke.sh`
- 测试：business-agent +59（守卫 8、协议级 10、工具目录 17、六个工具 20、工具定义对账 4），对账测试 +2（网关路由覆盖 `/mcp`、
  MCP 工具权限码存在性），gateway +5，客户端回归 40；设计文档 `docs/zh/design/A2-MCP服务端化设计方案.md`

#### A2 验收记录（单体模式真实进程，2026-12-22 11:27–11:40）

模型同 Q1（`deepseek-v4.1-flash-1214`，Key 仅经环境变量传入）。`scripts/mcp/mcp_server_smoke.sh` 47 项全部通过：

- sk- Token 经 `StandaloneJwtFilter` 进入 `/mcp`：`initialize`（`serverInfo=lumina`、tools 能力）/ `tools/list`（6 个工具）/
  `tools/call` 正常；`lumina_execute_agent` 经真实模型约 1s 返回 `pong`（1512 tokens，用量入 `lumina_agent_trace`）
- 权限：默认 scope（`agent:execute`）可发现 Agent、不能跑工作流（`isError` + "Permission denied"）；仅 `agent:list` 的 Token 能列不能执行；
  未声明参数被拒（"Unknown argument(s)"）
- 负向：匿名 401、外来 Origin 403、GET 405、畸形 JSON 400（`-32600`）、未支持方法 200（`-32601`，无堆栈）、吊销后 401
- 审计：`module=mcp_server` 记录 3 次拒绝（含权限不足的原因）+ 1 次成功执行，只读工具不写
- 自环：Lumina 自己的 MCP 客户端（SDK 0.17.0 streamable-http，运行时注册 `lumina-self`）从 Lumina 服务端拉到 6 个工具
- 数据清理：冒烟创建的 API Token、Trace、审计行全部清除
- 后端全量回归：1693 项通过（14 跳过，0 失败；Q1 1609 + 本次 84）

#### B4 入站 Webhook 触发器

- **触发器增加 `WEBHOOK` 类型**（V65：`lumina_agent_trigger` 增加 `trigger_type` / `webhook_token` / `webhook_secret_enc` / `payload_template`，
  `cron_expr` 改为可空；存量触发器全部按 CRON 处理，poller 只扫 CRON）。外部系统（CI、监控告警、ERP、工单）签名回调
  `POST /api/v1/public/webhooks/triggers/{token}` 即提交一次 Agent 任务，受理即返回 `taskUuid`，执行走异步任务同一条管线
- **签名协议**：三个头——`X-Lumina-Timestamp`（Unix 秒，±5 分钟）、`X-Lumina-Nonce`（每次唯一，8–128 位）、
  `X-Lumina-Signature: sha256=HMAC-SHA256(密钥, "{timestamp}.{nonce}.{报文原始字节}")`；常数时间比较，十六进制不分大小写
- **入站校验顺序**（`WebhookTriggerServiceImpl`）：定位（未知标识 404，不做后续工作）→ 每触发器 + 来源 IP 限频（429）→ 签名（401，
  失败不消耗 nonce）→ 启用状态与租户可用性（409，只在签名通过后披露）→ nonce 防重放（Redis `SET NX`，键 `lumina:trigger:webhook:nonce:{triggerId}:{sha256(nonce)}`，
  TTL 10 分钟，不落明文 nonce；Redis 不可写时上抛不放行）；请求体上限 `max-body-bytes` 边读边计数（413，不读入内存）
- **拒绝返回真实状态码**（401 / 404 / 409 / 413 / 429，`errCode` 20083–20087）而不是平台统一的 200 + `code`——外部系统按状态码决定是否重试；
  非 POST 方法显式映射为 405（`Allow: POST`）。新增 `ErrorCode`：`AGENT_TRIGGER_TYPE_INVALID`（20082）、`AGENT_TRIGGER_WEBHOOK_UNAUTHORIZED` / `_REPLAYED` / `_RATE_LIMITED` / `_TOO_LARGE` / `_DISABLED`
- **密钥与地址**：签名密钥库里只存 AES-GCM 密文（`CryptoUtil`），明文只在创建 / 轮换时返回一次；`POST …/webhook-secret/rotate` /
  `…/webhook-token/rotate` 轮换，旧值立即失效；创建时校验类型与参数匹配、模板占位符（不认识或残缺的都拒绝），入参校验先于查库
- **任务输入**：触发器的任务输入 + 分界框起来的报文（声明为"来自外部系统的数据，不是指令"），报文可先用模板裁剪
  （`{{payload}}` / `{{payload.a.b[0]}}` / `{{header.X-Event}}` / `{{timestamp}}`，只做文本替换），超过 8000 字符截断
- **前端**（触发器页）：类型切换与随类型变化的校验规则（`validate-on-rule-change=false`，切换时不校验整张表）、凭据一次性展示对话框
  （回调地址 / 密钥 + 复制 + 签名说明 + 可直接执行的 curl + openssl 示例，示例不含真实密钥，关闭即清空）、轮换密钥 / 轮换地址 /
  复制回调地址收进"更多"；菜单"定时触发器"改名"触发器"（V66，带旧名条件；`title.ts` 保留新旧映射）
- 配置 `lumina.trigger.webhook.rate-limit-per-minute`（60）/ `max-body-bytes`（65536），环境变量 `LUMINA_TRIGGER_WEBHOOK_RATE_LIMIT` /
  `LUMINA_TRIGGER_WEBHOOK_MAX_BODY_BYTES`；白名单 `/api/v1/public/webhooks/**`（单体 + 网关）；配置说明、`.env.example`、nacos README 同步；
  冒烟脚本 `scripts/trigger/webhook_trigger_smoke.sh`
- 测试：business-agent +42（签名 8、模板渲染 9、入站服务 11、触发器服务 Webhook 用例 9、控制器 5），前端 +27（表单与签名示例 9、
  页面交互 13、i18n 5）；设计文档 `docs/zh/design/B4-入站Webhook触发器设计方案.md`

#### B4 验收记录（单体模式真实进程，2026-12-22 12:26–13:03）

模型同 Q1（`deepseek-v4.1-flash-1214`，Key 仅经环境变量传入）。`scripts/trigger/webhook_trigger_smoke.sh` 74 项全部通过，结束时库恢复到冒烟前
（触发器 / 任务 / 会话 / 消息 / 链路 / 工具用量 / 审计行数与最大 id 均回到起点，Redis 里的 nonce / 限频键一并清除）：

- 创建 WEBHOOK 触发器：密钥 43 字符、库里只有密文；详情与列表都不带密钥；类型与参数不匹配、模板里不认识的占位符被拒；
  对 CRON 触发器轮换被拒
- 签名调用：**界面凭据对话框里给出的 curl + openssl 示例原样执行**即被受理；任务经真实模型完成（约两千余 tokens），任务输入里是模板渲染结果
  （`事件 deploy，ok=true`）+ 分界框 + 触发器的任务输入，`trigger_id` 回链，触发器 `last_status=SUCCESS`
- Redis：nonce 键按触发器隔离、只存 sha256、TTL 600s
- 负向：重放 409（20084）、过期 / 未来时间戳 401、错密钥 401、篡改报文 401、缺 nonce 头 401、nonce 过短 401、畸形签名 401、
  完全不带签名头 401；大写十六进制签名 200；未知标识 404；GET / DELETE 405；暂停后真签名 409（20087）、伪造签名仍是 401；
  70KB 报文 413（20086）；一分钟内第 61 次 429（20085）
- 轮换：轮换密钥后旧密钥 401、新密钥 200，库里是轮换后密钥的密文；轮换地址后旧地址 404、新地址 200
- 落库与审计：6 次受理对应 6 行任务、6 行 `agent_trigger / EXECUTE` 审计
- 前端：浏览器目检亮 / 暗两套主题下的列表（类型标签、回调地址、操作列不换行不截断）、创建对话框、凭据对话框、轮换确认；
  目检中修了两处——切换类型时整张表被立即校验（`validate-on-rule-change`）、加列后表格超出容器
- 后端全量回归：1721 项通过（14 跳过，0 失败）；前端 299 项通过，`vue-tsc` 与 `vite build` 通过

#### Q2 加固：内部 LLM 调用收编（影子直连清零）+ 记忆权限越权面核对

- **内部 LLM 调用薄通道** `InternalLlmClient`（`io.lumina.agent.service.support`）：五处影子直连（`ContextSummarizerImpl` /
  `ReflectiveMemoryServiceImpl` / `ComplexityModelRouter` / `MemoryCompactionJob` / `LlmJudgeScorer`）此前各自
  `new ReActAgent().call().block()`、各自解析 API Key，绕过熔断 / 预算 / Trace / token 计量；现在统一走薄通道：模型由
  `ChatModelFactory` 创建（调用方可覆盖模型 / 温度 / maxTokens），经 `LlmResilienceWrapper`（与 Agent 执行共用同一个熔断器）
  重试与熔断，有归属 Agent 时先 `BudgetService.checkBudget`（预算耗尽与前台一样拒绝），每次调用落一行
  `agent_type=INTERNAL_LLM`、`agent_name=internal_llm:<purpose>` 的 Trace（含 token 与耗时；`TraceCollector.saveStandalone`
  不碰调用线程的 ThreadLocal，不会覆盖正在进行的执行 Trace），指标 `agent.internal.llm.calls{purpose,result}` /
  `agent.internal.llm.tokens{purpose,kind}`；失败上抛、由调用方降级（摘要放弃 / 记忆跳过 / 路由回退默认模型 / 评分回退包含评分）。
  business-agent 主代码里只剩这一处 `ReActAgent`
- **Trace 租户归属修复**（收编时暴露）：`AgentTraceSink` 原先在异步落库线程读 `BaseContext`（为空），所有 Trace 的 `tenant_id`
  都落成 0、`create_by` 为 null（多租户下 Trace 列表按租户过滤查不到）→ 改为取启动线程捕获在 `TraceContext` 上的租户 / 发起人
  （`TraceCollector.startTrace` 一并补 `createBy` 捕获）
- **记忆权限越权面核对**：结论——长期记忆 / 反思记忆 / 记忆整理产物都按 `(user_id, agent_id)` 归属存储与读取
  （`getLongTermMemories` 只查当前登录用户，管理接口按 `user_id` 校验属主，注入引擎时取 `BaseContext.getUserId()`）；匿名入口
  （公开分享、IM 未绑定用户）`userId` 为空 → 不注入、不提取；租户隔离由租户插件在读写两侧强制；冷启记忆按会话 UUID 加载且入口
  已做会话属主校验——不存在跨用户 / 跨租户读取面。核对中发现并修复两个真问题：① 反思记忆异步提取线程没有 `BaseContext`，
  记忆的 `tenant_id` 恒写 0（多租户下租户用户读不到自己的反思记忆）→ `triggerReflectiveMemory` 在调用线程快照 `LoginContext`，
  worker 线程装上、用完清理（预算检查与 Trace 归属同样受益）；② 记忆整理作业对匿名会话（`user_id` 为空）也会提炼并试图插入
  （撞 `NOT NULL` 失败，每次运行重复消耗一次 LLM）→ 候选查询排除 `user_id IS NULL`，`compactConversation` 再加一道防御跳过
- 测试：新增 `InternalLlmClientTest` 9、`TraceCollectorTest` 2（agent-core）、`AgentTraceSinkTest` 3；更新
  `ContextSummarizerImplTest` 5、`ReflectiveMemoryServiceImplTest` 9、`MemoryCompactionJobTest` 14、`EvaluationScorerTest` 10、
  `AgentServiceImplTest` 19；设计文档 `docs/zh/design/Q2-内部LLM收编与记忆权限核对设计方案.md`

#### Q2 加固验收记录

- 后端全量回归：1933 项运行（14 跳过，0 失败，0 错误）；前端无改动（338 项仍通过）
- 真实进程验证（单体模式，真实模型 `deepseek-v4.1-flash-1214`，Key 仅经环境变量传入；开 `model-routing.enabled=true` 与
  `REFLECTIVE_MEMORY_ENABLED=true`）：同步执行一次带会话的对话后，`lumina_agent_trace` 出现 `agent_type=INTERNAL_LLM` 的
  `internal_llm:complexity-router`（145/24/169 tokens）与 `internal_llm:reflective-memory`（406/162/568 tokens）两行，
  `agent_id=1`、`conversation_uuid` 为本次会话、`create_by=1`（此前异步落库恒为 null）、状态 SUCCESS；反思记忆产出 4 条
  `memory_type=fact` 记录（`user_id=1 / agent_id=1 / tenant_id=0`）；主执行 Trace 的 `create_by` 也由 null 变为 1。
  结束时清理本次产生的 Trace / 记忆 / 会话 / 消息 / 审计 / 任务行与 Redis 键，库恢复到验证前
- 无前端改动（本次不涉及界面）

### 路线图 B5：入站通道（钉钉 / 企业微信 / 飞书对话入口）——已实现，按 2026-12-22 决定移出 Q2、放到最后（真机联调待真实 IM 凭据）

#### B5 入站通道（钉钉 / 企业微信 / 飞书对话入口）

- **通道抽象（`io.lumina.agent.channel`）**：`InboundChannel` SPI（`type / requiredSecretKeys / optionalSecretKeys / validateSecrets /
  parse / ack / send / verify / maxMessageChars`）+ `InboundChannelRegistry`；三个适配器：
  - `DingTalkChannel`：`timestamp`（±1 小时）+ `sign = Base64(HMAC-SHA256(appSecret, timestamp + "\n" + appSecret))` 验签；只收 `text`，
    群聊必须 `isInAtList`；用 `sessionWebhook` 主动发 markdown（回复地址限定 `https://*.dingtalk.com`，不跟随重定向）；
    "验证凭据"调 `oauth2/accessToken`
  - `WeComChannel`：`msg_signature = sha1(sort(token, timestamp, nonce, encrypt))`；GET `echostr` 地址验证；POST 支持 XML（`<Encrypt>`）
    与 JSON（`encrypt`）载体，AES-256-CBC + 32 字节分组 PKCS#7 解密并校验 `receiveid == corpId`（明文 XML 解析关 DTD / 外部实体）；
    `message/send` 发 markdown（access_token 按 `sha256(corpId\nsecret)` 缓存）；应答纯文本 `success`
  - `FeishuChannel`：事件 v2 `im.message.receive_v1`，`header.token` 校验、`encrypt` 体解密（AES-256-CBC，密钥 SHA-256(encryptKey)）、
    `X-Lark-Signature` 校验；`url_verification` 回 `challenge`；群聊必须 @ 机器人并去掉 `@_user_N` 占位；
    `im/v1/messages/{id}/reply` 回 `interactive` 卡片（失败退回按 `chat_id` 发文本）；`baseUrl` 只接受飞书 / Lark 官方域名
  - 三个适配器共用 `ChannelHttp`（JDK HttpClient，连接 5s / 请求 15s、不跟随重定向）与 `ChannelTokenStore`（平台 token 经
    `RedisCacheManager` 共享缓存，Redis 不可用时降级直取）；token 失效类错误码清缓存重试一次
- **公开回调** `GET|POST /api/v1/public/channels/{type}/{token}`（`ChannelCallbackController`，白名单 `/api/v1/public/channels/**`）：
  定位（未知或类型不符 404）→ 验签解密（失败 401，详细原因只进日志）→ 启用状态与租户可用性（409，验签之后才看）→ 握手验证原样应答 /
  无需处理按成功应答 / 去重后入队并立即应答；拒绝返回真实 HTTP 状态码（非 GET/POST 显式 405），请求体超限 400 不读入内存；
  应答体按 UTF-8 字节写出（企微要纯文本 `success`、飞书要 JSON）
- **调度**（`InboundMessageDispatcherImpl`）：回调线程只去重（`lumina:channel:seen:*`，600s）与入队，处理在独立线程池
  `channelExecutor`（队列 0 + AbortPolicy，满了直接拒并回"稍后重试"）；同一发送者串行；顺序：每通道每用户限频（超限丢弃、只在刚好超限
  那一条提示一次）→ 指令（帮助 / 绑定 / 解绑 / 新对话，忽略大小写与句尾标点）→ 身份解析（绑定用户用本人身份与通道会话模式；未绑定按
  `allow_unbound` 匿名并强制 PLAN，否则回绑定指引）→ 会话映射（超时 / 属主变更新开一轮；私聊新开一轮先发欢迎语）→
  `executeAgentStream` 只取 FINAL / ERROR 分片（`TOOL_APPROVAL_REQUIRED` 提示一次）→ 按平台上限分片主动回复；业务异常换算成友好提示；
  每条被调度的消息写 `inbound_channel / EXECUTE / requestMethod=IM` 审计（不记内容），指标 `agent.channel.message / process / callback`
- **身份绑定**：一次性绑定码（`XXXX-XXXX`，40 bit，Redis 600s，值绑定到签发人 + 租户，消费即删；输错按发送者计数 5 次锁定）；
  `POST /api/v1/channels/bindings/{channelId}/bind-code`（`agent:execute`，普通用户自助）；绑定 / 解绑同时作废该发送者的会话映射；
  解绑渠道三条：IM 指令、管理员、用户自助；绑定用户身份优先取登录态快照、缺失或跨租户回源数据库，停用 / 不存在拒绝
- **数据模型（V67）**：`lumina_inbound_channel`（凭据 AES-GCM 密文 `secrets_enc`，`callback_token` 唯一）、`lumina_channel_identity`
  （`(channel_id, platform_user_id)` 唯一）、`lumina_channel_conversation`（`(channel_id, platform_chat_id, platform_user_id)` 唯一）；
  权限种子 `agent:channel`（菜单"通道"，授 SUPER_ADMIN 与 TENANT_ADMIN）
- **管理接口** `InboundChannelController`（`/api/v1/agents/channels`，`agent:channel`，`@Audit(module="inbound_channel")`）：
  创建 / 分页 / 详情 / 更新（类型不可改；secrets 传了就整体替换）/ 删除（级联清绑定与映射）/ 轮换回调地址 / 验证凭据 / 绑定分页 / 解绑 /
  会话分页；`ChannelBindingController`（`/api/v1/channels/bindings`，`agent:execute`）：可绑定通道、我的绑定、签发绑定码、解绑我的。
  凭据明文任何响应都不回显（只给 `secretKeys`）；新增 `ErrorCode` `CHANNEL_*`（20088–20095）
- **前端**：通道管理页（`/agent/channels`，菜单"通道"：列表 / 新建编辑（凭据不回显、全部留空保持原值、填任一则整体替换）/
  回调地址与平台配置步骤对话框 / 验证凭据 / 轮换地址 / 启停 / 账号绑定与会话记录弹窗）；个人中心新增"IM 账号绑定"页签
  （`ChannelBindingPanel`：可绑定通道、绑定状态、一次性绑定码、解绑）；i18n 中英文案（`channel.*`、`binding.*`、`menu.channel`、`profile.imBinding`）
- 配置 `lumina.channel.*`（限频 / 请求体上限 / 去重窗口 / 绑定码 TTL 与尝试上限 / 消息上限 / 线程池），环境变量 `LUMINA_CHANNEL_*`；
  网关新增 `lumina-agent-channel-binding-route`（`/api/v1/channels/**`）；配置说明、`.env.example`、`.env.standalone.example`、nacos README 同步；
  冒烟脚本 `scripts/channel/channel_smoke.sh`
- **两个排查出来的坑**：① 通道线程池 Bean 的声明类型须保持 `Executor`——声明成 `ThreadPoolTaskExecutor` 时 Spring Boot 不再创建
  `applicationTaskExecutor`，Flowable 流程引擎按名强依赖它导致应用起不来（集成测试暴露）；② Lombok `@Data` 实体不要手写
  `isXxx()` 与字段 getter 同名（`isEnabled()` 撞 `getEnabled()`），MyBatis 反射抛 "ambiguous getter" 导致插入全失败（真进程冒烟暴露），
  新增 `ChannelEntityMappingTest` 用 MyBatis `Reflector` 守护；另修复绑定用户的指令（如解绑）审计归属落到匿名上下文的问题
- 测试：business-agent +148（适配器 65，其中 `ChannelCryptoTest` 用企业微信官方文档的签名 / 密文已知答案逐字节比对；调度器 26、
  回调服务 8、回调控制器 6、绑定服务 17、会话映射 8、通道管理 16、实体反射 2），对齐测试 +2 并更新 `ControllerPermissionTest.EXEMPT`
  与网关白名单用例；前端 +39（表单与 DTO 12、通道页 15、绑定面板 4、i18n 8），路由权限用例补 `AgentChannels`；设计文档
  `docs/zh/design/B5-入站通道设计方案.md`

#### B5 验收记录（单体模式真实进程，2026-12-22 16:26–16:28）

模型同 Q1（`deepseek-v4.1-flash-1214`，Key 仅经环境变量传入）。`scripts/channel/channel_smoke.sh` 155 项全部通过（进程带
`LUMINA_CHANNEL_RATE_LIMIT=3`），结束时库与 Redis 恢复到冒烟前（通道 / 绑定 / 映射 / 会话 / 消息 / 链路 / 工具用量 / 审计行数与最大 id
均回到起点，`lumina:channel:*` 键清除；通道流程不产生 `agent_task` 行）：

- 通道管理：创建（凭据加密入库、响应只给键名、`secrets_enc` 不含明文、默认值、43 字符回调标识）；类型非法 / 缺必填凭据 / 未知凭据键 /
  不存在的 Agent 均被拒；列表不回显凭据；"验证凭据"调真钉钉接口返回失败说明且不回显凭据；不带 secrets 更新密文不变
- 钉钉回调（假密钥自签名）：未知地址 404、类型不符 404、PUT 405、缺签名头 / 过期时间戳 / 错签名 / 错时间戳签名 401、未签名的管理接口约定不受影响；
  群聊未 @ / 非文本消息 200 应答但不产生审计；未绑定且不允许匿名 → 拒绝（无会话、审计 `rejected`）；允许匿名 → 真实模型回答并落库
  （匿名会话无属主、用户 + 助手消息、审计 `username=channel#{id}:s2`）；第二条消息复用同一会话（`message_count=2`）；"新对话"删映射；
  "帮助"不建会话；伪造 `sessionWebhook` 域名被白名单拦下（日志"回复地址不在平台域名内"）；限频：3 条放行、第 4 条 `rate_limited` 并打限频日志；
  停用后真签名 409、伪造签名仍 401；轮换凭据旧密钥 401 新密钥 200；轮换地址旧地址 404 新地址 200
- 身份绑定：签发绑定码（格式 / TTL 600）→ "绑定 CODE" 后绑定到签发人、Redis 绑定码被消费；同一绑定码复用不再绑任何人；
  绑定后消息以 `admin` 身份执行（会话 `user_id=1`、审计 `user_id=1 username=admin`）；管理接口能查到绑定（带用户名）与会话映射；
  "解绑"清绑定与会话映射，审计仍归到 `admin`
- 企业微信（现场生成 43 位 aesKey）：`echostr` 地址验证解密回显；加密 XML 与 JSON 两种载体均被解密并走真实模型；错误签名 / 错 token /
  另一个 corpId 的密文均 401；非文本消息 `success` 应答且不产生审计
- 飞书（配置 Encrypt Key）：明文 `url_verification` 回 `challenge`、错 token 401；明文事件与"加密体 + 正确签名头"均被受理并走真实模型；
  坏签名 / 错 encryptKey 密文 401；群聊未 @ 机器人、机器人自己的消息 200 应答且不产生审计
- 落库与审计：`inbound_channel` 的 IM 审计行数与被调度消息数一致（管理动作的审计同模块但 `request_method` 不同，不混入计数）；回复发送失败（假凭据必然失败）
  被吞掉且审计仍记为 `replied`
- **真实模型偶发**：冒烟中一次模型调用卡了 5 分钟才失败（引擎记"流式执行失败"），通道侧仍把错误说明回复出去并记 `replied`——
  通道链路不受影响；冒烟脚本的等待窗口据此调到 300 秒
- 后端全量回归：1908 项运行（14 跳过，0 失败，0 错误）；前端 338 项通过，`vue-tsc` 与 `vite build` 通过
- 前端浏览器目检（亮 / 暗两套主题，1440 视口）：列表 8 列在 1074px 容器内不换行不截断；创建 / 编辑对话框（平台切换、凭据提示、
  编辑态"已配置，留空则不修改"）、回调地址对话框（地址 + 复制 + 平台配置步骤）、验证凭据结果、删除确认、个人中心"IM 账号绑定"
  页签与绑定码对话框均正常。**目检发现并修复**：亮色主题下 `el-button type="primary" plain` 沿用品牌底上的白字，透明底上看不见——
  在 `index.scss` 的 plain 按钮里按类型补回强调色（触发器页凭据对话框的复制按钮一并受益）；目检用的通道已从界面删除，库恢复基线

### 路线图 Q3：数据飞轮 + 工程化（D1 / C2+C5 / D6 / D3）

#### D1 审计导出 + AI 事件视图

- **审计导出 CSV**（`GET /api/v1/audit-logs/export`）：流式写出（`StreamingResponseBody` + 键集分页按 `audit_id` 倒序逐批读，不在内存里拼全量），
  UTF-8 BOM、RFC 4180 转义；描述 / 目标等文本以 `= + - @`（含前导空白）开头时加 `'` 中和，数字与布尔不处理（表格软件公式注入防护）；
  行数上限 `lumina.audit.export.max-rows`（默认 100000），超出只导出最近的 N 行，响应头 `X-Export-Total`（符合条件的总行数）、
  `X-Export-Truncated`、`X-Export-Max-Rows`；时间范围左闭右开、写反拒绝；导出本身是一条审计（`audit_log / EXPORT`）；
  导出在 Servlet 异步线程上写出，登录上下文在请求线程快照、写出线程恢复、结束清理
- **导出权限单独授予**（`system:audit:export`，V68）：不随审计菜单自动获得；只有 `system:audit` 的用户能查、不能导，
  被拒的调用不产生 EXPORT 审计行
- **AI 特有事件视图**：`lumina_audit_log` / `lumina_tool_usage` 增加 `trace_uuid`、`conversation_uuid` 与相应索引（V68）；
  模块目录 `GET /api/v1/audit-logs/modules`（`AuditModules`：每个模块登记"是否 AI 事件"），列表按 `aiEvent`、`traceUuid`、
  `conversationUuid`、操作人、Agent、结果、时间范围筛选；`BaseContext.traceUuid` 经 `TraceUuidThreadLocalAccessor` 接入
  Micrometer 上下文传播，工具调用、审批、工具用量在线程切换后的线程上读得到当前执行的 Trace
- **运行时审计事件**（此前缺失）：模型路由（`model_route / EXECUTE`）、检索证据（`retrieval / EXECUTE`：召回数、最高分、命中文档
  ID 清单，不含检索原文与片段内容）、知识库检索接口、审批发起（`tool_approval / CREATE`）与审批超时（`tool_approval / UPDATE`，
  归到发起这次调用的用户）。agent-core 只定义 `ExecutionAuditPort`，business-agent 适配成 `AuditEvent` 发布；审计失败只记日志。
  **操作人姓名在落库时补齐**：引擎在工作线程上发布的事件只带 `user_id`，`AuditUsernameResolver` 按 ID 取用户名快照
  （校验属于事件租户），查不到或失败只是姓名留空
- **审批台账**：新表 `lumina_tool_approval`（发起人、Agent、Trace、会话、工具、原因、已脱敏的参数预览、截止时间、最终由谁在何时
  批准 / 拒绝 / 超时）；查询 `GET /api/v1/agents/tools/approvals`、`GET /{approvalId}`（权限 `agent:tool-approval`，跨租户 404）
- **前端审计页**：范围（全部 / 仅 AI 事件）、模块（目录分两组）、操作、操作人、Agent、结果、时间范围；带 Trace 的行可跳推理链页
  直达该次执行；审批类行的描述可点开台账详情抽屉；导出按钮受 `system:audit:export` 控制，下载后提示条数，超过上限时提示缩小范围
- **收尾中修掉的三处全站问题**（真实进程 + 浏览器目检发现）：
  - 跨域下读不到下载 / 导出响应头：CORS 只暴露了 `X-Conversation-Id`。单体 `WebMvcConfig` 与网关 `GatewayConfig` 统一暴露
    `X-Conversation-Id`、`Content-Disposition`、`X-Export-Total`、`X-Export-Truncated`、`X-Export-Max-Rows`
  - 下载接口的错误体被当文件：`request.ts` 对 `responseType: 'blob'` 的响应直接放行，条件非法 / 无权限时后端回的 JSON
    被下载成 `.csv` 还提示成功。拦截器先 `readJsonBlob` 识别统一响应体（带数字 `code` 的 JSON）按业务错误处理，HTTP 错误体是
    Blob 时读出服务端说明；技能导出、角色包导出、语音合成等既有下载入口一并受益
  - 全站文字链按钮被渲染成实心块：设计系统给 `primary / success / danger` 按钮设了实心底色 + 边框 + 白字、给 `small` 设了内边距，
    Element 自己的 `.is-link` 规则与它们优先级相同且排在更前——Agent 列表的行操作折成两行、审计页的 Trace 入口把单元格撑破。
    `index.scss` 在类型 / 尺寸规则之后补还原块；暗色下 link / plain 的 primary / danger 文字换浅一档（品牌色当文字用时在卡片底上
    只有约 3:1）
- 测试：新增 `CsvWriterTest` 5、`AuditLogServiceImplTest` 8、`AuditLogControllerTest` 6、`TraceCollectorAuditTest` 9、
  `ToolApprovalLedgerTest` 9、`ExecutionAuditAdapterTest` 2、`AuditLogPersistenceHelperTest` 7、`WebMvcConfigTest` 1、
  `GatewayConfigTest` 2；`AuditLogConsumerTest` 3 → 5；前端 `audit.test.ts` 10、`download.test.ts` 7、
  `locales/audit.test.ts` 3、`request-interceptor.test.ts` 10、`request.test.ts` 12 → 16
- 设计文档：`docs/zh/design/D1-审计导出与AI事件视图设计方案.md`

#### D1 验收记录（单体模式真实进程，2026-12-23 12:11–12:44）

- 冒烟 `scripts/audit/audit_export_smoke.sh`（147 项通过；开 `model-routing.enabled=true`、`LUMINA_TOOL_APPROVAL_TIMEOUT=10`、
  `lumina.audit.export.max-rows=7`）：模块目录（AI 事件 / 平台事件互斥）→ 列表筛选（`aiEvent`、模块、结果、时间范围、分页上限、
  写反的时间范围 400）→ 导出（`text/csv`、附件文件名、BOM、19 列列头、按 `audit_id` 倒序、只写 7 行且 `X-Export-Truncated=true`、
  `X-Export-Total` = 租户可见总数、与列表首行一致、空结果只有列头、写反 400 且不出 CSV；合成 3 行审计验证 `=1+1` → `'=1+1`、
  带前导空格的 `+SUM(...)` 同样中和、含逗号与双引号的文本原样往返）→ 导出权限（只有 `system:audit` 的用户：能查能看目录、
  导出 403 / 12003 且不泄漏 CSV、不留 EXPORT 审计；审批台账接口 403）→ 运行时审计（真实模型：`model_route` 行带 Trace、
  agent / 租户归属、操作人姓名；工具用量带 Trace；知识库检索接口的 `retrieval` 审计；按 Trace 的 AI 事件视图）→ 审批台账
  （真实 `util.httpRequest` 调用：PENDING 行的发起人 / Agent / 会话 / 租户 / 工具 / 参数预览 / 原因 / 截止时刻 = 超时秒数，
  详情与按 Trace 查询，批准后 APPROVED + 决定人 + 决定人的端点审计、无"超时"审计；不答复 → EXPIRED、`tool_approval / UPDATE`
  "超时"审计带 Trace 并归到发起人、过期后决定不再生效；不存在的审批 404）→ 导出审计条数 → 清理后审计 / 台账 / 用量 /
  任务 / 会话 / 消息 / 链路 / 用户 / 角色 / 关联表 / Redis 会话记忆键全部回到基线
- 浏览器目检（`localhost:5173` 开发服务器 → 单体，1440 视口，亮 / 暗两套主题）：审计页筛选一行排开、11 列收在卡片内；切"仅 AI 事件"
  后平台事件消失；导出下载得到 `audit_logs_<时间戳>.csv`（BOM + 列头 + 7 行）并如实提示"共 266 条，超过上限只导出 7 条"；
  Trace 入口跳到推理链页并直达该次执行；审批行的描述打开台账详情抽屉（EXPIRED 行显示"过期时间"）。**目检发现并修复**：
  运行时审计的操作人显示成 `agent #1`（只有 `user_id` 没有用户名 → 落库时补齐）；`link` 按钮是实心色块（见上）；
  方法 / 耗时 / IP 列被截断、末列被裁（重排列宽预算）；换端口后登录 403 是后端 CORS 来源白名单所致（非缺陷，换回默认来源）
- 后端全量回归：1984 项运行（14 跳过，0 失败，0 错误）；前端全量 40 文件 / 372 项通过，`vue-tsc --noEmit` 与 `vite build` 通过

#### C2 会话事件轨迹（SessionEvent 轨迹）

- **事件日志**（agent-core `journal` 包）：每次执行 = 一个 Run（= 一次 Trace），按发生顺序落一条 append-only 的事件流——
  `RUN_STARTED → MODEL_INPUT → MODEL_CALL_FINISHED → TOOL_CALL_STARTED → TOOL_CALL_FINISHED / TOOL_CALL_FAILED → CHECKPOINT → RUN_FINISHED`。
  Turn 是持久的逻辑任务：异步任务 = `taskUuid`，交互式执行 = 自己的 Trace UUID；续跑不产生新的 Turn（`run_no` 递增）。
  术语与语义同上游 `agentscope-durable`（2.1+）对齐，实现自持——现在不直接依赖上游的原因见设计方案第 1、8 节
- **`MODEL_INPUT` 是模型实际收到的消息**（系统提示、记忆注入、检索片段、工具结果原文）：只存与上一次调用不同的后缀
  （`keep` = 公共前缀条数，前缀按内容哈希确认未变，哈希排除随机生成的消息 `id`），工具清单只在变化时带上；
  `MODEL_CALL_FINISHED` 带完整的助手消息（思考块 + 工具调用块）、用量、耗时
- **工具调用的写前日志**：执行前先落 `TOOL_CALL_STARTED`（工具名、入参、所属助手消息），必须等到落盘确认
  （`wal-timeout-ms`，默认 5s）才执行；超时抛 `WriteAheadFailed`，**工具不执行**，模型收到"事件日志不可写，工具调用未执行"。
  可证明只读的工具（`@AgentTool(readOnly = true)`）豁免。任何一次写入失败后，后续非豁免的工具调用一律拒绝、
  Run 标记 `incomplete`（不能用于续跑）——全部 fail-closed
- **写入点在 Tracer SPI**（`LuminaTraceTracer`），业务代码零插桩。**只有主 Agent 被记录**：主 Agent = 引擎经 Reactor Context
  交接 Trace 的那一次调用；经 ThreadLocal 兜底进入的是同一个 Trace 上的其它调用（复杂度路由等内部 LLM、
  PlanAndExecute / MultiAgent 的子 Agent），一律跳过。PlanAndExecute / MultiAgent / 工作流没有事件轨迹（子 Agent 的轨迹在各自的 Trace 里）
- **轨迹还原**（`SessionProjection.derive`）：最近一次 `MODEL_INPUT`（首次为完整输入）+ 其后的助手 / 工具消息。悬空的工具调用
  补一条 `TOOL` 消息并明确标出缺口——`unknown`（有意图无结果：**可能已执行、可能未执行**）/ `not_started`（没有意图：确定未执行）。
  补出的消息都带 `lumina_journal_replay`，缺口另带 `lumina_journal_gap`；输入被截断或有内容块被裁剪时 `complete = false`
- **存储**（V69）：`lumina_session_run`（`run_id` 唯一、`(turn_id, run_no)` 唯一、`kind` / `status` / `incomplete`）与
  `lumina_session_event`（`(run_id, seq)` 唯一、JSON `payload`）。写入发生在执行线程与 ForkJoinPool 上、没有请求线程的租户上下文：
  Mapper 的写方法跳过租户插件、SQL 显式带 `tenant_id`（取不到按 0，不留 NULL）；读取在请求线程上走租户插件。
  `append` 返回即已持久化（写前日志依赖这一契约，写入失败原样上抛）；`RUN_FINISHED` 与 Run 行的终态在同一事务
- **查询接口** `GET /api/v1/agents/session-events`（只读，权限与 Trace 同为 `agent:trace`——事件里是完整的模型输入）：
  `/runs?turnId=`（Turn 下的全部 Run，带模型 / 工具调用次数与未结束的调用）、`/?runId=`（一个 Run 的全部事件）、
  `/context?turnId=`（还原出的模型可见上下文 + 缺口清单；长文本截断到 2000 字符）
- **保留期**：`SessionEventCleanupJob` 每天 03:20 分批删除保留期（`lumina.agent.journal.retention-days`，默认 90，≤ 0 永久保留）
  之前的行——每批 5000 行、单次最多 200 批。事件日志是续跑与数据飞轮的原料，比 Trace（30 天）活得久。
  配置项 `lumina.agent.journal.*`：`enabled`、`retention-days`、`max-inline-chars`、`max-payload-chars`（512K）、
  `max-tool-output-chars`、`wal-timeout-ms`、`finish-timeout-ms`、`cleanup.enabled` / `cleanup.cron`
- **前端**：推理链详情页推理步骤下方的「事件轨迹」面板（`SessionJournalPanel`）——Run 切换条（类型 / 状态 / 调用统计 / 未结束的调用）、
  模型可见上下文（角色色条、工具调用块、结果状态；补出的结果带可见标记）、事件明细（可展开载荷，超过 2 万字符只显示前一段）。
  结果未知的工具调用置顶警示，轨迹不完整时给出原因；Agent 类型不记录轨迹时如实说明
- **真实进程冒烟抓到并修掉的问题**（都只有真实模型 + 真实工具循环才看得出来）：
  - **主 Agent 误判，真正的 Agent 整段漏记**：主 Agent 原按"Run 内谁先进入 `callAgent`"判定。开了动态模型路由时，复杂度判定的
    内部 LLM 调用与主 Agent 共用同一个执行 Trace 且先进入 Tracer，被当成了主 Agent——事件日志里只有它的两条消息，
    Agent 的十几次模型 / 工具调用全部漏记。改为只认引擎经 Reactor Context 交接的调用；补了用真实 `ReActAgent` 循环
    （脚本化模型 + 假工具）驱动、挂在 SDK `TracerRegistry` 上的 `ReActLoopJournalTest`
  - **无会话的执行共用一份 Agent 状态（跨用户、跨租户）**：SDK 在没有会话 ID 时退回用 Agent 名当会话键
    （`lumina:agent:state:null:<Agent 名>:agent_state`），同一个 Agent 的所有无会话执行读到同一份只增不减的历史——冒烟里
    一次全新的执行，模型第一次收到的输入开头是 18 条别的执行留下的工具消息。引擎改为只在有会话时注入 `RedisAgentStateStore`
    （`DefaultAgentExecutionEngineStateStoreTest` 用真实 `ReActAgent` 走引擎同步路径守护）
  - 未知路径一律回业务码 500（`NoResourceFoundException` / `NoHandlerFoundException` 落到了兜底处理上）→ 404
- 测试：新增 `JournalMsgCodecTest` 6、`RunJournalTest` 12、`SessionProjectionTest` 7、`LuminaTraceTracerJournalTest` 7、
  `ReActLoopJournalTest` 4、`DefaultAgentExecutionEngineStateStoreTest` 2、`DbSessionEventSinkTest` 10、
  `SessionJournalServiceImplTest` 11、`SessionEventControllerTest` 5、`SessionEventCleanupJobTest` 3；`GlobalExceptionHandlerTest` 16 → 17；
  前端 `session-journal.test.ts` 14、`SessionJournalPanel.test.ts` 9、`locales/journal.test.ts` 5、`trace.test.ts` 3
- 设计文档：`docs/zh/design/C2-C5-会话事件轨迹与断点续跑设计方案.md`（C5 断点续跑的落地另记）

#### C2 验收记录（单体模式真实进程，2026-12-23 13:44–15:13）

- 冒烟 `scripts/journal/session_event_smoke.sh`（177 项通过；开 `model-routing.enabled=true`、`LUMINA_TOOL_APPROVAL_TIMEOUT=60`，
  真实模型）：V69 表结构与索引 → 一次带工具调用的同步执行（`RUN_STARTED … CHECKPOINT → RUN_FINISHED` 完整序列、`seq` 从 1 连续、
  增量编码、工具结果以 `TOOL` 消息回到下一次输入、写前日志的落盘时间不晚于结果、`model_visible` 只标模型看到的内容）→
  **第一次模型输入只有系统提示与本次任务**（没有别的执行留下的助手 / 工具消息）、无会话的执行不写 Agent 状态键 →
  查询接口（Run 统计、事件载荷是 JSON 对象、上下文还原与消息数一致、工具调用按名称 / 状态 / 结果文本重放）→
  异步任务按 `taskUuid` 归 Turn → **审批等待期间**：`util.httpRequest` 的意图已落盘、没有结果事件也没有 `RUN_FINISHED`、
  Run 仍是 `RUNNING`，上下文把它报成 `unknown` 缺口并补出带标记的结果；批准后结果补齐、缺口清零、`RUN_FINISHED` 与 Run 行终态一致 →
  参数校验（缺 / 空 / 超长 400、未知子路径 404）→ 跨租户隔离（另一个租户里只有 `agent:trace` 的用户看不到）、无权限用户 403
  且不泄漏数据 → "只有真实执行才开 Run"（内部 LLM 调用不开）→ 进程日志里没有"事件日志不可写" → 清理回到基线
  （Run / 事件 / 任务 / 会话 / 消息 / 链路 / 用量 / 审批台账 / 审计 / 用户 / 角色 / Redis 会话记忆键与 Agent 状态键）。
  八轮打磨 132 → 107 → 147 → 158 → 168 → 176 → 177 → 177（最后一轮在批准前停 40 秒用于目检）；上面两处全站问题
  分别是第 1–4 轮、第 5 轮的失败项暴露的，第 6 轮剩下的 1 项是脚本自己的期望写错（结果行也带工具调用 ID）
- 浏览器目检（`localhost:5173` 开发服务器 → 单体，1440 视口，亮 / 暗两套主题，一次真实的双工具调用）：Run 条、6 条上下文
  （系统 / 用户 / 带两个调用块的助手 / 两条 `成功` 的工具结果 / 助手）、12 条事件明细、展开的载荷（格式化 JSON、内部滚动）
  在两套主题下都可读。**目检修掉**：只带工具调用的助手消息在调用块下面多出一个 `-` 占位符；顶栏主题按钮的提示固定写
  "暗色主题"（暗色下点了是切回浅色，图标是对的）。**目检确认的边界**：Trace 行在执行结束时才落库，进行中的执行在推理链页
  打不开详情——事件轨迹面板在执行结束前不可达（数据与接口都在），带界面的入口放到 C5 的任务页
- 后端全量回归：2052 项运行（14 跳过，0 失败，0 错误）；前端全量 44 文件 / 403 项通过，`vue-tsc --noEmit` 与 `vite build` 通过
- **从事件日志里看出来、本次只记录不改的既有问题**（两轮会话的探针，事件日志里每轮第一次 `MODEL_INPUT`）：
  ① Agent 的 `promptTemplate` 同时被当作系统提示（原样发出，`{task}` 不填充）和用户消息（`{task}` 已填充）送给模型——
  内置"通用助手"的模板以"用户任务：{task}"结尾，模型在系统消息里看到的是字面的 `{task}`，同一段话在用户消息里再出现一遍；
  ② 会话里历史被加载了两遍：第一轮模型收到 3 条（系统 / 裸任务 / 模板包装的任务），第二轮收到 8 条——SDK 持久化的 Agent 状态
  带来第一轮的 3 条、引擎经 `MemoryManager` 加载的历史又是 3 条（其中用户消息本身还重复一次）、再加本轮任务。
  改这两处会改变所有 Agent 的模型可见输入（提示词 token、行为），要先定模板语义与历史的唯一来源，单独带回归做

#### C5 断点续跑

- **入口**（权限 `agent:task-resume`，V70 新增，挂在 agent 菜单下、授予已持有 agent 菜单的角色）：`GET /api/v1/agents/tasks/{taskUuid}/resume`
  预检（只读）与 `POST .../resume` 受理（记 `agent / UPDATE` 审计）。只对异步任务开放（交互式执行的连接已断，
  续跑的结果没有地方送达）
- **哪些任务能续**：QUEUED / RUNNING（所属实例心跳还在）/ COMPLETED 不能续；FAILED / CANCELLED / INTERRUPTED /
  RUNNING（实例心跳已消失）进入日志检查——没有事件日志（`NO_JOURNAL`）、还原不完整（`JOURNAL_INCOMPLETE`，带原因）、
  Agent 不可用（`AGENT_UNAVAILABLE`）都不能续；最近一次 Run 已成功结束、任务没来得及结算时走 `SETTLE`
  （把 RUN_FINISHED 的最终回复写回任务，不重新执行）；其余走 `RESUME`
- **受理与派发**：`lumina_agent_task` 增加三列（`resume_from_run_id` / `resume_by` / `resume_allow_retry_unknown`，V70；
  V71 把 `resume_from_run_id` 放宽到 64 位——V70 的 32 位放不下 36 位的 Trace UUID，真实进程冒烟抓到）；按任务当前状态乐观更新
  （0 行 = 状态已变化 → 409）；这次任务之前的 Run 里还挂着的 PENDING 审批标成 EXPIRED（等待它的进程已经不在了）；
  派发与提交共用（MQ / 本地线程池）；执行线程取走指令时清空三列（只消费一次），重新从事件日志推导上下文（不信任受理时的结果）
- **续跑上下文**（`JournalResume.plan`，纯函数）：事件日志还原的模型可见上下文去掉开头的系统提示与此前的续跑说明，末尾追加一条
  续跑说明（USER，name=`lumina_resume_note`："上一次执行在这里中断……标为结果未知的工具调用不要假设已经成功：这次执行不会
  自动重试它们（除非用户显式授权）……从中断处继续完成原任务"）；引擎的 `resumeSync` 用它替换 `buildContextMessages`——
  不加载历史记忆、不经过 UserPromptSubmit / SessionStart 钩子与转向消息、不注入 AgentStateStore、不重复保存用户消息
  （只补这次的助手回复）
- **续跑守卫（结果未知的工具调用默认不重放）**：名单从全部 Run 的事件单调推导——写了调用意图（`TOOL_CALL_STARTED`）没有结果的
  调用（工具名 + 入参）；之后哪个 Run 里同一次调用有了真实结果才算补上，守卫拒绝的记录不解除，意图没落盘的调用确定没执行、
  不在名单里。`LuminaTraceTracer.callTool` 在写前日志之前检查：命中且不是可证明只读的工具 → 不执行、不写意图、不发起审批，
  记一条 `TOOL_CALL_FINISHED`（state=DENIED、executed=false、reason=resume_guard），模型收到拒绝结果并被告知需要用户授权；
  可证明只读的工具照常执行。`allowRetryUnknown=true` 显式授权后名单为空，同一次调用重新执行（重新走审批）
- **事件日志里的续跑**：同一个 Turn 下开新的 Run（`run_no` 递增、`kind = RESUME`、`resumed_from_run_id` / `resumed_by`），
  首事件 `RUN_RESUMED`（载荷带 `resumedFromRunId` / `resumedBy`）；`DbSessionEventSink` 按归属写 kind（此前写死 INITIAL）
- **前端**：任务页被中断的任务（FAILED / CANCELLED / INTERRUPTED）行操作里出现「续跑」（权限 `agent:task-resume`）：
  对话框先调预检，按结论展示——可续跑 / 结果未知的工具调用（警告 + 调用清单 + "允许重试"复选框，默认不勾）/ 只差结算
  （最终回复预览）/ 不可续跑（原因）；下方嵌入事件轨迹面板（按任务 UUID 取 Turn，显示中断前的模型可见上下文与缺口）
- **上游 DurableRuntime 评估（路线图：优先借上游）**：2026-12-23 核对上游文档——`agentscope-durable`（2.1+）已是"按 Thread 的
  事件日志 + 检查点"的持久执行模型，有 MySQL（`agentscope-extensions-mysql`）/ PostgreSQL / Redis / MongoDB 存储、
  自动（租约 + fenced 认领）与手动（restore / fork）恢复、默认 NEVER 的重放策略（只读可核验才放行）。结论：**现在不直接依赖**——
  我们在 2.0.0（2.1 仍是 beta，依赖升级窗口未触发），它要配套自己的 Runtime 与表结构、不经过 Lumina 的任务生命周期 / 权限 /
  审批台账；语义与本设计一致，术语与语义对齐、实现自持，升级窗口触发时再评估迁移（设计方案第 8 节）
- 测试：新增 agent-core `JournalResumeTest` 8、`DefaultAgentExecutionEngineResumeTest` 2，`RunJournalTest` 12 → 14、
  `ReActLoopJournalTest` 4 → 5；business-agent `AgentTaskResumeServiceImplTest` 14、`DbSessionEventSinkTest` 10 → 11、
  `SessionJournalServiceImplTest` 11 → 14；前端 `TaskResumeDialog.test.ts` 5、`locales/task-resume.test.ts` 5、
  `SessionJournalPanel.test.ts` 8 → 10
- 设计文档：`docs/zh/design/C2-C5-会话事件轨迹与断点续跑设计方案.md` 第 8 节（含 DurableRuntime 评估）

#### C5 验收记录（单体模式真实进程，2026-12-23 16:16–16:38）

- 冒烟 `scripts/journal/task_resume_smoke.sh`（两阶段，65 项通过；`LUMINA_TOOL_EXTERNAL_ASK=true`、`LUMINA_TOOL_APPROVAL_TIMEOUT=60`、
  开模型路由、真实模型）：
  - 阶段 1（14 项）：提交两个会调用 `util.httpRequest` 的异步任务 → 两者都停在审批等待（写前日志里只有意图、没有结果，
    审批 PENDING），**把进程杀掉**（非优雅停机）
  - 阶段 2（51 项）：重启后旧实例心跳过期，任务变为可续跑 → 预检：`mode=RESUME`、`reason=NEEDS_AUTHORIZATION`、
    最近一次 Run 是那次中断、结果未知的调用列表是 `util.httpRequest`（带入参）→ **任务 A 不授权续跑**：旧的 PENDING 审批
    标成 EXPIRED，新的 Run（`kind=RESUME`、`resumed_from_run_id` / `resumed_by`、`run_no=2`）以 `RUN_RESUMED` 开头，
    第一次模型输入是完整重放（call 1 / keep 0 / 5 条：系统 / 用户 / 助手 / 工具（state=interrupted、
    `lumina_journal_gap=unknown`）/ 用户（续跑说明））；模型果然又调了 `util.httpRequest` → **续跑守卫拦下**（`TOOL_CALL_FINISHED`
    state=DENIED、executed=false、没有 `TOOL_CALL_STARTED`、没有发起审批），第二次输入里还原成 DENIED 的工具结果（不是缺口）；
    任务完成，回复如实说"请求已发起但结果未知，续跑守卫拦截了自动重试，需要显式授权" → **任务 B 授权续跑**：
    `allowRetryUnknown=true` → 同一次调用重新执行、重新发起审批并获批 → 任务完成，回复"请求成功：GET https://example.com/
    返回 HTTP 200" → 清理回到基线（Run / 事件 / 任务 / 链路 / 用量 / 审批台账 / 审计）
  - 打磨中修掉：V70 的 `resume_from_run_id VARCHAR(32)` 放不下 36 位的 Trace UUID（受理时报 Data too long，补 V71 放宽到 64）
- 浏览器目检（`localhost:5173` 开发服务器 → 单体，1440 视口，亮 / 暗两套主题，真实中断的任务）：任务页被中断的行出现「续跑」→
  对话框显示预检（有 1 个工具调用的结果未知 + `util.httpRequest({"url":"https://example.com/",...})` + 默认不重放的说明 +
  "允许重试"复选框）+ 下方事件轨迹面板（缺口警示、Run 1 执行中、4 条上下文：系统 / 用户 / 带调用块的助手 /
  标着"中断 · 补出的结果：实际结果未知"的工具结果、事件明细）；不勾选授权点「确认续跑」→ 提示"续跑已受理，任务重新进入排队" →
  列表刷新为已完成，详情里是守卫拦下后的回复。**目检修掉**：面板在中断的 Run（`unfinishedToolCalls = null`）上渲染抛异常、
  整块面板被全局错误边界吞掉（`unfinishedOf(run)` 兜空数组，补单测）；没有 RUN_FINISHED 的 Run 不再显示"0 次模型调用"统计
- 后端全量回归：2083 项运行（14 跳过，0 失败，0 错误）；前端全量 46 文件 / 414 项通过，`vue-tsc --noEmit` 与 `vite build` 通过

#### D6 输出侧策略效果

- **四种策略效果**（对标 AWS AgentCore Policy 2026-12-15）：`REDACT_INPUT`（输入侧脱敏，模型看到的与落库的用户消息都是脱敏后的文本）、
  `REDACT_OUTPUT`（输出侧脱敏）、`SUPPRESS_OUTPUT`（扣留整段回复待人工复核：调用方拿到占位文本 + 复核单号）、
  `INTERRUPT_OUTPUT`（命中处中断输出：同步截断 + 说明，流式停止上游、命中处截断并给出说明）。输出侧优先级
  **扣留 > 中断 > 脱敏**；命中记审计（`policy / APPLY`，只记规则与命中次数，不记原文）与指标 `agent.policy.actions`
- **规则模型**（V72 `lumina_policy_rule`）：效果 + 确定性匹配（`KEYWORD` 不区分大小写 / `REGEX` Java 正则 /
  `PII` 内置实体 `PHONE` / `ID_CARD` / `BANK_CARD` / `EMAIL` / `SECRET`）+ 替换文本（默认 `******`）+ 可选 Agent 范围；
  落库前统一校验（坏正则、不存在的 PII 实体进不了库）；每次求值现读库、不做缓存
- **流式回扣缓冲**（`PolicyStreamGate`）：正文增量先攒在缓冲里只放行"离末尾至少 holdback 个字符"的前缀
  （`lumina.policy.holdback-chars` 默认 64），命中片段在完整看到之前不会先流出去；命中中断 → 放行截断前（已脱敏）的部分 +
  中断说明并取消上游；存在扣留规则时正文与思考增量都不放行，等终态分片对完整文本求值；**思考增量走同一套规则**
  （真实进程冒烟抓到思考分片把关键词带出去）；没有输出侧规则时闸门原样返回上游
- **扣留复核**（V72 `lumina_policy_withheld`）：复核单号、归属、命中规则、原文（默认 2 万字符上限截断存档）、
  `PENDING → APPROVED / REJECTED`（乐观更新，重复决定 409）；属主只在复核通过后能按单号取回原文，复核人随时可看；
  属主列表待复核时不带原文，复核列表带 120 字短预览
- **自然语言编译**（`POST /api/v1/policy/rules/compile`）：走 `InternalLlmClient` 把一句话策略编译成规则草稿（最多 8 条），
  解析容忍代码围栏与前后说明；每条草稿仍按同一套校验过滤，不合法的进 `warnings`；只产出草稿，确认后逐条保存
- **接口**（`/api/v1/policy`）：规则分页 / 新建 / 修改 / 删除 / 编译（查看 `system:policy`、管理 `system:policy:manage`）；
  扣留列表 / 详情 / 决定（`system:policy:review`）；属主自己的 `/withheld/mine` 与取回原文（能执行 Agent 或持有复核权限，
  服务层再按属主校验）；写操作记审计（模块 `policy`，`AuditModules` 新增）
- **接入**（`AgentServiceImpl`，同步 / 流式 / 多模态 / 异步任务 / OpenAI 兼容 / AG-UI / 分享页 / 入站通道 / 工作流都经过它）：
  输入侧在注入检测与内容审核之后脱敏；输出侧在 `OutputGuardrail` 与 `OutputSanitizer` 之前（同步）或包在引擎流外面（流式）
- **前端**：系统管理下新增「策略护栏」页（V72 菜单权限 `system:policy`）：策略规则页签（筛选、新建 / 编辑 / 删除、
  自然语言编译对话框：输入 → 编译 → 草稿表与警告 → 保存全部草稿）；扣留复核页签（按状态筛选、详情对话框含原文、
  通过 / 拒绝 + 复核意见）
- 测试：新增 business-agent `PolicyEvaluatorTest` 10、`PolicyStreamGateTest` 9、`LlmPolicyRuleCompilerTest` 5、
  `PolicyEvaluationServiceImplTest` 6、`PolicyRuleServiceImplTest` 5、`PolicyWithheldServiceImplTest` 7、`PolicyControllerTest` 4；
  前端 `locales/policy.test.ts` 5、`api/modules/__tests__/policy.test.ts` 2
- 设计文档：`docs/zh/design/D6-输出侧策略效果设计方案.md`

#### D6 验收记录（单体模式真实进程，2026-12-23 17:19–17:30）

- 冒烟 `scripts/policy/policy_smoke.sh`（57 项通过；真实模型、开模型路由）：V72 表与权限种子 → 规则 CRUD 与校验
  （坏正则 / 不认识的效果 400）→ **输入脱敏**：模型回复里不含原始口令、事件日志的 `MODEL_INPUT` 里是 `[输入已脱敏]` →
  **输出脱敏**：手机号被换成 `[手机号]` → **中断**：命中处之后的内容不返回并附中断说明 → **扣留**：调用方拿到占位文本与复核单号，
  台账 PENDING 且存原文；复核列表不带完整原文（短预览）、详情带原文、属主列表待复核不带原文；通过后属主可取回原文、重复决定 409
  → **流式**：脱敏流不含原始号码、扣留流不含被扣留文本且以占位文本收尾、中断流在命中处停止并带说明 → **自然语言编译**：
  "回复里出现手机号要脱敏；出现内部代号 ZETA-9 就扣留整段回复"编译出 `REDACT_OUTPUT:PII:PHONE` 与 `SUPPRESS_OUTPUT:KEYWORD:ZETA-9`
  两条草稿、0 条警告 → 运行时审计 `policy / APPLY` 7 行、均不含命中原文 → 清理回到基线
  - 打磨中修掉：**思考增量把命中文本带出去了**——流式闸门原本只处理正文增量，模型的思考分片（`REASONING_CHUNK`）里引用了
    任务原文的关键词，直接流到了客户端；改为思考与正文走同一套规则（扣留模式下思考不下发、中断在命中处停下、脱敏同样替换），
    终态到达时补放行扣着的思考尾巴
- 浏览器目检（`localhost:5173` 开发服务器 → 单体，1440 视口，亮 / 暗两套主题）：侧边栏「系统管理 → 策略护栏」出现；
  规则列表 4 条（四种效果各一，效果标签、匹配方式 + 内容、替换文本、作用范围、启用、操作）；扣留复核页签列出待复核记录（短预览）→
  详情对话框（复核单号、命中规则、状态、Agent、发起人、扣留原因、被扣留原文、复核意见）→ 点「通过」后状态变已通过、
  显示复核人、列表行同步更新
- 后端全量回归：2129 项运行（14 跳过，0 失败，0 错误）；前端全量 48 文件 / 422 项通过，`vue-tsc --noEmit` 与 `vite build` 通过

#### D3 评测门禁 + 轨迹抽样评分

- **门禁规则与结论**（V73 `lumina_eval_gate` / `lumina_eval_gate_verdict`）：数据集 + 被测 Agent + 打分方式 / 单用例分数线 +
  最低通过率 + 可选基线 run + 允许的回归用例数；检查时同步跑一次评测，按纯函数 `evaluate` 判定：数据集没有用例 FAIL、
  通过率低于门禁 FAIL、有基线时回归用例超过允许值 FAIL、其余 PASS（原因逐条列出：通过率 / 回归数 / 基线 run）；
  结论落库带门禁名留档、本次 run / 基线 run、通过率 / 平均分 / 通过数 / 回归数 / 原因 / 触发方式（`MANUAL` / `CI` / `API`）
- **CI 入口**：`POST /api/v1/evaluations/gates/{id}/check?source=CI`（`evaluation:run`）+ `scripts/eval/eval_gate.sh`
  （登录 → 检查 → 打印结论与原因 → 退出码 0 = PASS、1 = FAIL、2 = 调用失败；同时检查 HTTP 状态与统一响应体 `code`，
  业务错误是 HTTP 200 + `code != 200`）
- **轨迹抽样评分**（V73 `lumina_eval_trace_score`）：`POST /trace-scores/sample` 取最近未评的执行轨迹（可按 Agent /
  只评 FAILED / 条数 1..50），跳过已评过（`(tenant_id, trace_uuid)` 唯一）、**内部 LLM 调用**（`agent_type = INTERNAL_LLM`：
  复杂度路由 / 策略编译 / 评审 / 记忆整理等）与没有输出的轨迹；评审走 `InternalLlmClient`（purpose `trace-judge`，
  预算 / 熔断 / Trace / token 计量一致），模型给 1-5 分与理由，解析后归一化成 0..1（`(x-1)/4`），≥ 0.6 记及格；
  第一条就失败直接报 400，后续失败跳过并计数
- **bad case 转数据集**：`POST /trace-scores/{id}/to-dataset` 把样本输入 + 调用方给的期望回答追加成数据集用例
  （`id = trace-<traceUuid 前 8 位>`、`tags = {source: trace_score, traceUuid}`），更新 `cases_yaml` 与 `case_count`；
  同一条轨迹重复转换 409
- **接口**（`/api/v1/evaluations`，权限沿用 `evaluation:list / create / delete / run`，不新增接口权限）：
  门禁列表 / 新建 / 修改 / 删除 / 检查 / 历史结论；轨迹抽样 / 列表 / 转数据集；写操作记审计（模块 `evaluation`）
- **顺带修复的既有评测缺陷**：`compareRegressed` 阈值 `0.0005` → `0.05`（5 个百分点，改 double 差值）；批量回归用
  `report.getRunId()` 对应的 run 与基线比对（不再按 `createTime` 猜最新），未指定基线时回退数据集当前基线；
  `parseResults` 对非数组容错；`getRunReport` 失败 run 空值安全；**评测执行配置改走 `AgentService.buildExecutionConfig(agentId)`**
  （与在线执行同一套：DB 生效 Prompt / LLM / 工具 / 知识库）——此前评测用自建精简配置，实际跑的是 classpath 默认提示词，
  不是被测 Agent
- **前端**：新增「Agent 评估 → 评测门禁」页（路由 `/evaluation/gate`，V73 菜单权限 `evaluation:gate` 挂在 `evaluation` 下
  path = gate，授予超级管理员与已有 `evaluation:list` 的角色）：门禁页签（列表、检查 + 结果对话框、历史结论分页对话框、
  新建 / 编辑表单对话框）+ 轨迹抽样评分页签（抽样、筛选、列表、转数据集对话框）；评测页回归结果表通过率改百分比显示
- 测试：business-agent `EvalGateServiceImplTest` 9、`TraceScoreServiceImplTest` 11、`EvaluationGateControllerTest` 3、
  `EvaluationRegressionTest` 9（新增 4）；前端 `locales/__tests__/eval-gate.test.ts` 3、
  `api/modules/__tests__/evaluation-gate.test.ts` 3、`router/__tests__/permissions.test.ts` 36
- 设计文档：`docs/zh/design/D3-评测门禁设计方案.md`

#### D3 验收记录（单体模式真实进程，2026-12-23 18:13–18:22）

- 冒烟 `scripts/eval/eval_gate_smoke.sh`（88 项通过；真实模型、开模型路由）：V73 表与菜单权限种子、侧边栏出现门禁入口 →
  数据集创建 → 门禁 CRUD 与校验（坏打分方式 / 不存在的数据集 / 空名称 / 不存在的基线 run；停用门禁检查 409）→
  **检查 PASS**（CI 触发：通过率 100%、1/1、无基线原因、结论落库、历史结论带 reasons）→ **检查 FAIL**（通过率不足原因）→
  **回归对比**（插入数据集基线 run：回归 1 个 > 允许 0 → FAIL 且回退到数据集基线；允许 1 个 → PASS；显式基线同样命中）→
  **CI 脚本**（PASS 退出 0、FAIL 退出 1 并打印原因、不存在的门禁退出 2）→ **轨迹抽样评分**（评 1 条、得分与理由落库、
  列表与及格筛选、第二次抽样跳过已评的、limit 51 校验 400）→ **bad case 转数据集**（`trace-<8hex>` 追加、case_count 更新、
  重复转换 409、空期望 400、数据集用例标签核对）→ 清理回到基线
  - 打磨中修掉：**评测执行没有跑被测 Agent 的生效配置**——检查在真实进程里拿到 0/1 才发现 `runSingleCase` 用的是自建精简配置
    （没有 agentId / DB 生效 Prompt / 工具），模型收到的是 classpath 默认提示词，回答与用例输入无关；新增
    `AgentService.buildExecutionConfig(agentId)` 后真实模型按用例输入正确回答（2/2 通过）
  - 修掉：**轨迹抽样把内部 LLM 调用当生产执行评了**（`internal_llm:complexity-router` 出现在评分列表里）——抽样跳过
    `agent_type = INTERNAL_LLM`
- 浏览器目检（`localhost:5173` 开发服务器 → 单体，1440 视口，亮 / 暗两套主题）：侧边栏「Agent 评估 → 评测门禁」高亮；
  门禁列表 5 行（显式基线 / 回归 / 失败 / 停用 / 通过，停用的「检查」置灰）；历史结论对话框（结论 / 通过率 / 平均分 / 通过用例 /
  回归用例 / Run / 触发方式 / 原因）；「检查」结果对话框（通过 · 通过率 100% · 2/2 · 无基线说明）；新建门禁表单（对话框 top 5vh
  适配 900 视口）；轨迹抽样评分页签（2 条评分、得分 / 及格 / 原因 / 转数据集）；转数据集对话框
  - 目检修掉：检查结果对话框的关闭按钮显示了原始 key `common.close`（该 key 不存在）→ 改用 `evalGate.close`
- 后端全量回归：2156 项运行（14 跳过，0 失败，0 错误）；前端全量 50 文件 / 429 项通过，`vue-tsc --noEmit` 与 `vite build` 通过

#### 测试卫生：集成测试不再往开发库留行

- 全量回归连的是开发库，`ToolApprovalFlowIntegrationTest`（D1 起审批有台账与运行时审计）每跑一次留下 2 行审批台账 +
  2 行审计，`PermissionEnforcementWiringTest` 留下 1 行"执行Agent"审计：两个用例的 teardown 按自己的租户 / 会话清掉
  （审计是异步落库的，用例等到那一行落下来再结束）；同时清掉了 12-21 以来积累的 8 行台账 + 25 行审计

#### 提示词语义与会话历史单一来源（Q3 收尾时定位的既有缺陷，修复）

- **现象**（事件日志 `MODEL_INPUT` 对照多轮对话）：提示词模板既原样当系统提示（`{task}` 不填充）又填充后当用户消息——模板文字
  发两遍，模板没有占位符时用户任务根本到不了模型；带会话的执行里引擎加载的历史与 SDK `AgentStateStore` 持久化的上下文叠加，
  第二轮起每条历史出现两次并随轮次增长；Service 层执行前落库的本轮用户消息被冷启回填带回，当前这句重复
- **原因**：模板语义混用（A）、两套历史机制叠加（B）、在途消息被冷启回填（C）、SYSTEM 消息进了 `call()` 入参
  （AgentScope 2.0.0 的 `ReActAgent` 直接抛异常；长期记忆 / 技能目录 / 历史摘要默认关闭所以没暴露，D）；验收时又发现
  `lumina_message.create_time` 只到秒、冷启还原与消息列表只按它排序，同一秒内先后随机（E）
- **修复**：
  - `PromptLoader.resolveSystemPrompt`：模板里的 `{task}` / `{0}` 换成指向文字（中文模板「（见下方用户消息）」、英文模板
    `<see the user message below>`），其余文字原样保留；用户消息 = 净化后的任务本身。解析结果写进配置副本
    （`BeanUtils.copyProperties`），`ConfigLoader` 缓存的共享实例与调用方的配置不再被改写（模型路由也只改副本）；
    把用户输入填进模板的 `PromptLoader.fillTemplate` 没有调用方了，删除
  - 引擎是会话历史的唯一来源：不再注入 SDK 状态存储，`RedisAgentStateStore` 类删除；每次模型调用新建 `ReActAgent`
    （同一实例第二次 call 会带上第一次的输入）。保存失败指标 `agent.state.save.errors` 改由 `MemoryManager` 上报
    （SLO-4 口径不变，去掉 `userId` 标签）
  - `ModelInput`：进入 SDK 前把模板与上下文段（长期记忆 / 技能目录 / 历史摘要 / 紧急压缩）合成系统提示，对话消息里只留
    USER / ASSISTANT / TOOL——覆盖同步、Failover 链、流式（含溢出重试）、PlanAndExecute、MultiAgent（子 Agent 提示词同样解析）
  - 每轮开始取一次历史快照，SessionStart 的首轮判断与历史装填共用；末尾是与本轮入参相同的孤立用户消息（在途）即从存储移除
    （Redis 侧 RPOP + 比对，不是预期的那条就放回）
  - `DbColdStartMemoryLoader` / `ConversationServiceImpl.listMessages` 排序追加 `message_id` 定序
- **兼容**：存量模板不用改（「用户任务：{task}」照常可用，运行时是指向文字）；`{{task}}` 转义写法与其它占位符不动
- 测试：新增 `DefaultAgentExecutionEngineModelInputTest`（真实 `ReActAgent`，14）、`PromptLoaderTest`（11）、
  `DbColdStartMemoryLoaderTest`（3）；`MemoryManagerTest` +5、`DefaultAgentExecutionEngineHookTest` +1；
  `DefaultAgentExecutionEngineStateStoreTest` 并入 `ModelInputTest` 后删除
- 真实进程验收（`MODEL_INPUT` 逐条对照，22 项通过）：同步对话两轮、清掉 Redis 记忆后的流式（冷启动）、Redis 命中的流式、
  多模态流式（文档）、无会话执行；消息表一问一答交替、Redis 记忆条数一致、没有 SDK 状态键；
  `session_event_smoke.sh` 176 / 0、`task_resume_smoke.sh` 14 + 51 / 0
- 全量回归：后端 2190 项运行（14 跳过，0 失败）；前端 50 文件 / 429 项，`vue-tsc --noEmit` 与 `vite build` 通过
- 顺带：`task_resume_smoke.sh` 的状态文件默认路径从一次性的 `.tmp-q3/` 改为 `<仓库根>/.tmp/`（目录不存在时第 1 阶段写不进状态文件），
  第 2 阶段结束时删除；`.tmp/` 进 `.gitignore`
- 设计与验收明细见 `docs/zh/design/提示词语义与会话历史单一来源.md`

### 路线图 Q4：交付物成型（推理链执行中可见 / C1 / D7 / D4 / 行业包）

#### 推理链执行中可见与中断闭合（补 Q3 落地记录里的已知边界）

- **问题**：`lumina_agent_trace` 的一行在执行结束时才写。执行进行中（审批等待、长工具循环）推理链页看不到它，挂在详情页里的
  事件轨迹面板也不可达；流式执行被取消时那一行永远停在"执行中"；进程中途死亡时这一行永远不会写
- **开始执行即落库**（`lumina-agent-core`）：`TraceCollector.traceRunning` 在 Agent / 会话 / 任务归属填好后落一行 RUNNING
  （流式路径挂在 `doFirst`：没人订阅的流不留行），之后按步骤刷新进度（节流 `lumina.agent.trace.progress-flush-interval-ms`，
  默认 2000ms；工具开始执行时不经节流立即刷新——等审批时推理步骤要已经在页面上）。同一次 Trace 的多次写串成一条链按序执行，
  全部在线程池上（不在执行线程 / Reactor 线程上碰数据库）；`AgentTraceSink` 改成按 `trace_uuid` 更新、没命中再插入
  （一次执行只有一行）。`lumina.agent.trace.live-progress=false` 回到只在结束时落库
- **收尾必有终态**：流被取消 / 连接断开时 `finishTrace` 把还没有终态的 Trace 闭合为 `INTERRUPTED`（结果未知），
  已有的成功 / 失败不覆盖；VO 对 RUNNING 行按"到现在"算耗时
- **进程死亡对账**：`AgentTaskStartupReconciler` 扩展到推理链——按实例心跳把死亡实例的 RUNNING 行改成 INTERRUPTED，
  优雅停机直接标记本实例的行，无实例标识的存量行由启动对账兜底；与任务行同一套对账、同一个心跳
- **V74**：`lumina_agent_trace` 加 `instance_id` 列与索引 `idx_status_instance (status, instance_id)`，`status` 注释补 INTERRUPTED
- **事件轨迹面板：进行中 ≠ 结果未知**：`SessionProjection.derive(events, codec, inFlight)`——查看执行中的 Trace 时，
  "写了意图还没有结果"的调用给 `in_flight`（正在执行）而不是"结果未知"；续跑一律按中断处理。是否进行中以 Trace 行为准
  （进程死亡的 Run 行会一直停在 RUNNING）。内部 LLM 调用的详情不再挂事件轨迹面板（它们的 Trace 行带着任务的 `task_uuid`，
  会把主执行的事件挂在内部调用名下）
- **前端推理链页**：状态筛选补"已中断"；执行中的行带转圈标记，列表里有执行中的行才每 5 秒静默刷新；详情执行中每 3 秒刷新
  （事件轨迹面板的静默刷新不转圈、不收起已展开的长消息、保留选中的 Run），耗时每秒走一格；已中断用警示条讲清"结果未知"，
  异步任务给出续跑入口（`agent:task-resume`）；统计卡片补图标；`formatDuration`（毫秒 → 秒 → 时分）；keep-alive 页面切走停表
- 测试：新增 `TraceCollectorLiveProgressTest`（10）、`TraceContextStatusTest`（7）、`DefaultAgentExecutionEngineTraceTest`（5：
  模型还在生成时那一行已经落库 / 没人订阅的流不留行 / 流被取消 → INTERRUPTED / 完成 → SUCCESS / 模型报错 → FAILED）、
  `AgentTraceLiveProgressIntegrationTest`（3，真实 MySQL + V74，事务回滚）；`AgentTraceSinkTest` +6、
  `AgentTaskStartupReconcilerTest` +5、`SessionProjectionTest` +2、`SessionJournalServiceImplTest` +2；前端 `trace.test.ts` +16、
  `SessionJournalPanel.test.ts` +4、`session-journal.test.ts` +2、`format.test.ts` +3
- 真实进程冒烟（`scripts/journal/trace_live_smoke.sh`，两阶段，中间把进程杀掉）：第 1 阶段 29 项通过——审批等待中的任务
  推理链已经可查（行 RUNNING、带实例标识、推理步骤已落库、详情接口的耗时在长、列表筛选与事件日志接口可达）→ 审批后收尾成
  SUCCESS；流式执行客户端中途断开 → INTERRUPTED；第 2 阶段 24 项通过——重启后旧实例心跳过期，周期对账把残留的 RUNNING 改成
  INTERRUPTED（任务对账与推理链对账同一刻各记一行日志），已收尾的行不被碰，数据清回基线
- 浏览器目检（亮 / 暗）：执行中详情（信息条、随执行增长的耗时、"进行中"的时间线节点、事件轨迹面板的"正在执行"提示）、
  已中断详情（警示条 + 后端给出的中断原因）、列表的"执行中 / 已中断"标签与自动刷新说明；目检中修掉三处：
  内部 LLM 调用的详情挂上了主执行的事件轨迹、流被取消的 Run 行状态没有文案、统计卡片是没有图标的空占位
- 全量回归：后端 `mvn test` 2230 项运行（14 跳过，0 失败；上一基线 2190）；前端 vitest 50 文件 / 454 项通过（上一基线 429），
  `vue-tsc --noEmit` 与 `vite build` 通过
- 设计与验收明细见 `docs/zh/design/推理链执行中可见与中断闭合.md`

#### C1 插件注册表起步

- **内核**（`lumina-agent-core`，`io.lumina.agent.plugin`，不依赖 Spring）：`Plugin.apply(PluginContext)`，每一次登记都是可逆 effect，
  卸载按登记的逆序撤销、装配失败同样回滚；`inject(服务, 回调)` 反应式激活（依赖到齐才激活，提供者撤回时依赖方先排空、恢复后重新
  激活）；带来源的命名空间（同键可叠放，生效的是最后一次，撤销后露出前一次，生效值变化发事件）；五模式事件总线
  （emit 隔离异常只供旁观；waterfall 围绕式中间件可短路；bail / serial 第一个结果短路；parallel 收集全部），语义对齐 Cordis
- **模型工厂：switch → 注册表**：新增一种模型协议 = 实现一个 `ModelProvider` 并登记，`ChatModelFactory` 不用再改；别名与正名共用
  同一个提供者实例。OpenAI 兼容预设由内置插件 `openai-preset-providers` 登记（依赖模型提供者注册表，服务发布后才激活）。
  不支持的模型类型报出注册表里的清单
- **工具注册表**：`ToolNamespace` 持有全部工具，每条带来源（注解扫描 / `api` / `mcp:<server>`），`EnhancedToolManager` 的公开
  方法不变。**工具集变化时执行引擎清掉全部 Agent 的 Toolkit 缓存**——此前 `toolkitCache` 没有任何失效机制（技术债第 6 条）
- **Agent 类型分发注册表**：同步与流式两条路径从同一张注册表取执行器（`react` / `planandexecute` / `multiagent`）。
  自定义类型实现 `AgentTypeHandler`，经 `AgentRuntime` 拿带缓存的模型、过了安全管线的工具集、包着熔断与 Trace 的调用；
  只实现 `execute` 的类型自动获得流式形态。**顺带修掉一个静默分叉**：MultiAgent 类型此前从聊天 / OpenAI 兼容 / AG-UI 入口
  进来时按 ReAct 执行、专家配置被忽略，现在按 MultiAgent 执行（最终回复整段到达）
- **宿主与可观测**：`PluginHost` 在应用就绪时接入三个命名空间、发布服务、加载插件（一个失败只回滚它自己的）；
  `GET /api/v1/agents/extensions`（`agent:list`）查看已加载的插件、每个扩展点登记了什么、来自哪里
- **落地中修掉的问题**：空回复在流式路径被静默吞掉（`Mono.fromCallable` 对 null 的语义是"没有值"，现在显式转成错误）；
  经依赖注入登记的条目来源被记成 `inject` 而不是插件名；总览里插件的 effect 数不含注入回调里登记的
- 测试：新增 `EffectScopeTest`（6）、`NamespaceTest`（12）、`PluginRegistryTest`（30）、`PluginHostTest`（5）、
  `OpenAiPresetProvidersPluginTest`（2）、`DefaultAgentExecutionEngineAgentTypeTest`（8）、`DefaultAgentExecutionEngineToolCacheTest`（4）、
  `EnhancedToolManagerRegistryTest`（6）；`ChatModelFactoryTest` +6；business-agent `ExtensionRegistryServiceImplTest`（2）；
  `McpToolRegistrarTest` 随来源参数调整
- 真实进程冒烟（`scripts/plugin/registry_smoke.sh`，真实模型）48 项通过：总览接口的鉴权与内容 → 模型经注册表创建并回答 →
  PlanAndExecute 走同步路径 → **MultiAgent 走流式路径，日志里主管带着两个专家执行** → 没有登记的类型走默认 → 不支持的模型类型
  报出注册表里的清单 → 执行前后插件状态一致 → 数据清回基线
- 全量回归：后端 `mvn test` 2311 项运行（14 跳过，0 失败；上一基线 2230）；前端本项未改动
- 设计与边界见 `docs/zh/design/C1-插件注册表起步设计方案.md`，接入方式见 `docs/zh/guides/插件注册表接入指南.md`

#### D7 span 级成本归因

- **问题**：成本从来没有落过库——只有异步任务表（且只算 `COMPLETED`）在查询时现算。会话里的执行（流式入口）、内部 LLM 调用、
  子 Agent 的模型调用都没进过成本与预算；任务行记的是最后一次模型调用的用量，多轮执行只算一轮；Trace 行上没有模型名，步骤里
  没有"是谁发起的"；技术债 A21（计价拿不到协议与模型名时按 `default` 兜底，成本失真）
- **迁移 V75**（含持久化变更说明书）：新建 `lumina_cost_span`（成本账本：一次模型调用 / 工具调用一行，带执行者归因与计价快照，
  唯一键 `(trace_uuid, seq)`）；`lumina_model_pricing` 加 `cached_price`（缓存命中 token 的单价；为空按输入价计）；回填——升级前
  已有用量的异步任务每个一行（`caller_type = TASK_BACKFILL`、`seq = 0`、`trace_uuid = task_uuid`，带 Agent 名与完整单价快照），
  升级当月的成本与预算不归零。回填的用量低于真实消耗（任务行上只有最后一次模型调用）；升级前的会话消耗不回填
- **写入与推理链同源同链**（`lumina-agent-core` + `lumina-business-agent`）：`TraceStep` 带归因字段（`actorType` / `actor` / `model` /
  `provider` / `cachedTokens` / `toolName` / `inputChars` / `outputChars` / `success`），协议类型由模型工厂提供
  （`ChatModelFactory.providerOf`）。`CostSpanSink` 出口挂在 `TraceCollector` 的持久化链上（先 `TraceSink.save` 再
  `CostSpanSink.sync`，各自容错），开始执行 / 按步骤刷新 / 收尾三个时机与 Trace 落库完全一致。`DbCostSpanSink` 逐个步骤插入、
  唯一键兜底幂等（不用"同步到第几步"的水位：并行调用可能乱序完成），每个执行一份同步状态（已处理的步骤 + 是否已收尾；
  还没有用量的推理步骤等下一次同步）
- **发起者认定**：`callAgent` 把"这棵子树的执行者"写进 Reactor Context，`callModel` / `callTool` 读出来记在步骤上。主 Agent 的
  认定不依赖事件日志（开日志看 `RunJournal.agentEntered`，关日志看名字是否等于这次执行的归属 Agent）；编排器在组合流里自己起的
  子 Agent 打 `ORCHESTRATED_SUB_AGENT`（成本按子 Agent 记，事件日志的"主"不变）。结果：ReAct → 主 Agent；MultiAgent /
  PlanAndExecute → `Supervisor` / 专家 / `Planner` / `Executor-N` / `Summarizer` 都是子 Agent
- **流式路径上的同步桥**：编排器用 `agent.call().block()` 另起 Reactor 链，Trace 经 Context 传不过去、工作线程上也没有——流式路径上
  MultiAgent 的全部模型调用、PlanAndExecute 的规划调用一条都记不到。`TraceCollector.withCurrentContext` 在同步段落执行期间把
  Trace 绑到工作线程（`AgentTypeHandler.stream` 的默认实现与 `PlanExecuteAgent.executeStream`）
- **计价**：定价顺序（协议 + 模型）精确匹配 → `default/default` 兜底行 → 内置价，记 `MATCHED` / `DEFAULT` / `FALLBACK`；
  缓存命中价未配置时按输入价；三段各自 HALF_UP 到 6 位再相加；单价快照随行保存（改价不改历史），查价缓存 1 分钟。
  工具没有直接费用（`NOT_APPLICABLE`），`est_tokens` 只是估算、不进成本
- **读取一个口径**：`/api/v1/cost/summary|trend|attribution` 改读账本，新增 `/api/v1/cost/spans?traceUuid=`（`cost:view` 或
  `agent:trace`），返回类型从 `Map` 换成 VO；SQL 只做分组求和、不用方言函数，跨天跨计价来源的合并 / 占比 / 排序在 Service；
  归因桶的 `key` 是稳定标识（子 Agent `agentId/callerName`、模型 `provider/model`），`ledgerSince` 不含回填行；
  **预算读账本**（此前只对"已完成 + 进行中"的异步任务按任务行现算）；入参 `days` 1..365、`limit` 1..100
- **执行结果上的用量**：以推理链逐步记的总和为准（同步结果与流式终态分片）——响应上带的是最后一次模型调用的用量
- **内部 LLM 调用**：自带 Trace 并经 Reactor Context 交给 Tracer；此前在同步执行线程里触发（上下文摘要）时会经 ThreadLocal 兜底
  记到那个执行上，同一笔用量落两条 Trace
- **保留与清理**：`lumina.agent.cost.retention-days`（默认 180，盖住最长的预算周期与趋势区间）、每天 3:40 分批删除
- **前端**：成本仪表盘——四张统计卡 + Token 用量、"没有按模型定价"的提示、账本说明行、费用构成（按执行者类型分段）、成本归因
  （Agent / 会话 / 子 Agent / 模型 / 工具）、消费趋势；`default/default` 的模型显示「未知模型」。推理链详情——五张统计卡新增费用
  （`¥0.0124`，不折行），步骤头部带执行者标签 / 模型 / 缓存命中 / 步骤费用 / 失败标签
- **顺带修掉的既有问题**：升级后首次启动时这次迁移新建的租户表不带租户条件（租户表探测跑在 Flyway 之前，`TenantLineHandlerImpl`
  对探测不到的表名按表名现查 `information_schema`，查不了库时按含租户列处理）；集成测试用的 `AgentServiceOnlyApplication`
  少了 `AutoConfigurationExcludeFilter`，所有基于 `LuminaAgentApplication` 的集成测试一直跑在"没有租户 SQL 过滤"的状态下；
  `ModelPricingDTO` 的价格标了 `@NotBlank`（校验即抛 `UnexpectedTypeException`，创建 / 修改定价走不通）；步骤的开始时间戳
  写进了 `steps` JSON；工具结果字符数带着方括号与包装；`el-tag--warning` / `el-alert--warning` 的文字颜色写成了品牌浅色
  （警示一直显示成靛蓝），语义色当文字改为亮色用基础色、暗色用 `-light`
- 测试：新增 `TraceCollectorCostLedgerTest`（5）、`TraceCollectorContextBindingTest`（4）、`LuminaTraceTracerAttributionTest`（10）、
  `AgentTypeHandlerStreamContextTest`（3）、`DefaultAgentExecutionEngineUsageTest`（4）、`DbCostSpanSinkTest`（14）、
  `CostLedgerServiceImplTest`（5）、`CostLedgerIntegrationTest`（4，真实 MySQL + V75，事务回滚）、`ModelPricingDtoValidationTest`（4）；
  `TenantLineHandlerImplTest` 补"启动检测之后才建出来的租户表"（共 8），`PlanExecuteAgentTest` +2（流式路径把 Trace 绑到规划调用）、
  `ChatModelFactoryTest` +2（按模型实例查协议）；`BudgetServiceImplTest`、`CostServiceImplTest`、`BudgetServiceUnitTest`、
  `CostServiceIntegrationTest`、`AgentExecutionChainIntegrationTest` 随账本口径调整；前端新增 `views/cost/__tests__/index.test.ts`（24）、
  `locales/__tests__/cost.test.ts`，`agent/__tests__/trace.test.ts` 19 → 31（费用卡片 / 步骤归因 / 明细接口）
- 真实进程冒烟（`scripts/cost/cost_ledger_smoke.sh`，真实模型）152 项通过：接口鉴权与入参校验 → 执行前基线（接口与账本 SQL
  对得上，回填行带 Agent 名与完整单价快照、单独成一类）→ ReAct 工具循环（账本按步骤落 MODEL / TOOL 行，与推理链步骤同 seq 同类型、
  步骤上带模型 / 协议 / 发起者）→ PlanAndExecute 异步任务 + 流式入口（Planner / Executor-N / Summarizer 都记得到）→
  MultiAgent 流式（Supervisor / 专家 / Summarizer 都是子 Agent，没有主 Agent 的行）→ 定价链（兜底价 → 配上定价后按模型定价，
  22 行每一行的费用都等于单价快照 × 用量）→ 汇总 / 趋势 / 归因 / 明细 / 预算与 SQL 一致 → 数据清回基线。
  落地中冒烟脚本自己修掉四处空转的断言：`mysql -B` 批量模式把 JSON 里的反斜杠再转义一层（改 `--raw`）、`CONCAT_WS` 跳过 NULL
  让工具行少三列、一条核对表达式少了右括号、明细与步骤的拼接多了一个空行
- 浏览器目检（亮 / 暗）：成本页的提示条（警示色）、归因表五个维度、费用构成、推理链详情的费用卡片与步骤标签；目检中修掉三处：
  费用卡片在 1440 视口下折成两行、归因里出现名称为 `default` 的模型行、警示标签 / 提示条显示成靛蓝
- 全量回归：后端 `mvn test` 2377 项运行（14 跳过，0 失败；上一基线 2311）；前端 vitest 52 文件 / 494 项通过（上一基线 454），
  `vue-tsc --noEmit` 与 `vite build` 通过
- 设计与边界见 `docs/zh/design/D7-span级成本归因设计方案.md`

#### D4 信创环境适配（可做的一半：排查结论成文 + 不依赖真实环境的代码侧修正）

- **范围**：路线图里的"信创交付包"= 毕昇 JDK + 麒麟 / 统信 + 达梦 JDBC + 东方通中间件的认证矩阵与适配文档（外加备案支持材料）。
  认证矩阵的每一格都要在真实环境里跑过才能填，手边没有这些环境。本次做另一半：对代码库做**完整的兼容性排查**
  （数据库 / 中间件 / JDK 与本地库 / 前端 / 部署脚本与镜像），逐项给出结论、改造方式与工作量，以及进真实环境后的验证步骤与
  认证矩阵模板——`docs/zh/deployment/信创环境适配指南.md`。**文中"预期可用"都是静态排查的结论，没有在信创环境里实测**
- **排查结论**：JDK / 操作系统层面预期平迁（x86_64 无障碍；aarch64 的本地库都有官方构建，需实测；龙芯因 GraalJS / Truffle 没有
  LoongArch 端口是阻断项——编排脚本引擎跑不起来）；默认不需要东方通 / 宝兰德（可执行 jar + 内嵌 Tomcat），war 改造的前置是
  中间件支持 Servlet 6.0；**数据库是主要工作量**——75 个迁移脚本全是 MySQL 方言（`ON DUPLICATE KEY UPDATE` 57 处、
  `INSERT IGNORE` 47 处、`ON UPDATE CURRENT_TIMESTAMP` 38 处、`ADD COLUMN … AFTER` 41 处…），运行时 SQL 里十几个 Mapper 用了
  方言函数、`.last("LIMIT …")` 26 处、`DELETE … LIMIT` 4 处，`DbType.MYSQL` 与 `information_schema` 租户表探测写死；
  **达梦没有 Flowable 的官方支持**，选型前先定工作流表的归属
- **事件流不被反向代理缓冲**（`lumina-framework`）：新增 `EventStreamBufferingFilter`（经 `EventStreamWebAutoConfiguration`
  注册到所有 MVC 服务）——响应的 Content-Type 是 `text/event-stream` 时带 `X-Accel-Buffering: no`，按响应的实际类型判断
  （三种设 Content-Type 的写法都拦到），不按路径或请求头猜。此前只有 OpenAI 兼容入口自己写了这个头，其余流式接口
  （Agent 执行 / AG-UI / 任务进度 / 公开分享对话）经 nginx 会被缓冲——页面上的流式输出"卡一会儿、一大段"，空闲超过 60 秒被掐断。
  前端镜像的 `nginx.conf` 样例在 `/api/` 里加 `proxy_buffering off; proxy_cache off; proxy_read_timeout 3600s;`
- **剪贴板在纯 HTTP 下的兜底**（`lumina-frontend`）：`copyText`（`@/utils/clipboard`）——有 Clipboard API 用它，没有或被拒绝时
  退回隐藏 textarea + `execCommand('copy')`。`navigator.clipboard` 只在安全上下文（HTTPS / localhost）里有，企业内网常用纯 HTTP
  部署——8 处复制按钮（分享链接、API Token、Webhook 密钥、绑定码、回调地址…）此前在那里全部只提示"复制失败"
- **前端构建可配**：`VITE_BASE_PATH`（子路径部署：静态资源、路由 `createWebHistory(import.meta.env.BASE_URL)`、分享 / 嵌入 / 回调
  地址 `appOrigin`、登录跳转 `appUrl`、图标 `%BASE_URL%` 都落到前缀下）；`VITE_BUILD_TARGET`（老内核的信创浏览器降构建目标，
  只降语法不补 API）。默认值不变（`/`、`modules`）
- **启动脚本**：`scripts/standalone.sh` 找进程原先只用 `jps`（JDK 自带），只装了 JRE 的机器上 `status` / `stop` / `restart`
  会误判成"未运行"——现在没有 `jps` 时按命令行找
- 部署指南补四条常见问题（经代理流式卡顿、HTTP 下复制失败、子路径部署、信创适配入口）
- 测试：新增 `EventStreamBufferingFilterTest`（4）、`utils/__tests__/clipboard.test.ts`（5）、`utils/__tests__/base.test.ts`（1）
- 验证：真实进程——流式接口的响应带 `X-Accel-Buffering: no`、普通 JSON 接口不带；浏览器——子路径构建（`VITE_BASE_PATH=/lumina/`）
  经 `vite preview` 打开 `/lumina/login` 应用正常挂载、资源从 `/lumina/assets/` 加载；非安全来源（`http://<内网 IP>:8765/…`，
  `navigator.clipboard` 为 undefined）下真实点击复制成功；默认构建与 `chrome86` 目标构建都通过。
  `nginx.conf` 的改动没有在本机执行过（本机没有 nginx / Docker），用的是 nginx 文档里的标准指令
- 全量回归：后端 `mvn test` 2381 项运行（14 跳过，0 失败；上一基线 2377）；前端 vitest 54 文件 / 500 项通过（上一基线 494），
  `vue-tsc --noEmit` 与 `vite build` 通过
- 排查明细、改造清单与验证步骤见 `docs/zh/deployment/信创环境适配指南.md`

#### 行业包样例 ×2（数字员工：政务服务 / 银行信贷）+ "一个工具都不用"

- **范围**：路线图里的"数字员工行业包 1-2 个"。本次交付包格式、安装 / 卸载脚本与两个**随机抽取**的样例——
  `packs/gov-service-guide`（政务小助：办事指南问答，不使用任何工具）与 `packs/bank-credit-precheck`（信贷预审助手：对公信贷
  资料预审，只用计算工具）。包里的机构、城市、材料、清单、指标口径**全部是虚构的样例数据**，不代表任何真实政策或制度
- **包 = 若干数字员工**：每个角色带职责（系统提示，名称 = Agent 类型，经 Prompt 管理发布）、工具白名单（角色包 → 分享中心 →
  Agent）、身份（用途 + 权限范围，D5）、评测集与发布门禁（D3）、预算规则、技能。`scripts/packs/pack.sh install|check|uninstall|list`
  一步到位，每创建一样资源就记进状态文件，中途失败也能卸干净
- **白名单支持"一个工具都不用"**（`lumina-agent-core`）：空白名单在引擎里的含义是"全部已发现工具"，只做问答的 Agent 此前
  没法声明"不要工具"（没人值守的执行里模型会去调要审批的工具，卡到超时）。白名单只写 `none` 即不注册任何工具
  （`AgentConfig.ToolConfig.NO_TOOLS`），编辑表单「可用工具」第一项就是它（与具体工具互斥）
- **D5 权限范围的两处失效**（`lumina-business-agent`）：收窄 = 配置工具 ∩ 权限范围，而"没配白名单"与"交集为空"在引擎里都是
  空列表 = 全部工具——没配工具白名单的 Agent（大多数 Agent 的默认状态）权限范围完全不生效；白名单与权限范围没有交集时反而
  放大成全部工具。现在：没配白名单按权限范围收窄，交集为空写成显式的 `none`；权限范围里没有有效工具名按"不额外限制"处理并告警。
  **行为变化**：此前给没配白名单的 Agent 设过权限范围的，升级后开始真正生效
- **删除 Prompt 后无法重建同名 Prompt**（`lumina-business-agent`）：唯一键 `uk_name_version(name, version)` 不看逻辑删除，创建时
  版本号固定写 1、新建版本只看未删除的行——删除后重建 / 新建版本都撞在已删除的行上，接口一直报"数据库操作失败"。版本号改为
  同名 Prompt（含已删除、跨租户）的最大版本 + 1（`PromptMapper.selectMaxVersionIncludingDeleted`），顺带去掉了这里的 `.last("LIMIT 1")`
- **Agent 编辑页回显与保存**（`lumina-frontend` + `lumina-business-agent`）：接口回包的 `tools` 是逗号分隔文本、`llmConfig` 是 JSON
  文本，表单直接当数组 / 对象用——已保存的工具与模型配置都不回显，保存时把整份表单默认值（gpt-4 + 脱敏后的空 Key）写回去。
  现在 `views/agent/formModel.ts` 在回包与表单之间换算；模型配置一节没改过就不提交（继承全局模型配置的 Agent 不会被写成表单
  默认值，并在表单里明确提示"运行时使用全局默认"）；编辑时 API Key 不再必填，改了配置但没重新输入 Key 时后端沿用已保存的 Key
  （`AgentController.keepSavedApiKey`）；更新接口 `tools` 传空数组 = 恢复为全部可用工具，不传 = 不改
- **评测门禁的失败原因**：取整到整数百分点后会与门槛显示成同一个数的值保留两位小数（"通过率 66.67% 低于门禁要求 67%"，
  此前是"67% 低于 67%"）
- 文档：`docs/zh/guides/行业包与数字员工样例.md`（包格式、写新包、权限范围语义、验证记录、已知边界）、`packs/README.md`；
  D5 设计文档补权限范围的三条规则；技术债清单新增 A29–A35
- 测试：新增 `AgentControllerUpdateTest`（8）、`views/agent/__tests__/formModel.test.ts`（12）、`AgentServiceImplToolScopeTest`（7）、
  `PromptServiceIntegrationTest` +3（真实 MySQL：删除后重建、跳过已删除版本、跨租户版本序列）、`PromptServiceImplTest` +2、
  `EvalGateServiceImplTest` +1、`DefaultAgentExecutionEngineToolkitTest` +2、`views/agent/__tests__/form.test.ts` +6（按接口真实形态 mock）
- 验证：真实进程——两个包安装（落库逐项核对）→ 评测门禁（真实模型，两轮各 5/5 通过）→ 在线执行（政务小助零工具、按提示词结构
  作答；信贷助手「模型 → `util.calculate` → 模型」得出 60.00%）→ 卸载 → 重装；引擎日志「成功注册 0 个 / 1 个」；权限范围
  A/B（没配白名单 + 范围 → 只注册范围内的 1 个；白名单与范围无交集 → 0 个）；浏览器——编辑表单亮 / 暗目检（「不使用任何工具」
  回显为勾选、具体工具禁用），真实保存两次（改描述：不带没改过的模型配置；只改模型名称：已保存的 Key 保留）。数据还原到开工前基线
- 全量回归：后端 `mvn test` 2404 项运行（14 跳过，0 失败；上一基线 2381）；前端 vitest 55 文件 / 520 项通过（上一基线 54 文件 / 500 项），`vue-tsc --noEmit` 与
  `vite build` 通过
- 边界：包内容是虚构样例；技能不按 Agent 绑定且目录注入默认关闭；知识库路径没有验证（模型 Key 下没有向量模型）；安装脚本只在
  单体模式下实测

#### Q4 收尾后的速赢包（A30 / A34 / A31 / A33 / A32 方言 / 流式主备切换 / Trace 线程绑定）

- **范围**：`docs/zh/roadmap/剩余事项与技术债（Q4收尾后）.md` 第四节原第 1、3 条——技术债清单里现在就能做、又不依赖外部条件的几项；
  另含做 A30 时发现的两处引擎缺陷，与 3.4 节那条"观察到的现象"的定位
- **A30：Agent 专属模型配置的「Provider 主备切换」不落库**（`lumina-business-agent` + `lumina-frontend`）：请求 DTO
  `CreateAgentDTO.LlmConfigDTO` 没有 `fallbackProviders` 字段，表单那一节填了也在反序列化时被丢掉（运行时 `AgentConfig.LLMConfig`
  是支持的）。现在 `LlmConfigDTO.fallbackProviders`（最多 5 个，`@Valid` 级联；协议字段兼容 `provider` / `modelType` / `type`
  三种写法）；回包逐个脱敏；更新时没重新输入 Key 的备选沿用已保存的——只沿用"同一个协议 + 模型 + 地址"的，换了供应商的旧 Key
  不带过去。编辑表单补上备选 Provider 的增删与回填
- **做 A30 时发现的两处引擎缺陷**（`lumina-agent-core`）：
  - **流式入口不走主备切换**：`ProviderFailover` 只有同步版，聊天 / AG-UI / OpenAI 兼容这些流式入口配了备选 Provider 也从来切不了——
    主 Provider 不可达时直接报错。新增 `ProviderFailover.streamWithFailover`：与同步版同一个切换条件（连接被拒 / 超时 / 429 /
    502 / 503 / 504），另加一条流式特有的约束——**只在"一个分片都还没发出去"时切换**（已经发了一半再切，客户端会收到两段拼接的
    答案；发了一半之后出错仍按原样以 ERROR 分片结束）。空补全（一次输出都没有）同样切下一个，最后一个 Provider 也没内容则正常结束
  - **主备链上的 Agent 是精简构建的**：`executeWithFailoverChain` 对每个 Provider 调的是单独的 `buildReActAgent`（只有名字 / 系统提示 /
    模型 / 工具集），与默认路径的 `createReActAgent` 不是一套——不带迭代上限（防死循环烧 Token 的那条限制在主备链上不生效）、不带
    结构化输出、不接知识库、Agent 名字固定写成 LuminaAgent。现在同步与流式共用同一条链，每个 Provider 都走
    `createReActAgent(config, llmConfig, systemPrompt)`；备选 Provider 的生成参数从"只继承温度与最大 Token"改为继承全部
    （topP / frequencyPenalty / presencePenalty），Key 留空 = 沿用全局 Key
- **A34：表单创建不了「继承全局模型配置」的 Agent**（`lumina-business-agent` + `lumina-frontend`）：创建时 API Key 必填且总是提交
  表单默认的模型配置——经脚本 / 角色包实例化的 Agent 可以没有专属配置（运行时用全局默认），表单做不到。后端新增
  `GET /api/v1/agents/model-defaults`（全局默认的协议 / 模型 / 地址、是否已配 Key，不含 Key 本身）；更新接口 `llmConfig` 传空对象
  `{}` = 清掉专属配置回到继承（null 仍 = 不改）。表单的模型配置一节加「使用全局默认模型配置」开关：配了全局 Key 时**新建默认继承**，
  开着时只显示一段只读摘要（协议 / 模型 / 地址 / Key 是否已配置），关掉才出现专属配置；没配全局 Key 而开关开着给警示条
  （这样建出来的 Agent 跑不起来）。编辑时把开关打开 = 提交 `{}` 清掉专属配置。**行为变化**：此前表单新建的 Agent 一律带一份专属
  配置（全局模型换个名字要逐个 Agent 改），现在默认跟着全局走
- **A31：评测 Run 不记模型与提示词版本**（`lumina-business-agent` + `lumina-frontend`）：`resolveModelInfo` 只从 Agent 专属配置读
  模型名，继承全局模型的 Agent 记成空；提示词名称 / 版本只从请求 DTO 读，门禁检查不传 → 空。门禁结论追溯不到当时用的是哪套配置。
  现在与在线执行（`AgentServiceImpl.buildExecutionConfig`）同一套解析：模型先专属、没有读全局默认；提示词先取请求里指定的版本、
  没有取该 Agent 类型当前生效的版本。同步执行的 Run 行与异步执行的占位行都在落库前写好；`EvaluationRunVO` 补
  `promptName` / `promptVersion`。评测页的历史列表副行与报告头显示模型 / 协议 / 提示词版本（老记录没有这些字段时不显示这一段）
- **A33：评测 Run / 门禁结论没有删除接口**（`lumina-business-agent` + `lumina-frontend` + `scripts/packs/pack.sh`）：评测的接口只有
  追加，卸载行业包、删评测集之后它们作为孤儿历史留着。新增 `DELETE /api/v1/evaluations/runs/{id}`（`evaluation:delete`，`@Audit`）；
  删除评测集改为**连带它的评测记录**，删除门禁改为**连带它的结论**。三类情况拒绝（409）并点名：正在执行的记录；被门禁 / 回归规则
  当作基线（`baseline_run_id`）的记录；被门禁 / 回归规则引用的评测集。被删的记录若曾被别的结论拿来对比过，那些结论的
  `baseline_run_id` 置空（不删结论）。评测页历史列表的「更多」里加「删除」（有确认）；`pack.sh uninstall` 先删门禁与预算规则，
  再按逆序删其余。**行为变化**：删除评测集从"只删评测集本身"变为"连同评测记录"
- **A32 的方言一处**（`lumina-business-agent`）：`SkillServiceImpl.loadContent` / `exportAllAsZip`、`PromptServiceImpl.selectActivePrompt`、
  `EvaluationServiceImpl.firstEnabledRule` / `latestBaselineRun`、`EvalGateServiceImpl.check` 共 6 处 `.last("LIMIT …")` 改为 Java 侧截断
  或排序取首条。运行时 `.last("LIMIT …")` 存量 26 → 19 处（剩下的是 D4 存量，进真实信创环境前统一清）
- **Trace 的线程绑定残留**（`lumina-agent-core`；D7 落地时记下的"观察到的现象"，这次定位了）：流式路径里 `startTrace` 在启动线程上
  设了 `TraceCollector.CURRENT` 与 `BaseContext.traceUuid`，`finishTrace` 却在流结束的那个线程（Reactor 信号线程）上跑——它无条件清
  **当前线程**的绑定，于是启动线程上的那一份没人清，线程池里的这个线程一直带着一次已经结束的执行，直到下一次 `startTrace` 覆盖；
  期间落在这个线程上、又不在 Reactor Context 里的调用（`InternalLlmClient` 这类走 ThreadLocal 兜底的）会被记到那次执行名下。反过来，
  收尾跑在一个已经属于另一次执行的线程上时，会把别人的绑定清掉。现在：流装配完成（`contextWrite` 之后）就在启动线程上解绑
  （`TraceCollector.detachFromThread`，只解 `CURRENT`——`BaseContext.traceUuid` 留给在调用线程上阻塞订阅的同步路径）；
  `finishTrace` 只清"是自己这一次的"绑定（`releaseThreadBinding`）
- 文档：技术债清单 A30–A34 标记已修；`剩余事项与技术债（Q4收尾后）.md` 新增 3.5 节（原因 / 修复对照）并把已做的两条从"下一步"里
  拿掉；D7 设计文档补后续变更；信创适配指南更新方言存量；`行业包与数字员工样例.md` 新增第 10 节「收尾后补修」；AGENTS.md 及镜像
  补检查项
- 测试（后端 +44）：新增 `EvaluationRunLifecycleTest`（12）、`DefaultAgentExecutionEngineFailoverTest`（4）；
  `ProviderFailoverTest` 9 → 19、`AgentControllerUpdateTest` 8 → 15、`TraceCollectorContextBindingTest` 4 → 8、
  `EvaluationServiceIntegrationTest` 5 → 8（真实 MySQL）、`DefaultAgentExecutionEngineTraceTest` 5 → 6、`EvalGateServiceImplTest`
  10 → 11、`PromptServiceImplTest` / `SkillServiceImplTest` 各 +1、`PermissionEnforcementWiringTest` 补新接口一行；
  前端 `views/agent/__tests__/formModel.test.ts` 12 → 16、`form.test.ts` 11 → 21、新增 `views/evaluation/__tests__/index.test.ts`（7）
- 验证（真实进程，真实模型）：`scripts/agent/model_source_smoke.sh` 46 项通过——全局默认查询接口；不带模型配置创建的 Agent 落库为
  继承（`llm_config` 为 NULL）、执行走全局模型；备选 Provider 落在运行时读取的 `fallbackProviders` 下；Key 回包脱敏、更新不重输时
  保留、换了协议的旧 Key 不带过去；**主 Provider 指向不可达地址时流式与同步都由备选答出**（日志「流式 Failover 尝试」/「Failover
  尝试」，推理链有步骤、账本有行）；`llmConfig: {}` 清掉专属配置。`scripts/eval/run_lifecycle_smoke.sh` 47 项通过——评测记录的
  模型 = 全局默认、协议 openai、提示词 = 当前生效版本；请求显式指定提示词版本时按指定的记；异步占位行同样带模型 / 提示词；删除被
  门禁当基线的记录 → 409 并点名门禁、删除被门禁引用的评测集 → 409；删除门禁后结论一并消失，之后记录与评测集可删。行业包
  `install --check` → `uninstall`：评测记录带模型 / 协议 / 提示词版本，卸载删 8 项（含评测记录），门禁结论随门禁消失。
  浏览器 1440×900 亮 / 暗：新建表单默认"使用全局默认模型配置"并显示全局的协议 / 模型 / 地址，关闭后出现专属配置与备选 Provider；
  编辑页回填两条备选（Key 不回显）；评测页历史列表的副行、报告头的配置行、「更多」里的「删除」与确认文案；表格在两套主题下都在
  1064px 内；「更多」里的「删除」用 danger 色与「标记基线」区分（下拉挂在 body 下，scoped 样式要用 `:global`）。数据还原：57 张表与
  开工前基线一致；Redis 按键清单核对没有本次新增的键（黑名单 / 记忆 / 身份快照键的签发时间或剩余 TTL 都早于本次）
- 全量回归：后端 `mvn test` 2448 项运行（14 跳过，0 失败；上一基线 2404）；前端 vitest 56 文件 / 541 项通过（上一基线 55 文件 / 520 项），`vue-tsc --noEmit` 与
  `vite build` 通过
- 边界：主备切换只对 ReAct 类型生效（PlanAndExecute / MultiAgent 本来就不走这条链）；备选 Provider 的 Key 回包不回显，表单里留空 =
  沿用；升级前的评测记录没有模型 / 提示词字段；评测记录的删除不可恢复（没有回收站）

#### 行业包知识库路径打通（硅基流动免费向量模型；范围检索 / 删除级联 / 重启重建）

- **范围**：`剩余事项与技术债（Q4收尾后）.md` 2.1 节「行业包知识库路径验证」——此前用的模型 Key 下没有向量模型，
  `knowledge/*.md` 没有自动安装、知识库路径没验证过。本次用硅基流动的 `BAAI/bge-m3`（OpenAI 兼容、1024 维）在真实进程里
  把"新建知识库 → 上传 → 挂到数字员工 → 执行 → 删除 → 重启"走了一遍，基本路径可用，同时暴露并修掉下面几处缺陷
- **范围检索：候选池被别家挤掉**（`lumina-agent-core`）：向量库的 top-K 发生在过滤之前，Agent 的检索先按 limit 取再按挂载的
  知识库过滤——前 K 个候选若是别的知识库里相近的片段，过滤后就不剩几个。两个租户装同一个行业包（内容相同、得分一样）、
  同一个租户装两个相近的包都会这样：复现时挂了知识库 A 的 Agent 只拿到 1 条（本应 3 条），诱饵先入库时为 0。新增
  `ScopedRetrieval`：先按候选池取（`lumina.rag.retrieve.pool-size`，默认 50）、再按范围过滤、截回 limit；Agent 的检索
  （按挂载的知识库）与知识库页的检索（按租户）都走它
- **删除不干净**（`lumina-business-agent`）：删除知识库只删知识库与挂载关系，文档记录、chunk 原文、向量都留着——列表里还看得到、
  关键词路还搜得到、向量一直占着候选位；删除文档不删 chunk 原文，混合检索时已删除的内容照样命中。现在删除文档三处一起删，
  删除知识库连带删文档；启动时把之前留下的孤儿文档与 chunk 补齐清掉（`KnowledgeIndexStartup`，只在 RAG 启用时）
- **内存向量库重启即丢**（`lumina-business-agent`）：默认的 `RAG_STORE_TYPE=memory` 重启后向量没了，文档却仍显示"已完成"，
  Agent 悄悄不再带知识（复现：重启后 `RAG_SOURCES` 消失、检索为空）。现在启动时按 MySQL 里的 chunk 原文重建索引：只补
  "用当前向量模型入库、文档与知识库都没删"的 chunk（换了向量模型的文档要重新上传——旧向量与新查询不可比），分批向量化，
  重建后的向量 id 回写到 chunk 与文档记录上，删除仍然找得到向量
- **RAG 未启用时入库"假成功"**（`lumina-business-agent`）：没有向量模型时三条入库路径都跳过向量化、照样记 `status=1`，
  文档显示已完成却检索不到。现在上传 / 文本入库当场报 `RAG_NOT_ENABLED`（31004），提示怎么开
- **跨表字符串比较撞上排序规则**（`lumina-business-agent`）：库里的表混用四种排序规则，`lumina_knowledge_document`
  （utf8mb4_unicode_ci）与 `lumina_knowledge_chunk`（utf8mb4_0900_ai_ci）按 uuid 关联会报 "Illegal mix of collations"——
  启动重建的第一版就是在这里失败的（单测的 mock 看不出来，真实进程一启动就报）。改为两步：先查文档 uuid，再按页传给
  chunk 表；`KnowledgeServiceIntegrationTest` 在真实库上守着这些语句
- **行业包随包安装知识库**（`scripts/packs/pack.sh` + `packs/README.md`）：`pack.json` 顶层的 `knowledge` 现在随包安装——
  建一个知识库、上传 `knowledge/*.md`、挂给包里的每个数字员工；卸载删知识库（连带文档）。`--no-knowledge` 跳过（进程没配
  向量模型时）；两份知识文档去掉了写给运维的操作说明（它会作为"知识"被检索到、注入模型）。README 补进程侧的前提与换向量
  模型的注意事项
- 测试：新增 `ScopedRetrievalTest`（6）、`KnowledgeIndexStartupTest`（2）；`DefaultAgentExecutionEngineRagTest` 10 → 12、
  `KnowledgeServiceImplTest` 5 → 14、`KnowledgeServiceIntegrationTest` 8 → 12（真实 MySQL：删文档清 chunk、按知识库删文档、
  未启用时报错、启动维护语句能在混用排序规则的真实库上跑通）、`KnowledgeBaseServiceIntegrationTest` 5 → 6（删知识库连带文档与 chunk）
- 验证（真实进程，硅基流动 `BAAI/bge-m3` + 真实对话模型）：新增两段式冒烟 `scripts/kb/knowledge_smoke.sh`——第一段 28 项：
  三份文档入库、诱饵（近乎相同的内容）先入库时挂了 A 的 Agent 仍拿到自己文档的全部片段且没有诱饵内容、没挂知识库的 Agent
  不检索、挂 B 的拿不到 A 的、租户检索、删文档三处同删、删知识库连带；重启后第二段 27 项：知识还在、`RAG_SOURCES` 照常、
  向量 id 回写一致、删除仍然干净、17 张表回基线。行业包 `install --check`：知识库 #727 随包建好并挂上，评测门禁通过，
  数字员工执行带 `RAG_SOURCES`；`--no-knowledge` 安装不建知识库；`uninstall` 删除 9 项（含知识库），文档 / chunk / 挂载全清
- 边界：样例包的知识文档与系统提示是同一份内容（不配向量模型也能答），知识库是补充路径；混合检索（`RAG_HYBRID_ENABLED`）
  的关键词路与向量路去重键不同（`chunkId` 取法不一致），本次没有启用也没有修；`visibility = PUBLIC` 的知识库运行时并不自动
  可检索（只按挂载过滤），属既有语义；`lumina_knowledge_chunk` 的全文检索仍是 MySQL 方言（D4 存量）

### 工具审批可用化（真实 LLM 全链路验收 + 会话模式传播修复）

- **真实模型全链路验收**：使用 OpenAI 兼容接口（`https://maas-api.antdigital.com/v1`，模型 `deepseek-v4.1-flash-1214`——接口不返回价格，取最便宜的 flash 档）在单体模式 + 前端浏览器里走通：聊天页出现确认卡 → 批准 → 工具执行 → 模型继续回答（截图核验）；拒绝后工具不执行；PLAN 阻断非只读、放行只读；YOLO（持权限）不弹确认；普通用户请求 YOLO 被服务端降级 BUILD 并由管理员批准；审批请求生成带 `refId` 的通知；OpenAI 兼容接口（API Token）不弹确认直接执行且不产生审批通知；会话历史落库
- **修复：会话模式未随 Reactor 上下文传播**。会话模式存在 `BaseContext` 的 ThreadLocal 里，但只注册了登录上下文与会话 ID 的传播；工具在线程池线程（boundedElastic）上执行时 `getSessionMode()` 读到 null，被当成非交互入口——真实环境下 BUILD 模式的 `util.httpRequest` 未经确认就执行了（单测在同一线程调用管线，没暴露出来）。新增 `SessionModeThreadLocalAccessor` 并注册到 `ContextPropagationAutoConfiguration`；`ContextPropagationTest` 补嵌套 `subscribeOn` 下的传播用例（framework 116 → 117）
- 实现记录与验收明细见 `docs/zh/design/B1-工具审批可用化设计方案.md`

### 安全：身份快照 v2（会话撤销即时生效，Redis 不可读时 fail-closed）

- **每个请求确认会话仍然有效**：签名与有效期通过之后，网关（微服务）与单体过滤器读取同一份 Redis 数据、使用同一段判定规则（`lumina-common` 的 `IdentityRevocationPolicy`），一次 `MGET` 取齐黑名单、身份快照、租户状态。下发给业务服务的角色、权限以身份快照为准，不再使用签发时写进 JWT 的副本
- **身份快照**（`user:identity:{userId}`，JSON：角色、权限、启用状态、会话下限 `minIat`；TTL = JWT 有效期 + 24 小时）：登录写入并保留已有 `minIat`；角色 / 权限 / 账号变更**提交后**只刷新受影响用户的快照（按角色、按权限反查用户，三条 SQL 批量取数）；刷新失败退而清除快照（要求重新登录），不留下过期权限
- **即时生效**（取代此前的"权限缓存最长 30 分钟"）：停用账号（401 `errCode=1006`）、删除用户、重置密码、自助修改密码、强制下线（401 `errCode=1005`）——撤销在事务内完成，撤销失败则操作一并失败；角色 / 权限调整提交后下一个请求即生效；强制下线此前只移除在线列表、Token 仍然有效，现已真正撤销会话
- **租户状态**（`tenant:state:{tenantId}`）：停用或到期后该租户全部用户的会话与 API Token 立即被拒（403，`errCode` 13003 / 13005），重新启用或续期后恢复；启动时全量同步一次（`TenantStateInitializer`），登录时续期
- **API Token**：校验路径每次补一次账号启用 / 租户可用判断；账号停用、删除时同时清掉该用户全部 Token 的校验缓存（5 分钟缓存窗口内也即时失效）
- **Redis 不可读时 fail-closed**：新增 `lumina.security.revocation.fail-mode`（默认 `closed`，环境变量 `LUMINA_REVOCATION_FAIL_MODE`）。`closed` 时无法确认撤销状态即拒绝并返回 503（`errCode=503`）；`open` 才退回只信 JWT claims 的旧行为。网关与业务服务各读一份同名配置
- **前端**：HTTP 502 / 503 / 504 只提示"服务暂不可用"且不清 Token、不跳登录页（此前只认 401，503 会落入通用错误）；401 / 403 / 409 优先展示服务端 `msg`（"账号已被停用""租户已禁用""请求正在处理中"）；修改密码成功后清本地会话并回登录页（服务端已撤销当前会话）
- **清理**：删除从未被使用的旧权限缓存（`user:permissions:` / `role:permissions:` / `user:permissions` 系列方法与 `user:perms:` 快照），`RedisCacheManager` 新增身份快照、租户状态、批量 `multiGet` 与字符串编码的黑名单；黑名单写入改为字符串编解码以便与快照一次取齐
- **升级提示**：旧 Token 没有身份快照，升级后首次请求返回 401（`errCode=1005`）要求重新登录一次；Redis 数据丢失后同理（fail-closed，不降级信任 JWT claims）
- 新增用例：common 26（撤销判定 18、快照编解码 8），framework 5（fail-mode 绑定 3、提交后执行 2），base 60（身份服务 30、租户状态 8、在线用户 6、认证 4、用户 9、角色 1、权限 2），gateway 10（JWT 过滤器按快照下发身份、会话失效各码、503 fail-closed / fail-open、单次往返），standalone 12（过滤器首次有测试：身份注入、降级、401 / 403 / 503、身份头剥离、API Token 分支），前端 9（`resolveHttpError` 8、`clearSession` 与登出容错 1）

### 安全：租户登录企业级（租户编码 / 子域名、启停与到期即时生效）

- **登录按租户识别**：`LoginDTO` 新增 `tenantCode`（大小写不敏感；`PLATFORM` 为平台租户保留编码）。识别顺序：显式编码 → 访问域名（`lumina.tenant.login.base-domain`，`acme.app.example.com` → 租户 `ACME`，只认一级子域名）→ 兼容 `tenantId` → 平台租户（`allow-platform-login` 默认 true，系统管理员无需填写编码）→ 拒绝（`errCode=13007`）。`require-code=true` 时上述默认不再生效
- **登录页配置接口**：`GET /api/v1/base/auth/login-config`（白名单，无需登录）返回租户字段呈现方式（`hidden` / `optional` / `required`）与按域名识别出的租户；前端登录页据此显示"租户编码"字段（记住上次填写，留空为平台账号），`hidden` 时提示"正在登录到 XX"
- **登录与每次请求都校验租户状态**：租户停用 / 到期不能登录（13003 / 13005）；已登录会话由每次请求的租户状态判断即时拒绝（见上一节）
- **启停独立成接口**：`PUT /api/v1/base/tenants/{id}/status`（`system:tenant:update`，写审计；前端租户页此前调用的就是这个接口，服务端一直没有实现）。平台租户、当前登录所在的租户不能停用（400）；重复设置幂等；提交后刷新租户状态缓存
- **资料更新不再能顺手改状态或编码**：`updateTenant` 只更新名称、联系人、电话、邮箱、过期时间；`expireTime` 必须晚于当前时间（过去的时间等于立即停用，必须走启停接口）；`permanent: true` 清除过期时间（`updateById` 跳过 null 字段，显式 `set null` 写入——真进程冒烟发现并修复）；创建租户时编码统一转大写、校验字符集并拒绝平台保留编码；平台租户与当前登录租户不能删除
- **统一租户编码规则**：字母、数字、下划线、连字符，2–50 位，存储大写，登录查找大小写不敏感（`UPPER(tenant_code)`）；前端租户表单补上过期时间字段与"永久"展示
- 新增用例：base 26（租户登录服务 17：识别顺序各分支、域名解析各形态、登录页配置；租户服务 9：编码规范化与保留码、资料更新、过期时间设置 / 清除 / 校验、启停与保护、幂等），前端 7（登录页租户字段：hidden / optional / required、记住与清除、校验、配置读取失败兜底）
- **真实进程验证（单体模式）**：73 项 HTTP 断言全过——登录页配置、按编码登录 / 未知编码 / 无编码、角色增删即时生效（同一 Token 403 ↔ 200）、强制下线、停用账号、自助改密与管理员重置密码、API Token 与租户停用、租户到期（403 13005）与续期恢复、平台租户与当前租户保护、过期时间落库与清除、登出

### 可靠性：执行请求幂等（不再自动重试 POST 流 + 服务端 Idempotency-Key 护栏）

- **问题**：前端 `fetchEventSource` 对 POST 流在错误时按退避自动重连最多 5 次，每次都重新执行 Agent（重复扣费、重复写会话、重复触发工具）；服务端没有任何幂等保护
- **前端**：`streamExecuteAgent` / `streamExecuteMultimodalAgent` 改为不做任何自动重试——连接被拒或中途断开只回调一次 `onError` 并停止（`onerror` 必须 throw 才能让库停止重连）；HTTP 错误解析服务端 `R.msg`（401 / 403 / 409 / 503 的具体原因直接展示）；主动中断不报错也不触发 `onClose`。对话页失败处提供显式"重试"按钮：重试是一次新的发送动作，带新的幂等键，不重复插入用户消息，重试进行中不可再点。任务进度流（只读 GET）保留自动重连，但 4xx 立即停止、最多 5 次
- **服务端**（`IdempotencyGuard`）：控制台六个执行入口（同步、多模态、流式、多模态流式、对话、异步提交）读取 `Idempotency-Key` 请求头，按 `幂等键 + 操作域 + 租户 + 用户` 用 Redis SET NX 占用 30 分钟窗口；重复到达返回 409（`errCode=1007`），不会触达 Agent，对话端点不会多建会话。不传该头的调用方不受影响；空任务校验先于占键；Redis 故障时异常上抛（不放行）
- 新增用例：business-agent 16（护栏 7、控制器六个入口的先后顺序与重复拒绝 9），前端 17（流函数 12：幂等头、不重试、错误体解析、中断、关闭、多模态 JSON、进度流；对话页重试 3；请求键格式 2），framework 6（SSE 异常解析器）
- **SSE 端点上的业务错误**（`EventStreamExceptionResolver`，真进程冒烟发现）：`GlobalExceptionHandler` 按"HTTP 200 + R JSON"返回，但 `produces = text/event-stream` 的端点客户端只发 `Accept: text/event-stream`，JSON 响应过不了内容协商，业务异常（含 409 重复提交、404 Agent 不存在、403 无权限）变成没有可读消息的 HTTP 500。现对只接受事件流的请求直接按错误码对应的 HTTP 状态写出 `R` JSON，前端 SSE 客户端在 `onopen` 阶段拿到状态码与 `msg`；接受 JSON 的普通接口不受影响
- **真实进程验证**：单体模式启动后对同一 `Idempotency-Key` 连续发送 `POST /api/v1/agents/{id}/execute/stream`——第一次 HTTP 404（Agent 不存在，说明已越过护栏进入业务），同键第二次 HTTP 409 / `errCode=1007`「请求正在处理中，请勿重复提交」，换新键后重新进入业务；`POST /api/v1/agents/{id}/chat` 同键第二次返回 `code=409` / `errCode=1007`

### 工具审批：审批职责分离（配置审批人后发起人不能自批）

- **单一条规则**（`ToolApprovalService.canDecide`）：持有 `agent:tool-approval` 的用户始终可以决定；配置了 `lumina.agent.tool.security.approver-user-ids` 时，只有名单里的审批人可以决定——**发起人即使是租户管理员也不能批自己的调用**（"发起人自审"在企业里通常不被接受）；未配置审批人名单时保持发起人本人或持权限者可决定
- **两端一致**：决定端点（`PUT /api/v1/agents/tools/approvals/{approvalId}`）的授权与通知 / 确认卡上的 `canDecide` 字段用同一个规则计算，按钮显隐与服务端校验不会对不上；越权返回 403
- 新增用例：business-agent 5（决定端点 4：配置审批人后发起人不能自批、名单内审批人无需权限即可决定、发起人同时在名单内可决定、持权限者不在名单内也可决定；确认卡 `canDecide` 1）

### 可靠性：RocketMQ 消费者启动韧性 + 异步任务投递回退

- **问题**：starter 2.3.0 在 `postProcessAfterInitialization` 里同步创建并启动消费容器，启动时 broker / name-server 不可用直接让整个应用启动失败；启动成功后 broker 中途宕机则消费者可能"活着但不消费"，没有任何信号；异步任务投递 MQ 的异常未捕获，任务停在 `QUEUED`
- **替代后处理器**（`ResilientRocketMQMessageListenerBeanPostProcessor`，继承 starter 的实现）：以 starter 的 bean 名注册（`RocketMQListenerConfiguration` 检测到同名 bean 定义后不再注册它自己的后处理器）；消费者启动失败时记录错误、应用照常启动，监听器进入后台重试（10 秒起步、每次 +10 秒、60 秒封顶；上下文刷新完成前不并发修改 bean 定义）。仅在配置了 `rocketmq.name-server` 且未排除 `RocketMQAutoConfiguration` 时启用（单体模式与测试配置不介入）
- **可观测**：健康检查 `rocketmqConsumers`（全部运行 `UP`，有重试中为自定义状态 `DEGRADED` 并列出消费者组、尝试次数、最后错误；不是 `DOWN`，`/actuator/health` 聚合仍为 `UP`，避免探针在 broker 故障时把全部实例重启或摘流）；指标 `lumina_rocketmq_consumer_retrying`
- **异步任务回退**：`AgentTaskServiceImpl.dispatchTask` 投递失败时记录错误并回退本地线程池执行
- 新增用例：framework 16（启动状态 4、健康指示器 4 含聚合验证、配置条件 3、后处理器 5），business-agent 2（MQ 投递成功走 MQ、失败回退本地）

### 修复

- **单体 fat jar 启动失败**（`lumina-agent-core/pom.xml`）：`dashscope-sdk-java` 传递依赖带入 `slf4j-simple`，与 Spring Boot 的 Logback 两个 SLF4J 实现并存，`java -jar` 启动报 `LoggerFactory is not a Logback LoggerContext`。排除该依赖，日志实现由应用决定
- **在线用户列表不清理失效记录**（`OnlineUserServiceImpl`）：在线记录没有过期机制，被删除、被强制下线（未走登出）的用户永远显示在线。读取时把登录时间早于一个 Token 有效期的记录视为已下线并清除；删除用户时移除在线记录
- **租户"改为永久有效"未落库**（`TenantServiceImpl`）：MyBatis-Plus `updateById` 默认跳过 null 字段，清除过期时间必须显式 `set null`（真进程冒烟发现）
- **停用保护**：不能停用当前登录的账号与系统管理员；创建租户时编码统一大写

### 已知问题（未在本版本修改）

- `JacksonConfig` 为 `ObjectMapper` 注册的自定义 `JavaTimeModule`（`yyyy-MM-dd HH:mm:ss`）与 builder 自动注册的同名模块冲突被 Jackson 忽略，接口日期时间实际以 ISO-8601 收发。修正属于全局格式变更，需单独评估；新增字段按约定使用 `@JsonFormat`

### 工具审批可用化（路线图 B1 批次 1：后端通路）

- **只读性在工具源头声明**（`@AgentTool.readOnly`，`EnhancedToolManager` 扫描时写入 `ToolDefinition.readOnlyHint`）：修复 v3.13 的前置缺陷——默认只读名单 `readonly-tools` 写的是分类名（`util.search` / `util.time` / `util.math`），分类器比对的却是工具名，出厂配置下没有任何内置工具可判定为只读。现标注 10 个无副作用的内置工具：`util.loadSkill`、`util.getArtifact`、`util.getCurrentTime`、`util.webSearch`、`util.calculate`、`a2a.getAgentCard`、`base.getUser`、`base.getCurrentUserContext`、`base.hasPermission`、`base.listTools`；`util.httpRequest`、`a2a.callAgent`、`code.execute` 不标
- **行为变化**：默认 `readonly-tools` 清空（配置项保留，用于给无法改源码的第三方工具补标）。出厂配置下 PLAN 会话模式放行上述只读工具，Explore 型 agent 的默认工具面不再为空
- **审批登记跨实例可用**（`ToolApprovalRegistry`，替代进程内的 `ApprovalPendingRegistry`）：待审批记录写入 Redis（存活时间 = 审批超时 + 60 秒）。本实例上的决定立即唤醒，其他实例上的决定每秒轮询得知。终态写入前先抢决定权（`RedisCacheManager` 新增 `setIfAbsent`，SET NX 原子操作），多实例、多人同时决定时严格只有一个生效
- **决定端点授权下沉**（`ToolApprovalService`）：接口注解由 `agent:tool-approval` 放宽为 `agent:execute`，实际生效的授权是服务层的三条规则——记录待确认且未过期、与记录同租户、发起人本人或拥有 `agent:tool-approval`。发起人可以确认自己的调用，租户管理员可以审批他人的调用；越权返回"无访问权限"。决定操作写审计（`tool_approval` / `UPDATE`）
- **权限回填**（迁移 V60）：给存量 `TENANT_ADMIN` 角色补 `agent:tool-approval`（V50 只授给了 SUPER_ADMIN，存量租户的管理员此前批不了）。只增不改、可重复执行；回滚条件见迁移头部说明书。回填的权限在用户的权限缓存（最长 30 分钟）到期或重新登录后生效
- **审批等待移出工具执行超时**（`ToolDefinitionToAgentToolAdapter` 拆为两段）：此前 `.timeout(executionTimeoutMs)` 包住全过程，人工审批的等待会消耗 60 秒的工具超时。一旦审批超时超过工具超时，调用会"已按超时返回错误、底层却照常执行"，有副作用的工具就脱离了模型与用户的感知（此前没出事，只因为审批超时 30 秒小于工具超时 60 秒）。现前置段（熔断检查 → 参数提取 → PreToolUse 钩子 → 安全管线含审批等待）不计时，执行段计时；流被取消时等待被中断，按未批准处理
- **审批超时默认值**：`approval-timeout-seconds` 由 30 调为 120 秒（人工确认需要看清确认卡）
- **参数预览脱敏**（`ToolParamsPreview`）：审批记录保存脱敏后的参数预览——键名包含 authorization / api-key / password / secret，或以 token 结尾的值一律掩码，截断到 500 字符；参数不是合法 JSON 时不回显原文
- **可观测**：新增指标 `tool.approval.total`（标签：工具名、结果 approved / rejected / timeout / unavailable）与 `tool.approval.wait.duration`（审批等待时长）；每次审批结束输出结构化日志（approvalId、工具、会话、发起人、结果、等待毫秒数）。指标故障不影响审批结果
- **默认策略**：批次 1 交付时 `enabled` 仍为 false、`approval-tools` 仍为空，出厂状态下管线不执行；同一版本内的批次 4 把默认策略改为"非只读操作需要确认"，见下方批次 4。设计方案见 `docs/zh/design/B1-工具审批可用化设计方案.md`
- 新增 50 个用例：agent-core 12 个（出厂配置只读判定回归、真实扫描路径、参数预览脱敏、两段执行的超时与取消语义），business-agent 38 个（决定端点授权矩阵、登记与等待、跨实例决定、超时与中断、Redis 不可用、审批指标、V60 迁移）；另有 3 个已有用例改用真实工具名

### 工具审批可用化（路线图 B1 批次 2：通知里的批准 / 拒绝）

- **通知文案面向用户**（`NotificationToolApprovalPort`）：标题"工具调用确认：{工具名}"，正文包含原因、脱敏后的参数摘要（截断到 200 字符）、会话标识与确认时限；去掉"请 POST …"的接口指引。通知的 `refId` 即审批 ID
- **接收人**：未配置审批人时通知发起人自己确认；配置了 `approver-user-ids` 时通知审批人，并另给发起人发一条知会
- **通知里可以直接批准或拒绝**：通知弹层（`AppHeader.vue`）和通知中心页对 `refType = TOOL_APPROVAL` 的条目渲染"批准 / 拒绝"按钮（新组件 `ToolApprovalActions`），处理过的显示结果标签；处理完毕后通知静默标记已读。返回 false（已被处理或已超时）时给出提示；越权由全局拦截器提示，按钮保留可重试
- **审批端点迁到 `/api/v1/agents/tools/approvals/{approvalId}`**：v3.11 的原路径 `/agents/tools/approvals` 不在 `/api` 前缀下——不在网关路由（`/api/v1/agents/**`）和前端开发代理（`/api`）的范围内，也不经过初始化登录上下文的拦截器，服务层拿不到租户与用户，从未通过界面或网关调用成功过。旧路径不保留
- **行为变化**：通知弹层的正文支持换行（`white-space: pre-line`），多行通知不再挤成一行
- **尚未做的验证**：设计里批次 2 的验收标准是全栈跑通"触发审批 → 通知弹层点批准 → 工具执行"。这需要模型真实调用工具，当前环境没有可用的模型密钥，没有做；已有用例覆盖的是 HTTP 接线与全链路集成（审批端口 → 通知落库 → 决定 → 等待方放行）
- 新增 18 个用例：后端 8 个（通知文案与接收人 3 个、HTTP 接线 3 个——路径、登录上下文、参数，全链路 2 个——审批端口 → 通知落库 → 决定 → 等待方放行），前端 10 个（操作按钮 7 个、通知中心页 3 个）

### 工具审批可用化（路线图 B1 批次 3：对话内的确认卡）

- **确认卡**：Agent 需要人工确认时，对话流里推送 `TOOL_APPROVAL_REQUIRED`，聊天页在回复位置渲染确认卡（`ToolApprovalCard.vue`）：工具名、原因、可展开的参数摘要（已脱敏）、剩余秒数、批准 / 拒绝按钮。没有决定权限的人只看到"等待审批人处理"。批准或拒绝后卡片转为结果态并留在本次对话里，切换会话时清空
- **结果事件**：`TOOL_APPROVAL_RESULT` 携带结论（批准 / 拒绝 / 超时 / 未能送达审批）与等待时长。只有在确认卡确实送达（该会话有流在订阅）时才推送
- **接入方式**：新增 `ConversationStreamBridge`，按会话持有流的通道，流式入口把引擎的流与它合并；同一会话再次发送时新流接管旧通道。OpenAI 兼容接口对这两个事件不做映射，行为不变
- **会话模式开关**：聊天输入区新增规划 / 执行 / 自动三段选择，默认"执行"，随请求带上 `sessionMode`。"自动"只对持有 `agent:tool-approval` 的用户显示，切换前弹确认；刷新页面回到默认，不沿用上一次的选择
- **边界**：决定提交时审批已被别处处理或已超时，卡片显示"已在别处处理，等待执行结果"，不猜结论，以流里的结果事件为准；审批事件载荷不是合法 JSON 时不建卡，也不会拼进回答
- **修复**：同一会话的新流接管旧流后，旧流关闭时不再连带关闭新流的通道（写测试时发现）
- **尚未做的验证**：设计里的验收标准是全链路——模型真实调用工具 → 聊天页出现确认卡 → 批准后工具执行、回复继续，并截图核验。这需要可用的模型密钥，当前环境没有；已有用例覆盖的是通道接管、事件发布时机与前端的事件处理
- 新增 50 个用例：后端 10 个（通道桥接 7、审批端口的事件发布 3），前端 40 个（事件解析 12、确认卡 15、对话组件 13）

### 工具审批可用化（路线图 B1 批次 4：默认策略）

- **行为变化：非只读操作默认需要确认**。出厂配置下，控制台里 Agent 调用"会修改数据或对外发起请求"的工具（`util.httpRequest`、`a2a.callAgent`、未标注只读的 MCP 工具、写文件的代码执行）时会停下来等用户确认，120 秒内未确认按拒绝处理；可证明只读的工具直接执行。此前出厂状态下安全管线整个不执行（`enabled=false`），任何工具都直接运行
- **生效范围**：控制台的同步、多模态、流式、多模态流式、对话五个端点——请求不带 `sessionMode` 时按"执行"处理。OpenAI 兼容接口、A2A、异步任务、工作流没有人在环，不带会话模式，行为与此前一致（只有 `approval-tools` 名单生效）。管理员如需这些入口也确认，打开 `external-ask-non-readonly`，确认经通知完成
- **三种会话模式的服务端语义**：规划——非只读调用直接拒绝；执行（默认）——非只读调用转确认；自动——全部直接执行。自动模式只对持有 `agent:tool-approval` 的用户生效，其他用户请求时服务端降级为"执行"并记录告警，不依赖前端隐藏选项
- **实现**：新增拦截器 `NonReadOnlyApprovalInterceptor`（排在会话模式拦截器之后，只产出"转确认"，不产出拒绝）。默认值变更：`lumina.agent.tool.security.enabled`、`readonly-auto-approve` 由 false 改为 true；新增 `ask-non-readonly`（默认 true）、`external-ask-non-readonly`（默认 false）。两份出厂配置模板（单体 `application.yml`、Nacos 的 `lumina-agent-service.yaml`）补了这一段
- **回退**：只想关掉默认确认、保留名单策略，设 `ask-non-readonly: false`；设 `enabled: false` 则整个管线不执行，会话模式也随之失效。配置项说明见 `docs/zh/deployment/配置说明.md` 的"工具安全与审批配置"
- **顺带修复**：同步多模态端点 `POST /api/v1/agents/{id}/execute/multimodal` 此前一直丢弃请求体里的 `sessionMode`，现与其他端点一致
- **已知限制**（设计方案第八节）：等待确认的请求占用一个线程；浏览器类 MCP 工具没有只读标注，执行模式下每次都会弹确认，可切到"自动"，或由管理员把它们加入 `readonly-tools`
- **真实进程验证（单体模式）**：启动 standalone 后用租户 1 的两个临时用户走 HTTP——普通用户不传 `sessionMode` 时服务端日志为 `mode=BUILD`，传 YOLO 时降级为 BUILD 并告警；租户管理员（经 V60 回填持有 `agent:tool-approval`）传 YOLO 时为 `mode=YOLO`，传 PLAN 时为 `mode=PLAN`；流式端点不传模式时同样为 BUILD；普通用户创建 Agent 返回 403，租户管理员成功。模型调用之前的整条链路走通
- **尚未做的验证**：出厂配置下的全链路验收（执行模式弹确认卡、自动模式不弹、规划只放行只读、OpenAI 兼容行为不变）需要模型真实调用工具，当前环境没有可用的模型密钥。已做的替代验证：三个内置拦截器加默认分类器真实组装成整条管线的 13 个用例；真实 Spring 上下文里的装配 6 个用例（默认值绑定、拦截器收集与顺序、审批端口）；两份配置模板按 Spring Boot 绑定规则与代码字段对账 3 个用例
- 新增 51 个用例：agent-core 26（拦截器五条规则与边界 13、默认策略整条管线 13），business-agent 25（控制台端点默认模式 10、服务层归一化与自动模式降级 6、上下文装配 6、配置模板 3）

### 安全修复：权限注解此前只在 base 模块生效

- **权限校验覆盖全部模块**（`WebMvcConfig`）：`PermissionCheckInterceptor` 此前只拦 `/api/v1/base/**`，agent 模块 22 个 Controller 上声明的 `@RequirePermission`（137 个端点）从未被执行——任何已登录的租户用户都能调用模型供应商管理、MCP 服务注册 / 注销、技能 URL 导入、模型定价等接口。v3.6 的"Controller 权限注解"只补了注解，拦截范围没有跟着改，当时的两个测试也只断言"注解存在"。现拦截 `/api/**`。新增开关 `lumina.security.permission-check.scope`：`all`（默认）/ `base-only`（回到 v3.15 之前的行为，升级后如需临时回退可用），写错值启动即失败
- **行为变化**：注解声明的权限开始真正生效。种子租户的普通用户（`TENANT_USER`，只有查看与执行权限）不再能进入技能管理、分享中心、预算管理、知识库管理、知识沉淀、A/B 测试、定时触发器、工具监控、MCP 管理、模型管理、推理追踪；能进入的页面里，页面内的写操作仍按类级别的页面权限放行（按钮级权限见下方"尚未做"）。超级管理员不受影响。升级前请确认各租户的角色授权符合预期，不合适时用 `base-only` 回退
- **注解修正**（不改的话，校验一生效就挡住正常使用）：① `GET /api/v1/tools`（Agent 表单的工具列表）由 `monitor` 改为 `agent:list`——它是配置参考数据，不是监控数据，否则租户管理员打不开 Agent 表单的工具选择；② Agent 的 13 个执行类端点、会话、语音、工具用量另接受 `agent:execute`——这是 API Token 的默认 scope，此前按 `agent:list` 声明，Token 调不通执行接口；管理类端点不因执行权限放开；③ `GET /api/v1/base/menus` 去掉 `system:menu:list`、`GET /api/v1/audit-logs` 改用 `system:audit`——`system:menu:list` 与 `system:audit:list` 在权限表里并不存在，前者让所有租户角色取菜单时拿到 403，侧边栏只剩仪表盘
- **权限回填**（迁移 V61）：① 给存量 `TENANT_ADMIN` 补 `agent:trigger` / `ab-test` / `ab-test:view`——V34、V41 只授给了 SUPER_ADMIN，但 A/B 实验与定时触发器两张表都带 `tenant_id`、页面也在租户端；② 给"一个权限都没有"的 `TENANT_USER` 补 V17 的 14 个基础权限——通过接口创建的租户，其普通用户角色原本没有任何权限，校验生效后会连 Agent 列表都打不开；已手动配置过的角色不动。只增不改、可重复执行；回滚条件见迁移头部说明书。回填的权限在用户的权限缓存（最长 30 分钟）到期或重新登录后生效
- **新建租户的默认角色**（`TenantServiceImpl.createDefaultRolesForTenant`）：`TENANT_USER` 此前不授任何权限，现授同一套基础权限（常量 `TENANT_USER_BASIC_PERMISSIONS`，与 V17 / V61 保持一致）；`TENANT_ADMIN` 仍授全部权限
- **前端按权限显隐**：19 个页面路由补上 `meta.permissions`，与后端页面权限一致（此前只有 8 个路由有权限，没权限的用户能打开页面但每个请求都 403）；侧边栏随菜单接口恢复为按权限过滤。知识库页面的"知识库管理 / 知识沉淀"页签与审核按钮、任务页的"沉淀"按钮、Agent 列表的"创建 / 编辑 / 导出角色包"按钮按权限显隐
- **同一版本内完成的后续**：① 页面内写操作的按钮级权限与 ③ base 模块 17 个缺失的权限码，见下方"权限模型对齐"；④ 微服务模式下 Agent 服务没有身份链，见下方"微服务模式"一节，已下沉到 framework 并真实运行验证。**仍然保留**：② 没有任何角色的用户会被所有带注解的接口拒绝（此前能访问），需由管理员分配角色
- 新增 58 个用例：base 17 个（拦截范围与开关 7 个、base 模块之外端点的拒绝与放行 6 个、菜单端点对租户角色可用 3 个、新建租户的权限授予 1 个）；business-agent 15 个（扫描全部 Controller 的端点权限声明——替代原手工清单，清单漏了后来新增的 7 个 Controller；注解的权限码必须存在于权限表；真实应用上下文里的接线——租户用户对 8 个平台级端点被拒、API Token 只凭执行权限进不了管理端点、菜单端点人人可用；审批端点的拒绝；V61 迁移）；前端 26 个（路由权限与后端一致 22 个、知识库页签显隐 2 个、Agent 列表按钮显隐 2 个）
### 安全：权限模型对齐（按钮级权限与缺失的权限码）

- **写操作细化到按钮级**：此前写操作按类级别的页面权限放行——能看 Prompt 列表就能改、能删。现 Controller 的写端点改为方法级注解，要求对应的写权限（base 模块 38 个端点、agent 模块 74 个端点带方法级注解）。`ControllerPermissionTest` 重写为扫描全部端点：每个非豁免端点都声明权限，每个写端点声明的都是写级权限
- **权限回填**（迁移 V62）：权限表补 29 个按钮权限，并授予已持有对应父菜单权限的角色。其中 17 个是注解在用、表里却没有的码（`system:dict*`、`system:online:*`、`system:permission:*`、`system:role:query`、`system:tenant:query`、`system:user:query`、`system:user:reset`）——这些端点此前实际只有超级管理员可用，角色管理里勾不到；12 个是业务写权限（`prompt:update` / `prompt:delete`、`workflow:update` / `workflow:publish` / `workflow:delete`、`knowledge-base:delete`、`evaluation:delete`、`budget:delete`、`ab-test:create` / `ab-test:run`、`monitor:mcp:manage`、`monitor:tools:clear`）。只增不改、可重复执行；回滚条件见迁移头部说明书。回填的权限在用户的权限缓存（最长 30 分钟）到期或重新登录后生效
- **行为变化**：普通用户（`TENANT_USER`）不再能新建 / 修改 / 删除 Agent、Prompt、工作流、评估数据集等——V17 定义它只有查看与执行权限，此前是写权限码缺失才放开的。种子租户的 `TENANT_ADMIN` 拿到它已有菜单下的写权限，拿不到本来就没有的菜单（字典、在线用户、租户等）下的新码
- **前端**：系统管理页此前用的是不带 `system:` 前缀的旧权限码（`user:view` 等），与后端和权限表都对不上，有权限的用户反而被挡在外面；现统一为后端在用的码。18 个页面的新建 / 编辑 / 删除 / 导入等按钮按权限显隐
- **两段测试接成闭环**：前端用到的每个权限码都有后端注解在用（`permission-codes.test.ts`，通过常量引用的也算在内；由服务层规则在用的 `agent:tool-approval` 单独列出并确认存在于迁移脚本），后端注解声明的每个码都存在于权限表（`PermissionCodeExistenceTest`）——任一侧改了权限码，另一侧不一致时测试失败
- 新增用例：后端 5 个（V62 迁移 4、权限码存在性 1），`ControllerPermissionTest` 重写为 6 个；前端 8 个（权限码对账 5、路由清单完整性 3）

### 安全修复：微服务模式下 Agent 服务没有租户隔离与权限校验

- **问题**：租户隔离与权限校验的拦截器、`@RequirePermission` / `@RequireRole` 注解、租户行级处理器都写在 base 模块里，而微服务模式下 Agent 服务的镜像不含 base（依赖是 test scope）。真实运行验证的结果：直接请求 Agent 服务端口，带租户 9411 的身份头能读到租户 0 的 Agent；不带任何身份请求 OpenAI 兼容接口返回 200
- **下沉到 framework**（`IdentityWebAutoConfiguration`）：拦截器与注解移入 `lumina-framework`，由自动配置装配，base 与 agent 两个服务都生效，单体模式行为不变。base 里未使用的 `TenantLineInterceptor`（与 MyBatis-Plus 的 `TenantLineInnerInterceptor` 重名的死代码）一并删除
- **OpenAI 兼容与 A2A 接口纳入身份链**：此前拦截器只拦 `/api/**`，`/v1/**` 完全不经过。现在未认证返回 401，没有 `agent:execute` 返回 403，错误按 OpenAI 的格式返回并带真实的 HTTP 状态码（此前业务异常在这些接口上是 HTTP 200）。API Token（默认 scope 即 `agent:execute`）照常可用
- **没有身份时不再落到 403**：`PermissionCheckInterceptor` 在超级管理员放行之前先判断登录状态，未认证返回 401
- **真实三进程验证**（网关 18080、base 18082、agent 18081）：登录与身份注入、伪造的身份头被剥离、只读角色创建被拒（`agent:create`、`model:list`、`system:user:list` 均 403）、API Token 调 `/v1/models` 返回 200、错误或缺失的 Token 返回 401、登出后立即 401；直连 agent 服务时按身份头过滤租户、跨租户 404
- 新增用例：framework 30 个（拦截器注册与顺序 4、网关信任 4、HTTP 层的拒绝与放行 7、租户行级 8、自动配置与拦截器顺序 7，其中一部分从 base 迁来）；business-agent 14 个（Agent 服务自己的上下文里 `/v1/**` 的认证与权限 5、微服务模式装配 5、网关信任令牌 3、网关路由对账 1）

### 修复：非系统租户的用户无法登录

- **问题**（`AuthServiceImpl.issueLogin`）：登录发生在身份建立之前，线程上没有租户上下文，租户行过滤器按系统租户（0）过滤，非系统租户的用户因此查不到自己的角色，被拒以"用户没有有效的角色"。账号密码登录、OAuth2 登录、按用户 ID 登录三条路径共用这一段。这个问题在本次改动之前就存在（这一段登录逻辑与租户行过滤器此前未改动），是在真实进程里用租户 1 的租户管理员与普通用户做冒烟验证时发现并复现的，修复后同一进程里两个用户均登录成功
- **修复**：装载角色与权限期间按用户所属租户过滤，结束后恢复原上下文
- **仍然保留的缺口**：前端登录页不带 `tenantId`（默认系统租户 0），所以界面上目前只能登录系统租户的用户；非系统租户登录需要先决定租户的识别方式（租户编码输入框、二级域名等），属于产品决策。接口层面（请求体带 `tenantId`）已可用
- 新增 2 个用例（装载期间按用户租户过滤且结束后不留下上下文、装载失败时同样恢复）

### 安全修复：网关

- **登出后 Token 仍可用、权限快照读不到**（`JwtAuthenticationGatewayFilterFactory`）：黑名单检查与权限快照读取在网关的事件循环线程上调用 `block()`，每个请求都抛"blocking not supported"并被吞掉，结果是黑名单永远"降级放行"、权限快照永远读不到，一直按 JWT 里的权限放行。现改为非阻塞链路；Redis 不可用时仍降级放行（签名与过期校验已经通过）
- **合法 API Token 收到 HTTP 200 加错误体**（`ApiTokenAuthGlobalFilter`）：`switchIfEmpty` 的参数被立即求值，校验通过的请求也会先写一份 401 响应体再继续转发。现改为延迟求值
- **网关路由缺失**：技能管理、Agent 模板、推理追踪、模型定价四类端点不在路由表里（不在 `/api/v1/agents/**` 之内），微服务模式下前端对应页面全部 404。已补 4 条路由，并新增 `GatewayRouteCoverageTest` 把路由表与三个业务模块的全部端点逐一对账
- **部署修复**：`deploy/k8s/02-services.yaml` 里 base 与 agent 的端口写反；Helm 的 Secret 键名 `JWT_SECRET` 与应用读取的 `LUMINA_JWT_SECRET` 不一致，经 Helm 部署时 JWT 密钥配置从未生效
- 新增用例 13 个（网关全部 37 个通过）：网关令牌过滤器 4、API Token 校验 4、`WebClient` 调用 2、JWT 过滤器的非阻塞链路 3

### 网关信任令牌（微服务模式）

- 身份头（`X-User-Id` 等）可以伪造，能直连服务端口的人可以自称任何用户、任何角色。`lumina.security.gateway.token`（环境变量 `LUMINA_GATEWAY_TOKEN`）：网关在认证通过时附带内部令牌（`X-Lumina-Gateway-Token`），服务端拒绝不带令牌的直连请求（401）
- **默认强制**（同一版本内收紧）：`lumina.security.gateway.required` 默认 `true`，令牌未配置、留空或短于 32 个字符时网关与业务服务**拒绝启动**；`previous-tokens` 支持不停机轮转（只配旧令牌没有当前令牌同样拒绝启动）。部署模板自带令牌：docker-compose 缺 `.env` 即报错，Helm 首次安装自动生成 48 位随机令牌并沿用 Secret 已有值，k8s 清单需替换占位值
- docker-compose 里 base 与 agent 的端口改为只绑定本机回环；k8s 与 Helm 模板补了对应环境变量
- 新增用例：framework 9（属性绑定与校验 8、轮转期旧令牌 1），gateway 1（未配置令牌且未显式关闭时拒绝启动）

### 安全修复

- **会话属主隔离**（`ConversationServiceImpl`）：此前会话只校验租户，同一租户内任何有 `agent:list` 权限的用户都能列出、读取、续聊、删除他人的会话（7 月安全审计只修到租户层）。现收紧为：超级管理员与租户管理员可访问租户内全部会话；普通用户仅可访问自己创建的会话；无登录用户的系统上下文（触发器、后台作业）仅可访问无属主的会话。`listConversations` / `getByUuid`（含经由它的 `listMessages` / `saveMessage` / `deleteByUuid`）与三条执行路径的 `resolveConversation` 同步生效
- **转向消息接口补访问控制**（`ConversationController.steer`）：此前既不校验属主也不校验租户，也不检查会话是否存在，功能启用后可向任意会话（含跨租户）注入转向消息。现投递前经 `getByUuid` 完成租户与属主校验，不通过则请求失败、消息不入队
- 新增 7 个用例：集成测试 4 个（同租户他人不可读写删、列表中不可见、租户管理员可见全部但跨租户仍被拒、无属主会话仅管理员与系统上下文可见）；`ConversationControllerTest` 3 个（校验通过才入队、无权访问不入队、功能关闭时不做校验）
- **行为变化**：触发器等系统产生的无属主会话，普通用户不再能在会话列表中看到（管理员不受影响）

## [3.14.0] - 2026-09-22

### 真实 LLM 端到端验证（硅基流动免费模型）+ 两项真实缺陷修复

- **验证环境**：standalone + SiliconFlow `Qwen/Qwen2.5-7B-Instruct`（免费模型，OpenAI 兼容通道），真实 MySQL/Redis/浏览器全栈
- **验证通过的真实链路**：① Agent 对话完整引擎管线（鉴权→会话→引擎→记忆，模型正常回复）；② 4.1 记忆整理代理真实执行（24 消息闲置会话 → LLM 提炼 4 条高价值记忆带 importance 0.8-0.9 入库，恰好 1 次 LLM 调用即计量上限语义实证）；③ 3.3 autonomy 工作流真实执行（phase×2 + 真实 agent() 子调用 + artifact.report 三类报告全链路落库，报告数据含模型真实回答；前端执行页真实渲染核验：计划步骤条/阶段时间线/指标瓦片/表格/柱状图全部正确）
- **修复①（真实运行暴露的产品缺陷）**：`ChatModelFactory.createOpenAI/createAnthropic` 的 baseUrl 不回退全局默认——反思记忆/记忆整理等"空 LLMConfig 直连工厂"的调用方在 OpenAI 兼容平台部署下请求打到 api.openai.com 必 401；修复为 config → `lumina.agent.llm.base-url` 回退链
- **修复②（自 v3.11 的隐性 bug）**：`ExecutionLogCollector` 四类日志行未设 `node_type`（NOT NULL 列）→ 执行日志插入**静默失败**（逐行 catch 吞掉），工作流执行详情页因此拿不到任何日志；修复为所有行强制携带（RUNNING 行经定义解析节点类型，PLAN/PHASE/REPORT 行固定 autonomy），收集器测试同步断言 nodeType
- 过程备忘：增量构建不 clean 会让 standalone repackage 嵌入本地仓库陈旧业务 jar（症状：新 Bean 静默不装配）——改依赖后重打 fat jar 必须 `clean`
- agent-core 512 / business-agent 370 全绿；验证种子数据与临时定义已全部清理

### 发布后补验收口（验证完整性专项）

- 单测补齐四缺口（+27 用例）：① WorkflowServiceImpl 收集器 PLAN/REPORT 行接线（含 PHASE/REPORT 不干扰节点回填）；② Explore 工具面注册端到端（断言 Toolkit 实际注册集，非仅决策方法；含分类器缺失退化）；③ Stop 续跑/转向续段完整循环（spy stub 执行层驱动"决策→再执行→再决策→上限强制结束"全链路，含续跑消息内容、共享预算、最终结果单次落库、流式递归段循环）；④ 记忆整理 LLM 成功路径（提炼→打分夹取→入库全字段断言，含 LLM 输出解析失败不落库）
- 为可测性放宽两处包级可见：`executeWithOverflowRecovery` / `MemoryCompactionJob.callLlm`（无行为变更）；纯单测环境需手动初始化 MyBatis-Plus TableInfo（FieldFill 实体的 lambda 缓存）
- **前端 3.3 E2E 截图核验通过**（本地全栈：standalone 8080 + vite 3001，MySQL/Redis 真实环境）：执行计划步骤条（三阶段 + 子调用面标签）、阶段进度时间线（3 项）、报告面板三项（metrics 指标瓦片 128单/3.2s/87.5%、table 两行数据、chart 双系列柱状图真实渲染）全部正确，布局无错乱——路线图"前端批次需 E2E 截图核验"验收标准闭合
- 过程发现并规避的两个本地环境点（记录备忘）：vite 端口冲突回落 3001 时需 `LUMINA_CORS_ALLOWED_ORIGINS` 放行；Windows mysql 客户端导入中文需 `--default-character-set=utf8mb4`
- agent-core 512 / business-agent 370 全绿（发布时 502/362）

### 批次 4：记忆整理代理 + 制度收口（v3.14 路线图批次 4）

- **4.1 记忆整理代理**（`MemoryCompactionJob`）：后台作业对已归档长会话（消息数 ≥20 且闲置 ≥7 天）做 LLM 提炼，产出 `memory_type = compaction`、带召回打分（importance 0-1 夹取）的长期记忆，经既有长期记忆注入通道参与后续会话。**费用三闸门**（路线图硬约束全落实）：默认关闭（@ConditionalOnProperty，关闭时 Bean 不装配）+ 租户白名单（空 = 无租户生效，租户级费用授权显式列举）+ 每轮会话数硬上限（每会话恰好一次 LLM 调用，计数即计量）。幂等（同会话只整理一次）；租户上下文按会话归属构造 system LoginContext（与 AgentTrigger 同模式，单会话粒度切换 + finally 清理）；摘录装填"宁可少带"纪律（从最新回填至字符上限）；单会话/单租户失败隔离
- **4.2 Flyway 持久化变更说明书制度**：`lumina_flyway` skill 新增强制章节——每个迁移头部三行说明书（变更/回滚/影响），不可逆变更显式声明 + 备份语句、种子回滚按条件、多表逐表列明、commit 描述联动、存量行默认值语义（ADR-002 先例）
- **4.3 确定性防线清单（B3）+ 中断语义边界（B4）**：新增《确定性防线清单》——13 项代码强制防线 vs 5 类提示词约定的完整分类（"提示注入能否绕过 X"的判定标准），含钩子 fail-open 边界注记；B4 收口 A6 真取消的保证/尽力而为两清单（记忆闭合/中断标记/上下文清理有保证；工具线程协作式放弃/续段中途取消/转向消息保留等边界语义明示）与上游差异说明（无进程边界可杀，真取消落在流切断+记忆闭合+清理三层）
- 新增 9 个用例（解析/打分夹取/摘录纪律/白名单双闸门/幂等跳过/租户隔离/上下文清理）；business-agent 362 全绿

### 审批投影 + artifact 报告面板（v3.14 路线图批次 3.3，ZCode）

- **计划先成图再执行**：`AutonomyPlanProjector` 从编排脚本静态抽取计划投影（`phase()` 字面量阶段序列 + `agent()` 字面量子调用面，动态标题留给运行期 phase 钩子补全）——autonomy 节点启动时 SSE `NODE_STARTED` 事件附加 `plan` 字段 + 执行日志落 `PLAN` 行；审批人看到的是图不是日志
- **`artifact.report(payload)` 第 6 个桥接函数**：编排脚本发布结构化报告（`type` ∈ chart/table/metrics + `title` + `data`），物化为有界 JSON（64KB 上限）后经 `AutonomyReportEvent` → `WorkflowContext` 透传通道（与 phase 通知同装配/清理/并行传播）→ SSE `AUTONOMY_REPORT` 事件 + 执行日志 `REPORT:{type}#{seq}` 行；**报告数据不进模型上下文**（呈现面非数据通道，模型如需数据走脚本返回值）
- 契约纪律与 `phase()` 对齐：非对象/非法 type/标题超长/JSON 超限 fail-fast，次数超限（100）静默熔断，监听器异常吞掉——呈现性发布绝不失败脚本
- **前端工作流执行页仪表盘**：新增三个视图卡——执行计划（el-steps 阶段图，PHASE 回放点亮进度 + 子调用面标签）、阶段进度（phase 钩子时间线）、报告面板（chart 经 vue-echarts 柱状图 / table 经 el-table / metrics 指标瓦片，网格布局）
- 新增 10 个用例（报告事件物化/默认值/契约拒绝/无回调行为/超大 JSON fail-fast + 计划投影抽取五态）；agent-core 502 / business-agent 353 全绿；前端 `pnpm build` 通过

### 只读探索子代理 + 运行中转向（v3.14 路线图批次 3.2，ZCode 子代理/steering × DSH B2）

- **Explore 型只读探索子代理**：`agentType = "Explore"` 约定即能力（零新字段）——双重防线：① 工具注册面过滤（白名单 ∩ 可证明只读集，复用 v3.13 只读分级三层证据；配置误加写工具也不注册）；② `effectiveSessionMode` 强制 PLAN（即使显式 YOLO，运行期非只读调用仍被构造性阻断）——探索类任务不触发任何写路径
- **运行中转向（steering）**：`POST /api/v1/conversations/{id}/steering` 投递调整指令，三个消费点一次性消费——工具结果搭车（ReAct 循环内即时生效，每结果至多一条，位于 spill 后/PostToolUse 钩子前保证各观测方看到一致内容）、段边界 USER 消息正规注入（流式段循环 + 同步续跑点）、执行入口并入任务
- 转向续段与 Stop 钩子 continue **共享每回合预算**（`max-segment-continues` 默认 3，达上限强制结束并告警）；转向优先于 Stop 决策消费
- `SteeringMessageStore` 端口 + 默认内存实现（单实例语义，多实例需网关会话粘滞或业务侧提供 Redis `@Primary` 实现覆盖）；消息上限 4000 字符截断
- 工具适配器构造器增至第 9 参（steering store，可空，引擎按开关注入）；引擎工具注册链穿参 agentConfig（buildToolkit/registerToolsToToolkit）
- 开关 `lumina.agent.steering.enabled` 默认关闭；nacos 模板注释 + 《探索子代理与运行中转向指南》
- 新增 22 个用例（存储一次性消费/截断/隔离；Explore 模式强制/工具面过滤四态/分类器异常 fail-closed；入口消费/禁用跳过/续跑消息构建/共享预算；搭车注入一次性/无会话跳过——搭车测试经 ThreadLocalAccessor 复现生产上下文传播）；agent-core 492 / business-agent 353 全绿

### 决策型生命周期 Hook（v3.14 路线图批次 3.1，ZCode hooks × DSH B1）

- 企业合规门（脱敏/外发审计/输入风控/完成标准校验）实现 `AgentLifecycleHook` 接口注册为 Bean 即可介入轮次决策点，**不改引擎**；与观测事件总线（`AgentTurnEvent` 单向通知）职责划分：钩子是同步决策（可拒绝/可改写/可注入）
- 六个决策点：`SessionStart`（会话首轮注入会话级上下文，首轮检测只在钩子启用时多读一次记忆）、`UserPromptSubmit`（拒绝/替换输入/附加上下文，替换后输入参与模型路由与记忆落库）、`PreToolUse`（在安全管线**之前**——企业检查先行，避免先进人工审批再被拒）、`PostToolUse`/`PostToolUseFailure`（观测模型可见结果）、`Stop`（判定未达完成标准注入理由续跑，同步/流式两路径均支持）
- 标准决策词汇 `HookDecision`（ALLOW/DENY/REPLACE_INPUT/ADD_CONTEXT/CONTINUE）；组合语义：DENY 支配短路、REPLACE 首个生效、CONTEXT 累积、CONTINUE 首个生效；各点只认指定动作，其余按中立告警忽略
- 工程契约（`AgentHookInvoker`）：单钩子限时执行（守护线程池 + timeout-ms，默认 5s），超时/异常按**中立放行**绝不崩回合（强一致合规门在实现内自行降级 deny）；输出大小上限截断（reason 500/replacement 20000/context 8000）；Stop 续跑防循环上限（默认 3 次，达上限强制结束并告警）；阻断路径带钩子名+理由审计日志与 `agent.hook.invocation` 指标
- 流式 Stop 续跑实现为递归 defer 段循环（段间以段内增量产出 + 继续指令并入上下文，累积器取段起点偏移防重复）；终态处理（记忆闭合/轮次事件）在外层统一实施，继续段对终端透明；未启用钩子时退化为单段（与既有行为完全一致）
- UserPromptSubmit 拒绝走新增 `ErrorCode.AGENT_INPUT_DENIED`（403/20011）；同步路径转失败结果、流式路径转 ERROR chunk，理由对调用方与模型可见
- 开关 `lumina.agent.hooks.enabled` 默认关闭（延续默认开关原则）；新增《生命周期 Hook 接入指南》（决策点表/PII 脱敏门示例/组合语义/工程契约/流式差异/边界）
- 新增 27 个用例（组合语义/超时中立/异常中立/限额截断/无效动作/Order 排序/引擎 deny-replace-sessionStart 接线/适配器 pre-post 接线/Stop 续跑消息构建）；agent-core 470 / business-agent 353 全绿

## [3.13.0] - 2026-09-22

### 大消息外存化与按需水合（v3.13 路线图批次 2.3，ZCode read-file-state 的 Lumina 化）

- 实施时按 Lumina 架构收窄：记忆本为纯文本（无独立工具输入历史），输入侧真实痛点是**大消息逐轮回放**（粘贴的代码块、长文档、大结果每轮重复计费）——落地为历史消息级外存化
- 新增 `HistorySpiller`：超阈值的历史 user/assistant 消息全文存入 A5 的 `ToolArtifactStore`（复用存档表与租户隔离，来源标记 `history.user/assistant`），记忆只留 head/tail 预览 + artifactId 取回标记，模型经 `util.getArtifact` 按需水合
- **与工具结果 spill 的语义差异（独立成类）**：工具结果存档失败降级硬截断（best-effort），历史消息**宁可贵不失真**——存档失败/无存档实现/无会话上下文一律保留原文
- 引擎四个记忆落点（同步/流式 × user/assistant）统一接入；开关 `lumina.agent.tool.spill.history-enabled` 默认关闭，独立阈值 `history-threshold-chars`（默认 4000）与预览 head/tail 配置
- 新增 7 个用例（预览/标记、存档失败保原文、双开关、无会话、无存档实现、来源标记审计）

### 会话模式 PLAN / BUILD / YOLO（v3.13 路线图批次 2.2，ZCode 机制）

- 运行时级策略强制（管线层而非提示词层，模型无法经提示注入绕过）：
  - **PLAN**：非"可证明只读"的工具调用被构造性阻断，拒绝理由对模型可见并指引"先产出计划、批准后切 BUILD 执行"——只读判定走分类器纯判定（`isProvablyReadOnly`），**不受 readonly-auto-approve 豁免开关影响**（用户显式选 plan 即是开关）
  - **BUILD**：默认审批管线语义（不传模式即此行为，与 3.12 完全一致）
  - **YOLO**：跳过人工审批（ASK 放行），平台 DENY 名单与单调守卫仍然生效
- 传递链路：请求参数（`sessionMode`）→ `AgentConfig.sessionMode` → 引擎入口写入 BaseContext（与 conversationId 同生命周期设置/清理，含并行流 doFinally）→ `SessionModeInterceptor`（order 在平台 DENY 名单之后）
- 分类器职责拆分：`isProvablyReadOnly` 纯判定（PLAN 用）/ `allowsExemption` 带豁免开关（管线审批豁免用）
- 入口接线：`/execute`、`/chat`（body 键）、`/execute/stream`（query 参数）、`/execute/multimodal/stream`（DTO 字段）；Service 四方法加带模式重载（旧签名 default 委托零破坏）；`normalizeSessionMode` 归一化仅接受三个值，未知值忽略并告警（审计入口日志）
- 新增 12 个用例（PLAN 阻断/放行、BUILD/YOLO 不介入、大小写归一化、分类器故障 fail-closed 阻断、管线 YOLO 跳审批不触端口/守卫否决不翻回/DENY 不受影响）

### 工具只读分级与审批豁免（v3.13 路线图批次 2.1，ZCode bash-readonly-policy 分层方法论）

- 只读分级三层证据（`DefaultReadOnlyToolClassifier`）：① `readonly-tools` 名单（精确/前缀 `*` 通配，默认 util.search/time/math）；② MCP Tool Annotations `readOnlyHint`（注册器提取→ToolDefinition→ToolExecutionContext 透传）；③ `code.execute` 静态启发式（Python 导入根模块白名单 + open/eval/exec/__import__ 逃逸口词元黑名单双约束；JS 危险词元黑名单；词边界正则防误伤；from-import 整段消耗不误判）
- 管线新增审批豁免步（第 2 步）：ASK 汇总非空且"可证明只读"时跳过审批——只降级 ASK，DENY 立即返回与单调守卫否决不受影响；分类器异常 fail-closed 走审批
- 开关 `readonly-auto-approve` 默认关闭（关闭时行为与 3.12 完全一致）
- 新增 18 个用例（三层证据/通配/启发式约束/管线豁免语义）

### Playwright 浏览器接入（v3.13 路线图批次 1.2，DSH/ZCode 双源收敛机制）

- 官方 `@playwright/mcp` 经现有 MCP stdio 通道接入，**引擎零改动**：`nacos-config/lumina-agent-service.yaml` 注释区新增配置模板（`--headless --isolated --blocked-origins` 安全基线，文件系统默认限工作区根且禁 `file://`）
- 配套技能资产 `docs/skills/browser-control/SKILL.md`：快照→ref 定位→操作→截图仅留证的核心工作流纪律与排障顺序；走 V53 标准导入通道（强制体检→渐进披露目录），不做绕过体检的种子注入
- 新增《浏览器控制接入指南》：前置条件、两种启用方式（yml / 运行时 `POST /api/v1/mcp/servers` 动态注册）、验收链路、安全边界表（浏览器子进程同主机、`--blocked-origins` 非安全边界、`util.http` SSRF 防护不覆盖浏览器流量、部署层网络隔离建议）、`--image-responses=omit` token 开关
- 本地实测 `npx @playwright/mcp@latest` 可用（node v22.14.0 验证 CLI 参数面）

### 图片历史卸载（v3.13 路线图批次 1.3）

- `MultimodalImage` 新增 `fileUuid`/`originalName` 元数据（双参构造保留，旧调用方零破坏）；business 层加载文件时填入
- **引用标记代替失忆**：引擎同步/流式共四个记忆落点，user 消息落库时追加 `buildReferenceNote` 轻量标记（文件名 + fileUuid，几十 token）——历史轮次模型可感知"当时有图"，Base64 本体绝不进历史（Lumina 记忆本为纯文本，此改动把多轮图片会话从"完全失忆"升级为"引用可感知"；模型侧按需取回需工具结果携带图片的引擎面改造，记入批次 3 候选）
- **尺寸感知 token 估算**：`TokenEstimator.estimateImageTokens` 解析 PNG/JPEG/GIF 文件头取宽高，按 `像素数/750` 估算并夹在 [85, 4000]，解析失败回退固定 `IMAGE_TOKEN_COST`（宁可高估不误判 0）；`estimateMultimodalTokenCost` 切换至该估算
- 新增 11 个单测（PNG/JPEG/GIF 头解析与夹取、非法数据回退、引用标记构建/降级/多图）；agent-core 全量 / business-agent 353 全绿

### 自主编排 phase(title) 阶段声明（v3.13 路线图批次 1.1，DSH/ZCode 双源收敛机制）

- 自主编排脚本沙箱新增第 5 个桥接函数 `phase(title)`：纯展示性阶段声明——不改变控制流、不等待、不携带数据；模型生成的编排脚本由此可标注"当前阶段在做什么"，为批次 3.3 审批投影与执行面板提供数据源
- 事件链路：脚本 `phase()` → `AutonomyPhaseEvent`（nodeId/title/seq/timestampMs）→ `WorkflowContext` 透传通道（transient 回调，引擎执行前装配、finally 清理，`copyContext` 传播到并行分支）→ `WorkflowEventListener.onAutonomyPhase`（default 方法，既有实现零破坏）
- 消费端：工作流 SSE 流新增 `AUTONOMY_PHASE` 事件（instanceId/nodeId/title/seq + enrichWithNodeInfo）；执行日志收集器落 `PHASE` 状态进度行（独立状态值，不干扰节点 RUNNING→COMPLETED/FAILED 回填匹配），任务详情可见阶段进度
- 边界纪律：标题非空白且 ≤120 字符（契约违反 fail-fast，与 `agent()` 参数校验同一纪律）；单节点调用上限 500 次，超限静默熔断——展示性声明绝不失败脚本（与资源限额的 fatal 语义刻意不同）；监听器异常吞掉只告警；Flowable 委托路径维持日志-only（旧 `run` 签名兼容）
- 新增 5 个单测（事件顺序/序号、无回调行为不变、参数契约、超限熔断不 fatal、监听器异常隔离）；agent-core 357 / business-agent 353 全绿

## [3.12.1] - 2026-09-18

### 发布评审驱动的安全与可靠性修复

针对 v3.12.0 架构评审定位的四项 P0 缺口集中修复，决策记录沉淀为 ADR
（`docs/zh/design/adr/`）。

#### SSRF 校验钉在连接时（ADR-001）
- A2A 客户端传输层换 Apache HttpClient 5，自定义 `ValidatingDnsResolver`
  挂连接管理器——解析、校验、建连同一次解析，从构造上消除"校验后连接前
  再次解析"的 TOCTOU / DNS rebinding 缝隙；重定向默认不跟随。
- 网段判定收敛 `InetAddresses.isPrivateOrLocal()` 单一谓词（请求前 fail-fast
  与连接时权威校验共用），补齐 IPv6 唯一本地（fc00::/7）、运营商级 NAT
  （100.64/10）、IPv4-mapped IPv6。

#### 任务对账实例隔离（ADR-002，V59）
- `lumina_agent_task` 增加 `instance_id`（+idx_status_instance），三个任务
  创建点统一写入；`AgentInstanceRegistry` Redis 心跳（TTL 90s/3 续期）。
- 对账只回收**心跳消失**实例的任务——多实例滚动发布不再互杀；判活
  fail-safe（Redis 异常按存活，宁晚回收不误杀）；周期对账（默认 300s，可关）
  兜底崩溃回收；优雅停机 @PreDestroy 直接标记本实例。
- 存量 NULL 行默认照旧回收（单实例升级语义不变），混合版本滚动升级窗口期
  可 `interrupt-null-instance=false` 暂缓。

#### A2A 出口安检（上下文注入面收口）
- agent-core 新增 `ExternalContentSanitizer` 接缝（与 TraceSink/ToolUsageSink
  同一可选装配模式），business 层 `A2aContentSanitizer` 复用
  PromptInjectionFilter：外部 Agent 返回与 Agent Card 内容进入本方模型上下文
  前统一安检；命中即整体拦截不回传原文（fail-closed，摘要也不行）。

#### OAuth2 PKCE（ADR-003）
- 授权码流程默认启用 PKCE（S256）：verifier 只存本方 Redis（与 state 同 TTL
  单次有效），token 交换回传 `code_verifier`，缺失即拒绝（fail-closed）；
  按 Provider 可关（`lumina.oauth2.providers.<name>.pkce=false`）兜底老 IdP。
  S256 以 RFC 7636 Appendix B 官方向量锁定。

#### 配置化
- 分治监视器轮询间隔/批次超时提为配置：
  `lumina.agent.batch.poll-interval-ms`（默认 2000）/
  `lumina.agent.batch.timeout-seconds`（默认 1800）。
- 魔数审计结论：spill 阈值/修剪阈值/guardrail/上下文预算此前已配置化，
  分治监视器为本批补齐项；溢出紧急路径的固定启发式（200/100/50）为有意
  内置，不外化。

#### SLO 与告警（评审 P1-8）
- 新增告警规则 `docker/prometheus/alerts/lumina-alerts.yml`（10 条，promtool
  校验通过），只挂已验证存在的指标；Prometheus 接入 rule_files + Alertmanager
  分级路由（critical 10s 聚合/1h 重复），监控栈新增 alertmanager 服务。
- `docs/zh/guides/SLO与告警.md`：5 项 SLO 定义（含"INTERRUPTED 不计失败率"
  语义约定）、分级响应要求、5 类告警处置手册、已知盲区诚实声明。

#### CI 自动审计层（评审 P2-12）
- `.github/workflows/security.yml`：CodeQL（Java+JS）+ gitleaks 全历史密钥
  扫描 + OWASP dependency-check / pnpm audit 依赖漏洞扫描（含每周定时
  全量兜底）——纯 AI 开发流程的产出自此有与人工代码同级的自动审计。

#### 压测与 RAG 评测脚手架（评审 P1-5/P1-7 前置件）
- `docs/zh/guides/容量压测指南.md` + `scripts/loadtest/lumina-smoke.js`（k6）：
  L1~L4 压测口径、防烧钱纪律（mock/最便宜模型）、产出物回填要求。
- `docs/zh/guides/RAG评测集.md` + `scripts/rag/golden-set.example.jsonl` +
  `RagGoldenSetEvaluationTest`（环境门控，无数据自动跳过）：golden set
  格式、hit@k/MRR 回归、维护纪律。
- 两项的"闭环"定义均为产出真实数值回填文档，脚手架为前置件。

#### Token 估算校准回路（评审 P1-6，ADR-004）
- 评估结论：完整回路需穿透引擎四条执行路径，风险收益不匹配——设计定稿
  于 ADR-004（观测先行 → 数据证明必要后再做 EMA 校准），实现分期。

#### 迁移与回滚策略（评审 P2-13）
- `docs/zh/guides/数据库迁移与回滚.md`：只进不退的回滚单位（版本而非
  迁移）、发布前纪律（备份/兼容性规则/V55·V58 教训）、四类故障场景处置
  路径、v3.12→v3.12.1 升级检查单。

#### 数据库迁移
- V59：`lumina_agent_task` 增加 `instance_id` + `idx_status_instance` 索引

#### 文档
- TESTING.md 基线刷新至 v3.12（后端 981 @Test 全模块实测 + 前端 106），
  新增 Windows 双 Redis 监听坑与依赖模块 install 坑；建立 ADR 制度
  （ADR-001~004）。

#### 测试
- 新增 34 个单测：InetAddresses 网段判定（7）/ DnsResolver 连接时校验（4）/
  内容安检（4）/ 实例心跳（7）/ 对账隔离（6）/ OAuth2 PKCE（6，含 RFC 官方
  向量）；全模块本地实测全绿（common 28 / framework 50 / gateway 24 /
  agent-core 389 / base 84 / agent 353 / notification 33）。

## [3.12.0] - 2026-09-18

### 开放标准互操作 + 语音多模态 + 知识飞轮 + 分享中心（V53–V58）

接入 2026 年 Agent 生态两大开放标准——Anthropic Agent Skills（SKILL.md）与 A2A 协议
（Linux 基金会 150+ 组织），让 Lumina 的技能与 Agent 资产可流通、也可被外部生态消费；
同时补齐四块生产级能力：生产数据驱动的工具集蒸馏、语音多模态、知识飞轮、大输入分治，
并以统一的模板与分享中心收口；企业采购侧新增 OAuth2/SSO 第三方登录。

#### SKILL.md 开放标准互操作（V53）
- **解析/序列化**：`SkillMarkdownParser` 对接开放标准格式（frontmatter + 正文，
  零 YAML 依赖，兼容引号/块标量/注释）。
- **导入**：`POST /api/v1/skills/import`——`.md` 单个 / `.zip` 多技能
  （`{name}/SKILL.md` 目录结构，防 zip 炸弹）一键导入。
- **上架安全体检（信任基础设施）**：导入前强制体检——提示注入/破坏性命令（HIGH）
  直接拒收；捆绑可执行脚本/凭据访问（MEDIUM）落库但禁用待人工复核；体检报告
  （findings JSON）随技能存储、可随时重扫（REJECTED 强制禁用）；
  `PromptInjectionFilter` 新增非抛出 `detect()` 供体检复用。手工创建走咨询式体检。
- **导出**：单个 SKILL.md 下载 / 全量 zip，可直接对接 agent-skills 等社区技能生态
  （95K+ stars）。
- 前端技能页：导入对话框（拖拽上传 + 结果反馈）、体检标签（findings 悬浮）、
  导出/导出全部/重扫操作。

#### A2A 协议双端 + 流式
- **Server**（`/v1/a2a`，复用 API Token 认证，零网关配置）：Agent Card 发现
  （`GET /v1/a2a/agents[/{id}/card]`）+ JSON-RPC 2.0（`message/send`、`tasks/get`、
  `tasks/cancel`）；任务生命周期映射（QUEUED→submitted / RUNNING→working /
  COMPLETED→completed 携带文本 Artifact / FAILED→failed / CANCELLED→canceled）；
  contextId 透传为 conversationId 支持多轮。
- **流式补齐**：`message/stream` 走 SSE 推送任务事件流（submitted → working → 终态），
  completed 携带文本 Artifact，流异常降级为 failed 事件后收口不悬挂；Agent Card
  `capabilities.streaming=true`；与 `message/send` 共用提交管线（预算/审计/取消一致）。
- **Client**（agent-core）：`a2a.callAgent`（委派外部 A2A Agent，提交 + 轮询到终态）
  与 `a2a.getAgentCard`（发现）；内置 SSRF 防护——默认拒绝私网/环回目标，
  `lumina.agent.a2a.allow-private-hosts` 可放行。

#### 工具使用分析——生产数据驱动的工具集蒸馏（V54）
- 新增 `ToolUsageRecord` / `ToolUsageSink` 接缝（镜像 TraceSink 扩展模式，未注册
  实现自动跳过）；TraceCollector 成败均异步落库（含截断前字符量作上下文成本代理
  指标），容错不影响主路径。
- `lumina_tool_usage` 明细表（append-only，仅聚合读取），加入租户插件 ALWAYS_IGNORE；
  聚合 SQL 纯 GROUP BY，成功率等派生指标 Java 侧计算。
- `GET /api/v1/agents/{id}/tool-usage`：时间窗（1–365 天，默认 30）聚合调用量/
  成功率/平均耗时/平均结果字符；**unusedTools = 配置工具集 − 窗口内实际调用集**
  ——未用工具仍随每次请求进入模型上下文（token 成本 + 干扰选择），是精简的第一候选。
- Agent 详情页新增"工具使用分析"卡片：时间窗切换、各工具统计表（成功率色阶）、
  未用工具蒸馏候选告警。

#### 语音多模态——会话语音输入（STT）与回复朗读（TTS）
- **STT**：paraformer-realtime-v2 以"整段喂入"转写录音（≤10MB），按句终点去重拼接
  （实时协议先给增量后定稿）；wav/mp3/opus/aac 按扩展名映射。
- **TTS**：cosyvoice-v2 非流式合成 16k 单声道 16bit WAV（浏览器直接播放），
  文本 ≤2000 字符，音色可选（默认 longxiaochun）。
- **OpenAI 兼容分支**（`lumina.speech.provider: openai`）：`/audio/transcriptions`
  （SenseVoice/Whisper 系）与 `/audio/speech`（CosyVoice2/OpenAI TTS），不再绑死
  DashScope；voice 校验放宽兼容 `CosyVoice2-0.5B:alex` 形态。
- **密钥解析链**：`lumina.speech.api-key` → 租户 DASHSCOPE Provider 解密 Key →
  `lumina.agent.llm.api-key` 兜底——语音开箱即用无需单独配密钥。
- 端点挂 agents 前缀复用既有网关路由与 `agent:list` 权限，零网关配置。
- 前端 `utils/audio.ts`：任意录音 Blob（webm/opus、mp4/aac）→ Web Audio 解码 →
  OfflineAudioContext 重采样 16k 单声道 16bit PCM WAV（服务端格式分支归零）；
  会话页麦克风按钮（录音/转写状态机）+ AI 回复朗读按钮（单实例播放，卸载清理）。

#### 知识飞轮——任务产物沉淀入知识库（V55，自维护 Wiki）
- 闭环：任务产物 → 沉淀队列（PENDING）→ 人工审核（通过=入库 / 驳回=留痕）→
  更好的检索 → 更好的回答；对标 Tencent/WeKnora 自维护 Wiki，让 RAG 知识库随使用变厚。
- `KnowledgeService.ingestText` 纯文本直接入库路径——复用与文件上传完全一致的管线：
  KB 级分块配置优先 → TextReader 分块 → 租户/库隔离 payload stamping → 向量化 →
  MySQL chunk 双写，同步执行并返回 docUuid。
- 审核状态机：仅 PENDING 可审（幂等保护）；通过即同步入库并回链 docUuid，入库失败
  异常回滚保持 PENDING 可重审；驳回留痕。`knowledge:deposit` 与 `knowledge:review`
  权限分离（提出人 ≠ 审核人）。
- 前端：任务页 COMPLETED 任务"沉淀知识"入口（内容预填任务产物可编辑、目标知识库
  下拉）、知识页"知识沉淀"审核 tab（状态过滤/详情预览/通过/驳回）。

#### OAuth2/SSO 第三方登录（V56）
- 标准**授权码**流程（零 Spring Security，复用自有 JWT/权限/在线用户体系）：
  authorize 302 三方授权页（state 存 Redis 5 分钟单次有效，防 CSRF/重放）→
  callback（state 校验 → 换 token → 拉 userinfo → 按 provider+openId 查绑定）→
  绑定用户已删明确报错。
- GitHub 预设端点 + 通用 OIDC（全部 URL 与 userinfo 字段映射可 yml/env 覆盖）；
  client-id 非空即启用。
- **首登自动建号**：随机密码 + 默认 TENANT_USER 角色 + 用户名去冲突
  （`{provider}_{login}`，冲突追加序号）；`lumina_oauth2_identity` 绑定表
  （uk provider+open_id，一用户可绑多身份）。
- `AuthService` 抽取 issueLogin 共用签发管线（密码登录与三方登录同一管线）；
  三端点 `/api/v1/base/auth/oauth2/{providers,authorize,callback}` 白名单放行
  （网关部署需同步 Nacos 白名单）。
- 前端：登录页三方按钮动态渲染（未配置自动隐藏）+ `/oauth2/callback` 回调页
  （取 token → 存储 → 跳首页）。

#### 大输入分治——确定性拆分 + 隔离上下文并发 + 合并（V57）
- **拆分（工程代码约束）**：BY_LINES 按行分组 / BY_CHARS 按字符带 10% 重叠
  （减少语义断裂）；分片数超 maxBundles 直接拒绝（防误操作打爆队列）。
- **执行**：子任务走 submitTask 完整异步管线（隔离会话，限流/预算/审计一致，
  Agent 并发限制天然约束并发度），回填批次标记。
- **合并**：单线程终态监视器（守护线程，2s 轮询/30min 超时）→ 全部终态后
  CONCAT 工程拼接（带分片标头）/ LLM 汇总（单片截断+总量上限，失败回退拼接）；
  部分失败时父任务 FAILED 并保留成功分片合并结果与失败序号；token 汇总写父任务；
  cancelBatch 整批取消；服务重启由既有重启对账机制标记 INTERRUPTED。
- 端点：`POST /{id}/execute/batch`、`GET /tasks/{uuid}/batch`、
  `POST /tasks/{uuid}/batch/cancel`；AgentTaskVO 补批次三字段。
- 前端任务页：分治提交对话框（Agent 下拉/策略/分片大小/合并方式）、批次列
  （xN 父任务 / #n 子任务）、详情分片明细表、整批取消。

#### 模板与分享中心（V58）
- **角色包（统一分享格式）**：zip 结构 manifest.json + agent.json +
  skills/{name}/SKILL.md；导出自动剥离 apiKey 及任何含 key/secret 字段，可选随包
  全部启用技能；Agent 列表一键导出。
- **导入**：技能逐条走安全体检管线（拒收/重名跳过不阻断整包）→ 模板入库（重名
  版本自增）；agent.json 缺失整包拒绝。
- **模板实例化**：一键建 Agent，名称冲突自动加序号后缀，llmConfig 剥密钥还原；
  删除模板不影响已实例化 Agent 与技能。
- **技能 URL/Git 拉取（直连社区生态）**：单文件 .md 直链 / GitHub、Gitee 仓库及
  子目录（contents API 自动遍历两层找 `{name}/SKILL.md`，单次上限 30 条）；
  拉取后走同一导入管线（体检/查重/入库）。
- `/share` 分享中心页：模板列表/上传角色包/实例化/技能 URL 导入卡片。

#### 存量 Bug 修复（真实环境 E2E 发现）
- **TextReader 场景入库的是文件路径而非正文（严重）**：agentscope
  `ReaderInput.fromPath()` 只存路径、`fromFile()` 才读内容——同一 API 两种语义，
  文本类调用点全部踩坑；txt/md 文档上传（同步/异步/OCR）与 ingestText 的 MySQL
  chunk 与 Qdrant payload/vector 全是路径串（向量检索变底噪匹配）。修复 5 处
  fromPath→fromFile（PDF/Word 分支保持原正确语义）。
- **检索 API 的 content 永远为空**：写入侧 content 放在 metadata.content
  （TextBlock），读取侧却从 payload 取；同修租户二次过滤键名 `tenantId`→`tenant_id`。
- **V55/V58 权限种子 INSERT 列数与值数不匹配**：本地真实 MySQL 集成测试暴露
  （单测 mock 掉 mapper 未覆盖），对齐 V52 五列格式；同一模式两次翻车，后续迁移
  必须对照已验证格式。
- **CI**：pnpm 10+ 默认拦截依赖构建脚本导致前端构建失败（package.json 声明
  onlyBuiltDependencies + CI/Docker 钉 pnpm @10）；GitHub Actions 升级 v5/v6/v7
  （Node 24 runtime，消除 Node 20 弃用警告）。

#### 数据库迁移
- V53：`lumina_skill` 增加 source/scan_status/scan_report 列（开放标准导入与体检）
- V54：`lumina_tool_usage` 工具调用明细表（append-only）
- V55：`lumina_knowledge_deposit` 知识沉淀审核队列表 + knowledge:deposit/review 权限
- V56：`lumina_oauth2_identity` 三方身份绑定表（uk provider+open_id）+ 权限种子
- V57：`lumina_agent_task` 增加 parent_uuid/bundle_index/bundle_count + parent 索引
- V58：`lumina_agent_template` 模板表 + share:list/share:import 权限与菜单

#### 文档
- README 新增"纯 AI 开发的工程实践范本"章节（纲领/技能包/检查清单方法论资产）；
  教程体系新增第零阶 Stage 0（如何用 AI 开发本项目，110→111 篇）。

#### 测试
- 新增 80 个单测：SKILL.md 解析/体检/导入导出/重扫 + A2A 映射 + SSRF（40）+
  工具使用分析（6）+ 语音（8）+ 知识飞轮（6）+ OAuth2（6）+ A2A 流式（2）+
  分治（6）+ 分享中心（6）。
- 真实 LLM E2E：A2A 流式事件流（submitted→working→completed 携带模型真实回答）、
  分治 3 片并发执行合并（token 汇总正确）、角色包导出→导入→实例化→新 Agent 真实
  执行、GitHub 单文件与仓库子目录真实拉取、知识飞轮向量路（修复前 0 命中/路径串 →
  修复后 score 0.654 命中真实正文）、语音回环（CosyVoice2 合成→SenseVoice 转写
  一致）、Mock OAuth2 全流程（providers→302 授权→回调→自动建号→JWT 调业务 API→
  二次登录复用）。
- 前端 106 用例全绿；全项目单测+集成测试在本地 MySQL/Redis 环境全绿。

## [3.11.0] - 2026-08-19

### 上下文工程 + 工具安全 + 技能与自主编排（融合 DeepSeek Harness 设计）

本次聚焦 Agent 核心能力代际升级：上下文管理从"固定条数窗口"进化到"Token 预算 + 两级压缩 +
溢出自愈"，工具执行引入"拦截器 → 审批 → 单调守卫"安全管线（对标开源竞品均为空白），
流式与异步任务的失败恢复全面加固。设计借鉴 [DeepSeek Harness](https://github.com/deepseek-ai/deepseek-harness)
的上下文工程与工具执行管线，机制移植、架构不搬。

#### 上下文工程（长对话不再打爆窗口）
- **Token 估算 + 输入侧预算**：新增 `TokenEstimator`（CJK ≈ 1 token/字），历史消息按
  `lumina.agent.memory.contextWindowTokens`（默认 16000）从最新向最旧装填、装不下即停——
  替换硬编码 20 条窗口；预算覆盖 [系统提示词+长期记忆+历史+当前输入（含多模态）]。
- **两级压缩管线**：第一级免模型确定性修剪（`ContextPruner`，超 4000 字符消息 head/tail
  + 省略标记，默认启用）；第二级 LLM 检查点摘要（8 段固定格式，关键路径/命令/错误串逐字
  保留，KV 前缀对齐命中 provider 缓存，收缩硬保证摘要必须小于原文）。修复
  `summary-max-tokens` 死配置。
- **Plan-Execute 路径同步升级**："最后 6 条 × 500 字符"改为预算装填（占预算 1/4）。
- **溢出恢复**：LLM 报上下文超限后确定性紧急压缩（保留 SYSTEM 头 + 最近 2 条 + 中段
  修剪段，毫秒级）重试，同步与流式路径均支持（`max-overflow-retries` 默认 1）。

#### 工具安全管线（开源竞品空白的企业差异点）
- **拦截器 → 审批 → 单调守卫**三层：`ToolExecutionInterceptor`（有序可扩展策略，
  DENY/ASK）→ `ToolApprovalPort`（allow-once 人工审批，fail-closed）→ `ToolGuard`
  （单调守卫：无 allow 臂，拒绝在所有策略之后终审、数学上不可被翻转）。
- **审批闭环**：通知渠道审批（站内/企微）+ 待决注册表 + 审批端点
  `POST /agents/tools/approvals/{id}`（新权限 `agent:tool-approval`，V50 种子，
  SUPER_ADMIN 默认授予），超时/异常/无接收人一律拒绝。
- **配置名单**：`lumina.agent.tool.security.deny-tools`（平台禁用）与
  `approval-tools`（高危审批，如 `code.execute`），总开关默认关闭。
- 安全拒绝对模型可见（可自纠）且不计入熔断（策略否决 ≠ 工具故障）。

#### 失败恢复加固
- **SSE 中断合成闭合**：complete/cancel/error 三种终态都落库并写入 Redis 记忆，
  中断时追加 `[本次响应因中断未完成]` 标记——消除"用户已问、模型无答"的孤儿消息，
  下一轮模型与用户看到一致的中断事实。
- **流式反思记忆**：修复 SSE 主路径不触发 Reflective Memory 的问题（与同步路径对齐）。
- **任务真取消**：`cancelTask` 通过 `RunningTaskRegistry` 中断执行线程，真正停止
  LLM 调用与 Token 消耗（此前只改状态位，调用继续烧钱）。

#### 工具结果外存化（spill）
- 超过阈值（默认 8000 字符）的工具结果全文存档（V51 `lumina_tool_artifact`，租户隔离），
  模型侧只留 head/tail 预览 + `artifactId`，新增 `util.getArtifact` 工具按需取回全文；
  取回结果不再 spill（防回环），存档失败降级硬截断。默认关闭
  （`lumina.agent.tool.spill.enabled`）。

#### 技能系统渐进披露（V52）
- **第一段（目录）**：引擎在系统提示注入 `<available_skills>` 块——仅技能名 +
  截断描述（默认 200 字符）+ 适用场景，成本恒定几百 token，计入 Token 预算；
  默认关闭（`lumina.agent.skill.*`）。
- **第二段（加载）**：模型判断需要时调用 `util.loadSkill` 工具按名取全文，
  每次重读不缓存（技能更新下一次调用即生效）；超长内容由 A5 spill 兜底。
- `SkillCatalogProvider` 接缝（listSkills/loadContent）+ `SkillServiceImpl`
  （CRUD + 租户隔离 + 名称唯一）；loadContent 前过 PromptInjectionFilter
  （fail-closed：命中按不可访问处理）。
- 前端技能管理页（列表/新建/编辑/启停/删除）+ skill 菜单/按钮权限种子
  （SUPER_ADMIN + TENANT_ADMIN 授予）。

#### 自主编排节点（workflow 第 7 种节点类型）
- 融合 DeepSeek Harness"代码即工作流"设计：YAML `type: autonomy`——script（JS，
  以 return 结束）+ agentId（子调用目标由配置指定，脚本不能自选——无提权面）+
  四重限额（maxTotalAgents 20 / maxConcurrentAgents 5 / maxItemsPerCall 200 /
  timeoutSeconds 120）。
- `AutonomyScriptEngine`：GraalJS 沙箱（`allowAllAccess(false)`，Java.type/类查找/
  IO/进程/线程全禁）；桥接函数 `agent(prompt)`（走 A4 安全管线与工具白名单）、
  `parallel([...])`（宿主侧虚拟线程并行，单项失败映射 null）、`pipeline(items,...stages)`、
  `log(msg)`；返回值纯 JSON 物化校验（拒函数/宿主对象/`__proto__` 载荷）；fatal 与
  单条失败分离（拼错选项/触顶限额/超时响亮失败）；超时先 interrupt 有界宽限再强杀。
- 双引擎接入：DefaultWorkflowEngine 策略 Bean + Flowable delegate/BPMN 转换器。

#### 观测事件总线 + MultiAgent 委派收紧 + 重启对账
- **AgentTurnEvent 事件总线**：STARTED/COMPLETED/FAILED/INTERRUPTED 四阶段轮次事件
  （INTERRUPTED 与 FAILED 语义区分：已有部分输出、副作用未知）；同步与流式路径均
  发布，发布失败不影响执行；首个消费者 `AgentTurnMetricsListener`（轮次计数/时长/
  token 指标）——新增观测自此只加监听器不改引擎。
- **MultiAgent 结构化回传 + 委派权限冻结**：ExpertResult 记录（成败/输出/输入输出
  token/耗时）替代 StringBuilder 拼接，专家失败是一等公民；子 Agent 工具白名单收敛
  为父白名单子集（retainAll，交集为空即空集）；附带修复子 Toolkit 此前按父 agentId
  误缓存（多个子 Agent 配置不同会命中同一缓存条目）。
- **服务重启中断任务对账**：`AgentTaskStartupReconciler` 启动时将 RUNNING 任务标记
  INTERRUPTED（"执行结果未知：仅幂等操作可安全重试"），不再永久卡"执行中"；
  QUEUED 仅本地线程池模式标记（MQ 模式会重投递）；前端补 INTERRUPTED 状态映射。
- 新增 `docs/zh/design/防御性设计原则.md`：确定性优先 / fail-closed 入词表 /
  中断即事实 / 观测走事件 / 委派只能收紧。

#### 数据库迁移
- V50：`agent:tool-approval` 权限种子（挂 Agent 管理，SUPER_ADMIN 授予）
- V51：`lumina_tool_artifact` 工具结果存档表
- V52：`lumina_skill` 技能表（租户内名称唯一）+ skill 菜单/按钮权限种子

#### 测试
- 新增 33 个单测：TokenEstimator（11）/ ContextPruner（4）/ 引擎预算装填与压缩（8）/
  ToolSecurityPipeline 单调性与 fail-closed（11，含"审批放行 + 守卫仍否决"核心用例）/
  ToolResultSpiller（5）；AgentTaskServiceImplTest 同步构造器签名。
- 另有 23 个单测覆盖 B/C 层：自主编排沙箱（12，含沙箱逃逸拒绝/限额响亮失败/死循环
  超时强杀/`__proto__` 载荷防御）、技能系统（7，租户隔离/重名拒绝/注入 fail-closed/
  目录注入边界）、事件指标（4）。
- agent-core 373 全绿；business-agent 272 与基线逐类一致。

## [3.10.0] - 2026-07-28

### 全面代码审查修复（Release 质量加固）

本次为代码质量加固版本，基于四维度系统审查（CI 技术债 / 分层架构 / 异常处理 / 新功能质量），
修复 6 个 release 阻塞项 + 规范统一，无破坏性 API 变更。

#### 安全修复
- **LongTermMemoryController 鉴权漏洞修复**：`delete`/`deleteAll` 缺 `userId==null` 校验，
  匿名请求触发 `eq(userId, null)` 被 MyBatis-Plus 渲染为 `IS NULL`，存在全表删除风险。
  修复：抽取 `LongTermMemoryService`，所有方法强制 `requireAuthenticated(userId)`。

#### 架构合规
- **Controller 直接注入 Mapper 违规修复**：`LongTermMemoryController` / `ModelPricingController`
  CRUD 全直连 Mapper + 业务逻辑写在 Controller 层。修复：抽取 Service 层 + 新增 VO，
  DO 不再出 API 边界，Controller 只调 Service。

#### 功能 Bug 修复
- **DB 冷启记忆取"最早 100 条"而非"最近 100 条"**：`listMessages` 按 `createTime ASC`，
  `pageNum=1` 取 `[0, limit)` 即最早的。用户隔多日回来恢复的是最早对话，最近上下文全丢。
  修复：`DbColdStartMemoryLoader` 改用 `MessageMapper` DESC 取最近 N 条再反转。
- **模型路由判复杂度用"默认强力模型"**：`buildDefaultLlmConfig()` 返回空配置走默认（glm-4 之类），
  为了省 simpleModel 差价反而每次先烧一次复杂模型成本，路由净亏。
  修复：判复杂度改用 `simpleModel`（最便宜），未配置才 fallback 默认。
- **MultiAgentSupervisor 路由双向 contains 误匹配**：反向 `spec.name().contains(decision)`
  几乎必中（专家名单字就命中），多专家时路由不可预测。修复：改为严格匹配（相等或 decision
  以专家名开头）。附带修复 FINISH 判定（行首锚定，避免解释文本偶现 finish 误判）+ expert
  调用异常捕获（单专家失败不中断整个流程）。

#### 性能修复
- **MemoryManager 冷启动 warm-up 300 次 Redis 往返**：100 条消息逐条 `addMemoryToRedis`，
  每条 RPUSH+LTRIM+EXPIRE=3 次调用，共 300 次。修复：改用 `pushAllToList` 批量 + 单次
  trim/expire（3 次往返）。

#### 可观测性增强
- **RedisAgentStateStore.save 静默失败**：状态保存失败只 warn 不记指标，跨实例状态漂移
  无感知。修复：加 `agent.state.save.errors` counter。
- **ConfigLoader 热更新静默失败**：配置漂移直到下次缓存 TTL，期间实例行为不一致。
  修复：加 `agent.config.reload.errors` counter。
- **MultiAgentSupervisor traceCollector 死代码**：`setTraceCollector` 存了字段但 execute()
  从未调用。修复：`generateFinalSummary` 末尾记录 SUMMARIZE 步骤，MultiAgent 汇总过程
  在 Trace 中可见。

#### 规范统一
- **输出护栏重复检测阈值可配**：连续行数（默认 20）/ 唯一率（默认 0.1）从硬编码提为配置项
  `repetitionConsecutiveLines` / `repetitionUniqueRatio`，适配不同业务场景。
- **错误码语义修正**：`OpenAiCompatServiceImpl` 错用 `AGENT_NOT_FOUND` 表达 unknown model
  （前端会按 Agent 缺失处理），新增 `MODEL_NOT_FOUND(22005)`；补齐缺失业务域段：Tool/Prompt/
  Trace/OCR/Workflow 模板/MCP 配置（共 11 个新错误码）。
- **Jackson 实例统一**：8 处 `new ObjectMapper()` 绕过全局 `JacksonConfig`（PlanExecuteAgent +
  4 Reranker + 4 SearchProvider），统一改用 `JsonUtils.OBJECT_MAPPER`（已配 JavaTimeModule）；
  gateway `GlobalErrorHandler` 改构造注入容器内 ObjectMapper。
- **依赖注入规范化**：8 个文件的必需依赖从字段 `@Autowired` 改为构造器注入
  （`@RequiredArgsConstructor` 或并入现有构造器），字段 `@Autowired` 仅保留用于
  `required=false` 可选场景。

#### 输出护栏检查顺序修正（CI 修复延续）
- **重复检测必须在长度截断之前**：Agent 循环输出（重复 25 次）也超长，先被长度截断静默吞掉，
  丢失"Agent 故障"信号。修复：调整优先级 关键词 → 重复检测 → 长度截断。

## [3.9.0] - 2026-07-27

### AI Agent 深度能力补全

#### DB 冷启记忆恢复
- **修复隐性数据丢失 bug**：Redis 过期/重启后 Agent 失忆（数据在 MySQL 但不读）
- **ColdStartMemoryLoader 端口接口**：core 定义接口，business 实现（避免循环依赖）
- **@Lazy 注入 + Warm-up 回填**：冷启后从 DB 加载历史 + 回填 Redis

#### 会话级 Token 预算
- **CONVERSATION scope**：新增第四种预算范围（TENANT/AGENT/USER/CONVERSATION）
- **BudgetRuleDO.scopeIdStr**：V48 迁移，存储 conversationUuid
- **checkBudget(agentId, conversationUuid)**：接口签名扩展

#### 工具调用错误恢复
- **增强错误消息**：buildErrorResult() 附加参数 schema + 实际输入 + 重试引导
- **正确设置 ERROR state**：ToolResultBlock.builder().state(ERROR) 替代 error()（后者不设 state）
- **AgentScope ReAct 已内置自动重试**：工具错误自动反馈给 LLM 修正参数

#### 自动会话管理 API
- **POST /api/v1/agents/{id}/chat**：前端无需手动管理 conversationId
- 无 conversationId → 自动创建，返回 {conversationId, reply}

#### 知识库级分块策略
- **V49 迁移**：lumina_knowledge_base 新增 chunk_size/overlap/split_strategy 列
- **三级配置优先级**：KB 配置 → 全局 RagProperties → 硬编码默认
- **DocumentIngestMessage 新增 splitStrategy**：上传时从 KB 读取配置透传到 Consumer

#### 教学文档（58 篇）
- 新增 E07/C06/F07/D09 四篇教学
- 全部骨架教学扩写完成（G/I/J/H 模块共 10 篇）
- 自测题答案全部补齐

## [3.8.0] - 2026-07-24

### AI 核心能力三大补全

#### Agent 循环迭代限制（maxIters）
- **AgentConfig.maxIterations**：per-Agent 配置 ReAct 循环上限
- **LuminaAgentProperties.maxIterations**：全局默认值 10
- 防止 Agent 陷入死循环无限烧 Token

#### 结构化输出（JSON Mode）
- **AgentConfig.structuredOutputMode**：JSON_OBJECT / TEXT
- **GenerateOptions.responseFormat**：通过 AgentScope 2.0 API 约束 LLM 输出格式

#### 上下文压缩（Context Compression）
- **ContextSummarizer 接口 + ContextSummarizerImpl**：LLM 对旧消息生成摘要
- **CompressionConfig**：threshold=15 / recentKeepCount=5 / summaryMaxTokens=500
- 旧消息压缩为摘要注入，不直接丢弃

#### 多 Agent 协作（Supervisor 模式）
- **MultiAgentSupervisor**：LLM 路由器自动选择专家 Agent 执行
- **AgentConfig.SubAgentConfig**：专家配置（name/description/sysPrompt/llmConfig/toolConfig）
- **V47 迁移**：lumina_agent 新增 sub_agents 列
- 子 Agent 配置可继承父 Agent（null = 继承）

#### 动态模型路由
- **ModelRouter 接口 + ComplexityModelRouter**：LLM 判断 SIMPLE/COMPLEX → 选便宜/强力模型
- 成本优化：简单问题用 Flash（免费），复杂问题用 GLM-4

#### 输出护栏
- **OutputGuardrail 接口 + DefaultOutputGuardrail**：关键词拦截 + 长度截断 + 重复检测
- **GuardrailResult**：pass / block / rewrite 三种结果

## [3.7.0] - 2026-07-24

### AgentScope 2.0 升级 + Trace 可观测性

#### AgentScope 1.0.7 → 2.0.0 升级
- ChatModelFactory 10 个 import 路径迁移到 extensions 包
- `.memory()` → `.stateStore()`（RedisAgentStateStore 跨实例记忆共享）
- PlanExecuteAgent 移除 9 处 `.memory()` 调用

#### RedisAgentStateStore（跨实例记忆共享）
- 实现 AgentScope 2.0 AgentStateStore 接口
- Key: `lumina:agent:state:{userId}:{sessionId}:{stateKey}`，TTL 7 天
- AgentState.toJson()/fromJsonString() 序列化

#### 推理链 Trace 系统
- **LuminaTraceTracer**：实现 AgentScope Tracer SPI，全局拦截 Agent/Model/Tool 调用
- **Reactor Context 传播**：TraceContext 通过 contextWrite/deferContextual 跨线程传递
- **V45 迁移**：lumina_agent_trace 表（steps JSON 列）
- **前端可视化**：trace.vue 列表页 + 详情页 timeline（el-timeline）
- **V46 迁移**：推理追踪菜单 + 权限种子
- **数据清理**：AgentTraceCleanupJob 定时清理（默认保留 30 天）
- **全路径覆盖**：同步/流式/PlanAndExecute/FailoverChain 全覆盖
- **数据质量**：agentId 填充、REASONING durationMs、SUMMARIZE 步骤、taskUuid 关联

## [3.6.0] - 2026-07-23

### 企业级加固

#### 模型价格管理（P1）
- **价格管理 CRUD**: 新增 `ModelPricingController`（含 `@RequirePermission`），提供输入/输出价格的查询/创建/更新/删除接口
- **价格种子数据**: Flyway V44 灌入 18 条模型价格（GLM/Kimi/DashScope/Anthropic/Ollama），成本计算不再回退硬编码默认值
- **前端管理页**: 模型价格管理前端页面 + 菜单/权限种子

#### Token 追踪修复（P0）
- **同步执行**: `recordSyncTask` 写入 modelName/provider，`executeAgentForResult` 返回完整 ExecuteResult（含 TokenUsage）
- **多模态异步**: 多模态分支改调 `executeAgentMultimodalForResult`，token 不再丢失
- **流式执行**: `StreamChunk` 新增 `tokenUsage` 字段，从 FINAL/AGENT_RESULT 事件提取 token 信息

#### 工作流修复（P0）
- **PAUSED 上下文持久化**: 人工审批节点暂停时写入 `ctx.getVariables()` 到 `instance.output`，resume 正确恢复全部上下文变量

#### 预算增强（P1）
- **在途消耗追踪**: 预算检查计入 RUNNING 状态任务（防并发超额）
- **告警去重**: Redis `budget:alert:{ruleId}:{date}` 去重，防止告警轰炸

#### 安全加固（P0/P1）
- **Controller 权限审计**: Agent 模块 18 个 Controller 全部补 `io.lumina.common.annotation.RequirePermission`，由 `PermissionCheckInterceptor` 拦截校验
- **`RequirePermission` 迁移**: 从 base 模块迁移至 common 模块（`io.lumina.common.annotation`），解决 agent 模块编译期不可见问题
- **文件服务租户校验**: `FileService.getByUuid()` 增加显式 tenantId 防御性过滤
- **ControllerPermissionTest**: 回归测试验证所有写操作 Controller 有权限注解

#### MCP 运行时注册（P1）
- **工具自动注册**: `McpToolRegistrar.registerToolsFromServer` 改为 public，`registerServer()` 成功后自动拉取并注册工具到 `EnhancedToolManager`

#### Redis 修复
- **RAtomicLong/RBucket 类型不匹配**: `RedisCacheManager.incrementAndGetWithExpire` 统一使用 RAtomicLong，修复 expire 操作的类型不匹配

#### API 文档（P1）
- **Swagger 注解补齐**: Agent 模块 16 个 Controller 补 `@Tag`/`@Operation` 注解（共 118 个 @Operation），Swagger UI 分组清晰

#### 限流与并发控制（P1）
- **Per-Agent rate limit**: Redis 滑动窗口限流（Flyway V42）
- **Per-Agent maxConcurrent**: 信号量并发控制（Flyway V43）

#### 预防措施
- **Flyway 技能包强化**: `lumina_flyway` SKILL.md 新增 Step 0（DESCRIBE 查实际表结构再写 SQL）
- **CI 迁移检查**: `scripts/check-migration.sh` 集成到 CI workflow，迁移 SQL 列名检查前置
- **JaCoCo 门控提升**: 最低覆盖率从 10% 提升至 25%
- **AGENTS.md 检查清单**: 新增 3 项（Controller 权限、调用链完整性、数据持久化）

### 测试
- **关键路径回归测试**: 覆盖本次审计修复的全部 bug（AgentExecutionChainIntegrationTest 6 个、KnowledgeBaseIsolationTest 2 个、WorkflowPausedContextTest 2 个、PermissionInterceptorIntegrationTest 1 个、BudgetServiceUnitTest 5 个、AbTestServiceUnitTest 5 个）
- **总计 770 个测试全过**

### 智能运维助手最佳实践 Demo
- **examples/ops-platform/**: 覆盖全部 16 核心能力的真实业务场景（知识库 + DAG 工作流 + Cron 触发器 + 评估 + A/B + 预算 + 成本）
- **Python 自动化脚本**: 纯 stdlib 实现，零外部依赖
- **前端操作指南**: 含 16 张端到端截图

## [3.5.0] - 2026-07-20

### Cron 触发器
- **定时执行**: Agent 按 Cron 表达式定时执行，复用 `executeTask` 管线（Flyway V41 `lumina_agent_trigger` 表）
- **Redisson 分布式锁**: 防多实例重复触发，misfire 策略
- **管理 API**: 创建/暂停/恢复/手动触发/删除 + 前端管理页

### 可观测性
- **Grafana 3 个预置仪表盘**: Agent 执行 / 工具+RAG / 工作流+Trigger，provisioning 开箱即用
- **监控叠加文件**: `docker-compose-monitoring.yml` 任意模式一键加监控
- **健康检查**: actuator/health 暴露 DB/Redis 连通性

### 测试
- 230 测试通过（v3.4 的 208 + 22 个 trigger 测试）

## [3.4.0] - 2026-07-17

### standalone 单体模式
- **单 jar 部署**: base+agent+notification 合并为单进程，仅需 MySQL+Redis
- **docker-compose-standalone.yml**: 一条命令到登录页
- **StandaloneJwtFilter**: WebMVC OncePerRequestFilter 移植自 Gateway 的 JWT 过滤器

### OpenAI 兼容出口
- **/v1/chat/completions + /v1/models**: 标准 OpenAI SDK 直接调用
- **API Token 管理**: sk-xxx 格式 token，Gateway `ApiTokenAuthGlobalFilter` 认证

### 安全修复
- **向量层租户隔离**: Qdrant payload filter 下推 + tenant_id 索引（修复安全漏洞）
- **MCP 生产化**: streamable-http 传输 + headers 鉴权 + 重连健康检查 + 运行时动态注册

### 集成出口
- **Webhook 系统**: per-user/per-category 订阅 + HMAC-SHA256 签名 + 连续失败自动禁用
- **企业微信机器人**: markdown 着色 + 4096 字节分片 + 限频

### 定位重写
- 竞品对比表 + 收窄到"企业私有化 Agent 中台"

## [3.3.0] - 2026-07-16

### 多模态 PDF/Word 文档理解
- **文档直接喂 LLM**: PDF/Word 不再只走 RAG 入库，可直接作为对话附件投递给多模态 LLM（纯文本化方案）
- **MultimodalContent 统一接口**: sealed interface 统一图片（`MultimodalImage`）和文档（`MultimodalDocument`），引擎按 instanceof 分发到 ImageBlock/TextBlock
- **文档文本提取**: 复用 AgentScope PDFReader/WordReader 解析全文，超 50000 字符自动截断
- **前端预览分流**: 图片显示缩略图，PDF/Word 显示文件名 chip

### 多 Agent 高层封装
- **一键创建工作流**: `POST /api/v1/workflows/from-template`，传入模板名 + Agent 映射即可创建发布
- **占位符替换机制**: 模板中 `${agent1}` 自动替换为实际 Agent ID，替换后校验 + 自动发布
- **新增工作流模板**: `plan-execute`（Planner→Executor→Summarizer）、`group-chat`（多 Agent 轮流讨论→共识判断）
- **requiredAgents 元数据**: `getTemplates` 返回每个模板所需的 Agent 角色信息

### RAG 混合检索 + Reranker
- **HybridKnowledge**: 并行向量检索 + 关键词检索，RRF（Reciprocal Rank Fusion）算法融合两路结果
- **MySQL FULLTEXT 关键词路**: `lumina_knowledge_chunk` 表双写 chunk 原文，ngram 分词支持中文全文检索
- **三模式 Reranker**: SiliconFlow（免费 API）、Local（本地模型服务）、None（仅 RRF 融合不调模型）
- **配置驱动**: `lumina.rag.hybrid.enabled` + `lumina.rag.rerank.provider` 一键切换
- **Flyway V28**: `lumina_knowledge_chunk` 表（FULLTEXT ngram 索引）

### Plan-Execute 推理模式
- **PlanExecuteAgent**: 三阶段组合编排（Planner 分解任务 → Executor 逐步执行 → Summarizer 汇总）
- **agentType 切换**: 配置 `agentType: PlanAndExecute` 即可启用，向后兼容 ReAct
- **JSON 子任务解析**: 支持环绕文本、malformed JSON、超上限截断等边界场景
- **降级机制**: Planner 规划失败时自动降级为直接执行

### 评估回归
- **批量回归测试**: `POST /api/v1/evaluations/regression/batch`，一次跑多个数据集，聚合报告
- **基线标记**: `POST /api/v1/evaluations/runs/{id}/baseline`，标记基线 run 用于回归对比
- **Prompt 版本 diff**: `GET /api/v1/evaluations/prompts/compare`，行级差异对比
- **Prompt 版本绑定**: EvaluationRunDO 新增 `prompt_name`/`prompt_version`/`is_baseline` 字段
- **Flyway V29**: `lumina_evaluation_regression_rule` 表 + evaluation_run 扩展列

### Bug 修复
- **WorkflowDefinition.outputs 反序列化失败**: `MapEntry[]` 改为 `LinkedHashMap<String,String>`，修复所有模板加载失败
- **模板 transform 字段名错误**: `expression` → `transformExpr` 匹配 TransformNode 实际字段名
- **NoopReranker NPE**: null 输入未检查导致空指针
- **CI JDBC URL**: `SPRING_DATASOURCE_URL` 中 `3306:lumina_dev` 修正为 `3306/lumina_dev`

### 测试
- **新增 39 个单元测试**: HybridKnowledge(8)、RerankProvider(8)、PlanExecuteAgent(9)、MultimodalDocument(6)、WorkflowTemplate(2)、EvaluationRegression(5)
- **总计 487 个测试全过**（agent-core 258 + business-agent 170 + 其他 59）

### 端到端验证
- V28/V29 迁移: ✅ 表结构 + FULLTEXT 索引完整
- agent-service 启动: ✅ Bean 注册正常
- 多模态文档注入: ✅ 文档内容确认到达 LLM（containsSecret=true）
- Plan-Execute: ✅ 三阶段完整执行（5 子任务，Token 统计正确）
- 工作流模板: ✅ 7 模板加载 + 占位符替换无残留
- 评估回归: ✅ 版本 diff（3 处差异）+ 基线标记（is_baseline=1）

## [3.2.0] - 2026-07-15

### MCP 协议接入
- **MCP Server 接入**: 支持 Model Context Protocol，通过 stdio/http 两种传输方式连接外部 MCP Server，将其工具自动注册给 Agent（`McpClientRegistry` + `McpToolRegistrar`）
- **MCP echo 验证 server**: 新增 `scripts/mcp/echo_server.py`（零依赖 Python MCP Server），用于验证完整 MCP 接入链路
- **MCP 监控 API**: 新增 `GET /api/v1/mcp/servers` + `GET /api/v1/mcp/tools` 只读监控接口（`McpController`）
- **MCP 监控页面**: 前端新增 `views/monitor/mcp.vue`，展示 MCP Server 连接状态和工具列表
- **MCP 单元测试**: 23 个测试覆盖注册流程、容错策略、调用链路、文本提取、Schema 序列化

### 通用工具系统
- **GeneralToolProvider**: 4 个通用 Agent 工具（HTTP 请求、当前时间、网络搜索、数学计算），从 base 迁移到 agent-core，解决跨服务工具不可见问题
- **搜索 API 适配层**: 策略模式 + 配置驱动，支持智谱/Tavily/SerpAPI/Brave 四种搜索引擎，API key 通过环境变量注入
- **工具执行超时控制**: ToolDefinitionToAgentToolAdapter 支持可配置超时（默认 60s）

### 通知中心
- **独立通知模块**: `lumina-business-notification` 模块，支持站内通知、已读/未读管理、通知偏好设置
- **Flyway V26**: 通知中心数据表迁移

### RAG 增强
- **Qdrant 集成测试**: 6 个真实 Qdrant 集成测试覆盖 CRUD 全链路
- **payload 丢失 bug 修复**: `QdrantRestStore.doSearch` 恢复 source/category 等额外 payload 字段

### Bug 修复
- **流式记忆保存**: `executeStream` 的 `doOnNext` 同时匹配 `FINAL` 和 `AGENT_RESULT` 事件类型，修复流式对话不保存 Redis 热记忆的问题
- **集成测试 Redis 密码**: 三个模块的 `application-test.yml` 补充 Redis 密码配置，修复集成测试因 NOAUTH 全部失败
- **异常规范化**: 17 处裸 `RuntimeException` 改为 `BusinessException` + `ErrorCode`，ErrorCode 新增 7 个枚举值

### CI/CD 修复
- **CI Redis 密码**: CI 环境添加 `SPRING_DATA_REDIS_PASSWORD=""` 适配无密码 Redis
- **Dockerfile 多模块构建**: 后端 3 个 Dockerfile 重构为根目录全量编译模式（`mvn -pl {module} -am`），修复单模块 COPY 导致找不到父 pom 的致命问题
- **前端 Dockerfile**: npm→pnpm + 去掉 `--only=production`
- **CD context**: 后端 Docker 构建上下文改为根目录 + `file` 参数指定 Dockerfile
- **端口映射**: base 修正为 8082、agent 修正为 8081

### 前端
- **LumUploader 组件**: 可复用文件上传组件，支持图片/PDF/Word，从 AgentChat 内联逻辑抽离
- **AgentChat 重构**: 多模态上传支持扩展到文档类型（PDF/Word），删除 166 行内联上传代码
- **@Valid 校验**: 5 个 Controller 端点补充 `@Valid` 注解 + DTO 约束

### 测试扩充
- **新增约 130 个测试**（总计 ~455）：MCP 23、GeneralToolProvider 37、McpController 11、RAG Qdrant 6、NodeExecutor 22、FlowableBpmnConverter 8、SearchProvider 14、AgentExecutionHandlerBridge 6、KnowledgeService 13、ExecutionEngine 7

### 工程化
- **Gateway 路由**: 新增 `lumina-agent-mcp-route`（`/api/v1/mcp/**`）
- **Nacos 配置**: agent-service 新增 MCP 配置模板（默认不启用）

## [3.1.0] - 2026-07-10

### 后端代码审计与修复

#### 架构级改造
- **TenantLineHandler 自动检测**: 从硬编码 IGNORE_TABLES 白名单改为 `information_schema` 自动检测 + ALWAYS_IGNORE 双重保护，新建表不再需要手动维护忽略列表
- **Resilience4j 熔断器**: 手写 ToolCircuitBreaker 替换为 Resilience4j CircuitBreakerRegistry，消除所有竞态条件
- **Flowable 7.0 工作流引擎**: 引入 Flowable 作为 @Primary 工作流引擎，旧 DefaultWorkflowEngine 保留为 fallback。BPMN 转换器支持 YAML→BPMN 自动映射

#### 安全修复
- Gateway Header 注入越权（清除客户端伪造身份 Header）
- 白名单 startsWith 前缀绕过
- Token 黑名单接入
- SpEL 表达式注入 RCE（StandardEvaluationContext + 自定义 TypeLocator）
- 并行工作流 HashMap 竞态
- 9 处租户隔离 IDOR（会话/工作流/Prompt/知识库/预算/LlmProvider）
- DictController/OnlineUserController 全接口权限缺失
- 登录防暴力破解（Redis 失败计数 + 锁定）

#### 功能修复
- 循环工作流完全失效（LoopSignal 处理接入）
- 并行工作流后必停（executeParallelBranches 路由）
- 条件循环每轮重新求值
- 嵌套循环变量隔离（LoopSignal 携带 items/itemVar）
- Flowable 并行 Join 网关 + Loop 子图执行
- 在线用户功能链路修复（recordLogin 接入）

#### 工程化
- 217+ 测试基线（含 30 个集成测试）
- 9 个 VO 类新建 + 15 个 Controller DO→VO 转换
- 全项目构造器注入统一
- @Transactional 补全 + rollbackFor
- @Audit 注解全覆盖
- 权限实时缓存（Gateway Redis 读取，5min→2h TTL）

## [3.0.0] - 2026-07

### 稳定化与生产就绪

#### 数据层修复
- Flyway V17: 8 模块权限 + 菜单路由 + 3 角色分配 + 示例 Agent/Prompt 种子数据
- Flyway V18: 字段对齐（user real_name→nickname, tenant contact_name→contact 等）+ Agent 表增加 llm_config/tools/tenant_id
- Flyway V19: Agent 任务增加 model_name/provider（成本计算精确化）
- Flyway V20: 评估运行记录增加 model_name/provider
- Flyway V21: 菜单图标与路径规范化
- Flyway V22: 示例工作流种子数据

#### 接线断裂修复（P0）
- Agent LLM 配置/工具全链路打通（DTO→Domain→VO→执行引擎）
- 知识库文档上传 kbId 关联（KnowledgeService→KnowledgeDocumentDO）
- MenuController 从数据库权限表动态构建菜单树（不再硬编码）
- Prompt agent_type 全链路（DO→DTO→Service→前端表单/列表）
- 成本计算使用真实模型（AgentTaskDO.model_name → CostServiceImpl）
- 评估使用 Agent 专属配置（buildEvalConfig 解析 llmConfig）
- 异步评估不再产生重复行

#### 前端 UI/UX
- Luminous 暗色主题设计系统（130 CSS 变量 + Element Plus 覆盖）
- Dashboard 首页（统计卡片 + 近期任务 + 快捷操作）
- PageHeader 修复（description + #actions slot）
- i18n 全量国际化（350+ key，20+ 页面 $t() 替换）
- 暗色主题 CSS 变量化（消除硬编码 hex）
- 403/401 错误页
- Agent 状态 el-switch 切换
- 评估/知识库 Agent 选择改为下拉
- 审计日志查看页
- 前端设计技能包（skills/lumina_frontend_design）+ 自进化设计文档

#### 配置与部署
- Nacos 配置统一（本地仅 Nacos 连接，业务配置全放 nacos-config）
- Redis 无密码兼容（setPassword 空值跳过）
- spring.config.import 使用 optional（CI 无 Nacos 可运行）
- BCrypt 密码哈希修复
- Flyway 编码 UTF-8 + out-of-order

#### 联调修复
- JwtAuthenticationFilter → JwtAuthenticationGatewayFilterFactory 重命名
- MybatisPlusTenantConfig bean 覆盖 + 拦截器顺序
- 前端 API 路径 /base 前缀对齐
- 登录链路扁平结构适配
- Vite proxy 统一走 Gateway + keep-alive

### 测试基线
- 后端 300 单元测试（全 6 模块通过）
- 前端 80 测试（11 文件通过）

## [2.0.0] - 2026-07

### P0：测试补全 + 技术债清理
- 后端测试从 135 扩展到 355 用例（全 8 模块）
- 前端 vitest 80 用例（66 工具/Store + 14 组件）
- 删除遗留 `sql/` 目录，Flyway V1-V14 统一管理
- 提取 `StreamEventType` 常量类
- CI 后端/前端门禁全量通过

### P1：Agent 编排引擎
- DAG 工作流引擎（`DefaultWorkflowEngine`）
- 6 种节点：Agent / Condition / Loop / Parallel / Transform / Human
- SpEL 表达式求值
- YAML 工作流加载器 + 5 个预设模板
- 工作流定义/实例/执行日志持久化（Flyway V8）
- Workflow API + 前端管理页
- 可视化工作流设计器（Vue Flow 画布拖拽 + YAML 双向同步）
- 多 Agent 对话可视化 + Human-in-the-Loop 恢复机制
- 工作流 Micrometer 指标（execution/node duration Timer）

### P2：流式增强 + Agent 调试
- 多模态流式 SSE 接口
- 前端流式多模态执行
- Agent 调试面板（工具调用/Token/推理过程）
- RAG 来源可视化（`RAG_SOURCES` 流式事件 + 前端引用来源折叠面板）

### P3：生产可用性
- **P3-1 后台异步任务**：`lumina_agent_task` 表（V10）、专用线程池、状态流转、提交/查询 API、前端任务列表页
- **P3-2 成本管理**：模型价格表（V11）、CostService 费用计算、消费汇总 API、前端成本仪表盘 + 趋势图表
- **P3-3 安全防护**：PromptInjectionFilter 注入检测（11 种模式）、OutputSanitizer PII 脱敏、AgentRateLimiter 频率限制（Redis 滑动窗口）、ContentModerationService 内容审核

### Prompt 管理
- Flyway V9 `lumina_prompt` 表 + 种子数据
- Prompt CRUD + 版本管理 + 发布/激活
- Agent 执行链路接入 DB 激活 Prompt（租户优先 + 全局回退）
- 前端 Prompt 管理页 + Agent 运行时 Prompt 可见性

### E1：Agent 评估框架
- YAML 数据集管理 + 文件上传导入
- 4 种评分器：精确匹配 / 关键词包含 / 语义相似度（Embedding 余弦）/ LLM Judge（1-5 分制）
- 评估报告：分类统计 + ECharts 柱状图 + 历史趋势折线图
- 异步评估（大数据集）+ A/B 两次评估对比 + CSV 导出
- Flyway V13（dataset + run 两表）+ V14（status 字段）

### P4：K8s 部署完善
- Helm Chart 全量模板（gateway/business-base/agent-service/frontend）
- ConfigMap / Secret / Ingress / HPA
- NOTES.txt 安装后提示
- Nacos 动态路由实际验证通过

### P5：国际化 + 开源就绪
- LICENSE（Apache 2.0）
- CHANGELOG.md 变更日志
- 英文 README + 核心文档（ARCHITECTURE / QUICK_START / AGENT_DEVELOPMENT / WORKFLOW_DESIGN）

### 联调修复
- RedisConfig 读取 `spring.data.redis.password` 并 setPassword
- JwtAuthenticationFilter 重命名为 `JwtAuthenticationGatewayFilterFactory`（符合 Spring Cloud Gateway 命名约定）
- MybatisPlusTenantConfig bean 覆盖 + 拦截器顺序修正（租户先于分页）
- RoleController 新增 `/all` 端点（避免路径匹配冲突）
- business-agent 补充 Nacos Discovery 依赖
- 前端 API 路径补充 `/base` 前缀 + 登录链路扁平结构修复 + SUPER_ADMIN 放行
- Vite proxy 统一走 Gateway + keep-alive agent

### 文件存储
- StorageClient 抽象层（LocalDisk / MinIO）
- 多模态文件上传 + 历史回放

## [1.3.0]

- 多模态对话（文本 + 图片）
- OpenAI / DeepSeek / Claude / Ollama 多 Provider 适配
- Resilience4j LLM 容错（重试/熔断/降级）
- JaCoCo 覆盖率集成
- 前端 vitest 单元测试

## [1.2.0]

- RAG 知识库（Qdrant + Embedding）
- 全链路可观测（MDC + 审计 + Micrometer + OpenTelemetry）
- 前端增强（动态菜单/调试面板/暗色主题/i18n）

## [1.1.0]

- 多轮对话（Redis 热记忆 + DB 冷存储）
- 会话管理 API

## [1.0.0]

- 初始版本
- AgentScope ReAct Agent 集成
- 工具动态注册 + 记忆管理
- 多租户 RBAC + Spring Cloud 微服务架构
