/**
 * 触发器页的纯逻辑：表单 → 创建 DTO、Webhook 地址拼接、签名调用示例
 *
 * 不依赖 axios 与组件，便于单测；视图只负责交互与展示。
 */
import type { CreateAgentTriggerDTO, MisfirePolicy, TriggerType } from '@/api/modules/trigger'

/** 创建表单的状态 */
export interface TriggerFormState {
  name: string
  triggerType: TriggerType
  agentId?: number
  cronExpr: string
  payloadTemplate: string
  webhookSecret: string
  inputText: string
  misfirePolicy: MisfirePolicy
}

export function emptyTriggerForm(): TriggerFormState {
  return {
    name: '',
    triggerType: 'CRON',
    agentId: undefined,
    cronExpr: '',
    payloadTemplate: '',
    webhookSecret: '',
    inputText: '',
    misfirePolicy: 'FIRE_ONCE'
  }
}

/** 切换类型时清掉另一种类型专属的输入，避免把 cron 悄悄带给 Webhook（后端会拒） */
export function resetTypeSpecificFields(form: TriggerFormState): void {
  form.cronExpr = ''
  form.payloadTemplate = ''
  form.webhookSecret = ''
}

/**
 * 表单 → 创建 DTO：只带所选类型用得到的字段
 *
 * @return Agent 未选时返回 null（表单校验会拦，这里兜底）
 */
export function buildCreatePayload(form: TriggerFormState): CreateAgentTriggerDTO | null {
  if (!form.agentId) {
    return null
  }
  const base = {
    name: form.name.trim(),
    triggerType: form.triggerType,
    agentId: form.agentId,
    inputText: form.inputText
  }
  if (form.triggerType === 'WEBHOOK') {
    return {
      ...base,
      payloadTemplate: form.payloadTemplate.trim() || undefined,
      webhookSecret: form.webhookSecret.trim() || undefined
    }
  }
  return {
    ...base,
    cronExpr: form.cronExpr.trim(),
    misfirePolicy: form.misfirePolicy
  }
}

/** 回调完整地址：后端给的是相对应用根的路径，拼上当前站点 origin */
export function webhookUrl(path: string | undefined, origin: string): string {
  return path ? `${origin}${path}` : ''
}

/**
 * 签名调用示例（curl + openssl）
 *
 * 密钥只用占位符 `$SECRET`：示例文本不含真实密钥，复制示例不会把密钥带进剪贴板 / 截图。
 * 签名内容与后端 WebhookSignatureVerifier 一致：timestamp.nonce.报文原文。
 */
export function signingExample(url: string): string {
  return [
    `BODY='{"event":"deploy","ok":true}'`,
    `TS=$(date +%s); NONCE=$(openssl rand -hex 16)`,
    `SIG=$(printf '%s.%s.%s' "$TS" "$NONCE" "$BODY" \\`,
    `  | openssl dgst -sha256 -hmac "$SECRET" | awk '{print $NF}')`,
    `curl -X POST '${url}' \\`,
    `  -H 'Content-Type: application/json' \\`,
    `  -H "X-Lumina-Timestamp: $TS" -H "X-Lumina-Nonce: $NONCE" \\`,
    `  -H "X-Lumina-Signature: sha256=$SIG" -d "$BODY"`
  ].join('\n')
}
