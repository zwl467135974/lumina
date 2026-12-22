# Q2 加固：内部 LLM 调用收编（影子直连清零）+ 记忆权限越权面核对

> 版本：v3.15.0（Q2 收尾后的两件"优先小事"）｜对应路线图：第五节线 B / 线 C 注记、"优先做的四件小事"

## 1. 范围

路线图"优先做的四件小事"里剩下的两件：

1. **收编 5 处影子直连**：`ContextSummarizerImpl` / `ReflectiveMemoryServiceImpl` / `ComplexityModelRouter` /
   `MemoryCompactionJob` / `LlmJudgeScorer` 各自 `new ReActAgent().call().block()`，绕过引擎级治理
2. **记忆权限越权面核对**：长期记忆 / 反思记忆 / 记忆整理 / 冷启加载在多用户、多会话、多租户下是否存在跨用户或跨租户读取面
   （微软"共享记忆"风险同类问题）

## 2. 内部 LLM 调用薄通道（`InternalLlmClient`）

`io.lumina.agent.service.support.InternalLlmClient`（business-agent，`@Component`）：一次单轮、无工具、无会话状态的文本调用。

| 治理 | 收编前 | 收编后 |
|---|---|---|
| 模型创建 | 五处各写一份 `ChatModelFactory.create` + 各自的 `resolveApiKey`（含 env 回退与废弃变量告警） | 统一一处：`ChatModelFactory` + 全局默认配置；调用方可用 `llmConfig` 覆盖（路由的 simpleModel、评分的 temperature=0、摘要的 maxTokens） |
| 熔断 / 重试 | 绕过 | `LlmResilienceWrapper.execute("internal-llm:" + purpose, ...)`，与 Agent 执行共用同一个熔断器（内部调用打挂上游同样触发熔断保护） |
| 预算 | 绕过（内部调用不查预算） | 有归属 Agent 时先 `BudgetService.checkBudget(agentId, conversationUuid)`（`agentId` 取请求值，回退 `BaseContext.getAgentId()`）；超限抛 `BUDGET_EXCEEDED`，与前台一致；可用 `checkBudget(false)` 显式关闭 |
| Trace | 无（推理链里看不到这些调用） | 每次调用落一行 `agent_type=INTERNAL_LLM`、`agent_name=internal_llm:<purpose>`、`agent_id / conversation_uuid / tenant_id / create_by` 取自请求或 `BaseContext`；含 1 个 `REASONING` 步骤（prompt/completion token、耗时）与 token 汇总。用 `TraceCollector.saveStandalone(ctx)` 落库——**不碰 ThreadLocal**，不会覆盖/清掉调用线程上正在进行的执行 Trace（摘要与复杂度路由就发生在执行链路里） |
| 指标 | 无 | `agent.internal.llm.calls{purpose,result}`、`agent.internal.llm.tokens{purpose,kind=input|output}` |

- 失败一律上抛（预算超限 `BusinessException`、熔断打开 Resilience4j 异常、模型异常），由调用方决定降级，与收编前各调用方的
  try/catch 语义一致：摘要放弃（回退确定性修剪）、反思记忆跳过、路由回退默认模型、LLM 评分回退包含评分
- 五个 purpose：`context-summarizer`、`reflective-memory`、`complexity-router`、`memory-compaction`、`llm-judge`
- 收编后 business-agent 主代码里只剩 `InternalLlmClient` 一处 `ReActAgent`；agent-core 里剩下的都在引擎内部
  （`DefaultAgentExecutionEngine` / `PlanExecuteAgent` / `MultiAgentSupervisor`）

### 2.1 顺带修复：Trace 的租户 / 发起人归属

`AgentTraceSink.save` 跑在 `CompletableFuture.runAsync`（公共池，无 `BaseContext`），原先在落库线程里读
`BaseContext.getTenantId()` / `getUserId()`——所有 Trace 的 `tenant_id` 都落成 0、`create_by` 为 null，多租户下按租户过滤的
Trace 列表根本查不到。改为优先取 `TraceContext` 上由 `TraceCollector.startTrace` 在启动线程捕获的 `tenantId` / `createBy`
（新增字段），`BaseContext` 只作兜底。

## 3. 记忆权限越权面核对

### 3.1 结论：不存在跨用户 / 跨租户读取面

| 路径 | 隔离依据 |
|---|---|
| 反思记忆提取（写） | 按 `(user_id, agent_id, tenant_id)` 入库；`userId == null`（匿名）直接跳过 |
| 长期记忆注入（引擎读） | `getLongTermMemories(BaseContext.getUserId(), agentId)` → 查询恒带 `user_id = ?`；匿名入口（公开分享、IM 未绑定用户）`userId` 为空 → 返回空、不注入 |
| 长期记忆管理接口 | `list/delete/deleteAll` 都按当前登录用户 `userId` 过滤，删除校验属主（非本人统一 404，不泄露存在性） |
| 记忆整理产物（写） | 按会话属主 `(conversation.user_id, conversation.agent_id, conversation.tenant_id)` 入库，只注入属主自己的会话 |
| 租户隔离 | `lumina_long_term_memory` 带 `tenant_id`，读写都走租户插件；记忆整理作业只处理 `tenant-whitelist` 里的租户并按租户切换 system 上下文 |
| 冷启记忆（会话历史） | 按会话 UUID 加载；引擎入口 `AgentServiceImpl.resolveConversation` → `ConversationService.getByUuid` 已做租户 + 属主校验（管理员除外，属管理权限） |
| 会话热记忆 / Agent 状态 | Redis 键按会话 UUID（随机 32 hex）或 `userId:sessionId` 隔离，使用前必经会话属主校验 |

### 3.2 核对中发现并修复的两个真问题

1. **反思记忆的异步线程丢了租户**（`AgentServiceImpl.triggerReflectiveMemory`）：提交到 `agentTaskExecutor` 后 worker 线程没有
   `BaseContext`，`ReflectiveMemoryServiceImpl` 读 `BaseContext.getTenantId()` 恒为 null → 记忆的 `tenant_id` 全写成 0。
   多租户下租户用户的反思记忆落进租户 0（读时被租户插件过滤 → 功能静默失效；也属于租户隔离缺陷）。修复：调用线程快照
   `LoginContext`，worker 里 `BaseContext.setCurrent(ctx)`、`finally BaseContext.clear()`（与异步任务同一模式）——
   记忆入库的租户、薄通道的预算检查与 Trace 归属同时受益。
2. **记忆整理作业会整理匿名会话**（`MemoryCompactionJob`）：`lumina_long_term_memory.user_id` 为 `NOT NULL`，匿名会话
   （`conversation.user_id` 为空）提炼后插入失败 → 该会话永远不会被标记为已整理，每次运行都重复消耗一次 LLM 调用。
   修复：候选查询加 `user_id IS NOT NULL`，`compactConversation` 再加一道防御跳过（匿名会话的记忆也没有归属人，永远不会被注入）。

### 3.3 未改动的已知边界（说明）

- `getLongTermMemories` 的查询条件保留 `agent_id = ? OR agent_id IS NULL`（"用户级全局记忆"语义）；当前所有写入方都带
  `agent_id`，不会产生 `agent_id IS NULL` 的行
- 长期记忆注入为 SYSTEM 消息（"以下是关于用户的长期记忆"）；记忆内容来自该用户自己的对话，与用户输入同一信任级
- 记忆整理作业默认关闭（`lumina.agent.memory.compaction.enabled=false`）且需要租户白名单

## 4. 验证

- 新增：`InternalLlmClientTest` 9（预算 / 熔断包装 / Trace 归属与 token / 指标 / 失败上抛 / 归属回退 BaseContext）、
  `TraceCollectorTest` 2（启动线程捕获租户与发起人；`saveStandalone` 不碰当前 Trace）、`AgentTraceSinkTest` 3（租户与发起人取 ctx 而非异步线程）
- 更新：`ContextSummarizerImplTest` 5、`ReflectiveMemoryServiceImplTest` 9（请求归因、按当前租户入库、读取查询恒带 `user_id`）、
  `MemoryCompactionJobTest` 14（匿名会话跳过 + 候选查询 `user_id IS NOT NULL`）、`EvaluationScorerTest` 10（LLM 评分走薄通道与失败回退）、
  `AgentServiceImplTest` 19（反思记忆 worker 看到捕获的租户上下文）
- 全量回归：见 CHANGELOG 的验收记录
