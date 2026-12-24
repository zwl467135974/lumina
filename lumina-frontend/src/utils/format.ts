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
