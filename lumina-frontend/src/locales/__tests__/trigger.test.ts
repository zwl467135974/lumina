import { describe, it, expect, vi } from 'vitest'
import { createI18n } from 'vue-i18n'
import zhCN from '../zh-CN'
import en from '../en'

/**
 * 用真实的 vue-i18n 编译 trigger.* 文案
 *
 * 报文模板的提示里要原样显示 {{payload}} 这类占位符，而花括号在 vue-i18n 里是插值语法，
 * 写法上必须用字面量插值 {'{{payload}}'} 转义；这里固定住"能编译、渲染出来还是双花括号"。
 */
function translator(locale: 'zh-CN' | 'en') {
  const i18n = createI18n({ legacy: false, locale, messages: { 'zh-CN': zhCN, en } })
  return i18n.global.t
}

describe('trigger.* 文案', () => {
  it('中英文键一致', () => {
    expect(Object.keys(en.trigger).sort()).toEqual(Object.keys(zhCN.trigger).sort())
  })

  it.each(['zh-CN', 'en'] as const)('%s：每条文案都能编译', (locale) => {
    const warn = vi.spyOn(console, 'warn').mockImplementation(() => {})
    const t = translator(locale)

    for (const key of Object.keys(zhCN.trigger)) {
      expect(() => t(`trigger.${key}`)).not.toThrow()
    }

    expect(warn).not.toHaveBeenCalled()
    warn.mockRestore()
  })

  it('占位符提示里的双花括号原样显示', () => {
    for (const locale of ['zh-CN', 'en'] as const) {
      const tip = translator(locale)('trigger.payloadTemplateTip')
      expect(tip).toContain('{{payload}}')
      expect(tip).toContain('{{payload.a.b[0]}}')
      expect(tip).toContain('{{header.X-Event}}')
      expect(tip).toContain('{{timestamp}}')
      // 转义用的引号不能漏出来
      expect(tip).not.toContain("{'")
      expect(tip).not.toContain("'}")

      const placeholder = translator(locale)('trigger.payloadTemplatePlaceholder')
      expect(placeholder).toContain('{{payload.event}}')
      expect(placeholder).toContain('{{header.X-Event}}')
    }
  })

  it('带参数的确认文案正常插值', () => {
    const t = translator('zh-CN')
    expect(t('trigger.rotateSecretConfirm', { name: 'deploy-hook' })).toContain('"deploy-hook"')
    expect(t('trigger.deleteConfirm', { name: 'daily' })).toContain('"daily"')
  })
})
