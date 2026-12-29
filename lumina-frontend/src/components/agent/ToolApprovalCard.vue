<template>
  <div class="tool-approval-card" :class="`is-${state}`">
    <div class="approval-header">
      <el-icon class="approval-icon"><component :is="stateIcon" /></el-icon>
      <span class="approval-title">{{ t('chat.approval.requiredTitle', { tool: approval.toolName }) }}</span>
      <el-tag v-if="state !== 'pending'" :type="stateTagType" size="small">{{ outcomeText }}</el-tag>
      <span v-else class="approval-countdown" :class="{ 'is-urgent': remainingSeconds <= 10 }">
        {{ t('chat.approval.remaining', { s: remainingSeconds }) }}
      </span>
    </div>

    <template v-if="state === 'pending'">
      <div v-if="approval.reason" class="approval-reason">{{ approval.reason }}</div>
      <el-link
        v-if="approval.paramsPreview"
        type="primary"
        :underline="false"
        class="approval-params-toggle"
        @click="showParams = !showParams"
      >
        {{ showParams ? t('chat.approval.hideParams') : t('chat.approval.showParams') }}
      </el-link>
      <pre v-if="showParams" class="approval-params">{{ approval.paramsPreview }}</pre>

      <div class="approval-actions">
        <template v-if="approval.canDecide">
          <el-button
            size="small"
            type="primary"
            :loading="deciding === 'approve'"
            :disabled="remainingSeconds <= 0"
            @click="decide(true)"
          >
            {{ t('chat.approval.approve') }}
          </el-button>
          <el-button
            size="small"
            type="danger"
            plain
            :loading="deciding === 'reject'"
            :disabled="remainingSeconds <= 0"
            @click="decide(false)"
          >
            {{ t('chat.approval.reject') }}
          </el-button>
        </template>
        <span v-else class="approval-waiting">{{ t('chat.approval.waiting') }}</span>
      </div>
    </template>

    <div v-else-if="result" class="approval-meta">
      <span v-if="result.decidedBy">{{ t('chat.approval.decidedBy', { id: result.decidedBy }) }}</span>
      <span>{{ t('chat.approval.waited', { ms: result.waitedMs }) }}</span>
    </div>
  </div>
</template>

<script setup lang="ts">
/**
 * 对话内的工具调用确认卡（B1 批次 3）
 *
 * 流里出现 TOOL_APPROVAL_REQUIRED 时渲染；TOOL_APPROVAL_RESULT 到达（或本卡自己提交了决定）后
 * 转为结果态并留在对话里，直到切换会话。结论有：已批准 / 已拒绝 / 已超时 / 未能送达审批；
 * 决定提交时已被别处处理则显示"等待执行结果"，不猜是批准还是拒绝。
 * 倒计时按事件的 expiresAt 本地计算，到点后按钮收起，最终以后端的结果事件为准。
 */
defineOptions({ name: 'ToolApprovalCard' })

import { computed, onBeforeUnmount, ref, watch } from 'vue'
import { useI18n } from 'vue-i18n'
import { ElMessage } from 'element-plus'
import { CircleCheckFilled, CircleCloseFilled, Clock, Warning, WarningFilled } from '@element-plus/icons-vue'
import { decideToolApproval } from '@/api/modules/agent'
import type { ToolApprovalRequiredEvent, ToolApprovalResultEvent } from '@/api/modules/stream-events'

/** approved / rejected = 本次决定生效；handled = 已被处理或已超时 */
type LocalOutcome = 'approved' | 'rejected' | 'handled'
type CardState = 'pending' | 'approved' | 'rejected' | 'timeout' | 'unavailable' | 'expired' | 'handled'

const props = defineProps<{
  /** 需要确认的事件载荷 */
  approval: ToolApprovalRequiredEvent
  /** 结果事件载荷；流里还没到结果时为空 */
  result?: ToolApprovalResultEvent | null
}>()

const emit = defineEmits<{
  decided: [outcome: LocalOutcome]
}>()

const { t } = useI18n()

const showParams = ref(false)
const deciding = ref<'approve' | 'reject' | null>(null)
const localOutcome = ref<LocalOutcome | null>(null)
const remainingSeconds = ref(Math.max(0, Math.ceil((props.approval.expiresAt - Date.now()) / 1000)))

let countdownTimer: ReturnType<typeof setInterval> | null = null

function stopCountdown() {
  if (countdownTimer !== null) {
    clearInterval(countdownTimer)
    countdownTimer = null
  }
}

function startCountdown() {
  stopCountdown()
  countdownTimer = setInterval(() => {
    remainingSeconds.value = Math.max(0, Math.ceil((props.approval.expiresAt - Date.now()) / 1000))
  }, 1000)
}

const state = computed<CardState>(() => {
  if (props.result) {
    return props.result.outcome.toLowerCase() as CardState
  }
  if (localOutcome.value === 'approved' || localOutcome.value === 'rejected') {
    return localOutcome.value
  }
  // 决定提交时已被别处处理：结论以流里的结果事件为准，在那之前不猜是批准还是拒绝
  if (localOutcome.value === 'handled') {
    return 'handled'
  }
  if (remainingSeconds.value <= 0) {
    return 'expired'
  }
  return 'pending'
})

// 只在待确认时走倒计时；结果一到就停
watch(state, (next) => (next === 'pending' ? startCountdown() : stopCountdown()), { immediate: true })
onBeforeUnmount(stopCountdown)

const outcomeText = computed(() => {
  switch (state.value) {
    case 'approved': return t('chat.approval.approved')
    case 'rejected': return t('chat.approval.rejected')
    case 'timeout': return t('chat.approval.timeout')
    case 'unavailable': return t('chat.approval.unavailable')
    case 'handled': return t('chat.approval.handled')
    default: return t('chat.approval.expired')
  }
})

const stateTagType = computed(() => {
  if (state.value === 'approved') return 'success'
  if (state.value === 'rejected') return 'danger'
  return 'info'
})

const stateIcon = computed(() => {
  if (state.value === 'pending') return WarningFilled
  if (state.value === 'approved') return CircleCheckFilled
  if (state.value === 'rejected') return CircleCloseFilled
  if (state.value === 'expired' || state.value === 'timeout' || state.value === 'handled') return Clock
  return Warning
})

async function decide(approved: boolean) {
  if (deciding.value || state.value !== 'pending') return
  deciding.value = approved ? 'approve' : 'reject'
  try {
    const res = await decideToolApproval(props.approval.approvalId, approved)
    if (res.data) {
      localOutcome.value = approved ? 'approved' : 'rejected'
      ElMessage.success(t(approved ? 'chat.approval.approved' : 'chat.approval.rejected'))
    } else {
      // 已被别处处理或已超时：收起按钮，等流里的结果事件给出准确结论
      localOutcome.value = 'handled'
      ElMessage.warning(t('notification.approval.alreadyHandled'))
    }
    emit('decided', localOutcome.value)
  } catch {
    // 越权或网络错误由全局拦截器提示；按钮保留，可稍后重试
  } finally {
    deciding.value = null
  }
}

defineExpose({ state })
</script>

<style scoped lang="scss">
.tool-approval-card {
  margin: var(--lumina-spacing-sm) 0;
  padding: var(--lumina-spacing-md);
  border: 1px solid var(--lumina-warning-light);
  border-left-width: 3px;
  border-left-color: var(--lumina-warning);
  border-radius: var(--lumina-radius-md);
  background: var(--lumina-bg-elevated);
  font-size: var(--lumina-font-size-sm);
  color: var(--lumina-text-regular);
  transition: border-color var(--lumina-transition-base) var(--lumina-ease-out);

  &.is-approved {
    border-color: var(--lumina-success-light);
    border-left-color: var(--lumina-success);
  }

  &.is-rejected {
    border-color: var(--lumina-danger-light);
    border-left-color: var(--lumina-danger);
  }

  &.is-timeout,
  &.is-unavailable,
  &.is-expired,
  &.is-handled {
    border-color: var(--lumina-border-light);
    border-left-color: var(--lumina-text-muted);
  }
}

.approval-header {
  display: flex;
  align-items: center;
  gap: var(--lumina-spacing-xs);
}

.approval-icon {
  flex-shrink: 0;
  color: var(--lumina-warning);

  .is-approved & { color: var(--lumina-success); }
  .is-rejected & { color: var(--lumina-danger); }

  .is-timeout &,
  .is-unavailable &,
  .is-expired &,
  .is-handled & { color: var(--lumina-text-muted); }
}

.approval-title {
  flex: 1;
  min-width: 0;
  font-weight: var(--lumina-font-weight-medium);
  color: var(--lumina-text-primary);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.approval-countdown {
  flex-shrink: 0;
  font-variant-numeric: tabular-nums;
  color: var(--lumina-text-secondary);

  &.is-urgent { color: var(--lumina-danger); }
}

.approval-reason {
  margin-top: var(--lumina-spacing-xs);
  white-space: pre-line;
}

.approval-params-toggle {
  margin-top: var(--lumina-spacing-xs);
  font-size: var(--lumina-font-size-sm);
}

.approval-params {
  margin: var(--lumina-spacing-xs) 0 0;
  padding: var(--lumina-spacing-sm);
  max-height: 160px;
  overflow: auto;
  border-radius: var(--lumina-radius-sm);
  background: var(--lumina-bg-page);
  font-family: var(--lumina-font-mono);
  font-size: var(--lumina-font-size-xs);
  white-space: pre-wrap;
  word-break: break-all;
}

.approval-actions {
  display: flex;
  align-items: center;
  gap: var(--lumina-spacing-xs);
  margin-top: var(--lumina-spacing-sm);

  /* 间距交给 gap，去掉 Element Plus 相邻按钮的默认外边距 */
  :deep(.el-button + .el-button) { margin-left: 0; }
}

.approval-waiting {
  color: var(--lumina-text-secondary);
}

.approval-meta {
  display: flex;
  flex-wrap: wrap;
  gap: var(--lumina-spacing-md);
  margin-top: var(--lumina-spacing-xs);
  color: var(--lumina-text-secondary);
}
</style>
