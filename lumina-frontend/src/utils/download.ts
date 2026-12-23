/**
 * 文件下载工具（Blob 导出的统一入口）
 *
 * 此前"创建 URL → 点击 → 释放"这段在角色包导出、技能导出、TTS 播放各复制了一份；
 * 审计导出（Q3 D1）起统一走这里。
 */

/** 触发浏览器下载一个 Blob */
export function downloadBlob(blob: Blob, filename: string): void {
  const url = URL.createObjectURL(blob)
  const link = document.createElement('a')
  link.href = url
  link.download = filename
  document.body.appendChild(link)
  link.click()
  document.body.removeChild(link)
  URL.revokeObjectURL(url)
}

/**
 * 从响应头 Content-Disposition 里取文件名
 *
 * 同时识别 `filename="x.csv"` 与 RFC 5987 的 `filename*=UTF-8''x.csv`；取不到或解析失败时用兜底值
 */
export function filenameFromDisposition(disposition: string | undefined | null, fallback: string): string {
  if (!disposition) {
    return fallback
  }
  const encoded = /filename\*\s*=\s*(?:[\w-]+'[\w-]*'|"?)([^";]+)"?/i.exec(disposition)
  if (encoded?.[1]) {
    try {
      const decoded = decodeURIComponent(encoded[1].trim())
      if (decoded) {
        return decoded
      }
    } catch {
      // 编码不合法时退到普通 filename
    }
  }
  const plain = /filename\s*=\s*"?([^";]+)"?/i.exec(disposition)
  const name = plain?.[1]?.trim()
  return name || fallback
}

/**
 * 生成带时间戳的导出文件名主体，如 `audit_logs_20261223_101500`
 */
export function exportStamp(date: Date = new Date()): string {
  const pad = (value: number) => String(value).padStart(2, '0')
  return `${date.getFullYear()}${pad(date.getMonth() + 1)}${pad(date.getDate())}_${pad(date.getHours())}${pad(date.getMinutes())}${pad(date.getSeconds())}`
}
