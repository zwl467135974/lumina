/**
 * 公开分享访问 API（匿名，凭分享 token）
 *
 * <p>不使用带登录拦截器的 axios 实例：公开页没有登录态，401/登录跳转逻辑不适用；
 * 所有错误以 PublicShareHttpError 返回给页面展示（链接失效/停用/过期/限频）。
 */
import { fetchEventSource } from '@microsoft/fetch-event-source'
import { t } from '@/utils/i18n'

export interface PublicShareInfo {
  name: string
  welcomeMessage?: string
  agentName: string
  agentDescription?: string
}

export interface PublicShareChunk {
  type: string
  content: string
  last?: boolean
}

export interface PublicShareStreamCallbacks {
  onConversationId?: (conversationId: string) => void
  onChunk: (chunk: PublicShareChunk) => void
  onError?: (err: Error) => void
  onClose?: () => void
}

export class PublicShareHttpError extends Error {
  readonly status: number

  constructor(status: number, message: string) {
    super(message)
    this.name = 'PublicShareHttpError'
    this.status = status
  }
}

const baseURL = () => import.meta.env.VITE_API_BASE_URL || ''

async function readErrorMessage(response: Response): Promise<string> {
  try {
    const text = await response.text()
    if (!text) return t('publicShare.requestFailed', { status: response.status })
    try {
      const body = JSON.parse(text) as { msg?: string; message?: string }
      return body.msg || body.message || t('publicShare.requestFailed', { status: response.status })
    } catch {
      return text
    }
  } catch {
    return t('publicShare.requestFailed', { status: response.status })
  }
}

/**
 * 获取公开分享展示信息
 */
export async function getPublicShareInfo(token: string): Promise<PublicShareInfo> {
  let response: Response
  try {
    response = await fetch(`${baseURL()}/api/v1/public/shares/${encodeURIComponent(token)}`, {
      method: 'GET',
      headers: { Accept: 'application/json' }
    })
  } catch {
    throw new PublicShareHttpError(0, t('publicShare.networkError'))
  }
  if (!response.ok) {
    throw new PublicShareHttpError(response.status, await readErrorMessage(response))
  }
  const body = (await response.json()) as { code?: number; msg?: string; data?: PublicShareInfo }
  if (body.code !== 200) {
    throw new PublicShareHttpError(body.code || 500, body.msg || t('common.requestFailed'))
  }
  return body.data as PublicShareInfo
}

/**
 * 公开分享对话（SSE，仅返回 FINAL/ERROR 分片）
 *
 * <p>失败不自动重试（同控制台流式：onerror 一律 throw 终止）；会话 ID 通过响应头
 * X-Conversation-Id 返回，首轮由服务端创建后回调给页面。
 */
export function streamPublicShareChat(
  token: string,
  payload: { message: string; conversationId?: string },
  cb: PublicShareStreamCallbacks
): AbortController {
  const controller = new AbortController()
  fetchEventSource(`${baseURL()}/api/v1/public/shares/${encodeURIComponent(token)}/chat`, {
    method: 'POST',
    signal: controller.signal,
    openWhenHidden: true,
    headers: {
      Accept: 'text/event-stream',
      'Content-Type': 'application/json'
    },
    body: JSON.stringify(payload),
    async onopen(response) {
      if (!response.ok) {
        throw new PublicShareHttpError(response.status, await readErrorMessage(response))
      }
      const conversationId = response.headers.get('X-Conversation-Id')
      if (conversationId) cb.onConversationId?.(conversationId)
    },
    onmessage(ev) {
      let chunk: PublicShareChunk
      try {
        chunk = JSON.parse(ev.data) as PublicShareChunk
      } catch {
        chunk = { type: ev.event || 'CHUNK', content: ev.data, last: false }
      }
      cb.onChunk(chunk)
    },
    onerror(err) {
      if (!controller.signal.aborted) {
        cb.onError?.(err instanceof Error ? err : new Error(String(err)))
      }
      // 必须 throw：避免库按退避重连导致重复执行
      throw err
    },
    onclose() {
      if (!controller.signal.aborted) {
        cb.onClose?.()
      }
    }
  }).catch(() => {
    // onerror 已回调业务层
  })
  return controller
}
