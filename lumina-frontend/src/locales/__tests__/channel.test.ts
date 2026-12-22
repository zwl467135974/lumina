import { describe, it, expect, vi } from 'vitest'
import { createI18n } from 'vue-i18n'
import zhCN from '../zh-CN'
import en from '../en'

/**
 * 用真实的 vue-i18n 编译 channel.* / binding.* 文案
 *
 * 这两块文案里有大量花括号参数与平台名（im.message.receive_v1 之类），任何一条写坏都会让整页的 t() 抛错；
 * 这里固定住"中英文键一致、每条都能编译、参数能插值、没有多余的编译告警"。
 */
function translator(locale: 'zh-CN' | 'en') {
  const i18n = createI18n({ legacy: false, locale, messages: { 'zh-CN': zhCN, en } })
  return i18n.global.t
}

/** 把嵌套对象摊平成点分键 */
function flatKeys(object: Record<string, unknown>, prefix = ''): string[] {
  return Object.entries(object).flatMap(([key, value]) => {
    const path = prefix ? `${prefix}.${key}` : key
    return value && typeof value === 'object' ? flatKeys(value as Record<string, unknown>, path) : [path]
  })
}

describe('channel.* / binding.* 文案', () => {
  it.each(['channel', 'binding'] as const)('%s：中英文键一致（含嵌套）', (section) => {
    const zh = zhCN[section] as unknown as Record<string, unknown>
    const enSection = en[section] as unknown as Record<string, unknown>
    expect(flatKeys(enSection).sort()).toEqual(flatKeys(zh).sort())
  })

  it.each(['zh-CN', 'en'] as const)('%s：每条文案都能编译且无告警', (locale) => {
    const warn = vi.spyOn(console, 'warn').mockImplementation(() => {})
    const t = translator(locale)

    for (const key of [...flatKeys(zhCN.channel).map(k => `channel.${k}`), ...flatKeys(zhCN.binding).map(k => `binding.${k}`)]) {
      // 带参数的文案给空参数：只为验证语法，不看内容
      expect(() => t(key, { name: 'x', keys: 'x', key: 'x', platform: 'x' })).not.toThrow()
    }

    expect(warn).not.toHaveBeenCalled()
    warn.mockRestore()
  })

  it('凭据提示覆盖三个平台的全部键', () => {
    const hinted = Object.keys(zhCN.channel.secretHints)
    for (const field of ['appSecret', 'appKey', 'corpId', 'agentId', 'token', 'aesKey', 'secret', 'appId', 'verificationToken', 'encryptKey', 'baseUrl']) {
      expect(hinted).toContain(field)
    }
  })

  it('三个平台都有配置步骤，且是按换行分隔的步骤', () => {
    for (const locale of ['zh-CN', 'en'] as const) {
      const t = translator(locale)
      for (const platform of ['Dingtalk', 'Wecom', 'Feishu']) {
        const steps = t(`channel.setup${platform}`).split('\n').filter(Boolean)
        expect(steps.length).toBeGreaterThanOrEqual(2)
        expect(steps.join(' ')).not.toContain('{')
      }
    }
  })

  it('带参数的确认 / 提示文案正常插值', () => {
    const t = translator('zh-CN')
    expect(t('channel.rotateCallbackConfirm', { name: '钉钉售后' })).toContain('「钉钉售后」')
    expect(t('channel.secretsEditHint', { keys: 'corpId, secret' })).toContain('corpId, secret')
    expect(t('channel.secretRequired', { key: 'aesKey' })).toContain('aesKey')
    expect(t('binding.sendTo', { platform: '企业微信' })).toContain('企业微信')
  })

  it('菜单与个人中心的入口文案齐全', () => {
    expect(zhCN.menu.channel).toBe('通道')
    expect(en.menu.channel).toBe('Channels')
    expect(zhCN.profile.imBinding).toBeTruthy()
    expect(en.profile.imBinding).toBeTruthy()
  })
})
