<template>
  <section class="journal-panel" :aria-label="t('journal.title')">
    <header class="journal-panel__header">
      <div class="journal-panel__heading">
        <h4 class="journal-panel__title">{{ t('journal.title') }}</h4>
        <p class="journal-panel__hint">{{ t('journal.hint') }}</p>
      </div>
      <el-tooltip v-if="context && !context.complete" :content="incompleteDetail" placement="bottom">
        <el-tag type="warning" effect="plain" size="small">{{ t('journal.incomplete') }}</el-tag>
      </el-tooltip>
      <el-tag v-else-if="context" type="success" effect="plain" size="small">{{ t('journal.complete') }}</el-tag>
    </header>

    <div v-loading="loading" class="journal-panel__body">
      <el-alert v-if="error" type="error" :closable="false" show-icon class="journal-panel__alert">
        <template #title>
          <span class="journal-panel__alert-row">
            <span>{{ t('journal.loadFailed') }}</span>
            <el-button link type="primary" size="small" @click="load">{{ t('common.refresh') }}</el-button>
          </span>
        </template>
      </el-alert>

      <el-empty v-else-if="!loading && runs.length === 0" :description="t('journal.noEvents')" :image-size="64" />

      <template v-else>
        <!-- 缺口：结果未知的工具调用（不是真实发生的结果，续跑前必须让人看见）；
             执行还在进行中时，写了意图还没返回的调用是"正在执行"，按信息提示，不报警 -->
        <el-alert
          v-if="context && context.gaps.length > 0"
          :type="gapsNeedWarning ? 'warning' : 'info'"
          :closable="false"
          show-icon
          class="journal-panel__alert"
        >
          <template #title>
            {{ gapsNeedWarning
              ? t('journal.gapsTitle', { count: context.gaps.length })
              : t('journal.inFlightTitle', { count: context.gaps.length }) }}
          </template>
          <ul class="journal-panel__gaps">
            <li v-for="gap in context.gaps" :key="gap.toolCallId" class="journal-panel__gap">
              <code class="journal-panel__mono">{{ gap.toolName }}</code>
              <el-tag size="small" :type="gapTagColor(gap.outcome)">
                {{ gapLabel(gap.outcome) }}
              </el-tag>
              <span class="journal-panel__muted">{{ gap.detail }}</span>
            </li>
          </ul>
        </el-alert>

        <!-- Run：首次执行与每次续跑各一个 -->
        <div class="journal-panel__runs" role="group" :aria-label="t('journal.runsLabel')">
          <button
            v-for="run in runs"
            :key="run.runId"
            type="button"
            class="journal-panel__run"
            :class="{ 'is-active': run.runId === selectedRunId }"
            :aria-pressed="run.runId === selectedRunId"
            @click="selectRun(run.runId)"
          >
            <span class="journal-panel__run-title">{{ t('journal.run', { no: run.runNo }) }}</span>
            <el-tag v-if="run.kind === 'RESUME'" size="small" type="primary" effect="plain">
              {{ t('journal.kind.RESUME') }}
            </el-tag>
            <el-tag size="small" :type="runStatusColor(run.status)">{{ runStatusLabel(run.status) }}</el-tag>
            <!-- 没有 RUN_FINISHED 的 Run 没有统计（调用次数未知），不显示成 0 -->
            <span v-if="run.modelCalls != null" class="journal-panel__run-meta">
              {{ t('journal.calls', { model: run.modelCalls ?? 0, tool: run.toolCalls ?? 0 }) }}
            </span>
            <el-tag v-if="unfinishedOf(run).length > 0" size="small" type="warning" effect="plain">
              {{ t('journal.unfinished', { count: unfinishedOf(run).length }) }}
            </el-tag>
          </button>
        </div>

        <!-- 模型可见上下文 -->
        <div class="journal-panel__section-head">
          <h5 class="journal-panel__subtitle">{{ t('journal.contextTitle') }}</h5>
          <span class="journal-panel__muted">
            {{ t('journal.messageCount', { count: context ? context.messageCount ?? 0 : 0 }) }}
          </span>
        </div>
        <ol v-if="messageRows.length > 0" class="journal-panel__context">
          <li
            v-for="row in messageRows"
            :key="row.index"
            class="journal-panel__message"
            :class="`is-${(row.role || 'unknown').toLowerCase()}`"
          >
            <div class="journal-panel__message-head">
              <span class="journal-panel__index">{{ row.index + 1 }}</span>
              <el-tag size="small" effect="plain" :type="roleColor(row.role)">{{ roleLabel(row.role) }}</el-tag>
              <span v-if="row.name" class="journal-panel__name">{{ row.name }}</span>
              <el-tag
                v-for="call in row.toolCalls"
                :key="call.id ?? call.name"
                size="small"
                type="warning"
                effect="plain"
                class="journal-panel__call"
              >
                {{ t('journal.toolCall') }} {{ call.name }}
              </el-tag>
              <el-tag v-if="row.toolResult" size="small" :type="resultStateColor(row.toolResult.state)">
                {{ stateLabel(row.toolResult.state) }}
              </el-tag>
              <el-tag v-if="row.synthetic" size="small" :type="row.synthetic === 'in_flight' ? 'primary' : 'warning'">
                {{ syntheticLabel(row.synthetic) }}
              </el-tag>
            </div>
            <!-- 只带工具调用的助手消息没有正文：调用块已经在标题行里，不再补占位符 -->
            <pre v-if="row.text" class="journal-panel__text" :class="{ 'is-clamped': row.long && !isExpanded(row.index) }">{{ row.text }}</pre>
            <span v-else-if="!row.toolCalls?.length" class="journal-panel__muted">-</span>
            <el-button
              v-if="row.long"
              link
              type="primary"
              size="small"
              class="journal-panel__toggle"
              :aria-expanded="isExpanded(row.index)"
              @click="toggleMessage(row.index)"
            >
              {{ isExpanded(row.index) ? t('common.collapse') : t('common.expand') }}
            </el-button>
          </li>
        </ol>
        <p v-else-if="!loading" class="journal-panel__muted journal-panel__empty">{{ t('journal.noMessages') }}</p>

        <!-- 事件明细 -->
        <div class="journal-panel__section-head">
          <h5 class="journal-panel__subtitle">{{ t('journal.eventsTitle') }}</h5>
          <span class="journal-panel__muted">{{ t('journal.eventCount', { count: events.length }) }}</span>
        </div>
        <el-table v-loading="eventsLoading" :data="events" size="small" border row-key="seq">
          <el-table-column type="expand" width="48">
            <template #default="{ row }">
              <pre class="journal-panel__payload">{{ payloadOf(row).text }}</pre>
              <p v-if="payloadOf(row).truncated" class="journal-panel__muted">
                {{ t('journal.payloadTruncated', { shown: payloadOf(row).text.length, total: payloadOf(row).total }) }}
              </p>
            </template>
          </el-table-column>
          <el-table-column prop="seq" :label="t('journal.seq')" width="64" />
          <el-table-column :label="t('journal.eventType')" width="150">
            <template #default="{ row }">
              <el-tag size="small" effect="plain" :type="eventTagColor(row.eventType)">
                {{ eventTypeLabel(row.eventType) }}
              </el-tag>
            </template>
          </el-table-column>
          <el-table-column :label="t('journal.time')" width="120">
            <template #default="{ row }">{{ row.createTime ? formatDate(row.createTime, 'HH:mm:ss.SSS') : '-' }}</template>
          </el-table-column>
          <el-table-column :label="t('journal.target')" min-width="220">
            <template #default="{ row }">
              <span class="journal-panel__target" :title="describeEvent(row, t)">{{ describeEvent(row, t) || '-' }}</span>
            </template>
          </el-table-column>
          <el-table-column :label="t('journal.modelVisible')" width="96" align="center">
            <template #default="{ row }">{{ row.modelVisible ? t('journal.visible') : t('journal.notVisible') }}</template>
          </el-table-column>
        </el-table>
      </template>
    </div>
  </section>
</template>

<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { useI18n } from 'vue-i18n'
import { listSessionEvents, listSessionRuns, getSessionContext } from '@/api/modules/agent-trace'
import type { SessionContextVO, SessionEventVO, SessionRunVO } from '@/types/agent-trace'
import { formatDate } from '@/utils'
import {
  EVENT_TYPES,
  GAP_OUTCOMES,
  MESSAGE_ROLES,
  RUN_STATUSES,
  TOOL_RESULT_STATES,
  defaultRunId,
  describeEvent,
  eventTagColor,
  formatPayload,
  hasUnknownOutcome,
  isLongText,
  messageText,
  resultStateColor,
  roleColor,
  runStatusColor,
  type TagColor
} from './session-journal'

/**
 * 事件轨迹面板（C2）：一个 Turn 的事件日志回看
 *
 * 三块：Run 切换（首次执行 / 每次续跑）、从事件还原的模型可见上下文（含补出的工具结果）、
 * 选中 Run 的事件明细。轨迹不完整与工具调用结果未知都要显眼——它们决定了这次执行能不能续跑。
 */
const props = defineProps<{ turnId: string }>()
const { t } = useI18n()

const loading = ref(false)
const error = ref(false)
const runs = ref<SessionRunVO[]>([])
const context = ref<SessionContextVO | null>(null)
const selectedRunId = ref<string | null>(null)
const events = ref<SessionEventVO[]>([])
const eventsLoading = ref(false)
const expanded = ref(new Set<number>())
/** 请求序号：turnId 快速切换时丢弃过期响应 */
let loadSeq = 0

const load = async () => {
  const seq = ++loadSeq
  loading.value = true
  error.value = false
  try {
    const [runsRes, contextRes] = await Promise.all([
      listSessionRuns(props.turnId),
      getSessionContext(props.turnId)
    ])
    if (seq !== loadSeq) return
    runs.value = runsRes.data || []
    context.value = contextRes.data
    expanded.value = new Set()
    await selectRun(defaultRunId(runs.value), seq)
  } catch {
    if (seq !== loadSeq) return
    error.value = true
    runs.value = []
    context.value = null
    events.value = []
  } finally {
    if (seq === loadSeq) loading.value = false
  }
}

const selectRun = async (runId: string | null, seq = loadSeq, silent = false) => {
  selectedRunId.value = runId
  if (!silent) events.value = []
  if (!runId) return
  if (!silent) eventsLoading.value = true
  try {
    const res = await listSessionEvents(runId)
    // 期间切到了别的 Run：这份响应过期
    if (seq === loadSeq && selectedRunId.value === runId) events.value = res.data || []
  } catch {
    // 请求层已提示；明细留空
  } finally {
    if (seq === loadSeq && !silent) eventsLoading.value = false
  }
}

/**
 * 执行中的 Turn：静默刷新（推理链详情页每 3 秒调一次）
 *
 * 与 load 的区别：不转圈、不收起已展开的长消息、保留选中的 Run（它还在的话）——
 * 周期性地整套重置的话，用户正在看的内容会不停跳动。失败也不报错：保留当前内容，下个周期再试。
 */
const refresh = async () => {
  // 首次加载还在途：这一轮让开（抢它的序号会让那次加载的结果被丢弃、转圈永远不停）
  if (loading.value) return
  const seq = ++loadSeq
  try {
    const [runsRes, contextRes] = await Promise.all([
      listSessionRuns(props.turnId),
      getSessionContext(props.turnId)
    ])
    if (seq !== loadSeq) return
    runs.value = runsRes.data || []
    context.value = contextRes.data
    error.value = false
    const keepSelected = runs.value.some(run => run.runId === selectedRunId.value)
    await selectRun(keepSelected ? selectedRunId.value : defaultRunId(runs.value), seq, true)
  } catch {
    // 静默刷新失败：保留当前内容
  }
}

const messageRows = computed(() =>
  (context.value?.messages ?? []).map((message, index) => {
    const text = messageText(message)
    return { ...message, index, text, long: isLongText(text) }
  })
)

const incompleteDetail = computed(() => {
  const parts: string[] = []
  if (context.value?.incompleteReason) parts.push(context.value.incompleteReason)
  const dropped = context.value?.droppedBlocks ?? 0
  if (dropped > 0) parts.push(t('journal.droppedBlocks', { count: dropped }))
  return parts.join('；')
})

const isExpanded = (index: number) => expanded.value.has(index)
const toggleMessage = (index: number) => {
  const next = new Set(expanded.value)
  if (next.has(index)) {
    next.delete(index)
  } else {
    next.add(index)
  }
  expanded.value = next
}

// 载荷可能到 512KB：同一个事件只格式化一次
const payloadCache = new WeakMap<object, ReturnType<typeof formatPayload>>()
const payloadOf = (event: SessionEventVO) => {
  const payload = event.payload
  if (!payload || typeof payload !== 'object') return formatPayload(payload)
  let formatted = payloadCache.get(payload)
  if (!formatted) {
    formatted = formatPayload(payload)
    payloadCache.set(payload, formatted)
  }
  return formatted
}

const eventTypeLabel = (type: string) =>
  (EVENT_TYPES as readonly string[]).includes(type) ? t(`journal.event.${type}`) : type
/** 未结束的工具调用：还没有 RUN_FINISHED 的 Run（执行中 / 中途被杀）后端给的是 null */
const unfinishedOf = (run: SessionRunVO) => run.unfinishedToolCalls ?? []
const runStatusLabel = (status: string) =>
  (RUN_STATUSES as readonly string[]).includes(status) ? t(`journal.runStatus.${status}`) : status
const roleLabel = (role: string | null) =>
  role && (MESSAGE_ROLES as readonly string[]).includes(role) ? t(`journal.role.${role}`) : role || '-'
const stateLabel = (state: string | null | undefined) =>
  state && (TOOL_RESULT_STATES as readonly string[]).includes(state) ? t(`journal.state.${state}`) : state || '-'
const gapLabel = (outcome: string) =>
  (GAP_OUTCOMES as readonly string[]).includes(outcome) ? t(`journal.gap.${outcome}`) : outcome
const gapTagColor = (outcome: string): TagColor =>
  outcome === 'not_started' ? 'info' : outcome === 'in_flight' ? 'primary' : 'warning'
const syntheticLabel = (outcome: string) =>
  outcome === 'unknown'
    ? t('journal.syntheticUnknown')
    : outcome === 'in_flight' ? t('journal.syntheticInFlight') : t('journal.syntheticNotStarted')
/** 置顶提示要不要按警示色：全是"正在执行"的缺口只是执行还没结束，不是问题 */
const gapsNeedWarning = computed(() => hasUnknownOutcome(context.value?.gaps ?? []))

watch(() => props.turnId, load, { immediate: true })

defineExpose({ load, selectRun, refresh })
</script>

<style scoped lang="scss">
.journal-panel {
  margin-top: var(--lumina-spacing-lg);
  border-top: 1px solid var(--lumina-border-light);
  padding-top: var(--lumina-spacing-lg);
}

.journal-panel__header {
  display: flex;
  justify-content: space-between;
  align-items: flex-start;
  gap: var(--lumina-spacing-md);
  margin-bottom: var(--lumina-spacing-md);
}

.journal-panel__heading {
  min-width: 0;
}

.journal-panel__title {
  margin: 0;
  font-size: var(--lumina-font-size-lg);
  font-weight: var(--lumina-font-weight-semibold);
  color: var(--lumina-text-primary);
}

.journal-panel__hint {
  margin: var(--lumina-spacing-xs) 0 0;
  font-size: var(--lumina-font-size-sm);
  color: var(--lumina-text-secondary);
}

.journal-panel__body {
  min-height: 48px;
}

.journal-panel__alert {
  margin-bottom: var(--lumina-spacing-md);
}

.journal-panel__alert-row {
  display: inline-flex;
  align-items: center;
  gap: var(--lumina-spacing-sm);
}

.journal-panel__gaps {
  margin: var(--lumina-spacing-sm) 0 0;
  padding: 0;
  list-style: none;
  display: flex;
  flex-direction: column;
  gap: var(--lumina-spacing-xs);
}

.journal-panel__gap {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: var(--lumina-spacing-sm);
}

.journal-panel__mono,
.journal-panel__text,
.journal-panel__payload {
  font-family: var(--lumina-font-mono);
}

.journal-panel__runs {
  display: flex;
  flex-wrap: wrap;
  gap: var(--lumina-spacing-sm);
  margin-bottom: var(--lumina-spacing-lg);
}

.journal-panel__run {
  display: inline-flex;
  flex-wrap: wrap;
  align-items: center;
  gap: var(--lumina-spacing-xs) var(--lumina-spacing-sm);
  padding: var(--lumina-spacing-xs) var(--lumina-spacing-md);
  border: 1px solid var(--lumina-border);
  border-radius: var(--lumina-radius-md);
  background: var(--lumina-bg-card);
  color: var(--lumina-text-regular);
  font: inherit;
  font-size: var(--lumina-font-size-sm);
  cursor: pointer;
  transition: border-color var(--lumina-transition-fast), background-color var(--lumina-transition-fast);

  &:hover {
    border-color: var(--lumina-border-hover);
  }

  &:focus-visible {
    outline: none;
    box-shadow: var(--lumina-shadow-glow);
  }

  &.is-active {
    border-color: var(--lumina-primary);
    background: var(--lumina-bg-active);
  }
}

.journal-panel__run-title {
  font-weight: var(--lumina-font-weight-semibold);
  color: var(--lumina-text-primary);
}

.journal-panel__run-meta,
.journal-panel__muted {
  color: var(--lumina-text-secondary);
  font-size: var(--lumina-font-size-sm);
}

.journal-panel__section-head {
  display: flex;
  align-items: baseline;
  gap: var(--lumina-spacing-sm);
  margin-bottom: var(--lumina-spacing-sm);
}

.journal-panel__subtitle {
  margin: 0;
  font-size: var(--lumina-font-size-md);
  font-weight: var(--lumina-font-weight-semibold);
  color: var(--lumina-text-primary);
}

.journal-panel__context {
  margin: 0 0 var(--lumina-spacing-lg);
  padding: 0;
  list-style: none;
  display: flex;
  flex-direction: column;
  gap: var(--lumina-spacing-sm);
}

.journal-panel__message {
  border: 1px solid var(--lumina-border-light);
  border-left: 3px solid var(--lumina-border);
  border-radius: var(--lumina-radius-sm);
  background: var(--lumina-bg-elevated);
  padding: var(--lumina-spacing-sm) var(--lumina-spacing-md);

  &.is-user {
    border-left-color: var(--lumina-primary);
  }

  &.is-assistant {
    border-left-color: var(--lumina-success);
  }

  &.is-tool {
    border-left-color: var(--lumina-warning);
  }
}

.journal-panel__message-head {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: var(--lumina-spacing-xs) var(--lumina-spacing-sm);
  margin-bottom: var(--lumina-spacing-xs);

  &:last-child {
    margin-bottom: 0;
  }
}

.journal-panel__index {
  min-width: 20px;
  font-family: var(--lumina-font-mono);
  font-size: var(--lumina-font-size-sm);
  color: var(--lumina-text-muted);
}

.journal-panel__name {
  font-size: var(--lumina-font-size-sm);
  color: var(--lumina-text-secondary);
}

.journal-panel__call {
  max-width: 100%;
}

.journal-panel__text {
  margin: 0;
  max-height: 160px;
  overflow: auto;
  white-space: pre-wrap;
  word-break: break-word;
  font-size: var(--lumina-font-size-sm);
  line-height: var(--lumina-line-height-base);
  color: var(--lumina-text-regular);

  &.is-clamped {
    max-height: 72px;
    overflow: hidden;
  }
}

.journal-panel__toggle {
  margin-top: var(--lumina-spacing-xs);
}

.journal-panel__empty {
  margin: 0 0 var(--lumina-spacing-lg);
}

.journal-panel__target {
  display: inline-block;
  max-width: 100%;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
  vertical-align: bottom;
}

.journal-panel__payload {
  margin: 0;
  max-height: 360px;
  overflow: auto;
  white-space: pre-wrap;
  word-break: break-word;
  font-size: var(--lumina-font-size-sm);
  line-height: var(--lumina-line-height-base);
  color: var(--lumina-text-regular);
}
</style>
