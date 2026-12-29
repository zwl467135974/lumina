/**
 * YAML ↔ Vue Flow 双向同步工具
 */
import * as yaml from 'js-yaml'
import type { Edge, Node } from '@vue-flow/core'
import type { NodeProperties } from './node-types'

/** 画布上的节点的 data：节点配置（名称 / 类型 / 属性） */
export interface FlowNodeData {
  label: string
  nodeType: string
  properties: NodeProperties
}

/** 画布上的节点。Vue Flow 的 Node 里 data 是可选的，设计器的节点一律带 data（新建 / 解析 YAML 都会填） */
export type FlowNode = Node<FlowNodeData> & { data: FlowNodeData }

/** 画布上的边 */
export type FlowEdge = Edge

/** YAML 文档里的一个节点：除了 id / type / name，其余键都是节点属性 */
type YamlNode = Record<string, unknown>

export interface WorkflowYAML {
  name?: string
  description?: string
  inputs?: Array<{ name: string; type?: string; required?: boolean }>
  nodes?: YamlNode[]
  edges?: Array<Record<string, unknown>>
  outputs?: Record<string, string>
}

/**
 * 将 Vue Flow 节点+边导出为 YAML 字符串
 */
export function graphToYaml(
  nodes: FlowNode[],
  edges: FlowEdge[],
  meta: { name: string; description?: string }
): string {
  const yamlNodes: YamlNode[] = nodes.map(n => {
    const node: YamlNode = {
      id: n.id,
      type: n.data.nodeType,
      name: n.data.label || n.id
    }
    // 没填的属性不写进 YAML（空串 / null 的字段写进去反而像"填了空值"）
    for (const [key, value] of Object.entries(n.data.properties)) {
      if (value !== '' && value !== null && value !== undefined) {
        node[key] = value
      }
    }
    return node
  })

  const yamlEdges = edges.map(e => ({ from: e.source, to: e.target }))

  const doc: WorkflowYAML = {
    name: meta.name || 'workflow',
    description: meta.description || '',
    nodes: yamlNodes,
    edges: yamlEdges
  }

  return yaml.dump(doc, { indent: 2, lineWidth: 120 })
}

/** 取 YAML 里的字符串 / 数字当标识用；其它形态当作没填 */
const text = (value: unknown): string => (typeof value === 'string' || typeof value === 'number' ? String(value) : '')

const isPlainObject = (value: unknown): value is Record<string, unknown> =>
  typeof value === 'object' && value !== null && !Array.isArray(value)

/**
 * 将 YAML 字符串解析为 Vue Flow 节点+边
 *
 * YAML 是用户手写的：字段类型不做假设——根节点不是对象、nodes / edges 不是数组时得到空画布，没有 from / to 的边不画
 */
export function yamlToGraph(yamlStr: string): {
  nodes: FlowNode[]
  edges: FlowEdge[]
  meta: { name: string; description?: string }
} {
  const nodes: FlowNode[] = []
  const edges: FlowEdge[] = []
  const empty = { nodes, edges, meta: { name: '', description: '' } }
  // 空文档不是解析错误（js-yaml 会抛 "expected a document"）：交给页面的"至少一个节点"校验去提示
  if (!yamlStr.trim()) return empty
  const loaded: unknown = yaml.load(yamlStr)
  if (!isPlainObject(loaded)) return empty
  const doc = loaded as WorkflowYAML

  const xStart = 100
  const yStart = 80
  const xStep = 280
  const yStep = 160

  const rawNodes = Array.isArray(doc.nodes) ? doc.nodes : []
  const nodeId = (raw: YamlNode, idx: number) => text(raw.id) || `node-${idx}`

  rawNodes.forEach((item, idx) => {
    // 节点写成了标量（如 "- foo"）：没有可画的
    if (!isPlainObject(item)) return
    const raw: YamlNode = item
    const id = nodeId(raw, idx)

    // 除 id / type / name 外的键都是节点属性；形态由节点类型约定（见 NodeProperties），这里不逐个校验
    const properties: Record<string, unknown> = {}
    for (const [key, value] of Object.entries(raw)) {
      if (!['id', 'type', 'name'].includes(key)) {
        properties[key] = value
      }
    }

    nodes.push({
      id,
      type: 'workflowNode',
      position: {
        x: xStart + (idx % 3) * xStep,
        y: yStart + Math.floor(idx / 3) * yStep
      },
      data: {
        label: text(raw.name) || id,
        nodeType: text(raw.type) || 'agent',
        properties: properties as NodeProperties
      }
    })
  })

  const rawEdges = Array.isArray(doc.edges) ? doc.edges : []
  rawEdges.forEach((item, idx) => {
    if (!isPlainObject(item)) return
    const raw: Record<string, unknown> = item
    const from = text(raw.from)
    const to = text(raw.to)
    if (!from || !to) return
    edges.push({
      id: `edge-${idx}`,
      source: from,
      target: to,
      sourceHandle: null
    })
  })

  // 从 condition 节点的 branches 解析额外的 edges
  rawNodes.forEach((item, idx) => {
    if (!isPlainObject(item)) return
    const raw: YamlNode = item
    if (raw.type !== 'condition' && raw.type !== 'loop' && raw.type !== 'parallel') return
    if (!Array.isArray(raw.branches)) return
    raw.branches.forEach((branch: unknown, bidx: number) => {
      const to = text((branch as { to?: unknown } | null)?.to)
      if (!to) return
      edges.push({
        id: `edge-branch-${nodeId(raw, idx)}-${bidx}`,
        source: nodeId(raw, idx),
        target: to,
        sourceHandle: null
      })
    })
  })

  return {
    nodes,
    edges,
    meta: {
      name: doc.name || '',
      description: doc.description || ''
    }
  }
}
