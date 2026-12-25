/**
 * 复制文本到剪贴板；成功返回 true，失败（或浏览器不允许）返回 false
 *
 * `navigator.clipboard` 只在安全上下文（HTTPS / localhost）里有——企业内网常用纯 HTTP 部署，那里它是 undefined。
 * 这种情况退回到隐藏的 textarea + `document.execCommand('copy')`（已废弃，但内网环境里的浏览器都还支持）。
 */
export async function copyText(text: string): Promise<boolean> {
  if (navigator.clipboard?.writeText) {
    try {
      await navigator.clipboard.writeText(text)
      return true
    } catch {
      // 权限被拒、文档没有焦点等：走下面的兜底
    }
  }
  return legacyCopy(text)
}

function legacyCopy(text: string): boolean {
  const focused = document.activeElement instanceof HTMLElement ? document.activeElement : null
  const textarea = document.createElement('textarea')
  textarea.value = text
  textarea.setAttribute('readonly', '')
  textarea.style.position = 'fixed'
  textarea.style.top = '-9999px'
  document.body.appendChild(textarea)
  try {
    textarea.select()
    textarea.setSelectionRange(0, text.length)
    return document.execCommand('copy')
  } catch {
    return false
  } finally {
    document.body.removeChild(textarea)
    focused?.focus()
  }
}
