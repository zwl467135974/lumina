/**
 * Agent 推理链追踪类型定义
 */

/** Trace 列表项 */
export interface AgentTraceVO {
  traceId: number
  traceUuid: string
  taskUuid: string | null
  conversationUuid: string | null
  agentId: number | null
  agentName: string | null
  agentType: string | null
  inputText: string | null
  outputText: string | null
  status: string
  promptTokens: number
  completionTokens: number
  totalTokens: number
  durationMs: number | null
  startedAt: string | null
  finishedAt: string | null
  steps: TraceStep[] | null
  createTime: string | null
}

/** 推理链步骤 */
export interface TraceStep {
  seq: number
  type: string
  name: string | null
  input: string | null
  output: string | null
  promptTokens: number | null
  completionTokens: number | null
  durationMs: number
}

/** 查询参数 */
export interface AgentTraceQuery {
  agentId?: number
  status?: string
  pageNum: number
  pageSize: number
}

/** 步骤类型标签映射 */
export const STEP_TYPE_TAG: Record<string, { label: string; color: string }> = {
  REASONING: { label: '推理', color: 'primary' },
  TOOL_CALL: { label: '工具', color: 'warning' },
  RETRIEVAL: { label: '检索', color: 'success' },
  MEMORY_INJECTION: { label: '记忆', color: 'info' },
  SUMMARIZE: { label: '汇总', color: 'info' }
}

/** 状态标签映射 */
export const TRACE_STATUS_TAG: Record<string, { label: string; color: string }> = {
  SUCCESS: { label: '成功', color: 'success' },
  RUNNING: { label: '执行中', color: 'warning' },
  FAILED: { label: '失败', color: 'danger' }
}

// ==================== 会话事件日志（C2） ====================

/** 一次原生执行（= 一次 Trace）；断点续跑在同一个 Turn 下开新的 Run */
export interface SessionRunVO {
  runId: string
  turnId: string
  runNo: number
  /** INITIAL = 首次执行；RESUME = 断点续跑 */
  kind: string
  /** RUNNING / SUCCESS / FAILED…；进程崩溃的 Run 停留在 RUNNING */
  status: string
  /** 轨迹不完整（有事件没能写进去） */
  incomplete: boolean
  agentName: string | null
  agentType: string | null
  userId: number | null
  createTime: string | null
  finishTime: string | null
  /** 取自 RUN_FINISHED */
  modelCalls: number | null
  toolCalls: number | null
  /** 还没有 RUN_FINISHED 的 Run（执行中 / 中途被杀）：后端给 null */
  unfinishedToolCalls: { toolCallId?: string; toolName?: string }[] | null
}

/** 事件载荷：正常是 JSON 对象；存坏了的原样给成字符串 */
export type SessionEventPayload = Record<string, unknown> | string | null

/** append-only 日志的一行 */
export interface SessionEventVO {
  seq: number
  runId: string
  runNo: number
  eventType: string
  messageId: string | null
  toolCallId: string | null
  /** 内容是否进入过模型可见上下文 */
  modelVisible: boolean
  createTime: string | null
  payload: SessionEventPayload
}

/** 从事件日志还原出的一条模型可见消息（长文本已截断） */
export interface SessionContextMessageVO {
  role: string | null
  name: string | null
  text: string | null
  toolCalls: { id?: string; name?: string }[]
  toolResult: { id?: string; name?: string; state?: string | null; text?: string } | null
  /** 这条是补出来的（不是真实发生的）：unknown = 结果未知；not_started = 调用未执行 */
  synthetic: string | null
}

/** 结果未知的工具调用 */
export interface SessionContextGapVO {
  toolCallId: string
  toolName: string
  /** unknown = 意图已落盘、没有任何结果事件；not_started = 意图没有落盘，调用未执行 */
  outcome: string
  detail: string
}

export interface SessionContextVO {
  turnId: string
  complete: boolean
  incompleteReason: string | null
  droppedBlocks: number | null
  messageCount: number | null
  messages: SessionContextMessageVO[]
  gaps: SessionContextGapVO[]
}
