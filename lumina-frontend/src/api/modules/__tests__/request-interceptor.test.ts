import { describe, it, expect, beforeEach, vi } from 'vitest'

// 拦截器注册在 axios 实例上：把实例换成桩，拿到两个处理函数直接驱动
const handlers = vi.hoisted(() => ({
  fulfilled: null as null | ((response: any) => any),
  rejected: null as null | ((error: any) => any)
}))

vi.mock('element-plus', () => ({
  ElMessage: {
    error: vi.fn(),
    success: vi.fn(),
    warning: vi.fn(),
    info: vi.fn()
  }
}))

vi.mock('@/utils', () => ({ getToken: vi.fn(() => 'token'), removeToken: vi.fn() }))

vi.mock('axios', () => ({
  default: {
    create: vi.fn(() => ({
      interceptors: {
        request: { use: vi.fn() },
        response: {
          use: (fulfilled: (response: any) => any, rejected: (error: any) => any) => {
            handlers.fulfilled = fulfilled
            handlers.rejected = rejected
          }
        }
      },
      get: vi.fn(),
      post: vi.fn(),
      put: vi.fn(),
      delete: vi.fn()
    }))
  }
}))

import { ElMessage } from 'element-plus'
import '../../request'

const jsonBlob = (body: unknown) => new Blob([JSON.stringify(body)], { type: 'application/json' })

const downloadResponse = (data: Blob) => ({ config: { responseType: 'blob' }, data, status: 200, headers: {} })

describe('response interceptor: download requests', () => {
  beforeEach(() => {
    vi.clearAllMocks()
  })

  it('a real file is handed to the caller untouched', async () => {
    const csv = new Blob(['\uFEFFaudit_id,tenant_id\n1,0\n'], { type: 'text/csv; charset=UTF-8' })
    const response = downloadResponse(csv)

    await expect(handlers.fulfilled!(response)).resolves.toBe(response)
    expect(ElMessage.error).not.toHaveBeenCalled()
  })

  it('a unified error body wrapped in a Blob is reported and rejected, not saved as a file', async () => {
    // 后端的业务异常按统一响应体返回；下载请求带了 responseType=blob，这段 JSON 在前端只是一个 Blob
    const response = downloadResponse(jsonBlob({ code: 400, msg: '结束时间必须晚于开始时间' }))

    await expect(handlers.fulfilled!(response)).rejects.toThrow('结束时间必须晚于开始时间')
    expect(ElMessage.error).toHaveBeenCalledWith('结束时间必须晚于开始时间')
  })

  it('a Blob without a message still rejects with the generic text', async () => {
    const response = downloadResponse(jsonBlob({ code: 403 }))

    await expect(handlers.fulfilled!(response)).rejects.toThrow('请求失败')
    expect(ElMessage.error).toHaveBeenCalledWith('请求失败')
  })

  it('JSON data a download endpoint returns on purpose (no numeric code) is still a file', async () => {
    const response = downloadResponse(jsonBlob([{ id: 1 }, { id: 2 }]))

    await expect(handlers.fulfilled!(response)).resolves.toBe(response)
    expect(ElMessage.error).not.toHaveBeenCalled()
  })

  it('malformed JSON in an application/json Blob is left to the caller', async () => {
    const response = downloadResponse(new Blob(['{not json'], { type: 'application/json' }))

    await expect(handlers.fulfilled!(response)).resolves.toBe(response)
  })

  it('ordinary requests keep the unified-body handling (R returned, envelope stripped)', async () => {
    const body = { code: 200, msg: 'ok', data: { total: 3 } }
    const result = await handlers.fulfilled!({ config: {}, data: body, status: 200, headers: {} })

    expect(result).toBe(body)
  })

  it('ordinary business errors are still reported', async () => {
    await expect(handlers.fulfilled!({ config: {}, data: { code: 400, msg: '参数错误' }, status: 200, headers: {} }))
      .rejects.toThrow('参数错误')
    expect(ElMessage.error).toHaveBeenCalledWith('参数错误')
  })

  it('an HTTP error on a download surfaces the server reason read from the Blob', async () => {
    const error = { response: { status: 403, data: jsonBlob({ code: 403, errCode: 12003, msg: '权限不足' }) } }

    await expect(handlers.rejected!(error)).rejects.toBe(error)
    expect(ElMessage.error).toHaveBeenCalledWith('权限不足')
  })

  it('an HTTP error without a readable body falls back to the status text', async () => {
    const error = { response: { status: 404, data: new Blob(['<html>'], { type: 'text/html' }) } }

    await expect(handlers.rejected!(error)).rejects.toBe(error)
    expect(ElMessage.error).toHaveBeenCalledWith('请求的资源不存在')
  })

  it('a network failure is reported as such', async () => {
    const error = new Error('Network Error')

    await expect(handlers.rejected!(error)).rejects.toBe(error)
    expect(ElMessage.error).toHaveBeenCalledWith('网络连接失败')
  })
})
