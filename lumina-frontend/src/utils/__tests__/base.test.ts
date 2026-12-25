import { describe, expect, it } from 'vitest'
import { APP_BASE_PATH, appOrigin, appUrl } from '../base'

/**
 * vitest 跑在 Vite 的默认配置下：base 是 `/`，所以这里只能验"根路径部署时与 window.location.origin 完全一样"。
 * 子路径的行为由构建验证：`VITE_BASE_PATH=/lumina/ vite build` 之后看 index.html 里的资源前缀与 router 的 base。
 */
describe('应用根地址', () => {
  it('根路径部署：前缀是空串，地址就是 origin + 路径', () => {
    expect(APP_BASE_PATH).toBe('')
    expect(appOrigin()).toBe(window.location.origin)
    expect(appUrl('/login')).toBe(`${window.location.origin}/login`)
  })
})
