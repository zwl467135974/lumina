/**
 * 工具调用确认卡（ToolApprovalCard）：待确认 / 已批准 / 已拒绝 / 超时 / 已在别处处理
 *
 * 卡片是"非只读操作需要确认"在人机之间的唯一界面：按钮只在真能决定时出现，
 * 决定被别处抢先处理时不能再点，结果事件到达后必须立刻离开待确认态。
 */
import { describe, it, expect, vi, beforeEach } from 'vitest'
import { mount, flushPromises } from '@vue/test-utils'
import ToolApprovalCard from '../ToolApprovalCard.vue'
import { ElMessage } from 'element-plus'
import { decideToolApproval } from '@/api/modules/agent'
import type { ToolApprovalRequiredEvent, ToolApprovalResultEvent, ToolApprovalOutcome } from '@/api/modules/stream-events'
import type { R } from '@/types/api'

vi.mock('vue-i18n', async (importOriginal) => ({
  ...(await importOriginal<typeof import('vue-i18n')>()),
  useI18n: () => ({ t: (key: string) => key }) }))
vi.mock('element-plus', () => ({ ElMessage: { success: vi.fn(), warning: vi.fn(), error: vi.fn() } }))
vi.mock('@/api/modules/agent', () => ({ decideToolApproval: vi.fn() }))

const stubs = {
  'el-button': {
    props: { disabled: Boolean, loading: Boolean, type: String },
    emits: ['click'],
    template: '<button type="button" :disabled="disabled" @click="$emit(\'click\')"><slot /></button>',
  },
  'el-tag': { props: ['type'], template: '<span class="stub-tag" :data-type="type"><slot /></span>' },
  'el-link': { emits: ['click'], template: '<a class="stub-link" href="javascript:void(0)" @click="$emit(\'click\')"><slot /></a>' },
  'el-icon': { template: '<i><slot /></i>' },
}

function ok<T>(data: T): R<T> {
  return { code: 200, msg: 'ok', data, timestamp: Date.now() }
}

function required(overrides: Partial<ToolApprovalRequiredEvent> = {}): ToolApprovalRequiredEvent {
  return {
    approvalId: 'ap-1',
    toolName: 'util.httpRequest',
    category: 'util.http',
    paramsPreview: '{"url":"https://example.com"}',
    reason: '该操作会对外发起请求',
    timeoutSeconds: 120,
    expiresAt: Date.now() + 120_000,
    requestedBy: 7,
    canDecide: true,
    ...overrides,
  }
}

function result(outcome: ToolApprovalOutcome, overrides: Partial<ToolApprovalResultEvent> = {}): ToolApprovalResultEvent {
  return { approvalId: 'ap-1', toolName: 'util.httpRequest', outcome, decidedBy: 9, waitedMs: 4200, ...overrides }
}

interface CardProps {
  approval: ToolApprovalRequiredEvent
  result?: ToolApprovalResultEvent | null
}

function mountCard(props: CardProps) {
  return mount(ToolApprovalCard, { props, global: { stubs } })
}

function buttons(wrapper: ReturnType<typeof mountCard>) {
  return wrapper.findAll('button')
}

describe('ToolApprovalCard', () => {
  beforeEach(() => {
    vi.clearAllMocks()
  })

  it('待确认：显示理由、倒计时与批准 / 拒绝按钮，参数默认收起', async () => {
    const wrapper = mountCard({ approval: required() })

    expect(wrapper.classes()).toContain('is-pending')
    expect(wrapper.find('.approval-title').text()).toBe('chat.approval.requiredTitle')
    expect(wrapper.find('.approval-reason').text()).toBe('该操作会对外发起请求')
    expect(wrapper.find('.approval-countdown').text()).toBe('chat.approval.remaining')
    expect(buttons(wrapper).map(b => b.text())).toEqual(['chat.approval.approve', 'chat.approval.reject'])
    expect(wrapper.find('pre').exists()).toBe(false)

    await wrapper.find('.stub-link').trigger('click')

    expect(wrapper.find('pre').text()).toBe('{"url":"https://example.com"}')
    expect(wrapper.find('.stub-link').text()).toBe('chat.approval.hideParams')
  })

  it('没有参数预览时不显示"查看参数"', () => {
    const wrapper = mountCard({ approval: required({ paramsPreview: null }) })

    expect(wrapper.find('.stub-link').exists()).toBe(false)
  })

  it('无权决定时不显示按钮，只提示等待审批人', () => {
    const wrapper = mountCard({ approval: required({ canDecide: false }) })

    expect(buttons(wrapper)).toHaveLength(0)
    expect(wrapper.find('.approval-waiting').text()).toBe('chat.approval.waiting')
    expect(wrapper.classes()).toContain('is-pending')
  })

  it('本地倒计时归零：按钮消失并显示超时', () => {
    const wrapper = mountCard({ approval: required({ expiresAt: Date.now() - 1000 }) })

    expect(wrapper.classes()).toContain('is-expired')
    expect(buttons(wrapper)).toHaveLength(0)
    expect(wrapper.find('.stub-tag').text()).toBe('chat.approval.expired')
    expect(wrapper.find('.stub-tag').attributes('data-type')).toBe('info')
  })

  it('点击批准：决定生效后立即转为已批准并通知父组件', async () => {
    vi.mocked(decideToolApproval).mockResolvedValue(ok(true))
    const wrapper = mountCard({ approval: required() })

    await buttons(wrapper)[0].trigger('click')
    await flushPromises()

    expect(decideToolApproval).toHaveBeenCalledTimes(1)
    expect(decideToolApproval).toHaveBeenCalledWith('ap-1', true)
    expect(wrapper.classes()).toContain('is-approved')
    expect(wrapper.find('.stub-tag').text()).toBe('chat.approval.approved')
    expect(wrapper.find('.stub-tag').attributes('data-type')).toBe('success')
    expect(buttons(wrapper)).toHaveLength(0)
    expect(wrapper.emitted('decided')).toEqual([['approved']])
  })

  it('点击拒绝：记录拒绝结果', async () => {
    vi.mocked(decideToolApproval).mockResolvedValue(ok(true))
    const wrapper = mountCard({ approval: required() })

    await buttons(wrapper)[1].trigger('click')
    await flushPromises()

    expect(decideToolApproval).toHaveBeenCalledWith('ap-1', false)
    expect(wrapper.classes()).toContain('is-rejected')
    expect(wrapper.find('.stub-tag').attributes('data-type')).toBe('danger')
    expect(wrapper.emitted('decided')).toEqual([['rejected']])
  })

  it('决定返回 false：已被别处处理，按钮收起且不猜结论，直到结果事件到达', async () => {
    vi.mocked(decideToolApproval).mockResolvedValue(ok(false))
    const wrapper = mountCard({ approval: required() })

    await buttons(wrapper)[0].trigger('click')
    await flushPromises()

    expect(wrapper.classes()).toContain('is-handled')
    expect(buttons(wrapper)).toHaveLength(0)
    expect(wrapper.find('.stub-tag').text()).toBe('chat.approval.handled')
    expect(ElMessage.warning).toHaveBeenCalledWith('notification.approval.alreadyHandled')
    expect(wrapper.emitted('decided')).toEqual([['handled']])

    // 流里的结果才是准确结论：别人批准了，就显示已批准
    await wrapper.setProps({ result: result('APPROVED') })

    expect(wrapper.classes()).toContain('is-approved')
    expect(wrapper.find('.approval-meta').text()).toContain('chat.approval.decidedBy')
  })

  it('决定接口报错：卡片仍是待确认，按钮保留可重试', async () => {
    vi.mocked(decideToolApproval).mockRejectedValue(new Error('network'))
    const wrapper = mountCard({ approval: required() })

    await buttons(wrapper)[0].trigger('click')
    await flushPromises()

    expect(wrapper.classes()).toContain('is-pending')
    expect(buttons(wrapper)).toHaveLength(2)
    expect(buttons(wrapper).every(b => !(b.element as HTMLButtonElement).disabled)).toBe(true)
    expect(wrapper.emitted('decided')).toBeUndefined()
  })

  it('决定进行中不响应第二次点击', async () => {
    let resolveFirst: (value: R<boolean>) => void = () => {}
    vi.mocked(decideToolApproval).mockImplementation(
      () => new Promise<R<boolean>>(resolve => { resolveFirst = resolve }),
    )
    const wrapper = mountCard({ approval: required() })

    void buttons(wrapper)[0].trigger('click')
    await flushPromises()
    void buttons(wrapper)[0].trigger('click')
    await flushPromises()

    expect(decideToolApproval).toHaveBeenCalledTimes(1)

    resolveFirst(ok(true))
    await flushPromises()

    expect(wrapper.classes()).toContain('is-approved')
  })

  it.each([
    ['APPROVED', 'is-approved', 'chat.approval.approved', 'success'],
    ['REJECTED', 'is-rejected', 'chat.approval.rejected', 'danger'],
    ['TIMEOUT', 'is-timeout', 'chat.approval.timeout', 'info'],
    ['UNAVAILABLE', 'is-unavailable', 'chat.approval.unavailable', 'info'],
  ])('结果事件 %s：离开待确认态、收起按钮并显示结论', (outcome, cls, text, tagType) => {
    const wrapper = mountCard({ approval: required(), result: result(outcome as ToolApprovalOutcome) })

    expect(wrapper.classes()).toContain(cls)
    expect(wrapper.find('.stub-tag').text()).toBe(text)
    expect(wrapper.find('.stub-tag').attributes('data-type')).toBe(tagType)
    expect(buttons(wrapper)).toHaveLength(0)
    expect(wrapper.find('.approval-meta').text()).toContain('chat.approval.decidedBy')
    expect(wrapper.find('.approval-meta').text()).toContain('chat.approval.waited')
  })

  it('超时 / 通道不可用的结果没有决定人，不显示操作人', () => {
    const wrapper = mountCard({ approval: required(), result: result('TIMEOUT', { decidedBy: null }) })

    expect(wrapper.find('.approval-meta').text()).not.toContain('chat.approval.decidedBy')
    expect(wrapper.find('.approval-meta').text()).toContain('chat.approval.waited')
  })

  it('结果事件优先于本地倒计时：已过截止时间但结果是已批准，就显示已批准', () => {
    const wrapper = mountCard({
      approval: required({ expiresAt: Date.now() - 1000 }),
      result: result('APPROVED'),
    })

    expect(wrapper.classes()).toContain('is-approved')
    expect(wrapper.classes()).not.toContain('is-expired')
  })
})
