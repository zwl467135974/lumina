/**
 * 工作流节点类型配置
 */
/**
 * 节点属性：每种节点类型用到其中一部分（默认值见 NODE_TYPES[*].defaultProperties）
 *
 * 设计器的属性面板按节点类型 v-model 到这些字段上，YAML 里节点上除 id / type / name 之外的键就是它们
 */
export interface NodeProperties {
  agentId?: number
  input?: string
  outputVar?: string
  expression?: string
  waitAll?: boolean
  iterations?: number
  decisionVar?: string
  method?: string
  url?: string
  headers?: string
  body?: string
  responseVar?: string
  duration?: number
  timeUnit?: 'seconds' | 'minutes' | 'hours'
  language?: 'javascript' | 'python'
  script?: string
}

export interface NodeTypeConfig {
  type: string
  /** 名称在语言包里的键（workflow.nodeType.*）：面板上的名字与新建节点的默认名都按当前语言取 */
  labelKey: string
  icon: string
  color: string
  bgColor: string
  defaultProperties: NodeProperties
}

export const NODE_TYPES: Record<string, NodeTypeConfig> = {
  start: {
    type: 'start',
    labelKey: 'workflow.nodeType.start',
    icon: '▶',
    color: '#10b981',
    bgColor: '#ecfdf5',
    defaultProperties: {}
  },
  end: {
    type: 'end',
    labelKey: 'workflow.nodeType.end',
    icon: '⏹',
    color: '#ef4444',
    bgColor: '#fef2f2',
    defaultProperties: {}
  },
  agent: {
    type: 'agent',
    labelKey: 'workflow.nodeType.agent',
    icon: '🤖',
    color: '#4f46e5',
    bgColor: '#eef2ff',
    defaultProperties: { agentId: 1, input: '', outputVar: '' }
  },
  http: {
    type: 'http',
    labelKey: 'workflow.nodeType.http',
    icon: '🌐',
    color: '#0ea5e9',
    bgColor: '#f0f9ff',
    defaultProperties: { method: 'GET', url: '', headers: '{}', body: '', responseVar: 'httpResult' }
  },
  condition: {
    type: 'condition',
    labelKey: 'workflow.nodeType.condition',
    icon: '🔀',
    color: '#f59e0b',
    bgColor: '#fffbeb',
    defaultProperties: { expression: '' }
  },
  loop: {
    type: 'loop',
    labelKey: 'workflow.nodeType.loop',
    icon: '🔁',
    color: '#f56c6c',
    bgColor: '#fef0f0',
    defaultProperties: { iterations: 3, input: '' }
  },
  parallel: {
    type: 'parallel',
    labelKey: 'workflow.nodeType.parallel',
    icon: '⚡',
    color: '#67c23a',
    bgColor: '#f0f9eb',
    defaultProperties: { waitAll: true }
  },
  delay: {
    type: 'delay',
    labelKey: 'workflow.nodeType.delay',
    icon: '⏱',
    color: '#8b5cf6',
    bgColor: '#f5f3ff',
    defaultProperties: { duration: 5, timeUnit: 'seconds' }
  },
  code: {
    type: 'code',
    labelKey: 'workflow.nodeType.code',
    icon: '📝',
    color: '#6366f1',
    bgColor: '#eef2ff',
    defaultProperties: { language: 'javascript', script: '', outputVar: 'codeResult' }
  },
  transform: {
    type: 'transform',
    labelKey: 'workflow.nodeType.transform',
    icon: '🔄',
    color: '#64748b',
    bgColor: '#f8fafc',
    defaultProperties: { expression: '' }
  },
  human: {
    type: 'human',
    labelKey: 'workflow.nodeType.human',
    icon: '✋',
    color: '#ec4899',
    bgColor: '#fdf2f8',
    defaultProperties: { decisionVar: '' }
  }
}

export const PALETTE_NODES = Object.values(NODE_TYPES)

/** 节点类型的名称（按当前语言）；不认识的类型原样返回类型名 */
export function nodeTypeLabel(type: string, t: (key: string) => string): string {
  const config = NODE_TYPES[type]
  return config ? t(config.labelKey) : type
}
