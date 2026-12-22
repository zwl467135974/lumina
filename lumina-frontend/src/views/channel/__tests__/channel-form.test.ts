import { describe, it, expect } from 'vitest'
import {
  SECRET_FIELDS, SESSION_MODES, buildCreatePayload, buildUpdatePayload, callbackUrl, collectSecrets,
  emptyChannelForm, formFromChannel, missingSecretKeys, resetSecretFields, secretsTouched, setupSteps,
  type ChannelFormState
} from '../channel-form'
import type { InboundChannelVO } from '@/api/modules/channel'

describe('channel-form：凭据字段契约', () => {
  it('各平台的必填 / 选填键与后端适配器一致', () => {
    const keys = (type: 'DINGTALK' | 'WECOM' | 'FEISHU', required: boolean) =>
      SECRET_FIELDS[type].filter(field => field.required === required).map(field => field.key)

    expect(keys('DINGTALK', true)).toEqual(['appSecret'])
    expect(keys('DINGTALK', false)).toEqual(['appKey'])
    expect(keys('WECOM', true)).toEqual(['corpId', 'agentId', 'token', 'aesKey', 'secret'])
    expect(keys('WECOM', false)).toEqual([])
    expect(keys('FEISHU', true)).toEqual(['appId', 'appSecret', 'verificationToken'])
    expect(keys('FEISHU', false)).toEqual(['encryptKey', 'baseUrl'])
  })

  it('同一平台内键名不重复', () => {
    for (const fields of Object.values(SECRET_FIELDS)) {
      const names = fields.map(field => field.key)
      expect(new Set(names).size).toBe(names.length)
    }
  })

  it('会话模式与后端归一化口径一致', () => {
    expect(SESSION_MODES).toEqual(['PLAN', 'BUILD', 'YOLO'])
  })
})

describe('channel-form：表单状态', () => {
  it('空表单默认钉钉 + PLAN + 30 分钟 + 启用 + 不允许匿名', () => {
    const form = emptyChannelForm()
    expect(form).toMatchObject({
      channelType: 'DINGTALK', sessionMode: 'PLAN', sessionTimeoutMinutes: 30, enabled: true, allowUnbound: false
    })
    expect(form.agentId).toBeUndefined()
    expect(form.secrets).toEqual({})
    expect(emptyChannelForm('FEISHU').channelType).toBe('FEISHU')
  })

  it('编辑态从通道数据填表，但不碰凭据（后端也不返回）', () => {
    const channel: InboundChannelVO = {
      id: 5, name: '钉钉售后', channelType: 'WECOM', agentId: 100, secretKeys: ['corpId', 'secret'],
      allowUnbound: 1, sessionMode: 'BUILD', sessionTimeoutMinutes: 120, welcomeMessage: '欢迎', remark: '试用',
      enabled: 0, callbackPath: '/api/v1/public/channels/WECOM/tok'
    }

    const form = formFromChannel(channel)

    expect(form).toMatchObject({
      name: '钉钉售后', channelType: 'WECOM', agentId: 100, allowUnbound: true, sessionMode: 'BUILD',
      sessionTimeoutMinutes: 120, welcomeMessage: '欢迎', remark: '试用', enabled: false
    })
    expect(form.secrets).toEqual({})
  })

  it('切换平台清空上一家的凭据', () => {
    const form = emptyChannelForm()
    form.secrets.appSecret = 'sec_0123456789abcdefghijklmnopqrstuv'
    form.channelType = 'WECOM'
    resetSecretFields(form)
    expect(form.secrets).toEqual({})
  })
})

describe('channel-form：凭据收集', () => {
  it('去首尾空白、丢掉留空的选填项、保留留空的必填项', () => {
    const form = emptyChannelForm('DINGTALK')
    form.secrets = { appSecret: '  sec_0123456789abcdefghijklmnopqrstuv  ', appKey: '   ' }

    expect(collectSecrets(form)).toEqual({ appSecret: 'sec_0123456789abcdefghijklmnopqrstuv' })

    form.secrets = { appKey: ' ding123 ' }
    expect(collectSecrets(form)).toEqual({ appSecret: '', appKey: 'ding123' })
    expect(missingSecretKeys(form)).toEqual(['appSecret'])
  })

  it('只看当前平台的字段', () => {
    const form = emptyChannelForm('FEISHU')
    form.secrets = { appId: 'cli_1', appSecret: 's', verificationToken: 'v', appKey: 'ignore-me' }

    expect(collectSecrets(form)).toEqual({ appId: 'cli_1', appSecret: 's', verificationToken: 'v' })
    expect(missingSecretKeys(form)).toEqual([])
    expect(secretsTouched(form)).toBe(true)
    expect(secretsTouched(emptyChannelForm('FEISHU'))).toBe(false)
  })
})

describe('channel-form：DTO', () => {
  it('创建：没选 Agent 返回 null；否则带整理后的全部字段', () => {
    const form = emptyChannelForm('WECOM')
    expect(buildCreatePayload(form)).toBeNull()

    Object.assign(form, {
      name: ' 企微客服 ', agentId: 7, allowUnbound: true, sessionMode: 'BUILD', sessionTimeoutMinutes: 45,
      welcomeMessage: '  ', remark: ' 试用 ', enabled: false
    })
    form.secrets = { corpId: 'ww1', agentId: '1000002', token: 't', aesKey: 'k'.repeat(43), secret: 's' }

    expect(buildCreatePayload(form)).toEqual({
      name: '企微客服', channelType: 'WECOM', agentId: 7,
      secrets: { corpId: 'ww1', agentId: '1000002', token: 't', aesKey: 'k'.repeat(43), secret: 's' },
      allowUnbound: true, sessionMode: 'BUILD', sessionTimeoutMinutes: 45,
      welcomeMessage: undefined, remark: '试用', enabled: false
    })
  })

  it('更新：凭据一个没填就不带 secrets；动了就整体替换', () => {
    const form: ChannelFormState = { ...emptyChannelForm('DINGTALK'), name: '钉钉售后', agentId: 5, welcomeMessage: '欢迎' }

    expect(buildUpdatePayload(form)).not.toBeNull()
    expect(buildUpdatePayload(form)!.secrets).toBeUndefined()
    // 欢迎语为空字符串也要带：清空欢迎语是合法修改
    expect(buildUpdatePayload({ ...form, welcomeMessage: '' })!.welcomeMessage).toBe('')

    form.secrets.appKey = 'ding123'
    expect(buildUpdatePayload(form)!.secrets).toEqual({ appSecret: '', appKey: 'ding123' })
  })
})

describe('channel-form：展示辅助', () => {
  it('回调地址 = 站点 origin + 相对路径', () => {
    expect(callbackUrl('/api/v1/public/channels/WECOM/tok_abc', 'https://lumina.example.com'))
      .toBe('https://lumina.example.com/api/v1/public/channels/WECOM/tok_abc')
    expect(callbackUrl(undefined, 'https://lumina.example.com')).toBe('')
  })

  it('平台配置步骤按换行拆成列表，去掉空行', () => {
    expect(setupSteps(' 第一步 \n\n 第二步 ')).toEqual(['第一步', '第二步'])
    expect(setupSteps('')).toEqual([])
  })
})
