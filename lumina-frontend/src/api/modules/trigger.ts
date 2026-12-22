/**
 * Agent 触发器 API（CRON 定时 / WEBHOOK 入站回调）
 */
import request from '../request'
import type { R, PageResult } from '@/types/api'

/** 错过策略（仅 CRON 有意义） */
export type MisfirePolicy = 'FIRE_ONCE' | 'SKIP'

/** 触发方式 */
export type TriggerType = 'CRON' | 'WEBHOOK'

/** 触发器 VO */
export interface AgentTriggerVO {
  id: number
  name: string
  agentId: number
  workflowId?: number
  triggerType: TriggerType
  /** CRON 必填（Spring 6 字段：秒 分 时 日 月 周）；WEBHOOK 为空 */
  cronExpr?: string
  inputText: string
  misfirePolicy: MisfirePolicy
  enabled: number
  nextFireAt?: string
  lastFireAt?: string
  lastStatus?: string
  lastError?: string
  failCount: number
  createTime?: string
  nextFireAtDescription?: string
  /** 仅 WEBHOOK：回调路径（相对应用根，拼上站点 origin 即完整地址） */
  webhookPath?: string
  webhookToken?: string
  payloadTemplate?: string
  /** Webhook 签名密钥明文——只在创建 / 轮换密钥的响应里出现一次，列表与详情不返回 */
  webhookSecret?: string
}

/** 创建触发器 DTO */
export interface CreateAgentTriggerDTO {
  name: string
  agentId: number
  workflowId?: number
  /** 不传按 CRON 处理 */
  triggerType?: TriggerType
  /** CRON 必填；WEBHOOK 不能带 */
  cronExpr?: string
  inputText: string
  misfirePolicy?: MisfirePolicy
  /** WEBHOOK 可选：报文 → 任务输入的模板，占位符 {{payload}} / {{payload.a.b}} / {{header.X-Event}} / {{timestamp}} */
  payloadTemplate?: string
  /** WEBHOOK 可选：自定义签名密钥（16–128 字符），留空由服务端生成 */
  webhookSecret?: string
}

const BASE_URL = '/api/v1/agents/triggers'

/** 创建触发器 */
export function createTrigger(data: CreateAgentTriggerDTO) {
  return request.post<R<AgentTriggerVO>>(BASE_URL, data)
}

/** 分页查询触发器列表 */
export function listTriggers(params: { pageNum?: number; pageSize?: number }) {
  return request.get<R<PageResult<AgentTriggerVO>>>(BASE_URL, { params })
}

/** 查询触发器详情 */
export function getTrigger(id: number) {
  return request.get<R<AgentTriggerVO>>(`${BASE_URL}/${id}`)
}

/** 删除触发器 */
export function deleteTrigger(id: number) {
  return request.delete<R<void>>(`${BASE_URL}/${id}`)
}

/** 暂停触发器 */
export function pauseTrigger(id: number) {
  return request.put<R<void>>(`${BASE_URL}/${id}/pause`)
}

/** 恢复触发器 */
export function resumeTrigger(id: number) {
  return request.put<R<void>>(`${BASE_URL}/${id}/resume`)
}

/** 手动立即触发一次 */
export function triggerNow(id: number) {
  return request.post<R<{ submitted: boolean }>>(`${BASE_URL}/${id}/trigger-now`)
}

/** 轮换 Webhook 签名密钥：新密钥明文只在本次响应里出现，旧密钥立即失效 */
export function rotateWebhookSecret(id: number) {
  return request.post<R<AgentTriggerVO>>(`${BASE_URL}/${id}/webhook-secret/rotate`)
}

/** 轮换 Webhook 回调地址：旧地址立即 404 */
export function rotateWebhookToken(id: number) {
  return request.post<R<AgentTriggerVO>>(`${BASE_URL}/${id}/webhook-token/rotate`)
}
