import { describe, it, expect, vi, beforeEach } from 'vitest'

vi.mock('@/api/request', () => ({
  default: { get: vi.fn(), post: vi.fn(), put: vi.fn(), delete: vi.fn() }
}))

import request from '@/api/request'
import {
  checkEvalGate,
  createEvalGate,
  deleteEvalGate,
  listEvalGateVerdicts,
  listEvalGates,
  listTraceScores,
  sampleTraces,
  traceScoreToDataset,
  updateEvalGate,
  type EvalGateDTO
} from '../evaluation'

const req = request as unknown as {
  get: ReturnType<typeof vi.fn>
  post: ReturnType<typeof vi.fn>
  put: ReturnType<typeof vi.fn>
  delete: ReturnType<typeof vi.fn>
}

beforeEach(() => {
  req.get.mockReset()
  req.post.mockReset()
  req.put.mockReset()
  req.delete.mockReset()
})

describe('evaluation gate api module (D3)', () => {
  it('门禁 CRUD 走 /api/v1/evaluations/gates', async () => {
    await listEvalGates()
    expect(req.get).toHaveBeenCalledWith('/api/v1/evaluations/gates')

    const dto: EvalGateDTO = {
      name: '发布门禁',
      datasetId: 3,
      agentId: 2,
      scoringMethod: 'CONTAINS',
      threshold: 0.7,
      minPassRate: 0.8,
      maxRegressed: 0,
      enabled: true
    }
    await createEvalGate(dto)
    expect(req.post).toHaveBeenCalledWith('/api/v1/evaluations/gates', dto)

    await updateEvalGate(9, dto)
    expect(req.put).toHaveBeenCalledWith('/api/v1/evaluations/gates/9', dto)

    await deleteEvalGate(9)
    expect(req.delete).toHaveBeenCalledWith('/api/v1/evaluations/gates/9')
  })

  it('检查同步等待评测结果（长超时），历史结论带分页参数', async () => {
    await checkEvalGate(9, 'CI')
    expect(req.post).toHaveBeenCalledWith('/api/v1/evaluations/gates/9/check', null, {
      params: { source: 'CI' },
      timeout: 300000
    })

    await listEvalGateVerdicts(9, { pageNum: 2, pageSize: 20 })
    expect(req.get).toHaveBeenCalledWith('/api/v1/evaluations/gates/9/verdicts', {
      params: { pageNum: 2, pageSize: 20 }
    })
  })

  it('轨迹抽样 / 列表 / 转数据集走各自端点', async () => {
    await sampleTraces({ agentId: 2, limit: 3, onlyFailed: true })
    expect(req.post).toHaveBeenCalledWith(
      '/api/v1/evaluations/trace-scores/sample',
      { agentId: 2, limit: 3, onlyFailed: true },
      { timeout: 300000 }
    )

    await sampleTraces()
    expect(req.post).toHaveBeenCalledWith('/api/v1/evaluations/trace-scores/sample', {}, { timeout: 300000 })

    await listTraceScores({ agentId: 2, passed: false, pageNum: 1, pageSize: 10 })
    expect(req.get).toHaveBeenCalledWith('/api/v1/evaluations/trace-scores', {
      params: { agentId: 2, passed: false, pageNum: 1, pageSize: 10 }
    })

    const dto = { datasetId: 3, expected: '订单已发货', category: 'bad_case' }
    await traceScoreToDataset(8, dto)
    expect(req.post).toHaveBeenCalledWith('/api/v1/evaluations/trace-scores/8/to-dataset', dto)
  })
})
