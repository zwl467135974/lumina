import { describe, it, expect, vi, beforeEach } from 'vitest'

vi.mock('@microsoft/fetch-event-source', () => ({
  fetchEventSource: vi.fn()
}))

import { fetchEventSource } from '@microsoft/fetch-event-source'
import {
  getPublicShareInfo,
  streamPublicShareChat,
  PublicShareHttpError
} from '../public-share'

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

function fakeStreamResponse(status: number, body: unknown, headers: Record<string, string> = {}): Response {
  const text = typeof body === 'string' ? body : JSON.stringify(body)
  return {
    ok: status >= 200 && status < 300,
    status,
    headers: { get: (name: string) => headers[name] ?? null },
    text: async () => text
  } as unknown as Response
}

describe('公开分享 API', () => {
  beforeEach(() => {
    vi.clearAllMocks()
    vi.mocked(fetchEventSource).mockResolvedValue(undefined as never)
  })

  it('getPublicShareInfo returns data and surfaces server msg on failure', async () => {
    const fetchMock = vi.fn()
      .mockResolvedValueOnce({
        ok: true,
        status: 200,
        json: async () => ({ code: 200, data: { name: '客服', agentName: '助手', welcomeMessage: '欢迎' } })
      })
      .mockResolvedValueOnce({
        ok: false,
        status: 410,
        text: async () => JSON.stringify({ code: 410, msg: '分享链接已过期' })
      })
    vi.stubGlobal('fetch', fetchMock)

    const info = await getPublicShareInfo('tok-1')
    expect(info.name).toBe('客服')
    expect(String(fetchMock.mock.calls[0][0])).toContain('/api/v1/public/shares/tok-1')

    await expect(getPublicShareInfo('tok-2')).rejects.toMatchObject({
      name: 'PublicShareHttpError',
      status: 410,
      message: '分享链接已过期'
    })
    vi.unstubAllGlobals()
  })

  it('getPublicShareInfo wraps network failures as status 0', async () => {
    vi.stubGlobal('fetch', vi.fn().mockRejectedValue(new Error('offline')))
    await expect(getPublicShareInfo('tok')).rejects.toMatchObject({ status: 0 })
    vi.unstubAllGlobals()
  })

  it('streamPublicShareChat posts without auth and captures conversation header', async () => {
    const cb = { onChunk: vi.fn(), onError: vi.fn(), onClose: vi.fn(), onConversationId: vi.fn() }
    streamPublicShareChat('tok-1', { message: '你好' }, cb)

    expect(lastUrl()).toContain('/api/v1/public/shares/tok-1/chat')
    const init = lastInit()
    expect(init.method).toBe('POST')
    expect(init.headers.Authorization).toBeUndefined()
    expect(JSON.parse(init.body as string)).toEqual({ message: '你好' })

    await init.onopen(fakeStreamResponse(200, '', { 'X-Conversation-Id': 'conv-9' }))
    expect(cb.onConversationId).toHaveBeenCalledWith('conv-9')

    init.onmessage({ data: JSON.stringify({ type: 'FINAL', content: '你好！', last: true }), event: 'FINAL' })
    expect(cb.onChunk).toHaveBeenCalledWith({ type: 'FINAL', content: '你好！', last: true })
  })

  it('streamPublicShareChat surfaces HTTP errors and stops retrying', async () => {
    const cb = { onChunk: vi.fn(), onError: vi.fn(), onClose: vi.fn() }
    const controller = streamPublicShareChat('tok', { message: 'hi' }, cb)
    const init = lastInit()

    await expect(init.onopen(fakeStreamResponse(429, { code: 429, msg: '访问过于频繁' })))
      .rejects.toBeInstanceOf(PublicShareHttpError)

    const err = new PublicShareHttpError(429, '访问过于频繁')
    expect(() => init.onerror(err)).toThrow(err)
    expect(cb.onError).toHaveBeenCalledTimes(1)
    expect(controller.signal.aborted).toBe(false)
  })

  it('streamPublicShareChat ignores onerror after abort', () => {
    const cb = { onChunk: vi.fn(), onError: vi.fn(), onClose: vi.fn() }
    const controller = streamPublicShareChat('tok', { message: 'hi' }, cb)
    const init = lastInit()
    controller.abort()

    const err = new Error('aborted')
    expect(() => init.onerror(err)).toThrow(err)
    expect(cb.onError).not.toHaveBeenCalled()
    init.onclose()
    expect(cb.onClose).not.toHaveBeenCalled()
  })
})
