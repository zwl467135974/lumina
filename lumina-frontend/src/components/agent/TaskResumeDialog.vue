<template>
  <el-dialog
    :model-value="modelValue"
    :title="t('task.resume.title')"
    width="860px"
    :close-on-click-modal="false"
    append-to-body
    destroy-on-close
    class="resume-dialog"
    @update:model-value="onVisibleChange"
  >
    <p class="resume-dialog__hint">{{ t('task.resume.hint') }}</p>

    <!-- 预检中 -->
    <div v-if="loading" v-loading="true" class="resume-dialog__loading">{{ t('task.resume.loading') }}</div>

    <!-- 预检失败 -->
    <el-alert v-else-if="error" type="error" :closable="false" class="resume-dialog__alert">
      <template #title>{{ t('task.resume.loadFailed') }}</template>
      <p class="resume-dialog__error">{{ error }}</p>
      <el-button link type="primary" size="small" @click="load">{{ t('task.resume.retry') }}</el-button>
    </el-alert>

    <template v-else-if="preview">
      <!-- 不可续跑 -->
      <el-alert
        v-if="!preview.eligible"
        type="warning"
        :closable="false"
        :title="ineligibleText"
        :description="preview.reasonDetail || undefined"
        class="resume-dialog__alert"
      />

      <!-- 可直接续跑 -->
      <el-alert
        v-else-if="preview.reason === 'OK'"
        type="success"
        :closable="false"
        :title="t('task.resume.readyWithLastRun', { no: preview.lastRunNo ?? '-', status: lastRunStatusText })"
        class="resume-dialog__alert"
      />

      <!-- 最近一次 Run 已成功结束：只差结算 -->
      <template v-else-if="preview.mode === 'SETTLE'">
        <el-alert
          type="info"
          :closable="false"
          :title="t('task.resume.settleTitle')"
          :description="t('task.resume.settleHint')"
          class="resume-dialog__alert"
        />
        <div class="resume-dialog__settle">
          <div class="resume-dialog__label">{{ t('task.resume.settleOutputTitle') }}</div>
          <pre class="resume-dialog__output">{{ preview.settleOutput || '-' }}</pre>
        </div>
      </template>

      <!-- 有结果未知的工具调用：默认不重放（守卫拦下）；勾选后允许重试 -->
      <template v-else-if="preview.reason === 'NEEDS_AUTHORIZATION'">
        <el-alert
          type="warning"
          :closable="false"
          :title="t('task.resume.needsAuthorization', { count: unknownCalls.length })"
          :description="t('task.resume.allowRetryHint')"
          class="resume-dialog__alert"
        />
        <div class="resume-dialog__unknown">
          <div class="resume-dialog__label">{{ t('task.resume.unknownCallTitle') }}</div>
          <ul class="resume-dialog__calls">
            <li v-for="(call, i) in unknownCalls" :key="i">
              <code>{{ call.description }}</code>
            </li>
          </ul>
          <el-checkbox v-model="allowRetry">{{ t('task.resume.allowRetryLabel') }}</el-checkbox>
        </div>
      </template>

      <!-- 中断前的轨迹：复用事件轨迹面板（按任务 UUID 取 Turn） -->
      <div v-if="task" class="resume-dialog__journal">
        <SessionJournalPanel :turn-id="task.taskUuid" />
      </div>
    </template>

    <template #footer>
      <el-button @click="onVisibleChange(false)">{{ t('common.cancel') }}</el-button>
      <el-button type="primary" :loading="submitting" :disabled="!canConfirm" @click="confirm">
        {{ t('task.resume.confirm') }}
      </el-button>
    </template>
  </el-dialog>
</template>

<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { useI18n } from 'vue-i18n'
import { ElMessage } from 'element-plus'
import SessionJournalPanel from '@/components/agent/SessionJournalPanel.vue'
import { previewTaskResume, resumeAgentTask, type AgentTaskVO, type TaskResumePreviewVO } from '@/api/modules/agent'
import { errorMessage } from '@/utils/error'

const props = defineProps<{
  modelValue: boolean
  task: AgentTaskVO | null
}>()

const emit = defineEmits<{
  (e: 'update:modelValue', value: boolean): void
  (e: 'resumed'): void
}>()

const { t, te } = useI18n()

const loading = ref(false)
const error = ref('')
const preview = ref<TaskResumePreviewVO | null>(null)
const allowRetry = ref(false)
const submitting = ref(false)

const unknownCalls = computed(() => preview.value?.unknownCalls ?? [])

/** 预检说能续就能确认：结果未知的工具调用默认不重放（守卫拦下），是否允许重试由复选框决定 */
const canConfirm = computed(() => {
  const p = preview.value
  return Boolean(p && p.eligible && !submitting.value)
})

const ineligibleText = computed(() => {
  const p = preview.value
  if (!p) return ''
  const key = `task.resume.ineligible.${p.reason}`
  return te(key) ? t(key) : t('task.resume.ineligible.default')
})

const lastRunStatusText = computed(() => {
  const status = preview.value?.lastRunStatus
  if (!status) return '-'
  const key = `journal.runStatus.${status}`
  return te(key) ? t(key) : status
})

const load = async () => {
  if (!props.task) return
  loading.value = true
  error.value = ''
  preview.value = null
  allowRetry.value = false
  try {
    const res = await previewTaskResume(props.task.taskUuid)
    preview.value = res.data
  } catch (e) {
    error.value = errorMessage(e) || t('task.resume.loadFailed')
  } finally {
    loading.value = false
  }
}

const confirm = async () => {
  if (!props.task || !canConfirm.value) return
  submitting.value = true
  try {
    await resumeAgentTask(props.task.taskUuid, { allowRetryUnknown: allowRetry.value })
    ElMessage.success(t('task.resume.submitted'))
    emit('resumed')
    emit('update:modelValue', false)
  } catch {
    // 失败原因由请求拦截器统一提示；对话框保持打开，用户可以刷新预检后重试
    await load()
  } finally {
    submitting.value = false
  }
}

const onVisibleChange = (value: boolean) => {
  emit('update:modelValue', value)
}

watch(
  () => [props.modelValue, props.task?.taskUuid] as const,
  ([visible]) => {
    if (visible) {
      load()
    }
  },
  { immediate: true }
)
</script>

<style scoped>
.resume-dialog__hint {
  margin: 0 0 var(--lumina-spacing-md);
  font-size: var(--lumina-font-size-sm);
  line-height: var(--lumina-line-height-base);
  color: var(--lumina-text-secondary);
}

.resume-dialog__loading {
  min-height: 96px;
  display: flex;
  align-items: center;
  justify-content: center;
  color: var(--lumina-text-secondary);
  font-size: var(--lumina-font-size-sm);
}

.resume-dialog__alert {
  margin-bottom: var(--lumina-spacing-md);
}

.resume-dialog__error {
  margin: var(--lumina-spacing-xs) 0;
  font-family: var(--lumina-font-mono);
  font-size: var(--lumina-font-size-sm);
  word-break: break-word;
}

.resume-dialog__label {
  margin-bottom: var(--lumina-spacing-xs);
  font-size: var(--lumina-font-size-sm);
  font-weight: 600;
  color: var(--lumina-text-regular);
}

.resume-dialog__unknown,
.resume-dialog__settle {
  margin-bottom: var(--lumina-spacing-md);
  padding: var(--lumina-spacing-sm) var(--lumina-spacing-md);
  border: 1px solid var(--lumina-border-light);
  border-left: 3px solid var(--lumina-warning);
  border-radius: var(--lumina-radius-sm);
  background: var(--lumina-bg-elevated);
}

.resume-dialog__settle {
  border-left-color: var(--lumina-primary);
}

.resume-dialog__calls {
  margin: 0 0 var(--lumina-spacing-sm);
  padding-left: 18px;
  font-size: var(--lumina-font-size-sm);
  color: var(--lumina-text-regular);
}

.resume-dialog__calls code,
.resume-dialog__output {
  font-family: var(--lumina-font-mono);
  font-size: var(--lumina-font-size-sm);
  word-break: break-word;
}

.resume-dialog__output {
  margin: 0;
  max-height: 160px;
  overflow: auto;
  white-space: pre-wrap;
  color: var(--lumina-text-regular);
}

.resume-dialog__journal {
  margin-top: var(--lumina-spacing-md);
  padding-top: var(--lumina-spacing-md);
  border-top: 1px solid var(--lumina-border-light);
}
</style>
