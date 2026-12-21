import { describe, it, expect, vi, beforeEach } from 'vitest'

vi.mock('@microsoft/fetch-event-source', () => ({
  fetchEventSource: vi.fn()
}))

vi.mock('@/api/request', () => ({
  default: { get: vi.fn(), post: vi.fn(), put: vi.fn(), delete: vi.fn() }
}))

vi.mock('@/utils', () => ({
  getToken: vi.fn(() => 'jwt-token')
}))

import { fetchEventSource } from '@microsoft/fetch-event-source'
import {
  streamExecuteAgent,
  streamExecuteMultimodalAgent,
  streamAgentTask,
  StreamHttpError,
  IDEMPOTENCY_KEY_HEADER
} from '../agent'

type Init = {
  method: string
  headers: Record<string, string>
  body?: string
  signal: AbortSignal
  onopen: (response: Response) => Promise<void>
  onmessage: (ev: { data: string; event?: string }) => void
  onerror: (err: unknown) => unknown
  onclose: () => void
}

function lastInit(): Init {
  const calls = vi.mocked(fetchEventSource).mock.calls
  return calls[calls.length - 1][1] as unknown as Init
}

function lastUrl(): string {
  const calls = vi.mocked(fetchEventSource).mock.calls
  return String(calls[calls.length - 1][0])
}

function fakeResponse(status: number, body: unknown): Response {
  const text = typeof body === 'string' ? body : JSON.stringify(body)
  return {
    ok: status >= 200 && status < 300,
    status,
    statusText: status === 401 ? 'Unauthorized' : 'Error',
    text: async () => text
  } as unknown as Response
}

function callbacks() {
  return { onChunk: vi.fn(), onError: vi.fn(), onClose: vi.fn() }
}

describe('执行流式请求（幂等与不自动重试）', () => {
  beforeEach(() => {
    vi.clearAllMocks()
    vi.mocked(fetchEventSource).mockResolvedValue(undefined as never)
  })

  it('streamExecuteAgent sends the idempotency key as Idempotency-Key and keeps the query contract', () => {
    const cb = callbacks()

    streamExecuteAgent(1, 'hello world', cb, 'conv-1', { sessionMode: 'PLAN', requestId: 'req-1' })

    expect(lastUrl()).toContain('/api/v1/agents/1/execute/stream?task=hello%20world&conversationId=conv-1&sessionMode=PLAN')
    const init = lastInit()
    expect(init.method).toBe('POST')
    expect(init.headers[IDEMPOTENCY_KEY_HEADER]).toBe('req-1')
    expect(init.headers.Authorization).toBe('Bearer jwt-token')
    expect(init.headers.Accept).toBe('text/event-stream')
  })

  it('omits the key header when no requestId is given', () => {
    streamExecuteAgent(1, 'hello', callbacks())

    expect(lastInit().headers[IDEMPOTENCY_KEY_HEADER]).toBeUndefined()
  })

  it('a failed stream calls onError exactly once and throws from onerror so the library stops', () => {
    // 不 throw 时 fetch-event-source 会按退避自动重连：重发 POST 等于再执行一次 Agent
    const cb = callbacks()
    const controller = streamExecuteAgent(1, 'hello', cb, undefined, { requestId: 'req-2' })
    const init = lastInit()
    const err = new Error('network reset')

    expect(() => init.onerror(err)).toThrow(err)

    expect(cb.onError).toHaveBeenCalledTimes(1)
    expect(cb.onError).toHaveBeenCalledWith(err)
    expect(fetchEventSource).toHaveBeenCalledTimes(1)
    expect(controller.signal.aborted).toBe(false)
  })

  it('an HTTP rejection surfaces the server msg and status', async () => {
    const cb = callbacks()
    streamExecuteAgent(1, 'hello', cb, undefined, { requestId: 'req-3' })
    const init = lastInit()

    await expect(init.onopen(fakeResponse(409, { code: 409, errCode: 1007, msg: '请求正在处理中，请勿重复提交' })))
      .rejects.toMatchObject({ status: 409, message: '请求正在处理中，请勿重复提交' })

    // 库会把 onopen 的错误交给 onerror：那里同样立即停止并只报一次
    const thrown = ((): unknown => {
      try {
        init.onerror(new StreamHttpError(409, '请求正在处理中，请勿重复提交'))
        return null
      } catch (e) {
        return e
      }
    })()
    expect(thrown).toBeInstanceOf(StreamHttpError)
    expect(cb.onError).toHaveBeenCalledTimes(1)
  })

  it('an HTTP rejection without a JSON body falls back to the status line', async () => {
    streamExecuteAgent(1, 'hello', callbacks())
    const init = lastInit()

    await expect(init.onopen(fakeResponse(503, 'Service Unavailable' as unknown as string)))
      .rejects.toMatchObject({ status: 503, message: '503 Error' })
  })

  it('aborting is not reported as an error and suppresses onClose', () => {
    const cb = callbacks()
    const controller = streamExecuteAgent(1, 'hello', cb)
    const init = lastInit()

    controller.abort()

    expect(() => init.onerror(new DOMException('aborted', 'AbortError'))).toThrow()
    init.onclose()
    expect(cb.onError).not.toHaveBeenCalled()
    expect(cb.onClose).not.toHaveBeenCalled()
  })

  it('a normal close reports onClose once', () => {
    const cb = callbacks()
    streamExecuteAgent(1, 'hello', cb)
    const init = lastInit()

    init.onclose()

    expect(cb.onClose).toHaveBeenCalledTimes(1)
  })

  it('parses SSE data into chunks and falls back for non-JSON payloads', () => {
    const cb = callbacks()
    streamExecuteAgent(1, 'hello', cb)
    const init = lastInit()

    init.onmessage({ event: 'FINAL', data: JSON.stringify({ type: 'FINAL', content: 'hi', last: true }) })
    init.onmessage({ event: 'CHUNK', data: 'plain-text' })

    expect(cb.onChunk).toHaveBeenNthCalledWith(1, { type: 'FINAL', content: 'hi', last: true })
    expect(cb.onChunk).toHaveBeenNthCalledWith(2, { type: 'CHUNK', content: 'plain-text', last: false })
  })

  it('streamExecuteMultimodalAgent posts JSON with the idempotency key', () => {
    streamExecuteMultimodalAgent(2, 'task', ['f1', 'f2'], callbacks(), 'c1', { sessionMode: 'BUILD', requestId: 'req-m' })

    expect(lastUrl()).toContain('/api/v1/agents/2/execute/multimodal/stream')
    const init = lastInit()
    expect(init.method).toBe('POST')
    expect(init.headers['Content-Type']).toBe('application/json')
    expect(init.headers[IDEMPOTENCY_KEY_HEADER]).toBe('req-m')
    expect(JSON.parse(init.body as string)).toEqual({
      task: 'task',
      fileUuids: ['f1', 'f2'],
      conversationId: 'c1',
      sessionMode: 'BUILD'
    })
  })
})

describe('任务进度流（只读 GET，可自动重连）', () => {
  beforeEach(() => {
    vi.clearAllMocks()
    vi.mocked(fetchEventSource).mockResolvedValue(undefined as never)
  })

  it('is a GET request and does not stop on transient errors', () => {
    const cb = { onEvent: vi.fn(), onError: vi.fn(), onClose: vi.fn() }
    streamAgentTask('task-uuid', cb)
    const init = lastInit()

    expect(init.method).toBe('GET')
    expect(lastUrl()).toContain('/api/v1/agents/tasks/task-uuid/stream')

    // 普通网络错误：不 throw（库按退避重连），不立即报错
    expect(init.onerror(new Error('transient'))).toBeUndefined()
    expect(cb.onError).not.toHaveBeenCalled()
  })

  it('stops retrying on 4xx (session revoked, forbidden)', async () => {
    const cb = { onEvent: vi.fn(), onError: vi.fn(), onClose: vi.fn() }
    streamAgentTask('task-uuid', cb)
    const init = lastInit()

    await expect(init.onopen(fakeResponse(401, { code: 401, errCode: 1005, msg: '会话已失效，请重新登录' })))
      .rejects.toMatchObject({ status: 401, message: '会话已失效，请重新登录' })

    expect(() => init.onerror(new StreamHttpError(401, '会话已失效，请重新登录'))).toThrow()
    expect(cb.onError).toHaveBeenCalledTimes(1)
  })

  it('gives up after five retries', () => {
    const cb = { onEvent: vi.fn(), onError: vi.fn(), onClose: vi.fn() }
    streamAgentTask('task-uuid', cb)
    const init = lastInit()

    for (let i = 0; i < 5; i++) {
      expect(init.onerror(new Error('transient'))).toBeUndefined()
    }
    expect(() => init.onerror(new Error('still failing'))).toThrow('still failing')
    expect(cb.onError).toHaveBeenCalledTimes(1)
  })
})
