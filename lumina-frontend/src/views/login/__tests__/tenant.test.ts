import { describe, it, expect, vi, beforeEach } from 'vitest'
import { flushPromises, shallowMount } from '@vue/test-utils'
import { setActivePinia, createPinia } from 'pinia'

vi.mock('vue-i18n', async (importOriginal) => ({
  ...(await importOriginal<typeof import('vue-i18n')>()),
  useI18n: () => ({
    t: (key: string, params?: Record<string, unknown>) => (params?.name ? `${key}:${params.name}` : key),
    locale: { value: 'zh-CN' },
    availableLocales: ['zh-CN', 'en']
  })
}))

vi.mock('vue-router', () => ({
  useRouter: () => ({ push: vi.fn() })
}))

vi.mock('@/api/modules/system-tenant', () => ({
  getLoginConfig: vi.fn()
}))

vi.mock('@/api/modules/user', () => ({
  login: vi.fn(),
  getUserInfo: vi.fn(),
  logout: vi.fn()
}))

vi.mock('@/api/modules/menu', () => ({
  getUserMenus: vi.fn().mockResolvedValue({ code: 200, msg: 'ok', data: [], timestamp: 0 })
}))

vi.mock('@/api/request', () => ({
  default: { get: vi.fn().mockRejectedValue(new Error('offline')) }
}))

vi.mock('element-plus', () => ({
  ElMessage: { success: vi.fn(), warning: vi.fn(), error: vi.fn(), info: vi.fn() }
}))

import { getLoginConfig } from '@/api/modules/system-tenant'
import { login as loginApi } from '@/api/modules/user'
import LoginIndex from '../index.vue'
import type { LoginConfigVO, R } from '@/types/api'

// 只保留"能输入、能提交"的最小行为：校验恒通过，具体规则在用例里直接调用
const stubs = {
  'el-form': {
    template: '<form><slot /></form>',
    methods: { validate: () => Promise.resolve(true) }
  },
  'el-form-item': { template: '<div><slot /></div>' },
  'el-input': {
    // size / prefix-icon 等声明成 prop，避免透传到原生 <input> 上触发 DOM 异常警告
    props: ['modelValue', 'size', 'prefixIcon', 'placeholder', 'type', 'autocomplete'],
    emits: ['update:modelValue'],
    template: '<input :value="modelValue" @input="$emit(\'update:modelValue\', $event.target.value)" />'
  },
  'el-button': { template: '<button><slot /></button>' },
  'el-icon': true,
  'el-divider': true,
  'el-radio-button': true,
  'el-radio-group': true
}

type Rule = { validator: (rule: unknown, value: string, callback: (error?: Error) => void) => void }

function config(data: LoginConfigVO): R<LoginConfigVO> {
  return { code: 200, msg: 'ok', data, timestamp: 0 }
}

async function mountLogin() {
  setActivePinia(createPinia())
  const wrapper = shallowMount(LoginIndex, {
    global: { stubs, renderStubDefaultSlot: true }
  })
  await flushPromises()
  return wrapper
}

function tenantInput(wrapper: Awaited<ReturnType<typeof mountLogin>>) {
  return wrapper.find('[data-testid="login-tenant-code"]')
}

/** 触发提交：脚本里的 handleLogin 绑定在脚本作用域，经 setupState 取得 */
async function submit(wrapper: Awaited<ReturnType<typeof mountLogin>>) {
  await (wrapper.vm as unknown as { handleLogin: () => Promise<void> }).handleLogin()
  await flushPromises()
}

describe('登录页租户字段', () => {
  beforeEach(() => {
    vi.clearAllMocks()
    localStorage.clear()
    vi.mocked(loginApi).mockResolvedValue({
      code: 200, msg: 'ok', timestamp: 0,
      data: { token: 't', userId: 1, username: 'alice', roles: [], permissions: [] } as never
    })
  })

  it('按访问域名识别出租户时不显示租户字段，并提示登录到哪个租户', async () => {
    vi.mocked(getLoginConfig).mockResolvedValue(
      config({ tenantField: 'hidden', resolvedTenantCode: 'ACME', resolvedTenantName: 'ACME Corp' }))

    const wrapper = await mountLogin()

    expect(tenantInput(wrapper).exists()).toBe(false)
    expect(wrapper.find('[data-testid="login-tenant-hint"]').text()).toBe('login.loginToTenant:ACME Corp')
  })

  it('未识别租户时显示可选的租户编码字段', async () => {
    vi.mocked(getLoginConfig).mockResolvedValue(config({ tenantField: 'optional' }))

    const wrapper = await mountLogin()

    expect(tenantInput(wrapper).exists()).toBe(true)
    expect(wrapper.find('[data-testid="login-tenant-hint"]').exists()).toBe(false)
  })

  it('记住上次使用的租户编码并在提交时带上', async () => {
    localStorage.setItem('lumina-tenant-code', 'acme')
    vi.mocked(getLoginConfig).mockResolvedValue(config({ tenantField: 'optional' }))

    const wrapper = await mountLogin()
    expect((tenantInput(wrapper).element as HTMLInputElement).value).toBe('acme')

    const vm = wrapper.vm as unknown as { formData: { username: string; password: string } }
    vm.formData.username = 'alice'
    vm.formData.password = 'pw'
    await submit(wrapper)

    // 大小写原样提交，由服务端统一规范化
    expect(loginApi).toHaveBeenCalledWith({ username: 'alice', password: 'pw', tenantCode: 'acme' })
    expect(localStorage.getItem('lumina-tenant-code')).toBe('acme')
  })

  it('留空即平台账号：不发送租户编码，并清掉记住的编码', async () => {
    localStorage.setItem('lumina-tenant-code', 'acme')
    vi.mocked(getLoginConfig).mockResolvedValue(config({ tenantField: 'optional' }))

    const wrapper = await mountLogin()
    const vm = wrapper.vm as unknown as { formData: { tenantCode: string; username: string; password: string } }
    vm.formData.tenantCode = '  '
    vm.formData.username = 'admin'
    vm.formData.password = 'pw'
    await submit(wrapper)

    expect(loginApi).toHaveBeenCalledWith({ username: 'admin', password: 'pw', tenantCode: undefined })
    expect(localStorage.getItem('lumina-tenant-code')).toBeNull()
  })

  it('服务端要求必须提供时，空的租户编码过不了校验', async () => {
    vi.mocked(getLoginConfig).mockResolvedValue(config({ tenantField: 'required' }))

    const wrapper = await mountLogin()
    const rule = (wrapper.vm as unknown as { formRules: { tenantCode: Rule[] } }).formRules.tenantCode[0]

    await expect(new Promise<Error | undefined>((resolve) =>
      rule.validator({}, '   ', (error) => resolve(error)))).resolves.toBeInstanceOf(Error)
    await expect(new Promise<Error | undefined>((resolve) =>
      rule.validator({}, 'ACME', (error) => resolve(error)))).resolves.toBeUndefined()
  })

  it('可选时空的租户编码不报错', async () => {
    vi.mocked(getLoginConfig).mockResolvedValue(config({ tenantField: 'optional' }))

    const wrapper = await mountLogin()
    const rule = (wrapper.vm as unknown as { formRules: { tenantCode: Rule[] } }).formRules.tenantCode[0]

    await expect(new Promise<Error | undefined>((resolve) =>
      rule.validator({}, '', (error) => resolve(error)))).resolves.toBeUndefined()
  })

  it('读取不到登录配置时按可选呈现，不影响登录', async () => {
    vi.mocked(getLoginConfig).mockRejectedValue(new Error('offline'))

    const wrapper = await mountLogin()

    expect(tenantInput(wrapper).exists()).toBe(true)
  })
})
