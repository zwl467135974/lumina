import { describe, it, expect, vi, beforeEach } from 'vitest'
import { flushPromises, shallowMount } from '@vue/test-utils'
import { setActivePinia, createPinia } from 'pinia'

vi.mock('vue-router', () => ({
  useRoute: () => ({}),
  useRouter: () => ({ push: vi.fn() }),
}))

vi.mock('vue-i18n', async (importOriginal) => ({
  ...(await importOriginal<typeof import('vue-i18n')>()),
  useI18n: () => ({ t: (key: string) => key })
}))

vi.mock('@/api/modules/agent', () => ({
  listAgents: vi.fn(),
  deleteAgent: vi.fn(),
}))

vi.mock('@/api/modules/prompt', () => ({
  getActivePrompt: vi.fn(),
}))

vi.mock('element-plus', () => ({
  ElMessage: { success: vi.fn(), warning: vi.fn(), error: vi.fn() },
  ElMessageBox: { confirm: vi.fn().mockResolvedValue(undefined) },
}))

import { listAgents, deleteAgent } from '@/api/modules/agent'
import { getActivePrompt } from '@/api/modules/prompt'
import { usePermissionStore } from '@/stores'
import permissionDirective from '@/directives/permission'
import AgentIndex from '../index.vue'
import type { R, PageResult, AgentVO } from '@/types/api'

const stubs = { PageHeader: true, 'el-table-column': { template: '<slot :row="{}" />' } }

/** 给当前用户一组权限；v-permission 与页面里的权限判断都从这里读 */
function grant(...permissions: string[]) {
  setActivePinia(createPinia())
  usePermissionStore().setPermissions(permissions)
}

const ALL_LIST_PERMISSIONS = ['agent:list', 'agent:create', 'agent:update', 'agent:delete', 'share:list']

function mountOptions(extra: { renderStubDefaultSlot?: boolean } = {}) {
  return { global: { stubs, directives: { permission: permissionDirective }, ...extra } }
}

function pageRes(items: AgentVO[]): R<PageResult<AgentVO>> {
  return { code: 200, msg: 'ok', data: { list: items, total: items.length, pageNum: 1, pageSize: 10, pages: 1 }, timestamp: Date.now() }
}

const mockAgent: AgentVO = {
  agentId: 1, agentName: 'test', agentType: 'ReAct', status: 1,
  createTime: '2024-01-01', updateTime: '2024-01-01',
}

describe('Agent 列表', () => {
  beforeEach(() => {
    vi.clearAllMocks()
    grant(...ALL_LIST_PERMISSIONS)
  })

  it('挂载时加载列表', async () => {
    vi.mocked(listAgents).mockResolvedValue(pageRes([mockAgent]))
    vi.mocked(getActivePrompt).mockResolvedValue({ code: 200, msg: 'ok', data: null, timestamp: 0 } as any)
    shallowMount(AgentIndex, mountOptions())
    await flushPromises()
    expect(listAgents).toHaveBeenCalled()
  })

  it('加载后查询激活 Prompt', async () => {
    vi.mocked(listAgents).mockResolvedValue(pageRes([
      { ...mockAgent, agentType: 'react' },
      { ...mockAgent, agentId: 2, agentType: 'simple' },
    ]))
    vi.mocked(getActivePrompt).mockResolvedValue({ code: 200, msg: 'ok', data: null, timestamp: 0 } as any)
    shallowMount(AgentIndex, mountOptions())
    await flushPromises()
    expect(getActivePrompt).toHaveBeenCalledWith('react')
    expect(getActivePrompt).toHaveBeenCalledWith('simple')
  })

  it('删除调用 deleteAgent', async () => {
    vi.mocked(listAgents).mockResolvedValue(pageRes([mockAgent]))
    vi.mocked(getActivePrompt).mockResolvedValue({ code: 200, msg: 'ok', data: null, timestamp: 0 } as any)
    vi.mocked(deleteAgent).mockResolvedValue({ code: 200, msg: 'ok', data: undefined as any, timestamp: 0 })
    const w = shallowMount(AgentIndex, mountOptions())
    await flushPromises()
    await (w.vm as any).handleDelete(mockAgent)
    expect(deleteAgent).toHaveBeenCalledWith(1)
  })

  it('getPromptKey 转小写', () => {
    const w = shallowMount(AgentIndex, mountOptions())
    const vm = w.vm as any
    expect(vm.getPromptKey('ReAct')).toBe('react')
    expect(vm.getPromptKey(undefined)).toBe('')
  })

  // 后端从 v3.15 起校验 /api/v1/agents 的注解，并在 v3.15 的权限模型对齐里细化到按钮级：
  // 导出要 share:list，编辑要 agent:update，删除要 agent:delete。
  // 页面不能给没权限的用户留一个点下去必然失败的按钮。
  it('普通用户只有查看，看不到编辑 / 导出 / 删除按钮', async () => {
    vi.mocked(listAgents).mockResolvedValue(pageRes([mockAgent]))
    vi.mocked(getActivePrompt).mockResolvedValue({ code: 200, msg: 'ok', data: null, timestamp: 0 } as any)
    grant('agent:list')

    const w = shallowMount(AgentIndex, mountOptions({ renderStubDefaultSlot: true }))
    await flushPromises()

    const html = w.html()
    expect(html).toContain('common.view')
    expect(html).not.toContain('common.delete')
    expect(html).not.toContain('common.edit')
    expect(html).not.toContain('share.exportBundle')
  })

  it('有权限的用户看得到编辑 / 导出 / 删除按钮', async () => {
    vi.mocked(listAgents).mockResolvedValue(pageRes([mockAgent]))
    vi.mocked(getActivePrompt).mockResolvedValue({ code: 200, msg: 'ok', data: null, timestamp: 0 } as any)

    const w = shallowMount(AgentIndex, mountOptions({ renderStubDefaultSlot: true }))
    await flushPromises()

    const html = w.html()
    expect(html).toContain('common.edit')
    expect(html).toContain('common.delete')
    expect(html).toContain('share.exportBundle')
  })
})
