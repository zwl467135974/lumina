import { describe, it, expect, vi } from 'vitest'
import { createI18n } from 'vue-i18n'
import zhCN from '../zh-CN'
import en from '../en'

/**
 * 用真实的 vue-i18n 编译 evalGate.* 文案（评测门禁页）
 *
 * 中英文键一致；每条文案可编译且无告警，带参数的能插值。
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

const evalGateOf = (source: Record<string, unknown>) => source.evalGate as Record<string, unknown>

describe('evalGate.* 文案', () => {
  it('中英文键一致', () => {
    expect(flatKeys(evalGateOf(en)).sort()).toEqual(flatKeys(evalGateOf(zhCN)).sort())
  })

  it.each(['zh-CN', 'en'] as const)('%s：每条文案都能编译且无告警，带参数的能插值', (locale) => {
    const warn = vi.spyOn(console, 'warn').mockImplementation(() => {})
    const t = translator(locale)

    for (const key of flatKeys(evalGateOf(zhCN))) {
      expect(() => t(`evalGate.${key}`, { name: 'x', sampled: 2, skipped: 1, failed: 0, caseId: 'trace-abcd', caseCount: 3 })).not.toThrow()
    }
    expect(t('evalGate.sampleSummary', { sampled: 2, skipped: 1, failed: 0 })).toContain('2')
    expect(t('evalGate.toDatasetDone', { caseId: 'trace-abcd', caseCount: 3 })).toContain('trace-abcd')

    expect(warn).not.toHaveBeenCalled()
  })
})
