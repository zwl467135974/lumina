import { describe, it, expect } from 'vitest'
import { readFileSync } from 'node:fs'
import { resolve } from 'node:path'
import {
  buildCreatePayload, emptyTriggerForm, resetTypeSpecificFields, signingExample, webhookUrl,
  type TriggerFormState
} from '../trigger-form'

function form(overrides: Partial<TriggerFormState> = {}): TriggerFormState {
  return { ...emptyTriggerForm(), name: 'deploy-hook', agentId: 100, inputText: '处理这次部署事件', ...overrides }
}

describe('触发器表单 → 创建 DTO', () => {
  it('默认是 CRON', () => {
    const empty = emptyTriggerForm()
    expect(empty.triggerType).toBe('CRON')
    expect(empty.agentId).toBeUndefined()
    expect(empty.cronExpr).toBe('')
  })

  it('CRON 只带 cron 与错过策略', () => {
    const payload = buildCreatePayload(form({ cronExpr: ' 0 0 9 * * * ', payloadTemplate: '{{payload}}', webhookSecret: 'x' }))

    expect(payload).toEqual({
      name: 'deploy-hook', triggerType: 'CRON', agentId: 100, inputText: '处理这次部署事件',
      cronExpr: '0 0 9 * * *', misfirePolicy: 'FIRE_ONCE'
    })
  })

  it('WEBHOOK 不带 cron 与错过策略，留空的可选项不传', () => {
    const payload = buildCreatePayload(form({ triggerType: 'WEBHOOK', cronExpr: '0 0 9 * * *' }))

    expect(payload).toEqual({
      name: 'deploy-hook', triggerType: 'WEBHOOK', agentId: 100, inputText: '处理这次部署事件',
      payloadTemplate: undefined, webhookSecret: undefined
    })
    expect('cronExpr' in payload!).toBe(false)
    expect('misfirePolicy' in payload!).toBe(false)
  })

  it('WEBHOOK 带上填写的模板与自定义密钥', () => {
    const payload = buildCreatePayload(form({
      triggerType: 'WEBHOOK', payloadTemplate: ' 事件 {{payload.event}} ', webhookSecret: ' my-custom-secret-0123 '
    }))

    expect(payload).toMatchObject({ payloadTemplate: '事件 {{payload.event}}', webhookSecret: 'my-custom-secret-0123' })
  })

  it('没选 Agent 时不产出请求', () => {
    expect(buildCreatePayload(form({ agentId: undefined }))).toBeNull()
  })

  it('切换类型时清掉两种类型各自的输入', () => {
    const state = form({ triggerType: 'WEBHOOK', cronExpr: '0 0 9 * * *', payloadTemplate: '{{payload}}', webhookSecret: 'secret' })

    resetTypeSpecificFields(state)

    expect(state).toMatchObject({ cronExpr: '', payloadTemplate: '', webhookSecret: '' })
    expect(state).toMatchObject({ triggerType: 'WEBHOOK', name: 'deploy-hook', inputText: '处理这次部署事件' })
  })
})

describe('Webhook 地址与签名示例', () => {
  it('回调地址 = 站点 origin + 后端给的路径', () => {
    expect(webhookUrl('/api/v1/public/webhooks/triggers/tok_abc', 'https://lumina.example.com'))
      .toBe('https://lumina.example.com/api/v1/public/webhooks/triggers/tok_abc')
    expect(webhookUrl(undefined, 'https://lumina.example.com')).toBe('')
  })

  it('签名示例与后端的签名内容一致，且不含真实密钥', () => {
    const example = signingExample('https://lumina.example.com/api/v1/public/webhooks/triggers/tok_abc')

    // timestamp.nonce.报文原文：三段用 printf 的 %s 原样拼接（报文里即使有 % 也不会被当格式符）
    expect(example).toContain(`printf '%s.%s.%s' "$TS" "$NONCE" "$BODY"`)
    expect(example).toContain('openssl dgst -sha256 -hmac "$SECRET"')
    expect(example).toContain(`curl -X POST 'https://lumina.example.com/api/v1/public/webhooks/triggers/tok_abc'`)
    expect(example).toContain('-H "X-Lumina-Timestamp: $TS" -H "X-Lumina-Nonce: $NONCE"')
    expect(example).toContain('-H "X-Lumina-Signature: sha256=$SIG" -d "$BODY"')
    expect(example).toContain('TS=$(date +%s); NONCE=$(openssl rand -hex 16)')
    // 密钥只是占位符：复制示例不会带出密钥
    expect(example).not.toMatch(/sk-|secret-/)
    expect(example.match(/\n/g)).toHaveLength(7)
  })

  it('界面示例与冒烟脚本里原样执行的那段逐行一致', () => {
    // scripts/trigger/webhook_trigger_smoke.sh 会把这段示例原样跑一遍（真实进程 + 真实模型）；
    // 两边只要有一处改了，这条就红：界面给出的命令必须是被验证过能跑通的
    const script = readFileSync(resolve(__dirname, '../../../../../scripts/trigger/webhook_trigger_smoke.sh'), 'utf8')
      .replace(/\r\n/g, '\n')
    const block = script.match(/read -r -d '' SNIPPET <<'EOF'\n([\s\S]*?)\nEOF\n# SNIPPET-END/)?.[1]

    expect(block).toBe(signingExample('$URL'))
  })
})
