/**
 * 续跑对话框（TaskResumeDialog）
 *
 * 对话框回答的是"能不能续、续之前要不要授权、续的是哪一段"：
 * 预检结论决定确认按钮能不能点；结果未知的工具调用必须显式勾选授权；最近一次执行已成功时只结算不重跑；
 * 中断前的轨迹（事件轨迹面板）按任务 UUID 展示。
 */
import { describe, it, expect, vi, beforeEach } from 'vitest'
import { mount, flushPromises } from '@vue/test-utils'
import TaskResumeDialog from '../TaskResumeDialog.vue'
import { previewTaskResume, resumeAgentTask } from '@/api/modules/agent'
import type { R } from '@/types/api'
import type { AgentTaskVO, TaskResumePreviewVO } from '@/api/modules/agent'

vi.mock('vue-i18n', async (importOriginal) => ({
  ...(await importOriginal<typeof import('vue-i18n')>()),
  useI18n: () => ({
    t: (key: string, named?: Record<string, unknown>) => (named ? `${key}:${JSON.stringify(named)}` : key),
    // 已知的键：ineligible 映射表里的全部 + journal.runStatus.*
    te: (key: string) => key.startsWith('task.resume.ineligible.') || key.startsWith('journal.runStatus.')
  })
}))
vi.mock('@/api/modules/agent', () => ({
  previewTaskResume: vi.fn(),
  resumeAgentTask: vi.fn()
}))
vi.mock('element-plus', () => ({
  ElMessage: { success: vi.fn(), error: vi.fn(), warning: vi.fn() }
}))

const stubs = {
  'el-dialog': {
    props: ['modelValue', 'title'],
    template: '<div v-if="modelValue" class="stub-dialog"><slot /><slot name="footer" /></div>'
  },
  'el-alert': {
    props: ['type', 'title', 'description', 'closable'],
    template: '<div class="stub-alert" :data-type="type"><span class="stub-alert__title"><slot name="title">{{ title }}</slot></span><span class="stub-alert__desc">{{ description }}</span><slot /></div>'
  },
  'el-button': {
    props: ['disabled', 'loading', 'type'],
    emits: ['click'],
    template: '<button type="button" :disabled="disabled" @click="$emit(\'click\')"><slot /></button>'
  },
  'el-checkbox': {
    props: ['modelValue'],
    emits: ['update:modelValue'],
    template: '<input type="checkbox" class="stub-checkbox" :checked="modelValue" @change="$emit(\'update:modelValue\', $event.target.checked)" />'
  },
  SessionJournalPanel: {
    name: 'SessionJournalPanel',
    props: ['turnId'],
    template: '<div class="stub-journal" :data-turn="turnId" />'
  }
}

function ok<T>(data: T): R<T> {
  return { code: 200, msg: 'ok', data, timestamp: Date.now() }
}

function task(): AgentTaskVO {
  return {
    taskUuid: 'task-1',
    agentId: 1,
    inputText: '原任务',
    status: 'INTERRUPTED'
  }
}

function preview(overrides: Partial<TaskResumePreviewVO> = {}): TaskResumePreviewVO {
  return {
    taskUuid: 'task-1',
    status: 'INTERRUPTED',
    eligible: true,
    reason: 'OK',
    reasonDetail: null,
    mode: 'RESUME',
    lastRunId: 'run-1',
    lastRunNo: 1,
    lastRunStatus: 'RUNNING',
    lastRunFinishTime: null,
    unknownCalls: [],
    settleOutput: null,
    ...overrides
  }
}

function mountDialog() {
  return mount(TaskResumeDialog, {
    props: { modelValue: true, task: task() },
    global: { stubs, directives: { loading: {} } }
  })
}

function confirmButton(wrapper: ReturnType<typeof mountDialog>) {
  return wrapper.findAll('button').find(b => b.text().includes('task.resume.confirm'))
}

beforeEach(() => {
  vi.mocked(previewTaskResume).mockReset()
  vi.mocked(resumeAgentTask).mockReset()
})

describe('TaskResumeDialog', () => {
  it('可续跑：显示预检结论与中断前的轨迹，确认后调用续跑接口', async () => {
    vi.mocked(previewTaskResume).mockResolvedValue(ok(preview()))
    vi.mocked(resumeAgentTask).mockResolvedValue(ok({ ...task(), status: 'QUEUED' }))
    const wrapper = mountDialog()
    await flushPromises()

    expect(previewTaskResume).toHaveBeenCalledWith('task-1')
    expect(wrapper.find('.stub-alert[data-type="success"]').text())
      .toContain('task.resume.readyWithLastRun:{"no":1,"status":"journal.runStatus.RUNNING"}')
    // 中断前的轨迹按任务 UUID 取 Turn
    expect(wrapper.find('.stub-journal').attributes('data-turn')).toBe('task-1')

    const confirm = confirmButton(wrapper)!
    expect(confirm.attributes('disabled')).toBeUndefined()
    await confirm.trigger('click')
    await flushPromises()

    expect(resumeAgentTask).toHaveBeenCalledWith('task-1', { allowRetryUnknown: false })
    expect(wrapper.emitted('resumed')).toHaveLength(1)
    expect(wrapper.emitted('update:modelValue')?.at(-1)).toEqual([false])
  })

  it('结果未知的工具调用：默认不勾选也能续跑（不重放），勾选后带 allowRetryUnknown=true', async () => {
    vi.mocked(previewTaskResume).mockResolvedValue(ok(preview({
      reason: 'NEEDS_AUTHORIZATION',
      unknownCalls: [{ toolName: 'sendEmail', input: '{"to":"a@b.c"}', description: 'sendEmail({"to":"a@b.c"})' }]
    })))
    vi.mocked(resumeAgentTask).mockResolvedValue(ok({ ...task(), status: 'QUEUED' }))
    const wrapper = mountDialog()
    await flushPromises()

    const warning = wrapper.find('.stub-alert[data-type="warning"]')
    expect(warning.text()).toContain('task.resume.needsAuthorization:{"count":1}')
    expect(warning.text()).toContain('task.resume.allowRetryHint')
    expect(wrapper.text()).toContain('sendEmail({"to":"a@b.c"})')
    // 不勾选授权也能确认：默认不重放，由续跑守卫拦下
    expect(confirmButton(wrapper)!.attributes('disabled')).toBeUndefined()
    await confirmButton(wrapper)!.trigger('click')
    await flushPromises()
    expect(resumeAgentTask).toHaveBeenLastCalledWith('task-1', { allowRetryUnknown: false })

    // 勾选授权后重试：allowRetryUnknown=true
    const second = mountDialog()
    await flushPromises()
    await second.find('.stub-checkbox').setValue(true)
    await confirmButton(second)!.trigger('click')
    await flushPromises()
    expect(resumeAgentTask).toHaveBeenLastCalledWith('task-1', { allowRetryUnknown: true })
  })

  it('最近一次执行已成功：只显示结算说明与最终回复，不重跑', async () => {
    vi.mocked(previewTaskResume).mockResolvedValue(ok(preview({
      reason: 'SETTLE', mode: 'SETTLE', lastRunStatus: 'SUCCESS', settleOutput: '最终回复'
    })))
    vi.mocked(resumeAgentTask).mockResolvedValue(ok({ ...task(), status: 'COMPLETED', result: '最终回复' }))
    const wrapper = mountDialog()
    await flushPromises()

    expect(wrapper.text()).toContain('task.resume.settleTitle')
    expect(wrapper.text()).toContain('task.resume.settleHint')
    expect(wrapper.find('.resume-dialog__output').text()).toBe('最终回复')
    await confirmButton(wrapper)!.trigger('click')
    await flushPromises()

    expect(resumeAgentTask).toHaveBeenCalledWith('task-1', { allowRetryUnknown: false })
  })

  it('不可续跑：显示原因与说明，确认按钮禁用', async () => {
    vi.mocked(previewTaskResume).mockResolvedValue(ok(preview({
      eligible: false, reason: 'JOURNAL_INCOMPLETE', reasonDetail: '模型输入超过存储上限', mode: null
    })))
    const wrapper = mountDialog()
    await flushPromises()

    const warning = wrapper.find('.stub-alert[data-type="warning"]')
    expect(warning.text()).toContain('task.resume.ineligible.JOURNAL_INCOMPLETE')
    expect(warning.text()).toContain('模型输入超过存储上限')
    expect(confirmButton(wrapper)!.attributes('disabled')).toBeDefined()
    await confirmButton(wrapper)!.trigger('click')
    expect(resumeAgentTask).not.toHaveBeenCalled()
  })

  it('预检失败：显示错误与重试，重试后正常显示', async () => {
    vi.mocked(previewTaskResume).mockRejectedValueOnce(new Error('boom'))
    vi.mocked(previewTaskResume).mockResolvedValueOnce(ok(preview()))
    const wrapper = mountDialog()
    await flushPromises()

    const alert = wrapper.find('.stub-alert[data-type="error"]')
    expect(alert.text()).toContain('task.resume.loadFailed')
    expect(alert.text()).toContain('boom')
    expect(confirmButton(wrapper)!.attributes('disabled')).toBeDefined()

    await alert.find('button').trigger('click')
    await flushPromises()

    expect(wrapper.find('.stub-alert[data-type="error"]').exists()).toBe(false)
    expect(wrapper.find('.stub-alert[data-type="success"]').exists()).toBe(true)
    expect(confirmButton(wrapper)!.attributes('disabled')).toBeUndefined()
  })
})
