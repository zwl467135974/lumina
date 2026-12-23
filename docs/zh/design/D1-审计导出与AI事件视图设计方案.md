# D1 审计导出 + AI 特有事件视图

> 版本：v3.15.0（路线图 Q3）｜对应路线图：第五节线 D 第 1 项、第七节 Q3
> 关联：`docs/zh/design/D5-Agent身份与注册表设计方案.md`（按 Agent 归因）、`推理链可观测性实施方案.md`（Trace）

## 1. 范围与现状问题

路线图线 D 第 1 项：`AuditLogController` 加 CSV 导出 + 覆盖"模型路由、工具调用、审批记录、检索证据"的视图。
采购方明确"只记登录事件算红旗"——审计面要能回答"哪个 Agent、在谁的会话里、这次执行用了什么模型、调了哪些工具、
检索了什么、经过了哪些审批"。

落地前核对代码得到的现状（均已在本设计中处理）：

| # | 现状 | 后果 |
|---|---|---|
| 1 | 审计只有分页查询端点，无导出；全仓库唯一的 CSV 是评估报告的手写实现（非流式、无公式注入防护） | 无法向审计 / 合规方交付 |
| 2 | `lumina_audit_log` 与 Trace、工具用量之间**没有关联字段**，只能靠 Agent + 时间窗口近似对齐 | "这次执行发生了什么"从审计面回答不了 |
| 3 | 模型路由（按复杂度换模型）、RAG 检索、审批创建 / 超时都没有审计 | 四类 AI 事件缺三类半 |
| 4 | 工具审批记录只在 Redis，终态后 **60 秒**即消失；仅人工决定动作有审计 | "审批记录"无法回看，参数与原因丢失 |
| 5 | 审计表索引不支持"租户 + 时间范围"；前端没有时间筛选、模块下拉写死 5 项 | 大表导出退化，查不到要查的 |
| 6 | 审查发现：流式输出落库前才做 PII 脱敏，增量早已把原文下发（属 D6，另案处理） | — |

## 2. 审计导出

`GET /api/v1/audit-logs/export`，权限 `system:audit:export`（V68 种子，按钮级，挂在 `system:audit` 下，
授 SUPER_ADMIN 与 TENANT_ADMIN），端点自身 `@Audit(module = "audit_log", action = "EXPORT")`——导出审计是批量外发动作，必须留痕。

| 设计点 | 做法 | 理由 |
|---|---|---|
| 写出方式 | `StreamingResponseBody`，`CsvWriter` 逐行写，UTF-8 BOM 开头 | 不在内存里拼全量；表格软件直接打开不乱码 |
| 读取方式 | 键集分页：以自增主键 `audit_id` 为游标倒序、每批 500 行 | 导出期间新写入的行不挤进已读范围；没有 offset 漂移导致的重复 / 漏行 |
| 行数上限 | `lumina.audit.export.max-rows`（默认 100000）；超出只导出最近的 N 行 | 保护服务与浏览器；先 `count` 再决定，响应头如实声明 |
| 响应头 | `X-Export-Total`（符合条件的总行数）、`X-Export-Truncated`、`X-Export-Max-Rows` | 前端据此提示"请缩小时间范围分批导出" |
| 公式注入 | 以 `= + - @`（允许前导空白）开头的单元格前置单引号；数字与布尔原样 | 导出内容来自用户数据，防止表格软件执行公式（CSV 注入） |
| 时间范围 | `[startTime, endTime)` 左闭右开，ISO 格式；结束早于开始返回 400 | 相邻两段导出不重不漏 |
| 条件 | 与列表共用 `AuditLogQuery`：module / modules / action / userId / username / agentId / status / 时间 / traceUuid / conversationUuid / aiEvent | 列表看到什么就能导出什么 |
| 租户 | 审计表在租户插件忽略列表里：服务层每条查询显式 `tenant_id = ?`（null 按 0）；响应体在 Servlet 异步线程写出，控制器在请求线程快照 `LoginContext`、在写出线程恢复 | 异步线程上没有登录上下文，漏了就是导出别人的审计 |

CSV 表头为机器可读的英文列名（`audit_id, tenant_id, create_time, user_id, username, agent_id, module, action, status,
target_type, target_id, description, request_method, request_url, request_ip, duration_ms, trace_uuid, conversation_uuid, error_msg`），顺序固定。

`CsvWriter` 放在 `lumina-common`，评估报告导出等后续可复用。

## 3. AI 特有事件视图

### 3.1 关联字段（V68）

- `lumina_audit_log` + `trace_uuid` / `conversation_uuid`（`idx_audit_trace`）与 `idx_audit_tenant_time (tenant_id, create_time)`
- `lumina_tool_usage` + `trace_uuid` / `conversation_uuid`（`idx_tool_usage_trace`）：每次工具调用归属到一次执行
- 存量行为 NULL = 历史事件无关联，不回填

控制器层的 `@Audit` 由切面从方法入参 `conversationId` 取会话（执行类端点在方法返回时才发布审计，那时流还没开始跑）；
运行时事件由发布点自己带 Trace 与会话。

### 3.2 Trace UUID 的跨线程传播

`BaseContext` 新增 `traceUuid`（`TraceCollector.startTrace` 设置、`finishTrace` 清除），并注册
`TraceUuidThreadLocalAccessor` 接入 Micrometer Context Propagation（与会话 ID、会话模式、Agent ID 同一机制）。
工具调用、审批记录、工具用量发生在 Reactor 切换后的线程上，靠它在那些线程上读到当前执行的 Trace UUID——
显式传播，不靠巧合。

### 3.3 运行时审计事件（此前缺失）

| 事件 | 模块 / 动作 | 发布点 | 内容 |
|---|---|---|---|
| 模型路由 | `model_route / EXECUTE` | 引擎路由决策之后（`TraceCollector.auditModelRoute`） | 路由前模型 → 路由后模型（未换模型记"按默认模型"） |
| 检索证据 | `retrieval / EXECUTE` | Agent 外的检索来源流 + Agent 内部检索（`scopedKnowledge` 的检索视图） | 召回片段数、最高分、**命中文档 ID 清单**；不放检索原文与片段内容 |
| 知识库检索接口 | `retrieval / EXECUTE` | `KnowledgeController.search` 的 `@Audit` | 谁调用了检索 |
| 审批发起 | `tool_approval / CREATE` | 审批台账 | 工具名；targetId = approvalId |
| 审批超时 | `tool_approval / UPDATE` | 审批台账（结算为 EXPIRED 时） | 无人决定，没有端点审计可依赖；人工批准 / 拒绝已由决定端点记录，不重复。事件归到发起这次调用的用户（"谁的调用超时了"） |

agent-core 不依赖审计模块：定义 `ExecutionAuditEvent`（与存储无关的事件形状）与 `ExecutionAuditPort`，
business-agent 的 `ExecutionAuditAdapter` 转成 `AuditEvent` 发布（与 MCP 服务端、入站通道的直接发布同一通道）。
审计失败只记日志，不影响执行。线程切换后拿不到 `TraceContext` 时，审计归属回退 `BaseContext`（含 traceUuid），
检索证据不因为线程切换漏记。

**操作人姓名**：`@Audit` 切面在请求线程上，直接带得出用户名；运行时事件由引擎在工作线程上发布，只带 `user_id`。
审计行的 `username` 是落库时的快照（用户改名 / 删除后仍可读），缺了它审计视图上只能看到一个 ID、或因为没有用户被误标成
Agent。落库处（`AuditLogPersistenceHelper`，降级监听器与 MQ 消费者共用）在事件没带用户名但带了 `user_id` 时，
经 `AuditUsernameResolver` 按 ID 取用户名（按主键直查、忽略租户插件，再校验用户属于事件租户）；
查不到或查询失败都只是姓名留空，审计行照常落库。

### 3.4 审批记录持久化

新表 `lumina_tool_approval`（台账，主键 `approval_id`，与 Redis 记录同一个 ID）。Redis 仍是等待期间的权威状态，
台账负责留痕：发起人、Agent、Trace、会话、工具、原因、已脱敏的参数预览、截止时间、最终由谁在何时批准 / 拒绝 / 超时。

- 写入点：`NotificationToolApprovalPort` 在 Redis 登记成功后 `created`；`ToolApprovalServiceImpl.settle` 在终态生效后 `settled`
- 终态更新只对仍处于 `PENDING` 的行生效（与 Redis 的决定权抢占一致，先到先得）
- 两个写入都在工具调用的等待线程上，不一定有请求线程的租户上下文：Mapper 方法 `@InterceptorIgnore(tenantLine)` + SQL 显式带 `tenant_id`
  （与 `AgentTaskMapper` 的后台写入同一做法）；读取在请求线程上，显式带租户条件
- 台账故障只记日志，不影响审批（审批的权威状态在 Redis）
- 查询：`GET /api/v1/agents/tools/approvals`（分页：status / toolName / agentId / traceUuid / 时间范围）、
  `GET /api/v1/agents/tools/approvals/{approvalId}`；权限 `agent:tool-approval`（记录含参数预览与发起人）；跨租户统一 404

### 3.5 前端（审计页）

- 筛选：范围（全部 / 仅 AI 事件）、模块（来自模块目录，分"AI 特有事件 / 平台管理"两组）、操作、操作人用户名、
  Agent ID、结果、时间范围
- 列表：带 Trace 的行显示"Trace"入口（需 `agent:trace`），跳到推理链页并直达该次执行（`/agent/trace?traceUuid=`）；
  审批类行的描述可点开台账详情抽屉（需 `agent:tool-approval`）
- 导出按钮受 `system:audit:export` 控制；下载后提示导出条数，超过上限时提示缩小范围分批导出
- 模块目录 `GET /api/v1/audit-logs/modules` 来自 `AuditModules`（framework）：登记全部已知 module 与"是否 AI 事件"，
  新增模块登记一行；未登记的 module 照常入库与导出，只是不在下拉里
- 列表：时间列按 `YYYY-MM-DD HH:mm` 单行显示（秒放 tooltip）；请求方法作为操作列的第二行（`ENGINE` = 引擎在工作线程上
  记的运行时事件，其余是 HTTP 方法；与动作名相同时不重复）；操作人显示用户名，只有 `user_id` 的历史行退回 `user #id`，
  没有用户时才是 `agent #id`；IPv6 回环 / IPv4 映射地址写成常见形式。11 列的固定宽度合计 + 描述列 min-width 压在
  1440 视口的表格容器（1064px）以内
- 导出失败（条件非法 / 无权限 / 断网）不能当文件下载：下载请求的响应先过 `readJsonBlob`——后端按统一响应体回的 JSON
  错误被识别为业务错误（提示 + reject），`handleExport` 捕获后只恢复按钮

### 3.6 顺带修掉的三处全站问题（真实进程 + 浏览器目检发现）

- **跨域下读不到下载 / 导出响应头**：CORS 只暴露了 `X-Conversation-Id`。浏览器只让脚本读到 CORS 安全清单里的响应头，
  其余必须显式暴露——否则换个来源部署，下载文件名（`Content-Disposition`）与导出提示（`X-Export-*`）悄悄失效。
  单体 `WebMvcConfig` 与网关 `GatewayConfig` 统一暴露 `X-Conversation-Id`、`Content-Disposition`、`X-Export-Total`、
  `X-Export-Truncated`、`X-Export-Max-Rows`
- **下载接口的错误体被当文件**：`request.ts` 对 `responseType: 'blob'` 的响应直接放行（见 3.5）；HTTP 错误体是 Blob 时
  也先读出服务端说明再翻译。技能导出、角色包导出、语音合成等既有下载入口一并受益
- **全站文字链按钮被渲染成实心块**：设计系统给 `primary / success / danger` 按钮设了实心底色 + 边框 + 白字、给 `small`
  设了内边距，Element 自己的 `.is-link` 规则与它们优先级相同且排在更前——`link` 按钮（Agent 列表的行操作、审计页的
  Trace 入口）实际是实心色块，行操作折成两行、单元格里的入口被撑破。`index.scss` 在类型 / 尺寸规则之后补还原块；
  暗色下 link / plain 的 primary / danger 文字换浅一档（品牌色当文字用时在卡片底上只有约 3:1）

## 4. 已知边界（本次不处理）

- **工具调用不逐条写审计行**：每次工具调用已有 `lumina_tool_usage`（append-only）+ Trace 步骤，本次补上 Trace 关联；
  再往审计表复制一份只是体积翻倍。审计面的"这次执行调了哪些工具"= 审计行的 Trace 入口 → 推理链详情。
- **MCP 客户端对外部 server 的调用**：同样走工具适配器，落在工具用量与 Trace 步骤里，不单独写审计行。
- **Agent 凭据使用**：凭据调用的业务动作本身已有审计行，且 V64 起带 `agent_id` 归因；不另记"凭据使用"事件。
- **审计表保留期**：仍未设清理任务（只有 Trace 有 30 天清理）。本次补了 `(tenant_id, create_time)` 索引；保留期涉及合规要求，
  作为后续项单独决定。
- **流式输出的 PII 脱敏点**（现状 6）：归 D6。

## 5. 验证

- 后端单测：`CsvWriterTest` 5（BOM / 转义 / 公式防护 / 数字不处理）、`AuditLogServiceImplTest` 8（租户条件、AI 事件过滤、
  键集游标与行数上限、空表、非法时间范围、旧签名）、`AuditLogControllerTest` 6（CSV 契约、截断响应头、异步线程恢复登录上下文、
  独立权限与自身审计、列顺序、模块目录）、`TraceCollectorAuditTest` 9（Trace UUID 传播、模型路由与检索证据的归属、
  线程切换回退、截断、审计失败不影响执行、工具用量关联）、`ToolApprovalLedgerTest` 9（台账写入 / 终态 / 仅超时记审计 /
  故障不影响审批 / 截断 / 查询租户条件）、`ExecutionAuditAdapterTest` 2、`AuditLogPersistenceHelperTest` 7（姓名补齐的触发条件、
  不覆盖事件自带的用户名、补齐失败不丢审计行、按租户校验用户）、`AuditLogConsumerTest` 5、`WebMvcConfigTest` 1 与
  `GatewayConfigTest` 2（跨域暴露的响应头清单，单体与网关一致）；既有 `NotificationToolApprovalPortTest` 17、
  `ToolApprovalControllerTest` 4、`ToolApprovalControllerHttpTest` 4、`ContextPropagationTest` 8 不受影响
- 前端：`audit.test.ts` 10、`download.test.ts` 7、`locales/audit.test.ts` 3、`request-interceptor.test.ts` 10（下载请求拿到
  JSON 错误体 / HTTP 错误体 / 真文件 / 合法 JSON 数据）、`request.test.ts` 16（含 `readJsonBlob` 4）；`vue-tsc --noEmit` +
  `vite build`
- 真实进程：`scripts/audit/audit_export_smoke.sh` 147 项（模块目录、列表筛选、导出 CSV 的 BOM / 列头 / 截断 / 公式注入防护 /
  与列表同序、导出权限单独授予、运行时审计与操作人姓名、审批台账的批准与超时两条路径、清理后回到基线）；
  验收记录见 CHANGELOG「路线图 Q3：D1」
