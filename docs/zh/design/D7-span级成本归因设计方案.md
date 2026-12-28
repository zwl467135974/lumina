# D7 span 级成本归因

> 版本：v3.15.0（路线图 Q4）｜对应路线图：线 D 第 7 项（12-18 增量）、第七节 Q4
> 关联：`推理链可观测性实施方案.md`（Tracer 与步骤）、`推理链执行中可见与中断闭合.md`（Trace 落库时机）、`C1-插件注册表起步设计方案.md`（模型工厂与 Agent 类型注册表）

## 1. 范围

对标 AWS AgentCore Observability（预览）：按 session、trace、span 给出估算成本。Lumina 这一步做的是**同一口径的归因**——
成本不再在查询时现算，而是落成一本账；每个 Agent、每次会话、每个工具、每个子 Agent 各花了多少，都从这本账里读。

落地前的现状（也是这次要解决的面）：

- 成本从来没有落过库：只有异步任务表（且只算 `COMPLETED`）在查询时现算。
- 会话里的执行（流式入口）、内部 LLM 调用（上下文摘要 / 复杂度路由 / LLM 评分）、子 Agent 的模型调用，都没进过成本与预算。
- 预算只看任务行上的用量，而任务行记的是**最后一次**模型调用的用量——多轮执行只算一轮。
- Trace 行上没有模型名，步骤里没有"是谁发起的"：归因没有数据源。
- 技术债 A21：计价拿不到协议与模型名时按 `default` 兜底，成本失真。

不做的部分：计算 / 内存 / 网关 / 存储这类非 token 费用（Lumina 只转嫁模型 token；工具给的是"占用了多少上下文"）；
与供应商账单对账；多币种换算（账本币种固定 CNY）。

## 2. 账本模型（V75 `lumina_cost_span`）

一行 = 一次模型调用或一次工具调用。字段分五组：

| 组 | 字段 | 说明 |
|---|---|---|
| 归属 | `trace_uuid` + `seq` | 所属执行的 Trace UUID 与步骤序号，唯一键 `uk_trace_seq` |
| | `agent_id` / `agent_name` | 归属 Agent（内部调用可能没有） |
| | `conversation_uuid` / `task_uuid` | 归属会话 / 异步任务 |
| | `tenant_id` / `user_id` | 租户与发起人 |
| 发起者 | `caller_type` | `MAIN` 主 Agent / `SUB_AGENT` 子 Agent / `INTERNAL_LLM` 内部调用 / `TASK_BACKFILL` 升级前任务的回填 |
| | `caller_name` | 发起者名称（专家名、`Supervisor` / `Planner` / `Executor-N` / `Summarizer`）；主 Agent 就是归属 Agent 本身，不重复记 |
| 模型 | `provider` + `model_name` | 计价键。记的是模型实际用的协议与名称，归因不到时为空，**不写成 default**（只有查价才走 default） |
| 用量 | `input_tokens` / `cached_tokens` / `output_tokens` | 输入含缓存命中；`cached_tokens` 是其中命中的部分 |
| | `input_chars` / `result_chars` / `est_tokens` | 仅工具：入参与结果的完整字符数（截断前）、结果占用上下文的估算 token |
| 结果 | `success` / `duration_ms` | 这一次调用是否完成、耗时 |
| 计价快照 | `input_price` / `cached_price` / `output_price` | 写入时的单价（元 / 千 token） |
| | `cost` / `pricing_source` | 本次费用；`MATCHED` 按模型定价 / `DEFAULT` 兜底行 / `FALLBACK` 内置价 / `NOT_APPLICABLE` 工具 |
| | `cost_date` | 发生日期（写入时在 Java 侧取，按天汇总不在 SQL 里截日期） |

索引：`(tenant_id, cost_date)`、`(tenant_id, agent_id, cost_date)`、`(tenant_id, user_id, cost_date)`、`conversation_uuid`。
带 `tenant_id`，租户插件自动接管，不进 `ALWAYS_IGNORE`。

同一次迁移给 `lumina_model_pricing` 加了 `cached_price`（缓存命中 token 的单价；为空按输入价计）——各家对缓存命中的输入按折扣计价，
策略文档引用的数据里缓存读取占比过半，不单独计价会高估成本。

## 3. 写入：与推理链步骤同源同链

**不另起采集点。** 账本的数据来自 `TraceContext` 的步骤：Tracer 每记一步推理 / 工具调用，账本多一行。

### 3.1 步骤上的归因字段（`TraceStep`）

`actorType`（主 / 子 / 内部）、`actor`（发起的 Agent 名）、`toolName`、`model` / `provider` / `cachedTokens`（仅推理步骤）、
`inputChars` / `outputChars`（仅工具步骤，截断前）、`success`。旧数据的步骤没有这些字段，读到的是 null。
协议类型由模型工厂提供（`ChatModelFactory.providerOf`）：工厂创建过的实例都记得类型，弱引用键；不是工厂创建的（测试替身、
被包装过的）返回空，步骤上就不记协议。

### 3.2 发起者怎么认定

`callAgent` 把"这棵子树的执行者"（类型 + 名称）写进 Reactor Context，`callModel` / `callTool` 读出来记在步骤上。

- 经 Reactor Context 进入、且是**主 Agent** 的 → `MAIN`；其余（ThreadLocal 兜底进入的、编排器起的）→ `SUB_AGENT`。
- 主 Agent 的认定**不依赖事件日志**：日志开启时是第一个经 Reactor Context 进入的（`RunJournal.agentEntered`）；
  日志关闭时是名字与这次执行的归属 Agent 相同的那一个。此前在日志关闭的部署里，所有经 Context 进入的都会被认成主 Agent。
- 编排器在组合流里自己起的子 Agent（Plan-Execute 流式路径的执行器 / 汇总）经 Context 进入，按"第一个进入的即主 Agent"会被认成主 Agent
  → 由编排器打上 `ORCHESTRATED_SUB_AGENT` 记号，成本按 `SUB_AGENT` 记；事件日志的"主"认定不变（那是 Run 记日志的那一个）。
- 独立的内部 LLM 调用自带 Trace（`agent_type = INTERNAL_LLM`），整条都是 `INTERNAL_LLM`。

各类 Agent 的结果：ReAct → 主 Agent `MAIN`；MultiAgent → `Supervisor` / 专家 / `Summarizer` 都是 `SUB_AGENT`（没有 `MAIN`）；
PlanAndExecute → `Planner` / `Executor-N` / `Summarizer` 都是 `SUB_AGENT`；规划失败后回退到普通执行的 → `MAIN`。

### 3.3 流式路径上的同步桥（真实进程冒烟抓到的缺口）

流式入口在装配线程上 `startTrace`，之后 Trace 只经 Reactor Context 交接；而编排器（多 Agent 主管、规划器）用
`agent.call().block()` **另起一条 Reactor 链**，Context 传不过去，Tracer 只能靠线程上的 Trace 兜底——可工作线程上没有。
结果是流式路径上 MultiAgent 的全部模型调用、PlanAndExecute 的规划调用一条都记不到：推理链没有步骤、账本没有行、预算不计。

修法：`TraceCollector.withCurrentContext(ctx, action)`——在一段同步代码执行期间把当前线程的 Trace 指向这次执行的 Trace，结束后还原。
调用点两处：`AgentTypeHandler.stream` 的默认实现（同步执行落到工作线程时）与 `PlanExecuteAgent.executeStream`（规划那一次调用）。

### 3.4 落库链与幂等

`TraceCollector` 的持久化链上，先 `TraceSink.save`（Trace 行）再 `CostSpanSink.sync`（账本），各自 try/catch：一个失败不拖累另一个，
账本写失败只记一条 warn（"成本账本同步失败"），这一步留给下一次同步（按步骤刷新 / 收尾）补上。

- 逐个步骤插入，以 `(trace_uuid, seq)` 唯一键兜底幂等——**不用"已同步到第几步"的水位**：并行的模型 / 工具调用可能乱序完成，水位会漏掉后完成的早序号步骤。
- 每个执行记一份同步状态（Caffeine，30 分钟无访问过期）：已处理的步骤序号 + 是否已收尾。收尾之后还会再来一次同步
  （最后一步的进度刷新排在收尾落库的后面），那一次直接跳过——此前每次执行都把全部步骤再插一遍、靠唯一键失败，白白消耗自增 id。
- 还没有用量的推理步骤（模型还没回报用量就到了一次进度刷新）不算处理过，下一次同步再看。
- 没有计费单元的步骤（检索、记忆注入、汇总）不进账本；调用失败、模型没回报用量的推理步骤也不进（没有可计价的用量）。

### 3.5 内部 LLM 调用不双记

内部调用（`InternalLlmClient`）自带 Trace，并把它经 Reactor Context 交给 Tracer：模型调用那一步由 Tracer 记在内部调用自己的 Trace 上。
不这么做的话，调用线程上正有一个执行 Trace 时（同步执行线程里触发的上下文摘要），Tracer 会经 ThreadLocal 兜底把这一步记到那个执行上
——同一笔用量落两条 Trace，成本算两遍。

## 4. 计价

- **定价顺序**：（协议 + 模型）精确匹配 → `default/default` 兜底行 → 内置价（输入 0.002 / 输出 0.006 元每千 token）。
  三种来源分别记 `MATCHED` / `DEFAULT` / `FALLBACK`，页面上据此提示"有多少调用只是粗估"。
- **缓存价**：`cached_price` 为空 = 没配，按输入价计（与此前口径一致）。
- **算法**：输入未命中、缓存命中、输出三段各自 HALF_UP 到 6 位再相加。运行时、回填 SQL、冒烟核对三处是同一个算法。
- **快照随行**：三个单价与费用在写入时定下，之后改价不改历史。查价结果缓存 1 分钟（一次执行里同一种模型会连续调用多次，不必每步查库），改价一分钟内生效。
- 工具没有直接费用：`cost = 0`、`pricing_source = NOT_APPLICABLE`；`est_tokens` 只是估算（ADR-004：估算值不用于计费），用来比较各工具谁更占上下文——
  步骤上只留了截断到 500 字符的文本，按"估算值 × 完整长度 / 截断长度"放大。

## 5. 读取：一个口径

汇总、趋势、归因、预算、推理链详情都读账本：

- SQL 只做分组求和（`COUNT` / `SUM` / `MAX`），不依赖数据库方言函数；跨天与跨计价来源的合并、占比、排序取前 N 在 Service 里算。
  每个维度是一次"按天 + 维度 + 计价来源"的分组查询，模型与工具两个维度的结果合计与"按模型 / 按工具"共用。
- 归因桶的身份是后端给的稳定 `key`：Agent 是 `agentId`、会话是 UUID、**子 Agent 是 `agentId/callerName`**（`Summarizer` / `Planner` 这类编排角色
  各个 Agent 下都有，只按名字会并成一项、只挂第一个 Agent 的名字）、模型是 `provider/modelName`、执行者类型是类型码。
  `name` 是显示名、`detail` 是副行（子 Agent 所属的 Agent、模型所属的协议）。没有归属会话的执行并进 key 为空串的一项，不从合计里消失。
- 工具维度没有费用与占比（都是 null，前端显示 `-`），按估算占用的上下文从大到小排。
- `ledgerSince`：账本从哪天开始有逐笔明细（回填行不算），前端据此写一行"逐笔明细自 X 起记录"。
- 预算（`BudgetServiceImpl`）：已发生费用 = 账本里该范围自周期开始起的 `SUM(cost)`。此前只对"已完成 + 进行中"的异步任务按任务行现算。

## 6. 接口与前端

| 接口 | 权限 | 说明 |
|---|---|---|
| `GET /api/v1/cost/summary?days=` | `cost:view` | 汇总：日期范围、币种、执行数、模型 / 工具调用数、输入 / 缓存命中 / 输出 token、费用、按定价来源的调用数、费用最高的 Agent；不传 `days` 为全部 |
| `GET /api/v1/cost/trend?days=` | `cost:view` | 每天一个点，没有补零以外的空档 |
| `GET /api/v1/cost/attribution?days=&limit=` | `cost:view` | 合计 + 六个维度的前 N（`byActorType` / `byAgent` / `byConversation` / `bySubAgent` / `byModel` / `byTool`）+ `ledgerSince` |
| `GET /api/v1/cost/spans?traceUuid=` | `cost:view` 或 `agent:trace` | 某次执行的账本明细，按步骤序号；推理链详情页要展示每一步的费用 |

`days` 1..365、`limit` 1..100，超出由入参校验拒绝（业务码 400）。金额对外保留 4 位小数。

前端：

- **成本仪表盘**（`/cost`）：四张统计卡 + Token 用量；"没有按模型定价"的提示；费用构成（按执行者类型分段）；成本归因（Agent / 会话 / 子 Agent / 模型 / 工具
  五个维度切换）；消费趋势。`default/default` 的模型显示「未知模型」。
- **推理链详情**（`/agent/trace?traceUuid=`）：五张统计卡里新增费用；每个步骤头部带执行者标签、模型、缓存命中、步骤费用。

样式细节见 `lumina-frontend/DESIGN.md`「成本仪表盘与成本归因（成本仪表盘，D7）」。

## 7. 保留与清理

账本一行只增不改。保留期默认 180 天（`lumina.agent.cost.retention-days`），比推理链（30 天）长得多：预算与对账要往回看，
推理链只是排障；要盖住最长的预算周期（月）与趋势图的最长区间（90 天）。定时任务每天 3:40（`lumina.agent.cost.cleanup.cron`）
按 1000 行一批删除（`lumina.agent.cost.cleanup.enabled`），跨租户执行（`@InterceptorIgnore(tenantLine = "true")`）。

## 8. 升级与回填

V75 把升级前**已有用量的异步任务**每个回填一行：`caller_type = TASK_BACKFILL`、`seq = 0`、`trace_uuid = task_uuid`，带 Agent 名、
完整单价快照，定价顺序与算法同运行时。这样升级当月的成本与预算不归零，汇总 / 趋势 / 归因里它是单独的一类（费用构成里的"升级前的异步任务"）。

回填的局限：用量取任务行上的值（只有最后一次模型调用的用量，**低于真实消耗**）；升级前的会话消耗此前从未计价，不回填。

回滚：`DELETE FROM lumina_cost_span WHERE caller_type = 'TASK_BACKFILL'`（只撤回填）；`DROP TABLE lumina_cost_span`；
`ALTER TABLE lumina_model_pricing DROP COLUMN cached_price`。

## 9. 顺带修掉的既有问题

这些不是 D7 引入的，是做账本时数据对不上才暴露出来的：

| 问题 | 表现 | 修法 |
|---|---|---|
| 流式路径上编排类类型的模型调用记不到（3.3） | MultiAgent 流式、PlanAndExecute 的规划：推理链无步骤、成本不计 | 同步桥 `withCurrentContext` |
| 主 Agent 认定依赖事件日志 | 日志关闭时经 Context 进入的都被认成主 Agent | 认定规则与日志无关（3.2） |
| 执行结果上的用量只有最后一次模型调用 | 多轮执行、子 Agent 的消耗被低估；任务行、流式终态分片都是 | 以推理链逐步记的总和为准（与账本同源） |
| 内部 LLM 调用可能双记 | 同步执行线程里触发的上下文摘要记到执行 Trace 上 | 内部调用自带 Trace 并经 Context 交接（3.5） |
| 技术债 A21：计价拿不到协议与模型名 | 成本按 `default` 失真 | 步骤记实际的协议 + 模型；预算读账本 |
| 升级后首次启动，新建的租户表不带租户条件 | 租户表探测跑在 Flyway 之前，这次迁移刚建的表（如 `lumina_cost_span`）不在检测结果里，此前直接放过——重启之前都没有租户过滤 | 探测结果里没有的表名按表名现查一次 `information_schema` 区分全局表与晚建的租户表；查不了库时按含租户列处理（fail-closed） |
| 集成测试一直跑在"没有租户 SQL 过滤"的状态下 | 测试用的 `AgentServiceOnlyApplication` 被 `LuminaAgentApplication` 当成嵌套配置类扫进来，框架自动配置被提前注册、条件不成立被跳过 | 排除过滤器补上 `AutoConfigurationExcludeFilter` |
| 模型定价创建 / 修改走不通 | `ModelPricingDTO` 的价格是 `BigDecimal`，却标了只适用于字符串的 `@NotBlank`：校验一跑就抛 `UnexpectedTypeException` | 改 `@NotNull`，补 DTO 校验测试 |
| 工具结果字符数不准 | 结果块列表的 `toString()` 带方括号与包装（`[ok]`） | 取各文本块拼接 |
| 步骤的开始时间戳写进了 `steps` JSON | transient 字段被 Lombok 生成的 getter 暴露给 Jackson | `@JsonIgnore` |
| 账本重复写入 | 收尾后的再一次同步把全部步骤重插一遍 | 同步状态（3.4） |
| 按子 Agent 归因并项 | 两个 Agent 的 `Summarizer` 并成一项 | 分组键 `agentId/callerName` |
| 警示标签 / 提示条显示成靛蓝 | `el-tag--warning` / `el-alert--warning` 的文字颜色写成了品牌浅色 | 改用自己的语义色 token |

## 10. 边界

- **工具调用的 `success` 是"调用是否完成"**：抛异常、被守卫拒绝为 0；工具自己返回 `success:false` 的载荷时为 1（与 `ToolInvocationRecorder`、
  指标、事件日志的口径一致）。
- 回填只覆盖升级前的异步任务，且用量低于真实消耗；升级前的会话消耗不在账本里。
- 进行中的执行已花掉的部分同样占预算（账本在每一步发生时落账）；预算检查本身的时机没有变。
- 报价缓存 1 分钟：改价后一分钟内新发生的调用才按新价计。
- PlanAndExecute 流式路径里，事件日志的"主 Agent"概念没有变（组合流里第一个进入的子 Agent 就是这次 Run 记日志的那一个）；变的只是成本归因。
- `est_tokens` 是估算值，不进成本。
- Trace 的 ThreadLocal 由 `finishTrace` 在流结束的那个线程上清掉；装配线程上设的那一份在流式路径下可能残留到下一次 `startTrace`（既有行为，这次没有改）。
  > **后续变更（v3.15.0，2026-12-28）**：这条已定位并修掉。残留的是两个问题——(1) 流式路径里 `startTrace` 在启动线程（请求线程）上设了绑定，
  > `finishTrace` 却在流结束的那个线程上跑，启动线程的那一份没人清，线程池线程带着它直到下一次 `startTrace` 覆盖；期间这个线程上不经
  > Reactor Context 的调用（`InternalLlmClient` 这类走 ThreadLocal 兜底的）会记到别人的 Trace 上。(2) 反过来 `finishTrace` 无条件清当前线程的
  > 绑定，如果它跑在一个已经属于另一次执行的线程上，会把别人的绑定清掉。现在：流装配完成（`contextWrite` 之后）就在启动线程上解绑
  > （`TraceCollector.detachFromThread`，只解 `CURRENT`——`BaseContext.traceUuid` 留给在调用线程上阻塞订阅的同步路径）；
  > `finishTrace` 只清"是自己这一次的"绑定（`releaseThreadBinding`）。`DefaultAgentExecutionEngineTraceTest` 守护

## 11. 验证

- 单元 / 集成测试（后端）：`TraceCollectorCostLedgerTest`、`TraceCollectorContextBindingTest`、`LuminaTraceTracerAttributionTest`、
  `AgentTypeHandlerStreamContextTest`、`DefaultAgentExecutionEngineUsageTest`、`DbCostSpanSinkTest`、`CostLedgerServiceImplTest`、
  `CostLedgerIntegrationTest`、`BudgetServiceImplTest`、`TenantLineHandlerImplTest` 等。
- 真实进程冒烟 `scripts/cost/cost_ledger_smoke.sh`（真实模型）152 项通过：接口鉴权与入参校验 → 执行前基线（接口与账本 SQL 对得上）
  → ReAct 工具循环（账本与推理链步骤同 seq 同类型）→ PlanAndExecute 异步任务 + 流式入口 → MultiAgent 流式 → 定价链
  （兜底价 → 按模型定价，每一行费用 = 单价快照 × 用量，整数算术核对）→ 汇总 / 趋势 / 归因 / 明细 / 预算与 SQL 一致 → 数据清回基线。
  22 行账本消耗 22 个自增 id（没有重复写入）。脚本建的 Agent 只配只读工具白名单——全部工具放开时，没人值守的执行里模型会去调
  要审批的工具，卡在审批等待里 240 秒
- 全量回归：后端 `mvn test` 2377 项运行（14 跳过，0 失败）；前端 vitest 52 文件 / 494 项通过，`vue-tsc --noEmit` 与 `vite build` 通过
- 浏览器目检（亮 / 暗）：成本仪表盘、推理链详情的费用卡片与步骤标签
