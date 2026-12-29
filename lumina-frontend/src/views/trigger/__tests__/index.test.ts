import { describe, it, expect, vi, beforeEach } from 'vitest'
import { nextTick } from 'vue'
import { shallowMount, flushPromises } from '@vue/test-utils'
import type { FormRules } from 'element-plus'
import type { R } from '@/types/api'

vi.mock('vue-i18n', async (importOriginal) => ({
  ...(await importOriginal<typeof import('vue-i18n')>()),
  useI18n: () => ({ t: (key: string) => key }) }))

vi.mock('element-plus', () => ({
  ElMessage: { success: vi.fn(), warning: vi.fn(), error: vi.fn() },
  ElMessageBox: { confirm: vi.fn() }
}))

vi.mock('@/api/modules/trigger', () => ({
  listTriggers: vi.fn(),
  createTrigger: vi.fn(),
  deleteTrigger: vi.fn(),
  pauseTrigger: vi.fn(),
  resumeTrigger: vi.fn(),
  triggerNow: vi.fn(),
  rotateWebhookSecret: vi.fn(),
  rotateWebhookToken: vi.fn()
}))

vi.mock('@/api/modules/agent', () => ({ listAgents: vi.fn() }))

import { ElMessageBox } from 'element-plus'
import {
  listTriggers, createTrigger, deleteTrigger, rotateWebhookSecret, rotateWebhookToken,
  type AgentTriggerVO, type CreateAgentTriggerDTO
} from '@/api/modules/trigger'
import { listAgents } from '@/api/modules/agent'
import type { TriggerFormState } from '../trigger-form'
import TriggerIndex from '../index.vue'

const ORIGIN = window.location.origin
const WEBHOOK_PATH = '/api/v1/public/webhooks/triggers/tok_abc'

const webhookRow: AgentTriggerVO = {
  id: 11, name: 'deploy-hook', agentId: 100, triggerType: 'WEBHOOK', inputText: '处理这次部署事件',
  misfirePolicy: 'FIRE_ONCE', enabled: 1, failCount: 0,
  webhookPath: WEBHOOK_PATH, webhookToken: 'tok_abc', payloadTemplate: '事件 {{payload.event}}'
}

const cronRow: AgentTriggerVO = {
  id: 12, name: 'daily', agentId: 100, triggerType: 'CRON', cronExpr: '0 0 9 * * *', inputText: '日报',
  misfirePolicy: 'SKIP', enabled: 0, failCount: 0
}

function ok<T>(data: T): R<T> {
  return { code: 200, msg: 'ok', data, timestamp: 0 }
}

/** 表单替身：校验一律通过——规则本身由下面的用例单独断言 */
const stubs = (row: AgentTriggerVO) => ({
  PageHeader: true,
  'el-card': { template: '<div><slot /></div>' },
  'el-table': { template: '<div><slot /></div>' },
  'el-table-column': { data: () => ({ row }), template: '<div><slot v-bind="{ row }" /></div>' },
  'el-dropdown': { template: '<div><slot name="dropdown" /></div>' },
  'el-dropdown-menu': { template: '<div><slot /></div>' },
  'el-dropdown-item': { props: ['command'], template: '<div class="stub-item" :data-command="command"><slot /></div>' },
  'el-tag': { template: '<span class="stub-tag"><slot /></span>' },
  'el-tooltip': { template: '<span><slot /></span>' },
  'el-button': { template: '<button type="button"><slot /></button>' },
  'el-empty': { template: '<div />' },
  'el-pagination': { template: '<div />' },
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
interface TriggerVm {
  formData: TriggerFormState
  credential: { url: string; secret: string }
  credentialDialogVisible: boolean
  formRules: FormRules
  handleCreate: () => void
  onTypeChange: () => void
  handleSubmit: () => Promise<void>
  handleRowCommand: (cmd: string, row: AgentTriggerVO) => Promise<void>
  clearCredential: () => void
}

function mountPage(row: AgentTriggerVO = webhookRow) {
  const wrapper = shallowMount(TriggerIndex, {
    global: { stubs: stubs(row), directives: { loading: {} }, renderStubDefaultSlot: true }
  })
  return { wrapper, vm: wrapper.vm as unknown as TriggerVm }
}

function fillWebhookForm(vm: TriggerVm) {
  Object.assign(vm.formData, {
    name: 'deploy-hook', triggerType: 'WEBHOOK', agentId: 100, inputText: '处理这次部署事件',
    payloadTemplate: ' 事件 {{payload.event}} ', cronExpr: '0 0 9 * * *'
  })
}

const writeText = vi.fn().mockResolvedValue(undefined)

describe('触发器页', () => {
  beforeEach(() => {
    vi.clearAllMocks()
    writeText.mockResolvedValue(undefined)
    Object.defineProperty(navigator, 'clipboard', { value: { writeText }, configurable: true })
    vi.mocked(listTriggers).mockResolvedValue(ok({ list: [webhookRow, cronRow], total: 2, pageNum: 1, pageSize: 20, pages: 1 }))
    vi.mocked(listAgents).mockResolvedValue(ok({ list: [], total: 0, pageNum: 1, pageSize: 100, pages: 0 }))
    vi.mocked(ElMessageBox.confirm).mockResolvedValue('confirm' as never)
  })

  it('挂载时加载触发器与 Agent 列表', async () => {
    mountPage()
    await flushPromises()
    expect(listTriggers).toHaveBeenCalledWith({ pageNum: 1, pageSize: 20 })
    expect(listAgents).toHaveBeenCalled()
  })

  it('Webhook 行显示类型、回调完整地址与 Webhook 专属菜单', async () => {
    const { wrapper } = mountPage(webhookRow)
    await flushPromises()

    const text = wrapper.text()
    expect(text).toContain('trigger.typeWebhook')
    expect(text).toContain(ORIGIN + WEBHOOK_PATH)
    const commands = wrapper.findAll('.stub-item').map(item => item.attributes('data-command'))
    expect(commands).toEqual(['copyUrl', 'rotateSecret', 'rotateUrl', 'delete'])
  })

  it('CRON 行显示 cron，没有 Webhook 专属菜单', async () => {
    const { wrapper } = mountPage(cronRow)
    await flushPromises()

    const text = wrapper.text()
    expect(text).toContain('trigger.typeCron')
    expect(text).toContain('0 0 9 * * *')
    expect(text).not.toContain('webhooks/triggers')
    const commands = wrapper.findAll('.stub-item').map(item => item.attributes('data-command'))
    expect(commands).toEqual(['delete'])
  })

  it('表单规则随类型切换：WEBHOOK 不校验 cron，CRON 不校验密钥', async () => {
    const { vm } = mountPage()

    expect(vm.formRules.cronExpr).toHaveLength(2)
    expect(vm.formRules.webhookSecret).toHaveLength(0)

    vm.formData.triggerType = 'WEBHOOK'
    await nextTick()
    expect(vm.formRules.cronExpr).toHaveLength(0)
    expect(vm.formRules.webhookSecret).toHaveLength(1)
  })

  it('切换类型时清掉 cron / 模板 / 密钥', () => {
    const { vm } = mountPage()
    Object.assign(vm.formData, { cronExpr: '0 0 9 * * *', payloadTemplate: '{{payload}}', webhookSecret: 'x'.repeat(16) })

    vm.onTypeChange()

    expect(vm.formData).toMatchObject({ cronExpr: '', payloadTemplate: '', webhookSecret: '' })
  })

  it('创建 Webhook 触发器：请求不带 cron，响应里的密钥只在凭据对话框里展示一次', async () => {
    vi.mocked(createTrigger).mockResolvedValue(ok({ ...webhookRow, webhookSecret: 'plain-secret-once' }))
    const { wrapper, vm } = mountPage()
    await flushPromises()
    vm.handleCreate()
    await nextTick()
    fillWebhookForm(vm)

    await vm.handleSubmit()
    await flushPromises()

    const payload = vi.mocked(createTrigger).mock.calls[0][0] as CreateAgentTriggerDTO
    expect(payload).toMatchObject({ name: 'deploy-hook', triggerType: 'WEBHOOK', agentId: 100, payloadTemplate: '事件 {{payload.event}}' })
    expect(payload).not.toHaveProperty('cronExpr')
    expect(payload).not.toHaveProperty('misfirePolicy')
    expect(vm.credentialDialogVisible).toBe(true)
    expect(vm.credential).toEqual({ url: ORIGIN + WEBHOOK_PATH, secret: 'plain-secret-once' })
    // 对话框里同时给出签名示例，地址是完整地址
    const dialog = wrapper.find('.stub-dialog').text()
    expect(dialog).toContain('plain-secret-once')
    expect(dialog).toContain(`curl -X POST '${ORIGIN}${WEBHOOK_PATH}'`)

    // 关闭对话框后密钥从内存清掉
    vm.clearCredential()
    await nextTick()
    expect(vm.credential).toEqual({ url: '', secret: '' })
  })

  it('创建 CRON 触发器不弹凭据对话框', async () => {
    vi.mocked(createTrigger).mockResolvedValue(ok(cronRow))
    const { vm } = mountPage()
    await flushPromises()
    vm.handleCreate()
    await nextTick()
    Object.assign(vm.formData, { name: 'daily', triggerType: 'CRON', agentId: 100, cronExpr: '0 0 9 * * *', inputText: '日报' })

    await vm.handleSubmit()

    expect(createTrigger).toHaveBeenCalledWith(expect.objectContaining({ triggerType: 'CRON', cronExpr: '0 0 9 * * *', misfirePolicy: 'FIRE_ONCE' }))
    expect(vm.credentialDialogVisible).toBe(false)
  })

  it('轮换密钥：确认后调用接口，并用新密钥打开凭据对话框', async () => {
    vi.mocked(rotateWebhookSecret).mockResolvedValue(ok({ ...webhookRow, webhookSecret: 'rotated-secret' }))
    const { vm } = mountPage()
    await flushPromises()

    await vm.handleRowCommand('rotateSecret', webhookRow)

    expect(ElMessageBox.confirm).toHaveBeenCalled()
    expect(rotateWebhookSecret).toHaveBeenCalledWith(11)
    expect(vm.credentialDialogVisible).toBe(true)
    expect(vm.credential.secret).toBe('rotated-secret')
    expect(vm.credential.url).toBe(ORIGIN + WEBHOOK_PATH)
    // 轮换后列表里的地址 / 状态同步刷新
    expect(listTriggers).toHaveBeenCalledTimes(2)
  })

  it('轮换密钥：取消则接口不动', async () => {
    vi.mocked(ElMessageBox.confirm).mockRejectedValueOnce('cancel')
    const { vm } = mountPage()
    await flushPromises()

    await vm.handleRowCommand('rotateSecret', webhookRow)

    expect(rotateWebhookSecret).not.toHaveBeenCalled()
    expect(vm.credentialDialogVisible).toBe(false)
  })

  it('轮换地址：确认后调用接口并刷新列表', async () => {
    vi.mocked(rotateWebhookToken).mockResolvedValue(ok({ ...webhookRow, webhookToken: 'tok_new', webhookPath: '/api/v1/public/webhooks/triggers/tok_new' }))
    const { vm } = mountPage()
    await flushPromises()

    await vm.handleRowCommand('rotateUrl', webhookRow)

    expect(rotateWebhookToken).toHaveBeenCalledWith(11)
    expect(listTriggers).toHaveBeenCalledTimes(2)
    expect(vm.credentialDialogVisible).toBe(false)
  })

  it('CRON 触发器没有 Webhook 专属操作', async () => {
    const { vm } = mountPage()
    await flushPromises()

    await vm.handleRowCommand('rotateSecret', cronRow)
    await vm.handleRowCommand('rotateUrl', cronRow)
    await vm.handleRowCommand('copyUrl', cronRow)

    expect(rotateWebhookSecret).not.toHaveBeenCalled()
    expect(rotateWebhookToken).not.toHaveBeenCalled()
    expect(writeText).not.toHaveBeenCalled()
    expect(ElMessageBox.confirm).not.toHaveBeenCalled()
  })

  it('复制回调地址：写入剪贴板的是完整地址', async () => {
    const { vm } = mountPage()
    await flushPromises()

    await vm.handleRowCommand('copyUrl', webhookRow)

    expect(writeText).toHaveBeenCalledWith(ORIGIN + WEBHOOK_PATH)
  })

  it('删除需要确认，取消则不删', async () => {
    const { vm } = mountPage()
    await flushPromises()

    await vm.handleRowCommand('delete', webhookRow)
    expect(deleteTrigger).toHaveBeenCalledWith(11)

    vi.mocked(ElMessageBox.confirm).mockRejectedValueOnce('cancel')
    await vm.handleRowCommand('delete', webhookRow)
    expect(deleteTrigger).toHaveBeenCalledTimes(1)
  })
})
