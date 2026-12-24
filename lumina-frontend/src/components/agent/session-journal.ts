/**
 * 事件轨迹面板的纯函数：事件的"对象"摘要、载荷格式化、标签颜色
 *
 * 不依赖 axios 与 i18n 实例（翻译以参数传入）：组件测试整体 mock 网络模块时，这里仍然用真实实现。
 */
import type { SessionContextGapVO, SessionContextMessageVO, SessionEventPayload, SessionEventVO, SessionRunVO } from '@/types/agent-trace'

export type Translate = (key: string, named?: Record<string, unknown>) => string
export type TagColor = 'primary' | 'success' | 'warning' | 'danger' | 'info'

/** 载荷展示上限（字符）：单个事件最大 512KB，整段进 DOM 会卡 */
export const PAYLOAD_DISPLAY_MAX = 20_000
/** 超过这个长度或行数的消息文本默认折叠 */
const LONG_TEXT_CHARS = 400
const LONG_TEXT_LINES = 6

/** 事件类型全集（与后端 SessionEventType 一致）：不在这张表里的类型原样显示类型码 */
export const EVENT_TYPES = [
  'RUN_STARTED', 'RUN_RESUMED', 'MODEL_INPUT', 'MODEL_CALL_FINISHED',
  'TOOL_CALL_STARTED', 'TOOL_CALL_FINISHED', 'TOOL_CALL_FAILED',
  'CHECKPOINT', 'POLICY_ACTION', 'RUN_FINISHED'
] as const
export const RUN_STATUSES = ['RUNNING', 'SUCCESS', 'FAILED', 'INTERRUPTED'] as const
export const TOOL_RESULT_STATES = ['SUCCESS', 'ERROR', 'INTERRUPTED', 'DENIED', 'RUNNING'] as const
export const MESSAGE_ROLES = ['SYSTEM', 'USER', 'ASSISTANT', 'TOOL'] as const
/**
 * 缺口类型（与后端 SessionProjection 一致）：
 * unknown = 意图已落盘、没有结果事件；not_started = 意图没落盘，调用未执行；
 * in_flight = 执行还在进行中，调用已经开始了、结果还没有返回
 */
export const GAP_OUTCOMES = ['unknown', 'not_started', 'in_flight'] as const

/** 缺口里有没有需要警示的（结果未知 / 未执行）；全是"正在执行"的按信息提示 */
export function hasUnknownOutcome(gaps: SessionContextGapVO[]): boolean {
  return gaps.some((gap) => gap.outcome !== 'in_flight')
}

function str(value: unknown): string {
  return typeof value === 'string' ? value : ''
}

function num(value: unknown): number | null {
  return typeof value === 'number' && Number.isFinite(value) ? value : null
}

/** 载荷是 JSON 对象时返回它；字符串（存坏了）或空返回 null */
export function payloadObject(payload: SessionEventPayload): Record<string, unknown> | null {
  return payload !== null && typeof payload === 'object' ? payload : null
}

/** 事件"对象"列：一句话说明这条事件作用在什么上 */
export function describeEvent(event: SessionEventVO, t: Translate): string {
  const payload = payloadObject(event.payload) ?? {}
  switch (event.eventType) {
    case 'RUN_STARTED':
    case 'RUN_RESUMED':
      return str(payload.inputText) || event.runId
    case 'MODEL_INPUT': {
      const count = num(payload.count) ?? 0
      const keep = num(payload.keep) ?? 0
      return keep > 0 ? t('journal.messages', { count, keep }) : t('journal.messagesFull', { count })
    }
    case 'MODEL_CALL_FINISHED': {
      const usage = (payload.usage ?? {}) as Record<string, unknown>
      return [
        str(payload.finishReason),
        t('journal.tokens', { input: num(usage.input) ?? 0, output: num(usage.output) ?? 0 }),
        `${num(payload.durationMs) ?? 0}ms`
      ].filter(Boolean).join(' · ')
    }
    case 'TOOL_CALL_STARTED':
      return str(payload.toolName) || event.toolCallId || ''
    case 'TOOL_CALL_FINISHED':
    case 'TOOL_CALL_FAILED':
      return [str(payload.toolName), `${num(payload.durationMs) ?? 0}ms`].filter(Boolean).join(' · ')
    case 'CHECKPOINT':
      return t('journal.afterSeq', { seq: num(payload.afterSeq) ?? 0 })
    case 'RUN_FINISHED':
      return t('journal.calls', { model: num(payload.modelCalls) ?? 0, tool: num(payload.toolCalls) ?? 0 })
    default:
      return str(payload.toolName) || event.toolCallId || ''
  }
}

/** 载荷格式化成可读 JSON；超过上限只给前一段，调用方据 truncated 提示 */
export function formatPayload(
  payload: SessionEventPayload,
  max = PAYLOAD_DISPLAY_MAX
): { text: string; truncated: boolean; total: number } {
  const text = typeof payload === 'string' ? payload : JSON.stringify(payload ?? {}, null, 2)
  const total = text.length
  return total > max ? { text: text.slice(0, max), truncated: true, total } : { text, truncated: false, total }
}

export function eventTagColor(type: string): TagColor {
  switch (type) {
    case 'MODEL_INPUT':
    case 'MODEL_CALL_FINISHED':
      return 'primary'
    case 'TOOL_CALL_STARTED':
    case 'TOOL_CALL_FINISHED':
    case 'POLICY_ACTION':
      return 'warning'
    case 'TOOL_CALL_FAILED':
      return 'danger'
    case 'RUN_FINISHED':
      return 'success'
    default:
      return 'info'
  }
}

/** Run 的终态颜色：停留在 RUNNING 的多半是进程崩溃，按警示色；INTERRUPTED（流被取消）是结果未知，同样是警示色 */
export function runStatusColor(status: string): TagColor {
  if (status === 'SUCCESS') return 'success'
  if (status === 'RUNNING' || status === 'INTERRUPTED') return 'warning'
  return 'danger'
}

export function roleColor(role: string | null): TagColor {
  switch (role) {
    case 'USER':
      return 'primary'
    case 'ASSISTANT':
      return 'success'
    case 'TOOL':
      return 'warning'
    default:
      return 'info'
  }
}

export function resultStateColor(state: string | null | undefined): TagColor {
  switch (state) {
    case 'SUCCESS':
      return 'success'
    case 'ERROR':
      return 'danger'
    case 'INTERRUPTED':
    case 'DENIED':
      return 'warning'
    case 'RUNNING':
      return 'primary'
    default:
      return 'info'
  }
}

/** 消息行的展示文本：正文文本，工具消息取结果文本 */
export function messageText(message: SessionContextMessageVO): string {
  if (message.text) return message.text
  return message.toolResult?.text ?? ''
}

export function isLongText(text: string): boolean {
  return text.length > LONG_TEXT_CHARS || text.split('\n').length > LONG_TEXT_LINES
}

/** 默认选中的 Run：最后一个（最近的一次执行） */
export function defaultRunId(runs: SessionRunVO[]): string | null {
  return runs.length > 0 ? runs[runs.length - 1].runId : null
}
