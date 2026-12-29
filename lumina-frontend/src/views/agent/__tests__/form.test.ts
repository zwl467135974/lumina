import { describe, it, expect, vi, beforeEach } from 'vitest'
import { flushPromises, shallowMount } from '@vue/test-utils'

const mockRoute: any = { params: {} }
const mockPush = vi.fn()

vi.mock('vue-router', () => ({
  useRoute: () => mockRoute,
  useRouter: () => ({ push: mockPush }),
}))

vi.mock('vue-i18n', async (importOriginal) => ({
  ...(await importOriginal<typeof import('vue-i18n')>()),
  useI18n: () => ({ t: (key: string) => key })
}))

vi.mock('@/api/modules/agent', () => ({
  createAgent: vi.fn(),
  updateAgent: vi.fn(),
  getAgent: vi.fn(),
  getAgentModelDefaults: vi.fn(),
}))

vi.mock('@/api/modules/prompt', () => ({
  getActivePrompt: vi.fn(),
}))

vi.mock('@/api/modules/tools', () => ({
  getTools: vi.fn().mockResolvedValue({ code: 200, data: [], msg: 'ok', timestamp: 0 }),
}))

vi.mock('@/api/modules/knowledge-base', () => ({
  listKnowledgeBases: vi.fn().mockResolvedValue({ code: 200, data: [], msg: 'ok', timestamp: 0 }),
}))

vi.mock('element-plus', () => ({
  ElMessage: { success: vi.fn(), warning: vi.fn(), error: vi.fn() },
}))

import { createAgent, getAgent, getAgentModelDefaults, updateAgent } from '@/api/modules/agent'
import { getActivePrompt } from '@/api/modules/prompt'
import AgentForm from '../form.vue'
import type { AgentModelDefaults, R } from '@/types/api'
import type { PromptVO } from '@/api/modules/prompt'

// el-form 替身自带 validate / clearValidate：切换"模型来源"时表单会清掉上一种状态留下的红字
const stubs = {
  PageHeader: true,
  'el-table-column': { template: '<slot :row="{}" />' },
  'el-form': {
    template: '<form><slot /></form>',
    methods: {
      validate: (cb: (valid: boolean) => void) => cb(true),
      clearValidate: () => {}
    }
  }
}

function res<T>(data: T): R<T> {
  return { code: 200, msg: 'ok', data, timestamp: Date.now() }
}

// 接口回包的真实形态：tools 是逗号分隔的文本、llmConfig 是 JSON 文本（apiKey 脱敏后是 null）
const savedAgent = {
  agentId: 7, agentName: 'guide', agentType: 'gov-service-guide', status: 1,
  description: '', createTime: '', updateTime: '',
  tools: 'util.calculate,a2a.callAgent',
  llmConfig: JSON.stringify({
    modelType: 'openai', modelName: 'glm-4-flash', apiKey: null,
    baseUrl: 'https://example.invalid/v1', temperature: 0.3, maxTokens: 2000, topP: null
  })
}

/** 带备选 Provider 的回包：备选的 Key 同样脱敏 */
const savedAgentWithFallback = {
  ...savedAgent,
  llmConfig: JSON.stringify({
    modelType: 'openai', modelName: 'glm-4-flash', apiKey: null,
    baseUrl: 'https://example.invalid/v1', temperature: 0.3, maxTokens: 2000, topP: null,
    fallbackProviders: [
      { modelType: 'anthropic', modelName: 'claude-3', apiKey: null, baseUrl: 'https://fallback.invalid' }
    ]
  })
}

/** 全局默认模型接口的真实形态：Key 只告知是否已配置 */
const globalDefaults = (apiKeyConfigured = true): AgentModelDefaults => ({
  modelType: 'openai', modelName: 'deepseek-v4.1-flash', baseUrl: 'https://global.invalid/v1', apiKeyConfigured
})

/** 新建态：提交（表单校验桩成通过），返回提交出去的载荷 */
async function submitCreate() {
  mockRoute.params = {}
  vi.mocked(getActivePrompt).mockResolvedValue(res(null as unknown as PromptVO))
  vi.mocked(createAgent).mockResolvedValue(res(savedAgent as any))
  const w = shallowMount(AgentForm, { global: { stubs } })
  await flushPromises()
  const vm = w.vm as any
  vm.handleSubmit()
  await flushPromises()
  return { vm, payload: vi.mocked(createAgent).mock.calls[0]?.[0] as Record<string, any> }
}

/** 编辑态：回填后直接提交（表单校验桩成通过），返回提交出去的载荷 */
async function submitEdit(agent: any) {
  mockRoute.params = { id: String(agent.agentId) }
  vi.mocked(getAgent).mockResolvedValue(res(agent as any))
  vi.mocked(updateAgent).mockResolvedValue(res(agent as any))
  vi.mocked(getActivePrompt).mockResolvedValue(res(null as unknown as PromptVO))
  const w = shallowMount(AgentForm, { global: { stubs } })
  await flushPromises()
  const vm = w.vm as any
  // el-form 被 stub 成了占位组件，没有 validate：在占位组件上补一个直接放行的
  vm.formRef.validate = (cb: (valid: boolean) => void) => cb(true)
  vm.handleSubmit()
  await flushPromises()
  return { vm, payload: vi.mocked(updateAgent).mock.calls[0]?.[1] as Record<string, any> }
}

describe('Agent 表单', () => {
  beforeEach(() => {
    vi.clearAllMocks()
    mockRoute.params = {}
  })

  it('默认 Agent 类型为 ReAct', async () => {
    vi.mocked(getActivePrompt).mockResolvedValue(res(null as unknown as PromptVO))
    const w = shallowMount(AgentForm, { global: { stubs } })
    await flushPromises()
    expect((w.vm as any).formData.agentType).toBe('ReAct')
  })

  it('切换类型加载 Prompt', async () => {
    vi.mocked(getActivePrompt).mockResolvedValue(res(null as unknown as PromptVO))
    const w = shallowMount(AgentForm, { global: { stubs } })
    const vm = w.vm as any
    await flushPromises()
    vi.mocked(getActivePrompt).mockClear()
    vm.formData.agentType = 'react'
    await flushPromises()
    expect(getActivePrompt).toHaveBeenCalledWith('react')
  })

  it('编辑模式加载详情', async () => {
    mockRoute.params = { id: '1' }
    vi.mocked(getAgent).mockResolvedValue(res({
      agentId: 1, agentName: 'existing', agentType: 'react',
      status: 1, description: 'desc', createTime: '', updateTime: '',
    } as any))
    vi.mocked(getActivePrompt).mockResolvedValue(res(null as unknown as PromptVO))
    shallowMount(AgentForm, { global: { stubs } })
    await flushPromises()
    expect(getAgent).toHaveBeenCalledWith(1)
  })

  it('勾"不使用任何工具"时清掉已勾的具体工具；再勾具体工具时去掉它', async () => {
    vi.mocked(getActivePrompt).mockResolvedValue(res(null as unknown as PromptVO))
    const w = shallowMount(AgentForm, { global: { stubs } })
    const vm = w.vm as any
    await flushPromises()

    // 勾选组一次交上来的是整个新数组：勾了"不要工具"后数组里同时有它和原来的具体工具
    vm.selectedTools = ['util.search', 'util.write']
    await flushPromises()
    vm.selectedTools = ['util.search', 'util.write', 'none']
    await flushPromises()
    expect(vm.selectedTools).toEqual(['none'])
    expect(vm.noToolsSelected).toBe(true)

    // 之后又勾了一个具体工具
    vm.selectedTools = ['none', 'util.search']
    await flushPromises()
    expect(vm.selectedTools).toEqual(['util.search'])
    expect(vm.noToolsSelected).toBe(false)
  })

  it('编辑一个"不使用任何工具"的 Agent：回填后保持不使用工具', async () => {
    mockRoute.params = { id: '7' }
    vi.mocked(getAgent).mockResolvedValue(res({
      agentId: 7, agentName: 'guide', agentType: 'gov-service-guide',
      status: 1, description: '', createTime: '', updateTime: '', tools: 'none',
    } as any))
    vi.mocked(getActivePrompt).mockResolvedValue(res(null as unknown as PromptVO))
    const w = shallowMount(AgentForm, { global: { stubs } })
    await flushPromises()

    // 回填后仍是"不要工具"，不会被归一化成空列表（空列表在后端是"全部工具"）
    expect((w.vm as any).selectedTools).toEqual(['none'])
    expect((w.vm as any).noToolsSelected).toBe(true)
  })

  it('编辑时按回包的文本形态回填工具与模型配置，提交回去的是数组与对象', async () => {
    const { vm, payload } = await submitEdit(savedAgent)

    expect(vm.selectedTools).toEqual(['util.calculate', 'a2a.callAgent'])
    expect(vm.formData.llmConfig).toMatchObject({
      provider: 'openai', modelName: 'glm-4-flash', baseUrl: 'https://example.invalid/v1',
      temperature: 0.3, maxTokens: 2000, apiKey: ''
    })
    expect(vm.hasOwnLlmConfig).toBe(true)
    expect(payload.tools).toEqual(['util.calculate', 'a2a.callAgent'])
    // 模型配置这一节没改过：不带（带回脱敏后的空 Key 会覆盖已保存的 Key）
    expect(payload).not.toHaveProperty('llmConfig')
  })

  it('改了模型配置才提交它，且不带留空的 Key', async () => {
    mockRoute.params = { id: '7' }
    vi.mocked(getAgent).mockResolvedValue(res(savedAgent as any))
    vi.mocked(getActivePrompt).mockResolvedValue(res(null as unknown as PromptVO))
    const w = shallowMount(AgentForm, { global: { stubs } })
    await flushPromises()
    const vm = w.vm as any
    vm.formRef.validate = (cb: (valid: boolean) => void) => cb(true)
    vm.formData.llmConfig.modelName = 'glm-4-plus'
    await flushPromises()
    vm.handleSubmit()
    await flushPromises()

    const payload = vi.mocked(updateAgent).mock.calls[0]?.[1] as Record<string, any>
    expect(payload.llmConfig).toEqual({
      provider: 'openai', modelName: 'glm-4-plus', baseUrl: 'https://example.invalid/v1',
      temperature: 0.3, maxTokens: 2000, topP: 0.9, frequencyPenalty: 0, presencePenalty: 0
    })
  })

  it('只换了 Key 也提交模型配置', async () => {
    mockRoute.params = { id: '7' }
    vi.mocked(getAgent).mockResolvedValue(res(savedAgent as any))
    vi.mocked(getActivePrompt).mockResolvedValue(res(null as unknown as PromptVO))
    const w = shallowMount(AgentForm, { global: { stubs } })
    await flushPromises()
    const vm = w.vm as any
    vm.formRef.validate = (cb: (valid: boolean) => void) => cb(true)
    vm.formData.llmConfig.apiKey = 'sk-rotated'
    await flushPromises()
    vm.handleSubmit()
    await flushPromises()

    const payload = vi.mocked(updateAgent).mock.calls[0]?.[1] as Record<string, any>
    expect(payload.llmConfig.apiKey).toBe('sk-rotated')
    expect(payload.llmConfig.modelName).toBe('glm-4-flash')
  })

  it('沿用全局模型配置的 Agent：标出没有专属配置，没改模型配置就不把它写成表单默认值', async () => {
    const { vm, payload } = await submitEdit({ ...savedAgent, llmConfig: null, tools: 'none' })

    expect(vm.hasOwnLlmConfig).toBe(false)
    expect(vm.formData.llmConfig.modelName).toBe('gpt-4')
    expect(payload).not.toHaveProperty('llmConfig')
    expect(payload.tools).toEqual(['none'])
  })

  it('编辑时 API Key 不再必填；创建时仍然必填', async () => {
    mockRoute.params = { id: '7' }
    vi.mocked(getAgent).mockResolvedValue(res(savedAgent as any))
    vi.mocked(getActivePrompt).mockResolvedValue(res(null as unknown as PromptVO))
    const edit = shallowMount(AgentForm, { global: { stubs } })
    await flushPromises()
    expect((edit.vm as any).formRules['llmConfig.apiKey']).toEqual([])

    mockRoute.params = {}
    vi.mocked(getActivePrompt).mockResolvedValue(res(null as unknown as PromptVO))
    const create = shallowMount(AgentForm, { global: { stubs } })
    await flushPromises()
    expect((create.vm as any).formRules['llmConfig.apiKey']).toHaveLength(1)
  })

  it('全部取消勾选后提交空数组（后端恢复为全部可用工具）', async () => {
    mockRoute.params = { id: '7' }
    vi.mocked(getAgent).mockResolvedValue(res(savedAgent as any))
    vi.mocked(getActivePrompt).mockResolvedValue(res(null as unknown as PromptVO))
    const w = shallowMount(AgentForm, { global: { stubs } })
    await flushPromises()
    const vm = w.vm as any
    vm.formRef.validate = (cb: (valid: boolean) => void) => cb(true)
    vm.selectedTools = []
    await flushPromises()
    vm.handleSubmit()
    await flushPromises()

    expect((vi.mocked(updateAgent).mock.calls[0]?.[1] as Record<string, any>).tools).toEqual([])
  })

  // ==================== 模型来源：继承全局默认 or 单独配置 ====================

  it('全局配了 Key 时，新建默认继承全局默认模型：不提交模型配置、Key 不必填', async () => {
    vi.mocked(getAgentModelDefaults).mockResolvedValue(res(globalDefaults(true)))

    const { vm, payload } = await submitCreate()

    expect(vm.inheritGlobalLlm).toBe(true)
    expect(vm.inheritTip).toBe('agent.form.inheritGlobalTip')
    expect(payload).not.toHaveProperty('llmConfig')
    expect(vm.formRules['llmConfig.apiKey']).toBeUndefined()
    expect(vm.formRules['llmConfig.modelName']).toBeUndefined()
  })

  it('全局没配 Key 时，新建默认单独配置：从全局默认出发填好提供商 / 模型 / 地址，Key 仍必填', async () => {
    vi.mocked(getAgentModelDefaults).mockResolvedValue(res(globalDefaults(false)))

    const { vm, payload } = await submitCreate()

    expect(vm.inheritGlobalLlm).toBe(false)
    expect(vm.inheritTip).toBe('agent.form.ownLlmTip')
    expect(vm.formData.llmConfig).toMatchObject({
      provider: 'openai', modelName: 'deepseek-v4.1-flash', baseUrl: 'https://global.invalid/v1', apiKey: ''
    })
    expect(vm.formRules['llmConfig.apiKey']).toHaveLength(1)
    expect(payload.llmConfig).toMatchObject({ provider: 'openai', modelName: 'deepseek-v4.1-flash', baseUrl: 'https://global.invalid/v1' })
  })

  it('取不到全局默认模型时，不替用户决定继承：开关默认关', async () => {
    vi.mocked(getAgentModelDefaults).mockRejectedValue(new Error('network'))

    const { vm } = await submitCreate()

    expect(vm.inheritGlobalLlm).toBe(false)
    expect(vm.modelDefaults).toBeNull()
  })

  it('关掉"继承全局"后提交单独配置（值从全局默认出发）', async () => {
    vi.mocked(getAgentModelDefaults).mockResolvedValue(res(globalDefaults(true)))
    vi.mocked(getActivePrompt).mockResolvedValue(res(null as unknown as PromptVO))
    vi.mocked(createAgent).mockResolvedValue(res(savedAgent as any))
    const w = shallowMount(AgentForm, { global: { stubs } })
    await flushPromises()
    const vm = w.vm as any

    vm.inheritGlobalLlm = false
    vm.formData.llmConfig.apiKey = 'sk-own'
    await flushPromises()
    vm.handleSubmit()
    await flushPromises()

    expect(vi.mocked(createAgent).mock.calls[0]?.[0].llmConfig).toMatchObject({
      provider: 'openai', modelName: 'deepseek-v4.1-flash', apiKey: 'sk-own'
    })
  })

  it('编辑一个沿用全局模型的 Agent：开关默认开；关掉后即使没改任何字段也提交单独配置', async () => {
    mockRoute.params = { id: '7' }
    vi.mocked(getAgent).mockResolvedValue(res({ ...savedAgent, llmConfig: null } as any))
    vi.mocked(getAgentModelDefaults).mockResolvedValue(res(globalDefaults(true)))
    vi.mocked(updateAgent).mockResolvedValue(res(savedAgent as any))
    vi.mocked(getActivePrompt).mockResolvedValue(res(null as unknown as PromptVO))
    const w = shallowMount(AgentForm, { global: { stubs } })
    await flushPromises()
    const vm = w.vm as any
    expect(vm.inheritGlobalLlm).toBe(true)

    vm.inheritGlobalLlm = false
    await flushPromises()
    vm.handleSubmit()
    await flushPromises()

    // 之前没有专属配置：页面上显示的值（从全局默认出发）就是用户要保存的，不能因为"没改过"而不带
    expect(vi.mocked(updateAgent).mock.calls[0]?.[1].llmConfig).toMatchObject({ modelName: 'deepseek-v4.1-flash' })
  })

  it('有专属配置的 Agent 改成继承全局：带一个空对象把专属配置清掉', async () => {
    mockRoute.params = { id: '7' }
    vi.mocked(getAgent).mockResolvedValue(res(savedAgent as any))
    vi.mocked(getAgentModelDefaults).mockResolvedValue(res(globalDefaults(true)))
    vi.mocked(updateAgent).mockResolvedValue(res(savedAgent as any))
    vi.mocked(getActivePrompt).mockResolvedValue(res(null as unknown as PromptVO))
    const w = shallowMount(AgentForm, { global: { stubs } })
    await flushPromises()
    const vm = w.vm as any
    expect(vm.inheritGlobalLlm).toBe(false)

    vm.inheritGlobalLlm = true
    await flushPromises()
    vm.handleSubmit()
    await flushPromises()

    expect(vi.mocked(updateAgent).mock.calls[0]?.[1].llmConfig).toEqual({})
  })

  it('沿用全局的 Agent 没动开关：编辑时不带模型配置', async () => {
    const { vm, payload } = await submitEdit({ ...savedAgent, llmConfig: null, tools: 'none' })
    expect(vm.inheritGlobalLlm).toBe(true)
    expect(payload).not.toHaveProperty('llmConfig')
  })

  // ==================== 备选 Provider ====================

  it('备选 Provider 回填成行（Key 不回填），没改过就不提交', async () => {
    const { vm, payload } = await submitEdit(savedAgentWithFallback)

    expect(vm.formData.llmConfig.fallbackProviders).toEqual([
      { modelType: 'anthropic', modelName: 'claude-3', apiKey: '', baseUrl: 'https://fallback.invalid' }
    ])
    expect(payload).not.toHaveProperty('llmConfig')
  })

  it('改了备选 Provider 就提交它；留空的 Key 不带（沿用全局 Key）', async () => {
    mockRoute.params = { id: '7' }
    vi.mocked(getAgent).mockResolvedValue(res(savedAgentWithFallback as any))
    vi.mocked(getActivePrompt).mockResolvedValue(res(null as unknown as PromptVO))
    const w = shallowMount(AgentForm, { global: { stubs } })
    await flushPromises()
    const vm = w.vm as any

    vm.formData.llmConfig.fallbackProviders[0].modelName = 'claude-3-opus'
    await flushPromises()
    vm.handleSubmit()
    await flushPromises()

    expect((vi.mocked(updateAgent).mock.calls[0]?.[1].llmConfig as Record<string, any>).fallbackProviders).toEqual([
      { modelType: 'anthropic', modelName: 'claude-3-opus', baseUrl: 'https://fallback.invalid' }
    ])
  })

  it('给备选 Provider 填了 Key 就带上；最多 5 个', async () => {
    mockRoute.params = { id: '7' }
    vi.mocked(getAgent).mockResolvedValue(res(savedAgentWithFallback as any))
    vi.mocked(getActivePrompt).mockResolvedValue(res(null as unknown as PromptVO))
    const w = shallowMount(AgentForm, { global: { stubs } })
    await flushPromises()
    const vm = w.vm as any

    vm.formData.llmConfig.fallbackProviders[0].apiKey = 'sk-fallback'
    await flushPromises()
    vm.handleSubmit()
    await flushPromises()
    expect(((vi.mocked(updateAgent).mock.calls[0]?.[1].llmConfig as Record<string, any>).fallbackProviders as any[])[0].apiKey).toBe('sk-fallback')

    for (let i = 0; i < 8; i++) vm.addFallbackProvider()
    expect(vm.formData.llmConfig.fallbackProviders).toHaveLength(5)
    vm.removeFallbackProvider(0)
    expect(vm.formData.llmConfig.fallbackProviders).toHaveLength(4)
  })
})
