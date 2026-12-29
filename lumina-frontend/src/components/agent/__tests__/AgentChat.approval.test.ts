/**
 * AgentChat 里的工具确认与会话模式（B1 批次 3）
 *
 * 流函数被替换成"抓住回调、由测试逐片喂事件"的桩：验证确认卡的建立 / 更新 / 清理，
 * 审批事件的 JSON 绝不落进正文，以及会话模式随请求带上、"自动"只对有审批权限的人开放。
 */
import { describe, it, expect, vi, beforeEach } from 'vitest'
import { mount, flushPromises, type VueWrapper } from '@vue/test-utils'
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
  streamExecuteMultimodalAgent: vi.fn((_id: number, _task: string, _files: string[], callbacks: unknown) => {
    stream.callbacks = callbacks
    return { abort: vi.fn() }
  }),
}))

vi.mock('@/api/modules/speech', () => ({ transcribeAudio: vi.fn(), synthesizeSpeech: vi.fn() }))
vi.mock('@/utils/audio', () => ({ audioBlobToWav16k: vi.fn() }))
vi.mock('@/api/modules/conversation', () => ({
  listConversations: vi.fn(),
  createConversation: vi.fn(),
  listMessages: vi.fn(),
}))

import { ElMessage, ElMessageBox } from 'element-plus'
import { streamExecuteAgent, streamExecuteMultimodalAgent } from '@/api/modules/agent'
import type { StreamCallbacks, StreamChunk } from '@/api/modules/agent'
import {
  FINAL, TOOL_APPROVAL_REQUIRED, TOOL_APPROVAL_RESULT,
  type ToolApprovalRequiredEvent,
  type ToolApprovalResultEvent,
} from '@/api/modules/stream-events'
import { createConversation, listConversations, listMessages } from '@/api/modules/conversation'
import { usePermissionStore } from '@/stores'
import ToolApprovalCard from '../ToolApprovalCard.vue'
import AgentChat from '../AgentChat.vue'
import type { R, PageResult } from '@/types/api'
import type { ConversationVO, MessageVO } from '@/api/modules/conversation'

const stubs = {
  LumUploader: {
    emits: ['change'],
    methods: { clear: vi.fn() },
    template: '<div class="stub-uploader" />',
  },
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
  'el-radio-group': {
    props: { modelValue: String, disabled: Boolean },
    emits: ['update:modelValue'],
    template: '<div class="stub-radio-group" :data-mode="modelValue" :data-disabled="disabled ? \'1\' : \'0\'"><slot /></div>',
  },
  'el-radio-button': {
    props: { value: String },
    template: '<label class="stub-radio" :data-value="value"><slot /></label>',
  },
}

function ok<T>(data: T): R<T> {
  return { code: 200, msg: 'ok', data, timestamp: Date.now() }
}

function pageRes<T>(list: T[]): R<PageResult<T>> {
  return ok({ list, total: list.length, pageNum: 1, pageSize: 20, pages: 1 })
}

function requiredChunk(overrides: Partial<ToolApprovalRequiredEvent> = {}): StreamChunk {
  const payload: ToolApprovalRequiredEvent = {
    approvalId: 'ap-1',
    toolName: 'util.httpRequest',
    paramsPreview: '{"url":"https://example.com"}',
    reason: '该操作会对外发起请求',
    timeoutSeconds: 120,
    expiresAt: Date.now() + 120_000,
    requestedBy: 7,
    canDecide: true,
    ...overrides,
  }
  return { type: TOOL_APPROVAL_REQUIRED, content: JSON.stringify(payload), last: false }
}

function resultChunk(outcome: ToolApprovalResultEvent['outcome'], approvalId = 'ap-1'): StreamChunk {
  const payload: ToolApprovalResultEvent = { approvalId, toolName: 'util.httpRequest', outcome, decidedBy: 9, waitedMs: 4200 }
  return { type: TOOL_APPROVAL_RESULT, content: JSON.stringify(payload), last: false }
}

function textChunk(content: string): StreamChunk {
  return { type: FINAL, content, last: false }
}

const conversations: ConversationVO[] = [
  { conversationUuid: 'c-1', title: 'Current', messageCount: 2 } as ConversationVO,
  { conversationUuid: 'c-2', title: 'Other', messageCount: 4 } as ConversationVO,
]

type ChatWrapper = Awaited<ReturnType<typeof mountChat>>

async function mountChat(options: { permissions?: string[]; conversationList?: ConversationVO[] } = {}) {
  setActivePinia(createPinia())
  usePermissionStore().setPermissions(options.permissions ?? [])
  stream.callbacks = null

  vi.mocked(listConversations).mockResolvedValue(pageRes(options.conversationList ?? conversations))
  vi.mocked(createConversation).mockResolvedValue(ok({ conversationUuid: 'c-new' } as ConversationVO))
  vi.mocked(listMessages).mockResolvedValue(pageRes([] as MessageVO[]))

  const wrapper = mount(AgentChat, { props: { agentId: 1 }, global: { stubs } })
  await flushPromises()
  return wrapper
}

/** 选一个已有会话：这样能确定会话 id，也才能验证"切换会话清空卡片" */
async function openConversation(wrapper: ChatWrapper, index = 0) {
  await wrapper.findAll('.conv-item')[index].trigger('click')
  await flushPromises()
}

async function typeAndSend(wrapper: ChatWrapper, text = 'hello') {
  await wrapper.find('textarea').setValue(text)
  const sendButton = wrapper.findAll('button').find(b => b.text() === 'chat.send')
  expect(sendButton, '未找到发送按钮').toBeDefined()
  await sendButton!.trigger('click')
  await flushPromises()
}

async function sendInConversation(wrapper: ChatWrapper, text = 'hello') {
  await openConversation(wrapper)
  await typeAndSend(wrapper, text)
}

function callbacks(): StreamCallbacks {
  if (!stream.callbacks) throw new Error('流函数未被调用')
  return stream.callbacks as StreamCallbacks
}

/** 按选择器取桩组件实例；不存在时给出明确报错而不是返回空包装 */
function stubOf(wrapper: ChatWrapper, selector: string): VueWrapper {
  const found = wrapper.findComponent(selector)
  if (!found.exists()) {
    throw new Error(`未找到 ${selector}`)
  }
  return found as VueWrapper
}

function cards(wrapper: ChatWrapper) {
  return wrapper.findAllComponents(ToolApprovalCard)
}

function answerText(wrapper: ChatWrapper) {
  return wrapper.find('.current-response .msg-content').text()
}

function radioGroup(wrapper: ChatWrapper) {
  return stubOf(wrapper, '.stub-radio-group')
}

describe('AgentChat 工具确认卡', () => {
  beforeEach(() => {
    vi.clearAllMocks()
    stream.callbacks = null
  })

  it('收到 REQUIRED 事件时建立确认卡，审批载荷不落进正文', async () => {
    const wrapper = await mountChat()
    await sendInConversation(wrapper)

    callbacks().onChunk(textChunk('我先查询'))
    callbacks().onChunk(requiredChunk())
    callbacks().onChunk(textChunk('再提交'))
    await flushPromises()

    expect(cards(wrapper)).toHaveLength(1)
    expect(cards(wrapper)[0].props('approval').approvalId).toBe('ap-1')
    expect(cards(wrapper)[0].props('result')).toBeUndefined()
    expect(answerText(wrapper)).toBe('我先查询再提交▋')
  })

  it('同一审批重复推送只建一张卡', async () => {
    const wrapper = await mountChat()
    await sendInConversation(wrapper)

    callbacks().onChunk(requiredChunk())
    callbacks().onChunk(requiredChunk())
    callbacks().onChunk(requiredChunk({ approvalId: 'ap-2' }))
    await flushPromises()

    expect(cards(wrapper).map(c => c.props('approval').approvalId)).toEqual(['ap-1', 'ap-2'])
  })

  it('RESULT 事件把对应卡片更新为结论，未知审批 id 的结果被忽略', async () => {
    const wrapper = await mountChat()
    await sendInConversation(wrapper)
    callbacks().onChunk(requiredChunk())
    await flushPromises()

    callbacks().onChunk(resultChunk('REJECTED', 'ap-unknown'))
    callbacks().onChunk(resultChunk('APPROVED'))
    await flushPromises()

    expect(cards(wrapper)).toHaveLength(1)
    expect(cards(wrapper)[0].props('result')?.outcome).toBe('APPROVED')
    expect(cards(wrapper)[0].classes()).toContain('is-approved')
    expect(answerText(wrapper)).not.toContain('approvalId')
  })

  it('载荷不是合法 JSON 时不建卡，也不把原始文本拼进回答', async () => {
    const wrapper = await mountChat()
    await sendInConversation(wrapper)
    callbacks().onChunk(textChunk('前'))

    callbacks().onChunk({ type: TOOL_APPROVAL_REQUIRED, content: 'not json', last: false })
    callbacks().onChunk({ type: TOOL_APPROVAL_RESULT, content: '{"toolName":"x"}', last: false })
    await flushPromises()

    expect(cards(wrapper)).toHaveLength(0)
    expect(answerText(wrapper)).toBe('前▋')
  })

  it('流结束后卡片保留在对话里，切换会话才清空', async () => {
    const wrapper = await mountChat()
    await sendInConversation(wrapper)
    callbacks().onChunk(requiredChunk())
    callbacks().onChunk(textChunk('完成'))
    await flushPromises()

    callbacks().onClose?.()
    await flushPromises()

    // 流关闭后正文被历史消息替代，但本次对话里的确认卡还在
    expect(wrapper.find('.current-response').exists()).toBe(false)
    expect(cards(wrapper)).toHaveLength(1)

    await wrapper.findAll('.conv-item')[1].trigger('click')
    await flushPromises()

    expect(cards(wrapper)).toHaveLength(0)
  })

  it('流执行中不能切换会话', async () => {
    const wrapper = await mountChat()
    await sendInConversation(wrapper)

    await wrapper.findAll('.conv-item')[1].trigger('click')
    await flushPromises()

    expect(wrapper.find('.conv-item.active .conv-title').text()).toBe('Current')
  })

  it('带附件时走多模态流，会话模式与确认卡同样生效', async () => {
    const wrapper = await mountChat()
    await openConversation(wrapper)
    stubOf(wrapper, '.stub-uploader').vm.$emit('change', [{ fileUuid: 'f-1', name: 'a.pdf', isImage: false }])
    await typeAndSend(wrapper)

    expect(streamExecuteAgent).not.toHaveBeenCalled()
    expect(streamExecuteMultimodalAgent).toHaveBeenCalledWith(
      1, 'hello', ['f-1'], expect.objectContaining({ onChunk: expect.any(Function) }), 'c-1',
      expect.objectContaining({ sessionMode: 'BUILD', requestId: expect.any(String) }),
    )

    callbacks().onChunk(requiredChunk())
    await flushPromises()

    expect(cards(wrapper)).toHaveLength(1)
  })
})

describe('AgentChat 会话模式', () => {
  beforeEach(() => {
    vi.clearAllMocks()
    stream.callbacks = null
  })

  it('默认是"执行"，并随每次流式请求带上', async () => {
    const wrapper = await mountChat()
    await sendInConversation(wrapper)

    expect(radioGroup(wrapper).attributes('data-mode')).toBe('BUILD')
    expect(streamExecuteAgent).toHaveBeenCalledWith(
      1,
      'hello',
      expect.objectContaining({ onChunk: expect.any(Function) }),
      'c-1',
      expect.objectContaining({ sessionMode: 'BUILD', requestId: expect.any(String) }),
    )
  })

  it('没有审批权限时不显示"自动"；选"规划"后请求带上 PLAN', async () => {
    const wrapper = await mountChat({ permissions: ['agent:execute'] })
    await sendInConversation(wrapper)

    expect(wrapper.findAll('.stub-radio').map(r => r.attributes('data-value'))).toEqual(['PLAN', 'BUILD'])

    radioGroup(wrapper).vm.$emit('update:modelValue', 'PLAN')
    await flushPromises()
    expect(radioGroup(wrapper).attributes('data-mode')).toBe('PLAN')

    callbacks().onClose?.()
    await flushPromises()
    await wrapper.find('textarea').setValue('again')
    await wrapper.findAll('button').find(b => b.text() === 'chat.send')!.trigger('click')
    await flushPromises()

    expect(streamExecuteAgent).toHaveBeenLastCalledWith(
      1, 'again', expect.anything(), 'c-1', expect.objectContaining({ sessionMode: 'PLAN', requestId: expect.any(String) }),
    )
  })

  it('有审批权限才显示"自动"，且切换前必须确认', async () => {
    const wrapper = await mountChat({ permissions: ['agent:tool-approval'] })
    expect(wrapper.findAll('.stub-radio').map(r => r.attributes('data-value'))).toEqual(['PLAN', 'BUILD', 'YOLO'])

    vi.mocked(ElMessageBox.confirm).mockResolvedValueOnce(undefined as never)
    radioGroup(wrapper).vm.$emit('update:modelValue', 'YOLO')
    await flushPromises()

    expect(ElMessageBox.confirm).toHaveBeenCalledTimes(1)
    expect(radioGroup(wrapper).attributes('data-mode')).toBe('YOLO')
  })

  it('确认框里取消：仍停留在"执行"', async () => {
    const wrapper = await mountChat({ permissions: ['agent:tool-approval'] })

    vi.mocked(ElMessageBox.confirm).mockRejectedValueOnce(new Error('cancel'))
    radioGroup(wrapper).vm.$emit('update:modelValue', 'YOLO')
    await flushPromises()

    expect(radioGroup(wrapper).attributes('data-mode')).toBe('BUILD')
  })

  it('没有审批权限时即使事件里带了 YOLO 也不会生效', async () => {
    const wrapper = await mountChat()

    radioGroup(wrapper).vm.$emit('update:modelValue', 'YOLO')
    await flushPromises()

    expect(ElMessageBox.confirm).not.toHaveBeenCalled()
    expect(ElMessage.warning).toHaveBeenCalledWith('chat.sessionMode.yoloNoPermission')
    expect(radioGroup(wrapper).attributes('data-mode')).toBe('BUILD')
  })

  it('执行过程中会话模式锁定', async () => {
    const wrapper = await mountChat()
    await sendInConversation(wrapper)

    expect(radioGroup(wrapper).attributes('data-disabled')).toBe('1')

    callbacks().onClose?.()
    await flushPromises()

    expect(radioGroup(wrapper).attributes('data-disabled')).toBe('0')
  })
})

describe('AgentChat 失败后的显式重试', () => {
  beforeEach(() => {
    vi.clearAllMocks()
    stream.callbacks = null
  })

  const userMessageCount = (wrapper: ChatWrapper) =>
    wrapper.findAll('.msg-role').filter(r => r.text() === 'chat.me').length

  it('失败时展示错误与重试入口；重试是一次新的发送（新的幂等键），不重复插入用户消息', async () => {
    const wrapper = await mountChat()
    await sendInConversation(wrapper, 'hello')

    const firstOptions = vi.mocked(streamExecuteAgent).mock.calls[0][4] as { sessionMode?: string; requestId?: string }
    expect(firstOptions.requestId, '首次发送必须带幂等键').toBeTruthy()
    expect(wrapper.find('[data-testid="chat-retry"]').exists()).toBe(false)

    callbacks().onError!(new Error('服务暂不可用，请稍后重试'))
    await flushPromises()

    expect(wrapper.find('.stub-alert').text()).toContain('服务暂不可用')
    const retry = wrapper.find('[data-testid="chat-retry"]')
    expect(retry.exists()).toBe(true)
    const usersBefore = userMessageCount(wrapper)

    await retry.trigger('click')
    await flushPromises()

    expect(streamExecuteAgent).toHaveBeenCalledTimes(2)
    const secondOptions = vi.mocked(streamExecuteAgent).mock.calls[1][4] as { requestId?: string }
    expect(secondOptions.requestId).toBeTruthy()
    expect(secondOptions.requestId).not.toBe(firstOptions.requestId)
    expect(vi.mocked(streamExecuteAgent).mock.calls[1][1]).toBe('hello')
    expect(userMessageCount(wrapper)).toBe(usersBefore)
    // 重试进行中不能再点
    expect(wrapper.find('[data-testid="chat-retry"]').exists()).toBe(false)
  })

  it('正常结束后不出现重试入口', async () => {
    const wrapper = await mountChat()
    await sendInConversation(wrapper, 'hello')

    callbacks().onChunk(textChunk('完成'))
    callbacks().onClose?.()
    await flushPromises()

    expect(wrapper.find('[data-testid="chat-retry"]').exists()).toBe(false)
  })

  it('重复提交被服务端拒绝时把服务端的提示原样展示给用户', async () => {
    const wrapper = await mountChat()
    await sendInConversation(wrapper, 'hello')

    callbacks().onError!(new Error('请求正在处理中，请勿重复提交'))
    await flushPromises()

    expect(wrapper.find('.stub-alert').text()).toContain('请求正在处理中，请勿重复提交')
    expect(wrapper.find('[data-testid="chat-retry"]').exists()).toBe(true)
  })
})
