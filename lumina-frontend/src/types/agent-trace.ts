/**
 * Agent 推理链追踪类型定义
 */

/** Trace 列表项 */
export interface AgentTraceVO {
  traceId: number
  traceUuid: string
  taskUuid: string | null
  conversationUuid: string | null
  agentId: number | null
  agentName: string | null
  agentType: string | null
  inputText: string | null
  outputText: string | null
  /** RUNNING（随执行刷新）/ SUCCESS / FAILED / INTERRUPTED（结果未知） */
  status: string
  promptTokens: number
  completionTokens: number
  totalTokens: number
  /** 执行中：后端按「到现在」算；终态：落库的耗时 */
  durationMs: number | null
  startedAt: string | null
  finishedAt: string | null
  steps: TraceStep[] | null
  createTime: string | null
}

/** 推理链步骤 */
export interface TraceStep {
  seq: number
  type: string
  name: string | null
  input: string | null
  output: string | null
  promptTokens: number | null
  completionTokens: number | null
  durationMs: number
  /**
   * 归因字段（v3.15 起写入）：谁发起的、用的哪个模型。旧数据没有这些字段（读到是 null），
   * 模板里按可空处理
   */
  actorType?: string | null
  /** 发起这一步的 Agent 名（子 Agent / 内部调用的 Agent 名） */
  actor?: string | null
  model?: string | null
  provider?: string | null
  /** 缓存命中的输入 token（包含在 promptTokens 里） */
  cachedTokens?: number | null
  toolName?: string | null
  /** 入参 / 结果的完整字符数（截断前；仅工具步骤） */
  inputChars?: number | null
  outputChars?: number | null
  /** 工具调用失败、被守卫拒绝为 false；null 表示成功或不适用 */
  success?: boolean | null
}

/** 查询参数 */
export interface AgentTraceQuery {
  agentId?: number
  status?: string
  pageNum: number
  pageSize: number
}

/** 步骤类型标签映射 */
export const STEP_TYPE_TAG: Record<string, { label: string; color: string }> = {
  REASONING: { label: '推理', color: 'primary' },
  TOOL_CALL: { label: '工具', color: 'warning' },
  RETRIEVAL: { label: '检索', color: 'success' },
  MEMORY_INJECTION: { label: '记忆', color: 'info' },
  SUMMARIZE: { label: '汇总', color: 'info' }
}

/**
 * 状态标签映射
 *
 * RUNNING：开始执行即落库，随执行刷新；INTERRUPTED：没有走到正常结束（连接断开 / 被取消 / 服务重启），结果未知
 */
export const TRACE_STATUS_TAG: Record<string, { label: string; color: string }> = {
  SUCCESS: { label: '成功', color: 'success' },
  RUNNING: { label: '执行中', color: 'warning' },
  FAILED: { label: '失败', color: 'danger' },
  INTERRUPTED: { label: '已中断', color: 'warning' }
}

// ==================== 会话事件日志（C2） ====================

/** 一次原生执行（= 一次 Trace）；断点续跑在同一个 Turn 下开新的 Run */
export interface SessionRunVO {
  runId: string
  turnId: string
  runNo: number
  /** INITIAL = 首次执行；RESUME = 断点续跑 */
  kind: string
  /** RUNNING / SUCCESS / FAILED…；进程崩溃的 Run 停留在 RUNNING */
  status: string
  /** 轨迹不完整（有事件没能写进去） */
  incomplete: boolean
  agentName: string | null
  agentType: string | null
  userId: number | null
  createTime: string | null
  finishTime: string | null
  /** 取自 RUN_FINISHED */
  modelCalls: number | null
  toolCalls: number | null
  /** 还没有 RUN_FINISHED 的 Run（执行中 / 中途被杀）：后端给 null */
  unfinishedToolCalls: { toolCallId?: string; toolName?: string }[] | null
}

/** 事件载荷：正常是 JSON 对象；存坏了的原样给成字符串 */
export type SessionEventPayload = Record<string, unknown> | string | null

/** append-only 日志的一行 */
export interface SessionEventVO {
  seq: number
  runId: string
  runNo: number
  eventType: string
  messageId: string | null
  toolCallId: string | null
  /** 内容是否进入过模型可见上下文 */
  modelVisible: boolean
  createTime: string | null
  payload: SessionEventPayload
}

/** 从事件日志还原出的一条模型可见消息（长文本已截断） */
export interface SessionContextMessageVO {
  role: string | null
  name: string | null
  text: string | null
  toolCalls: { id?: string; name?: string }[]
  toolResult: { id?: string; name?: string; state?: string | null; text?: string } | null
  /**
   * 这条是补出来的（不是真实发生的）：unknown = 结果未知；not_started = 调用未执行；
   * in_flight = 执行还在进行中，调用已经在跑、结果尚未返回
   */
  synthetic: string | null
}

/** 没有结果事件的工具调用 */
export interface SessionContextGapVO {
  toolCallId: string
  toolName: string
  /** unknown = 意图已落盘、没有任何结果事件；not_started = 意图没有落盘，调用未执行；in_flight = 正在执行 */
  outcome: string
  detail: string
}

export interface SessionContextVO {
  turnId: string
  complete: boolean
  incompleteReason: string | null
  droppedBlocks: number | null
  messageCount: number | null
  messages: SessionContextMessageVO[]
  gaps: SessionContextGapVO[]
}
