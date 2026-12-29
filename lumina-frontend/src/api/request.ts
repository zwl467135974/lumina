/**
 * Axios 请求封装
 */
import axios, { type AxiosInstance, type AxiosRequestConfig, type AxiosResponse, type AxiosError, type InternalAxiosRequestConfig } from 'axios'
import { ElMessage } from 'element-plus'
import { appUrl, getToken, removeToken } from '@/utils'
import { t } from '@/utils/i18n'
import { normalizeDateTimes } from '@/utils/format'
import type { R } from '@/types/api'

// 创建 Axios 实例
const service: AxiosInstance = axios.create({
  baseURL: import.meta.env.VITE_API_BASE_URL,
  timeout: 30000,
  headers: {
    'Content-Type': 'application/json;charset=UTF-8'
  }
})

// 请求拦截器
service.interceptors.request.use(
  (config: InternalAxiosRequestConfig) => {
    // 从 localStorage 获取 token
    const token = getToken()
    if (token && config.headers) {
      config.headers['Authorization'] = `Bearer ${token}`
    }
    return config
  },
  (error: AxiosError) => {
    return Promise.reject(error)
  }
)

// 响应拦截器
service.interceptors.response.use(
  async (response: AxiosResponse<R<unknown>>) => {
    let res = response.data
    if (response.config.responseType === 'blob') {
      // 下载接口成功时回文件，没有统一 R 结构：放行给调用方。
      // 出错时后端仍回统一响应体（JSON），只是被包成了 Blob——认出来按业务错误处理，
      // 否则调用方会把错误 JSON 当文件存下来
      const errorBody = await readJsonBlob(response.data)
      if (!errorBody) {
        return response
      }
      res = errorBody as R<unknown>
    }
    // 接口回的 LocalDateTime 是 ISO 格式（带 T）：进页面前统一成 YYYY-MM-DD HH:mm:ss
    normalizeDateTimes(res)

    // 统一响应格式处理
    if (res.code === 200) {
      // 拦截器剥离 AxiosResponse 外壳，直接返回 R；类型用断言对齐
      return res as unknown as AxiosResponse
    } else {
      // 业务错误处理
      ElMessage.error(res.msg || t('common.requestFailed'))

      // 401 未授权，跳转登录
      if (res.code === 401) {
        removeToken()
        window.location.href = appUrl('/login')
      }

      return Promise.reject(new Error(res.msg || t('common.requestFailed')))
    }
  },
  async (error: AxiosError) => {
    // HTTP 错误处理
    if (error.response) {
      // 下载请求的错误体同样是 Blob：读出服务端说明再翻译，否则只能按状态码给笼统提示
      const body = (await readJsonBlob(error.response.data)) ?? (error.response.data as ErrorBody | undefined)
      const outcome = resolveHttpError(error.response.status, body)
      ElMessage.error(outcome.message)
      if (outcome.logout) {
        removeToken()
        window.location.href = appUrl('/login')
      }
    } else {
      ElMessage.error(t('common.networkError'))
    }
    return Promise.reject(error)
  }
)

/** 后端统一响应体里与提示相关的字段 */
export interface ErrorBody {
  code?: number
  errCode?: number
  msg?: string
}

/**
 * 下载请求（responseType=blob）拿到的是不是统一响应体的 JSON：是则读出内容，否则 null
 *
 * 后端的业务异常、权限拒绝都按统一响应体返回。下载请求带上 responseType=blob 后，
 * 这段 JSON 在前端只是一个 Blob，不读出来就无从判断"这次下载其实失败了"。
 * 只认带数字 code 的对象：下载接口正常返回的 JSON 数据（数组、无 code 的对象）不算错误体。
 */
export async function readJsonBlob(data: unknown): Promise<ErrorBody | null> {
  if (!(data instanceof Blob) || !/json/i.test(data.type)) {
    return null
  }
  try {
    const parsed = JSON.parse(await data.text())
    return parsed && typeof parsed === 'object' && typeof parsed.code === 'number' ? (parsed as ErrorBody) : null
  } catch {
    return null
  }
}

export interface HttpErrorOutcome {
  /** 给用户看的提示 */
  message: string
  /** 是否清除本地登录态并跳转登录页 */
  logout: boolean
}

/** 按状态码给笼统提示时用的语言键；文案在语言包 error.http.* */
const HTTP_MESSAGE_KEYS: Record<number, string> = {
  400: 'error.http.400',
  401: 'error.http.401',
  403: 'error.http.403',
  404: 'error.http.404',
  409: 'error.http.409',
  429: 'error.http.429',
  500: 'error.http.500'
}

/**
 * 把 HTTP 错误翻译成用户提示，并判断是否属于登录已失效
 *
 * - 502 / 503 / 504：服务或撤销状态存储不可用。**不是**登录失效——不能清 Token、不能跳登录页，
 *   否则 Redis 抖动一下全体用户都会被踢出
 * - 401：会话失效 / 账号停用 / 已登出，服务端 msg 说明了具体原因，优先展示它
 * - 403 / 409 等：服务端 msg 更具体（租户已禁用、请求正在处理中），有就用
 */
export function resolveHttpError(status: number | undefined, body: ErrorBody | null | undefined): HttpErrorOutcome {
  if (status === undefined) {
    return { message: t('common.networkError'), logout: false }
  }
  const serverMessage = typeof body?.msg === 'string' && body.msg.trim() ? body.msg.trim() : ''
  if (status === 502 || status === 503 || status === 504) {
    return { message: serverMessage || t('error.serviceUnavailable'), logout: false }
  }
  if (status === 401) {
    return { message: serverMessage || t(HTTP_MESSAGE_KEYS[401]), logout: true }
  }
  const key = HTTP_MESSAGE_KEYS[status]
  return { message: serverMessage || (key ? t(key) : t('error.requestFailedRetry')), logout: false }
}

/**
 * HTTP 请求封装
 *
 * 响应拦截器已剥离 AxiosResponse 外壳，直接返回后端统一响应体 R<T>。
 * 调用方用泛型 T 约定回包形态（如 request.get<R<AgentVO>>(…));不写泛型时回包是 unknown，
 * 取字段前要先断言——不要为了省事默认成 any。
 */
const http = {
  get<T = unknown>(url: string, config?: AxiosRequestConfig): Promise<T> {
    return service.get(url, config) as unknown as Promise<T>
  },
  post<T = unknown>(url: string, data?: unknown, config?: AxiosRequestConfig): Promise<T> {
    return service.post(url, data, config) as unknown as Promise<T>
  },
  put<T = unknown>(url: string, data?: unknown, config?: AxiosRequestConfig): Promise<T> {
    return service.put(url, data, config) as unknown as Promise<T>
  },
  delete<T = unknown>(url: string, config?: AxiosRequestConfig): Promise<T> {
    return service.delete(url, config) as unknown as Promise<T>
  }
}

export default http
