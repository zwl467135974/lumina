/**
 * Agent 相关 API
 */
import request from '../request'
import { fetchEventSource } from '@microsoft/fetch-event-source'
import { getToken } from '@/utils'
import type { R, PageResult } from '@/types/api'
import type { AgentVO, CreateAgentDTO, UpdateAgentDTO, QueryAgentDTO } from '@/types/api'

/**
 * 流式输出片段
 */
export interface StreamChunk {
  /** 片段类型：REASONING_CHUNK / ACTING_CHUNK / FINAL / ERROR 等 */
  type: string
  /** 片段文本内容 */
  content: string
  /** 是否为最后一片 */
  last: boolean
}

/**
 * 流式执行回调
 */
export interface StreamCallbacks {
  onChunk: (chunk: StreamChunk) => void
  onError?: (err: Error) => void
  onClose?: () => void
}

export interface AgentTaskVO {
  taskUuid: string
  agentId: number
  conversationUuid?: string
  parentUuid?: string | null
  bundleIndex?: number | null
  bundleCount?: number | null
  inputText: string
  fileIds?: string
  status: 'QUEUED' | 'RUNNING' | 'COMPLETED' | 'FAILED' | 'CANCELLED' | 'INTERRUPTED'
  result?: string
  errorMessage?: string
  promptTokens?: number
  completionTokens?: number
  totalTokens?: number
  durationMs?: number
  createTime?: string
  updateTime?: string
}

export interface BatchTaskDTO {
  instruction: string
  inputText: string
  splitStrategy?: 'BY_LINES' | 'BY_CHARS'
  bundleSize?: number
  maxBundles?: number
  mergeMode?: 'CONCAT' | 'LLM'
  agentId?: number
}

/** 提交大输入分治批次（返回父任务） */
export function submitBatchTask(agentId: number, data: Omit<BatchTaskDTO, 'agentId'>) {
  return request.post<R<AgentTaskVO>>(`/api/v1/agents/${agentId}/execute/batch`, { ...data, agentId })
}

/** 分治批次子任务列表 */
export function listBatchChildren(taskUuid: string) {
  return request.get<R<AgentTaskVO[]>>(`/api/v1/agents/tasks/${taskUuid}/batch`)
}

/** 取消分治批次 */
export function cancelBatchTask(taskUuid: string) {
  return request.post<R<AgentTaskVO>>(`/api/v1/agents/tasks/${taskUuid}/batch/cancel`)
}

export interface ToolUsageStatsVO {
  toolName: string
  calls: number
  successCalls: number
  successRate?: number | null
  avgDurationMs: number
  maxDurationMs: number
  avgResultChars: number
  lastUsedAt?: string
}

export interface AgentToolUsageVO {
  agentId: number
  agentName: string
  days: number
  totalCalls: number
  tools: ToolUsageStatsVO[]
  unusedTools: string[]
}

/**
 * Agent 工具使用分析（生产数据驱动的工具集蒸馏）
 */
export function getAgentToolUsage(agentId: number, days = 30) {
  return request.get<R<AgentToolUsageVO>>(`/api/v1/agents/${agentId}/tool-usage`, {
    params: { days }
  })
}

/**
 * 创建 Agent
 */
export function createAgent(data: CreateAgentDTO) {
  return request.post<R<AgentVO>>('/api/v1/agents', data)
}

/**
 * 获取 Agent 详情
 */
export function getAgent(id: number) {
  return request.get<R<AgentVO>>(`/api/v1/agents/${id}`)
}

/**
 * 查询 Agent 列表
 */
export function listAgents(params: QueryAgentDTO) {
  return request.get<R<PageResult<AgentVO>>>('/api/v1/agents', { params })
}

/**
 * 更新 Agent
 */
export function updateAgent(id: number, data: UpdateAgentDTO) {
  return request.put<R<AgentVO>>(`/api/v1/agents/${id}`, data)
}

/**
 * 删除 Agent
 */
export function deleteAgent(id: number) {
  return request.delete<R<void>>(`/api/v1/agents/${id}`)
}

/**
 * 执行 Agent
 */
export function executeAgent(id: number, task: string, conversationId?: string) {
  return request.post<R<string>>(`/api/v1/agents/${id}/execute`, { task, conversationId })
}

export function submitAgentTask(id: number, data: { task: string; conversationId?: string; fileUuids?: string[] }) {
  return request.post<R<AgentTaskVO>>(`/api/v1/agents/${id}/execute/async`, data)
}

export function getAgentTask(taskUuid: string) {
  return request.get<R<AgentTaskVO>>(`/api/v1/agents/tasks/${taskUuid}`)
}

export function listAgentTasks(params: { agentId?: number; status?: string; pageNum?: number; pageSize?: number }) {
  return request.get<R<PageResult<AgentTaskVO>>>('/api/v1/agents/tasks', { params })
}

export function cancelAgentTask(taskUuid: string) {
  return request.post<R<AgentTaskVO>>(`/api/v1/agents/tasks/${taskUuid}/cancel`)
}

/**
 * 处理一条待审批的工具调用（通知里的按钮与聊天确认卡共用）
 *
 * @param approvalId 审批 ID（通知的 refId）
 * @param approved   true=本次放行；false=拒绝
 * @returns data 为 true 表示本次决定生效；false 表示审批不存在、已处理或已超时
 */
export function decideToolApproval(approvalId: string, approved: boolean) {
  return request.post<R<boolean>>(`/api/v1/agents/tools/approvals/${approvalId}`, null, {
    params: { approved },
  })
}

export interface TaskProgressEvent {
  taskUuid: string
  status: string
  agentId?: number
  result?: string
  errorMessage?: string
  durationMs?: number
  totalTokens?: number
}

export function streamAgentTask(
  taskUuid: string,
  cb: {
    onEvent: (event: TaskProgressEvent) => void
    onError?: (err: Error) => void
    onClose?: () => void
  }
): AbortController {
  const controller = new AbortController()
  const baseURL = import.meta.env.VITE_API_BASE_URL || ''
  const token = getToken()
  const url = `${baseURL}/api/v1/agents/tasks/${taskUuid}/stream`

  // SSE 重连控制：默认 onerror 不 throw 让库自动重试，
  // 超过 MAX_RETRIES 后回调 onError 并中止。
  const MAX_RETRIES = 5
  let retries = 0

  fetchEventSource(url, {
    method: 'GET',
    headers: {
      Accept: 'text/event-stream',
      ...(token ? { Authorization: `Bearer ${token}` } : {})
    },
    signal: controller.signal,
    openWhenHidden: true,
    async onopen(response) {
      if (!response.ok) {
        throw new Error(`SSE 连接失败: ${response.status} ${response.statusText}`)
      }
      retries = 0
    },
    onmessage(ev) {
      let event: TaskProgressEvent
      try {
        event = JSON.parse(ev.data) as TaskProgressEvent
      } catch {
        event = { taskUuid, status: ev.event || 'UNKNOWN' }
      }
      cb.onEvent(event)

      if (['COMPLETED', 'FAILED', 'CANCELLED'].includes(event.status)) {
        controller.abort()
        cb.onClose?.()
      }
    },
    onerror(err) {
      retries += 1
      if (retries > MAX_RETRIES) {
        cb.onError?.(err instanceof Error ? err : new Error(String(err)))
        throw err
      }
    },
    onclose() {
      cb.onClose?.()
    }
  })

  return controller
}

/**
 * 流式执行 Agent（SSE，逐片段回调）
 *
 * <p>因原生 EventSource 仅支持 GET 且无法携带 Authorization Header，
 * 这里使用 @microsoft/fetch-event-source 以 POST 方式订阅 SSE。
 *
 * @param id    Agent ID
 * @param task  任务描述
 * @param cb    回调（onChunk 必填，onError/onClose 可选）
 * @returns AbortController（调用 .abort() 中断流式）
 */
/**
 * 多模态执行 Agent（文本 + 图片，同步返回）
 *
 * @param id            Agent ID
 * @param task          任务描述
 * @param fileUuids     图片文件 UUID 列表
 * @param conversationId 会话 UUID（可选）
 */
export function executeMultimodalAgent(id: number, task: string, fileUuids: string[], conversationId?: string) {
  return request.post<R<string>>(`/api/v1/agents/${id}/execute/multimodal`, {
    task,
    fileUuids,
    conversationId
  }, {
    timeout: 120000
  })
}

export function streamExecuteAgent(id: number, task: string, cb: StreamCallbacks, conversationId?: string): AbortController {
  const controller = new AbortController()
  const baseURL = import.meta.env.VITE_API_BASE_URL || ''
  const token = getToken()
  let url = `${baseURL}/api/v1/agents/${id}/execute/stream?task=${encodeURIComponent(task)}`
  if (conversationId) {
    url += `&conversationId=${encodeURIComponent(conversationId)}`
  }

  // SSE 重连控制：onerror 不再 throw，让 fetch-event-source 自动重试；
  // 超过 MAX_RETRIES 后回调 onError 并中止，避免无限重连。
  const MAX_RETRIES = 5
  let retries = 0

  fetchEventSource(url, {
    method: 'POST',
    headers: {
      Accept: 'text/event-stream',
      ...(token ? { Authorization: `Bearer ${token}` } : {})
    },
    signal: controller.signal,
    openWhenHidden: true,
    async onopen(response) {
      if (!response.ok) {
        throw new Error(`流式连接失败: ${response.status} ${response.statusText}`)
      }
      // 连接成功后重置重试计数
      retries = 0
    },
    onmessage(ev) {
      let chunk: StreamChunk
      try {
        chunk = JSON.parse(ev.data) as StreamChunk
      } catch {
        chunk = { type: ev.event || 'CHUNK', content: ev.data, last: false }
      }
      cb.onChunk(chunk)
    },
    onerror(err) {
      retries += 1
      if (retries > MAX_RETRIES) {
        // 达到重试上限：回调业务层并停止重连（throw 让库放弃重试）
        cb.onError?.(err instanceof Error ? err : new Error(String(err)))
        throw err
      }
      // 否则不 throw，由库按指数退避自动重连
    },
    onclose() {
      cb.onClose?.()
    }
  })

  return controller
}

/**
 * 流式多模态执行 Agent（SSE，文本 + 图片，逐片段回调）
 *
 * @param id            Agent ID
 * @param task          任务描述
 * @param fileUuids     图片文件 UUID 列表
 * @param cb            回调
 * @param conversationId 会话 UUID（可选）
 */
export function streamExecuteMultimodalAgent(
  id: number,
  task: string,
  fileUuids: string[],
  cb: StreamCallbacks,
  conversationId?: string
): AbortController {
  const controller = new AbortController()
  const baseURL = import.meta.env.VITE_API_BASE_URL || ''
  const token = getToken()
  const url = `${baseURL}/api/v1/agents/${id}/execute/multimodal/stream`

  // SSE 重连控制：onerror 不再 throw，让 fetch-event-source 自动重试；
  // 超过 MAX_RETRIES 后回调 onError 并中止，避免无限重连。
  const MAX_RETRIES = 5
  let retries = 0

  fetchEventSource(url, {
    method: 'POST',
    headers: {
      Accept: 'text/event-stream',
      'Content-Type': 'application/json',
      ...(token ? { Authorization: `Bearer ${token}` } : {})
    },
    body: JSON.stringify({ task, fileUuids, conversationId }),
    signal: controller.signal,
    openWhenHidden: true,
    async onopen(response) {
      if (!response.ok) {
        throw new Error(`流式连接失败: ${response.status} ${response.statusText}`)
      }
      retries = 0
    },
    onmessage(ev) {
      let chunk: StreamChunk
      try {
        chunk = JSON.parse(ev.data) as StreamChunk
      } catch {
        chunk = { type: ev.event || 'CHUNK', content: ev.data, last: false }
      }
      cb.onChunk(chunk)
    },
    onerror(err) {
      retries += 1
      if (retries > MAX_RETRIES) {
        cb.onError?.(err instanceof Error ? err : new Error(String(err)))
        throw err
      }
    },
    onclose() {
      cb.onClose?.()
    }
  })

  return controller
}
