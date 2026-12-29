/**
 * Route/menu title localization helpers.
 *
 * 路由的 meta.title 与权限表里的菜单名都是中文字面量，靠这张表换成语言键。
 * 新增路由（或菜单权限）时在这里登记一行——`title.test.ts` 会核对每条路由的标题都能在中英文里解析出来。
 */
const titleKeyMap: Record<string, string> = {
  '登录': 'route.login',
  '三方登录': 'route.oauth2',
  '页面不存在': 'route.notFound',
  '未授权': 'route.unauthorized',
  '智能助手': 'publicShare.title',
  '仪表盘': 'menu.dashboard',
  'Agent 管理': 'menu.agent',
  'Agent 列表': 'menu.agentList',
  '创建 Agent': 'agent.create',
  '编辑 Agent': 'agent.edit',
  'Agent 详情': 'agent.detail',
  '异步任务': 'menu.agentTasks',
  '工作流': 'menu.workflowRoot',
  '工作流管理': 'menu.workflow',
  '工作流列表': 'menu.workflowList',
  '执行详情': 'workflow.detail',
  '可视化设计': 'workflow.designer',
  '编辑工作流': 'workflow.edit',
  '知识库': 'menu.knowledge',
  '知识库联邦': 'menu.knowledgeBase',
  'Prompt 管理': 'menu.prompt',
  '技能管理': 'menu.skill',
  '分享中心': 'menu.share',
  '成本仪表盘': 'menu.cost',
  '预算管理': 'menu.budget',
  'Agent 评估': 'menu.evaluation',
  '评测门禁': 'menu.gate',
  '个人中心': 'menu.profile',
  '系统管理': 'menu.system',
  '用户管理': 'menu.user',
  '角色管理': 'menu.role',
  '权限管理': 'menu.permission',
  '租户管理': 'menu.tenant',
  '模型管理': 'menu.model',
  '菜单管理': 'menu.menu',
  '字典管理': 'menu.dict',
  '在线用户': 'menu.online',
  '审计日志': 'menu.audit',
  '策略护栏': 'menu.policy',
  '监控中心': 'menu.monitorCenter',
  '工具监控': 'menu.monitor',
  'MCP 管理': 'menu.mcpMgmt',
  '通知中心': 'menu.notification',
  '通知列表': 'menu.notificationList',
  'A/B 测试': 'menu.abTest',
  '长期记忆': 'menu.memory',
  '推理追踪': 'menu.trace',
  '定时触发器': 'menu.trigger',
  '触发器': 'menu.trigger',
  '通道': 'menu.channel',
  'Webhook 订阅': 'menu.webhook',
  'API Token': 'menu.apiToken'
}

export function localizeTitle(title: string | undefined, t: (key: string) => string): string {
  if (!title) return ''
  const key = titleKeyMap[title]
  return key ? t(key) : title
}

/** 浏览器标签页标题："<当前页标题> - <应用名>"；没有页面标题时只留应用名，没有应用名时不留分隔符 */
export function formatDocumentTitle(localizedTitle: string, appTitle: string | undefined): string {
  const app = appTitle ?? ''
  if (!localizedTitle) return app
  return app ? `${localizedTitle} - ${app}` : localizedTitle
}
