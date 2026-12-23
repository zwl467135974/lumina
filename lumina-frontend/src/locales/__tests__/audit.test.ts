import { describe, it, expect, vi } from 'vitest'
import { createI18n } from 'vue-i18n'
import zhCN from '../zh-CN'
import en from '../en'

/**
 * 用真实的 vue-i18n 编译 system.audit.* 文案
 *
 * 导出提示里带数字参数（{total} / {exported}），写坏会让导出完成后的提示直接抛错；
 * 这里固定住"中英文键一致、每条都能编译、参数能插值、没有多余的编译告警"。
 */
function translator(locale: 'zh-CN' | 'en') {
  const i18n = createI18n({ legacy: false, locale, messages: { 'zh-CN': zhCN, en } })
  return i18n.global.t
}

function flatKeys(object: Record<string, unknown>, prefix = ''): string[] {
  return Object.entries(object).flatMap(([key, value]) => {
    const path = prefix ? `${prefix}.${key}` : key
    return value && typeof value === 'object' ? flatKeys(value as Record<string, unknown>, path) : [path]
  })
}

const auditOf = (source: Record<string, unknown>) => (source.system as Record<string, unknown>).audit as Record<string, unknown>

describe('system.audit.* 文案', () => {
  it('中英文键一致', () => {
    expect(flatKeys(auditOf(en)).sort()).toEqual(flatKeys(auditOf(zhCN)).sort())
  })

  it.each(['zh-CN', 'en'] as const)('%s：每条文案都能编译且无告警，带参数的能插值', (locale) => {
    const warn = vi.spyOn(console, 'warn').mockImplementation(() => {})
    const t = translator(locale)
    const keys = flatKeys(auditOf(zhCN)).map(k => `system.audit.${k}`)

    for (const key of keys) {
      expect(() => t(key, { total: 3, exported: 2 })).not.toThrow()
    }
    expect(t('system.audit.exportDone', { total: 12 })).toContain('12')
    const truncated = t('system.audit.exportTruncated', { total: 250000, exported: 100000 })
    expect(truncated).toContain('250000')
    expect(truncated).toContain('100000')

    expect(warn).not.toHaveBeenCalled()
  })
})
