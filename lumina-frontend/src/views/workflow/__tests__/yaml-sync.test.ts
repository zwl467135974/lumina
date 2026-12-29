/**
 * 工作流设计器：YAML ↔ 画布 的双向同步
 *
 * YAML 是用户手写的（设计器的 YAML 模式直接编辑），解析不能假设字段类型；
 * 导出时没填的属性不写进 YAML，否则下次解析出来的默认值全变成"空串"。
 */
import { describe, it, expect } from 'vitest'
import { graphToYaml, yamlToGraph, type FlowNode } from '../designer/yaml-sync'
import { NODE_TYPES } from '../designer/node-types'

const node = (type: string, id: string, properties: Record<string, unknown> = {}): FlowNode => ({
  id,
  type: 'workflowNode',
  position: { x: 0, y: 0 },
  data: { label: `节点 ${id}`, nodeType: type, properties }
})

describe('graphToYaml', () => {
  it('节点导出成「id / type / name + 属性」，空值属性不写', () => {
    const text = graphToYaml(
      [node('agent', 'a1', { agentId: 3, input: '', outputVar: 'out' })],
      [{ id: 'e1', source: 'a1', target: 'a2' }],
      { name: '日报', description: '每天跑' }
    )
    const doc = yamlToGraph(text)
    expect(doc.meta).toEqual({ name: '日报', description: '每天跑' })
    expect(doc.nodes[0].data.nodeType).toBe('agent')
    expect(doc.nodes[0].data.properties).toEqual({ agentId: 3, outputVar: 'out' })
    expect(doc.edges).toEqual([expect.objectContaining({ source: 'a1', target: 'a2' })])
  })

  it('节点类型与画布默认属性对得上：每种类型的默认值都能原样导出再解析回来', () => {
    const nodes = Object.values(NODE_TYPES).map((config, i) => node(config.type, `n${i}`, { ...config.defaultProperties }))
    const round = yamlToGraph(graphToYaml(nodes, [], { name: 'x' }))
    for (const [i, config] of Object.values(NODE_TYPES).entries()) {
      const expected = Object.fromEntries(
        Object.entries(config.defaultProperties).filter(([, v]) => v !== '' && v !== null && v !== undefined)
      )
      expect(round.nodes[i].data.nodeType).toBe(config.type)
      expect(round.nodes[i].data.properties).toEqual(expected)
    }
  })
})

describe('yamlToGraph', () => {
  it('缺 id 的节点按序号补 id；没有 from / to 的边不画', () => {
    const doc = yamlToGraph([
      'name: 手写',
      'nodes:',
      '  - type: agent',
      '    name: 写周报',
      '    agentId: 7',
      'edges:',
      '  - from: node-0',
      '    to: nowhere',
      '  - from: ',
      '  - to: node-0',
    ].join('\n'))
    expect(doc.meta.name).toBe('手写')
    expect(doc.nodes).toHaveLength(1)
    expect(doc.nodes[0]).toMatchObject({ id: 'node-0', data: { label: '写周报', nodeType: 'agent', properties: { agentId: 7 } } })
    expect(doc.edges).toEqual([expect.objectContaining({ source: 'node-0', target: 'nowhere' })])
  })

  it('condition / loop / parallel 节点的 branches 解析成额外的边，分支没有 to 的跳过', () => {
    const doc = yamlToGraph([
      'nodes:',
      '  - id: c1',
      '    type: condition',
      '    branches:',
      '      - to: a',
      '      - name: 没有去向',
      '      - to: b',
      '  - id: x1',
      '    type: agent',
      '    branches:',
      '      - to: 不该出现',
    ].join('\n'))
    expect(doc.edges.map(e => `${e.source}->${e.target}`)).toEqual(['c1->a', 'c1->b'])
    expect(doc.nodes[0].data.properties).toEqual({ branches: expect.any(Array) })
  })

  it('根节点不是对象（比如只写了一个词）时得到空画布，不抛错', () => {
    expect(yamlToGraph('hello')).toEqual({ nodes: [], edges: [], meta: { name: '', description: '' } })
    expect(yamlToGraph('')).toEqual({ nodes: [], edges: [], meta: { name: '', description: '' } })
  })

  it('nodes / edges 里的标量项跳过；两个字段写成了非数组也按空处理', () => {
    const doc = yamlToGraph(['nodes: [foo, { id: a, type: agent }]', 'edges: bar'].join('\n'))
    expect(doc.nodes.map(n => n.id)).toEqual(['a'])
    expect(doc.edges).toEqual([])
    expect(yamlToGraph('nodes: bar').nodes).toEqual([])
  })
})
