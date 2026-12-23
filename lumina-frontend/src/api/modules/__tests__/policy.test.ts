import { describe, it, expect, vi, beforeEach } from 'vitest'

vi.mock('@/api/request', () => ({
  default: { get: vi.fn(), post: vi.fn(), put: vi.fn(), delete: vi.fn() }
}))

import request from '@/api/request'
import {
  compilePolicyRules,
  createPolicyRule,
  decidePolicyWithheld,
  deletePolicyRule,
  getPolicyWithheld,
  listPolicyRules,
  listPolicyWithheld,
  updatePolicyRule
} from '../policy'

const req = request as unknown as { get: ReturnType<typeof vi.fn>; post: ReturnType<typeof vi.fn>; put: ReturnType<typeof vi.fn>; delete: ReturnType<typeof vi.fn> }

beforeEach(() => {
  req.get.mockReset()
  req.post.mockReset()
  req.put.mockReset()
  req.delete.mockReset()
})

describe('policy api module', () => {
  it('规则 CRUD 走 /api/v1/policy/rules', async () => {
    await listPolicyRules({ effect: 'REDACT_OUTPUT', enabled: true, keyword: '手机', pageNum: 2, pageSize: 20 })
    expect(req.get).toHaveBeenCalledWith('/api/v1/policy/rules', {
      params: { effect: 'REDACT_OUTPUT', enabled: true, keyword: '手机', pageNum: 2, pageSize: 20 }
    })

    const dto = { name: '手机号', effect: 'REDACT_OUTPUT' as const, patternType: 'PII' as const, pattern: 'PHONE' }
    await createPolicyRule(dto)
    expect(req.post).toHaveBeenCalledWith('/api/v1/policy/rules', dto)

    await updatePolicyRule(7, dto)
    expect(req.put).toHaveBeenCalledWith('/api/v1/policy/rules/7', dto)

    await deletePolicyRule(7)
    expect(req.delete).toHaveBeenCalledWith('/api/v1/policy/rules/7')
  })

  it('自然语言编译与扣留复核走各自端点', async () => {
    await compilePolicyRules('不要输出手机号')
    expect(req.post).toHaveBeenCalledWith('/api/v1/policy/rules/compile', { text: '不要输出手机号' })

    await listPolicyWithheld({ status: 'PENDING', pageNum: 1, pageSize: 10 })
    expect(req.get).toHaveBeenCalledWith('/api/v1/policy/withheld', {
      params: { status: 'PENDING', pageNum: 1, pageSize: 10 }
    })

    await getPolicyWithheld('review-1')
    expect(req.get).toHaveBeenCalledWith('/api/v1/policy/withheld/review-1')

    await decidePolicyWithheld('review-1', { approved: true, comment: 'ok' })
    expect(req.post).toHaveBeenCalledWith('/api/v1/policy/withheld/review-1/decide', { approved: true, comment: 'ok' })
  })
})
