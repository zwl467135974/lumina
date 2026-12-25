import { describe, it, expect, vi } from 'vitest'
import { createI18n } from 'vue-i18n'
import zhCN from '../zh-CN'
import en from '../en'

/**
 * 用真实的 vue-i18n 编译 cost.* 文案（成本仪表盘 + 推理链页步骤成本）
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

const costOf = (source: Record<string, unknown>) => source.cost as Record<string, unknown>

describe('cost.* 文案', () => {
  it('中英文键一致', () => {
    expect(flatKeys(costOf(en)).sort()).toEqual(flatKeys(costOf(zhCN)).sort())
  })

  it('执行者类型与归因维度各有文案（后端的枚举值直接拼进 key）', () => {
    const actorTypes = costOf(zhCN).actorType as Record<string, string>
    expect(Object.keys(actorTypes).sort()).toEqual(['INTERNAL_LLM', 'MAIN', 'SUB_AGENT', 'TASK_BACKFILL'])
    const dimensions = costOf(zhCN).dimension as Record<string, string>
    expect(Object.keys(dimensions).sort()).toEqual(['agent', 'conversation', 'model', 'subAgent', 'tool'])
  })

  it.each(['zh-CN', 'en'] as const)('%s：每条文案都能编译且无告警，带参数的能插值', (locale) => {
    const warn = vi.spyOn(console, 'warn').mockImplementation(() => {})
    const t = translator(locale)

    for (const key of flatKeys(costOf(zhCN))) {
      expect(() => t(`cost.${key}`, { count: 3, limit: 10, date: '2026-12-25' })).not.toThrow()
    }
    expect(t('cost.unpriced.title', { count: 3 })).toContain('3')
    expect(t('cost.unpriced.fallback', { count: 28 })).toContain('28')
    expect(t('cost.unpriced.default', { count: 2 })).toContain('2')
    expect(t('cost.attributionHint', { limit: 10 })).toContain('10')
    expect(t('cost.ledgerSince', { date: '2026-12-25' })).toContain('2026-12-25')

    expect(warn).not.toHaveBeenCalled()
  })
})
