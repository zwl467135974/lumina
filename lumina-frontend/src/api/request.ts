/**
 * Axios 请求封装
 */
import axios, { type AxiosInstance, type AxiosRequestConfig, type AxiosResponse, type AxiosError, type InternalAxiosRequestConfig } from 'axios'
import { ElMessage } from 'element-plus'
import { getToken, removeToken } from '@/utils'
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
  (response: AxiosResponse<R<any>>) => {
    // blob 响应（文件下载）无统一 R 结构，直接放行由调用方处理
    if (response.config.responseType === 'blob') {
      return response
    }

    const res = response.data

    // 统一响应格式处理
    if (res.code === 200) {
      // 拦截器剥离 AxiosResponse 外壳，直接返回 R；类型用断言对齐
      return res as unknown as AxiosResponse
    } else {
      // 业务错误处理
      ElMessage.error(res.msg || '请求失败')

      // 401 未授权，跳转登录
      if (res.code === 401) {
        removeToken()
        window.location.href = '/login'
      }

      return Promise.reject(new Error(res.msg || '请求失败'))
    }
  },
  (error: AxiosError) => {
    // HTTP 错误处理
    if (error.response) {
      const outcome = resolveHttpError(error.response.status, error.response.data as ErrorBody | undefined)
      ElMessage.error(outcome.message)
      if (outcome.logout) {
        removeToken()
        window.location.href = '/login'
      }
    } else {
      ElMessage.error('网络连接失败')
    }
    return Promise.reject(error)
  }
)

/** 后端统一响应体里与提示相关的字段 */
interface ErrorBody {
  code?: number
  errCode?: number
  msg?: string
}

export interface HttpErrorOutcome {
  /** 给用户看的提示 */
  message: string
  /** 是否清除本地登录态并跳转登录页 */
  logout: boolean
}

const DEFAULT_MESSAGES: Record<number, string> = {
  400: '请求参数错误',
  401: '未授权，请重新登录',
  403: '拒绝访问',
  404: '请求的资源不存在',
  409: '请求冲突，请刷新后重试',
  429: '请求过于频繁，请稍后重试',
  500: '服务器内部错误'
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
    return { message: '网络连接失败', logout: false }
  }
  const serverMessage = typeof body?.msg === 'string' && body.msg.trim() ? body.msg.trim() : ''
  if (status === 502 || status === 503 || status === 504) {
    return { message: serverMessage || '服务暂不可用，请稍后重试', logout: false }
  }
  if (status === 401) {
    return { message: serverMessage || DEFAULT_MESSAGES[401], logout: true }
  }
  return { message: serverMessage || DEFAULT_MESSAGES[status] || '请求失败，请稍后重试', logout: false }
}

/**
 * HTTP 请求封装
 *
 * 响应拦截器已剥离 AxiosResponse 外壳，直接返回后端统一响应体 R<T>。
 * 这里通过泛型 T 对齐类型：调用方约定 T 为 R<X>（如 request.get<R<AgentVO>>），
 * 避免 axios 默认 AxiosResponse 包装导致的类型错位。
 */
const http = {
  get<T = any>(url: string, config?: AxiosRequestConfig): Promise<T> {
    return service.get(url, config) as unknown as Promise<T>
  },
  post<T = any>(url: string, data?: any, config?: AxiosRequestConfig): Promise<T> {
    return service.post(url, data, config) as unknown as Promise<T>
  },
  put<T = any>(url: string, data?: any, config?: AxiosRequestConfig): Promise<T> {
    return service.put(url, data, config) as unknown as Promise<T>
  },
  delete<T = any>(url: string, config?: AxiosRequestConfig): Promise<T> {
    return service.delete(url, config) as unknown as Promise<T>
  }
}

export default http
