/**
 * Agent 推理链追踪 API
 */
import http from '@/api/request'
import type { R, PageResult } from '@/types/api'
import type {
  AgentTraceVO,
  AgentTraceDetailVO,
  AgentTraceQuery,
  SessionRunVO,
  SessionEventVO,
  SessionContextVO
} from '@/types/agent-trace'

/** 分页查询 Trace 列表 */
export function listAgentTraces(params: AgentTraceQuery) {
  return http.get<R<PageResult<AgentTraceVO>>>('/api/v1/agent-traces', { params })
}

/** 查询 Trace 详情（含完整 steps；steps 是 JSON 字符串，见 AgentTraceDetailVO） */
export function getAgentTraceDetail(traceUuid: string) {
  return http.get<R<AgentTraceDetailVO>>(`/api/v1/agent-traces/${traceUuid}`)
}

/** 一个 Turn 下的全部 Run（异步任务传 taskUuid；交互式执行传 traceUuid） */
export function listSessionRuns(turnId: string) {
  return http.get<R<SessionRunVO[]>>('/api/v1/agents/session-events/runs', { params: { turnId } })
}

/** 一个 Run 的全部事件 */
export function listSessionEvents(runId: string) {
  return http.get<R<SessionEventVO[]>>('/api/v1/agents/session-events', { params: { runId } })
}

/** 从事件日志还原的模型可见上下文（含补出的工具结果与缺口说明） */
export function getSessionContext(turnId: string) {
  return http.get<R<SessionContextVO>>('/api/v1/agents/session-events/context', { params: { turnId } })
}
