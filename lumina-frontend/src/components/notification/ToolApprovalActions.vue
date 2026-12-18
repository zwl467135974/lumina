<template>
  <div class="tool-approval-actions" @click.stop>
    <template v-if="!outcome">
      <el-button
        size="small"
        type="primary"
        :loading="deciding === 'approve'"
        @click="decide(true)"
      >
        {{ t('notification.approval.approve') }}
      </el-button>
      <el-button
        size="small"
        type="danger"
        plain
        :loading="deciding === 'reject'"
        @click="decide(false)"
      >
        {{ t('notification.approval.reject') }}
      </el-button>
    </template>
    <el-tag v-else :type="outcomeTagType" size="small">
      {{ t(`notification.approval.${outcome}`) }}
    </el-tag>
  </div>
</template>

<script setup lang="ts">
/**
 * 工具调用审批的操作按钮（通知弹层与通知页共用）
 *
 * 通知的 refType 为 TOOL_APPROVAL、refId 为审批 ID 时渲染"批准 / 拒绝"。
 * 本会话内处理过的显示结果标签，不重复提交；越权或网络错误由全局拦截器提示，按钮保留可重试。
 */
defineOptions({ name: 'ToolApprovalActions' })

import { computed, ref } from 'vue'
import { useI18n } from 'vue-i18n'
import { ElMessage } from 'element-plus'
import { decideToolApproval } from '@/api/modules/agent'

/** approved / rejected = 本次决定生效；handled = 已被处理或已超时 */
type ApprovalOutcome = 'approved' | 'rejected' | 'handled'

const props = defineProps<{
  /** 审批 ID */
  approvalId: string
}>()

const emit = defineEmits<{
  decided: [outcome: ApprovalOutcome]
}>()

const { t } = useI18n()

const outcome = ref<ApprovalOutcome | null>(null)
const deciding = ref<'approve' | 'reject' | null>(null)

const outcomeTagType = computed(() => {
  if (outcome.value === 'approved') return 'success'
  if (outcome.value === 'rejected') return 'danger'
  return 'info'
})

async function decide(approved: boolean) {
  if (deciding.value) return
  deciding.value = approved ? 'approve' : 'reject'
  try {
    const res = await decideToolApproval(props.approvalId, approved)
    if (res.data) {
      outcome.value = approved ? 'approved' : 'rejected'
      ElMessage.success(
        t(approved ? 'notification.approval.approveSuccess' : 'notification.approval.rejectSuccess'),
      )
    } else {
      outcome.value = 'handled'
      ElMessage.warning(t('notification.approval.alreadyHandled'))
    }
    emit('decided', outcome.value)
  } catch {
    // 越权或网络错误由全局拦截器提示；按钮保留，可稍后重试
  } finally {
    deciding.value = null
  }
}
</script>

<style scoped>
.tool-approval-actions {
  display: flex;
  align-items: center;
  gap: var(--lumina-spacing-xs);
}

/* 间距交给 gap，去掉 Element Plus 相邻按钮的默认外边距 */
.tool-approval-actions :deep(.el-button + .el-button) {
  margin-left: 0;
}
</style>
