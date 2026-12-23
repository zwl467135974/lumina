/**
 * 推理链详情页：事件轨迹面板的接入点
 *
 * 面板按 Turn 取数——异步任务的 Turn 是任务 UUID（同一任务的多次执行 / 续跑归在一起），
 * 交互式执行的 Turn 是本次 Trace UUID。传错了面板就是空的，而空状态看起来和"没有轨迹"一模一样。
 */
import { describe, it, expect, vi, beforeEach } from 'vitest'
import { shallowMount, flushPromises } from '@vue/test-utils'
import type { Mock } from 'vitest'

vi.mock('vue-router', () => ({ useRoute: () => ({ query: {} }) }))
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
import { listAgentTraces, getAgentTraceDetail, listSessionRuns } from '@/api/modules/agent-trace'
import { listAgents } from '@/api/modules/agent'
import type { R, PageResult, AgentVO } from '@/types/api'
import type { AgentTraceVO } from '@/types/agent-trace'

function ok<T>(data: T): R<T> {
  return { code: 200, msg: 'ok', data, timestamp: Date.now() }
}

function emptyPage<T = AgentVO>(): PageResult<T> {
  return { list: [], total: 0, pageNum: 1, pageSize: 20, pages: 0 }
}

async function openDetail(trace: Record<string, unknown>) {
  ;(getAgentTraceDetail as Mock).mockResolvedValue(
    ok<AgentTraceVO>({ traceUuid: 't', steps: null, ...trace } as AgentTraceVO))
  // 列表表格的列插槽要 row：替身不渲染列内容，只验证详情区给面板传了什么
  const wrapper = shallowMount(TracePage, {
    global: { stubs: { 'el-table-column': { template: '<div class="stub-column" />' } } }
  })
  await flushPromises()
  ;(wrapper.vm as unknown as { showDetail: (row: { traceUuid: string }) => Promise<void> })
    .showDetail({ traceUuid: trace.traceUuid as string })
  await flushPromises()
  return wrapper
}

beforeEach(() => {
  vi.mocked(listAgents).mockReset()
  vi.mocked(listAgentTraces).mockReset()
  vi.mocked(getAgentTraceDetail).mockReset()
  vi.mocked(listAgents).mockResolvedValue(ok(emptyPage()))
  vi.mocked(listAgentTraces).mockResolvedValue(ok<PageResult<AgentTraceVO>>(emptyPage()))
})

describe('推理链详情页的事件轨迹', () => {
  it('异步任务：面板按任务 UUID 取数', async () => {
    const wrapper = await openDetail({ traceUuid: 'trace-1', taskUuid: 'task-9' })

    const panel = wrapper.findComponent(SessionJournalPanel)
    expect(panel.exists()).toBe(true)
    expect(panel.props('turnId')).toBe('task-9')
  })

  it('交互式执行：没有任务 UUID，面板按本次 Trace UUID 取数', async () => {
    const wrapper = await openDetail({ traceUuid: 'trace-2', taskUuid: null })

    expect(wrapper.findComponent(SessionJournalPanel).props('turnId')).toBe('trace-2')
  })

  it('详情页自己不直接取事件数据（都交给面板）', async () => {
    await openDetail({ traceUuid: 'trace-1', taskUuid: 'task-9' })

    expect(listSessionRuns).not.toHaveBeenCalled()
  })
})
