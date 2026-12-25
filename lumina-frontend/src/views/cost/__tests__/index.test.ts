import { describe, it, expect, vi, beforeEach } from 'vitest'
import { shallowMount, flushPromises } from '@vue/test-utils'
import type { Mock } from 'vitest'
import { createPinia, setActivePinia } from 'pinia'
import { createI18n } from 'vue-i18n'
import zhCN from '@/locales/zh-CN'
import type { R } from '@/types/api'
import type {
  CostSummary,
  CostTrendPoint,
  CostAttribution,
  CostBucket,
  CostDimension
} from '@/api/modules/cost'

vi.mock('vue-router', () => ({ useRoute: () => ({ query: {} }), useRouter: () => ({ push: vi.fn() }) }))
vi.mock('@/api/modules/cost', () => ({
  getCostSummary: vi.fn(),
  getCostTrend: vi.fn(),
  getCostAttribution: vi.fn()
}))
vi.mock('vue-echarts', () => ({
  default: { name: 'VChart', props: ['option', 'autoresize'], template: '<div class="stub-chart" />' }
}))

import CostPage from '../index.vue'
import { getCostSummary, getCostTrend, getCostAttribution } from '@/api/modules/cost'
import { useAppStore } from '@/stores'

function ok<T>(data: T): R<T> {
  return { code: 200, msg: 'ok', data, timestamp: Date.now() }
}

/** 归因表只渲染一行：断言落在用户看得到的文字上 */
const stubs = (row: CostBucket | null) => ({
  PageHeader: { props: ['title', 'description'], template: '<header class="stub-header"><h1>{{ title }}</h1><slot /></header>' },
  LumStatCard: {
    props: ['label', 'value', 'suffix', 'icon', 'color'],
    template: '<div class="stub-stat" :data-color="color">{{ label }}: {{ value }}</div>'
  },
  'el-row': { template: '<div><slot /></div>' },
  'el-col': { template: '<div><slot /></div>' },
  'el-radio-group': {
    props: { modelValue: [String, Number] },
    emits: ['update:modelValue', 'change'],
    template: '<div class="stub-radio-group" :data-value="modelValue"><slot /></div>'
  },
  'el-radio-button': {
    props: { value: [String, Number] },
    template: '<label class="stub-radio" :data-value="value"><slot /></label>'
  },
  'el-alert': {
    props: ['type', 'title'],
    template: '<div class="stub-alert" :data-type="type"><b>{{ title }}</b><slot /></div>'
  },
  'el-card': { template: '<section class="stub-card"><header><slot name="header" /></header><slot /></section>' },
  'el-empty': { props: ['description'], template: '<div class="stub-empty">{{ description }}</div>' },
  'el-table': { template: '<div class="stub-table"><slot /></div>' },
  'el-table-column': {
    data: () => ({ row: row ?? {} }),
    template: '<div class="stub-col"><slot v-bind="{ row }" /></div>'
  },
  'el-text': { template: '<span class="stub-text"><slot /></span>' }
})

function summary(overrides: Partial<CostSummary> = {}): CostSummary {
  return {
    fromDate: '2026-11-26',
    toDate: '2026-12-25',
    currency: 'CNY',
    traceCount: 11,
    modelCalls: 30,
    toolCalls: 8,
    totalPromptTokens: 9000,
    cachedTokens: 1200,
    totalCompletionTokens: 1500,
    totalTokens: 10500,
    totalCost: 0.0276,
    fallbackPricedCalls: 30,
    defaultPricedCalls: 0,
    topAgents: [],
    ...overrides
  }
}

function bucket(overrides: Partial<CostBucket> = {}): CostBucket {
  return {
    key: '1',
    name: '通用助手',
    detail: null,
    calls: 12,
    inputTokens: 5000,
    cachedTokens: 0,
    outputTokens: 800,
    cost: 0.0148,
    percent: 53.66,
    failures: 0,
    durationMs: 24000,
    inputChars: null,
    resultChars: null,
    estTokens: null,
    lastActiveAt: '2026-12-25 10:00:00',
    ...overrides
  }
}

function attribution(overrides: Partial<CostAttribution> = {}): CostAttribution {
  return {
    fromDate: '2026-11-26',
    toDate: '2026-12-25',
    currency: 'CNY',
    totalCost: 0.0276,
    modelCalls: 30,
    toolCalls: 8,
    traces: 11,
    inputTokens: 9000,
    cachedTokens: 1200,
    outputTokens: 1500,
    totalTokens: 10500,
    fallbackPricedCalls: 30,
    defaultPricedCalls: 0,
    ledgerSince: '2026-12-25',
    byActorType: [
      bucket({ key: 'MAIN', name: null, calls: 20, cost: 0.02, percent: 72.46 }),
      bucket({ key: 'SUB_AGENT', name: null, calls: 10, cost: 0.0076, percent: 27.54 }),
      bucket({ key: 'INTERNAL_LLM', name: null, calls: 5, cost: 0, percent: 0 })
    ],
    byAgent: [bucket()],
    byConversation: [bucket({ key: '0198a1b2-c3d4-4e5f-8a6b-7c8d9e0f1a2b', name: null, cost: 0.006, percent: 21.74 })],
    bySubAgent: [bucket({ key: '检索助手', name: '检索助手', detail: '通用助手', cost: 0.0076, percent: 27.54 })],
    byModel: [bucket({ key: 'openai/deepseek-v4.1-flash-1214', name: 'deepseek-v4.1-flash-1214', detail: 'openai' })],
    byTool: [
      bucket({
        key: 'knowledge_search',
        name: 'knowledge_search',
        calls: 6,
        inputTokens: 0,
        outputTokens: 0,
        cost: null,
        percent: null,
        durationMs: 9000,
        inputChars: 1200,
        resultChars: 24000,
        estTokens: 12000
      })
    ],
    ...overrides
  }
}

const trend: CostTrendPoint[] = [
  { date: '2026-12-24', modelCalls: 10, promptTokens: 3000, completionTokens: 500, totalTokens: 3500, cost: 0.009 },
  { date: '2026-12-25', modelCalls: 20, promptTokens: 6000, completionTokens: 1000, totalTokens: 7000, cost: 0.0186 }
]

interface TrendOption {
  xAxis: { data: string[] }
  series: Array<{ name: string; data: number[]; itemStyle: { color?: string }; areaStyle?: { opacity: number } }>
}

interface PageVm {
  days: number
  dimension: CostDimension
  loadAll: () => Promise<void>
  trendOption: TrendOption | null
}

const page = (wrapper: { vm: unknown }) => wrapper.vm as unknown as PageVm

function mountPage(row: CostBucket | null = null) {
  return shallowMount(CostPage, {
    global: {
      stubs: stubs(row),
      directives: { loading: {} },
      plugins: [createI18n({ legacy: false, locale: 'zh-CN', messages: { 'zh-CN': zhCN } })]
    }
  })
}

/** 三条用例共用的取数：传 null 表示这个接口失败 */
function given(data: {
  summary?: CostSummary | null
  attribution?: CostAttribution | null
  trend?: CostTrendPoint[] | null
} = {}) {
  const respond = (api: Mock, value: unknown) =>
    value ? api.mockResolvedValue(ok(value)) : api.mockRejectedValue(new Error('500'))
  respond(getCostSummary as Mock, data.summary === undefined ? summary() : data.summary)
  respond(getCostAttribution as Mock, data.attribution === undefined ? attribution() : data.attribution)
  respond(getCostTrend as Mock, data.trend === undefined ? trend : data.trend)
}

const statCards = (wrapper: ReturnType<typeof mountPage>) => wrapper.findAll('.stub-stat')
const tableText = (wrapper: ReturnType<typeof mountPage>) => wrapper.find('.stub-table').text()

beforeEach(() => {
  setActivePinia(createPinia())
  vi.mocked(getCostSummary).mockReset()
  vi.mocked(getCostTrend).mockReset()
  vi.mocked(getCostAttribution).mockReset()
})

describe('成本仪表盘：概况', () => {
  it('四张概况卡与 Token 用量都取自汇总；默认查近 30 天，归因取前 10 项', async () => {
    given()
    const wrapper = mountPage()
    await flushPromises()

    expect(statCards(wrapper).map(card => card.text())).toEqual([
      '模型调用费用: ¥ 0.0276',
      '模型调用: 30',
      '执行数: 11',
      '工具调用: 8'
    ])
    const tokens = wrapper.find('[data-testid="token-breakdown"]').text()
    expect(tokens).toContain('Token 用量 10,500')
    expect(tokens).toContain('输入 9,000')
    expect(tokens).toContain('输出 1,500')
    expect(tokens).toContain('缓存命中 1,200')
    expect(getCostSummary).toHaveBeenCalledWith(30)
    expect(getCostAttribution).toHaveBeenCalledWith(30, 10)
    expect(getCostTrend).toHaveBeenCalledWith(30)
  })

  it('全部按模型定价：不显示"粗估"提示', async () => {
    given({ summary: summary({ fallbackPricedCalls: 0, defaultPricedCalls: 0 }) })
    const wrapper = mountPage()
    await flushPromises()

    expect(wrapper.find('[data-testid="unpriced-alert"]').exists()).toBe(false)
  })

  it('有调用没按模型定价：提示条讲清多少次、用的什么价', async () => {
    given({ summary: summary({ fallbackPricedCalls: 28, defaultPricedCalls: 2 }) })
    const wrapper = mountPage()
    await flushPromises()

    const alert = wrapper.find('[data-testid="unpriced-alert"]')
    expect(alert.attributes('data-type')).toBe('warning')
    expect(alert.find('b').text()).toBe('有 30 次调用没有按模型定价，费用只是粗估')
    expect(alert.text()).toContain('28 次用内置价')
    expect(alert.text()).toContain('2 次用兜底价')
    expect(alert.text()).toContain('已入账的不追溯')
  })

  it('只有兜底价时，不提内置价', async () => {
    given({ summary: summary({ fallbackPricedCalls: 0, defaultPricedCalls: 3 }) })
    const wrapper = mountPage()
    await flushPromises()

    const text = wrapper.find('[data-testid="unpriced-alert"]').text()
    expect(text).toContain('3 次用兜底价')
    expect(text).not.toContain('内置价')
  })

  it('账本起始日：讲清此前的消耗只有回填值', async () => {
    given()
    const wrapper = mountPage()
    await flushPromises()

    const note = wrapper.find('[data-testid="ledger-since"]')
    expect(note.text()).toContain('逐笔明细自 2026-12-25 起记录')
    expect(note.text()).toContain('升级前的会话消耗没有计入')
  })

  it('账本还没有逐笔明细：不显示起始日说明', async () => {
    given({ attribution: attribution({ ledgerSince: null }) })
    const wrapper = mountPage()
    await flushPromises()

    expect(wrapper.find('[data-testid="ledger-since"]').exists()).toBe(false)
  })

  it('汇总没取到：数字显示 "-"，不显示成 0', async () => {
    given({ summary: null, attribution: null, trend: null })
    const wrapper = mountPage()
    await flushPromises()

    expect(statCards(wrapper).map(card => card.text())).toEqual([
      '模型调用费用: -',
      '模型调用: -',
      '执行数: -',
      '工具调用: -'
    ])
    // 没有 Token 明细就不出这一行
    expect(wrapper.find('[data-testid="token-breakdown"]').exists()).toBe(false)
    expect(wrapper.find('[data-testid="unpriced-alert"]').exists()).toBe(false)
    // 没有归因数据：不出表格，各卡片给空态
    expect(wrapper.find('.stub-table').exists()).toBe(false)
    expect(wrapper.findAll('.stub-empty').length).toBeGreaterThan(0)
  })

  it('切范围：汇总、归因、趋势带着同一个天数一起换', async () => {
    given()
    const wrapper = mountPage()
    await flushPromises()
    expect(getCostSummary).toHaveBeenCalledTimes(1)

    page(wrapper).days = 7
    await page(wrapper).loadAll()

    expect(getCostSummary).toHaveBeenLastCalledWith(7)
    expect(getCostAttribution).toHaveBeenLastCalledWith(7, 10)
    expect(getCostTrend).toHaveBeenLastCalledWith(7)
  })

  it('切范围时上一档的响应晚到：不覆盖新范围的数字', async () => {
    given()
    const wrapper = mountPage()
    await flushPromises()

    let resolveOld: (value: R<CostSummary>) => void = () => {}
    ;(getCostSummary as Mock).mockImplementationOnce(
      () => new Promise<R<CostSummary>>(resolve => { resolveOld = resolve }))
    ;(getCostAttribution as Mock).mockResolvedValue(ok(attribution()))
    ;(getCostTrend as Mock).mockResolvedValue(ok(trend))
    page(wrapper).days = 7
    const slow = page(wrapper).loadAll()
    await flushPromises()

    // 用户没等：又切到近 90 天，这一档先回来了
    ;(getCostSummary as Mock).mockResolvedValue(ok(summary({ totalCost: 0.9, totalTokens: 900 })))
    page(wrapper).days = 90
    await page(wrapper).loadAll()
    expect(statCards(wrapper)[0].text()).toBe('模型调用费用: ¥ 0.9000')

    resolveOld(ok(summary({ totalCost: 0.07 })))
    await slow
    await flushPromises()
    expect(statCards(wrapper)[0].text()).toBe('模型调用费用: ¥ 0.9000')
  })
})

describe('成本仪表盘：费用构成', () => {
  it('按发起方画构成：没有费用的部分不占位，也不进图例', async () => {
    given()
    const wrapper = mountPage()
    await flushPromises()

    const composition = wrapper.find('[data-testid="composition"]')
    expect(composition.findAll('.cost-page__composition-segment')).toHaveLength(2)
    const legend = composition.findAll('.cost-page__legend-item').map(item => item.text())
    expect(legend).toHaveLength(2)
    expect(legend[0]).toContain('主 Agent')
    expect(legend[0]).toContain('20')
    expect(legend[0]).toContain('¥ 0.0200')
    expect(legend[0]).toContain('72.5%')
    expect(legend[1]).toContain('子 Agent')
    expect(legend[1]).toContain('¥ 0.0076')
    expect(composition.text()).not.toContain('内部 LLM 调用')
    // 读屏：构成的文字版
    expect(composition.find('[role="img"]').attributes('aria-label')).toBe('主 Agent 72.5, 子 Agent 27.5')
  })

  it('后端没给构成数据：显示空态，不报错', async () => {
    given({ attribution: attribution({ byActorType: null }) })
    const wrapper = mountPage()
    await flushPromises()

    expect(wrapper.find('[data-testid="composition"]').find('.stub-empty').exists()).toBe(true)
  })

  it('执行者类型没有对应文案：原样显示类型码', async () => {
    given({ attribution: attribution({ byActorType: [bucket({ key: 'EDGE_AGENT', name: null, cost: 0.01, percent: 100 })] }) })
    const wrapper = mountPage()
    await flushPromises()

    expect(wrapper.find('[data-testid="composition"]').text()).toContain('EDGE_AGENT')
    expect(wrapper.find('[data-testid="composition"]').text()).not.toContain('cost.actorType')
  })
})

describe('成本仪表盘：成本归因', () => {
  it('按 Agent：名称、ID、调用次数、Token、费用、占比', async () => {
    given()
    const row = attribution().byAgent![0]
    const wrapper = mountPage(row)
    await flushPromises()

    const text = tableText(wrapper)
    expect(text).toContain('通用助手')
    expect(text).toContain('ID 1')
    expect(text).toContain('12')
    expect(text).toContain('5,000 / 800')
    expect(text).toContain('¥ 0.0148')
    expect(text).toContain('53.7%')
    expect(text).toContain('24.0s')
    expect(text).toContain('2026-12-25 10:00')
    // 归因表的说明带着取数上限
    expect(wrapper.find('[data-testid="attribution"]').text()).toContain('取费用最高的前 10 项')
  })

  it('按子 Agent：标出所属的 Agent', async () => {
    given()
    const row = attribution().bySubAgent![0]
    const wrapper = mountPage(row)
    await flushPromises()
    page(wrapper).dimension = 'subAgent'
    await flushPromises()

    expect(tableText(wrapper)).toContain('检索助手')
    expect(tableText(wrapper)).toContain('所属 Agent：通用助手')
  })

  it('按会话：UUID 只露头尾；没有归属会话的执行归到"未关联会话"', async () => {
    given()
    const wrapper = mountPage(attribution().byConversation![0])
    await flushPromises()
    page(wrapper).dimension = 'conversation'
    await flushPromises()

    const text = tableText(wrapper)
    expect(text).toContain('0198a1b2…1a2b')
    expect(text).not.toContain('0198a1b2-c3d4')

    const orphan = mountPage(bucket({ key: '', name: null }))
    await flushPromises()
    page(orphan).dimension = 'conversation'
    await flushPromises()
    expect(tableText(orphan)).toContain('未关联会话')
  })

  it('按模型：模型名 + 所属协议；没记下模型的调用（协议与模型都是 default）显示"未知模型"', async () => {
    given({ attribution: attribution({ byModel: [
      bucket({ key: 'openai/deepseek-v4.1-flash-1214', name: 'deepseek-v4.1-flash-1214', detail: 'openai' }),
      bucket({ key: 'default/default', name: 'default', detail: 'default', cost: 0.0016, percent: 1.2 })
    ] }) })
    const wrapper = mountPage(attribution().byModel![0])
    await flushPromises()
    page(wrapper).dimension = 'model'
    await flushPromises()
    const text = tableText(wrapper)
    expect(text).toContain('deepseek-v4.1-flash-1214')
    expect(text).toContain('openai')
    expect(text).not.toContain('openai/deepseek')

    // 表格替身只渲染一行：换成 default/default 那一行再看文案
    const unknown = mountPage(bucket({ key: 'default/default', name: 'default', detail: 'default' }))
    await flushPromises()
    page(unknown).dimension = 'model'
    await flushPromises()
    expect(tableText(unknown)).toContain('未知模型')
  })

  it('按工具：换成入参 / 结果字符与上下文占用，不显示金额和占比', async () => {
    given()
    const wrapper = mountPage(attribution().byTool![0])
    await flushPromises()
    page(wrapper).dimension = 'tool'
    await flushPromises()

    const text = tableText(wrapper)
    expect(text).toContain('knowledge_search')
    expect(text).toContain('1,200')
    expect(text).toContain('24,000')
    expect(text).toContain('≈ 12,000')
    expect(text).not.toContain('¥')
    expect(text).not.toContain('%')
    // 工具维度的口径单独说明
    expect(wrapper.find('[data-testid="attribution"]').text()).toContain('工具调用没有直接费用')
  })

  it('有失败的调用：调用数旁边标出失败次数', async () => {
    given()
    const wrapper = mountPage(bucket({ calls: 12, failures: 3 }))
    await flushPromises()

    const text = tableText(wrapper)
    expect(text).toContain('（失败 3）')
    expect(wrapper.find('.stub-text').exists()).toBe(true)
  })

  it('缓存命中的 token 在 Token 列下面单列', async () => {
    given()
    const wrapper = mountPage(bucket({ cachedTokens: 2000 }))
    await flushPromises()

    expect(tableText(wrapper)).toContain('缓存命中 2,000')
  })

  it('某个维度后端没给（null）：显示空态，不报错', async () => {
    given({ attribution: attribution({ byAgent: null }) })
    const wrapper = mountPage()
    await flushPromises()

    expect(wrapper.find('.stub-table').exists()).toBe(false)
    expect(wrapper.find('[data-testid="attribution"]').find('.stub-empty').exists()).toBe(true)
  })
})

describe('成本仪表盘：消费趋势', () => {
  it('取到数据才画图；三条序列的日期对齐', async () => {
    given()
    const wrapper = mountPage()
    await flushPromises()

    const option = page(wrapper).trendOption
    expect(option).not.toBeNull()
    expect(option!.xAxis.data).toEqual(['2026-12-24', '2026-12-25'])
    expect(option!.series.map(s => s.name)).toEqual(['Token 用量', '费用（元）', '模型调用次数'])
    expect(option!.series[1].data).toEqual([0.009, 0.0186])
    expect(option!.series[2].data).toEqual([10, 20])
  })

  it('趋势没取到：不画图，显示空态', async () => {
    given({ trend: null })
    const wrapper = mountPage()
    await flushPromises()

    expect(page(wrapper).trendOption).toBeNull()
    expect(wrapper.findAll('.stub-empty').length).toBeGreaterThan(0)
  })

  it('颜色从设计系统的 token 读：画布不认 CSS 变量', async () => {
    document.documentElement.style.setProperty('--lumina-primary', '#1d4ed8')
    try {
      given()
      const wrapper = mountPage()
      await flushPromises()

      expect(page(wrapper).trendOption!.series[0].itemStyle.color).toBe('#1d4ed8')
    } finally {
      document.documentElement.style.removeProperty('--lumina-primary')
    }
  })

  it('暗色主题下费用面积更明显；切主题重算', async () => {
    given()
    const wrapper = mountPage()
    await flushPromises()
    expect(page(wrapper).trendOption!.series[1].areaStyle?.opacity).toBe(0.1)

    useAppStore().setTheme('dark')
    await flushPromises()
    expect(page(wrapper).trendOption!.series[1].areaStyle?.opacity).toBe(0.18)
  })
})
