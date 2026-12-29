import request from '../request'
import type { AxiosResponse } from 'axios'
import type { R, PageResult } from '@/types/api'
import { filenameFromDisposition } from '@/utils/download'

export interface AuditLogVO {
  auditId: number
  tenantId?: number
  userId?: number
  agentId?: number
  username?: string
  module: string
  action: string
  targetType?: string
  targetId?: string
  description?: string
  requestMethod?: string
  requestUrl?: string
  requestIp?: string
  status: number
  errorMsg?: string
  durationMs?: number
  /** 关联的执行 Trace UUID（运行时 AI 事件才有） */
  traceUuid?: string
  /** 关联的会话 UUID */
  conversationUuid?: string
  createTime?: string
}

/** 审计模块目录项 */
export interface AuditModuleVO {
  module: string
  /** 是否 AI 特有事件（执行 / 触发 / 模型路由 / 检索 / 审批 / 协议端点等） */
  aiEvent: boolean
}

/** 列表与导出共用的查询条件；时间为左闭右开 [startTime, endTime) */
export interface AuditLogQuery {
  module?: string
  action?: string
  /** 操作人用户名（精确匹配） */
  username?: string
  userId?: number
  agentId?: number
  /** 1 成功 / 0 失败 */
  status?: number
  startTime?: string
  endTime?: string
  traceUuid?: string
  conversationUuid?: string
  /** 只看 AI 特有事件 */
  aiEvent?: boolean
}

export function listAuditLogs(params: AuditLogQuery & { pageNum?: number; pageSize?: number }) {
  return request.get<R<PageResult<AuditLogVO>>>('/api/v1/audit-logs', { params })
}

export function listAuditModules() {
  return request.get<R<AuditModuleVO[]>>('/api/v1/audit-logs/modules')
}

/** 导出的附带信息（来自响应头） */
export interface AuditExportInfo {
  /** 符合条件的总行数 */
  total: number
  /** 行数超过上限时只导出了最近的 N 行 */
  truncated: boolean
  /** 行数上限 */
  maxRows: number
}

/**
 * 导出审计日志 CSV。拦截器对 blob 响应直通，调用方拿 res.data（Blob）下载；
 * 截断信息在响应头里（同源访问可读）
 */
export async function exportAuditLogs(params: AuditLogQuery): Promise<{ blob: Blob; filename: string; info: AuditExportInfo }> {
  const res = await request.get<AxiosResponse<Blob>>('/api/v1/audit-logs/export', { params, responseType: 'blob' })
  const headers = res.headers || {}
  return {
    blob: res.data,
    filename: filenameFromDisposition(headers['content-disposition'], 'audit_logs.csv'),
    info: {
      total: Number(headers['x-export-total'] ?? 0),
      truncated: String(headers['x-export-truncated'] ?? 'false') === 'true',
      maxRows: Number(headers['x-export-max-rows'] ?? 0)
    }
  }
}
