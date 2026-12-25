/**
 * 路由入口
 */
import { createRouter, createWebHistory } from 'vue-router'
import type { RouteRecordRaw } from 'vue-router'
import { basicRoutes, agentRoutes, systemRoutes, knowledgeRoutes, monitorRoutes, workflowRoutes, promptRoutes, skillRoutes, shareRoutes, costRoutes, budgetRoutes, evaluationRoutes, knowledgeBaseRoutes, notificationRoutes, abTestRoutes, memoryRoutes } from './modules'
import { setupRouterGuards } from './guards'

const routes = [
  {
    path: '/',
    component: () => import('@/layouts/DefaultLayout.vue'),
    children: [...agentRoutes, ...systemRoutes, ...knowledgeRoutes, ...monitorRoutes, ...workflowRoutes, ...promptRoutes, ...skillRoutes, ...shareRoutes, ...costRoutes, ...budgetRoutes, ...evaluationRoutes, ...knowledgeBaseRoutes, ...notificationRoutes, ...abTestRoutes, ...memoryRoutes]
  },
  ...basicRoutes,
  {
    path: '/:pathMatch(.*)*',
    redirect: '/404'
  }
] as RouteRecordRaw[]

const router = createRouter({
  // 带 Vite 的 base：应用部署在子路径下（如 /lumina/）时路由与静态资源在同一个前缀里
  history: createWebHistory(import.meta.env.BASE_URL),
  routes,
  scrollBehavior() {
    const el = document.querySelector('.page-content')
    if (el) el.scrollTop = 0
    return { top: 0 }
  }
})

// 设置路由守卫
setupRouterGuards(router)

export default router
