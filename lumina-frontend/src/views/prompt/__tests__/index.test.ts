import { describe, it, expect, vi, beforeEach } from 'vitest'
import { flushPromises, shallowMount } from '@vue/test-utils'
import { setActivePinia, createPinia } from 'pinia'

vi.mock('vue-i18n', async (importOriginal) => ({
  ...(await importOriginal<typeof import('vue-i18n')>()),
  useI18n: () => ({ t: (key: string) => key })
}))

vi.mock('@/api/modules/prompt', () => ({
  listPrompts: vi.fn(),
  createPrompt: vi.fn(),
  updatePrompt: vi.fn(),
  publishPrompt: vi.fn(),
  newPromptVersion: vi.fn(),
  deletePrompt: vi.fn(),
  getPromptVersions: vi.fn(),
}))

vi.mock('element-plus', () => ({
  ElMessage: { success: vi.fn(), warning: vi.fn(), error: vi.fn() },
  ElMessageBox: { confirm: vi.fn().mockResolvedValue(undefined) },
}))

import { listPrompts, createPrompt, publishPrompt, deletePrompt } from '@/api/modules/prompt'
import { usePermissionStore } from '@/stores'
import permissionDirective from '@/directives/permission'
import PromptIndex from '../index.vue'
import type { R } from '@/types/api'
import type { PromptVO } from '@/api/modules/prompt'

// 表格列给一行草稿（status = 0），下拉菜单的具名插槽也渲染出来，这样才能断言到里面的菜单项
const stubs = {
  PageHeader: true,
  'el-table-column': {
    data: () => ({ row: { id: 1, name: 'react', status: 0, version: 1, isActive: 0 } }),
    template: '<div><slot v-bind="{ row }" /></div>',
  },
  'el-dropdown': { template: '<div><slot name="dropdown" /></div>' },
  'el-dropdown-item': { template: '<div><slot /></div>' },
}

/** 给当前用户一组权限后挂载页面 */
function mountPrompt(permissions: string[]) {
  setActivePinia(createPinia())
  usePermissionStore().setPermissions(permissions)
  return shallowMount(PromptIndex, {
    global: { stubs, directives: { permission: permissionDirective }, renderStubDefaultSlot: true },
  })
}

/** 管理员在这页能做的全部写操作 */
const PROMPT_MANAGER = ['prompt:list', 'prompt:create', 'prompt:update', 'prompt:publish', 'prompt:delete']

function res<T>(data: T): R<T> {
  return { code: 200, msg: 'ok', data, timestamp: Date.now() }
}

const mockPrompt: PromptVO = {
  id: 1, name: 'react', version: 1, content: 'test', description: 'd',
  variables: 'task', status: 1, isActive: 1, tenantId: 0,
  createTime: '2024-01-01T00:00:00', updateTime: '2024-01-01T00:00:00',
}

describe('Prompt 管理页', () => {
  beforeEach(() => vi.clearAllMocks())

  it('挂载时加载列表', async () => {
    vi.mocked(listPrompts).mockResolvedValue(res([mockPrompt]))
    shallowMount(PromptIndex, { global: { stubs } })
    await flushPromises()
    expect(listPrompts).toHaveBeenCalled()
  })

  it('查询传入关键词', async () => {
    vi.mocked(listPrompts).mockResolvedValue(res([]))
    const w = shallowMount(PromptIndex, { global: { stubs } })
    const vm = w.vm as any
    await flushPromises()
    vi.mocked(listPrompts).mockClear()
    vm.queryForm.name = 'react'
    await vm.loadList()
    expect(listPrompts).toHaveBeenCalledWith({ name: 'react', pageNum: 1, pageSize: 50 })
  })

  it('发布调用 publishPrompt', async () => {
    vi.mocked(listPrompts).mockResolvedValue(res([mockPrompt]))
    vi.mocked(publishPrompt).mockResolvedValue(res(mockPrompt))
    const w = shallowMount(PromptIndex, { global: { stubs } })
    await flushPromises()
    await (w.vm as any).handlePublish(1)
    expect(publishPrompt).toHaveBeenCalledWith(1)
  })

  it('删除调用 deletePrompt', async () => {
    vi.mocked(listPrompts).mockResolvedValue(res([mockPrompt]))
    vi.mocked(deletePrompt).mockResolvedValue({ code: 200, msg: 'ok', data: undefined as any, timestamp: 0 })
    const w = shallowMount(PromptIndex, { global: { stubs } })
    await flushPromises()
    await (w.vm as any).handleDelete(1)
    expect(deletePrompt).toHaveBeenCalledWith(1)
  })

  it('新建对话框重置表单', async () => {
    vi.mocked(listPrompts).mockResolvedValue(res([]))
    const w = shallowMount(PromptIndex, { global: { stubs } })
    const vm = w.vm as any
    await flushPromises()
    vm.showCreateDialog()
    expect(vm.dialogVisible).toBe(true)
    expect(vm.formData.name).toBe('')
  })

  it('保存调用 createPrompt', async () => {
    vi.mocked(listPrompts).mockResolvedValue(res([]))
    vi.mocked(createPrompt).mockResolvedValue(res(mockPrompt))
    const w = shallowMount(PromptIndex, { global: { stubs } })
    const vm = w.vm as any
    await flushPromises()
    vm.showCreateDialog()
    vm.formData.name = 'cs'
    vm.formData.content = 'prompt'
    await vm.handleSave()
    expect(createPrompt).toHaveBeenCalledWith(expect.objectContaining({ name: 'cs', content: 'prompt' }))
  })

  it('名称为空不保存', async () => {
    vi.mocked(listPrompts).mockResolvedValue(res([]))
    const w = shallowMount(PromptIndex, { global: { stubs } })
    const vm = w.vm as any
    await flushPromises()
    vm.showCreateDialog()
    vm.formData.name = ''
    await vm.handleSave()
    expect(createPrompt).not.toHaveBeenCalled()
  })

  // 后端把写操作细化到了 prompt:create / update / publish / delete：
  // 只有查看权限的用户不能留下点了必然 403 的入口
  it('只读用户只有版本与复制，没有编辑 / 发布 / 新版本 / 删除', async () => {
    vi.mocked(listPrompts).mockResolvedValue(res([mockPrompt]))

    const w = mountPrompt(['prompt:list'])
    await flushPromises()

    const html = w.html()
    expect(html).toContain('prompt.versions')
    expect(html).toContain('prompt.copyContent')
    expect(html).not.toContain('common.edit')
    expect(html).not.toContain('prompt.publish')
    expect(html).not.toContain('prompt.newVersion')
    expect(html).not.toContain('common.delete')
  })

  it('有写权限的用户看得到全部操作', async () => {
    vi.mocked(listPrompts).mockResolvedValue(res([mockPrompt]))

    const w = mountPrompt(PROMPT_MANAGER)
    await flushPromises()

    const html = w.html()
    expect(html).toContain('common.edit')
    expect(html).toContain('prompt.publish')
    expect(html).toContain('prompt.newVersion')
    expect(html).toContain('common.delete')
  })
})
