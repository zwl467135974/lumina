/**
 * 推理链页
 *
 * 两件事：
 * 1. 详情页是事件轨迹面板的接入点——面板按 Turn 取数（异步任务的 Turn 是任务 UUID，交互式执行是本次 Trace UUID），
 *    传错了面板就是空的，而空状态看起来和"没有轨迹"一模一样；
 * 2. 开始执行即落库之后，页面上会读到"执行中"和"已中断"两种非终态 / 非正常的行——
 *    执行中的详情要跟着执行刷新，中断的详情要把"结果未知"讲清楚并给出处理入口。
 */
import { describe, it, expect, vi, beforeEach, afterEach } from 'vitest'
import { shallowMount, flushPromises } from '@vue/test-utils'
import type { Mock } from 'vitest'
import { createPinia, setActivePinia } from 'pinia'

const { push, panelRefresh } = vi.hoisted(() => ({ push: vi.fn(), panelRefresh: vi.fn() }))

vi.mock('vue-router', () => ({ useRoute: () => ({ query: {} }), useRouter: () => ({ push }) }))
vi.mock('vue-i18n', () => ({ useI18n: () => ({ t: (key: string) => key }) }))
vi.mock('@/api/modules/agent-trace', () => ({
  listAgentTraces: vi.fn(),
  getAgentTraceDetail: vi.fn(),
  listSessionRuns: vi.fn(),
  listSessionEvents: vi.fn(),
  getSessionContext: vi.fn()
}))
vi.mock('@/api/modules/agent', () => ({ listAgents: vi.fn() }))

import TracePage from '../trace.vue'
import SessionJournalPanel from '@/components/agent/SessionJournalPanel.vue'
import { usePermissionStore } from '@/stores'
import { listAgentTraces, getAgentTraceDetail, listSessionRuns } from '@/api/modules/agent-trace'
import { listAgents } from '@/api/modules/agent'
import { TRACE_STATUS_TAG } from '@/types/agent-trace'
import type { R, PageResult, AgentVO } from '@/types/api'
import type { AgentTraceVO } from '@/types/agent-trace'

function ok<T>(data: T): R<T> {
  return { code: 200, msg: 'ok', data, timestamp: Date.now() }
}

function emptyPage<T = AgentVO>(): PageResult<T> {
  return { list: [], total: 0, pageNum: 1, pageSize: 20, pages: 0 }
}

/** 把标题 / 文案渲染出来的替身：断言落在用户看得到的文字上 */
const stubs = {
  'el-card': { template: '<section class="stub-card"><header><slot name="header" /></header><slot /></section>' },
  // 列表表格的列插槽要 row：替身不渲染列内容，只验证详情区给面板传了什么
  'el-table-column': { template: '<div class="stub-column" />' },
  'el-alert': {
    props: ['type', 'title'],
    template: '<div class="stub-alert" :data-type="type"><b>{{ title }}</b><slot name="title" /><slot /></div>'
  },
  LumStatCard: {
    props: ['label', 'value', 'color'],
    template: '<div class="stub-stat" :data-color="color">{{ label }}: {{ value }}</div>'
  },
  'el-descriptions': { template: '<div><slot /></div>' },
  'el-descriptions-item': { props: ['label'], template: '<div class="stub-desc-item">{{ label }}: <slot /></div>' },
  'el-timeline': { template: '<div class="stub-timeline"><slot /></div>' },
  'el-timeline-item': { props: ['timestamp'], template: '<div class="stub-step">{{ timestamp }} | <slot /></div>' },
  'el-empty': { props: ['description'], template: '<div class="stub-empty">{{ description }}</div>' },
  SessionJournalPanel: {
    props: ['turnId'],
    setup() {
      return { refresh: panelRefresh }
    },
    template: '<div class="stub-panel" />'
  }
}

function trace(overrides: Partial<AgentTraceVO> = {}): AgentTraceVO {
  return {
    traceId: 1,
    traceUuid: 'trace-1',
    taskUuid: null,
    conversationUuid: null,
    agentId: 1,
    agentName: '通用助手',
    agentType: 'assistant',
    inputText: '你好',
    outputText: '你好！',
    status: 'SUCCESS',
    promptTokens: 3,
    completionTokens: 2,
    totalTokens: 5,
    durationMs: 4321,
    startedAt: null,
    finishedAt: null,
    steps: [],
    createTime: null,
    ...overrides
  }
}

interface PageVm {
  showDetail: (row: { traceUuid: string }) => Promise<void>
  backToList: () => void
  goToTasks: () => void
  loading: boolean
  selectedTrace: AgentTraceVO | null
}

const page = (wrapper: { vm: unknown }) => wrapper.vm as unknown as PageVm

const mounted: Array<{ unmount: () => void }> = []

function mountPage() {
  const wrapper = shallowMount(TracePage, { global: { stubs, directives: { loading: {} } } })
  mounted.push(wrapper)
  return wrapper
}

async function openDetail(data: AgentTraceVO) {
  ;(getAgentTraceDetail as Mock).mockResolvedValue(ok(data))
  const wrapper = mountPage()
  await flushPromises()
  await page(wrapper).showDetail({ traceUuid: data.traceUuid })
  await flushPromises()
  return wrapper
}

/** 假定时器下 flushPromises 自己也挂在定时器上：改用推进 0 毫秒把微任务冲干净 */
async function openDetailFake(data: AgentTraceVO) {
  ;(getAgentTraceDetail as Mock).mockResolvedValue(ok(data))
  const wrapper = mountPage()
  await vi.advanceTimersByTimeAsync(0)
  await page(wrapper).showDetail({ traceUuid: data.traceUuid })
  await vi.advanceTimersByTimeAsync(0)
  return wrapper
}

const statCards = (wrapper: ReturnType<typeof mountPage>) => wrapper.findAll('.stub-stat')

beforeEach(() => {
  setActivePinia(createPinia())
  push.mockReset()
  panelRefresh.mockReset()
  vi.mocked(listAgents).mockReset()
  vi.mocked(listAgentTraces).mockReset()
  vi.mocked(getAgentTraceDetail).mockReset()
  vi.mocked(listAgents).mockResolvedValue(ok(emptyPage()))
  vi.mocked(listAgentTraces).mockResolvedValue(ok<PageResult<AgentTraceVO>>(emptyPage()))
})

afterEach(() => {
  // 卸载会停掉自动刷新的定时器，不带进后面的用例
  while (mounted.length) mounted.pop()?.unmount()
  vi.useRealTimers()
})

describe('推理链详情页的事件轨迹', () => {
  it('异步任务：面板按任务 UUID 取数', async () => {
    const wrapper = await openDetail(trace({ traceUuid: 'trace-1', taskUuid: 'task-9' }))

    const panel = wrapper.findComponent(SessionJournalPanel)
    expect(panel.exists()).toBe(true)
    expect(panel.props('turnId')).toBe('task-9')
  })

  it('交互式执行：没有任务 UUID，面板按本次 Trace UUID 取数', async () => {
    const wrapper = await openDetail(trace({ traceUuid: 'trace-2', taskUuid: null }))

    expect(wrapper.findComponent(SessionJournalPanel).props('turnId')).toBe('trace-2')
  })

  it('内部 LLM 调用（复杂度路由）：不挂事件轨迹面板', async () => {
    // 内部调用的 Trace 行带着任务的 task_uuid——按它取数会把主执行的事件轨迹挂在这条内部调用名下
    const wrapper = await openDetail(trace({ traceUuid: 'trace-3', taskUuid: 'task-9', agentType: 'INTERNAL_LLM' }))

    expect(wrapper.findComponent(SessionJournalPanel).exists()).toBe(false)
    expect(listSessionRuns).not.toHaveBeenCalled()
  })

  it('详情页自己不直接取事件数据（都交给面板）', async () => {
    await openDetail(trace({ traceUuid: 'trace-1', taskUuid: 'task-9' }))

    expect(listSessionRuns).not.toHaveBeenCalled()
  })
})

describe('已中断的推理链', () => {
  it('状态映射里有「已中断」，与执行中、失败区分开', () => {
    expect(TRACE_STATUS_TAG.INTERRUPTED).toEqual({ label: '已中断', color: 'warning' })
    expect(TRACE_STATUS_TAG.RUNNING.label).toBe('执行中')
    expect(TRACE_STATUS_TAG.FAILED.label).toBe('失败')
  })

  it('讲清楚"结果未知"，不用一个 "-" 把中断原因吞掉', async () => {
    const wrapper = await openDetail(trace({
      status: 'INTERRUPTED',
      outputText: '执行实例心跳消失（重启/崩溃），执行中断（结果未知：仅幂等操作可安全重试）',
      finishedAt: '2026-12-24T10:00:05'
    }))

    const alert = wrapper.find('.stub-alert[data-type="warning"]')
    expect(alert.text()).toContain('已中断：结果未知')
    expect(alert.text()).toContain('只有只读操作可以安全地重做')
    // 中断原因来自后端，落在"输出"里
    expect(wrapper.find('.stub-desc-item:nth-of-type(2)').text()).toContain('执行实例心跳消失')
    // 状态卡不是"危险"（不是失败），也不是"成功"
    expect(statCards(wrapper)[0].attributes('data-color')).toBe('warning')
    expect(statCards(wrapper)[0].text()).toBe('状态: 已中断')
    // 耗时用落库的值，不再跟着时间走
    expect(statCards(wrapper)[2].text()).toBe('耗时: 4321ms')
  })

  it('交互式执行被中断：没有任务，不给任务页入口', async () => {
    const wrapper = await openDetail(trace({ status: 'INTERRUPTED', outputText: '执行未正常结束', taskUuid: null }))

    expect(wrapper.text()).not.toContain('异步任务')
  })

  it('异步任务被中断：给出任务页入口（要有续跑权限），并带上任务 UUID 方便对照', async () => {
    usePermissionStore().setPermissions(['agent:task-resume'])
    const wrapper = await openDetail(trace({ status: 'INTERRUPTED', outputText: 'x', taskUuid: 'task-77' }))

    expect(wrapper.text()).toContain('任务 task-77')
    page(wrapper).goToTasks()
    expect(push).toHaveBeenCalledWith({ name: 'AgentTasks' })
  })

  it('没有续跑权限时不显示入口（任务页的续跑按钮同样按权限显示）', async () => {
    const wrapper = await openDetail(trace({ status: 'INTERRUPTED', outputText: 'x', taskUuid: 'task-77' }))

    expect(wrapper.text()).not.toContain('到「异步任务」续跑')
    expect(wrapper.text()).toContain('任务 task-77')
  })
})

describe('执行中的推理链', () => {
  it('明细：告知正在刷新，输出与步骤的占位按"执行中"给，耗时跟着时间走', async () => {
    vi.useFakeTimers()
    const wrapper = await openDetailFake(trace({
      status: 'RUNNING',
      outputText: null,
      steps: [{ seq: 1, type: 'REASONING', name: 'LLM 推理', input: null, output: null, promptTokens: 20, completionTokens: 5, durationMs: 1500 }]
    }))

    expect(wrapper.find('.stub-alert[data-type="info"]').text()).toContain('执行中')
    const items = wrapper.findAll('.stub-desc-item')
    expect(items[1].text()).toBe('输出: 执行中，最终回复还没有落下')
    // 已记下的步骤后面挂一个"进行中"的节点
    const steps = wrapper.findAll('.stub-step')
    expect(steps).toHaveLength(2)
    expect(steps[0].text()).toContain('1500ms')
    expect(steps[0].text()).toContain('LLM 推理')
    expect(steps[1].text()).toContain('进行中')
    expect(statCards(wrapper)[0].text()).toBe('状态: 执行中')
    expect(statCards(wrapper)[2].text()).toBe('耗时: 4321ms')

    await vi.advanceTimersByTimeAsync(2000)
    expect(statCards(wrapper)[2].text()).toBe('耗时: 6321ms')
  })

  it('还没有步骤：显示"等待第一步"，不是"暂无推理步骤数据"', async () => {
    const wrapper = await openDetail(trace({ status: 'RUNNING', outputText: null, steps: null, durationMs: 800 }))

    expect(wrapper.find('.stub-empty').text()).toBe('执行中，等待第一步…')
    expect(wrapper.find('.stub-timeline').exists()).toBe(false)
    expect(statCards(wrapper)[3].text()).toBe('步骤数: 0')
  })

  it('每 3 秒刷新详情，并带着事件轨迹面板一起刷新', async () => {
    vi.useFakeTimers()
    await openDetailFake(trace({ status: 'RUNNING', outputText: null, steps: null }))
    expect(getAgentTraceDetail).toHaveBeenCalledTimes(1)

    await vi.advanceTimersByTimeAsync(3000)

    expect(getAgentTraceDetail).toHaveBeenCalledTimes(2)
    expect(panelRefresh).toHaveBeenCalledTimes(1)
  })

  it('刷新拿到终态后停表，页面换成最终状态', async () => {
    vi.useFakeTimers()
    const wrapper = await openDetailFake(trace({ status: 'RUNNING', outputText: null, steps: null }))

    ;(getAgentTraceDetail as Mock).mockResolvedValue(ok(trace({
      status: 'SUCCESS',
      outputText: '完成了',
      steps: [{ seq: 1, type: 'REASONING', name: 'LLM 推理', input: null, output: null, promptTokens: 20, completionTokens: 5, durationMs: 1500 }]
    })))
    await vi.advanceTimersByTimeAsync(3000)
    expect(wrapper.find('.stub-desc-item:nth-of-type(2)').text()).toBe('输出: 完成了')
    expect(wrapper.find('.stub-alert[data-type="info"]').exists()).toBe(false)
    expect(wrapper.findAll('.stub-step')).toHaveLength(1)

    await vi.advanceTimersByTimeAsync(9000)
    expect(getAgentTraceDetail).toHaveBeenCalledTimes(2)
    expect(panelRefresh).toHaveBeenCalledTimes(1)
  })

  it('刷新失败不打扰：保留当前内容，下个周期接着试', async () => {
    vi.useFakeTimers()
    const wrapper = await openDetailFake(trace({ status: 'RUNNING', outputText: null, steps: null }))

    ;(getAgentTraceDetail as Mock).mockRejectedValueOnce(new Error('网络抖动'))
    await vi.advanceTimersByTimeAsync(3000)
    expect(page(wrapper).selectedTrace?.status).toBe('RUNNING')
    expect(wrapper.find('.stub-empty').text()).toBe('执行中，等待第一步…')

    ;(getAgentTraceDetail as Mock).mockResolvedValue(ok(trace({ status: 'SUCCESS', outputText: '完成了' })))
    await vi.advanceTimersByTimeAsync(3000)
    expect(page(wrapper).selectedTrace?.status).toBe('SUCCESS')
  })

  it('返回列表后不再刷新；晚到的详情响应也不会把详情重新打开', async () => {
    vi.useFakeTimers()
    const wrapper = await openDetailFake(trace({ status: 'RUNNING', outputText: null, steps: null }))

    page(wrapper).backToList()
    await vi.advanceTimersByTimeAsync(9000)
    expect(getAgentTraceDetail).toHaveBeenCalledTimes(1)

    let resolveLate: (value: R<AgentTraceVO>) => void = () => {}
    ;(getAgentTraceDetail as Mock).mockImplementationOnce(
      () => new Promise<R<AgentTraceVO>>(resolve => { resolveLate = resolve }))
    const opening = page(wrapper).showDetail({ traceUuid: 'trace-late' })
    page(wrapper).backToList()
    resolveLate(ok(trace({ traceUuid: 'trace-late', status: 'RUNNING' })))
    await opening
    await vi.advanceTimersByTimeAsync(9000)
    expect(page(wrapper).selectedTrace).toBeNull()
    expect(getAgentTraceDetail).toHaveBeenCalledTimes(2)
  })

  it('上一轮刷新还没回来时不叠加请求', async () => {
    vi.useFakeTimers()
    await openDetailFake(trace({ status: 'RUNNING', outputText: null, steps: null }))

    ;(getAgentTraceDetail as Mock).mockImplementationOnce(() => new Promise(() => {}))
    await vi.advanceTimersByTimeAsync(9000)
    expect(getAgentTraceDetail).toHaveBeenCalledTimes(2)
  })
})

describe('推理链列表', () => {
  it('有执行中的推理链时每 5 秒静默刷新，并在表头说明', async () => {
    vi.useFakeTimers()
    ;(listAgentTraces as Mock).mockResolvedValue(ok<PageResult<AgentTraceVO>>({
      list: [trace({ status: 'RUNNING' })], total: 1, pageNum: 1, pageSize: 20, pages: 1
    }))
    const wrapper = mountPage()
    await vi.advanceTimersByTimeAsync(0)
    expect(listAgentTraces).toHaveBeenCalledTimes(1)
    expect(wrapper.find('[role="status"]').text()).toContain('有执行中的推理链，每 5 秒自动刷新')

    // 自动刷新不转圈：请求挂起时 loading 也不置真
    ;(listAgentTraces as Mock).mockImplementationOnce(() => new Promise(() => {}))
    await vi.advanceTimersByTimeAsync(5000)
    expect(listAgentTraces).toHaveBeenCalledTimes(2)
    expect(page(wrapper).loading).toBe(false)

    // 都有终态了：停表
    ;(listAgentTraces as Mock).mockResolvedValue(ok<PageResult<AgentTraceVO>>({
      list: [trace({ status: 'SUCCESS' })], total: 1, pageNum: 1, pageSize: 20, pages: 1
    }))
    await vi.advanceTimersByTimeAsync(5000)
    expect(wrapper.find('[role="status"]').exists()).toBe(false)
    await vi.advanceTimersByTimeAsync(10000)
    expect(listAgentTraces).toHaveBeenCalledTimes(3)
  })

  it('没有执行中的行时不自动刷新', async () => {
    vi.useFakeTimers()
    mountPage()
    await vi.advanceTimersByTimeAsync(0)
    await vi.advanceTimersByTimeAsync(20000)

    expect(listAgentTraces).toHaveBeenCalledTimes(1)
  })

  it('打开详情后列表不再在后台刷新', async () => {
    vi.useFakeTimers()
    ;(listAgentTraces as Mock).mockResolvedValue(ok<PageResult<AgentTraceVO>>({
      list: [trace({ status: 'RUNNING' })], total: 1, pageNum: 1, pageSize: 20, pages: 1
    }))
    ;(getAgentTraceDetail as Mock).mockResolvedValue(ok(trace({ status: 'SUCCESS' })))
    const wrapper = mountPage()
    await vi.advanceTimersByTimeAsync(0)
    await page(wrapper).showDetail({ traceUuid: 'trace-1' })
    await vi.advanceTimersByTimeAsync(20000)

    expect(listAgentTraces).toHaveBeenCalledTimes(1)
    // 详情已是终态：详情也不刷新
    expect(getAgentTraceDetail).toHaveBeenCalledTimes(1)
  })
})
