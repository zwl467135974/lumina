/**
 * 路由权限回归：页面路由声明的权限必须与后端页面接口的权限一致
 *
 * 后端从 v3.15 起对 /api/** 校验 @RequirePermission。路由不声明权限时，没权限的用户
 * 能打开页面但每个请求都 403；声明的权限码与后端不一致时，有权限的用户反而进不去
 * （系统管理页曾用 user:view 这种权限表里不存在的码）。
 */
import { describe, it, expect } from 'vitest'
import type { AppRouteRecordRaw } from '@/types/router'
import {
  agentRoutes, basicRoutes, systemRoutes, knowledgeRoutes, monitorRoutes, workflowRoutes, promptRoutes,
  skillRoutes, shareRoutes, costRoutes, budgetRoutes, evaluationRoutes, abTestRoutes, memoryRoutes,
  notificationRoutes,
} from '../modules'

const allRoutes: AppRouteRecordRaw[] = [
  ...basicRoutes, ...agentRoutes, ...systemRoutes, ...knowledgeRoutes, ...monitorRoutes, ...workflowRoutes,
  ...promptRoutes, ...skillRoutes, ...shareRoutes, ...costRoutes, ...budgetRoutes,
  ...evaluationRoutes, ...abTestRoutes, ...memoryRoutes, ...notificationRoutes,
]

function findRoute(name: string): AppRouteRecordRaw | undefined {
  let found: AppRouteRecordRaw | undefined
  const walk = (routes: AppRouteRecordRaw[]) => {
    for (const route of routes) {
      if (route.name === name) found = route
      if (route.children) walk(route.children as AppRouteRecordRaw[])
    }
  }
  walk(allRoutes)
  return found
}

/** 所有带页面的命名路由（跳转项不算） */
function pageRoutes(): AppRouteRecordRaw[] {
  const pages: AppRouteRecordRaw[] = []
  const walk = (routes: AppRouteRecordRaw[]) => {
    for (const route of routes) {
      if (route.redirect) {
        if (route.children) walk(route.children as AppRouteRecordRaw[])
        continue
      }
      if (route.name) pages.push(route)
      if (route.children) walk(route.children as AppRouteRecordRaw[])
    }
  }
  walk(allRoutes)
  return pages
}

/** 路由名 → 后端对应页面接口声明的权限码 */
const expected: Record<string, string[]> = {
  AgentList: ['agent:list'],
  AgentDetail: ['agent:list'],
  AgentCreate: ['agent:create'],
  AgentEdit: ['agent:update'],
  AgentTasks: ['agent:list', 'agent:execute'],
  AgentTriggers: ['agent:trigger'],
  AgentChannels: ['agent:channel'],
  AgentTrace: ['agent:trace'],
  KnowledgeBase: ['knowledge:list'],
  MonitorTools: ['monitor'],
  MonitorMcp: ['monitor:mcp'],
  WorkflowList: ['workflow:list'],
  WorkflowDetail: ['workflow:list'],
  WorkflowDesignerNew: ['workflow:create'],
  WorkflowDesignerEdit: ['workflow:update'],
  PromptManagement: ['prompt:list'],
  SkillManagement: ['skill:list'],
  ShareCenter: ['share:list'],
  CostDashboard: ['cost:view'],
  BudgetManagement: ['budget:list'],
  EvaluationCenter: ['evaluation:list'],
  EvaluationGate: ['evaluation:list'],
  AbTest: ['ab-test:view'],
  SystemUser: ['system:user:list'],
  SystemRole: ['system:role:list'],
  SystemPermission: ['system:permission:tree'],
  SystemMenu: ['system:permission:tree'],
  SystemDict: ['system:dict:list'],
  SystemOnline: ['system:online:list'],
  SystemTenant: ['system:tenant:list'],
  SystemModels: ['model:list'],
  SystemAudit: ['system:audit'],
  SystemPolicy: ['system:policy'],
}

/**
 * 不设页面权限的路由。新增条目必须写明理由：
 * 后端对应接口没有权限注解（由属主 / 租户 / Token 校验），或页面本身不需要业务权限。
 */
const intentionallyOpen: Record<string, string> = {
  DashboardOverview: '静态展示',
  UserProfile: '只操作当前登录用户自己的资料',
  LongTermMemory: '后端接口按 Agent 归属校验，无权限注解',
  NotificationList: '后端接口按通知接收人过滤，无权限注解',
  NotificationWebhooks: '后端接口无权限注解',
  SystemApiTokens: '后端接口按 Token 属主过滤，无权限注解',
  LoginPage: '登录页',
  OAuth2Callback: '三方登录回调',
  NotFound: '错误页',
  UnauthorizedPage: '错误页',
  PublicShare: '公开分享页：凭分享 token 匿名访问，后端校验 token/启用/过期/租户并限频',
  PublicShareEmbed: '公开分享 iframe 嵌入页：同 PublicShare',
}

describe('路由权限与后端一致', () => {
  it.each(Object.entries(expected))('%s 声明的权限是 %j', (name, permissions) => {
    const route = findRoute(name)
    expect(route, `找不到路由 ${name}`).toBeDefined()
    expect(route!.meta?.permissions).toEqual(permissions)
  })

  it('受控路由全部要求登录', () => {
    for (const name of Object.keys(expected)) {
      expect(findRoute(name)!.meta?.requiresAuth, name).toBe(true)
    }
  })

  it('每个页面路由要么声明权限，要么写明为什么不声明', () => {
    const undeclared = pageRoutes()
      .filter((route) => !route.meta?.permissions && !intentionallyOpen[String(route.name)])
      .map((route) => String(route.name))
    expect(undeclared, '新增页面请声明 meta.permissions，或加入 intentionallyOpen 并写明理由').toEqual([])
  })

  it('受控路由清单与实际路由一一对应', () => {
    const gated = pageRoutes().filter((route) => route.meta?.permissions).map((route) => String(route.name)).sort()
    expect(gated).toEqual(Object.keys(expected).sort())
  })
})
