import { describe, it, expect, vi, beforeEach } from 'vitest'
import { flushPromises, shallowMount } from '@vue/test-utils'
import { setActivePinia, createPinia } from 'pinia'

// 文案里的插值要看得见：带参数的 key 连参数一起返回
vi.mock('vue-i18n', async (importOriginal) => ({
  ...(await importOriginal<typeof import('vue-i18n')>()),
  useI18n: () => ({
    t: (key: string, params?: Record<string, unknown>) =>
      params ? `${key}:${JSON.stringify(params)}` : key
  })
}))

vi.mock('echarts/core', () => ({ use: vi.fn() }))
vi.mock('vue-echarts', () => ({ default: { template: '<div />' } }))

vi.mock('element-plus', () => ({
  ElMessage: { success: vi.fn(), warning: vi.fn(), error: vi.fn() },
  ElMessageBox: { confirm: vi.fn() }
}))

vi.mock('@/api/modules/evaluation', () => ({
  compareEvaluationRuns: vi.fn(),
  createEvaluationDataset: vi.fn(),
  deleteEvaluationDataset: vi.fn(),
  deleteEvaluationRun: vi.fn(),
  getEvaluationRunReport: vi.fn(),
  getEvaluationTrend: vi.fn(),
  importEvaluationDataset: vi.fn(),
  listEvaluationDatasets: vi.fn(),
  listEvaluationRuns: vi.fn(),
  runEvaluation: vi.fn(),
  runEvaluationAsync: vi.fn(),
  runBatchRegression: vi.fn(),
  markBaseline: vi.fn(),
  comparePromptVersions: vi.fn()
}))

vi.mock('@/api/modules/agent', () => ({ listAgents: vi.fn() }))

import { ElMessage, ElMessageBox } from 'element-plus'
import {
  deleteEvaluationDataset,
  deleteEvaluationRun,
  listEvaluationDatasets,
  listEvaluationRuns,
  type EvaluationRunRecord
} from '@/api/modules/evaluation'
import { listAgents } from '@/api/modules/agent'
import { usePermissionStore } from '@/stores'
import type { AgentVO, PageResult, R } from '@/types/api'
import EvaluationPage from '../index.vue'

function ok<T>(data: T): R<T> {
  return { code: 200, msg: 'ok', data, timestamp: Date.now() }
}

// 接口回包的真实形态：模型 / 协议 / 提示词是可空字段（开始记之前的历史数据里为空）
const run = (patch: Partial<EvaluationRunRecord> = {}): EvaluationRunRecord => ({
  id: 55, datasetId: 1, datasetName: '政务办事指南', agentId: 12,
  modelName: 'deepseek-v4.1-flash', provider: 'openai', promptName: 'gov-service-guide', promptVersion: 3,
  scoringMethod: 'CONTAINS', thresholdValue: 0.7, totalCases: 5, passedCases: 5, passRate: 1,
  avgScore: 0.96, status: 'COMPLETED', createTime: '2026-12-28T10:00:00',
  ...patch
})

async function mountPage() {
  const w = shallowMount(EvaluationPage, {
    global: {
      stubs: { PageHeader: true, 'el-table-column': { template: '<div />' } },
      directives: { loading: {} }
    }
  })
  await flushPromises()
  return w
}

describe('评测页：评估记录的"测的是哪套配置"与删除', () => {
  beforeEach(() => {
    vi.clearAllMocks()
    setActivePinia(createPinia())
    vi.mocked(listEvaluationDatasets).mockResolvedValue(ok([]))
    vi.mocked(listAgents).mockResolvedValue(ok<PageResult<AgentVO>>({ list: [], total: 0, pageNum: 1, pageSize: 10, pages: 0 }))
    vi.mocked(listEvaluationRuns).mockResolvedValue(ok([]))
  })

  it('副行写出 Agent / 模型 / 提示词版本；老数据只有 Agent', async () => {
    const w = await mountPage()
    const vm = w.vm as any

    expect(vm.runMeta(run())).toBe(
      'Agent #12 · deepseek-v4.1-flash (openai) · evaluation.promptVersionLabel:{"name":"gov-service-guide","version":3}'
    )
    expect(vm.runMeta(run({ modelName: 'glm-4', provider: null, promptName: null, promptVersion: null })))
      .toBe('Agent #12 · glm-4')
    expect(vm.runMeta(run({ modelName: null, provider: null, promptName: null, promptVersion: null })))
      .toBe('Agent #12')
  })

  it('分类图表的 tooltip 是按 HTML 插入的：分类名来自评测集，要先转义', async () => {
    const w = await mountPage()
    const vm = w.vm as any
    const category = '<img src=x onerror=alert(1)>'
    vm.currentReport = { runId: 55, categoryStats: { [category]: { passedCases: 1, totalCases: 2 } } }
    await flushPromises()

    const html = vm.categoryChartOption.tooltip.formatter([{ name: category, value: 0.5 }]) as string
    expect(html).toContain('&lt;img src=x onerror=alert(1)&gt;')
    expect(html).not.toContain('<img')
  })

  it('确认后删除评估记录并刷新列表；被删的正是打开着的报告时收起报告', async () => {
    vi.mocked(ElMessageBox.confirm).mockResolvedValue('confirm' as never)
    vi.mocked(deleteEvaluationRun).mockResolvedValue(ok(undefined))
    const w = await mountPage()
    const vm = w.vm as any
    vm.currentReport = { runId: 55 }
    vi.mocked(listEvaluationRuns).mockClear()

    await vm.handleDeleteRun(55)
    await flushPromises()

    expect(deleteEvaluationRun).toHaveBeenCalledWith(55)
    expect(ElMessage.success).toHaveBeenCalledWith('evaluation.runDeleted')
    expect(listEvaluationRuns).toHaveBeenCalled()
    expect(vm.currentReport).toBeNull()
  })

  it('取消确认不动数据', async () => {
    vi.mocked(ElMessageBox.confirm).mockRejectedValue('cancel')
    const w = await mountPage()

    await (w.vm as any).handleDeleteRun(55)

    expect(deleteEvaluationRun).not.toHaveBeenCalled()
    expect(ElMessage.success).not.toHaveBeenCalled()
  })

  it('后端拒绝（执行中 / 被当作基线）时不提示成功、不刷新', async () => {
    vi.mocked(ElMessageBox.confirm).mockResolvedValue('confirm' as never)
    vi.mocked(deleteEvaluationRun).mockRejectedValue(new Error('有评测记录被当作基线'))
    const w = await mountPage()
    vi.mocked(listEvaluationRuns).mockClear()

    await (w.vm as any).handleDeleteRun(55)

    expect(ElMessage.success).not.toHaveBeenCalled()
    expect(listEvaluationRuns).not.toHaveBeenCalled()
  })

  it('「更多」里的命令分发到标记基线 / 删除', async () => {
    vi.mocked(ElMessageBox.confirm).mockRejectedValue('cancel')
    const w = await mountPage()
    const vm = w.vm as any

    vm.onRunCommand('delete', run())
    vm.onRunCommand('baseline', run())
    vm.onRunCommand('unknown', run())
    await flushPromises()

    // 两条入口各自弹自己的确认；未知命令什么都不做
    expect(ElMessageBox.confirm).toHaveBeenCalledTimes(2)
    expect(vi.mocked(ElMessageBox.confirm).mock.calls.map(c => c[0])).toEqual([
      'evaluation.deleteRunConfirm:{"id":55}',
      'evaluation.markBaselineConfirm:{"id":55}'
    ])
    expect(deleteEvaluationRun).not.toHaveBeenCalled()
  })

  it('没有标记基线也没有删除的权限时不出「更多」', async () => {
    const w = await mountPage()

    expect((w.vm as any).canManageRuns).toBe(false)

    usePermissionStore().setPermissions(['evaluation:delete'])
    await flushPromises()
    expect((w.vm as any).canManageRuns).toBe(true)
  })

  it('删除数据集：取消不发请求；后端拒绝时不提示成功', async () => {
    vi.mocked(ElMessageBox.confirm).mockRejectedValue('cancel')
    const w = await mountPage()
    const vm = w.vm as any

    await vm.handleDeleteDataset(1)
    expect(deleteEvaluationDataset).not.toHaveBeenCalled()

    vi.mocked(ElMessageBox.confirm).mockResolvedValue('confirm' as never)
    vi.mocked(deleteEvaluationDataset).mockRejectedValue(new Error('数据集还在被使用'))
    await vm.handleDeleteDataset(1)
    expect(deleteEvaluationDataset).toHaveBeenCalledWith(1)
    expect(ElMessage.success).not.toHaveBeenCalled()
  })
})

