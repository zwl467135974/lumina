import { describe, it, expect, vi } from 'vitest'
import { createI18n } from 'vue-i18n'
import zhCN from '../zh-CN'
import en from '../en'

/**
 * 用真实的 vue-i18n 编译 task.resume.* 文案（续跑对话框）
 *
 * 后端预检给的结论码（reason）每一个都要有对应的不可续跑文案；带参数的文案要能插值；中英文键一致。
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

const resumeOf = (source: Record<string, unknown>) =>
  (source.task as Record<string, unknown>).resume as Record<string, unknown>

/** 后端 TaskResumePreviewVO.reason 里"不可续跑"的结论码 */
const INELIGIBLE_REASONS = [
  'QUEUED', 'RUNNING', 'COMPLETED', 'UNSUPPORTED_STATUS', 'AGENT_UNAVAILABLE', 'NO_JOURNAL', 'JOURNAL_INCOMPLETE', 'default'
]

describe('task.resume.* 文案', () => {
  it('中英文键一致', () => {
    expect(flatKeys(resumeOf(en)).sort()).toEqual(flatKeys(resumeOf(zhCN)).sort())
  })

  it.each(['zh-CN', 'en'] as const)('%s：每条文案都能编译且无告警，带参数的能插值', (locale) => {
    const warn = vi.spyOn(console, 'warn').mockImplementation(() => {})
    const t = translator(locale)

    for (const key of flatKeys(resumeOf(zhCN))) {
      expect(() => t(`task.resume.${key}`, { count: 2, no: 1, status: 'RUNNING' })).not.toThrow()
    }
    expect(t('task.resume.needsAuthorization', { count: 2 })).toContain('2')
    expect(t('task.resume.readyWithLastRun', { no: 1, status: 'RUNNING' })).toContain('1')

    expect(warn).not.toHaveBeenCalled()
  })

  it.each(['zh-CN', 'en'] as const)('%s：每个不可续跑的结论码都有文案', (locale) => {
    const t = translator(locale)
    for (const reason of INELIGIBLE_REASONS) {
      expect(t(`task.resume.ineligible.${reason}`), reason).not.toBe(`task.resume.ineligible.${reason}`)
    }
  })
})
