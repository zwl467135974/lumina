/**
 * keep-alive 按「路由 name = 组件 name」命中
 *
 * DefaultLayout 把 meta.keepAlive 的路由 name 交给 <keep-alive :include>；页面组件的 name（defineOptions）
 * 不等于路由 name 时缓存永远命中不了——切走再回来状态全丢，而且没有任何报错
 * （推理追踪 / 技能管理 / 分享中心曾同时中招：文件名 index.vue / trace.vue 当了组件名）。
 */
import { describe, it, expect } from 'vitest'
import fs from 'node:fs'
import path from 'node:path'
import type { AppRouteRecordRaw } from '@/types/router'
import {
  agentRoutes, basicRoutes, systemRoutes, knowledgeRoutes, monitorRoutes, workflowRoutes, promptRoutes,
  skillRoutes, shareRoutes, costRoutes, budgetRoutes, evaluationRoutes, knowledgeBaseRoutes, abTestRoutes,
  memoryRoutes, notificationRoutes,
} from '../modules'

const allRoutes: AppRouteRecordRaw[] = [
  ...basicRoutes, ...agentRoutes, ...systemRoutes, ...knowledgeRoutes, ...monitorRoutes, ...workflowRoutes,
  ...promptRoutes, ...skillRoutes, ...shareRoutes, ...costRoutes, ...budgetRoutes,
  ...evaluationRoutes, ...knowledgeBaseRoutes, ...abTestRoutes, ...memoryRoutes, ...notificationRoutes,
]

const srcRoot = path.resolve(process.cwd(), 'src')

interface PageUsage {
  routeName: string
  /** 相对 src 的组件路径（@/views/…） */
  component: string
  keepAlive: boolean
}

/** 路由 → 页面组件：懒加载写法 component: () => import('@/views/…')。Vite 转换后函数体是 __vite_ssr_dynamic_import__("/src/views/…")，按 .vue 路径取 */
function pageUsages(): PageUsage[] {
  const usages: PageUsage[] = []
  const walk = (routes: AppRouteRecordRaw[]) => {
    for (const route of routes) {
      if (typeof route.component === 'function') {
        const file = /["'](?:@\/|\/src\/)([^"']+\.vue)["']/.exec(String(route.component))?.[1]
        if (file) {
          usages.push({
            routeName: String(route.name),
            component: file,
            keepAlive: route.meta?.keepAlive === true,
          })
        }
      }
      if (route.children) walk(route.children as AppRouteRecordRaw[])
    }
  }
  walk(allRoutes)
  return usages
}

/** 页面组件声明的 name；没有 defineOptions 时 Vue 用文件名当组件名 */
function componentName(component: string): string {
  const source = fs.readFileSync(path.join(srcRoot, component), 'utf8')
  return /defineOptions\(\{\s*name:\s*'([^']+)'/.exec(source)?.[1] ?? path.basename(component).replace(/\.vue$/, '')
}

describe('keep-alive 的命中条件：路由 name = 页面组件 name', () => {
  const usages = pageUsages()

  it('扫到了路由上的页面组件', () => {
    expect(usages.length).toBeGreaterThan(20)
    expect(usages.some(u => u.keepAlive)).toBe(true)
  })

  it('带 meta.keepAlive 的路由，页面组件的 name 必须等于路由 name', () => {
    const misses = usages
      .filter(u => u.keepAlive)
      .map(u => ({ ...u, actual: componentName(u.component) }))
      .filter(u => u.actual !== u.routeName)
      .map(u => `路由 ${u.routeName} ↔ ${u.component} 的组件 name 是 "${u.actual}"`)
    expect(misses, misses.join('\n')).toEqual([])
  })

  it('每个页面组件都显式声明 name（不让文件名 index.vue / detail.vue 当组件名）', () => {
    const files = [...new Set(usages.map(u => u.component))]
    const implicit = files.filter(file => !/defineOptions\(\{\s*name:\s*'[^']+'/.test(fs.readFileSync(path.join(srcRoot, file), 'utf8')))
    expect(implicit, implicit.join('\n')).toEqual([])
  })
})
