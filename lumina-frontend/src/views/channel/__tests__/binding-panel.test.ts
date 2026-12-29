import { describe, it, expect, vi, beforeEach } from 'vitest'
import { flushPromises, shallowMount } from '@vue/test-utils'
import type { R } from '@/types/api'

vi.mock('vue-i18n', async (importOriginal) => ({
  ...(await importOriginal<typeof import('vue-i18n')>()),
  useI18n: () => ({ t: (key: string, params?: Record<string, unknown>) => params ? `${key}:${JSON.stringify(params)}` : key }) }))

vi.mock('element-plus', () => ({
  ElMessage: { success: vi.fn(), warning: vi.fn(), error: vi.fn(), info: vi.fn() },
  ElMessageBox: { confirm: vi.fn() }
}))

vi.mock('@/api/modules/channel', () => ({
  listBindingOptions: vi.fn(),
  listMyBindings: vi.fn(),
  issueBindCode: vi.fn(),
  unbindMine: vi.fn()
}))

import { ElMessage, ElMessageBox } from 'element-plus'
import { listBindingOptions, listMyBindings, issueBindCode, unbindMine, type ChannelIdentityVO, type ChannelOptionVO } from '@/api/modules/channel'
import BindingPanel from '../ChannelBindingPanel.vue'

const options: ChannelOptionVO[] = [
  { id: 21, name: '钉钉售后', channelType: 'DINGTALK', allowUnbound: 0, bound: false },
  { id: 22, name: '企微客服', channelType: 'WECOM', allowUnbound: 1, bound: false }
]

const mine: ChannelIdentityVO[] = [
  { id: 77, channelId: 21, platformUserId: 'staff-1', platformUserName: '张三', userId: 42, boundAt: '2026-12-22 10:00:00' }
]

function ok<T>(data: T): R<T> {
  return { code: 200, msg: 'ok', data, timestamp: 0 }
}

interface PanelVm {
  rows: Array<ChannelOptionVO & { identity?: ChannelIdentityVO }>
  code: { channelName: string; type: string; instruction: string }
  codeDialogVisible: boolean
  handleIssue: (row: ChannelOptionVO & { identity?: ChannelIdentityVO }) => Promise<void>
  handleUnbind: (row: ChannelOptionVO & { identity?: ChannelIdentityVO }) => Promise<void>
  clearCode: () => void
}

function mountPanel() {
  const wrapper = shallowMount(BindingPanel, {
    global: {
      stubs: {
        'el-table': { template: '<div><slot /></div>' },
        'el-table-column': { data: () => ({ row: options[1] }), template: '<div><slot v-bind="{ row }" /></div>' },
        'el-tag': { template: '<span><slot /></span>' },
        'el-button': { template: '<button type="button"><slot /></button>' },
        'el-empty': { template: '<div />' },
        'el-alert': { template: '<div><slot /></div>' },
        'el-dialog': {
          props: ['modelValue'],
          template: '<div v-if="modelValue" class="stub-dialog"><slot /><slot name="footer" /></div>'
        },
        'el-icon': { template: '<i><slot /></i>' }
      },
      directives: { loading: {} },
      renderStubDefaultSlot: true
    }
  })
  return { wrapper, vm: wrapper.vm as unknown as PanelVm }
}

const writeText = vi.fn().mockResolvedValue(undefined)

describe('IM 账号绑定面板', () => {
  beforeEach(() => {
    vi.clearAllMocks()
    writeText.mockResolvedValue(undefined)
    Object.defineProperty(navigator, 'clipboard', { value: { writeText }, configurable: true })
    vi.mocked(listBindingOptions).mockResolvedValue(ok(options))
    vi.mocked(listMyBindings).mockResolvedValue(ok(mine))
    vi.mocked(ElMessageBox.confirm).mockResolvedValue('confirm' as never)
  })

  it('挂载时并行加载可绑定通道与我的绑定，并按通道合并', async () => {
    const { vm } = mountPanel()
    await flushPromises()

    expect(listBindingOptions).toHaveBeenCalled()
    expect(listMyBindings).toHaveBeenCalled()
    expect(vm.rows).toHaveLength(2)
    expect(vm.rows[0].identity?.platformUserId).toBe('staff-1')
    expect(vm.rows[1].identity).toBeUndefined()
  })

  it('一侧接口失败时另一侧仍能渲染', async () => {
    vi.mocked(listMyBindings).mockRejectedValueOnce(new Error('403'))
    const { vm } = mountPanel()
    await flushPromises()

    expect(vm.rows).toHaveLength(2)
    expect(vm.rows.every(row => !row.identity)).toBe(true)
  })

  it('获取绑定码：弹出一次性绑定码对话框，关闭清空', async () => {
    vi.mocked(issueBindCode).mockResolvedValue(ok({
      channelId: 22, channelName: '企微客服', channelType: 'WECOM', code: 'AB2C-DE3F',
      expiresInSeconds: 600, instruction: '绑定 AB2C-DE3F'
    }))
    const { vm, wrapper } = mountPanel()
    await flushPromises()

    await vm.handleIssue(vm.rows[1])
    expect(issueBindCode).toHaveBeenCalledWith(22)
    expect(ElMessage.success).toHaveBeenCalledWith('binding.codeIssued')
    expect(vm.codeDialogVisible).toBe(true)
    expect(vm.code).toEqual({ channelName: '企微客服', type: 'WECOM', instruction: '绑定 AB2C-DE3F' })

    await wrapper.vm.$nextTick()
    expect(wrapper.text()).toContain('绑定 AB2C-DE3F')

    vm.clearCode()
    expect(vm.code.instruction).toBe('')
  })

  it('解绑：确认后调用接口并重新加载；取消则不动', async () => {
    vi.mocked(unbindMine).mockResolvedValue(ok(undefined))
    const { vm } = mountPanel()
    await flushPromises()

    await vm.handleUnbind(vm.rows[0])
    expect(ElMessageBox.confirm).toHaveBeenCalled()
    expect(unbindMine).toHaveBeenCalledWith(77)
    expect(ElMessage.success).toHaveBeenCalledWith('binding.unbindSuccess')
    expect(listBindingOptions).toHaveBeenCalledTimes(2)

    vi.mocked(ElMessageBox.confirm).mockRejectedValueOnce('cancel' as never)
    vi.mocked(unbindMine).mockClear()
    await vm.handleUnbind(vm.rows[0])
    expect(unbindMine).not.toHaveBeenCalled()
  })
})
