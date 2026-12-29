/**
 * 路由守卫
 */
import { watch } from 'vue'
import type { Router } from 'vue-router'
import NProgress from 'nprogress'
import 'nprogress/nprogress.css'
import { i18nGlobal, t } from '@/utils/i18n'
import { localizeTitle, formatDocumentTitle } from '@/utils/title'
import { useUserStore, usePermissionStore } from '@/stores'

// 配置 NProgress
NProgress.configure({ showSpinner: false })

/** 浏览器标签页标题：路由的 meta.title 是中文字面量，按当前语言换算后再拼应用名 */
export function applyDocumentTitle(title: string | undefined): void {
  document.title = formatDocumentTitle(localizeTitle(title, t), import.meta.env.VITE_APP_TITLE)
}

export function setupRouterGuards(router: Router) {
  // 切换语言时人还停在当前页，标题不会重新经过 beforeEach：跟着语言重设一次
  watch(i18nGlobal.locale, () => {
    const current = router.currentRoute?.value
    applyDocumentTitle(current?.meta?.title as string | undefined)
  })

  // 前置守卫
  router.beforeEach((to, _from, next) => {
    NProgress.start()

    // 设置页面标题
    applyDocumentTitle(to.meta?.title as string | undefined)

    // 检查是否需要认证
    if (to.meta?.requiresAuth !== false) {
      const userStore = useUserStore()
      const permissionStore = usePermissionStore()

      if (!userStore.isLoggedIn) {
        next({
          path: '/login',
          query: { redirect: to.fullPath }
        })
        return
      }

      // 检查权限
      const permissions = to.meta?.permissions as string[] | undefined
      if (permissions && permissions.length > 0) {
        const hasPermission = permissionStore.hasPermission(permissions)
        if (!hasPermission) {
          next('/404')
          return
        }
      }
    }

    next()
  })

  // 后置守卫
  router.afterEach(() => {
    NProgress.done()
  })

  // 错误处理
  router.onError((error) => {
    console.error('路由错误:', error)
    NProgress.done()
  })
}
