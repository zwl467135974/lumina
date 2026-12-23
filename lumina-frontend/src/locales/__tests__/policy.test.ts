import { describe, it, expect, vi } from 'vitest'
import { createI18n } from 'vue-i18n'
import zhCN from '../zh-CN'
import en from '../en'

/**
 * 用真实的 vue-i18n 编译 policy.* 文案（策略护栏页）
 *
 * 后端枚举（效果 / 匹配方式 / PII 实体 / 扣留状态）每一个都要有文案，否则页面上显示的是类型码；中英文键一致。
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

const policyOf = (source: Record<string, unknown>) => source.policy as Record<string, unknown>

const ENUM_KEYS = [
  'effects.REDACT_INPUT', 'effects.REDACT_OUTPUT', 'effects.SUPPRESS_OUTPUT', 'effects.INTERRUPT_OUTPUT',
  'effectHints.REDACT_INPUT', 'effectHints.REDACT_OUTPUT', 'effectHints.SUPPRESS_OUTPUT', 'effectHints.INTERRUPT_OUTPUT',
  'patternTypes.KEYWORD', 'patternTypes.REGEX', 'patternTypes.PII',
  'pii.PHONE', 'pii.ID_CARD', 'pii.BANK_CARD', 'pii.EMAIL', 'pii.SECRET',
  'withheldStatus.PENDING', 'withheldStatus.APPROVED', 'withheldStatus.REJECTED'
]

describe('policy.* 文案', () => {
  it('中英文键一致', () => {
    expect(flatKeys(policyOf(en)).sort()).toEqual(flatKeys(policyOf(zhCN)).sort())
  })

  it.each(['zh-CN', 'en'] as const)('%s：每条文案都能编译且无告警，带参数的能插值', (locale) => {
    const warn = vi.spyOn(console, 'warn').mockImplementation(() => {})
    const t = translator(locale)

    for (const key of flatKeys(policyOf(zhCN))) {
      expect(() => t(`policy.${key}`, { count: 3, saved: 2, total: 4, name: 'x', reviewer: 1, time: 'now' })).not.toThrow()
    }
    expect(t('policy.draftsSaved', { count: 3 })).toContain('3')
    expect(t('policy.decidedBy', { reviewer: 1, time: 'now' })).toContain('now')

    expect(warn).not.toHaveBeenCalled()
  })

  it.each(['zh-CN', 'en'] as const)('%s：效果 / 匹配方式 / PII 实体 / 扣留状态都有文案', (locale) => {
    const t = translator(locale)
    for (const key of ENUM_KEYS) {
      expect(t(`policy.${key}`), key).not.toBe(`policy.${key}`)
    }
  })
})
