/**
 * 应用对外访问的根地址
 *
 * 部署在子路径下（企业门户里常见：`https://内网地址/lumina/`）时 `window.location.origin` 少了路径这一段，
 * 拼出来的分享链接 / 嵌入地址 / 回调地址 / 跳转会落到门户的根上（404）。路径来自 Vite 的 `base`，
 * 根路径部署时它是 `/`，拼出来的地址与 `window.location.origin` 完全一样。
 */
const BASE = import.meta.env.BASE_URL

/** 子路径前缀，不带末尾的斜杠：根路径部署时是空串 */
export const APP_BASE_PATH = BASE.endsWith('/') ? BASE.slice(0, -1) : BASE

/** 协议 + 主机 + 部署路径（不带末尾的斜杠） */
export function appOrigin(): string {
  return window.location.origin + APP_BASE_PATH
}

/** 站内某个路径的完整地址（`path` 以 `/` 开头） */
export function appUrl(path: string): string {
  return appOrigin() + path
}
