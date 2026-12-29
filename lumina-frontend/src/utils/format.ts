/**
 * 格式化工具
 */
import dayjs from 'dayjs'

/**
 * 格式化日期
 */
export function formatDate(
  date: string | Date,
  format: string = 'YYYY-MM-DD HH:mm:ss'
): string {
  return dayjs(date).format(format)
}

/** 接口回的 LocalDateTime：没有时区的 ISO 本地时间（2026-12-23T18:10:02，可能带小数秒） */
const ISO_LOCAL_DATE_TIME = /^(\d{4}-\d{2}-\d{2})T(\d{2}:\d{2})(?::(\d{2}))?(?:\.\d{1,9})?$/

/**
 * 把接口数据里的 ISO 本地时间统一成 YYYY-MM-DD HH:mm:ss（原地改写）
 *
 * 后端 JacksonConfig 配的 yyyy-MM-dd HH:mm:ss 没有生效：Spring 的 Jackson2ObjectMapperBuilder 已经把 JavaTimeModule
 * 当"知名模块"注册过，JacksonConfig 再注册一次同类型模块会被 Jackson 跳过——接口实际回的是 2026-12-23T18:10:02。
 * 各页面各自 replace('T', ' ') 各改各的，没改的列表里就一直带着一个 T；这里在 axios 响应拦截器里统一转一次。
 * 只认没有时区的 ISO 本地时间（Jackson 对 LocalDateTime 的输出），带 Z / 偏移量的原样保留。
 */
export function normalizeDateTimes(value: unknown, depth = 0): void {
  // JSON 解析出来的数据不会太深；上限只是防御
  if (depth > 32 || value === null || typeof value !== 'object') return
  if (Array.isArray(value)) {
    value.forEach((item, index) => {
      if (typeof item === 'string') value[index] = toDateTimeText(item)
      else normalizeDateTimes(item, depth + 1)
    })
    return
  }
  const record = value as Record<string, unknown>
  for (const key of Object.keys(record)) {
    const item = record[key]
    if (typeof item === 'string') record[key] = toDateTimeText(item)
    else normalizeDateTimes(item, depth + 1)
  }
}

/** ISO 本地时间 → YYYY-MM-DD HH:mm:ss；不是这种格式就原样返回 */
function toDateTimeText(text: string): string {
  const match = ISO_LOCAL_DATE_TIME.exec(text)
  return match ? `${match[1]} ${match[2]}:${match[3] ?? '00'}` : text
}

/**
 * 格式化文件大小
 */
export function formatFileSize(bytes: number): string {
  if (bytes === 0) return '0 B'
  const k = 1024
  const sizes = ['B', 'KB', 'MB', 'GB', 'TB']
  const i = Math.floor(Math.log(bytes) / Math.log(k))
  return Math.round((bytes / Math.pow(k, i)) * 100) / 100 + ' ' + sizes[i]
}

/**
 * 格式化数字（千分位）
 */
export function formatNumber(num: number): string {
  return num.toString().replace(/\B(?=(\d{3})+(?!\d))/g, ',')
}

/**
 * 格式化耗时（毫秒）：10 秒以内给毫秒，一小时内给一位小数的秒，更长给「时 分」
 *
 * 执行中的耗时是持续增长的，执行几分钟后一长串毫秒读不出来
 */
export function formatDuration(ms: number): string {
  if (ms < 10_000) return `${ms}ms`
  if (ms < 3_600_000) return `${(ms / 1000).toFixed(1)}s`
  const totalMinutes = Math.floor(ms / 60_000)
  return `${Math.floor(totalMinutes / 60)}h ${String(totalMinutes % 60).padStart(2, '0')}m`
}

/**
 * 把文本转义成可以放进 HTML 的字符串
 *
 * 只用于"框架不会替你转义"的地方：ECharts 的 tooltip 是按 HTML 插进去的，formatter 里拼了用户起的名字
 * （评测集里的分类名）就是一个存储型 XSS。Vue 模板里的 {{ }} 自己会转义，不要再套一层（名字里的 & 会显示成 &amp;）
 */
export function escapeHtml(text: string): string {
  return text
    .replace(/&/g, '&amp;')
    .replace(/</g, '&lt;')
    .replace(/>/g, '&gt;')
    .replace(/"/g, '&quot;')
    .replace(/'/g, '&#39;')
}
