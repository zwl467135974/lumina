/**
 * 成本管理 API
 *
 * 口径只有成本账本这一个：每一次模型调用 / 工具调用在发生时按当时的价格计价并留下单价快照，
 * 汇总、趋势、归因、单次执行的明细都读它。
 */
import request from '../request'
import type { R } from '@/types/api'

/** 租户消费汇总（不传天数 = 全部） */
export interface CostSummary {
  /** 起止日期（今天在内）；不传天数时为 null（全部） */
  fromDate: string | null
  toDate: string | null
  currency: string
  /** 有账本明细的执行数 */
  traceCount: number
  modelCalls: number
  toolCalls: number
  totalPromptTokens: number
  /** 其中缓存命中的输入 token */
  cachedTokens: number
  totalCompletionTokens: number
  totalTokens: number
  totalCost: number
  /** 用内置价计价的调用数：这些模型没有配置定价，费用只是粗估 */
  fallbackPricedCalls: number
  /** 用 default 兜底价计价的调用数：这些模型没有按"协议 + 模型"配定价 */
  defaultPricedCalls: number
  topAgents: Array<{
    agentId: number | null
    agentName: string | null
    tokens: number
    cost: number
  }>
}

/** 每日消费趋势的一个点（没有消耗的日子也是 0） */
export interface CostTrendPoint {
  date: string
  modelCalls: number
  promptTokens: number
  completionTokens: number
  totalTokens: number
  cost: number
}

export type CostDimension = 'agent' | 'conversation' | 'subAgent' | 'model' | 'tool'

/** 成本归因的一个分组（各维度共用） */
export interface CostBucket {
  /** Agent ID / 会话 UUID / 子 Agent 名 / 工具名 / 执行者类型 / "协议/模型"；没有归属会话的执行是空串 */
  key: string
  name: string | null
  /** 补充说明：子 Agent 所属的 Agent、模型所属的协议 */
  detail: string | null
  calls: number
  inputTokens: number
  cachedTokens: number
  outputTokens: number
  /** 费用（元）；工具维度为 null（没有直接费用） */
  cost: number | null
  /** 占模型调用费用的比例（0-100）；工具维度为 null */
  percent: number | null
  failures: number
  /** 累计耗时（毫秒） */
  durationMs: number
  /** 入参 / 结果累计字符数（仅工具维度） */
  inputChars: number | null
  resultChars: number | null
  /** 结果占用上下文的估算 token（仅工具维度；估算值，不进成本） */
  estTokens: number | null
  lastActiveAt: string | null
}

export interface CostAttribution {
  fromDate: string
  toDate: string
  currency: string
  totalCost: number
  modelCalls: number
  toolCalls: number
  /** 涉及的执行数 */
  traces: number
  inputTokens: number
  cachedTokens: number
  outputTokens: number
  totalTokens: number
  fallbackPricedCalls: number
  defaultPricedCalls: number
  /** 账本从哪天开始有逐笔明细；没有数据时为 null */
  ledgerSince: string | null
  byActorType: CostBucket[] | null
  byAgent: CostBucket[] | null
  byConversation: CostBucket[] | null
  bySubAgent: CostBucket[] | null
  byModel: CostBucket[] | null
  byTool: CostBucket[] | null
}

export type CostPricingSource = 'MATCHED' | 'DEFAULT' | 'FALLBACK' | 'NOT_APPLICABLE'

/** 成本账本的一条明细（一次模型调用或一次工具调用） */
export interface CostSpan {
  traceUuid: string
  /** 执行内的步骤序号（与推理链步骤的 seq 对应） */
  seq: number
  spanType: 'MODEL' | 'TOOL'
  /** MAIN / SUB_AGENT / INTERNAL_LLM / TASK_BACKFILL */
  callerType: string
  callerName: string | null
  toolName: string | null
  agentId: number | null
  agentName: string | null
  provider: string | null
  modelName: string | null
  inputTokens: number
  cachedTokens: number
  outputTokens: number
  inputChars: number | null
  resultChars: number | null
  estTokens: number | null
  success: boolean
  durationMs: number
  inputPrice: number | null
  cachedPrice: number | null
  outputPrice: number | null
  /** 本次费用（元）；工具调用为 0 */
  cost: number
  pricingSource: CostPricingSource
  createTime: string
}

export function getCostSummary(days?: number) {
  return request.get<R<CostSummary>>('/api/v1/cost/summary', { params: days ? { days } : {} })
}

export function getCostTrend(days = 30) {
  return request.get<R<CostTrendPoint[]>>('/api/v1/cost/trend', { params: { days } })
}

/** 成本归因：每个 Agent、每次会话、每个工具与子 Agent 各花了多少 */
export function getCostAttribution(days = 30, limit = 10) {
  return request.get<R<CostAttribution>>('/api/v1/cost/attribution', { params: { days, limit } })
}

/** 某次执行的账本明细（推理链页的步骤成本；有 cost:view 或 agent:trace 权限即可） */
export function getCostSpans(traceUuid: string) {
  return request.get<R<CostSpan[]>>('/api/v1/cost/spans', { params: { traceUuid } })
}
