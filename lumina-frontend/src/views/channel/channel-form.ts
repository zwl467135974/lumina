/**
 * 通道页的纯逻辑：各平台的凭据字段、表单 → DTO、回调地址拼接、平台配置步骤
 *
 * 不依赖 axios 与组件，便于单测；视图只负责交互与展示。
 */
import type {
  ChannelSessionMode, ChannelType, CreateInboundChannelDTO, InboundChannelVO, UpdateInboundChannelDTO
} from '@/api/modules/channel'

export interface SecretField {
  /** 凭据键名（与后端适配器的 required / optional keys 一致） */
  key: string
  required: boolean
}

/** 各平台凭据字段：必填项与后端适配器一致，顺序即表单顺序 */
export const SECRET_FIELDS: Record<ChannelType, SecretField[]> = {
  DINGTALK: [
    { key: 'appSecret', required: true },
    { key: 'appKey', required: false }
  ],
  WECOM: [
    { key: 'corpId', required: true },
    { key: 'agentId', required: true },
    { key: 'token', required: true },
    { key: 'aesKey', required: true },
    { key: 'secret', required: true }
  ],
  FEISHU: [
    { key: 'appId', required: true },
    { key: 'appSecret', required: true },
    { key: 'verificationToken', required: true },
    { key: 'encryptKey', required: false },
    { key: 'baseUrl', required: false }
  ]
}

export const SESSION_MODES: ChannelSessionMode[] = ['PLAN', 'BUILD', 'YOLO']

export const DEFAULT_SESSION_TIMEOUT_MINUTES = 30

/** 创建 / 编辑表单的状态 */
export interface ChannelFormState {
  name: string
  channelType: ChannelType
  agentId?: number
  /** 平台凭据明文；编辑态只装本次新填的值 */
  secrets: Record<string, string>
  allowUnbound: boolean
  sessionMode: ChannelSessionMode
  sessionTimeoutMinutes: number
  welcomeMessage: string
  remark: string
  enabled: boolean
}

export function emptyChannelForm(channelType: ChannelType = 'DINGTALK'): ChannelFormState {
  return {
    name: '',
    channelType,
    agentId: undefined,
    secrets: {},
    allowUnbound: false,
    sessionMode: 'PLAN',
    sessionTimeoutMinutes: DEFAULT_SESSION_TIMEOUT_MINUTES,
    welcomeMessage: '',
    remark: '',
    enabled: true
  }
}

/** 编辑态：用通道数据填表；凭据不回显（后端也不返回），只留空等用户重填 */
export function formFromChannel(channel: InboundChannelVO): ChannelFormState {
  return {
    ...emptyChannelForm(channel.channelType),
    name: channel.name,
    agentId: channel.agentId,
    allowUnbound: channel.allowUnbound === 1,
    sessionMode: channel.sessionMode,
    sessionTimeoutMinutes: channel.sessionTimeoutMinutes || DEFAULT_SESSION_TIMEOUT_MINUTES,
    welcomeMessage: channel.welcomeMessage ?? '',
    remark: channel.remark ?? '',
    enabled: channel.enabled === 1
  }
}

/** 切换平台：上一家的凭据全部清空（不同平台键名不同，留着没有意义还会被后端拒） */
export function resetSecretFields(form: ChannelFormState): void {
  form.secrets = {}
}

/**
 * 收集凭据：去首尾空白、丢掉留空的选填项；必填项留空原样保留，交给表单校验提示
 */
export function collectSecrets(form: ChannelFormState): Record<string, string> {
  const result: Record<string, string> = {}
  for (const field of SECRET_FIELDS[form.channelType]) {
    const value = (form.secrets[field.key] ?? '').trim()
    if (value || field.required) {
      result[field.key] = value
    }
  }
  return result
}

/** 留空的必填凭据键名 */
export function missingSecretKeys(form: ChannelFormState): string[] {
  return SECRET_FIELDS[form.channelType]
    .filter(field => field.required && !(form.secrets[field.key] ?? '').trim())
    .map(field => field.key)
}

/** 编辑态：是否有任何凭据被填写（填了就整体替换） */
export function secretsTouched(form: ChannelFormState): boolean {
  return SECRET_FIELDS[form.channelType].some(field => (form.secrets[field.key] ?? '').trim())
}

export function buildCreatePayload(form: ChannelFormState): CreateInboundChannelDTO | null {
  if (!form.agentId) {
    return null
  }
  return {
    name: form.name.trim(),
    channelType: form.channelType,
    agentId: form.agentId,
    secrets: collectSecrets(form),
    allowUnbound: form.allowUnbound,
    sessionMode: form.sessionMode,
    sessionTimeoutMinutes: form.sessionTimeoutMinutes,
    welcomeMessage: form.welcomeMessage.trim() || undefined,
    remark: form.remark.trim() || undefined,
    enabled: form.enabled
  }
}

/**
 * 编辑态只带改过的凭据：一个都没填就不带 secrets 字段，后端保持原值
 */
export function buildUpdatePayload(form: ChannelFormState): UpdateInboundChannelDTO | null {
  if (!form.agentId) {
    return null
  }
  return {
    name: form.name.trim(),
    agentId: form.agentId,
    secrets: secretsTouched(form) ? collectSecrets(form) : undefined,
    allowUnbound: form.allowUnbound,
    sessionMode: form.sessionMode,
    sessionTimeoutMinutes: form.sessionTimeoutMinutes,
    welcomeMessage: form.welcomeMessage.trim(),
    remark: form.remark.trim(),
    enabled: form.enabled
  }
}

/** 回调完整地址：后端给的是相对应用根的路径，拼上当前站点 origin */
export function callbackUrl(path: string | undefined, origin: string): string {
  return path ? `${origin}${path}` : ''
}

/** 平台侧配置步骤在语言包里按平台存成一段文本，这里按换行拆成列表 */
export function setupSteps(text: string): string[] {
  return text.split('\n').map(step => step.trim()).filter(Boolean)
}
