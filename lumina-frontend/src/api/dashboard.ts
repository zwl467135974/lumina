/**
 * Dashboard 聚合 API — 汇总多个模块数据
 */
import { listAgents, listAgentTasks, type AgentTaskVO } from './modules/agent'
import { getCostSummary } from './modules/cost'

export interface DashboardStats {
  agentCount: number
  /** 任务总数（任务列表接口没有日期筛选，算不出"今日"） */
  totalTasks: number
  totalTokens: number
  totalCost: number
}

/**
 * 获取 Dashboard 统计数据（聚合 Agent 数量 + 任务 + 成本）
 */
export async function getStats(): Promise<DashboardStats> {
  const [agentsRes, tasksRes, costRes] = await Promise.allSettled([
    listAgents({ pageNum: 1, pageSize: 1 }),
    listAgentTasks({ pageNum: 1, pageSize: 1 }),
    getCostSummary()
  ])

  return {
    agentCount: agentsRes.status === 'fulfilled' ? agentsRes.value.data.total : 0,
    totalTasks: tasksRes.status === 'fulfilled' ? tasksRes.value.data.total : 0,
    totalTokens: costRes.status === 'fulfilled' ? costRes.value.data.totalTokens ?? 0 : 0,
    totalCost: costRes.status === 'fulfilled' ? Number(costRes.value.data.totalCost ?? 0) : 0,
  }
}

/** 近期任务：任务接口只给 agentId，列表里显示数字认不出是谁，这里补上 Agent 名称（找不到时为空，页面回退显示 ID） */
export interface RecentTaskVO extends AgentTaskVO {
  agentName?: string
}

/** 取 Agent 名称时最多拉多少个：首页不为名字翻页，超出部分的行显示 ID */
const AGENT_NAME_LOOKUP_SIZE = 100

/**
 * 获取近期任务列表
 */
export async function getRecentTasks(limit = 5): Promise<RecentTaskVO[]> {
  const [taskRes, agentsRes] = await Promise.all([
    listAgentTasks({ pageNum: 1, pageSize: limit }),
    // 名称只是锦上添花：拉不到不影响任务列表
    listAgents({ pageNum: 1, pageSize: AGENT_NAME_LOOKUP_SIZE }).catch(() => null)
  ])
  const names = new Map<number, string>()
  for (const agent of agentsRes?.data.list ?? []) {
    names.set(agent.agentId, agent.agentName)
  }
  return (taskRes.data.list ?? []).map((task) => ({ ...task, agentName: names.get(task.agentId) }))
}
