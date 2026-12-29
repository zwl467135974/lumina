/**
 * catch 到的值按 unknown 处理：这几个取值函数代替 `catch (e: any)`
 *
 * `catch (e)` 里的 e 类型是 unknown——直接 `e.message` 编译不过，写成 `e: any` 又把类型检查整个关掉了。
 */

/**
 * 错误说明：Error 取 message，字符串原样，带 message 的普通对象取 message；没有可读的说明时返回空串
 * （调用方写 `errorMessage(e) || t('common.failed')`，空串让兜底文案生效）
 */
export function errorMessage(error: unknown): string {
  if (error instanceof Error) return error.message
  if (typeof error === 'string') return error
  if (typeof error === 'object' && error !== null && 'message' in error) {
    const message = (error as { message?: unknown }).message
    if (typeof message === 'string') return message
  }
  return error == null ? '' : String(error)
}

/** 错误名（如录音被拒的 'NotAllowedError'）；不是 Error 时返回 undefined */
export function errorName(error: unknown): string | undefined {
  return error instanceof Error ? error.name : undefined
}

/** HTTP 错误响应体里的说明（response.data.message）；不是这种形态时返回 undefined */
export function serverMessage(error: unknown): string | undefined {
  const data = (error as { response?: { data?: { message?: unknown } } } | null | undefined)?.response?.data
  return typeof data?.message === 'string' ? data.message : undefined
}
