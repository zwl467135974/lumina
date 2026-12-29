import { describe, it, expect, vi, beforeEach } from 'vitest'
import { nextTick } from 'vue'
import { shallowMount, flushPromises } from '@vue/test-utils'
import type { FormRules } from 'element-plus'
import type { R } from '@/types/api'

vi.mock('vue-i18n', async (importOriginal) => ({
  ...(await importOriginal<typeof import('vue-i18n')>()),
  useI18n: () => ({ t: (key: string, params?: Record<string, unknown>) => params ? `${key}:${JSON.stringify(params)}` : key }) }))

vi.mock('element-plus', () => ({
  ElMessage: { success: vi.fn(), warning: vi.fn(), error: vi.fn(), info: vi.fn() },
  ElMessageBox: { confirm: vi.fn(), alert: vi.fn() }
}))

vi.mock('@/api/modules/channel', () => ({
  listChannels: vi.fn(),
  createChannel: vi.fn(),
  updateChannel: vi.fn(),
  deleteChannel: vi.fn(),
  rotateChannelToken: vi.fn(),
  verifyChannel: vi.fn(),
  listChannelIdentities: vi.fn(),
  unbindChannelIdentity: vi.fn(),
  listChannelConversations: vi.fn()
}))

vi.mock('@/api/modules/agent', () => ({ listAgents: vi.fn() }))

import { ElMessage, ElMessageBox } from 'element-plus'
import {
  listChannels, createChannel, updateChannel, deleteChannel, rotateChannelToken, verifyChannel,
  listChannelIdentities, unbindChannelIdentity, listChannelConversations,
  type ChannelIdentityVO, type InboundChannelVO
} from '@/api/modules/channel'
import { listAgents } from '@/api/modules/agent'
import type { ChannelFormState } from '../channel-form'
import ChannelIndex from '../index.vue'

const ORIGIN = window.location.origin
const CALLBACK_PATH = '/api/v1/public/channels/DINGTALK/tok_abc'

const dingtalkRow: InboundChannelVO = {
  id: 21, name: '钉钉售后', channelType: 'DINGTALK', agentId: 100, agentName: '售后助手',
  callbackPath: CALLBACK_PATH, callbackToken: 'tok_abc', secretKeys: ['appSecret', 'appKey'],
  allowUnbound: 0, sessionMode: 'PLAN', sessionTimeoutMinutes: 30, welcomeMessage: '欢迎',
  enabled: 1, remark: '', createTime: '2026-12-22 09:00:00'
}

const wecomRow: InboundChannelVO = {
  id: 22, name: '企微客服', channelType: 'WECOM', agentId: 100, agentName: '售后助手',
  callbackPath: '/api/v1/public/channels/WECOM/tok_xyz', callbackToken: 'tok_xyz',
  secretKeys: ['corpId', 'agentId', 'token', 'aesKey', 'secret'],
  allowUnbound: 1, sessionMode: 'BUILD', sessionTimeoutMinutes: 60, enabled: 0
}

const identity: ChannelIdentityVO = {
  id: 77, channelId: 21, platformUserId: 'staff-1', platformUserName: '张三', userId: 42, username: 'alice',
  boundAt: '2026-12-22 10:00:00', lastSeenAt: '2026-12-22 10:05:00'
}

function ok<T>(data: T): R<T> {
  return { code: 200, msg: 'ok', data, timestamp: 0 }
}

const stubs = (row: InboundChannelVO) => ({
  PageHeader: true,
  'el-card': { template: '<div><slot /></div>' },
  'el-table': { template: '<div><slot /></div>' },
  'el-table-column': { data: () => ({ row }), template: '<div><slot v-bind="{ row }" /></div>' },
  'el-dropdown': { template: '<div><slot name="dropdown" /></div>' },
  'el-dropdown-menu': { template: '<div><slot /></div>' },
  'el-dropdown-item': { props: ['command'], template: '<div class="stub-item" :data-command="command"><slot /></div>' },
  'el-tag': { template: '<span class="stub-tag"><slot /></span>' },
  'el-button': { template: '<button type="button"><slot /></button>' },
  'el-empty': { template: '<div />' },
  'el-pagination': { template: '<div />' },
  'el-divider': { template: '<div><slot /></div>' },
  'el-switch': { template: '<div />' },
  'el-input-number': { template: '<div />' },
  'el-dialog': {
    props: ['modelValue'],
    template: '<div v-if="modelValue" class="stub-dialog"><slot /><slot name="footer" /></div>'
  },
  'el-form': {
    template: '<form><slot /></form>',
    methods: {
      validate: (done: (valid: boolean) => void) => done(true),
      clearValidate: () => {},
      resetFields: () => {}
    }
  },
  'el-form-item': { template: '<div><slot /></div>' },
  'el-input': {
    props: ['modelValue'],
    emits: ['update:modelValue'],
    template: '<input :value="modelValue" @input="$emit(\'update:modelValue\', $event.target.value)" />'
  },
  'el-select': { template: '<div><slot /></div>' },
  'el-option': { template: '<div />' },
  'el-radio-group': { template: '<div><slot /></div>' },
  'el-radio-button': { template: '<label><slot /></label>' },
  'el-alert': { template: '<div><slot /></div>' },
  'el-icon': { template: '<i><slot /></i>' }
})

/** 视图通过 defineExpose 暴露给测试的交互入口 */
interface ChannelVm {
  formData: ChannelFormState
  callback: { url: string; type: string }
  editing: boolean
  formDialogVisible: boolean
  callbackDialogVisible: boolean
  identitiesVisible: boolean
  conversationsVisible: boolean
  formRules: FormRules
  identities: ChannelIdentityVO[]
  handleCreate: () => void
  handleEdit: (row: InboundChannelVO) => void
  onTypeChange: () => void
  handleSubmit: () => Promise<void>
  handleRowCommand: (cmd: string, row: InboundChannelVO) => Promise<void>
  handleCopy: (row: InboundChannelVO) => void
  handleUnbind: (row: ChannelIdentityVO) => Promise<void>
  clearCallback: () => void
}

function mountPage(row: InboundChannelVO = dingtalkRow) {
  const wrapper = shallowMount(ChannelIndex, {
    global: { stubs: stubs(row), directives: { loading: {} }, renderStubDefaultSlot: true }
  })
  return { wrapper, vm: wrapper.vm as unknown as ChannelVm }
}

const writeText = vi.fn().mockResolvedValue(undefined)

describe('通道页', () => {
  beforeEach(() => {
    vi.clearAllMocks()
    writeText.mockResolvedValue(undefined)
    Object.defineProperty(navigator, 'clipboard', { value: { writeText }, configurable: true })
    vi.mocked(listChannels).mockResolvedValue(ok({ list: [dingtalkRow, wecomRow], total: 2, pageNum: 1, pageSize: 20, pages: 1 }))
    vi.mocked(listAgents).mockResolvedValue(ok({ list: [], total: 0, pageNum: 1, pageSize: 100, pages: 0 }))
    vi.mocked(ElMessageBox.confirm).mockResolvedValue('confirm' as never)
    vi.mocked(ElMessageBox.alert).mockResolvedValue('confirm' as never)
  })

  it('挂载时加载通道与 Agent 列表', async () => {
    mountPage()
    await flushPromises()

    expect(listChannels).toHaveBeenCalledWith({ pageNum: 1, pageSize: 20 })
    expect(listAgents).toHaveBeenCalled()
  })

  it('回调地址列拼上站点 origin', async () => {
    const { wrapper } = mountPage()
    await flushPromises()

    expect(wrapper.text()).toContain(`${ORIGIN}${CALLBACK_PATH}`)
  })

  it('新建：空表单、非编辑态；编辑：从通道数据填表且不带凭据', async () => {
    const { vm } = mountPage()
    await flushPromises()

    vm.handleCreate()
    expect(vm.editing).toBe(false)
    expect(vm.formData.name).toBe('')
    expect(vm.formData.channelType).toBe('DINGTALK')
    expect(vm.formData.secrets).toEqual({})
    expect(vm.formDialogVisible).toBe(true)

    vm.handleEdit(wecomRow)
    expect(vm.editing).toBe(true)
    expect(vm.formData.name).toBe('企微客服')
    expect(vm.formData.channelType).toBe('WECOM')
    expect(vm.formData.sessionMode).toBe('BUILD')
    expect(vm.formData.allowUnbound).toBe(true)
    expect(vm.formData.enabled).toBe(false)
    expect(vm.formData.secrets).toEqual({})
  })

  it('切换平台清空上一家的凭据', async () => {
    const { vm } = mountPage()
    await flushPromises()

    vm.handleCreate()
    vm.formData.secrets.appSecret = 'sec_0123456789abcdefghijklmnopqrstuv'
    vm.formData.channelType = 'WECOM'
    vm.onTypeChange()

    expect(vm.formData.secrets).toEqual({})
  })

  it('凭据规则只校验当前平台的必填项；编辑态整体留空合法', async () => {
    const { vm } = mountPage()
    await flushPromises()

    vm.handleCreate()
    expect(Object.keys(vm.formRules)).toEqual(expect.arrayContaining(['name', 'agentId', 'secrets.appSecret']))
    expect(vm.formRules['secrets.appKey']).toEqual([])

    vm.formData.channelType = 'WECOM'
    expect(Object.keys(vm.formRules)).toEqual(expect.arrayContaining([
      'secrets.corpId', 'secrets.agentId', 'secrets.token', 'secrets.aesKey', 'secrets.secret'
    ]))
    expect(vm.formRules['secrets.appSecret']).toBeUndefined()

    // 必填项留空：校验器报错
    const rules = vm.formRules['secrets.corpId'] as Array<{ validator: (r: unknown, v: string, cb: (e?: Error) => void) => void }>
    const rule = rules[0]
    let error: Error | undefined
    rule.validator({}, '   ', (e?: Error) => { error = e })
    expect(error?.message).toContain('corpId')

    // 编辑态一个都没填：不报错（保持原凭据）
    vm.handleEdit(wecomRow)
    error = undefined
    rule.validator({}, '', (e?: Error) => { error = e })
    expect(error).toBeUndefined()
  })

  it('创建成功后弹出回调地址对话框并展示该平台的配置步骤', async () => {
    vi.mocked(createChannel).mockResolvedValue(ok({ ...dingtalkRow, id: 30, callbackPath: '/api/v1/public/channels/DINGTALK/newtok' }))
    const { vm } = mountPage()
    await flushPromises()

    vm.handleCreate()
    Object.assign(vm.formData, { name: '钉钉售后', agentId: 100 })
    vm.formData.secrets = { appSecret: '  sec_0123456789abcdefghijklmnopqrstuv  ' }
    await nextTick()
    await vm.handleSubmit()

    expect(createChannel).toHaveBeenCalledWith(expect.objectContaining({
      name: '钉钉售后', channelType: 'DINGTALK', agentId: 100,
      secrets: { appSecret: 'sec_0123456789abcdefghijklmnopqrstuv' }
    }))
    expect(vm.formDialogVisible).toBe(false)
    expect(vm.callbackDialogVisible).toBe(true)
    expect(vm.callback.url).toBe(`${ORIGIN}/api/v1/public/channels/DINGTALK/newtok`)
    expect(vm.callback.type).toBe('DINGTALK')
    expect(ElMessage.success).toHaveBeenCalled()
  })

  it('编辑：没填凭据就不带 secrets；填了但必填不齐时拦下不发请求', async () => {
    const { vm } = mountPage()
    await flushPromises()

    vm.handleEdit(dingtalkRow)
    vm.formData.name = '钉钉售后 2'
    await nextTick()
    await vm.handleSubmit()
    expect(updateChannel).toHaveBeenCalledWith(21, expect.objectContaining({ name: '钉钉售后 2' }))
    expect(vi.mocked(updateChannel).mock.calls[0][1].secrets).toBeUndefined()

    vi.mocked(updateChannel).mockClear()
    vi.mocked(ElMessage.warning).mockClear()
    vm.handleEdit(dingtalkRow)
    vm.formData.secrets = { appKey: 'ding123' }
    await nextTick()
    await vm.handleSubmit()

    expect(ElMessage.warning).toHaveBeenCalled()
    expect(updateChannel).not.toHaveBeenCalled()
  })

  it('验证凭据：结果用对话框展示成功 / 失败', async () => {
    vi.mocked(verifyChannel).mockResolvedValueOnce(ok({ verified: true, detail: '已获取 accessToken' }))
      .mockResolvedValueOnce(ok({ verified: false, detail: '钉钉返回: code=invalidAuthentication' }))
    const { vm } = mountPage()
    await flushPromises()

    await vm.handleRowCommand('verify', dingtalkRow)
    expect(ElMessageBox.alert).toHaveBeenLastCalledWith('已获取 accessToken', 'channel.verifySuccess', expect.anything())

    await vm.handleRowCommand('verify', dingtalkRow)
    expect(ElMessageBox.alert).toHaveBeenLastCalledWith('钉钉返回: code=invalidAuthentication', 'channel.verifyFailed', expect.anything())
  })

  it('轮换地址：确认后更新地址并重新展示回调地址', async () => {
    vi.mocked(rotateChannelToken).mockResolvedValue(ok({ ...dingtalkRow, callbackPath: '/api/v1/public/channels/DINGTALK/rotated' }))
    const { vm } = mountPage()
    await flushPromises()

    await vm.handleRowCommand('rotate', dingtalkRow)

    expect(rotateChannelToken).toHaveBeenCalledWith(21)
    expect(vm.callbackDialogVisible).toBe(true)
    expect(vm.callback.url).toBe(`${ORIGIN}/api/v1/public/channels/DINGTALK/rotated`)

    vi.mocked(ElMessageBox.confirm).mockRejectedValueOnce('cancel' as never)
    vi.mocked(rotateChannelToken).mockClear()
    await vm.handleRowCommand('rotate', dingtalkRow)
    expect(rotateChannelToken).not.toHaveBeenCalled()
  })

  it('启用 / 停用走更新接口，且不携带凭据', async () => {
    const { vm } = mountPage()
    await flushPromises()

    await vm.handleRowCommand('toggle', dingtalkRow)

    expect(updateChannel).toHaveBeenCalledWith(21, expect.objectContaining({
      name: '钉钉售后', agentId: 100, enabled: false, allowUnbound: false, sessionMode: 'PLAN', sessionTimeoutMinutes: 30
    }))
    expect(vi.mocked(updateChannel).mock.calls[0][1].secrets).toBeUndefined()
    expect(ElMessage.success).toHaveBeenCalledWith('channel.disableSuccess')
  })

  it('账号绑定：加载、解绑、重新加载', async () => {
    vi.mocked(listChannelIdentities).mockResolvedValue(ok({ list: [identity], total: 1, pageNum: 1, pageSize: 10, pages: 1 }))
    vi.mocked(unbindChannelIdentity).mockResolvedValue(ok(undefined))
    const { vm } = mountPage()
    await flushPromises()

    await vm.handleRowCommand('identities', dingtalkRow)
    expect(listChannelIdentities).toHaveBeenCalledWith(21, { pageNum: 1, pageSize: 10 })
    expect(vm.identities).toEqual([identity])
    expect(vm.identitiesVisible).toBe(true)

    await vm.handleUnbind(identity)
    expect(ElMessageBox.confirm).toHaveBeenCalled()
    expect(unbindChannelIdentity).toHaveBeenCalledWith(21, 77)
    expect(ElMessage.success).toHaveBeenCalledWith('channel.unbindSuccess')
    expect(listChannelIdentities).toHaveBeenCalledTimes(2)

    // 取消确认：不解绑
    vi.mocked(ElMessageBox.confirm).mockRejectedValueOnce('cancel' as never)
    vi.mocked(unbindChannelIdentity).mockClear()
    await vm.handleUnbind(identity)
    expect(unbindChannelIdentity).not.toHaveBeenCalled()
  })

  it('会话记录：加载分页数据', async () => {
    vi.mocked(listChannelConversations).mockResolvedValue(ok({
      list: [{ id: 1, channelId: 21, platformChatId: 'cid-1', platformUserId: 'staff-1', conversationUuid: 'conv-1', messageCount: 3, lastActiveAt: '2026-12-22 10:00:00' }],
      total: 1, pageNum: 1, pageSize: 10, pages: 1
    }))
    const { vm } = mountPage()
    await flushPromises()

    await vm.handleRowCommand('conversations', dingtalkRow)

    expect(listChannelConversations).toHaveBeenCalledWith(21, { pageNum: 1, pageSize: 10 })
    expect(vm.conversationsVisible).toBe(true)
  })

  it('删除：确认后调用删除并刷新', async () => {
    vi.mocked(deleteChannel).mockResolvedValue(ok(undefined))
    const { vm } = mountPage()
    await flushPromises()

    await vm.handleRowCommand('delete', dingtalkRow)

    expect(deleteChannel).toHaveBeenCalledWith(21)
    expect(ElMessage.success).toHaveBeenCalledWith('common.deleteSuccess')

    vi.mocked(ElMessageBox.confirm).mockRejectedValueOnce('cancel' as never)
    vi.mocked(deleteChannel).mockClear()
    await vm.handleRowCommand('delete', dingtalkRow)
    expect(deleteChannel).not.toHaveBeenCalled()
  })

  it('关闭回调对话框清空地址；复制按钮写剪贴板', async () => {
    const { vm } = mountPage()
    await flushPromises()

    vm.callback.url = `${ORIGIN}${CALLBACK_PATH}`
    vm.clearCallback()
    expect(vm.callback.url).toBe('')

    vm.handleCopy(dingtalkRow)
    await nextTick()
    expect(writeText).toHaveBeenCalledWith(`${ORIGIN}${CALLBACK_PATH}`)
  })
})
