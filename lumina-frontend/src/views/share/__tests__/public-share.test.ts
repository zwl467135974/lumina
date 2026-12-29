import { describe, it, expect, vi, beforeEach } from 'vitest'
import { mount, flushPromises } from '@vue/test-utils'

const stream = vi.hoisted(() => ({ callbacks: null as unknown, abort: vi.fn() }))

vi.mock('vue-i18n', async (importOriginal) => ({
  ...(await importOriginal<typeof import('vue-i18n')>()),
  useI18n: () => ({ t: (key: string) => key }) }))

vi.mock('vue-router', () => ({
  useRoute: () => ({ params: { token: 'tok-1' } })
}))

vi.mock('@/api/modules/public-share', () => ({
  getPublicShareInfo: vi.fn(),
  streamPublicShareChat: vi.fn((_token: string, _payload: unknown, cb: unknown) => {
    stream.callbacks = cb
    return { abort: stream.abort }
  }),
  PublicShareHttpError: class PublicShareHttpError extends Error {
    status: number
    constructor(status: number, message: string) {
      super(message)
      this.status = status
    }
  }
}))

import { getPublicShareInfo } from '@/api/modules/public-share'
import PublicShare from '../public-share.vue'

type StreamCb = {
  onConversationId?: (id: string) => void
  onChunk: (chunk: { type: string; content: string }) => void
  onError?: (err: Error) => void
  onClose?: () => void
}

const stubs = {
  'el-button': {
    props: { disabled: Boolean, loading: Boolean, type: String },
    emits: ['click'],
    template: '<button type="button" :disabled="disabled" @click="$emit(\'click\')"><slot /></button>'
  },
  'el-input': {
    props: ['modelValue'],
    emits: ['update:modelValue'],
    template: '<textarea :value="modelValue" @input="$emit(\'update:modelValue\', $event.target.value)" />'
  },
  'el-icon': { template: '<i><slot /></i>' }
}

function callbacks(): StreamCb {
  return stream.callbacks as StreamCb
}

async function mountShare() {
  const wrapper = mount(PublicShare, { global: { stubs } })
  await flushPromises()
  return wrapper
}

describe('公开分享对话页', () => {
  beforeEach(() => {
    vi.clearAllMocks()
    stream.callbacks = null
    vi.mocked(getPublicShareInfo).mockResolvedValue({
      name: '官网客服',
      agentName: '客服助手',
      agentDescription: '7x24 在线',
      welcomeMessage: '欢迎咨询'
    })
  })

  it('loads share info and renders welcome content', async () => {
    const wrapper = await mountShare()

    expect(getPublicShareInfo).toHaveBeenCalledWith('tok-1')
    expect(wrapper.text()).toContain('客服助手')
    expect(wrapper.text()).toContain('欢迎咨询')
    expect(wrapper.text()).toContain('publicShare.poweredBy')
  })

  it('shows an unavailable state when the link is invalid', async () => {
    vi.mocked(getPublicShareInfo).mockRejectedValue(new Error('分享链接已过期'))

    const wrapper = await mountShare()

    expect(wrapper.text()).toContain('publicShare.invalidTitle')
    expect(wrapper.text()).toContain('分享链接已过期')
  })

  it('streams final chunks into the assistant bubble and remembers conversation id', async () => {
    const wrapper = await mountShare()

    await wrapper.find('textarea').setValue('你好')
    await wrapper.find('button.send-btn').trigger('click')

    expect(wrapper.text()).toContain('你好')
    callbacks().onConversationId?.('conv-9')
    callbacks().onChunk({ type: 'FINAL', content: '您好，' })
    callbacks().onChunk({ type: 'FINAL', content: '请问有什么可以帮您？' })
    callbacks().onClose?.()
    await flushPromises()

    expect(wrapper.text()).toContain('您好，请问有什么可以帮您？')
    expect(wrapper.find('button.send-btn').text()).toBe('publicShare.send')
  })

  it('marks the assistant bubble as error when an ERROR chunk arrives', async () => {
    const wrapper = await mountShare()

    await wrapper.find('textarea').setValue('你好')
    await wrapper.find('button.send-btn').trigger('click')
    callbacks().onChunk({ type: 'ERROR', content: '模型暂时不可用' })
    callbacks().onClose?.()
    await flushPromises()

    expect(wrapper.find('.message-bubble.is-error').exists()).toBe(true)
    expect(wrapper.text()).toContain('模型暂时不可用')
  })

  it('handles stream errors and allows starting a new chat', async () => {
    const wrapper = await mountShare()

    await wrapper.find('textarea').setValue('你好')
    await wrapper.find('button.send-btn').trigger('click')
    callbacks().onError?.(new Error('network down'))
    await flushPromises()
    expect(wrapper.text()).toContain('network down')

    await wrapper.find('.new-chat').trigger('click')
    await flushPromises()
    expect(wrapper.find('.message-row').exists()).toBe(false)
  })
})
