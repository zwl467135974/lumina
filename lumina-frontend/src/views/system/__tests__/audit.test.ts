import { describe, it, expect, vi, beforeEach } from 'vitest'
import { nextTick } from 'vue'
import { shallowMount, flushPromises } from '@vue/test-utils'
import type { R } from '@/types/api'

// 权限集合要是响应式的：页面里 canViewTrace / canViewApproval 是 computed，往普通 Set 里加权限不会触发重算
const { pushMock, heldPermissions } = await vi.hoisted(async () => {
  const { reactive } = await import('vue')
  return { pushMock: vi.fn(), heldPermissions: reactive(new Set<string>()) }
})

vi.mock('vue-i18n', async (importOriginal) => ({
  ...(await importOriginal<typeof import('vue-i18n')>()),
  useI18n: () => ({ t: (key: string, params?: Record<string, unknown>) => params ? `${key}:${JSON.stringify(params)}` : key }) }))

vi.mock('vue-router', () => ({ useRouter: () => ({ push: pushMock }) }))

vi.mock('element-plus', () => ({
  ElMessage: { success: vi.fn(), warning: vi.fn(), error: vi.fn(), info: vi.fn() }
}))

vi.mock('@/api/modules/audit-log', () => ({
  listAuditLogs: vi.fn(), listAuditModules: vi.fn(), exportAuditLogs: vi.fn()
}))

vi.mock('@/api/modules/tool-approval', () => ({ getToolApproval: vi.fn(), listToolApprovals: vi.fn() }))

vi.mock('@/stores', () => ({ usePermissionStore: () => ({ hasPermission: (code: string) => heldPermissions.has(code) }) }))

vi.mock('@/utils/download', async (importOriginal) => ({
  ...(await importOriginal<typeof import('@/utils/download')>()),
  downloadBlob: vi.fn()
}))

import { ElMessage } from 'element-plus'
import {
  listAuditLogs, listAuditModules, exportAuditLogs, type AuditLogVO, type AuditModuleVO, type AuditLogQuery
} from '@/api/modules/audit-log'
import { getToolApproval, type ToolApprovalVO } from '@/api/modules/tool-approval'
import { downloadBlob } from '@/utils/download'
import AuditIndex from '../audit.vue'

const catalog: AuditModuleVO[] = [
  { module: 'agent', aiEvent: true },
  { module: 'tool_approval', aiEvent: true },
  { module: 'model_route', aiEvent: true },
  { module: 'user', aiEvent: false }
]

const traceRow: AuditLogVO = {
  auditId: 1, username: 'alice', agentId: 42, module: 'model_route', action: 'EXECUTE',
  description: '模型路由：a → b', status: 1, durationMs: 0, traceUuid: 'trace-1',
  conversationUuid: 'conv-00000000-1111', createTime: '2026-12-23T10:00:00'
}

const approvalRow: AuditLogVO = {
  auditId: 2, username: 'alice', agentId: 42, module: 'tool_approval', action: 'CREATE',
  description: '工具调用等待审批：sendEmail', status: 1, targetId: 'a1', traceUuid: 'trace-2'
}

function ok<T>(data: T): R<T> {
  return { code: 200, msg: 'ok', data, timestamp: 0 }
}

const stubs = (row: AuditLogVO) => ({
  PageHeader: { template: '<div><slot /><slot name="actions" /></div>' },
  'el-card': { template: '<div><slot /></div>' },
  'el-form': { template: '<form><slot /></form>' },
  'el-form-item': { template: '<div><slot /></div>' },
  'el-radio-group': { template: '<div><slot /></div>' },
  'el-radio-button': { template: '<label><slot /></label>' },
  'el-select': { template: '<div><slot /></div>' },
  'el-option-group': { template: '<div><slot /></div>' },
  'el-option': { template: '<div />' },
  'el-input': { template: '<input />' },
  'el-date-picker': { template: '<input />' },
  'el-table': { template: '<div><slot /></div>' },
  'el-table-column': { data: () => ({ row }), template: '<div><slot v-bind="{ row }" /></div>' },
  'el-tag': { template: '<span class="stub-tag"><slot /></span>' },
  'el-button': { template: '<button type="button"><slot /></button>' },
  'el-tooltip': { template: '<span><slot /></span>' },
  'el-pagination': { template: '<div />' },
  'el-drawer': { props: ['modelValue'], template: '<div v-if="modelValue" class="stub-drawer"><slot /></div>' },
  'el-empty': { props: ['description'], template: '<div class="stub-empty">{{ description }}</div>' },
  'el-descriptions': { template: '<dl><slot /></dl>' },
  'el-descriptions-item': { props: ['label'], template: '<div><dt>{{ label }}</dt><dd><slot /></dd></div>' }
})

/** 视图通过 defineExpose 暴露给测试的交互入口 */
interface AuditVm {
  buildQuery: () => AuditLogQuery
  handleExport: () => Promise<void>
  handleScopeChange: () => void
  openApproval: (approvalId: string) => Promise<void>
  resetFilter: () => void
  canOpenApproval: (row: AuditLogVO) => boolean
  logs: AuditLogVO[]
  total: number
  exporting: boolean
  approval: ToolApprovalVO | null
  approvalVisible: boolean
  aiOnly: boolean
  filterModule: string
  filterAction: string
  filterUsername: string
  filterAgentId: string
  filterStatus: '' | '1' | '0'
  timeRange: [string, string] | null
}

function mountPage(row: AuditLogVO = traceRow) {
  const wrapper = shallowMount(AuditIndex, {
    global: { stubs: stubs(row), directives: { loading: {}, permission: {} }, renderStubDefaultSlot: true }
  })
  return { wrapper, vm: wrapper.vm as unknown as AuditVm }
}

const lastQuery = () => vi.mocked(listAuditLogs).mock.calls.at(-1)?.[0]

describe('审计页（Q3 D1）', () => {
  beforeEach(() => {
    vi.clearAllMocks()
    heldPermissions.clear()
    pushMock.mockReset()
    vi.mocked(listAuditModules).mockResolvedValue(ok(catalog))
    vi.mocked(listAuditLogs).mockResolvedValue(ok({ list: [traceRow], total: 1, pageNum: 1, pageSize: 20, pages: 1 }))
  })

  it('进入页面：拉模块目录 + 不带条件查列表', async () => {
    const { vm } = mountPage()
    await flushPromises()

    expect(listAuditModules).toHaveBeenCalledTimes(1)
    expect(lastQuery()).toMatchObject({ pageNum: 1, pageSize: 20 })
    expect(lastQuery()?.aiEvent).toBeUndefined()
    expect(vm.logs).toHaveLength(1)
    expect(vm.total).toBe(1)
  })

  it('切到"仅 AI 事件"：带 aiEvent=true，并清掉已选的平台模块', async () => {
    const { vm } = mountPage()
    await flushPromises()
    vm.filterModule = 'user'

    vm.aiOnly = true
    vm.handleScopeChange()
    await flushPromises()

    expect(vm.filterModule).toBe('')
    expect(lastQuery()).toMatchObject({ aiEvent: true, module: undefined })
  })

  it('筛选条件原样映射成查询参数；Agent ID 非法时不传', async () => {
    const { vm } = mountPage()
    await flushPromises()
    vm.filterAction = ' EXECUTE '
    vm.filterUsername = 'alice'
    vm.filterAgentId = '42'
    vm.filterStatus = '0'
    vm.timeRange = ['2026-12-01T00:00:00', '2026-12-02T00:00:00']

    expect(vm.buildQuery()).toEqual({
      module: undefined,
      action: 'EXECUTE',
      username: 'alice',
      agentId: 42,
      status: 0,
      startTime: '2026-12-01T00:00:00',
      endTime: '2026-12-02T00:00:00',
      aiEvent: undefined
    })

    vm.filterAgentId = 'abc'
    expect(vm.buildQuery().agentId).toBeUndefined()
  })

  it('导出：用与列表相同的条件，下载返回的文件；超过上限时如实提示', async () => {
    const blob = new Blob(['\uFEFFaudit_id\n'])
    vi.mocked(exportAuditLogs).mockResolvedValue({
      blob, filename: 'audit_logs_20261223_101500.csv',
      info: { total: 250_000, truncated: true, maxRows: 100_000 }
    })
    const { vm } = mountPage()
    await flushPromises()
    vm.filterModule = 'tool_approval'

    await vm.handleExport()

    expect(vi.mocked(exportAuditLogs)).toHaveBeenCalledWith({ module: 'tool_approval' })
    expect(vi.mocked(exportAuditLogs).mock.calls[0][0]).not.toHaveProperty('pageNum')
    expect(downloadBlob).toHaveBeenCalledWith(blob, 'audit_logs_20261223_101500.csv')
    expect(ElMessage.warning).toHaveBeenCalledWith('system.audit.exportTruncated:{"exported":100000,"total":250000}')
    expect(vm.exporting).toBe(false)
  })

  it('导出：未超过上限时提示条数', async () => {
    vi.mocked(exportAuditLogs).mockResolvedValue({
      blob: new Blob(['x']), filename: 'audit_logs.csv', info: { total: 12, truncated: false, maxRows: 100_000 }
    })
    const { vm } = mountPage()
    await flushPromises()

    await vm.handleExport()

    expect(ElMessage.success).toHaveBeenCalledWith('system.audit.exportDone:{"total":12}')
    expect(ElMessage.warning).not.toHaveBeenCalled()
  })

  it('导出失败（条件非法 / 无权限 / 断网）：不下载、不报成功，按钮恢复且不留未处理的 rejection', async () => {
    vi.mocked(exportAuditLogs).mockRejectedValue(new Error('结束时间必须晚于开始时间'))
    const { vm } = mountPage()
    await flushPromises()

    await expect(vm.handleExport()).resolves.toBeUndefined()

    expect(downloadBlob).not.toHaveBeenCalled()
    expect(ElMessage.success).not.toHaveBeenCalled()
    expect(ElMessage.warning).not.toHaveBeenCalled()
    expect(vm.exporting).toBe(false)
  })

  it('Trace 入口按 agent:trace 权限显隐，点击带 traceUuid 跳到推理链页', async () => {
    const { wrapper } = mountPage(traceRow)
    await flushPromises()
    const traceButtons = () => wrapper.findAll('button').filter(button => button.text() === 'system.audit.traceLink')

    // 没有权限：不给入口（路由本身也进不去）
    expect(traceButtons()).toHaveLength(0)

    heldPermissions.add('agent:trace')
    await nextTick()
    expect(traceButtons().length).toBeGreaterThan(0)
    await traceButtons()[0].trigger('click')
    expect(pushMock).toHaveBeenCalledWith({ path: '/agent/trace', query: { traceUuid: 'trace-1' } })
  })

  it('审批类审计行：只有持审批权限才能点开台账详情', async () => {
    const detail: ToolApprovalVO = {
      approvalId: 'a1', toolName: 'sendEmail', category: 'notification', reason: '外发类工具需要确认',
      paramsPreview: '{"to":"***@example.com"}', status: 'APPROVED', requesterUserId: 9, agentId: 42,
      traceUuid: 'trace-2', createTime: '2026-12-23 10:00:00', decidedBy: 3, decidedAt: '2026-12-23 10:00:20'
    }
    vi.mocked(getToolApproval).mockResolvedValue(ok(detail))
    const { wrapper, vm } = mountPage(approvalRow)
    await flushPromises()

    expect(vm.canOpenApproval(approvalRow)).toBe(false)
    heldPermissions.add('agent:tool-approval')
    await nextTick()
    expect(vm.canOpenApproval(approvalRow)).toBe(true)
    const link = wrapper.find('button.approval-link')
    expect(link.exists()).toBe(true)

    await link.trigger('click')
    await flushPromises()

    expect(getToolApproval).toHaveBeenCalledWith('a1')
    expect(vm.approvalVisible).toBe(true)
    expect(vm.approval?.status).toBe('APPROVED')
    expect(wrapper.find('.stub-drawer').exists()).toBe(true)
  })

  it('审批详情拉不到时显示"不存在或无权查看"', async () => {
    vi.mocked(getToolApproval).mockRejectedValue(new Error('404'))
    const { wrapper, vm } = mountPage(approvalRow)
    await flushPromises()

    await vm.openApproval('missing')
    await flushPromises()

    expect(vm.approval).toBeNull()
    expect(wrapper.find('.stub-empty').text()).toBe('system.audit.approvalNotFound')
  })

  it('重置：清空全部条件并回到第一页', async () => {
    const { vm } = mountPage()
    await flushPromises()
    vm.aiOnly = true
    vm.filterAction = 'EXECUTE'
    vm.filterStatus = '1'
    vm.timeRange = ['2026-12-01T00:00:00', '2026-12-02T00:00:00']

    vm.resetFilter()
    await flushPromises()

    expect(vm.buildQuery()).toEqual({
      module: undefined, action: undefined, username: undefined, agentId: undefined,
      status: undefined, startTime: undefined, endTime: undefined, aiEvent: undefined
    })
    expect(listAuditLogs).toHaveBeenCalledTimes(2)
  })
})
