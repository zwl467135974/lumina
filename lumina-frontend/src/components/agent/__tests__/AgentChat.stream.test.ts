/**
 * AgentChat 的正文流式与过程归属（A1 加固）
 *
 * 服务端的旧协议分片：正文以 TEXT_CHUNK 逐段下发、FINAL 下发完整终态（与增量重复）；
 * 工具调用之前的正文是过程叙述。这里验证答案区只出现最终回答且只出现一次、
 * 过程叙述归入思考区、工具名进入工具调用区、工具事件载荷不落正文。
 */
import { describe, it, expect, vi, beforeEach } from 'vitest'
import { mount, flushPromises } from '@vue/test-utils'
import { setActivePinia, createPinia } from 'pinia'

const stream = vi.hoisted(() => ({ callbacks: null as unknown }))

vi.mock('vue-i18n', async (importOriginal) => ({
  ...(await importOriginal<typeof import('vue-i18n')>()),
  useI18n: () => ({ t: (key: string) => key }) }))

vi.mock('element-plus', () => ({
  ElMessage: { success: vi.fn(), warning: vi.fn(), error: vi.fn(), info: vi.fn() },
  ElMessageBox: { confirm: vi.fn() },
}))

vi.mock('@/api/modules/agent', () => ({
  YOLO_PERMISSION: 'agent:tool-approval',
  streamExecuteAgent: vi.fn((_id: number, _task: string, callbacks: unknown) => {
    stream.callbacks = callbacks
    return { abort: vi.fn() }
  }),
  streamExecuteMultimodalAgent: vi.fn(),
}))

vi.mock('@/api/modules/speech', () => ({ transcribeAudio: vi.fn(), synthesizeSpeech: vi.fn() }))
vi.mock('@/utils/audio', () => ({ audioBlobToWav16k: vi.fn() }))
vi.mock('@/api/modules/conversation', () => ({
  listConversations: vi.fn(),
  createConversation: vi.fn(),
  listMessages: vi.fn(),
}))

import type { StreamCallbacks, StreamChunk } from '@/api/modules/agent'
import { createConversation, listConversations, listMessages } from '@/api/modules/conversation'
import { usePermissionStore } from '@/stores'
import AgentChat from '../AgentChat.vue'
import type { R, PageResult } from '@/types/api'
import type { ConversationVO, MessageVO } from '@/api/modules/conversation'

const stubs = {
  LumUploader: { emits: ['change'], methods: { clear: vi.fn() }, template: '<div class="stub-uploader" />' },
  'el-input': {
    props: ['modelValue'],
    emits: ['update:modelValue'],
    template: '<textarea :value="modelValue" @input="$emit(\'update:modelValue\', $event.target.value)" />',
  },
  'el-button': {
    props: { disabled: Boolean, loading: Boolean, type: String },
    emits: ['click'],
    template: '<button type="button" :disabled="disabled" @click="$emit(\'click\')"><slot /></button>',
  },
  'el-tag': { template: '<span class="stub-tag"><slot /></span>' },
  'el-icon': { template: '<i><slot /></i>' },
  'el-link': { emits: ['click'], template: '<a class="stub-link" href="javascript:void(0)" @click="$emit(\'click\')"><slot /></a>' },
  'el-switch': true,
  'el-empty': true,
  'el-alert': { props: ['title'], template: '<div class="stub-alert">{{ title }}</div>' },
  'el-collapse': { template: '<div><slot /></div>' },
  'el-collapse-item': { template: '<div><slot /><slot name="title" /></div>' },
  'el-tooltip': { template: '<div><slot /></div>' },
  'el-radio-group': { template: '<div><slot /></div>' },
  'el-radio-button': { template: '<label><slot /></label>' },
}

function ok<T>(data: T): R<T> {
  return { code: 200, msg: 'ok', data, timestamp: Date.now() }
}

function pageRes<T>(list: T[]): R<PageResult<T>> {
  return ok({ list, total: list.length, pageNum: 1, pageSize: 20, pages: 1 })
}

const conversations: ConversationVO[] = [
  { conversationUuid: 'c-1', title: 'Current', messageCount: 0 } as ConversationVO,
]

type ChatWrapper = Awaited<ReturnType<typeof mount>>

async function mountAndSend() {
  setActivePinia(createPinia())
  usePermissionStore().setPermissions([])
  stream.callbacks = null
  vi.mocked(listConversations).mockResolvedValue(pageRes(conversations))
  vi.mocked(createConversation).mockResolvedValue(ok({ conversationUuid: 'c-new' } as ConversationVO))
  vi.mocked(listMessages).mockResolvedValue(pageRes([] as MessageVO[]))

  const wrapper = mount(AgentChat, { props: { agentId: 1 }, global: { stubs } })
  await flushPromises()
  await wrapper.findAll('.conv-item')[0].trigger('click')
  await flushPromises()
  await wrapper.find('textarea').setValue('现在几点')
  const sendButton = wrapper.findAll('button').find(b => b.text() === 'chat.send')
  expect(sendButton, '未找到发送按钮').toBeDefined()
  await sendButton!.trigger('click')
  await flushPromises()
  return wrapper
}

function callbacks(): StreamCallbacks {
  if (!stream.callbacks) throw new Error('流函数未被调用')
  return stream.callbacks as StreamCallbacks
}

const text = (content: string): StreamChunk => ({ type: 'TEXT_CHUNK', content, last: false })
const finalChunk = (content: string): StreamChunk => ({ type: 'FINAL', content, last: true })
const toolCall = (name: string): StreamChunk => ({
  type: 'TOOL_CALL_START',
  content: JSON.stringify({ toolCallId: 'call-1', toolCallName: name }),
  last: false,
})
const toolResult = (content: string): StreamChunk => ({
  type: 'TOOL_RESULT',
  content: JSON.stringify({ toolCallId: 'call-1', content }),
  last: false,
})

/** 答案区正文（去掉流式光标） */
function answerText(wrapper: ChatWrapper) {
  return wrapper.find('.current-response .msg-content').text().replace(/▋$/, '')
}

function reasoningText(wrapper: ChatWrapper) {
  return wrapper.find('.reasoning-text').exists() ? wrapper.find('.reasoning-text').text() : ''
}

function actingText(wrapper: ChatWrapper) {
  return wrapper.find('.acting-text').exists() ? wrapper.find('.acting-text').text() : ''
}

describe('AgentChat 正文流式与过程归属', () => {
  beforeEach(() => {
    vi.clearAllMocks()
    stream.callbacks = null
  })

  it('正文增量逐段进入答案区，终态不重复', async () => {
    const wrapper = await mountAndSend()

    callbacks().onChunk(text('现在'))
    await flushPromises()
    expect(answerText(wrapper)).toBe('现在')
    callbacks().onChunk(text(' 09:38。'))
    callbacks().onChunk(finalChunk('现在 09:38。'))
    await flushPromises()

    expect(answerText(wrapper)).toBe('现在 09:38。')
    expect(reasoningText(wrapper)).toBe('')
  })

  it('工具调用之前的正文是过程叙述：移入思考区，答案区只留最终回答', async () => {
    const wrapper = await mountAndSend()

    callbacks().onChunk(text('让我查一下时间。'))
    callbacks().onChunk(toolCall('util.getCurrentTime'))
    callbacks().onChunk(toolResult('{"time":"09:38"}'))
    callbacks().onChunk(text('现在'))
    callbacks().onChunk(text(' 09:38。'))
    callbacks().onChunk(finalChunk('现在 09:38。'))
    await flushPromises()

    expect(answerText(wrapper)).toBe('现在 09:38。')
    expect(reasoningText(wrapper)).toBe('让我查一下时间。')
    expect(actingText(wrapper)).toContain('util.getCurrentTime')
    // 工具结果载荷绝不落进正文
    expect(answerText(wrapper)).not.toContain('time')
  })

  it('没有正文增量时终态完整显示（非流式模型 / 同步执行路径）', async () => {
    const wrapper = await mountAndSend()

    callbacks().onChunk({ type: 'REASONING_CHUNK', content: '想一想', last: false })
    callbacks().onChunk(finalChunk('完整回答'))
    await flushPromises()

    expect(answerText(wrapper)).toBe('完整回答')
    expect(reasoningText(wrapper)).toBe('想一想')
  })

  it('多段终态（Plan-Execute 子任务结果）逐段保留，不因去重丢段', async () => {
    const wrapper = await mountAndSend()

    callbacks().onChunk({ type: 'ACTING_CHUNK', content: '▶ 子任务 1/2', last: false })
    callbacks().onChunk(text('结果一'))
    callbacks().onChunk({ type: 'FINAL', content: '结果一', last: false })
    callbacks().onChunk(text('结果二'))
    callbacks().onChunk(finalChunk('结果二'))
    await flushPromises()

    expect(answerText(wrapper)).toBe('结果一结果二')
    expect(actingText(wrapper)).toContain('▶ 子任务 1/2')
  })

  it('终态与增量不一致（服务端后处理改写）时以终态为准', async () => {
    const wrapper = await mountAndSend()

    callbacks().onChunk(text('流式内容'))
    callbacks().onChunk(finalChunk('后处理内容'))
    await flushPromises()

    expect(answerText(wrapper)).toBe('后处理内容')
  })

  it('工具参数与结果增量不落正文', async () => {
    const wrapper = await mountAndSend()

    callbacks().onChunk(toolCall('search'))
    callbacks().onChunk({ type: 'TOOL_CALL_ARGS', content: '{"toolCallId":"call-1","delta":"{\\"q\\":"}', last: false })
    callbacks().onChunk({ type: 'TOOL_CALL_END', content: '{"toolCallId":"call-1"}', last: false })
    callbacks().onChunk({ type: 'TOOL_RESULT_CHUNK', content: '{"toolCallId":"call-1","delta":"片段"}', last: false })
    callbacks().onChunk(finalChunk('答案'))
    await flushPromises()

    expect(answerText(wrapper)).toBe('答案')
    expect(actingText(wrapper)).toContain('search')
  })

  it('流式中断时已输出的正文保留在答案区', async () => {
    const wrapper = await mountAndSend()

    callbacks().onChunk(text('已输出的一半'))
    callbacks().onError?.(new Error('连接中断'))
    await flushPromises()

    expect(answerText(wrapper)).toBe('已输出的一半')
    expect(wrapper.find('.stub-alert').text()).toBe('连接中断')
  })
})
