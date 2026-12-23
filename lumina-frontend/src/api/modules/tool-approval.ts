import request from '../request'
import type { R, PageResult } from '@/types/api'

/** 工具审批记录（台账） */
export interface ToolApprovalVO {
  approvalId: string
  agentId?: number
  traceUuid?: string
  conversationUuid?: string
  requesterUserId?: number
  toolName: string
  category?: string
  reason?: string
  /** 已脱敏、已截断的参数预览 */
  paramsPreview?: string
  /** PENDING / APPROVED / REJECTED / EXPIRED */
  status: string
  expiresAt?: string
  decidedBy?: number
  decidedAt?: string
  createTime?: string
}

export function getToolApproval(approvalId: string) {
  return request.get<R<ToolApprovalVO>>(`/api/v1/agents/tools/approvals/${encodeURIComponent(approvalId)}`)
}

export function listToolApprovals(params: {
  status?: string
  toolName?: string
  agentId?: number
  traceUuid?: string
  startTime?: string
  endTime?: string
  pageNum?: number
  pageSize?: number
}) {
  return request.get<R<PageResult<ToolApprovalVO>>>('/api/v1/agents/tools/approvals', { params })
}
