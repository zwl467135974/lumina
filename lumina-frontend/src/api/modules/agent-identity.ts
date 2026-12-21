/**
 * Agent 身份与注册表 API（D5）
 */
import request from '../request'
import type { R } from '@/types/api'

export type AgentLifecycleStatus = 'DRAFT' | 'ACTIVE' | 'SUSPENDED' | 'RETIRED'

export interface AgentIdentityVO {
  agentId: number
  agentName: string
  agentType?: string
  status?: number
  ownerUserId?: number | null
  ownerUsername?: string | null
  purpose?: string | null
  permissionScope?: string | null
  lifecycleStatus: AgentLifecycleStatus
  lifecycleReason?: string | null
  registeredAt?: string | null
  activeCredentials?: number
}

export interface AgentIdentityDTO {
  ownerUserId?: number | null
  purpose?: string
  permissionScope?: string
  lifecycleStatus?: AgentLifecycleStatus
  lifecycleReason?: string
}

export interface AgentCredentialVO {
  credentialId: string
  agentId: number
  name: string
  token?: string
  tokenPrefix?: string
  scopes?: string
  expiresAt?: string
  revoked?: boolean
  expired?: boolean
  revokedAt?: string
  lastUsedAt?: string
  createTime?: string
}

export interface CreateAgentCredentialDTO {
  name?: string
  ttlSeconds?: number
  scopes?: string
}

export function getAgentIdentity(agentId: number) {
  return request.get<R<AgentIdentityVO>>(`/api/v1/agents/${agentId}/identity`)
}

export function updateAgentIdentity(agentId: number, data: AgentIdentityDTO) {
  return request.put<R<AgentIdentityVO>>(`/api/v1/agents/${agentId}/identity`, data)
}

export function listAgentCredentials(agentId: number) {
  return request.get<R<AgentCredentialVO[]>>(`/api/v1/agents/${agentId}/credentials`)
}

export function issueAgentCredential(agentId: number, data: CreateAgentCredentialDTO) {
  return request.post<R<AgentCredentialVO>>(`/api/v1/agents/${agentId}/credentials`, data)
}

export function revokeAgentCredential(agentId: number, credentialId: string) {
  return request.post<R<void>>(`/api/v1/agents/${agentId}/credentials/${encodeURIComponent(credentialId)}/revoke`)
}
