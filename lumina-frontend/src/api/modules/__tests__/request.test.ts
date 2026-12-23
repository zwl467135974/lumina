import { describe, it, expect, beforeEach, vi } from 'vitest'

vi.mock('element-plus', () => ({
  ElMessage: {
    error: vi.fn(),
    success: vi.fn(),
    warning: vi.fn(),
    info: vi.fn()
  }
}))

import http, { readJsonBlob, resolveHttpError } from '../../request'

describe('http wrapper', () => {
  beforeEach(() => {
    vi.clearAllMocks()
  })

  it('exposes get method', () => {
    expect(typeof http.get).toBe('function')
  })

  it('exposes post method', () => {
    expect(typeof http.post).toBe('function')
  })

  it('exposes put method', () => {
    expect(typeof http.put).toBe('function')
  })

  it('exposes delete method', () => {
    expect(typeof http.delete).toBe('function')
  })

  it('all methods are distinct functions', () => {
    expect(http.get).not.toBe(http.post)
    expect(http.post).not.toBe(http.put)
    expect(http.put).not.toBe(http.delete)
  })
})

describe('resolveHttpError', () => {
  it.each([502, 503, 504])('%s is an outage, never a logout', (status) => {
    // 撤销状态存储不可用时后端返回 503（fail-closed）：不是登录失效，不能清 Token、不能跳登录页
    const outcome = resolveHttpError(status, { code: status, errCode: 503, msg: '服务暂不可用，请稍后重试' })

    expect(outcome.logout).toBe(false)
    expect(outcome.message).toBe('服务暂不可用，请稍后重试')
  })

  it('falls back to a generic message when the outage body is empty', () => {
    expect(resolveHttpError(503, undefined)).toEqual({ message: '服务暂不可用，请稍后重试', logout: false })
    expect(resolveHttpError(503, { msg: '   ' }).message).toBe('服务暂不可用，请稍后重试')
  })

  it('401 always logs out and surfaces the server reason', () => {
    const revoked = resolveHttpError(401, { code: 401, errCode: 1005, msg: '会话已失效，请重新登录' })
    const disabled = resolveHttpError(401, { code: 401, errCode: 1006, msg: '账号已被停用' })

    expect(revoked).toEqual({ message: '会话已失效，请重新登录', logout: true })
    expect(disabled).toEqual({ message: '账号已被停用', logout: true })
    expect(resolveHttpError(401, null)).toEqual({ message: '未授权，请重新登录', logout: true })
  })

  it('403 and 409 prefer the specific server message and keep the session', () => {
    const tenant = resolveHttpError(403, { code: 403, errCode: 13003, msg: '租户已禁用' })
    const duplicate = resolveHttpError(409, { code: 409, errCode: 1007, msg: '请求正在处理中，请勿重复提交' })

    expect(tenant).toEqual({ message: '租户已禁用', logout: false })
    expect(duplicate).toEqual({ message: '请求正在处理中，请勿重复提交', logout: false })
  })

  it('uses defaults when the server sends nothing useful', () => {
    expect(resolveHttpError(403, { msg: '' }).message).toBe('拒绝访问')
    expect(resolveHttpError(409, {}).message).toBe('请求冲突，请刷新后重试')
    expect(resolveHttpError(404, undefined).message).toBe('请求的资源不存在')
    expect(resolveHttpError(418, undefined).message).toBe('请求失败，请稍后重试')
    expect(resolveHttpError(undefined, undefined)).toEqual({ message: '网络连接失败', logout: false })
  })
})

describe('readJsonBlob', () => {
  it('reads the unified body out of an application/json Blob (whatever the charset suffix)', async () => {
    const blob = new Blob([JSON.stringify({ code: 400, msg: '结束时间必须晚于开始时间' })],
      { type: 'application/json;charset=UTF-8' })

    await expect(readJsonBlob(blob)).resolves.toEqual({ code: 400, msg: '结束时间必须晚于开始时间' })
  })

  it('ignores real files, plain objects and empty input', async () => {
    expect(await readJsonBlob(new Blob(['\uFEFFaudit_id\n1\n'], { type: 'text/csv; charset=UTF-8' }))).toBeNull()
    expect(await readJsonBlob({ code: 400, msg: 'already parsed' })).toBeNull()
    expect(await readJsonBlob(undefined)).toBeNull()
  })

  it('JSON a download endpoint returns on purpose (no numeric code) is not an error body', async () => {
    expect(await readJsonBlob(new Blob(['[{"id":1}]'], { type: 'application/json' }))).toBeNull()
    expect(await readJsonBlob(new Blob(['{"msg":"no code"}'], { type: 'application/json' }))).toBeNull()
  })

  it('broken JSON yields null instead of throwing', async () => {
    expect(await readJsonBlob(new Blob(['{not json'], { type: 'application/json' }))).toBeNull()
  })
})
