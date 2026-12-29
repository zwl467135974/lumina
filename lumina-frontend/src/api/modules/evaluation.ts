import request from '../request'
import type { R, PageResult } from '@/types/api'

export type ScoringMethod = 'EXACT_MATCH' | 'CONTAINS' | 'SEMANTIC_SIMILARITY' | 'LLM_JUDGE'

export interface EvaluationTestCase {
  id?: string
  input: string
  expected: string
  category?: string
  tags?: Record<string, string>
}

export interface EvaluationDataset {
  id: number
  name: string
  description?: string
  agentType?: string
  cases: EvaluationTestCase[]
  tenantId?: number
  createTime?: string
}

export interface EvaluationDatasetDTO {
  name: string
  description?: string
  agentType?: string
  casesYaml: string
}

export interface CaseResult {
  caseId?: string
  input: string
  expected: string
  actual?: string
  score: number
  scoreDetail?: string
  passed: boolean
  latencyMs: number
  totalTokens?: number
  errorMessage?: string
  category?: string
}

export interface RunReport {
  runId: number
  datasetId: number
  datasetName: string
  agentId: number
  agentType?: string
  scoringMethod: ScoringMethod
  threshold: number
  totalCases: number
  passedCases: number
  passRate: number
  avgScore: number
  avgLatencyMs: number
  totalTokens: number
  categoryStats?: Record<string, { totalCases: number; passedCases: number; passRate: number; avgScore: number }>
  results: CaseResult[]
}

export interface EvaluationRunRecord {
  id: number
  datasetId: number
  datasetName: string
  agentId: number
  agentType?: string
  /** 当时生效的模型 / 协议与提示词版本（记录这一项之前的历史数据里为空） */
  modelName?: string | null
  provider?: string | null
  promptName?: string | null
  promptVersion?: number | null
  scoringMethod: ScoringMethod
  thresholdValue: number
  totalCases: number
  passedCases: number
  passRate: number
  avgScore: number
  avgLatencyMs?: number
  totalTokens?: number
  status?: 'RUNNING' | 'COMPLETED' | 'FAILED'
  createTime?: string
}

export function createEvaluationDataset(data: EvaluationDatasetDTO) {
  return request.post<R<EvaluationDataset>>('/api/v1/evaluations/datasets', data)
}

export function listEvaluationDatasets(params?: { name?: string }) {
  return request.get<R<EvaluationDataset[]>>('/api/v1/evaluations/datasets', { params })
}

/**
 * 删除数据集（连同它的评估记录）。还被评测门禁 / 回归规则引用、或有正在执行的评估时，后端拒绝并说明原因
 */
export function deleteEvaluationDataset(id: number) {
  return request.delete<R<void>>(`/api/v1/evaluations/datasets/${id}`)
}

/**
 * 删除一次评估记录（连同它产生的门禁结论）。正在执行的、被门禁 / 回归规则当作基线的记录，后端拒绝并说明原因
 */
export function deleteEvaluationRun(id: number) {
  return request.delete<R<void>>(`/api/v1/evaluations/runs/${id}`)
}

export function runEvaluation(id: number, data: { agentId: number; scoringMethod: ScoringMethod; threshold: number }) {
  return request.post<R<RunReport>>(`/api/v1/evaluations/datasets/${id}/runs`, data)
}

export function runEvaluationAsync(id: number, data: { agentId: number; scoringMethod: ScoringMethod; threshold: number }) {
  return request.post<R<number>>(`/api/v1/evaluations/datasets/${id}/runs/async`, data)
}

export function listEvaluationRuns(params?: { datasetId?: number }) {
  return request.get<R<EvaluationRunRecord[]>>('/api/v1/evaluations/runs', { params })
}

export function getEvaluationRunReport(id: number) {
  return request.get<R<RunReport>>(`/api/v1/evaluations/runs/${id}`)
}

export function getEvaluationTrend(datasetId: number) {
  return request.get<R<EvaluationRunRecord[]>>(`/api/v1/evaluations/datasets/${datasetId}/trend`)
}

/**
 * 两次评估记录的对比
 *
 * 后端回的是 Map<String, Object>（EvaluationServiceImpl.compareRuns），字段以那里为准
 */
export interface RunCompareResult {
  runA: { runId: number; passRate: number; avgScore: number }
  runB: { runId: number; passRate: number; avgScore: number }
  passRateDiff: number
  avgScoreDiff: number
  improved: number
  regressed: number
  unchanged: number
  cases: Array<{
    caseId: string
    category: string | null
    input: string | null
    scoreA: number
    scoreB: number
    scoreDiff: number
    passedA: boolean
    passedB: boolean
    trend: 'IMPROVED' | 'REGRESSED' | 'UNCHANGED'
  }>
}

/** 批量回归里一个数据集的结果：跑完的带通过率，跑失败的不带 */
export type BatchRegressionDatasetResult =
  | {
      datasetId: number
      runId: number | null
      passRate: number | null
      totalCases: number
      passedCases: number
      baselineRunId?: number | null
      regressed: number
      status: 'COMPLETED'
    }
  | {
      datasetId: number
      status: 'FAILED'
      error?: string | null
    }

/**
 * 批量回归报告
 *
 * 后端回的是 Map<String, Object>（EvaluationServiceImpl.runBatchRegression）：单个数据集失败不中断，
 * 在 datasetResults 里记成一条 status = FAILED
 */
export interface BatchRegressionResult {
  totalDatasets: number
  completedDatasets: number
  totalPassedCases: number
  totalRegressedCases: number
  baselineRunId?: number | null
  promptName?: string | null
  promptVersion?: number | null
  pass: boolean
  datasetResults: BatchRegressionDatasetResult[]
}

export function compareEvaluationRuns(runA: number, runB: number) {
  return request.get<R<RunCompareResult>>('/api/v1/evaluations/runs/compare', { params: { runA, runB } })
}

export function importEvaluationDataset(file: File, name?: string, agentType?: string, description?: string) {
  const formData = new FormData()
  formData.append('file', file)
  if (name) formData.append('name', name)
  if (agentType) formData.append('agentType', agentType)
  if (description) formData.append('description', description)
  return request.post<R<EvaluationDataset>>('/api/v1/evaluations/datasets/import', formData, {
    headers: { 'Content-Type': 'multipart/form-data' }
  })
}

// ==================== 评估回归（v3.3 新增） ====================

/** 批量回归 DTO */
export interface BatchRegressionDTO {
  datasetIds: number[]
  agentId: number
  scoringMethod?: ScoringMethod
  threshold?: number
  promptName?: string
  promptVersion?: number
  baselineRunId?: number
}

/** Prompt 版本 diff 结果 */
export interface PromptDiffResult {
  name: string
  versionA: number
  versionB: number
  diffLines: Array<{
    line: number
    type: 'ADDED' | 'REMOVED' | 'MODIFIED'
    content?: string
    oldContent?: string
    newContent?: string
  }>
  totalChanges: number
}

/**
 * 批量回归测试
 */
export function runBatchRegression(data: BatchRegressionDTO) {
  return request.post<R<BatchRegressionResult>>('/api/v1/evaluations/regression/batch', data, { timeout: 300000 })
}

/**
 * 标记基线 run
 */
export function markBaseline(runId: number) {
  return request.post<R<void>>(`/api/v1/evaluations/runs/${runId}/baseline`)
}

/**
 * 对比两个 Prompt 版本
 */
export function comparePromptVersions(name: string, vA: number, vB: number) {
  return request.get<R<PromptDiffResult>>('/api/v1/evaluations/prompts/compare', { params: { name, vA, vB } })
}

// ==================== 评测门禁与轨迹抽样评分（v3.15 D3） ====================

export interface EvalGate {
  id: number
  name: string
  datasetId: number
  datasetName?: string | null
  agentId: number
  scoringMethod: ScoringMethod
  threshold: number
  minPassRate: number
  baselineRunId?: number | null
  maxRegressed: number
  enabled: boolean
  description?: string | null
  createTime?: string
  updateTime?: string
}

export interface EvalGateDTO {
  name: string
  datasetId: number
  agentId: number
  scoringMethod: ScoringMethod
  threshold?: number
  minPassRate: number
  baselineRunId?: number | null
  maxRegressed?: number
  enabled?: boolean
  description?: string | null
}

export interface EvalGateVerdict {
  id: number
  gateId: number
  gateName?: string
  datasetId?: number
  runId?: number | null
  baselineRunId?: number | null
  verdict: 'PASS' | 'FAIL'
  passRate: number
  avgScore: number
  totalCases: number
  passedCases: number
  regressedCases: number
  reasons: string[]
  triggerSource: string
  createTime?: string
}

export interface TraceScore {
  id: number
  traceUuid: string
  agentId?: number | null
  agentName?: string | null
  inputText?: string | null
  outputText?: string | null
  score: number
  passed: boolean
  reason?: string | null
  judgeModel?: string | null
  createTime?: string
}

export interface TraceSampleDTO {
  agentId?: number
  limit?: number
  onlyFailed?: boolean
}

export interface TraceSampleResult {
  sampled: number
  skipped: number
  failed: number
  scores: TraceScore[]
}

export interface TraceToDatasetDTO {
  datasetId: number
  expected: string
  category?: string
}

export interface EvalDatasetCase {
  datasetId: number
  caseId: string
  caseCount: number
}

export function listEvalGates() {
  return request.get<R<EvalGate[]>>('/api/v1/evaluations/gates')
}

export function createEvalGate(data: EvalGateDTO) {
  return request.post<R<EvalGate>>('/api/v1/evaluations/gates', data)
}

export function updateEvalGate(id: number, data: EvalGateDTO) {
  return request.put<R<EvalGate>>(`/api/v1/evaluations/gates/${id}`, data)
}

export function deleteEvalGate(id: number) {
  return request.delete<R<void>>(`/api/v1/evaluations/gates/${id}`)
}

export function checkEvalGate(id: number, source?: string) {
  return request.post<R<EvalGateVerdict>>(`/api/v1/evaluations/gates/${id}/check`, null, {
    params: { source },
    timeout: 300000
  })
}

export function listEvalGateVerdicts(id: number, params?: { pageNum?: number; pageSize?: number }) {
  return request.get<R<PageResult<EvalGateVerdict>>>(`/api/v1/evaluations/gates/${id}/verdicts`, { params })
}

export function sampleTraces(data?: TraceSampleDTO) {
  return request.post<R<TraceSampleResult>>('/api/v1/evaluations/trace-scores/sample', data || {}, { timeout: 300000 })
}

export function listTraceScores(params?: { agentId?: number; passed?: boolean; pageNum?: number; pageSize?: number }) {
  return request.get<R<PageResult<TraceScore>>>('/api/v1/evaluations/trace-scores', { params })
}

export function traceScoreToDataset(id: number, data: TraceToDatasetDTO) {
  return request.post<R<EvalDatasetCase>>(`/api/v1/evaluations/trace-scores/${id}/to-dataset`, data)
}
