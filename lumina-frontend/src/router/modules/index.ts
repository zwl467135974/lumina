/**
 * 路由模块
 */
import type { AppRouteRecordRaw } from '@/types/router'

// 基础路由（不需要认证）
export const basicRoutes: AppRouteRecordRaw[] = [
  {
    path: '/login',
    name: 'LoginPage',
    component: () => import('@/views/login/index.vue'),
    meta: {
      title: '登录',
      requiresAuth: false
    }
  },
  {
    path: '/oauth2/callback',
    name: 'OAuth2Callback',
    component: () => import('@/views/login/oauth2-callback.vue'),
    meta: {
      title: '三方登录',
      requiresAuth: false
    }
  },
  {
    path: '/404',
    name: 'NotFound',
    component: () => import('@/views/error/404.vue'),
    meta: {
      title: '页面不存在',
      requiresAuth: false
    }
  },
  {
    path: '/401',
    name: 'UnauthorizedPage',
    component: () => import('@/views/error/401.vue'),
    meta: {
      title: '未授权',
      requiresAuth: false
    }
  },
  {
    // 公开分享对话页（匿名，凭分享 token 访问；token 由后端校验）
    path: '/share/:token',
    name: 'PublicShare',
    component: () => import('@/views/share/public-share.vue'),
    props: () => ({ embed: false }),
    meta: {
      title: '智能助手',
      requiresAuth: false
    }
  },
  {
    // 公开分享 iframe 嵌入页（同 PublicShare，去掉页头/外边距并允许被任意站点内嵌）
    path: '/embed/:token',
    name: 'PublicShareEmbed',
    component: () => import('@/views/share/public-share.vue'),
    props: () => ({ embed: true }),
    meta: {
      title: '智能助手',
      requiresAuth: false
    }
  }
]

// Agent 路由
export const agentRoutes: AppRouteRecordRaw[] = [
  {
    path: '/',
    name: 'DashboardOverview',
    component: () => import('@/views/dashboard/index.vue'),
    meta: {
      title: '仪表盘',
      icon: 'Odometer',
      requiresAuth: true
    }
  },
  {
    path: '/agent',
    name: 'Agent',
    redirect: '/agent/list',
    meta: {
      title: 'Agent 管理',
      icon: 'Agent',
      requiresAuth: true
    },
    children: [
      {
        path: 'list',
        name: 'AgentList',
        component: () => import('@/views/agent/index.vue'),
        meta: {
          title: 'Agent 列表',
          requiresAuth: true,
          keepAlive: true,
          permissions: ['agent:list']
        }
      },
      {
        path: 'create',
        name: 'AgentCreate',
        component: () => import('@/views/agent/form.vue'),
        meta: {
          title: '创建 Agent',
          requiresAuth: true,
          permissions: ['agent:create']
        }
      },
      {
        path: 'edit/:id',
        name: 'AgentEdit',
        component: () => import('@/views/agent/form.vue'),
        meta: {
          title: '编辑 Agent',
          requiresAuth: true,
          permissions: ['agent:update'],
          hidden: true,
          activeMenu: '/agent/list'
        }
      },
      {
        path: 'detail/:id',
        name: 'AgentDetail',
        component: () => import('@/views/agent/detail.vue'),
        meta: {
          title: 'Agent 详情',
          requiresAuth: true,
          hidden: true,
          activeMenu: '/agent/list',
          permissions: ['agent:list']
        }
      },
      {
        path: 'tasks',
        name: 'AgentTasks',
        component: () => import('@/views/task/index.vue'),
        meta: {
          title: '异步任务',
          requiresAuth: true,
          keepAlive: true,
          permissions: ['agent:list', 'agent:execute']
        }
      },
      {
          path: 'triggers',
          name: 'AgentTriggers',
          component: () => import('@/views/trigger/index.vue'),
          meta: {
            title: '触发器',
          requiresAuth: true,
          keepAlive: true,
          permissions: ['agent:trigger']
        }
      },
      {
        path: 'channels',
        name: 'AgentChannels',
        component: () => import('@/views/channel/index.vue'),
        meta: {
          title: '通道',
          requiresAuth: true,
          keepAlive: true,
          permissions: ['agent:channel']
        }
      },
      {
        path: 'trace',
        name: 'AgentTrace',
        component: () => import('@/views/agent/trace.vue'),
        meta: {
          title: '推理追踪',
          requiresAuth: true,
          keepAlive: true,
          permissions: ['agent:trace']
        }
      }
    ]
  }
]

// 系统路由
export const systemRoutes: AppRouteRecordRaw[] = [
  {
    path: '/profile',
    name: 'UserProfile',
    component: () => import('@/views/profile/index.vue'),
    meta: {
      title: '个人中心',
      requiresAuth: true
    }
  },
  {
    path: '/system',
    name: 'System',
    redirect: '/system/user',
    meta: {
      title: '系统管理',
      icon: 'Setting',
      requiresAuth: true
    },
    children: [
      {
        path: 'user',
        name: 'SystemUser',
        component: () => import('@/views/system/user.vue'),
        meta: {
          title: '用户管理',
          requiresAuth: true,
          permissions: ['system:user:list'],
          keepAlive: true
        }
      },
      {
        path: 'role',
        name: 'SystemRole',
        component: () => import('@/views/system/role.vue'),
        meta: {
          title: '角色管理',
          requiresAuth: true,
          permissions: ['system:role:list'],
          keepAlive: true
        }
      },
      {
        path: 'permission',
        name: 'SystemPermission',
        component: () => import('@/views/system/permission.vue'),
        meta: {
          title: '权限管理',
          requiresAuth: true,
          permissions: ['system:permission:tree'],
          keepAlive: true
        }
      },
      {
        path: 'menu',
        name: 'SystemMenu',
        component: () => import('@/views/system/menu.vue'),
        meta: {
          title: '菜单管理',
          requiresAuth: true,
          keepAlive: true,
          permissions: ['system:permission:tree']
        }
      },
      {
        path: 'dict',
        name: 'SystemDict',
        component: () => import('@/views/system/dict.vue'),
        meta: {
          title: '字典管理',
          requiresAuth: true,
          keepAlive: true,
          permissions: ['system:dict:list']
        }
      },
      {
        path: 'online',
        name: 'SystemOnline',
        component: () => import('@/views/system/online.vue'),
        meta: {
          title: '在线用户',
          requiresAuth: true,
          keepAlive: true,
          permissions: ['system:online:list']
        }
      },
      {
        path: 'tenant',
        name: 'SystemTenant',
        component: () => import('@/views/system/tenant.vue'),
        meta: {
          title: '租户管理',
          requiresAuth: true,
          permissions: ['system:tenant:list'],
          keepAlive: true
        }
      },
      {
        path: 'audit',
        name: 'SystemAudit',
        component: () => import('@/views/system/audit.vue'),
        meta: {
          title: '审计日志',
          requiresAuth: true,
          keepAlive: true,
          permissions: ['system:audit']
        }
      },
      {
        path: 'policy',
        name: 'SystemPolicy',
        component: () => import('@/views/system/policy.vue'),
        meta: {
          title: '策略护栏',
          requiresAuth: true,
          keepAlive: true,
          permissions: ['system:policy']
        }
      },
      {
        path: 'models',
        name: 'SystemModels',
        component: () => import('@/views/system/models.vue'),
        meta: {
          title: '模型管理',
          requiresAuth: true,
          permissions: ['model:list'],
          keepAlive: true
        }
      },
      {
        path: 'api-tokens',
        name: 'SystemApiTokens',
        component: () => import('@/views/system/api-tokens.vue'),
        meta: {
          title: 'API Token',
          requiresAuth: true,
          keepAlive: true
        }
      }
    ]
  }
]

// 知识库路由
export const knowledgeRoutes: AppRouteRecordRaw[] = [
  {
    path: '/knowledge',
    name: 'KnowledgeBase',
    component: () => import('@/views/knowledge/index.vue'),
    meta: {
      title: '知识库',
      icon: 'Document',
      requiresAuth: true,
      keepAlive: true,
      permissions: ['knowledge:list']
    }
  }
]

// 监控路由
export const monitorRoutes: AppRouteRecordRaw[] = [
  {
    path: '/monitor',
    name: 'Monitor',
    redirect: '/monitor/tools',
    meta: {
      title: '监控中心',
      icon: 'Monitor',
      requiresAuth: true
    },
    children: [
      {
        path: 'tools',
        name: 'MonitorTools',
        component: () => import('@/views/monitor/tools.vue'),
        meta: {
          title: '工具监控',
          requiresAuth: true,
          // 工具调用记录是平台级数据，接口按 monitor 校验
          permissions: ['monitor']
        }
      },
      {
        path: 'mcp',
        name: 'MonitorMcp',
        component: () => import('@/views/monitor/mcp.vue'),
        meta: {
          title: 'MCP 管理',
          requiresAuth: true,
          // MCP 服务是平台级配置，接口按 monitor:mcp 校验
          permissions: ['monitor:mcp']
        }
      }
    ]
  }
]

// 工作流路由
export const workflowRoutes: AppRouteRecordRaw[] = [
  {
    path: '/workflow',
    name: 'Workflow',
    redirect: '/workflow/list',
    meta: {
      title: '工作流',
      icon: 'Connection',
      requiresAuth: true
    },
    children: [
      {
        path: 'list',
        name: 'WorkflowList',
        component: () => import('@/views/workflow/index.vue'),
        meta: {
          title: '工作流管理',
          requiresAuth: true,
          keepAlive: true,
          permissions: ['workflow:list']
        }
      },
      {
        path: 'detail/:id',
        name: 'WorkflowDetail',
        component: () => import('@/views/workflow/detail.vue'),
        meta: {
          title: '执行详情',
          requiresAuth: true,
          hidden: true,
          activeMenu: '/workflow/list',
          permissions: ['workflow:list']
        }
      },
      {
        path: 'designer',
        name: 'WorkflowDesignerNew',
        component: () => import('@/views/workflow/designer/index.vue'),
        meta: {
          title: '可视化设计',
          requiresAuth: true,
          hidden: true,
          activeMenu: '/workflow/list',
          permissions: ['workflow:create']
        }
      },
      {
        path: 'designer/:id',
        name: 'WorkflowDesignerEdit',
        component: () => import('@/views/workflow/designer/index.vue'),
        meta: {
          title: '编辑工作流',
          requiresAuth: true,
          hidden: true,
          activeMenu: '/workflow/list',
          permissions: ['workflow:update']
        }
      }
    ]
  }
]

// Prompt 路由
export const promptRoutes: AppRouteRecordRaw[] = [
  {
    path: '/prompt',
    name: 'PromptManagement',
    component: () => import('@/views/prompt/index.vue'),
    meta: {
      title: 'Prompt 管理',
      icon: 'EditPen',
      requiresAuth: true,
      keepAlive: true,
      permissions: ['prompt:list']
    }
  }
]

// 技能管理路由（渐进披露）
export const skillRoutes: AppRouteRecordRaw[] = [
  {
    path: '/skill',
    name: 'SkillManagement',
    component: () => import('@/views/skill/index.vue'),
    meta: {
      title: '技能管理',
      icon: 'MagicStick',
      requiresAuth: true,
      keepAlive: true,
      permissions: ['skill:list']
    }
  }
]

// 分享中心路由（模板与角色包）
export const shareRoutes: AppRouteRecordRaw[] = [
  {
    path: '/share',
    name: 'ShareCenter',
    component: () => import('@/views/share/index.vue'),
    meta: {
      title: '分享中心',
      icon: 'Share',
      requiresAuth: true,
      keepAlive: true,
      permissions: ['share:list']
    }
  }
]

// 成本仪表盘路由
export const costRoutes: AppRouteRecordRaw[] = [
  {
    path: '/cost',
    name: 'CostDashboard',
    component: () => import('@/views/cost/index.vue'),
    meta: {
      title: '成本仪表盘',
      icon: 'Money',
      requiresAuth: true,
      keepAlive: true,
      permissions: ['cost:view']
    }
  }
]

// 预算管理路由
export const budgetRoutes: AppRouteRecordRaw[] = [
  {
    path: '/budget',
    name: 'BudgetManagement',
    component: () => import('@/views/budget/index.vue'),
    meta: {
      title: '预算管理',
      icon: 'Wallet',
      requiresAuth: true,
      keepAlive: true,
      permissions: ['budget:list']
    }
  }
]

// Agent 评估路由
export const evaluationRoutes: AppRouteRecordRaw[] = [
  {
    path: '/evaluation',
    name: 'EvaluationCenter',
    component: () => import('@/views/evaluation/index.vue'),
    meta: {
      title: 'Agent 评估',
      icon: 'DataAnalysis',
      requiresAuth: true,
      keepAlive: true,
      permissions: ['evaluation:list']
    }
  },
  {
    path: '/evaluation/gate',
    name: 'EvaluationGate',
    component: () => import('@/views/evaluation/gate.vue'),
    meta: {
      title: '评测门禁',
      icon: 'CircleCheck',
      requiresAuth: true,
      keepAlive: true,
      activeMenu: '/evaluation',
      permissions: ['evaluation:list']
    }
  }
]

// 知识库联邦路由（已合并到知识库页面，重定向）
export const knowledgeBaseRoutes: AppRouteRecordRaw[] = [
  {
    path: '/knowledge-base',
    redirect: '/knowledge'
  }
]

// A/B 测试路由
export const abTestRoutes: AppRouteRecordRaw[] = [
  {
    path: '/ab-test',
    name: 'AbTest',
    component: () => import('@/views/ab-test/index.vue'),
    meta: {
      title: 'A/B 测试',
      icon: 'Aim',
      requiresAuth: true,
      keepAlive: true,
      permissions: ['ab-test:view']
    }
  }
]

// 长期记忆路由
export const memoryRoutes: AppRouteRecordRaw[] = [
  {
    path: '/memory',
    name: 'LongTermMemory',
    component: () => import('@/views/memory/index.vue'),
    meta: {
      title: '长期记忆',
      icon: 'Coin',
      requiresAuth: true,
      keepAlive: true
    }
  }
]

// 通知中心路由
export const notificationRoutes: AppRouteRecordRaw[] = [
  {
    path: '/notification',
    name: 'Notification',
    redirect: '/notification/list',
    meta: {
      title: '通知中心',
      icon: 'Bell',
      requiresAuth: true
    },
    children: [
      {
        path: 'list',
        name: 'NotificationList',
        component: () => import('@/views/notification/index.vue'),
        meta: {
          title: '通知列表',
          requiresAuth: true,
          keepAlive: true
        }
      },
      {
        path: 'webhooks',
        name: 'NotificationWebhooks',
        component: () => import('@/views/notification/webhooks.vue'),
        meta: {
          title: 'Webhook 订阅',
          requiresAuth: true
        }
      }
    ]
  }
]
