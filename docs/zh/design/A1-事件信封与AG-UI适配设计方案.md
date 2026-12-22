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
- 真实模型验收（2026-12-22）暴露了事件源本身的问题：引擎订阅的 `agent.stream(...)` 属于 AgentScope 2.0.0 已整体
  `@Deprecated(forRemoval = true)` 的粗粒度流，其 `StreamingHook` 在每段推理结束时用完整消息重发一遍（`last=true`），
  且思考与正文混在同一种 `REASONING` 事件里——最终答案在推理区出现两遍，AG-UI 把回答标成推理，工具调用只有结果。
  合成事件的单测看不出这些，因此事件源切换到细粒度 `streamEvents()`（见第 3 节）。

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

事件源是 AgentScope 2.0 的 `ReActAgent#streamEvents()`（`Flux<io.agentscope.core.event.AgentEvent>`，细粒度：
文本块 / 思考块 / 工具调用 / 工具结果各有独立的 START/DELTA/END）。已废弃的 `Flux<Event>` 粗粒度流
（`StreamableAgent` / `Event` / `StreamOptions`，2.0.0 起 `@Deprecated(forRemoval = true)`）不在主代码中使用：
它的"最后一片"会把全文重发一遍，且无法区分正文与思考（真实模型验收时最终答案在推理区出现两遍，
AG-UI 与 OpenAI 兼容的 `reasoning_content` 同样受影响）。

`AgentEventTranslator`（有状态，一次流式执行一个实例；`Flux.defer` 保证每次订阅各用一个）：

| AgentScope 事件 | AgentEvent | 旧协议投影 |
|---|---|---|
| `TEXT_BLOCK_START/DELTA/END` | `TextMessageStart` / `TextMessageContent`（增量）/ `TextMessageEnd` | `TEXT_CHUNK`（增量） |
| `THINKING_BLOCK_START/DELTA/END` | `ReasoningStart` / `ReasoningMessageStart` / `ReasoningMessageContent` / `ReasoningMessageEnd` / `ReasoningEnd` | `REASONING_CHUNK` |
| `TOOL_CALL_START/DELTA/END` | `ToolCallStart` / `ToolCallArgs` / `ToolCallEnd` | `TOOL_CALL_START` / `TOOL_CALL_ARGS` / `TOOL_CALL_END`（JSON 载荷） |
| `TOOL_RESULT_START/TEXT_DELTA/DATA_DELTA/END` | 增量以 `Custom("TOOL_RESULT_CHUNK")` 透出；`END` 时发 `ToolCallResult`（累积文本） | `TOOL_RESULT_CHUNK` / `TOOL_RESULT`（JSON 载荷） |
| `AGENT_RESULT` | `TextMessageContent(…, last=true, tokenUsage)`；终态文本与最近一个完成的正文块一致时复用其 messageId | `FINAL`（完整终态文本 + tokenUsage） |
| `HINT_BLOCK` / `CUSTOM` / `EXCEED_MAX_ITERS` / `ALL_TOOLS_DENIED` / `REQUEST_STOP` / 确认类事件 | `Custom(类型名, 值)` | 同名类型分片 |
| `AGENT_START/END`、`MODEL_CALL_START/END`、`DATA_BLOCK_*` | 不产出（运行生命周期由协议层的 `RUN_*` 表达） | 无 |

- **消息 ID**：AgentScope 的块 ID 是常量（文本块恒为 `"text"`、思考块恒为 `"thinking"`），不能当消息标识；
  翻译器在每次块 START 时生成唯一 messageId，START/DELTA/END 三段共用；缺失 START 的增量会补发边界。
- **子 Agent**（事件带 `source`）：正文/思考增量按推理消息输出，结果为 `Custom("SUBAGENT_RESULT")`——
  子 Agent 的返回不会被当作最终回答，也不会扰动父 Agent 的正文块状态；工具调用 ID 加 `source:` 前缀。
- **工具事件载荷**（`ToolEventPayload`）：工具调用生命周期需要 `toolCallId` 把开始/参数/结束/结果串起来，
  纯文本装不下；与 `TOOL_APPROVAL_*` 一样用 JSON 载荷，写入方（投影）与读取方（AG-UI 映射）共用同一组字段名。

`StreamChunkProjector.project(AgentEvent)` 把事件投影为旧 `StreamChunk`（类型用 Lumina 自有的 `StreamEventType`，
新增 `TEXT_CHUNK` / `TOOL_CALL_START` / `TOOL_CALL_ARGS` / `TOOL_CALL_END` / `TOOL_RESULT_CHUNK`）。引擎
（`DefaultAgentExecutionEngine`）与 `PlanExecuteAgent` 统一走
`agent.streamEvents(msgs) → concatMapIterable(translator::translate) → mapNotNull(StreamChunkProjector::project)`。

> **旧协议契约**：正文先以 `TEXT_CHUNK` 逐段下发，结束时 `FINAL` 下发该段完整终态文本（与落库/记忆/成本一致）；
> 终态与其前的增量重复，去重由展示方负责。工具调用之前的正文是过程叙述，不算最终回答。
> 读 `FINAL` 的既有逻辑（落库、记忆、成本、公开分享过滤）不受影响。

> 行为变化：旧 SSE 协议的 `type` 不再透传 SDK 枚举名；正文不再以 `REASONING_CHUNK` 下发（此前文本与思考无法区分，
> 非思考模型的回答会被当成"推理过程"显示）。

## 4. AG-UI 1.0 编码器与端点

### 4.1 `AgUiEventEncoder`

有状态（一次 run 一个实例）：
- 首个 `TEXT_MESSAGE_CONTENT` 自动补 `TEXT_MESSAGE_START(role=assistant)`，run 结束时补 `TEXT_MESSAGE_END`；
- 首个 `REASONING_MESSAGE_CONTENT` 自动补 `REASONING_START` + `REASONING_MESSAGE_START(role=reasoning)`，
  结束或切换文本时补 `REASONING_MESSAGE_END` + `REASONING_END`；
- 源消息 ID 重复出现（续跑段）时映射为新的唯一输出 messageId，避免客户端按 messageId 串消息；
- **消息不交错**：工具调用相关事件（`TOOL_CALL_START/ARGS/END/RESULT`）出现即闭合当前打开的文本/推理消息——
  工具调用之前的正文（过程叙述）与之后的正文（最终回答）是两条消息；
- **终态去重**：`last=true` 的文本内容若与同一源消息已输出的内容一致（忽略文本块间换行）则不再输出；
- `finish` 闭合未结束的消息后发 `RUN_FINISHED`；`error` 闭合后发 `RUN_ERROR`，不再发 `RUN_FINISHED`；
- 空 delta 不产生内容事件；
- 输出 JSON 用 `ObjectMapper(NON_NULL)` 序列化 record 并补 `type`。

真实模型一次带工具调用的 run 的实际输出：
```
RUN_STARTED → TOOL_CALL_START → TOOL_CALL_ARGS → TOOL_CALL_END → TOOL_CALL_RESULT
→ TEXT_MESSAGE_START → TEXT_MESSAGE_CONTENT → TEXT_MESSAGE_END → RUN_FINISHED
```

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
- 通过 `StreamChunkEventMapper`（一次 run 一个实例）把 `StreamChunk` 还原为 `AgentEvent`：
  `TEXT_CHUNK` / `FINAL` → 文本消息内容，`REASONING_*` / `ACTING_*`（子任务进度）→ 推理消息内容，
  工具调用生命周期按 JSON 载荷里的 `toolCallId` 还原（纯文本载荷兜底生成调用 ID），`TOOL_RESULT_CHUNK` 丢弃
  （AG-UI 没有结果增量事件，完整结果随其后的 `TOOL_CALL_RESULT` 下发），`ERROR` → `RUN_ERROR`，其余 → `CUSTOM`；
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
- `REASONING_*`（思考增量）与 `ACTING_*`（子任务进度等过程信息）→ `delta.reasoning_content`（DeepSeek R1 扩展，不污染正文）；
- `ERROR` → `[ERROR] …` 写入 `content`；
- `TEXT_CHUNK` 与工具调用生命周期（`TOOL_CALL_*`、`TOOL_RESULT_CHUNK`）不下发：正文只随终态 `FINAL` 输出，
  保证流式与非流式的 `content` 一致（工具调用之前的过程叙述不算回答）；
- 其余事件（`TOOL_RESULT` / `RAG_SOURCES` / 审批卡片等 OpenAI 线格式无法表达的）显式 `log.debug`，不再静默丢弃。

## 6. 前端

`AgentChat.handleChunk` 显式分支：
- `TEXT_CHUNK` 进入"未定稿正文"缓冲并实时显示在答案区（真正的打字机效果；此前正文只在推理区滚动）；
- `TOOL_CALL_START` 到达时，此前的未定稿正文是过程叙述——移入思考区，答案区只留最终回答（与落库一致）；
  工具名进入"工具调用"区；
- `FINAL` / `AGENT_RESULT` 是该段完整回答：已作为增量显示过的部分直接转正，不再追加一遍；没有增量
  （非流式模型 / 同步执行路径）或终态与增量不一致时完整显示终态；多段终态（Plan-Execute 子任务结果）逐段保留；
- `REASONING_*` → 思考区；`SUMMARY` / `HINT` → 思考区；`TOOL_RESULT*` / `TOOL_CALL_ARGS/END` / `ALL` 忽略；
  `default` 不落正文（未知/自定义事件载荷不再混进回答，调试面板仍可见）；
- 流中断时已输出的正文保留在答案区。
去重规则与后端编码器一致：比较时忽略文本块间换行（终态文本由多个文本块以换行拼接，增量逐块直出）。

## 7. 测试

- agent-core：`AgentEventTranslatorTest`（18：正文块/思考块/工具调用/工具结果累积/子 Agent/控制事件）、
  `AgUiEventEncoderTest`（17，含终态去重、工具调用闭合消息、叙述与回答分离、StreamChunk 映射的工具生命周期与兜底 ID）、
  `DefaultAgentExecutionEngineUnitTest`（投影与"流式正文不重复"）与 `PlanExecuteAgentTest` 改走细粒度事件。
- business-agent：`AgUiServiceImplTest`（7，含真实分片序列 → 类型化工具生命周期且最终回答只输出一次）、
  `OpenAiCompatServiceImplStreamTest`（3，正文增量与工具生命周期不下发）；`ControllerPermissionTest` 把 `AgUiController`
  纳入"开放协议端点必须且仅声明 agent:execute"。
- 前端：`AgentChat.stream.test.ts`（7：增量进答案区且终态不重复、过程叙述归思考区、无增量时终态完整、多段终态、
  终态改写以终态为准、工具载荷不落正文、流中断保留正文）、`stream-events.test.ts`（载荷解析与去重规则）。
- 真实模型验收（`deepseek-v4.1-flash-1214`，OpenAI 兼容）：主聊天流、Plan-Execute 流、AG-UI、OpenAI 兼容（Agent 凭据）、
  公开分享两轮对话全部符合上述契约，记录见 CHANGELOG。
