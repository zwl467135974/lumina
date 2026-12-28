/**
 * Agent 相关 API
 */
import request from '../request'
import { fetchEventSource, type FetchEventSourceInit } from '@microsoft/fetch-event-source'
import { getToken } from '@/utils'
import type { R, PageResult } from '@/types/api'
import type { AgentVO, CreateAgentDTO, UpdateAgentDTO, QueryAgentDTO, AgentModelDefaults } from '@/types/api'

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

/**
 * 会话模式（随流式请求带上）
 * - PLAN：只放行可证明只读的工具
 * - BUILD：非只读工具需要人工确认（控制台默认）
 * - YOLO：全部自动执行，仅对持有 agent:tool-approval 的用户开放（服务端同样校验）
 */
export type SessionMode = 'PLAN' | 'BUILD' | 'YOLO'

/** 拥有该权限才能选 YOLO；与服务端降级规则一致 */
export const YOLO_PERMISSION = 'agent:tool-approval'

/** 流式请求的可选参数 */
export interface StreamOptions {
  sessionMode?: SessionMode
  /** 本次发送动作的幂等键（每次发送新生成一个，重试时也不复用） */
  requestId?: string
}

/** 幂等键请求头：服务端按它保证同一个发送动作只执行一次 */
export const IDEMPOTENCY_KEY_HEADER = 'Idempotency-Key'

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
 * 全局默认模型：Agent 没有专属模型配置时运行时用的那一套（API Key 只告知是否已配置）
 */
export function getAgentModelDefaults() {
  return request.get<R<AgentModelDefaults>>('/api/v1/agents/model-defaults')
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

/** 续跑预检里"结果未知"的一次工具调用（上一次写了调用意图、没有结果） */
export interface TaskResumeUnknownCall {
  toolName: string
  input?: string | null
  description: string
}

/** 续跑预检结果（C5）：能不能续、从哪次 Run 续、要不要显式授权 */
export interface TaskResumePreviewVO {
  taskUuid: string
  status: string
  eligible: boolean
  /** OK / NEEDS_AUTHORIZATION / SETTLE / QUEUED / RUNNING / COMPLETED / UNSUPPORTED_STATUS / AGENT_UNAVAILABLE / NO_JOURNAL / JOURNAL_INCOMPLETE */
  reason: string
  reasonDetail?: string | null
  mode?: 'RESUME' | 'SETTLE' | null
  lastRunId?: string | null
  lastRunNo?: number | null
  lastRunStatus?: string | null
  lastRunFinishTime?: string | null
  unknownCalls?: TaskResumeUnknownCall[]
  settleOutput?: string | null
}

/** 续跑预检（只读）：任务能不能续跑、要不要显式授权 */
export function previewTaskResume(taskUuid: string) {
  return request.get<R<TaskResumePreviewVO>>(`/api/v1/agents/tasks/${taskUuid}/resume`)
}

/** 受理续跑：从事件日志还原的上下文继续；结果未知的工具调用默认不重放（allowRetryUnknown 显式授权重试） */
export function resumeAgentTask(taskUuid: string, data?: { allowRetryUnknown?: boolean }) {
  return request.post<R<AgentTaskVO>>(`/api/v1/agents/tasks/${taskUuid}/resume`, data ?? {})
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
        throw new StreamHttpError(response.status, await readHttpErrorMessage(response))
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
      // 4xx 不会自己恢复（会话失效、无权查看）：不重试，直接报错
      if (err instanceof StreamHttpError && err.status >= 400 && err.status < 500) {
        cb.onError?.(err)
        throw err
      }
      retries += 1
      if (retries > MAX_RETRIES) {
        cb.onError?.(err instanceof Error ? err : new Error(String(err)))
        throw err
      }
    },
    onclose() {
      cb.onClose?.()
    }
  }).catch(() => {
    // onerror 已回调业务层
  })

  return controller
}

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

/** 服务端拒绝流式请求时抛出的错误（带 HTTP 状态码与响应体里的 msg） */
export class StreamHttpError extends Error {
  status: number
  constructor(status: number, message: string) {
    super(message)
    this.name = 'StreamHttpError'
    this.status = status
  }
}

/** 从错误响应里取出可读的提示：后端统一响应体 R 的 msg 优先，其次状态文本 */
async function readHttpErrorMessage(response: Response): Promise<string> {
  const fallback = `${response.status} ${response.statusText}`.trim()
  try {
    const text = await response.text()
    if (text) {
      try {
        const body = JSON.parse(text) as { msg?: string }
        if (body && typeof body.msg === 'string' && body.msg.trim()) {
          return body.msg.trim()
        }
      } catch {
        // 非 JSON 响应体：用状态文本
      }
    }
  } catch {
    // 读不出响应体
  }
  return fallback
}

/**
 * 建立一次 SSE 流连接，不做任何自动重试
 *
 * <p>执行类 POST 流的每次重发都会重新执行 Agent（重复扣费、重复写会话、重复触发工具），
 * 所以连接被拒或中途断开时只回调一次 onError 并停止；是否重试由用户显式决定——
 * 重试是一次新的发送动作，带新的幂等键。
 */
type StreamInit = Omit<FetchEventSourceInit, 'signal' | 'openWhenHidden' | 'onopen' | 'onmessage' | 'onerror' | 'onclose'>

function openStream(url: string, init: StreamInit, cb: StreamCallbacks, controller: AbortController): void {
  fetchEventSource(url, {
    ...init,
    signal: controller.signal,
    openWhenHidden: true,
    async onopen(response) {
      if (!response.ok) {
        throw new StreamHttpError(response.status, await readHttpErrorMessage(response))
      }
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
      // 用户主动中断不是失败
      if (!controller.signal.aborted) {
        cb.onError?.(err instanceof Error ? err : new Error(String(err)))
      }
      // 必须 throw：不 throw 时 fetch-event-source 会按退避自动重连（重发 POST = 重复执行）
      throw err
    },
    onclose() {
      if (!controller.signal.aborted) {
        cb.onClose?.()
      }
    }
  }).catch(() => {
    // onerror 已回调业务层，这里吞掉库内部 promise 的 rejection，避免未处理异常
  })
}

/**
 * 流式执行 Agent（SSE，逐片段回调）
 *
 * <p>因原生 EventSource 仅支持 GET 且无法携带 Authorization Header，
 * 这里使用 @microsoft/fetch-event-source 以 POST 方式订阅 SSE。
 * 失败不自动重试：调用方在 onError 里提示用户，由用户显式重试（新的 requestId）。
 *
 * @param id              Agent ID
 * @param task            任务描述
 * @param cb              回调
 * @param conversationId  会话 UUID（可选）
 * @param options         sessionMode / requestId（可选）
 */
export function streamExecuteAgent(
  id: number,
  task: string,
  cb: StreamCallbacks,
  conversationId?: string,
  options?: StreamOptions,
): AbortController {
  const controller = new AbortController()
  const baseURL = import.meta.env.VITE_API_BASE_URL || ''
  const token = getToken()
  let url = `${baseURL}/api/v1/agents/${id}/execute/stream?task=${encodeURIComponent(task)}`
  if (conversationId) {
    url += `&conversationId=${encodeURIComponent(conversationId)}`
  }
  if (options?.sessionMode) {
    url += `&sessionMode=${encodeURIComponent(options.sessionMode)}`
  }
  openStream(url, {
    method: 'POST',
    headers: {
      Accept: 'text/event-stream',
      ...(token ? { Authorization: `Bearer ${token}` } : {}),
      ...(options?.requestId ? { [IDEMPOTENCY_KEY_HEADER]: options.requestId } : {})
    }
  }, cb, controller)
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
  conversationId?: string,
  options?: StreamOptions,
): AbortController {
  const controller = new AbortController()
  const baseURL = import.meta.env.VITE_API_BASE_URL || ''
  const token = getToken()
  const url = `${baseURL}/api/v1/agents/${id}/execute/multimodal/stream`
  openStream(url, {
    method: 'POST',
    headers: {
      Accept: 'text/event-stream',
      'Content-Type': 'application/json',
      ...(token ? { Authorization: `Bearer ${token}` } : {}),
      ...(options?.requestId ? { [IDEMPOTENCY_KEY_HEADER]: options.requestId } : {})
    },
    body: JSON.stringify({ task, fileUuids, conversationId, sessionMode: options?.sessionMode })
  }, cb, controller)
  return controller
}
