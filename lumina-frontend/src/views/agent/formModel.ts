import type { FallbackProvider, LlmConfig } from '@/types/api'

/**
 * Agent 编辑表单与接口之间的换算。
 *
 * 回包（AgentVO）的 tools 是逗号分隔的文本、llmConfig 是 JSON 文本（字段名用的是后端的 modelType，
 * apiKey 脱敏后是 null，备选 Provider 的 Key 同样）；请求 DTO 的 tools 是数组、llmConfig 是对象。两边不对称，在这里收口。
 */

/** 逗号分隔的文本 → 去掉空白项的数组 */
export function toToolList(tools: string | null | undefined): string[] {
  return (tools ?? '').split(',').map(name => name.trim()).filter(Boolean)
}

/** 表单里的一个备选 Provider（apiKey 永远不回填：留空表示沿用全局 Key） */
export interface FallbackProviderValues {
  modelType: string
  modelName: string
  apiKey: string
  baseUrl: string
}

/** 请求 DTO 带得走的模型配置 */
export interface PersistedLlmValues {
  provider: string
  modelName: string
  apiKey: string
  baseUrl: string
  temperature: number
  maxTokens: number
  topP: number
  frequencyPenalty: number
  presencePenalty: number
  fallbackProviders: FallbackProviderValues[]
}

/** 后端对备选 Provider 数量的上限（LlmConfigDTO 上的 @Size） */
export const MAX_FALLBACK_PROVIDERS = 5

/**
 * JSON 文本 → 表单字段。没有配置、或不是合法 JSON 对象时返回 null（表单保持默认值）。
 * apiKey 永远不回填：接口回的是脱敏值，留空表示沿用已保存的 Key。
 */
export function toLlmFormValues(raw: string | null | undefined): Partial<PersistedLlmValues> | null {
  if (!raw || !raw.trim()) {
    return null
  }
  let parsed: unknown
  try {
    parsed = JSON.parse(raw)
  } catch {
    return null
  }
  if (parsed === null || typeof parsed !== 'object' || Array.isArray(parsed)) {
    return null
  }
  const source = parsed as Record<string, unknown>
  const values: Partial<PersistedLlmValues> = {}
  const provider = text(source.modelType) || text(source.provider) || text(source.type)
  if (provider) values.provider = provider
  const modelName = text(source.modelName)
  if (modelName) values.modelName = modelName
  values.baseUrl = text(source.baseUrl)
  for (const key of ['temperature', 'topP', 'frequencyPenalty', 'presencePenalty'] as const) {
    const value = number(source[key])
    if (value !== null) values[key] = value
  }
  const maxTokens = number(source.maxTokens)
  if (maxTokens !== null) values.maxTokens = Math.trunc(maxTokens)
  values.fallbackProviders = toFallbackRows(source.fallbackProviders)
  return values
}

/** 回包里的备选 Provider 数组 → 表单行（不是对象数组的当成没有；什么都没填的空行不回填） */
function toFallbackRows(raw: unknown): FallbackProviderValues[] {
  if (!Array.isArray(raw)) return []
  return raw
    .filter((row): row is Record<string, unknown> => !!row && typeof row === 'object' && !Array.isArray(row))
    .filter(row => text(row.modelType) || text(row.provider) || text(row.type) || text(row.modelName) || text(row.baseUrl))
    .map(row => ({
      modelType: text(row.modelType) || text(row.provider) || text(row.type),
      modelName: text(row.modelName),
      apiKey: '',
      baseUrl: text(row.baseUrl)
    }))
}

/**
 * 表单值 → 请求 DTO 的 llmConfig（字段顺序固定）。apiKey 为空时不带这个字段（后端沿用已保存的 Key，
 * 运行时对空 Key 回退到全局 Key）；没填模型名的备选行不提交
 */
export function toLlmPayload(values: PersistedLlmValues): LlmConfig {
  const payload: LlmConfig = {
    provider: values.provider,
    modelName: values.modelName,
    baseUrl: values.baseUrl,
    temperature: values.temperature,
    maxTokens: values.maxTokens,
    topP: values.topP,
    frequencyPenalty: values.frequencyPenalty,
    presencePenalty: values.presencePenalty
  }
  if (values.apiKey) {
    payload.apiKey = values.apiKey
  }
  const fallbacks: FallbackProvider[] = []
  for (const row of values.fallbackProviders ?? []) {
    if (!row.modelName.trim()) continue
    const fallback: FallbackProvider = {
      modelType: row.modelType.trim(),
      modelName: row.modelName.trim(),
      baseUrl: row.baseUrl.trim()
    }
    if (row.apiKey.trim()) {
      fallback.apiKey = row.apiKey.trim()
    }
    fallbacks.push(fallback)
  }
  if (fallbacks.length) {
    payload.fallbackProviders = fallbacks
  }
  return payload
}

/** "模型配置这一节有没有改过"的比较依据：字段顺序固定；apiKey 参与比较（只换了 Key 也要提交），备选行同样参与 */
export function llmSnapshot(values: PersistedLlmValues): string {
  return JSON.stringify(toLlmPayload(values))
}

function text(value: unknown): string {
  return typeof value === 'string' ? value.trim() : ''
}

function number(value: unknown): number | null {
  return typeof value === 'number' && Number.isFinite(value) ? value : null
}
