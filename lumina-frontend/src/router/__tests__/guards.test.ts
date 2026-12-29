/**
 * 路由守卫测试
 */
import { describe, it, expect, beforeEach, afterEach, vi } from 'vitest'
import { effectScope, nextTick, type EffectScope } from 'vue'
import { setActivePinia, createPinia } from 'pinia'
import { setupRouterGuards } from '../guards'
import { useUserStore } from '@/stores'
import { i18nGlobal } from '@/utils/i18n'
import { formatDocumentTitle } from '@/utils/title'

describe('router guards', () => {
  /** 守卫在组件之外注册"切换语言重设标题"的 watch：放进作用域里，用完停掉，不让上一个用例的监听串到下一个用例 */
  let scope: EffectScope

  beforeEach(() => {
    setActivePinia(createPinia())
    scope = effectScope()
  })

  afterEach(() => {
    scope.stop()
    i18nGlobal.locale.value = 'zh-CN'
    document.title = ''
  })

  /** 构造一个最小的 mock router，收集 beforeEach 注册的 guard；currentRoute 跟着导航走（与真实路由器一致：导航确认后才更新） */
  function createMockRouter() {
    let guard: ((to: any, from: any, next: (v?: any) => void) => void) | null = null
    const currentRoute = { value: { path: '/', fullPath: '/', meta: {} } }
    return {
      currentRoute,
      beforeEach(fn: any) { guard = fn },
      afterEach() {},
      onError() {},
      runGuard(to: any, next: (v?: any) => void) {
        guard!(to, null, next)
        currentRoute.value = to
      },
    }
  }

  function setupGuards(router: any) {
    scope.run(() => setupRouterGuards(router))
  }

  function mockRoute(path: string, meta: Record<string, any> = {}) {
    return { path, fullPath: path, meta }
  }

  it('redirects to login when not authenticated', () => {
    const router = createMockRouter()
    setupGuards(router)

    // 未登录
    const userStore = useUserStore()
    userStore.token = ''
    userStore.userInfo = null

    const next = vi.fn()
    router.runGuard(mockRoute('/dashboard', { requiresAuth: true }), next)

    expect(next).toHaveBeenCalledWith(expect.objectContaining({ path: '/login' }))
  })

  it('allows access when authenticated and no permission required', () => {
    const router = createMockRouter()
    setupGuards(router)

    const userStore = useUserStore()
    userStore.token = 'fake-token'
    userStore.userInfo = { userId: 1, username: 'admin', permissions: [] }

    const next = vi.fn()
    router.runGuard(mockRoute('/dashboard', { requiresAuth: true }), next)

    expect(next).toHaveBeenCalledWith()
  })

  it('allows access when route does not require auth', () => {
    const router = createMockRouter()
    setupGuards(router)

    const next = vi.fn()
    router.runGuard(mockRoute('/login', { requiresAuth: false }), next)

    expect(next).toHaveBeenCalledWith()
  })

  it('redirects to 404 when user lacks required permissions', () => {
    const router = createMockRouter()
    setupGuards(router)

    const userStore = useUserStore()
    userStore.token = 'fake-token'
    userStore.userInfo = { userId: 1, username: 'admin', permissions: ['user:read'] }

    const next = vi.fn()
    router.runGuard(
      mockRoute('/admin', { requiresAuth: true, permissions: ['admin:all'] }),
      next
    )

    expect(next).toHaveBeenCalledWith('/404')
  })

  it('allows access when user has required permissions', () => {
    const router = createMockRouter()
    setupGuards(router)

    const userStore = useUserStore()
    userStore.token = 'fake-token'
    userStore.userInfo = { userId: 1, username: 'admin', permissions: ['admin:all'] }

    const next = vi.fn()
    router.runGuard(
      mockRoute('/admin', { requiresAuth: true, permissions: ['admin:all'] }),
      next
    )

    expect(next).toHaveBeenCalledWith()
  })

  it('preserves redirect path in query when redirecting to login', () => {
    const router = createMockRouter()
    setupGuards(router)

    const userStore = useUserStore()
    userStore.token = ''
    userStore.userInfo = null

    const next = vi.fn()
    router.runGuard(mockRoute('/agent/list', { requiresAuth: true }), next)

    expect(next).toHaveBeenCalledWith(
      expect.objectContaining({
        path: '/login',
        query: expect.objectContaining({ redirect: '/agent/list' }),
      })
    )
  })

  function login() {
    const userStore = useUserStore()
    userStore.token = 'fake-token'
    userStore.userInfo = { userId: 1, username: 'admin', permissions: [] }
  }

  it('sets the document title in the current language (route titles are Chinese literals)', () => {
    const router = createMockRouter()
    setupGuards(router)
    login()

    router.runGuard(mockRoute('/agent/trace', { requiresAuth: true, title: '推理追踪' }), vi.fn())
    expect(document.title).toBe(formatDocumentTitle('推理追踪', import.meta.env.VITE_APP_TITLE))

    i18nGlobal.locale.value = 'en'
    router.runGuard(mockRoute('/agent/trace', { requiresAuth: true, title: '推理追踪' }), vi.fn())
    expect(document.title).toBe(formatDocumentTitle('Trace', import.meta.env.VITE_APP_TITLE))
  })

  it('re-applies the document title when the language switches while staying on the page', async () => {
    const router = createMockRouter()
    setupGuards(router)
    login()

    router.runGuard(mockRoute('/agent/trace', { requiresAuth: true, title: '推理追踪' }), vi.fn())
    expect(document.title).toContain('推理追踪')

    i18nGlobal.locale.value = 'en'
    await nextTick()
    expect(document.title).toContain('Trace')
    expect(document.title).not.toContain('推理追踪')

    i18nGlobal.locale.value = 'zh-CN'
    await nextTick()
    expect(document.title).toContain('推理追踪')
  })
})
