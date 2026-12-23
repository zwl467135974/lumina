import request from '../request'
import type { R, PageResult } from '@/types/api'

/** 策略效果（D6）：脱敏输入 / 脱敏输出 / 扣留输出 / 中断输出 */
export type PolicyEffect = 'REDACT_INPUT' | 'REDACT_OUTPUT' | 'SUPPRESS_OUTPUT' | 'INTERRUPT_OUTPUT'

/** 匹配方式：关键字（不区分大小写）/ Java 正则 / 内置 PII 实体（PHONE / ID_CARD / BANK_CARD / EMAIL / SECRET） */
export type PolicyPatternType = 'KEYWORD' | 'REGEX' | 'PII'

export interface PolicyRuleVO {
  id: number
  name: string
  description?: string | null
  effect: PolicyEffect
  patternType: PolicyPatternType
  pattern: string
  replacement?: string | null
  agentId?: number | null
  sourceText?: string | null
  enabled: boolean
  sortOrder?: number | null
  createTime?: string | null
  updateTime?: string | null
}

export interface PolicyRuleDTO {
  name: string
  description?: string | null
  effect: PolicyEffect
  patternType: PolicyPatternType
  pattern: string
  replacement?: string | null
  agentId?: number | null
  sourceText?: string | null
  enabled?: boolean
  sortOrder?: number | null
}

export interface PolicyCompileDraft {
  name: string
  description?: string | null
  effect: PolicyEffect
  patternType: PolicyPatternType
  pattern: string
  replacement?: string | null
}

export interface PolicyCompileVO {
  drafts: PolicyCompileDraft[]
  warnings: string[]
}

export interface PolicyWithheldVO {
  reviewId: string
  agentId?: number | null
  conversationUuid?: string | null
  userId?: number | null
  traceUuid?: string | null
  ruleId?: number | null
  ruleName?: string | null
  reason?: string | null
  status: 'PENDING' | 'APPROVED' | 'REJECTED'
  reviewerId?: number | null
  reviewComment?: string | null
  decidedAt?: string | null
  createTime?: string | null
  contentPreview?: string | null
  content?: string | null
}

export function listPolicyRules(params: { effect?: string; enabled?: boolean; keyword?: string; pageNum?: number; pageSize?: number }) {
  return request.get<R<PageResult<PolicyRuleVO>>>('/api/v1/policy/rules', { params })
}

export function createPolicyRule(data: PolicyRuleDTO) {
  return request.post<R<PolicyRuleVO>>('/api/v1/policy/rules', data)
}

export function updatePolicyRule(id: number, data: PolicyRuleDTO) {
  return request.put<R<PolicyRuleVO>>(`/api/v1/policy/rules/${id}`, data)
}

export function deletePolicyRule(id: number) {
  return request.delete<R<void>>(`/api/v1/policy/rules/${id}`)
}

/** 自然语言编译成规则草稿（不保存） */
export function compilePolicyRules(text: string) {
  return request.post<R<PolicyCompileVO>>('/api/v1/policy/rules/compile', { text })
}

export function listPolicyWithheld(params: { status?: string; pageNum?: number; pageSize?: number }) {
  return request.get<R<PageResult<PolicyWithheldVO>>>('/api/v1/policy/withheld', { params })
}

export function getPolicyWithheld(reviewId: string) {
  return request.get<R<PolicyWithheldVO>>(`/api/v1/policy/withheld/${reviewId}`)
}

export function decidePolicyWithheld(reviewId: string, data: { approved: boolean; comment?: string }) {
  return request.post<R<PolicyWithheldVO>>(`/api/v1/policy/withheld/${reviewId}/decide`, data)
}
