/**
 * 事件轨迹面板的纯函数：事件摘要、载荷格式化、标签颜色
 *
 * 这些函数决定"对象"列与载荷区显示什么：载荷结构写错一列就是空白，
 * 所以每一类事件都固定住输出；翻译以参数传入，这里断言传出去的键与参数。
 */
import { describe, it, expect } from 'vitest'
import {
  defaultRunId,
  describeEvent,
  eventTagColor,
  formatPayload,
  hasUnknownOutcome,
  isLongText,
  messageText,
  payloadObject,
  resultStateColor,
  roleColor,
  runStatusColor
} from '../session-journal'
import type { SessionContextMessageVO, SessionEventVO, SessionRunVO } from '@/types/agent-trace'

/** 把翻译调用摊平成 "键:参数"，断言键名与插值参数 */
const t = (key: string, named?: Record<string, unknown>) =>
  named ? `${key}:${JSON.stringify(named)}` : key

function event(eventType: string, payload: SessionEventVO['payload'] = {}): SessionEventVO {
  return {
    seq: 1,
    runId: 'run-1',
    runNo: 1,
    eventType,
    messageId: null,
    toolCallId: null,
    modelVisible: false,
    createTime: null,
    payload
  }
}

describe('describeEvent', () => {
  it('模型输入：首次是完整输入，之后标出沿用的条数', () => {
    expect(describeEvent(event('MODEL_INPUT', { call: 1, count: 3, keep: 0 }), t))
      .toBe('journal.messagesFull:{"count":3}')
    expect(describeEvent(event('MODEL_INPUT', { call: 2, count: 5, keep: 3 }), t))
      .toBe('journal.messages:{"count":5,"keep":3}')
  })

  it('模型调用结束：结束原因、Token、耗时', () => {
    expect(describeEvent(event('MODEL_CALL_FINISHED', {
      finishReason: 'tool-calls', durationMs: 1234, usage: { input: 812, output: 40, total: 852 }
    }), t)).toBe('tool-calls · journal.tokens:{"input":812,"output":40} · 1234ms')
  })

  it('工具事件带工具名与耗时；没有工具名时退回调用 ID', () => {
    expect(describeEvent(event('TOOL_CALL_FINISHED', { toolName: 'echo', durationMs: 12 }), t))
      .toBe('echo · 12ms')
    const started = event('TOOL_CALL_STARTED')
    started.toolCallId = 'call-1'
    expect(describeEvent(started, t)).toBe('call-1')
  })

  it('Run 开始显示输入；检查点与 Run 结束显示统计', () => {
    expect(describeEvent(event('RUN_STARTED', { inputText: '查一下天气' }), t)).toBe('查一下天气')
    expect(describeEvent(event('RUN_STARTED', {}), t)).toBe('run-1')
    expect(describeEvent(event('CHECKPOINT', { afterSeq: 7 }), t)).toBe('journal.afterSeq:{"seq":7}')
    expect(describeEvent(event('RUN_FINISHED', { status: 'SUCCESS', modelCalls: 2, toolCalls: 1 }), t))
      .toBe('journal.calls:{"model":2,"tool":1}')
  })

  it('载荷存坏了（字符串）也不抛', () => {
    expect(describeEvent(event('TOOL_CALL_FINISHED', 'not-json'), t)).toBe('0ms')
  })
})

describe('payloadObject / formatPayload', () => {
  it('只有 JSON 对象算载荷', () => {
    expect(payloadObject({ a: 1 })).toEqual({ a: 1 })
    expect(payloadObject('not-json')).toBeNull()
    expect(payloadObject(null)).toBeNull()
  })

  it('对象格式化成缩进 JSON，超过上限截断并报告总长度', () => {
    const small = formatPayload({ a: 1 })
    expect(small).toEqual({ text: '{\n  "a": 1\n}', truncated: false, total: 12 })

    const big = formatPayload({ a: 'x'.repeat(100) }, 50)
    expect(big.truncated).toBe(true)
    expect(big.text).toHaveLength(50)
    expect(big.total).toBe(113)
  })

  it('空载荷与字符串载荷', () => {
    expect(formatPayload(null).text).toBe('{}')
    expect(formatPayload('not-json')).toEqual({ text: 'not-json', truncated: false, total: 8 })
  })
})

describe('标签颜色', () => {
  it('事件类型', () => {
    expect(eventTagColor('MODEL_INPUT')).toBe('primary')
    expect(eventTagColor('TOOL_CALL_FAILED')).toBe('danger')
    expect(eventTagColor('RUN_FINISHED')).toBe('success')
    expect(eventTagColor('TOOL_CALL_STARTED')).toBe('warning')
    expect(eventTagColor('SOMETHING_NEW')).toBe('info')
  })

  it('Run 状态：只有成功是绿色，执行中 / 已中断是警示色（结果未知），失败才是红色', () => {
    expect(runStatusColor('SUCCESS')).toBe('success')
    expect(runStatusColor('RUNNING')).toBe('warning')
    expect(runStatusColor('INTERRUPTED')).toBe('warning')
    expect(runStatusColor('FAILED')).toBe('danger')
  })

  it('角色与工具结果状态', () => {
    expect(roleColor('USER')).toBe('primary')
    expect(roleColor('ASSISTANT')).toBe('success')
    expect(roleColor('TOOL')).toBe('warning')
    expect(roleColor('SYSTEM')).toBe('info')
    expect(roleColor(null)).toBe('info')
    expect(resultStateColor('SUCCESS')).toBe('success')
    expect(resultStateColor('ERROR')).toBe('danger')
    expect(resultStateColor('INTERRUPTED')).toBe('warning')
    expect(resultStateColor(undefined)).toBe('info')
  })
})

describe('消息文本', () => {
  it('正文优先，工具消息取结果文本', () => {
    expect(messageText({ text: '你好', toolResult: { text: '结果' } } as SessionContextMessageVO)).toBe('你好')
    expect(messageText({ text: null, toolResult: { text: '结果' } } as SessionContextMessageVO)).toBe('结果')
    expect(messageText({ text: null, toolResult: null } as SessionContextMessageVO)).toBe('')
  })

  it('很长或行数很多的文本需要折叠', () => {
    expect(isLongText('短文本')).toBe(false)
    expect(isLongText('长'.repeat(401))).toBe(true)
    expect(isLongText('长'.repeat(400))).toBe(false)
    expect(isLongText(Array(7).fill('a').join('\n'))).toBe(true)
  })
})

describe('defaultRunId', () => {
  const run = (runId: string) => ({ runId } as SessionRunVO)

  it('默认选最近的一次执行', () => {
    expect(defaultRunId([run('run-1'), run('run-2'), run('run-3')])).toBe('run-3')
    expect(defaultRunId([])).toBeNull()
  })
})

describe('hasUnknownOutcome', () => {
  const gap = (outcome: string) => ({ toolCallId: 'c', toolName: 'echo', outcome, detail: '' })

  it('执行还在进行中的缺口不报警：全是"正在执行"就按信息提示', () => {
    expect(hasUnknownOutcome([])).toBe(false)
    expect(hasUnknownOutcome([gap('in_flight'), gap('in_flight')])).toBe(false)
  })

  it('只要有结果未知 / 未执行的就报警', () => {
    expect(hasUnknownOutcome([gap('unknown')])).toBe(true)
    expect(hasUnknownOutcome([gap('not_started')])).toBe(true)
    expect(hasUnknownOutcome([gap('in_flight'), gap('unknown')])).toBe(true)
  })
})
