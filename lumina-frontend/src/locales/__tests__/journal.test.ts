import { describe, it, expect, vi } from 'vitest'
import { createI18n } from 'vue-i18n'
import zhCN from '../zh-CN'
import en from '../en'

/**
 * 用真实的 vue-i18n 编译 journal.* 文案
 *
 * 面板里有数字参数（{count} / {no} / {model}…）与带"·"的拼接文案，写坏会让推理链详情页
 * 整块报错；这里固定住"中英文键一致、每条都能编译、参数能插值、没有多余的编译告警"。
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

const journalOf = (source: Record<string, unknown>) => source.journal as Record<string, unknown>

/** 后端会出现的事件类型 / 状态 / 角色：每一项都要有文案，否则页面上显示的是类型码 */
const EXPECTED_ENUM_KEYS = [
  'event.RUN_STARTED', 'event.RUN_RESUMED', 'event.MODEL_INPUT', 'event.MODEL_CALL_FINISHED',
  'event.TOOL_CALL_STARTED', 'event.TOOL_CALL_FINISHED', 'event.TOOL_CALL_FAILED',
  'event.CHECKPOINT', 'event.POLICY_ACTION', 'event.RUN_FINISHED',
  'runStatus.RUNNING', 'runStatus.SUCCESS', 'runStatus.FAILED',
  'kind.INITIAL', 'kind.RESUME',
  'gap.unknown', 'gap.not_started',
  'state.SUCCESS', 'state.ERROR', 'state.INTERRUPTED', 'state.DENIED', 'state.RUNNING',
  'role.SYSTEM', 'role.USER', 'role.ASSISTANT', 'role.TOOL'
]

describe('journal.* 文案', () => {
  it('中英文键一致', () => {
    expect(flatKeys(journalOf(en)).sort()).toEqual(flatKeys(journalOf(zhCN)).sort())
  })

  it.each(['zh-CN', 'en'] as const)('%s：每条文案都能编译且无告警，带参数的能插值', (locale) => {
    const warn = vi.spyOn(console, 'warn').mockImplementation(() => {})
    const t = translator(locale)

    for (const key of flatKeys(journalOf(zhCN))) {
      expect(() => t(`journal.${key}`, { count: 3, no: 2, keep: 1, model: 4, tool: 5, input: 10, output: 20, seq: 6, shown: 100, total: 200 }))
        .not.toThrow()
    }
    expect(t('journal.run', { no: 2 })).toContain('2')
    expect(t('journal.gapsTitle', { count: 3 })).toContain('3')
    expect(t('journal.calls', { model: 4, tool: 5 })).toContain('4')
    expect(t('journal.calls', { model: 4, tool: 5 })).toContain('5')
    expect(t('journal.payloadTruncated', { shown: 100, total: 200 })).toContain('200')

    expect(warn).not.toHaveBeenCalled()
  })

  it.each(['zh-CN', 'en'] as const)('%s：事件类型 / 状态 / 角色 / 缺口都有文案', (locale) => {
    const t = translator(locale)
    for (const key of EXPECTED_ENUM_KEYS) {
      expect(t(`journal.${key}`), key).not.toBe(`journal.${key}`)
    }
  })
})
