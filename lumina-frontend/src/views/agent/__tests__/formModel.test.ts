import { describe, it, expect } from 'vitest'
import {
  toToolList,
  toLlmFormValues,
  toLlmPayload,
  llmSnapshot,
  MAX_FALLBACK_PROVIDERS,
  type PersistedLlmValues
} from '../formModel'

const values = (patch: Partial<PersistedLlmValues> = {}): PersistedLlmValues => ({
  provider: 'openai',
  modelName: 'glm-4-flash',
  apiKey: '',
  baseUrl: '',
  temperature: 0.7,
  maxTokens: 4096,
  topP: 0.9,
  frequencyPenalty: 0,
  presencePenalty: 0,
  fallbackProviders: [],
  ...patch
})

describe('Agent 表单与接口的换算', () => {
  describe('工具白名单：逗号分隔的文本 → 数组', () => {
    it('按逗号拆开并去掉空白项', () => {
      expect(toToolList('a2a.getAgentCard,a2a.callAgent')).toEqual(['a2a.getAgentCard', 'a2a.callAgent'])
      expect(toToolList(' util.calculate , none ')).toEqual(['util.calculate', 'none'])
    })

    it('只有"不使用任何工具"这一个值时保持原样（空数组在后端是全部工具）', () => {
      expect(toToolList('none')).toEqual(['none'])
    })

    it('没有配置、空串、只有分隔符都得到空数组', () => {
      expect(toToolList(null)).toEqual([])
      expect(toToolList(undefined)).toEqual([])
      expect(toToolList('')).toEqual([])
      expect(toToolList(' , ')).toEqual([])
    })
  })

  describe('模型配置：JSON 文本 → 表单字段', () => {
    it('按回包的真实形态解析：modelType 当 provider，数值字段各归各位', () => {
      expect(toLlmFormValues(JSON.stringify({
        modelType: 'openai', modelName: 'glm-4-flash', apiKey: null,
        baseUrl: 'https://example.invalid/v1', temperature: 0.3, maxTokens: 2000.0, topP: null,
        frequencyPenalty: 0.1, presencePenalty: -0.5
      }))).toEqual({
        provider: 'openai',
        modelName: 'glm-4-flash',
        baseUrl: 'https://example.invalid/v1',
        temperature: 0.3,
        maxTokens: 2000,
        frequencyPenalty: 0.1,
        presencePenalty: -0.5,
        fallbackProviders: []
      })
    })

    it('备选 Provider 按回包形态回填：Key 永远不回填、空行与不是对象的项不回填', () => {
      expect(toLlmFormValues(JSON.stringify({
        modelType: 'openai', modelName: 'm',
        fallbackProviders: [
          { modelType: 'anthropic', modelName: 'claude', apiKey: 'sk-masked-never-shown', baseUrl: 'https://example.invalid' },
          { modelType: '', modelName: '', apiKey: null, baseUrl: '' },
          'junk', null,
          { provider: 'qwen', modelName: 'qwen-max' }
        ]
      }))).toEqual({
        provider: 'openai',
        modelName: 'm',
        baseUrl: '',
        fallbackProviders: [
          { modelType: 'anthropic', modelName: 'claude', apiKey: '', baseUrl: 'https://example.invalid' },
          { modelType: 'qwen', modelName: 'qwen-max', apiKey: '', baseUrl: '' }
        ]
      })
    })

    it('apiKey 永远不回填（回包是脱敏值）', () => {
      const parsed = toLlmFormValues('{"modelType":"glm","modelName":"glm-4-flash","apiKey":"sk-plain"}')
      expect(parsed).not.toHaveProperty('apiKey')
    })

    it('兼容 provider / type 两种字段名', () => {
      expect(toLlmFormValues('{"provider":"zhipu","modelName":"glm-4"}')?.provider).toBe('zhipu')
      expect(toLlmFormValues('{"type":"qwen","modelName":"qwen-max"}')?.provider).toBe('qwen')
    })

    it('值为 null 的数值字段不出现（表单保持默认值）', () => {
      expect(toLlmFormValues('{"modelType":"openai","modelName":"m","topP":null,"temperature":null}')).toEqual({
        provider: 'openai',
        modelName: 'm',
        baseUrl: '',
        fallbackProviders: []
      })
    })

    it('不是数字、不是有限数的值不采用', () => {
      const parsed = toLlmFormValues('{"modelType":"openai","modelName":"m","temperature":"0.5","topP":"x","maxTokens":1.9}')
      expect(parsed).not.toHaveProperty('temperature')
      expect(parsed).not.toHaveProperty('topP')
      expect(parsed?.maxTokens).toBe(1)
    })

    it('没有配置、空串、非法 JSON、JSON 数组、JSON 标量都得到 null', () => {
      expect(toLlmFormValues(null)).toBeNull()
      expect(toLlmFormValues('')).toBeNull()
      expect(toLlmFormValues('   ')).toBeNull()
      expect(toLlmFormValues('{not json')).toBeNull()
      expect(toLlmFormValues('[{"modelName":"m"}]')).toBeNull()
      expect(toLlmFormValues('"text"')).toBeNull()
      expect(toLlmFormValues('null')).toBeNull()
    })
  })

  describe('提交', () => {
    it('apiKey 为空时不带这个字段', () => {
      expect(toLlmPayload(values())).not.toHaveProperty('apiKey')
    })

    it('填了 apiKey 就带上', () => {
      expect(toLlmPayload(values({ apiKey: 'sk-new' })).apiKey).toBe('sk-new')
    })

    it('快照与字段顺序无关；只换 Key 也会变', () => {
      const a = llmSnapshot(values())
      const b = llmSnapshot({
        apiKey: '', baseUrl: '', modelName: 'glm-4-flash', provider: 'openai', temperature: 0.7, maxTokens: 4096,
        topP: 0.9, frequencyPenalty: 0, presencePenalty: 0, fallbackProviders: []
      })
      expect(b).toBe(a)
      expect(llmSnapshot(values({ apiKey: 'sk-new' }))).not.toBe(a)
      expect(llmSnapshot(values({ modelName: 'gpt-4' }))).not.toBe(a)
    })

    it('备选 Provider：没填模型名的行不提交，Key 留空不带这个字段，首尾空白去掉', () => {
      const payload = toLlmPayload(values({
        fallbackProviders: [
          { modelType: 'anthropic', modelName: ' claude-3 ', apiKey: ' sk-fallback ', baseUrl: ' https://example.invalid ' },
          { modelType: 'openai', modelName: '   ', apiKey: 'sk-dropped-with-the-row', baseUrl: '' }
        ]
      }))
      expect(payload.fallbackProviders).toEqual([
        { modelType: 'anthropic', modelName: 'claude-3', baseUrl: 'https://example.invalid', apiKey: 'sk-fallback' }
      ])
    })

    it('没有备选 Provider 时请求里没有这个字段；增删备选行会改变快照', () => {
      expect(toLlmPayload(values())).not.toHaveProperty('fallbackProviders')
      const one = values({ fallbackProviders: [{ modelType: 'anthropic', modelName: 'claude-3', apiKey: '', baseUrl: '' }] })
      expect(llmSnapshot(one)).not.toBe(llmSnapshot(values()))
      // 回包不带回 Key：回填后的快照与提交前一致，没改过就不会重复提交
      const reloaded = toLlmFormValues(JSON.stringify(toLlmPayload(one))) as PersistedLlmValues
      expect(llmSnapshot({ ...values(), ...reloaded })).toBe(llmSnapshot(one))
    })

    it('备选 Provider 的上限与后端校验一致', () => {
      expect(MAX_FALLBACK_PROVIDERS).toBe(5)
    })
  })
})
