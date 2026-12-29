import { describe, it, expect, vi, beforeEach } from 'vitest'
import { mount, flushPromises } from '@vue/test-utils'
import { createPinia, setActivePinia } from 'pinia'

vi.mock('vue-i18n', async (importOriginal) => ({
  ...(await importOriginal<typeof import('vue-i18n')>()),
  useI18n: () => ({ t: (key: string) => key }) }))

vi.mock('element-plus', () => ({
  ElMessage: { success: vi.fn(), warning: vi.fn(), error: vi.fn(), info: vi.fn() },
  ElMessageBox: { confirm: vi.fn(), prompt: vi.fn() }
}))

vi.mock('@/api/modules/agent-identity', () => ({
  getAgentIdentity: vi.fn(),
  updateAgentIdentity: vi.fn(),
  listAgentCredentials: vi.fn(),
  issueAgentCredential: vi.fn(),
  revokeAgentCredential: vi.fn()
}))

import { ElMessage, ElMessageBox } from 'element-plus'
import {
  getAgentIdentity,
  updateAgentIdentity,
  listAgentCredentials,
  issueAgentCredential,
  revokeAgentCredential,
  type AgentIdentityVO,
  type AgentCredentialVO
} from '@/api/modules/agent-identity'
import { usePermissionStore } from '@/stores'
import AgentIdentityPanel from '../AgentIdentityPanel.vue'

function ok<T>(data: T) {
  return { code: 200, msg: 'ok', data, timestamp: Date.now() }
}

function identity(overrides: Partial<AgentIdentityVO> = {}): AgentIdentityVO {
  return {
    agentId: 10,
    agentName: '客服助手',
    agentType: 'REACT',
    status: 1,
    ownerUserId: 5,
    ownerUsername: 'alice',
    purpose: '7x24 客服',
    permissionScope: 'util.httpRequest',
    lifecycleStatus: 'ACTIVE',
    lifecycleReason: null,
    registeredAt: '2026-01-01 00:00:00',
    activeCredentials: 1,
    ...overrides
  }
}

function credential(overrides: Partial<AgentCredentialVO> = {}): AgentCredentialVO {
  return {
    credentialId: 'cred-1',
    agentId: 10,
    name: '官网调用',
    tokenPrefix: 'sk-agent-abcdefg',
    scopes: 'agent:execute',
    expiresAt: '2099-01-01 00:00:00',
    revoked: false,
    expired: false,
    ...overrides
  }
}

const stubs = {
  'el-tag': { template: '<span class="stub-tag"><slot /></span>' },
  'el-button': {
    props: { disabled: Boolean, loading: Boolean, type: String, size: String, plain: Boolean },
    emits: ['click'],
    template: '<button type="button" :disabled="disabled" @click="$emit(\'click\')"><slot /></button>'
  },
  'el-descriptions': { template: '<div class="stub-desc"><slot /></div>' },
  'el-descriptions-item': {
    props: ['label'],
    template: '<div class="stub-desc-item"><span class="stub-label">{{ label }}</span><slot /></div>'
  },
  'el-input': {
    props: ['modelValue'],
    emits: ['update:modelValue'],
    template: '<input :value="modelValue" @input="$emit(\'update:modelValue\', $event.target.value)" />'
  },
  'el-table': { template: '<div class="stub-table"><slot name="empty" /></div>' },
  'el-table-column': { template: '<div />' },
  'el-empty': { props: ['description'], template: '<div class="stub-empty">{{ description }}</div>' },
  'el-dialog': {
    props: ['modelValue'],
    template: '<div v-if="modelValue" class="stub-dialog"><slot /><slot name="footer" /></div>'
  },
  'el-form': { template: '<div><slot /></div>' },
  'el-form-item': { template: '<div><slot /></div>' },
  'el-select': { template: '<div><slot /></div>' },
  'el-option': { template: '<div />' }
}

async function mountPanel(permissions: string[] = ['agent:update']) {
  setActivePinia(createPinia())
  usePermissionStore().setPermissions(permissions)
  const wrapper = mount(AgentIdentityPanel, {
    props: { agentId: 10 },
    global: { stubs }
  })
  await flushPromises()
  return wrapper
}

function buttonByText(wrapper: ReturnType<typeof mount>, text: string) {
  return wrapper.findAll('button').find(b => b.text() === text)
}

describe('AgentIdentityPanel', () => {
  beforeEach(() => {
    vi.clearAllMocks()
    vi.mocked(getAgentIdentity).mockResolvedValue(ok(identity()) as never)
    vi.mocked(listAgentCredentials).mockResolvedValue(ok([credential()]) as never)
  })

  it('loads and displays identity with lifecycle status', async () => {
    const wrapper = await mountPanel()

    expect(getAgentIdentity).toHaveBeenCalledWith(10)
    expect(listAgentCredentials).toHaveBeenCalledWith(10)
    expect(wrapper.text()).toContain('agent.identity.statusActive')
    expect(wrapper.text()).toContain('agent.identity.activate'.replace('activate', 'suspend'))
    expect(wrapper.text()).toContain('agent.identity.retire')
  })

  it('saves owner, purpose and permission scope', async () => {
    vi.mocked(updateAgentIdentity).mockResolvedValue(
      ok(identity({ ownerUserId: 8, purpose: '新用途', permissionScope: 'a,b' })) as never)
    const wrapper = await mountPanel()

    const inputs = wrapper.findAll('.agent-identity-panel input')
    // 第一屏输入：owner / purpose / permissionScope
    await inputs[0].setValue('8')
    await inputs[1].setValue('新用途')
    await inputs[2].setValue('a,b')
    await buttonByText(wrapper, 'agent.identity.save')!.trigger('click')
    await flushPromises()

    expect(updateAgentIdentity).toHaveBeenCalledWith(10, {
      ownerUserId: 8,
      purpose: '新用途',
      permissionScope: 'a,b'
    })
    expect(ElMessage.success).toHaveBeenCalledWith('agent.identity.saved')
  })

  it('clears the owner by sending 0 when the field becomes empty', async () => {
    vi.mocked(updateAgentIdentity).mockResolvedValue(ok(identity({ ownerUserId: null })) as never)
    const wrapper = await mountPanel()

    const inputs = wrapper.findAll('.agent-identity-panel input')
    await inputs[0].setValue('')
    await buttonByText(wrapper, 'agent.identity.save')!.trigger('click')
    await flushPromises()

    expect(updateAgentIdentity).toHaveBeenCalledWith(10, expect.objectContaining({ ownerUserId: 0 }))
  })

  it('suspends the agent with a reason prompt', async () => {
    vi.mocked(ElMessageBox.prompt).mockResolvedValue({ value: '违规调用' } as never)
    vi.mocked(updateAgentIdentity).mockResolvedValue(ok(identity({ lifecycleStatus: 'SUSPENDED' })) as never)
    const wrapper = await mountPanel()

    await buttonByText(wrapper, 'agent.identity.suspend')!.trigger('click')
    await flushPromises()

    expect(updateAgentIdentity).toHaveBeenCalledWith(10, {
      lifecycleStatus: 'SUSPENDED',
      lifecycleReason: '违规调用'
    })
    expect(ElMessage.success).toHaveBeenCalledWith('agent.identity.lifecycleChanged')
  })

  it('cancelling the reason prompt leaves the agent untouched', async () => {
    vi.mocked(ElMessageBox.prompt).mockRejectedValue('cancel')
    const wrapper = await mountPanel()

    await buttonByText(wrapper, 'agent.identity.suspend')!.trigger('click')
    await flushPromises()

    expect(updateAgentIdentity).not.toHaveBeenCalled()
  })

  it('issues a credential and shows the plaintext once', async () => {
    vi.mocked(issueAgentCredential).mockResolvedValue(
      ok({ ...credential(), token: 'sk-agent-xyz-secret' }) as never)
    const wrapper = await mountPanel()

    await buttonByText(wrapper, 'agent.identity.issue')!.trigger('click')
    await flushPromises()
    const dialog = wrapper.find('.stub-dialog')
    await dialog.find('input').setValue('官网')
    const submitBtn = dialog.findAll('button').find(b => b.text() === 'agent.identity.issue')
    await submitBtn!.trigger('click')
    await flushPromises()

    expect(issueAgentCredential).toHaveBeenCalledWith(10, { name: '官网', ttlSeconds: 3600 })
    expect(wrapper.find('.token-text').text()).toBe('sk-agent-xyz-secret')
  })

  it('revokes a credential after confirmation', async () => {
    vi.mocked(ElMessageBox.confirm).mockResolvedValue('confirm' as never)
    vi.mocked(revokeAgentCredential).mockResolvedValue(ok(undefined) as never)
    const wrapper = await mountPanel()
    const vm = wrapper.vm as unknown as { revoke: (row: AgentCredentialVO) => Promise<void> }

    await vm.revoke(credential())
    await flushPromises()

    expect(revokeAgentCredential).toHaveBeenCalledWith(10, 'cred-1')
    expect(ElMessage.success).toHaveBeenCalledWith('agent.identity.revoked')
  })

  it('hides management controls without agent:update permission', async () => {
    const wrapper = await mountPanel([])

    expect(buttonByText(wrapper, 'agent.identity.save')).toBeUndefined()
    expect(buttonByText(wrapper, 'agent.identity.issue')).toBeUndefined()
    expect(listAgentCredentials).not.toHaveBeenCalled()
  })
})
