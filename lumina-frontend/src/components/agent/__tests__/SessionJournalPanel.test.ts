/**
 * 事件轨迹面板（SessionJournalPanel）
 *
 * 面板回答的是"这次执行到底把什么送给了模型、哪些工具结果不可信"：
 * 默认选中最近一次 Run；缺口与补出的结果必须显眼；切 Run 换事件明细；
 * 过期响应不能覆盖当前 Turn；失败可重试。
 */
import { describe, it, expect, vi, beforeEach } from 'vitest'
import { mount, flushPromises } from '@vue/test-utils'
import SessionJournalPanel from '../SessionJournalPanel.vue'
import { listSessionEvents, listSessionRuns, getSessionContext } from '@/api/modules/agent-trace'
import type { R } from '@/types/api'
import type {
  SessionContextVO as Context,
  SessionEventVO as EventRow,
  SessionRunVO as Run
} from '@/types/agent-trace'

vi.mock('vue-i18n', async (importOriginal) => ({
  ...(await importOriginal<typeof import('vue-i18n')>()),
  useI18n: () => ({
    t: (key: string, named?: Record<string, unknown>) => (named ? `${key}:${JSON.stringify(named)}` : key)
  })
}))
vi.mock('@/api/modules/agent-trace', () => ({
  listSessionRuns: vi.fn(),
  listSessionEvents: vi.fn(),
  getSessionContext: vi.fn()
}))

const stubs = {
  'el-tag': { props: { type: String, effect: String }, template: '<span class="stub-tag" :data-type="type"><slot /></span>' },
  'el-tooltip': { props: ['content'], template: '<span class="stub-tooltip" :data-content="content"><slot /></span>' },
  'el-alert': { props: ['type'], template: '<div class="stub-alert" :data-type="type"><slot name="title" /><slot /></div>' },
  'el-empty': { props: ['description'], template: '<div class="stub-empty">{{ description }}</div>' },
  'el-button': { emits: ['click'], template: '<button type="button" @click="$emit(\'click\')"><slot /></button>' },
  'el-table': { name: 'ElTable', props: ['data'], template: '<div class="stub-table" :data-count="data.length" />' }
}

function ok<T>(data: T): R<T> {
  return { code: 200, msg: 'ok', data, timestamp: Date.now() }
}

function run(overrides: Partial<Run> = {}): Run {
  return {
    runId: 'run-1',
    turnId: 'turn-1',
    runNo: 1,
    kind: 'INITIAL',
    status: 'SUCCESS',
    incomplete: false,
    agentName: '助手',
    agentType: 'react',
    userId: 5,
    createTime: '2026-12-23T10:00:00',
    finishTime: '2026-12-23T10:00:05',
    modelCalls: 2,
    toolCalls: 1,
    unfinishedToolCalls: [],
    ...overrides
  }
}

function event(seq: number, eventType: string, payload: EventRow['payload'] = {}): EventRow {
  return {
    seq,
    runId: 'run-2',
    runNo: 2,
    eventType,
    messageId: null,
    toolCallId: null,
    modelVisible: false,
    createTime: '2026-12-23T10:00:00.123',
    payload
  }
}

function context(overrides: Partial<Context> = {}): Context {
  return {
    turnId: 'turn-1',
    complete: true,
    incompleteReason: null,
    droppedBlocks: 0,
    messageCount: 4,
    messages: [
      { role: 'SYSTEM', name: 'system', text: '你是助手', toolCalls: [], toolResult: null, synthetic: null },
      { role: 'USER', name: 'user', text: '查一下天气', toolCalls: [], toolResult: null, synthetic: null },
      {
        role: 'ASSISTANT',
        name: '助手',
        text: '',
        toolCalls: [{ id: 'call-1', name: 'echo' }],
        toolResult: null,
        synthetic: null
      },
      {
        role: 'TOOL',
        name: 'echo',
        text: '',
        toolCalls: [],
        toolResult: { id: 'call-1', name: 'echo', state: 'INTERRUPTED', text: '（结果未知）' },
        synthetic: 'unknown'
      }
    ],
    gaps: [
      { toolCallId: 'call-1', toolName: 'echo', outcome: 'unknown', detail: '工具调用意图已落盘，没有任何结果事件' }
    ],
    ...overrides
  }
}

function mountPanel(turnId = 'turn-1') {
  return mount(SessionJournalPanel, {
    props: { turnId },
    global: { stubs, directives: { loading: {} } }
  })
}

/** 两次 Run：第一次成功，第二次是还在跑的续跑（有未结束的工具调用） */
function stubHappyPath() {
  vi.mocked(listSessionRuns).mockResolvedValue(ok([
    run(),
    run({ runId: 'run-2', runNo: 2, kind: 'RESUME', status: 'RUNNING', modelCalls: null, toolCalls: null,
      unfinishedToolCalls: [{ toolCallId: 'call-9', toolName: 'send_mail' }] })
  ]))
  vi.mocked(getSessionContext).mockResolvedValue(ok(context()))
  vi.mocked(listSessionEvents).mockImplementation(async (runId: string) =>
    ok(runId === 'run-2'
      ? [event(1, 'RUN_RESUMED', { inputText: '继续' }), event(2, 'MODEL_INPUT', { call: 1, count: 4, keep: 0 })]
      : [event(1, 'RUN_STARTED')]))
}

beforeEach(() => {
  vi.mocked(listSessionRuns).mockReset()
  vi.mocked(listSessionEvents).mockReset()
  vi.mocked(getSessionContext).mockReset()
})

describe('SessionJournalPanel', () => {
  it('默认选中最近一次 Run，Run 条上带类型、状态、统计与未结束的调用', async () => {
    stubHappyPath()
    const wrapper = mountPanel()
    await flushPromises()

    const buttons = wrapper.findAll('.journal-panel__run')
    expect(buttons).toHaveLength(2)
    expect(buttons[0].classes()).not.toContain('is-active')
    expect(buttons[0].attributes('aria-pressed')).toBe('false')
    expect(buttons[0].text()).toContain('journal.run:{"no":1}')
    expect(buttons[0].text()).toContain('journal.runStatus.SUCCESS')
    expect(buttons[0].text()).toContain('journal.calls:{"model":2,"tool":1}')
    expect(buttons[0].text()).not.toContain('journal.kind.RESUME')

    expect(buttons[1].classes()).toContain('is-active')
    expect(buttons[1].attributes('aria-pressed')).toBe('true')
    expect(buttons[1].text()).toContain('journal.kind.RESUME')
    expect(buttons[1].text()).toContain('journal.runStatus.RUNNING')
    // 没有 RUN_FINISHED 的 Run 没有统计：不显示成 "0 次模型调用"（调用次数未知）
    expect(buttons[1].text()).not.toContain('journal.calls')
    expect(buttons[1].text()).toContain('journal.unfinished:{"count":1}')
  })

  it('事件明细是选中 Run 的事件', async () => {
    stubHappyPath()
    const wrapper = mountPanel()
    await flushPromises()

    expect(listSessionEvents).toHaveBeenCalledWith('run-2')
    expect(wrapper.find('.stub-table').attributes('data-count')).toBe('2')

    await wrapper.findAll('.journal-panel__run')[0].trigger('click')
    await flushPromises()

    expect(listSessionEvents).toHaveBeenLastCalledWith('run-1')
    expect(wrapper.find('.stub-table').attributes('data-count')).toBe('1')
    expect(wrapper.findAll('.journal-panel__run')[0].attributes('aria-pressed')).toBe('true')
  })

  it('结果未知的工具调用置顶提示，补出的结果在上下文里标明', async () => {
    stubHappyPath()
    const wrapper = mountPanel()
    await flushPromises()

    const warning = wrapper.find('.stub-alert[data-type="warning"]')
    expect(warning.text()).toContain('journal.gapsTitle:{"count":1}')
    expect(warning.text()).toContain('echo')
    expect(warning.text()).toContain('journal.gap.unknown')
    expect(warning.text()).toContain('工具调用意图已落盘，没有任何结果事件')

    const messages = wrapper.findAll('.journal-panel__message')
    expect(messages).toHaveLength(4)
    expect(messages.map(m => m.classes().find(c => c.startsWith('is-'))))
      .toEqual(['is-system', 'is-user', 'is-assistant', 'is-tool'])
    expect(messages[0].text()).toContain('journal.role.SYSTEM')
    expect(messages[0].text()).toContain('你是助手')
    // 工具调用块：名字与调用标记
    expect(messages[2].text()).toContain('journal.toolCall echo')
    // 补出的工具结果：状态 + 缺口标记都可见
    expect(messages[3].text()).toContain('journal.state.INTERRUPTED')
    expect(messages[3].text()).toContain('journal.syntheticUnknown')
    expect(messages[3].text()).toContain('（结果未知）')
    expect(messages[0].text()).not.toContain('journal.synthetic')
    expect(wrapper.text()).toContain('journal.complete')
    expect(wrapper.text()).toContain('journal.messageCount:{"count":4}')
  })

  it('只带工具调用的助手消息不补正文占位符，没有正文的结果消息才显示占位符', async () => {
    vi.mocked(listSessionRuns).mockResolvedValue(ok([run()]))
    vi.mocked(getSessionContext).mockResolvedValue(ok(context({
      messageCount: 3,
      messages: [
        { role: 'SYSTEM', name: 'system', text: '你是助手', toolCalls: [], toolResult: null, synthetic: null },
        { role: 'ASSISTANT', name: '助手', text: '', toolCalls: [{ id: 'call-1', name: 'echo' }], toolResult: null, synthetic: null },
        { role: 'TOOL', name: 'echo', text: '', toolCalls: [], toolResult: { id: 'call-1', name: 'echo', state: 'INTERRUPTED', text: '' }, synthetic: 'unknown' }
      ],
      gaps: []
    })))
    vi.mocked(listSessionEvents).mockResolvedValue(ok([]))
    const wrapper = mountPanel()
    await flushPromises()

    const messages = wrapper.findAll('.journal-panel__message')
    expect(messages).toHaveLength(3)
    // 助手消息：调用块已经在标题行，正文位置不再多出一个 "-"
    expect(messages[1].find('.journal-panel__message-head').text()).toContain('journal.toolCall echo')
    expect(messages[1].find('.journal-panel__text').exists()).toBe(false)
    expect(messages[1].find('.journal-panel__muted').exists()).toBe(false)
    // 工具结果消息：连结果文本都没有，如实留占位符
    expect(messages[2].find('.journal-panel__muted').text()).toBe('-')
  })

  it('轨迹不完整时给出警示与原因', async () => {
    vi.mocked(listSessionRuns).mockResolvedValue(ok([run()]))
    vi.mocked(getSessionContext).mockResolvedValue(ok(context({
      complete: false,
      incompleteReason: '模型输入（事件 2）超过存储上限，无法原样重放',
      droppedBlocks: 2
    })))
    vi.mocked(listSessionEvents).mockResolvedValue(ok([]))
    const wrapper = mountPanel()
    await flushPromises()

    expect(wrapper.text()).not.toContain('journal.complete')
    const tooltip = wrapper.find('.stub-tooltip')
    expect(tooltip.text()).toContain('journal.incomplete')
    expect(tooltip.attributes('data-content'))
      .toBe('模型输入（事件 2）超过存储上限，无法原样重放；journal.droppedBlocks:{"count":2}')
  })

  it('没有事件轨迹（没进入 Agent 或早于上线）时是空状态，不去查事件明细', async () => {
    vi.mocked(listSessionRuns).mockResolvedValue(ok([]))
    vi.mocked(getSessionContext).mockResolvedValue(ok(context({ messageCount: 0, messages: [], gaps: [] })))
    const wrapper = mountPanel()
    await flushPromises()

    expect(wrapper.find('.stub-empty').text()).toContain('journal.noEvents')
    expect(wrapper.find('.stub-table').exists()).toBe(false)
    expect(listSessionEvents).not.toHaveBeenCalled()
  })

  it('还没有 RUN_FINISHED 的 Run（执行中 / 中途被杀）：未结束调用为 null 时照常渲染', async () => {
    // 后端对没有 RUN_FINISHED 的 Run 给 unfinishedToolCalls = null（续跑对话框看中断的任务时就是这种数据）
    vi.mocked(listSessionRuns).mockResolvedValue(ok([
      run({ runId: 'run-1', status: 'RUNNING', finishTime: null, modelCalls: null, toolCalls: null,
        unfinishedToolCalls: null })
    ]))
    vi.mocked(getSessionContext).mockResolvedValue(ok(context()))
    vi.mocked(listSessionEvents).mockResolvedValue(ok([event(1, 'RUN_STARTED')]))
    const wrapper = mountPanel()
    await flushPromises()

    const buttons = wrapper.findAll('.journal-panel__run')
    expect(buttons).toHaveLength(1)
    expect(buttons[0].text()).toContain('journal.runStatus.RUNNING')
    expect(buttons[0].text()).not.toContain('journal.calls')
    expect(buttons[0].text()).not.toContain('journal.unfinished')
  })

  it('加载失败可重试', async () => {
    vi.mocked(listSessionRuns).mockRejectedValueOnce(new Error('500'))
    vi.mocked(getSessionContext).mockResolvedValue(ok(context()))
    const wrapper = mountPanel()
    await flushPromises()

    const alert = wrapper.find('.stub-alert[data-type="error"]')
    expect(alert.text()).toContain('journal.loadFailed')
    expect(wrapper.find('.stub-table').exists()).toBe(false)

    stubHappyPath()
    await alert.find('button').trigger('click')
    await flushPromises()

    expect(wrapper.find('.stub-alert[data-type="error"]').exists()).toBe(false)
    expect(wrapper.findAll('.journal-panel__run')).toHaveLength(2)
  })

  it('长消息默认折叠，点开才展开', async () => {
    vi.mocked(listSessionRuns).mockResolvedValue(ok([run()]))
    vi.mocked(getSessionContext).mockResolvedValue(ok(context({
      messageCount: 1,
      messages: [{ role: 'USER', name: 'user', text: '长'.repeat(600), toolCalls: [], toolResult: null, synthetic: null }],
      gaps: []
    })))
    vi.mocked(listSessionEvents).mockResolvedValue(ok([]))
    const wrapper = mountPanel()
    await flushPromises()

    const text = () => wrapper.find('.journal-panel__text')
    const toggle = () => wrapper.find('.journal-panel__toggle')
    expect(text().classes()).toContain('is-clamped')
    expect(toggle().text()).toBe('common.expand')
    expect(toggle().attributes('aria-expanded')).toBe('false')

    await toggle().trigger('click')
    expect(text().classes()).not.toContain('is-clamped')
    expect(toggle().text()).toBe('common.collapse')
    expect(toggle().attributes('aria-expanded')).toBe('true')

    await toggle().trigger('click')
    expect(text().classes()).toContain('is-clamped')
  })

  it('切换 Turn 后，先发出的旧请求晚到也不会覆盖当前数据', async () => {
    let resolveOld: (value: R<Run[]>) => void = () => {}
    vi.mocked(listSessionRuns)
      .mockImplementationOnce(() => new Promise<R<Run[]>>(resolve => { resolveOld = resolve }))
      .mockResolvedValue(ok([run({ runId: 'new-run', turnId: 'turn-2' })]))
    vi.mocked(getSessionContext).mockResolvedValue(ok(context({ messageCount: 0, messages: [], gaps: [] })))
    vi.mocked(listSessionEvents).mockResolvedValue(ok([]))
    const wrapper = mountPanel('turn-1')

    await wrapper.setProps({ turnId: 'turn-2' })
    await flushPromises()
    expect(wrapper.findAll('.journal-panel__run')).toHaveLength(1)
    expect(listSessionEvents).toHaveBeenLastCalledWith('new-run')

    // 旧 Turn 的响应这时才到
    resolveOld(ok([run({ runId: 'stale-run' }), run({ runId: 'stale-run-2' })]))
    await flushPromises()
    expect(wrapper.findAll('.journal-panel__run')).toHaveLength(1)
    expect(listSessionEvents).not.toHaveBeenCalledWith('stale-run')
  })

  describe('执行中的静默刷新（推理链详情页每 3 秒调一次）', () => {
    interface PanelVm {
      refresh: () => Promise<void>
      loading: boolean
    }
    const vmOf = (wrapper: { vm: unknown }) => wrapper.vm as unknown as PanelVm

    it('不转圈、不收起已展开的长消息、保留选中的 Run；新的事件接在后面', async () => {
      vi.mocked(listSessionRuns).mockResolvedValue(ok([
        run({ runId: 'run-1', status: 'RUNNING', finishTime: null, modelCalls: null, toolCalls: null,
          unfinishedToolCalls: null })
      ]))
      vi.mocked(getSessionContext).mockResolvedValue(ok(context({
        messageCount: 1,
        messages: [{ role: 'USER', name: 'user', text: '长'.repeat(600), toolCalls: [], toolResult: null, synthetic: null }],
        gaps: []
      })))
      vi.mocked(listSessionEvents).mockResolvedValue(ok([event(1, 'RUN_STARTED')]))
      const wrapper = mountPanel()
      await flushPromises()

      // 用户点开了一条长消息
      await wrapper.find('.journal-panel__toggle').trigger('click')
      expect(wrapper.find('.journal-panel__text').classes()).not.toContain('is-clamped')

      // 执行往前走了一步
      vi.mocked(listSessionEvents).mockResolvedValue(ok([event(1, 'RUN_STARTED'), event(2, 'MODEL_INPUT', { call: 1 })]))
      const refreshing = vmOf(wrapper).refresh()
      // 刷新途中不转圈（转圈会把整块内容盖掉）
      expect(vmOf(wrapper).loading).toBe(false)
      await refreshing

      expect(wrapper.find('.stub-table').attributes('data-count')).toBe('2')
      expect(wrapper.find('.journal-panel__text').classes()).not.toContain('is-clamped')
      expect(wrapper.find('.journal-panel__toggle').attributes('aria-expanded')).toBe('true')
      expect(wrapper.findAll('.journal-panel__run')[0].attributes('aria-pressed')).toBe('true')
      expect(listSessionRuns).toHaveBeenCalledTimes(2)
    })

    it('首次加载还在途时让开（抢它的序号会让那次加载的转圈永远不停）', async () => {
      let resolveFirst: (value: R<Run[]>) => void = () => {}
      // 泛型写在变量上：紧跟在上一行后面时，esbuild 会把 new Promise<R<Run[]>>(…) 读成 new Promise() < R(…)
      const firstLoad: Promise<R<Run[]>> = new Promise((resolve) => { resolveFirst = resolve })
      vi.mocked(listSessionRuns).mockImplementationOnce(() => firstLoad)
      vi.mocked(getSessionContext).mockResolvedValue(ok(context()))
      const wrapper = mountPanel()

      await vmOf(wrapper).refresh()
      expect(listSessionRuns).toHaveBeenCalledTimes(1)
      expect(vmOf(wrapper).loading).toBe(true)

      resolveFirst(ok([run()]))
      await flushPromises()
      expect(vmOf(wrapper).loading).toBe(false)
      expect(wrapper.findAll('.journal-panel__run')).toHaveLength(1)
    })

    it('刷新失败保留当前内容，不切到错误态', async () => {
      stubHappyPath()
      const wrapper = mountPanel()
      await flushPromises()

      vi.mocked(listSessionRuns).mockRejectedValueOnce(new Error('500'))
      await vmOf(wrapper).refresh()

      expect(wrapper.find('.stub-alert[data-type="error"]').exists()).toBe(false)
      expect(wrapper.findAll('.journal-panel__run')).toHaveLength(2)
      expect(wrapper.find('.stub-table').attributes('data-count')).toBe('2')
    })

    it('执行还在进行中：写了意图没返回的调用按"正在执行"提示，不说成结果未知', async () => {
      // 后端对执行中的 Trace（Trace 行是 RUNNING）给出 in_flight 缺口
      vi.mocked(listSessionRuns).mockResolvedValue(ok([
        run({ runId: 'run-1', status: 'RUNNING', finishTime: null, modelCalls: null, toolCalls: null,
          unfinishedToolCalls: null })
      ]))
      vi.mocked(getSessionContext).mockResolvedValue(ok(context({
        gaps: [{ toolCallId: 'call-1', toolName: 'echo', outcome: 'in_flight', detail: '工具调用已开始，结果还没有返回' }],
        messages: [
          { role: 'SYSTEM', name: 'system', text: '你是助手', toolCalls: [], toolResult: null, synthetic: null },
          { role: 'USER', name: 'user', text: '查一下天气', toolCalls: [], toolResult: null, synthetic: null },
          {
            role: 'ASSISTANT',
            name: '助手',
            text: '',
            toolCalls: [{ id: 'call-1', name: 'echo' }],
            toolResult: null,
            synthetic: null
          },
          {
            role: 'TOOL',
            name: 'echo',
            text: '',
            toolCalls: [],
            toolResult: { id: 'call-1', name: 'echo', state: 'RUNNING', text: '结果还没有返回' },
            synthetic: 'in_flight'
          }
        ]
      })))
      vi.mocked(listSessionEvents).mockResolvedValue(ok([]))
      const wrapper = mountPanel()
      await flushPromises()

      // 置顶提示是信息级的"正在执行"，不是警示级的"结果未知"
      const alert = wrapper.find('.stub-alert')
      expect(alert.attributes('data-type')).toBe('info')
      expect(alert.text()).toContain('journal.inFlightTitle:{"count":1}')
      expect(alert.text()).toContain('journal.gap.in_flight')
      expect(alert.text()).not.toContain('journal.gapsTitle')
      const tool = wrapper.findAll('.journal-panel__message')[3]
      expect(tool.text()).toContain('journal.syntheticInFlight')
      expect(tool.text()).toContain('journal.state.RUNNING')
    })
  })
})
