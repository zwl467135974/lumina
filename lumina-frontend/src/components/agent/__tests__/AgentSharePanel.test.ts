import { describe, it, expect, vi, beforeEach } from 'vitest'
import { mount, flushPromises } from '@vue/test-utils'
import { createPinia, setActivePinia } from 'pinia'

vi.mock('vue-i18n', async (importOriginal) => ({
  ...(await importOriginal<typeof import('vue-i18n')>()),
  useI18n: () => ({ t: (key: string) => key }) }))

vi.mock('element-plus', () => ({
  ElMessage: { success: vi.fn(), warning: vi.fn(), error: vi.fn(), info: vi.fn() },
  ElMessageBox: { confirm: vi.fn() }
}))

vi.mock('@/api/modules/agent-share', () => ({
  listAgentShares: vi.fn(),
  createAgentShare: vi.fn(),
  updateAgentShare: vi.fn(),
  deleteAgentShare: vi.fn(),
  rotateAgentShareToken: vi.fn()
}))

import { ElMessage, ElMessageBox } from 'element-plus'
import {
  listAgentShares,
  createAgentShare,
  updateAgentShare,
  deleteAgentShare,
  rotateAgentShareToken,
  type AgentShareVO
} from '@/api/modules/agent-share'
import { usePermissionStore } from '@/stores'
import AgentSharePanel from '../AgentSharePanel.vue'

function ok<T>(data: T) {
  return { code: 200, msg: 'ok', data, timestamp: Date.now() }
}

function share(overrides: Partial<AgentShareVO> = {}): AgentShareVO {
  return {
    id: 1,
    agentId: 10,
    shareToken: 'tok-abc',
    name: '官网客服',
    welcomeMessage: '欢迎',
    enabled: true,
    expired: false,
    sharePath: '/share/tok-abc',
    embedPath: '/embed/tok-abc',
    ...overrides
  }
}

const stubs = {
  'el-table': { template: '<div class="stub-table"><slot /></div>' },
  'el-table-column': { template: '<div />' },
  'el-empty': { template: '<div />' },
  'el-button': {
    props: { disabled: Boolean, loading: Boolean, type: String },
    emits: ['click'],
    template: '<button type="button" :disabled="disabled" @click="$emit(\'click\')"><slot /></button>'
  },
  'el-dropdown': { template: '<div><slot /></div>' },
  'el-dropdown-menu': { template: '<div><slot /></div>' },
  'el-dropdown-item': { template: '<div><slot /></div>' },
  'el-dialog': {
    props: ['modelValue'],
    template: '<div v-if="modelValue" class="stub-dialog"><slot /><slot name="footer" /></div>'
  },
  'el-form': { template: '<div><slot /></div>' },
  'el-form-item': { template: '<div><slot /></div>' },
  'el-input': {
    props: ['modelValue'],
    emits: ['update:modelValue'],
    template: '<input :value="modelValue" @input="$emit(\'update:modelValue\', $event.target.value)" />'
  },
  'el-date-picker': {
    props: ['modelValue'],
    emits: ['update:modelValue'],
    template: '<input class="stub-date" :value="modelValue" @input="$emit(\'update:modelValue\', $event.target.value)" />'
  },
  'el-switch': {
    props: ['modelValue'],
    emits: ['update:modelValue'],
    template: '<input type="checkbox" :checked="modelValue" @change="$emit(\'update:modelValue\', $event.target.checked)" />'
  }
}

async function mountPanel(permissions: string[] = ['agent:update']) {
  setActivePinia(createPinia())
  usePermissionStore().setPermissions(permissions)
  const wrapper = mount(AgentSharePanel, {
    props: { agentId: 10 },
    global: { stubs }
  })
  await flushPromises()
  return wrapper
}

describe('AgentSharePanel', () => {
  beforeEach(() => {
    vi.clearAllMocks()
    vi.mocked(listAgentShares).mockResolvedValue(ok([share()]) as never)
  })

  it('loads shares and builds full links and embed snippets from the current origin', async () => {
    const wrapper = await mountPanel()

    expect(listAgentShares).toHaveBeenCalledWith(10)
    const vm = wrapper.vm as unknown as {
      fullLink: (s: AgentShareVO) => string
      embedSnippet: string
      openEmbed: (s: AgentShareVO) => void
    }
    expect(vm.fullLink(share())).toBe(`${window.location.origin}/share/tok-abc`)
    vm.openEmbed(share({ name: '客服 "A"' }))
    await flushPromises()
    expect(vm.embedSnippet).toContain(`src="${window.location.origin}/embed/tok-abc"`)
    expect(vm.embedSnippet).toContain('title="客服 &quot;A&quot;"')
    expect(vm.embedSnippet).toContain('<iframe')
  })

  it('creates a share through the dialog form', async () => {
    vi.mocked(createAgentShare).mockResolvedValue(ok(share()) as never)
    const wrapper = await mountPanel()

    await wrapper.find('.share-toolbar button').trigger('click')
    const inputs = wrapper.findAll('.stub-dialog input')
    await inputs[0].setValue('新分享')
    await inputs[1].setValue('欢迎使用')
    const saveBtn = wrapper.findAll('.stub-dialog button').find(b => b.text().includes('agent.share.save'))
    await saveBtn!.trigger('click')
    await flushPromises()

    expect(createAgentShare).toHaveBeenCalledWith(10, {
      name: '新分享',
      welcomeMessage: '欢迎使用',
      enabled: true,
      expiresAt: null
    })
    expect(ElMessage.success).toHaveBeenCalledWith('agent.share.created')
    expect(listAgentShares).toHaveBeenCalledTimes(2)
  })

  it('toggles a share enabled state', async () => {
    vi.mocked(updateAgentShare).mockResolvedValue(ok(share({ enabled: false })) as never)
    const wrapper = await mountPanel()
    const vm = wrapper.vm as unknown as { onCommand: (cmd: string, row: AgentShareVO) => Promise<void> }

    await vm.onCommand('toggle', share())
    await flushPromises()

    expect(updateAgentShare).toHaveBeenCalledWith(10, 1, { enabled: false })
    expect(ElMessage.success).toHaveBeenCalledWith('agent.share.disableSuccess')
    expect(listAgentShares).toHaveBeenCalledTimes(2)
  })

  it('hides management actions without agent:update permission', async () => {
    const wrapper = await mountPanel([])

    expect(wrapper.find('.share-toolbar button').exists()).toBe(false)
  })

  it('rotates the token after confirmation', async () => {
    vi.mocked(ElMessageBox.confirm).mockResolvedValue('confirm' as never)
    vi.mocked(rotateAgentShareToken).mockResolvedValue(ok(share({ shareToken: 'tok-new' })) as never)
    const wrapper = await mountPanel()
    const vm = wrapper.vm as unknown as { onCommand: (cmd: string, row: AgentShareVO) => Promise<void> }

    await vm.onCommand('rotate', share())
    await flushPromises()

    expect(ElMessageBox.confirm).toHaveBeenCalled()
    expect(rotateAgentShareToken).toHaveBeenCalledWith(10, 1)
    expect(ElMessage.success).toHaveBeenCalledWith('agent.share.rotated')
  })

  it('deletes a share after confirmation', async () => {
    vi.mocked(ElMessageBox.confirm).mockResolvedValue('confirm' as never)
    vi.mocked(deleteAgentShare).mockResolvedValue(ok(undefined) as never)
    const wrapper = await mountPanel()
    const vm = wrapper.vm as unknown as { onCommand: (cmd: string, row: AgentShareVO) => Promise<void> }

    await vm.onCommand('delete', share())
    await flushPromises()

    expect(deleteAgentShare).toHaveBeenCalledWith(10, 1)
    expect(ElMessage.success).toHaveBeenCalledWith('agent.share.deleted')
  })

  it('does nothing when the confirmation dialog is cancelled', async () => {
    vi.mocked(ElMessageBox.confirm).mockRejectedValue('cancel')
    const wrapper = await mountPanel()
    const vm = wrapper.vm as unknown as { onCommand: (cmd: string, row: AgentShareVO) => Promise<void> }

    await vm.onCommand('delete', share())
    await flushPromises()

    expect(deleteAgentShare).not.toHaveBeenCalled()
  })
})
