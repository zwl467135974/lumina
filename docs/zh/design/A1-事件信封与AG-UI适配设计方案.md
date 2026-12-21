# A1 事件信封与 AG-UI 适配设计方案

> 路线图：Q1 · 线 A 第 1 项。目标：把 AgentScope 的 SDK 事件收口为 Lumina 自有的事件信封 `AgentEvent`，
> 一次翻译、双协议下发（旧 SSE 协议 + AG-UI 1.0），并修掉 OpenAI 兼容端点的静默丢事件与前端未知事件落正文问题。

## 1. 背景与问题

- 引擎此前把 AgentScope `Event` 直接透传为 `StreamChunk`：`type = event.getType().name()`，事件词汇表是
  AgentScope 的（`REASONING` / `TOOL_RESULT` / `SUMMARY` / `AGENT_RESULT`…），属于外部 SDK 的枚举名。
- 五条事件通道（控制台 SSE、OpenAI 兼容、A2A、审批桥、AG-UI 目标）各自为政，没有统一信封。
- `OpenAiCompatServiceImpl.toDeltaChunk` 用 `mapNotNull` 丢弃非 `FINAL/AGENT_RESULT/REASONING/ERROR` 的事件
  （`ACTING` / `RAG_SOURCES` / `TOOL_RESULT` / 审批卡片等），没有任何日志——"静默丢事件"。
- 前端 `AgentChat.handleChunk` 的 `default` 分支把未知事件的 `content` 追加进 `finalText`：一旦工具结果/摘要/
  自定义事件携带内容，就会混进最终回答。

## 2. 事件信封 `AgentEvent`

位置：`lumina-agent-core/src/main/java/io/lumina/agent/event/AgentEvent.java`，`sealed interface` + record，
`type()` 返回 AG-UI 协议中的 `type` 字段值。

| AgentEvent | AG-UI type | 说明 |
|---|---|---|
| `RunStarted(threadId, runId)` | `RUN_STARTED` | 一次 run 开始，threadId/runId 贯穿事件流 |
| `RunFinished(threadId, runId)` | `RUN_FINISHED` | 正常结束 |
| `RunError(message, code)` | `RUN_ERROR` | 异常终止（不再补 `RUN_FINISHED`） |
| `StepStarted/StepFinished(stepName)` | `STEP_STARTED/FINISHED` | 步骤边界 |
| `TextMessageStart/Content/End(messageId…)` | `TEXT_MESSAGE_START/CONTENT/END` | 最终回答文本；`Content` 通过 `@JsonIgnore` 携带旧协议的 `last` / `tokenUsage` 提示 |
| `ToolCallStart/Args/End(toolCallId…)` | `TOOL_CALL_START/ARGS/END` | 工具调用结构化事件 |
| `ToolCallResult(messageId, toolCallId, content, role="tool")` | `TOOL_CALL_RESULT` | 工具结果（文本输出） |
| `ReasoningStart/ReasoningMessageStart/Content/End/ReasoningEnd` | `REASONING_*` | 推理过程，`role="reasoning"` |
| `Custom(name, value)` | `CUSTOM` | 摘要 / 提示 / RAG 来源 / 审批卡片等扩展事件 |

`@JsonIgnore` 的旧协议提示字段不进入 AG-UI 线格式；AG-UI 编码器只输出协议字段。

## 3. 单一翻译点：`AgentEventTranslator`

`AgentEventTranslator.translate(Event)` 是 AgentScope `Event` 的唯一翻译点：

| AgentScope EventType | AgentEvent | 旧协议投影 |
|---|---|---|
| `REASONING`（last=false） | `ReasoningMessageContent` | `REASONING_CHUNK` |
| `REASONING`（last=true） | `ReasoningMessageContent` + `ReasoningMessageEnd` + `ReasoningEnd` | 只有内容事件投影 |
| `AGENT_RESULT` | `TextMessageContent(…, last, tokenUsage)` | `FINAL`（携带 `last`/`tokenUsage`，与 `AgentServiceImpl` / OpenAI 兼容原有判断兼容） |
| `TOOL_RESULT`（含 `ToolResultBlock`） | `ToolCallStart` + `ToolCallEnd` + `ToolCallResult`（提取 TextBlock 输出） | `TOOL_RESULT`（content 为工具输出文本） |
| `TOOL_RESULT`（无块） | `Custom("TOOL_RESULT", text)` | `TOOL_RESULT` |
| `SUMMARY` / `HINT` / `ALL` | `Custom(typeName, text)` | 同名类型分片 |
| `null` / 未知 | `Custom("CHUNK", text)` | `CHUNK` |

`StreamChunkProjector.project(AgentEvent)` 把事件投影为旧 `StreamChunk`（类型改用 Lumina 自有的
`StreamEventType`：`REASONING_CHUNK` / `FINAL` / `TOOL_RESULT` / `ERROR` 等；`StreamEventType` 新增 `TOOL_RESULT` 常量）。
引擎（`DefaultAgentExecutionEngine`）与 `PlanExecuteAgent` 统一走
`agent.stream(...) -> concatMapIterable(AgentEventTranslator::translate) -> mapNotNull(StreamChunkProjector::project)`。

> 行为变化：旧 SSE 协议的 `type` 不再透传 SDK 枚举名（`REASONING` → `REASONING_CHUNK`，`AGENT_RESULT` → `FINAL`）。
> 前端与 OpenAI 兼容端点原本就同时接受 `FINAL` / `AGENT_RESULT`、`REASONING_CHUNK` / `REASONING`，已同步对齐测试。

## 4. AG-UI 1.0 编码器与端点

### 4.1 `AgUiEventEncoder`

有状态（一次 run 一个实例）：
- 首个 `TEXT_MESSAGE_CONTENT` 自动补 `TEXT_MESSAGE_START(role=assistant)`，run 结束时补 `TEXT_MESSAGE_END`；
- 首个 `REASONING_MESSAGE_CONTENT` 自动补 `REASONING_START` + `REASONING_MESSAGE_START(role=reasoning)`，
  结束或切换文本时补 `REASONING_MESSAGE_END` + `REASONING_END`；
- 源消息 ID 重复出现（续跑段）时映射为新的唯一输出 messageId，避免客户端按 messageId 串消息；
- `finish` 闭合未结束的消息后发 `RUN_FINISHED`；`error` 闭合后发 `RUN_ERROR`，不再发 `RUN_FINISHED`；
- 空 delta 不产生内容事件；
- 输出 JSON 用 `ObjectMapper(NON_NULL)` 序列化 record 并补 `type`。

最小合法序列：
```
RUN_STARTED → TEXT_MESSAGE_START → TEXT_MESSAGE_CONTENT* → TEXT_MESSAGE_END → RUN_FINISHED
```

### 4.2 端点

`POST /api/v1/agents/{id}/agui/run`（`AgUiController`，`@RequirePermission("agent:execute")`，与 OpenAI 兼容 / A2A 同类）。
请求体为 AG-UI `RunAgentInput` 的最小子集：`threadId` / `runId` / `messages[{role, content}]` / `state` / `forwardedProps`；
响应为 SSE，每条 `data:` 是一个 AG-UI 事件 JSON。

- 复用 `AgentService.executeAgentStream` 的完整管线（限流 / 预算 / 注入检测 / 审计 / 记忆）；
- 与 OpenAI 兼容一致：每次携带完整历史、服务端无状态执行（不绑定会话），`threadId`/`runId` 缺省自动生成；
- 通过 `StreamChunkEventMapper` 把 `StreamChunk` 还原为 `AgentEvent`（`FINAL` → 文本消息、`REASONING_CHUNK` → 推理消息、
  `ERROR` → `RUN_ERROR`、其余 → `CUSTOM`），交给 `AgUiEventEncoder`；
- `ERROR` 分片或流异常 → `RUN_ERROR` 并终止（不再发 `RUN_FINISHED`）。

示例：
```bash
curl -N -H "Authorization: Bearer $TOKEN" -H "Content-Type: application/json" \
  -H "Accept: text/event-stream" \
  -d '{"threadId":"t-1","runId":"r-1","messages":[{"role":"user","content":"你好"}]}' \
  http://localhost:8081/api/v1/agents/1/agui/run
```

## 5. OpenAI 兼容端点修复

`OpenAiCompatServiceImpl.toDeltaChunk`：
- `FINAL` / `AGENT_RESULT` → `delta.content`；
- `REASONING_*` 与 `ACTING_*`（子任务进度等过程信息）→ `delta.reasoning_content`（DeepSeek R1 扩展，不污染正文）；
- `ERROR` → `[ERROR] …` 写入 `content`；
- 其余事件（`TOOL_RESULT` / `RAG_SOURCES` / 审批卡片等 OpenAI 线格式无法表达的）显式 `log.debug`，不再静默丢弃。

## 6. 前端

- `AgentChat.handleChunk` 改为显式分支：`FINAL` / `AGENT_RESULT` → `finalText`；`SUMMARY` / `HINT` → 思考区；
  `TOOL_RESULT` / `ALL` 忽略；`default` 不落正文（未知/自定义事件载荷不再混进回答，调试面板仍可见）。

## 7. 测试

- agent-core：`AgentEventTranslatorTest`（10）、`AgUiEventEncoderTest`（9，含最小合法序列、推理闭合顺序、
  重复 messageId、RUN_ERROR、工具事件、CUSTOM、空 delta、StreamChunk 映射）；引擎/PlanExecute 既有用例改走翻译+投影。
- business-agent：`AgUiServiceImplTest`（6：合法序列、缺省 threadId/runId、ERROR 分片转 RUN_ERROR、流异常、空请求校验、
  system/历史拼装）；`OpenAiCompatServiceImplStreamTest`（2：ACTING→reasoning_content、TOOL_RESULT 不落正文、ERROR 前缀）；
  `ControllerPermissionTest` 把 `AgUiController` 纳入"开放协议端点必须且仅声明 agent:execute"。
- 前端：`AgentChat.approval.test.ts` 等 31 项回归通过（257 项全量前端用例通过）。
