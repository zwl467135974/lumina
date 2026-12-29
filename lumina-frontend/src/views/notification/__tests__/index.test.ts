import { describe, it, expect, vi, beforeEach } from 'vitest'
import { flushPromises, shallowMount } from '@vue/test-utils'
import type { NotificationVO } from '@/api/modules/notification'
import type { R, PageResult } from '@/types/api'

vi.mock('vue-i18n', async (importOriginal) => ({
  ...(await importOriginal<typeof import('vue-i18n')>()),
  useI18n: () => ({ t: (key: string) => key }),
}))

vi.mock('element-plus', () => ({
  ElMessage: { success: vi.fn(), warning: vi.fn(), error: vi.fn() },
  ElMessageBox: { confirm: vi.fn().mockResolvedValue(undefined) },
}))

vi.mock('@/api/modules/notification', () => ({
  listNotifications: vi.fn(),
  markAsRead: vi.fn(),
  markAllAsRead: vi.fn(),
}))

vi.mock('@/stores', () => ({
  useNotificationStore: () => ({ unreadCount: 2, fetchUnreadCount: vi.fn().mockResolvedValue(undefined) }),
}))

import { ElMessage } from 'element-plus'
import { listNotifications, markAsRead } from '@/api/modules/notification'
import NotificationIndex from '../index.vue'
import ToolApprovalActions from '@/components/notification/ToolApprovalActions.vue'

const approvalRow: NotificationVO = {
  id: 11,
  userId: 1,
  category: 'SYSTEM',
  title: '工具调用确认：util.httpRequest',
  content: '原因：高危',
  severity: 'WARN',
  refType: 'TOOL_APPROVAL',
  refId: 'appr-01',
  isRead: 0,
  createTime: '2026-12-18T10:00:00',
}

const plainRow: NotificationVO = {
  ...approvalRow,
  id: 12,
  refType: 'agent_task',
  refId: 'task-01',
  title: '任务完成',
}

function page<T>(data: T): R<PageResult<T>> {
  return {
    code: 200,
    msg: 'ok',
    data: { list: [data], total: 1, pageNum: 1, pageSize: 20, pages: 1 },
    timestamp: Date.now(),
  }
}

/** 表格列替身：用指定行渲染默认插槽 */
function columnWith(row: NotificationVO) {
  return { data: () => ({ row }), template: '<div><slot :row="row" /></div>' }
}

function mountWith(row: NotificationVO) {
  return shallowMount(NotificationIndex, {
    global: {
      stubs: {
        PageHeader: true,
        LumTablePanel: { template: '<div><slot /></div>' },
        'el-table-column': columnWith(row),
        'el-button': { template: '<button><slot /></button>' },
        'el-tag': { template: '<span><slot /></span>' },
        'el-icon': true,
      },
    },
  })
}

describe('通知中心页：工具调用审批条目', () => {
  beforeEach(() => vi.clearAllMocks())

  it('审批通知渲染批准 / 拒绝操作，不再显示"标记已读"', async () => {
    vi.mocked(listNotifications).mockResolvedValue(page(approvalRow))
    const w = mountWith(approvalRow)
    await flushPromises()

    const actions = w.findAllComponents(ToolApprovalActions)
    expect(actions.length).toBeGreaterThan(0)
    expect(actions[0].props('approvalId')).toBe('appr-01')
    // 审批条目走操作按钮，"标记已读"按钮不出现
    expect(w.text()).not.toContain('notification.markRead')
  })

  it('普通通知保持原有的"标记已读"', async () => {
    vi.mocked(listNotifications).mockResolvedValue(page(plainRow))
    const w = mountWith(plainRow)
    await flushPromises()

    expect(w.findAllComponents(ToolApprovalActions)).toHaveLength(0)
    expect(w.text()).toContain('notification.markRead')
  })

  it('审批处理完毕后静默标记已读（不弹"已标记为已读"）', async () => {
    vi.mocked(listNotifications).mockResolvedValue(page(approvalRow))
    vi.mocked(markAsRead).mockResolvedValue({ code: 200, msg: 'ok', data: undefined, timestamp: Date.now() })
    const w = mountWith(approvalRow)
    await flushPromises()
    const vm = w.vm as unknown as {
      tableData: NotificationVO[]
      onApprovalDecided: (row: NotificationVO) => Promise<void>
    }

    await vm.onApprovalDecided(vm.tableData[0])
    await flushPromises()

    expect(markAsRead).toHaveBeenCalledWith(11)
    expect(vm.tableData[0].isRead).toBe(1)
    expect(ElMessage.success).not.toHaveBeenCalled()
  })
})
