/**
 * 知识库页面按权限显隐页签
 *
 * 后端从 v3.15 起校验注解：知识库管理要 knowledge-base:list，沉淀列表要 knowledge:deposit。
 * 普通用户只有 knowledge:list，页面必须照常打开，而不是一进来就弹 403。
 */
import { describe, it, expect, vi, beforeEach } from 'vitest'
import { flushPromises, shallowMount } from '@vue/test-utils'
import type { VueWrapper } from '@vue/test-utils'
import { setActivePinia, createPinia } from 'pinia'

vi.mock('vue-i18n', async (importOriginal) => ({
  ...(await importOriginal<typeof import('vue-i18n')>()),
  useI18n: () => ({ t: (key: string) => key })
}))

vi.mock('element-plus', () => ({
  ElMessage: { success: vi.fn(), warning: vi.fn(), error: vi.fn() },
  ElMessageBox: { confirm: vi.fn().mockResolvedValue(undefined), prompt: vi.fn() },
}))

vi.mock('@/api/modules/knowledge', () => ({
  listDocuments: vi.fn(),
  listKnowledgeDeposits: vi.fn(),
}))

vi.mock('@/api/modules/knowledge-base', () => ({
  listKnowledgeBases: vi.fn(),
}))

vi.mock('@/api/modules/agent', () => ({
  listAgents: vi.fn(),
}))

import { listDocuments } from '@/api/modules/knowledge'
import { listKnowledgeBases } from '@/api/modules/knowledge-base'
import { listAgents } from '@/api/modules/agent'
import { usePermissionStore } from '@/stores'
import KnowledgeIndex from '../index.vue'

// 只渲染页签名：页签里的表格、对话框不在本测试的范围内
const stubs = {
  PageHeader: true,
  'el-tabs': { template: '<div><slot /></div>' },
  'el-tab-pane': { props: ['name'], template: '<div class="tab" :data-name="name" />' },
  'el-dialog': true,
}

function mountWith(...permissions: string[]) {
  setActivePinia(createPinia())
  usePermissionStore().setPermissions(permissions)
  // v-loading 由 Element Plus 全局注册，测试里给一个空实现
  return shallowMount(KnowledgeIndex, { global: { stubs, directives: { loading: {} } } })
}

const tabNames = (w: VueWrapper<any>) => w.findAll('.tab').map(e => e.attributes('data-name'))

describe('知识库页面的权限显隐', () => {
  beforeEach(() => {
    vi.clearAllMocks()
    vi.mocked(listDocuments).mockResolvedValue({ code: 200, msg: 'ok', data: { list: [], total: 0, pageNum: 1, pageSize: 20, pages: 0 }, timestamp: 0 } as any)
    vi.mocked(listAgents).mockResolvedValue({ code: 200, msg: 'ok', data: { list: [], total: 0, pageNum: 1, pageSize: 10, pages: 0 }, timestamp: 0 } as any)
  })

  it('普通用户：页面照常打开，不请求知识库列表，只有文档与检索页签', async () => {
    const w = mountWith('knowledge:list', 'knowledge:search')
    await flushPromises()

    expect(listDocuments).toHaveBeenCalled()
    expect(listKnowledgeBases).not.toHaveBeenCalled()
    expect(tabNames(w)).toEqual(['documents', 'search'])
  })

  it('租户管理员：显示知识库管理与沉淀页签，并加载知识库列表', async () => {
    vi.mocked(listKnowledgeBases).mockResolvedValue({ code: 200, msg: 'ok', data: [], timestamp: 0 } as any)
    const w = mountWith('knowledge:list', 'knowledge-base:list', 'knowledge:deposit', 'knowledge:review')
    await flushPromises()

    expect(listKnowledgeBases).toHaveBeenCalledTimes(1)
    expect(tabNames(w)).toEqual(['documents', 'kbs', 'search', 'deposits'])
  })
})
