import { describe, it, expect, vi, beforeEach } from 'vitest'
import { flushPromises, mount } from '@vue/test-utils'

vi.mock('vue-i18n', async (importOriginal) => ({
  ...(await importOriginal<typeof import('vue-i18n')>()),
  useI18n: () => ({ t: (key: string) => key }),
}))

vi.mock('element-plus', () => ({
  ElMessage: { success: vi.fn(), warning: vi.fn(), error: vi.fn() },
}))

vi.mock('@/api/modules/agent', () => ({
  decideToolApproval: vi.fn(),
}))

import { ElMessage } from 'element-plus'
import { decideToolApproval } from '@/api/modules/agent'
import ToolApprovalActions from '../ToolApprovalActions.vue'
import type { R } from '@/types/api'

function res<T>(data: T): R<T> {
  return { code: 200, msg: 'ok', data, timestamp: Date.now() }
}

/** 按钮与标签用原生元素替身：保留点击与插槽即可 */
const stubs = {
  'el-button': {
    props: { loading: Boolean },
    emits: ['click'],
    template: '<button type="button" :disabled="loading" @click="$emit(\'click\')"><slot /></button>',
  },
  'el-tag': { template: '<span class="stub-tag"><slot /></span>' },
}

function mountActions(attachTo?: Element) {
  return mount(ToolApprovalActions, { props: { approvalId: 'appr-01' }, attachTo, global: { stubs } })
}

describe('ToolApprovalActions（通知里的批准 / 拒绝按钮）', () => {
  beforeEach(() => vi.clearAllMocks())

  it('初始渲染批准与拒绝两个按钮', () => {
    const w = mountActions()
    const buttons = w.findAll('button').map((b) => b.text())
    expect(buttons).toEqual(['notification.approval.approve', 'notification.approval.reject'])
    expect(w.find('.stub-tag').exists()).toBe(false)
  })

  it('点批准：调用决定端点并上报 approved', async () => {
    vi.mocked(decideToolApproval).mockResolvedValue(res(true))
    const w = mountActions()

    await w.findAll('button')[0].trigger('click')
    await flushPromises()

    expect(decideToolApproval).toHaveBeenCalledWith('appr-01', true)
    expect(w.emitted('decided')).toEqual([['approved']])
    expect(ElMessage.success).toHaveBeenCalledWith('notification.approval.approveSuccess')
    expect(w.find('.stub-tag').text()).toBe('notification.approval.approved')
    expect(w.findAll('button')).toHaveLength(0)
  })

  it('点拒绝：调用决定端点并上报 rejected', async () => {
    // 拒绝生效时端点同样返回 true（本次决定生效）
    vi.mocked(decideToolApproval).mockResolvedValue(res(true))
    const w = mountActions()

    await w.findAll('button')[1].trigger('click')
    await flushPromises()

    expect(decideToolApproval).toHaveBeenCalledWith('appr-01', false)
    expect(w.emitted('decided')).toEqual([['rejected']])
    expect(ElMessage.success).toHaveBeenCalledWith('notification.approval.rejectSuccess')
    expect(w.find('.stub-tag').text()).toBe('notification.approval.rejected')
  })

  it('返回 false：提示已处理或已超时，按钮收起', async () => {
    vi.mocked(decideToolApproval).mockResolvedValue(res(false))
    const w = mountActions()

    await w.findAll('button')[0].trigger('click')
    await flushPromises()

    expect(w.emitted('decided')).toEqual([['handled']])
    expect(ElMessage.warning).toHaveBeenCalledWith('notification.approval.alreadyHandled')
    expect(ElMessage.success).not.toHaveBeenCalled()
    expect(w.find('.stub-tag').text()).toBe('notification.approval.handled')
  })

  it('越权或网络错误：不上报、按钮保留可重试', async () => {
    vi.mocked(decideToolApproval).mockRejectedValue(new Error('无访问权限'))
    const w = mountActions()

    await w.findAll('button')[0].trigger('click')
    await flushPromises()

    expect(w.emitted('decided')).toBeUndefined()
    expect(ElMessage.success).not.toHaveBeenCalled()
    expect(ElMessage.warning).not.toHaveBeenCalled()
    expect(w.findAll('button')).toHaveLength(2)

    // 重试成功
    vi.mocked(decideToolApproval).mockResolvedValue(res(true))
    await w.findAll('button')[0].trigger('click')
    await flushPromises()
    expect(w.emitted('decided')).toEqual([['approved']])
  })

  it('请求进行中重复点击不会重复提交', async () => {
    let resolve!: (r: R<boolean>) => void
    vi.mocked(decideToolApproval).mockReturnValue(new Promise<R<boolean>>((r) => (resolve = r)))
    const w = mountActions()

    await w.findAll('button')[0].trigger('click')
    await w.findAll('button')[0].trigger('click')
    await w.findAll('button')[1].trigger('click')
    expect(decideToolApproval).toHaveBeenCalledTimes(1)

    resolve(res(true))
    await flushPromises()
    expect(w.emitted('decided')).toEqual([['approved']])
  })

  it('点击按钮不会冒泡到通知条目（避免触发"标记已读 + 跳转"）', async () => {
    vi.mocked(decideToolApproval).mockResolvedValue(res(true))
    const host = document.createElement('div')
    const onBubble = vi.fn()
    host.addEventListener('click', onBubble)
    document.body.appendChild(host)
    const w = mountActions(host)

    await w.findAll('button')[0].trigger('click')
    await flushPromises()

    expect(onBubble).not.toHaveBeenCalled()
    w.unmount()
    host.remove()
  })
})
