/**
 * 流式事件类型常量
 *
 * 与后端 StreamEventType 保持一致，避免硬编码字符串。
 */

/** 思考增量（模型的 thinking/reasoning 内容，不是正文） */
export const REASONING_CHUNK = 'REASONING_CHUNK'
export const REASONING = 'REASONING'
export const POST_REASONING = 'POST_REASONING'

/**
 * 正文增量（模型输出的可见文本）
 *
 * 一段回复的正文先以 TEXT_CHUNK 逐段下发，结束时再由 FINAL 下发完整终态文本（与落库一致）；
 * 终态与其前的增量重复，展示方用 isStreamedTerminal 去重。工具调用之前的正文是过程叙述，不算最终回答。
 */
export const TEXT_CHUNK = 'TEXT_CHUNK'

/** 行动片段（工具调用过程） */
export const ACTING_CHUNK = 'ACTING_CHUNK'
export const ACTING = 'ACTING'
export const POST_ACTING = 'POST_ACTING'

/** 最终结果（一段回复的完整终态文本；last=true 表示该段结束） */
export const FINAL = 'FINAL'
export const AGENT_RESULT = 'AGENT_RESULT'

/** 工具调用开始（content 为 JSON，见 ToolEventPayload） */
export const TOOL_CALL_START = 'TOOL_CALL_START'
/** 工具调用参数增量 */
export const TOOL_CALL_ARGS = 'TOOL_CALL_ARGS'
/** 工具调用参数结束 */
export const TOOL_CALL_END = 'TOOL_CALL_END'
/** 工具执行结果（过程事件，不进正文） */
export const TOOL_RESULT = 'TOOL_RESULT'
/** 工具执行结果增量（流式工具的中间输出） */
export const TOOL_RESULT_CHUNK = 'TOOL_RESULT_CHUNK'

/** RAG 检索来源 */
export const RAG_SOURCES = 'RAG_SOURCES'

/** 工具调用等待人工确认（content 为 JSON，见 ToolApprovalRequiredEvent） */
export const TOOL_APPROVAL_REQUIRED = 'TOOL_APPROVAL_REQUIRED'

/** 工具调用审批结果（content 为 JSON，见 ToolApprovalResultEvent） */
export const TOOL_APPROVAL_RESULT = 'TOOL_APPROVAL_RESULT'

/** 错误 */
export const ERROR = 'ERROR'

/** 判断是否为推理类事件 */
export function isReasoningType(type: string): boolean {
  return type === REASONING_CHUNK || type === REASONING || type === POST_REASONING
}

/** 判断是否为行动类事件 */
export function isActingType(type: string): boolean {
  return type === ACTING_CHUNK || type === ACTING || type === POST_ACTING
}

/** 判断是否为最终结果类事件 */
export function isFinalResultType(type: string): boolean {
  return type === FINAL || type === AGENT_RESULT
}

/** 判断是否为工具审批事件（需要确认 / 审批结果） */
export function isToolApprovalType(type: string): boolean {
  return type === TOOL_APPROVAL_REQUIRED || type === TOOL_APPROVAL_RESULT
}

export function isTextDeltaType(type: string): boolean {
  return type === TEXT_CHUNK
}

export function isToolCallType(type: string): boolean {
  return type === TOOL_CALL_START || type === TOOL_CALL_ARGS || type === TOOL_CALL_END || type === TOOL_RESULT
}

/** 工具调用生命周期事件的 content（TOOL_CALL_START/ARGS/END、TOOL_RESULT、TOOL_RESULT_CHUNK） */
export interface ToolEventPayload {
  toolCallId?: string
  toolCallName?: string
  /** 参数增量（ARGS）或结果增量（RESULT_CHUNK） */
  delta?: string
  /** 结果全文（RESULT） */
  content?: string
}

/** 解析工具事件载荷；不是 JSON 对象时返回 null */
export function parseToolEventPayload(chunk: { content?: string | null }): ToolEventPayload | null {
  const raw = chunk.content || ''
  if (!raw.trim().startsWith('{')) return null
  try {
    const payload = JSON.parse(raw)
    return payload && typeof payload === 'object' ? (payload as ToolEventPayload) : null
  } catch {
    return null
  }
}

/**
 * 旧协议的终态去重：终态（FINAL 全文）是对已流式增量的重放吗？
 *
 * 终态文本由多个文本块以换行拼接，而增量逐块直出，所以比较时忽略换行。
 * 没有增量时返回 false（终态需要完整显示）；终态为空时视为已包含在增量里。
 */
export function isStreamedTerminal(streamed: string, terminal: string): boolean {
  const s = streamed.replace(/[\r\n]/g, '')
  const t = terminal.replace(/[\r\n]/g, '')
  return s.length > 0 && (t.length === 0 || s.endsWith(t))
}

/** TOOL_APPROVAL_REQUIRED 事件的 content（后端已掩码并截断参数） */
export interface ToolApprovalRequiredEvent {
  approvalId: string
  toolName: string
  category?: string | null
  paramsPreview?: string | null
  reason?: string | null
  /** 确认时限（秒），超时按拒绝处理 */
  timeoutSeconds: number
  /** 截止时间戳（毫秒） */
  expiresAt: number
  requestedBy?: number | null
  /** 当前用户能否决定（发起人或持有审批权限）；为假时只显示"等待审批人处理" */
  canDecide: boolean
}

/** TOOL_APPROVAL_RESULT 事件的 outcome */
export type ToolApprovalOutcome = 'APPROVED' | 'REJECTED' | 'TIMEOUT' | 'UNAVAILABLE'

/** TOOL_APPROVAL_RESULT 事件的 content */
export interface ToolApprovalResultEvent {
  approvalId: string
  toolName: string
  outcome: ToolApprovalOutcome
  /** 决定人；超时与通道不可用时为空 */
  decidedBy?: number | null
  waitedMs: number
}

export type ToolApprovalEvent =
  | { kind: 'required'; payload: ToolApprovalRequiredEvent }
  | { kind: 'result'; payload: ToolApprovalResultEvent }

/**
 * 从流片段里解析工具审批事件；不是审批事件或载荷非法时返回 null
 *
 * 解析失败一律当作"没有这个事件"：卡片不出现，载荷也不会落进正文。
 */
export function parseToolApprovalEvent(chunk: { type: string; content?: string | null }): ToolApprovalEvent | null {
  if (!isToolApprovalType(chunk.type)) {
    return null
  }
  try {
    const payload = JSON.parse(chunk.content || '{}')
    if (!payload || typeof payload.approvalId !== 'string' || !payload.approvalId) {
      return null
    }
    return chunk.type === TOOL_APPROVAL_REQUIRED
      ? { kind: 'required', payload: payload as ToolApprovalRequiredEvent }
      : { kind: 'result', payload: payload as ToolApprovalResultEvent }
  } catch {
    return null
  }
}

/**
 * 生成一次发送动作的幂等键
 *
 * <p>每次发送（以及每次显式重试）都生成新键；服务端按 {@code Idempotency-Key} 保证同一个键
 * 在窗口内只执行一次。非安全上下文（没有 crypto.randomUUID）时退回随机串。
 */
export function createRequestId(): string {
  if (typeof crypto !== 'undefined' && typeof crypto.randomUUID === 'function') {
    return crypto.randomUUID()
  }
  return `req-${Date.now().toString(36)}-${Math.random().toString(36).slice(2, 10)}-${Math.random().toString(36).slice(2, 10)}`
}
