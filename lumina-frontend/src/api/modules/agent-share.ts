/**
 * Agent 公开分享管理 API（需登录 + agent:update 权限）
 */
import request from '../request'
import type { R } from '@/types/api'

export interface AgentShareVO {
  id: number
  agentId: number
  shareToken: string
  name: string
  welcomeMessage?: string
  enabled: boolean
  expiresAt?: string | null
  expired?: boolean
  sharePath: string
  embedPath: string
  createTime?: string
  updateTime?: string
}

export interface CreateAgentShareDTO {
  name?: string
  welcomeMessage?: string
  enabled?: boolean
  expiresAt?: string | null
}

export interface UpdateAgentShareDTO {
  name?: string
  welcomeMessage?: string
  enabled?: boolean
  expiresAt?: string | null
  clearExpiresAt?: boolean
}

export function listAgentShares(agentId: number) {
  return request.get<R<AgentShareVO[]>>(`/api/v1/agents/${agentId}/shares`)
}

export function createAgentShare(agentId: number, data: CreateAgentShareDTO) {
  return request.post<R<AgentShareVO>>(`/api/v1/agents/${agentId}/shares`, data)
}

export function updateAgentShare(agentId: number, shareId: number, data: UpdateAgentShareDTO) {
  return request.put<R<AgentShareVO>>(`/api/v1/agents/${agentId}/shares/${shareId}`, data)
}

export function deleteAgentShare(agentId: number, shareId: number) {
  return request.delete<R<void>>(`/api/v1/agents/${agentId}/shares/${shareId}`)
}

export function rotateAgentShareToken(agentId: number, shareId: number) {
  return request.post<R<AgentShareVO>>(`/api/v1/agents/${agentId}/shares/${shareId}/rotate`)
}
