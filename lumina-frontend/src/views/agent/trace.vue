<template>
  <div class="trace-page">
    <!-- 列表区 -->
    <el-card v-if="!selectedTrace">
      <template #header>
        <div class="trace-page__toolbar">
          <span>{{ t('trace.title') }}</span>
          <div class="trace-page__filters">
            <!-- 有执行中的推理链时静默自动刷新（不转圈） -->
            <span v-if="listLive" class="trace-page__live" role="status">
              <el-icon class="is-loading"><Loading /></el-icon>
              {{ t('trace.listLive', { seconds: LIST_REFRESH_MS / 1000 }) }}
            </span>
            <el-select v-model="filterAgentId" placeholder="Agent" clearable filterable size="small" class="trace-page__filter-agent">
              <el-option v-for="a in agentOptions" :key="a.agentId" :label="a.agentName" :value="a.agentId" />
            </el-select>
            <el-select v-model="filterStatus" :placeholder="t('common.status')" clearable size="small" class="trace-page__filter-status">
              <el-option :label="t('trace.status.SUCCESS')" value="SUCCESS" />
              <el-option :label="t('trace.status.FAILED')" value="FAILED" />
              <el-option :label="t('trace.status.RUNNING')" value="RUNNING" />
              <el-option :label="t('trace.status.INTERRUPTED')" value="INTERRUPTED" />
            </el-select>
            <el-button size="small" @click="loadData()">{{ t('common.refresh') }}</el-button>
          </div>
        </div>
      </template>

      <el-table v-loading="loading" :data="tableData" border>
        <el-table-column prop="agentName" label="Agent" width="140" />
        <el-table-column prop="inputText" :label="t('trace.input')" min-width="200" show-overflow-tooltip />
        <el-table-column prop="status" :label="t('common.status')" width="100">
          <template #default="{ row }">
            <el-tag :type="statusTagType(row.status)" size="small">
              <el-icon v-if="row.status === 'RUNNING'" class="is-loading trace-page__spin"><Loading /></el-icon>
              {{ statusLabel(row.status) }}
            </el-tag>
          </template>
        </el-table-column>
        <el-table-column label="Token" width="80" align="center">
          <template #default="{ row }">{{ row.totalTokens ?? 0 }}</template>
        </el-table-column>
        <el-table-column :label="t('trace.duration')" width="100" align="center">
          <template #default="{ row }">{{ row.durationMs != null ? formatDuration(row.durationMs) : '-' }}</template>
        </el-table-column>
        <el-table-column prop="startedAt" :label="t('trace.startedAt')" width="146">
          <template #default="{ row }">{{ row.startedAt ? formatDate(row.startedAt, 'YYYY-MM-DD HH:mm') : '-' }}</template>
        </el-table-column>
        <el-table-column :label="t('common.actions')" width="100">
          <template #default="{ row }">
            <el-button size="small" link @click="showDetail(row)">{{ t('common.detail') }}</el-button>
          </template>
        </el-table-column>
      </el-table>

      <el-pagination
        v-model:current-page="pagination.pageNum"
        v-model:page-size="pagination.pageSize"
        :total="pagination.total"
        style="margin-top: 16px; justify-content: flex-end"
        @current-change="loadData()"
      />
    </el-card>

    <!-- 详情区 -->
    <el-card v-else>
      <template #header>
        <div class="trace-page__toolbar">
          <span>{{ t('trace.detailTitle', { name: selectedTrace.agentName }) }}</span>
          <div class="trace-page__filters">
            <span v-if="isRunning" class="trace-page__live" role="status">
              <el-icon class="is-loading"><Loading /></el-icon>
              {{ t('trace.detailLive', { seconds: DETAIL_REFRESH_MS / 1000 }) }}
            </span>
            <el-button size="small" @click="backToList">{{ t('trace.backToList') }}</el-button>
          </div>
        </div>
      </template>

      <!-- 中断：已经落下的步骤是真的，最终回复没有落下，写操作是否生效无法确定 -->
      <el-alert
        v-if="selectedTrace.status === 'INTERRUPTED'"
        type="warning"
        show-icon
        :closable="false"
        class="trace-page__notice"
      >
        <template #title>{{ t('trace.interruptedTitle') }}</template>
        <p class="trace-page__notice-text">{{ t('trace.interruptedText') }}</p>
        <div v-if="selectedTrace.taskUuid" class="trace-page__notice-row">
          <el-button v-if="canResume" link type="primary" @click="goToTasks">{{ t('trace.goToTasks') }}</el-button>
          <span class="trace-page__mono">{{ t('trace.task', { uuid: selectedTrace.taskUuid }) }}</span>
        </div>
      </el-alert>
      <el-alert
        v-else-if="isRunning"
        type="info"
        show-icon
        :closable="false"
        class="trace-page__notice"
        :title="t('trace.runningTitle')"
      />

      <!-- 概况卡片（费用带货币符号，比其它几张宽） -->
      <el-row :gutter="16" style="margin-bottom: 16px">
        <el-col :xs="12" :sm="4">
          <LumStatCard :label="t('common.status')" :value="statusLabel(selectedTrace.status)" icon="Odometer" :color="statusCardColor(selectedTrace.status)" />
        </el-col>
        <el-col :xs="12" :sm="4">
          <LumStatCard :label="t('trace.tokenTotal')" :value="selectedTrace.totalTokens ?? 0" icon="Coin" color="primary" />
        </el-col>
        <el-col :xs="12" :sm="6">
          <LumStatCard :label="t('trace.cost')" :value="costText" icon="Money" color="success" class="trace-page__cost-card" />
        </el-col>
        <el-col :xs="12" :sm="5">
          <LumStatCard :label="t('trace.duration')" :value="elapsedMs != null ? formatDuration(elapsedMs) : '-'" icon="Timer" color="warning" />
        </el-col>
        <el-col :xs="12" :sm="5">
          <LumStatCard :label="t('trace.stepCount')" :value="selectedTrace.steps?.length ?? 0" icon="Operation" color="info" />
        </el-col>
      </el-row>

      <!-- 输入输出 -->
      <el-descriptions :column="1" border style="margin-bottom: 16px">
        <el-descriptions-item :label="t('trace.input')">{{ selectedTrace.inputText || '-' }}</el-descriptions-item>
        <el-descriptions-item :label="t('trace.output')">
          <span v-if="selectedTrace.outputText" class="trace-page__pre">{{ selectedTrace.outputText }}</span>
          <span v-else-if="isRunning" class="trace-page__muted">{{ t('trace.outputPending') }}</span>
          <template v-else>-</template>
        </el-descriptions-item>
      </el-descriptions>

      <!-- 步骤时间线 -->
      <h4 style="margin-bottom: 12px">{{ t('trace.steps') }}</h4>
      <el-timeline v-if="selectedTrace.steps && selectedTrace.steps.length > 0">
        <el-timeline-item
          v-for="step in selectedTrace.steps"
          :key="step.seq"
          :type="stepTagType(step.type)"
          :timestamp="formatDuration(step.durationMs)"
          placement="top"
        >
          <el-card shadow="never">
            <div class="trace-page__step-head">
              <el-tag :type="stepTagType(step.type)" size="small">{{ stepLabel(step.type) }}</el-tag>
              <span class="trace-page__step-name">{{ step.name }}</span>
              <span v-if="step.promptTokens" class="trace-page__step-meta">
                {{ step.promptTokens }} + {{ step.completionTokens }} Token
              </span>
              <!-- 归因：这一步是谁发起的、用的哪个模型（旧数据没有这些字段） -->
              <el-tag v-if="stepActorLabel(step)" type="info" size="small" effect="plain" class="trace-page__actor">
                {{ stepActorLabel(step) }}
              </el-tag>
              <span v-if="step.model" class="trace-page__model" :title="step.provider ? `${step.provider} / ${step.model}` : step.model">
                {{ step.model }}
              </span>
              <span v-if="step.promptTokens && step.cachedTokens" class="trace-page__step-meta">
                {{ t('trace.cached', { count: step.cachedTokens }) }}
              </span>
              <!-- 这一步的费用：来自成本账本（按步骤序号对应）；账本里没有就不显示，不补 0 -->
              <span v-if="stepCost(step) != null" class="trace-page__step-cost">¥ {{ stepCost(step) }}</span>
              <el-tag v-if="step.success === false" type="danger" size="small" effect="plain">{{ t('trace.stepFailed') }}</el-tag>
            </div>
            <div v-if="step.input" style="margin-bottom: 4px">
              <span style="color: var(--el-text-color-secondary)">{{ t('trace.stepInput') }}</span>
              <span style="font-family: monospace; font-size: 12px">{{ step.input }}</span>
            </div>
            <div v-if="step.output">
              <span style="color: var(--el-text-color-secondary)">{{ t('trace.stepOutput') }}</span>
              <span style="font-family: monospace; font-size: 12px">{{ step.output }}</span>
            </div>
          </el-card>
        </el-timeline-item>
        <!-- 执行中：末尾挂一个进行中的节点，下一步完成后自动接上 -->
        <el-timeline-item v-if="isRunning" type="warning" :timestamp="t('trace.inProgress')" placement="top">
          <el-card shadow="never">
            <span class="trace-page__step-running">
              <el-icon class="is-loading"><Loading /></el-icon>
              {{ t('trace.stepRunning') }}
            </span>
          </el-card>
        </el-timeline-item>
      </el-timeline>
      <el-empty v-else-if="isRunning" :description="t('trace.waitingFirstStep')" />
      <el-empty v-else :description="t('trace.noSteps')" />

      <!-- 事件轨迹：异步任务按任务 UUID 归到一个 Turn，交互式执行按本次 Trace UUID。
           内部 LLM 调用（复杂度路由等）不经过事件日志，也没有自己的 Turn——带上任务 UUID 只会把主执行的事件挂在它名下 -->
      <SessionJournalPanel
        v-if="selectedTrace.agentType !== 'INTERNAL_LLM'"
        ref="journalRef"
        :turn-id="selectedTrace.taskUuid || selectedTrace.traceUuid"
      />
    </el-card>
  </div>
</template>

<script setup lang="ts">

defineOptions({ name: 'AgentTrace' })
import { ref, reactive, computed, watch, onMounted, onBeforeUnmount, onActivated, onDeactivated } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { useI18n } from 'vue-i18n'
import { Loading } from '@element-plus/icons-vue'
import { listAgentTraces, getAgentTraceDetail } from '@/api/modules/agent-trace'
import { listAgents } from '@/api/modules/agent'
import { getCostSpans, type CostSpan } from '@/api/modules/cost'
import type { AgentTraceVO, TraceStep } from '@/types/agent-trace'
import type { AgentVO } from '@/types/api'
import { STEP_TYPE_COLOR, TRACE_STATUS_COLOR } from '@/types/agent-trace'
import { formatDate, formatDuration } from '@/utils/format'
import { usePermissionStore } from '@/stores'
import LumStatCard from '@/components/common/LumStatCard.vue'
import SessionJournalPanel from '@/components/agent/SessionJournalPanel.vue'

// 执行中的详情 / 列表的自动刷新间隔；详情的耗时每秒走一格
const DETAIL_REFRESH_MS = 3000
const LIST_REFRESH_MS = 5000
const TICK_MS = 1000

const route = useRoute()
const router = useRouter()
const { t } = useI18n()
// 续跑入口在异步任务页，要 agent:task-resume（与任务页一致）
const permissionStore = usePermissionStore()
const canResume = computed(() => permissionStore.hasPermission('agent:task-resume'))

// === 列表状态 ===
const loading = ref(false)
const tableData = ref<AgentTraceVO[]>([])
const pagination = reactive({ pageNum: 1, pageSize: 20, total: 0 })
const filterStatus = ref<string>('')
const filterAgentId = ref<number | undefined>(undefined)
const agentOptions = ref<AgentVO[]>([])

// === 详情状态 ===
const selectedTrace = ref<AgentTraceVO | null>(null)
const journalRef = ref<InstanceType<typeof SessionJournalPanel> | null>(null)

const isRunning = computed(() => selectedTrace.value?.status === 'RUNNING')
/** 列表看得见、且其中有执行中的行：才值得自动刷新列表 */
const listLive = computed(() => selectedTrace.value === null && tableData.value.some(row => row.status === 'RUNNING'))

// === 成本账本明细：这次执行每一步的费用（按步骤序号对应推理链步骤） ===
/** null = 还没取到（加载中 / 取失败 / 没有成本权限）；[] = 取到了，但没有可计价的调用 */
const costSpans = ref<CostSpan[] | null>(null)
const costBySeq = computed(() => {
  const bySeq = new Map<number, number>()
  for (const span of costSpans.value ?? []) {
    if (span.spanType === 'MODEL') bySeq.set(span.seq, span.cost)
  }
  return bySeq
})
/** 这次执行的模型调用费用；账本里没有模型调用时为 null——没有数据的统计不显示成 0 */
const traceCost = computed<number | null>(() =>
  costBySeq.value.size > 0 ? [...costBySeq.value.values()].reduce((sum, cost) => sum + cost, 0) : null
)
const costText = computed(() =>
  traceCost.value == null ? '-' : `¥${traceCost.value.toLocaleString('en-US', { minimumFractionDigits: 4, maximumFractionDigits: 4 })}`)
const stepCost = (step: TraceStep): string | null => {
  const cost = costBySeq.value.get(step.seq)
  return cost == null ? null : cost.toFixed(4)
}
/** 这一步是谁发起的：子 Agent / 内部 LLM 调用才标，主 Agent 就是这次执行的归属 Agent */
const stepActorLabel = (step: TraceStep): string => {
  if (!step.actorType || step.actorType === 'MAIN' || !step.actor) return ''
  return step.actorType === 'INTERNAL_LLM' ? t('trace.internalCall', { name: step.actor }) : t('trace.subAgent', { name: step.actor })
}

/** 取成本明细：失败不打扰（没有成本权限、网络抖动），费用显示为 "-"，推理链照常 */
const loadCost = async (traceUuid: string) => {
  try {
    const res = await getCostSpans(traceUuid)
    if (selectedTrace.value?.traceUuid !== traceUuid) return
    costSpans.value = res.data ?? []
  } catch {
    if (selectedTrace.value?.traceUuid === traceUuid) costSpans.value = null
  }
}

// === 加载 Agent 选项 ===
const loadAgentOptions = async () => {
  try {
    const res = await listAgents({ pageNum: 1, pageSize: 200 })
    agentOptions.value = res.data.list || []
  } catch {
    // 忽略加载失败
  }
}

// === 加载列表（silent：自动刷新时不转圈） ===
const loadData = async (silent = false) => {
  if (!silent) loading.value = true
  try {
    const res = await listAgentTraces({
      agentId: filterAgentId.value || undefined,
      status: filterStatus.value || undefined,
      pageNum: pagination.pageNum,
      pageSize: pagination.pageSize
    })
    tableData.value = res.data.list || []
    pagination.total = res.data.total || 0
  } finally {
    if (!silent) loading.value = false
  }
}

/** 详情接口的 steps 是 JSON 字符串：解析成数组；不是合法 JSON 时按"没有步骤"处理，不让整条详情打不开 */
function parseSteps(raw: string | null): TraceStep[] | null {
  if (!raw) return null
  try {
    const parsed: unknown = JSON.parse(raw)
    return Array.isArray(parsed) ? (parsed as TraceStep[]) : null
  } catch {
    return []
  }
}

// === 查看详情 ===
const fetchTrace = async (traceUuid: string): Promise<AgentTraceVO> => {
  const { steps, ...rest } = (await getAgentTraceDetail(traceUuid)).data
  return { ...rest, steps: parseSteps(steps) }
}

/** 详情的耗时：执行中按「最近一次取回的耗时 + 经过的时间」算（不拿本地时钟减开始时间，避开两端的时钟差） */
const now = ref(Date.now())
const fetchedAt = ref(0)
const elapsedMs = computed(() => {
  const trace = selectedTrace.value
  if (!trace) return null
  if (!isRunning.value) return trace.durationMs
  return (trace.durationMs ?? 0) + Math.max(0, now.value - fetchedAt.value)
})

/** 详情请求序号：请求期间用户返回了列表 / 切到别的详情，晚到的响应不再打开 */
let detailSeq = 0

const showDetail = async (row: { traceUuid: string }) => {
  const seq = ++detailSeq
  const trace = await fetchTrace(row.traceUuid)
  if (seq !== detailSeq) return
  selectedTrace.value = trace
  now.value = Date.now()
  fetchedAt.value = now.value
  // 成本明细另取：不挡详情打开，回来再落到步骤与概况卡片上
  costSpans.value = null
  void loadCost(trace.traceUuid)
}

const backToList = () => {
  detailSeq++
  selectedTrace.value = null
  costSpans.value = null
}

const goToTasks = () => {
  router.push({ name: 'AgentTasks' })
}

// === 自动刷新：只对着执行中的数据转，有了终态 / 离开页面就停 ===
let detailTimer: ReturnType<typeof setInterval> | null = null
let tickTimer: ReturnType<typeof setInterval> | null = null
let listTimer: ReturnType<typeof setInterval> | null = null
let refreshing = false
/** 页面是 keep-alive 的：切走后定时器不能在后台继续跑 */
let active = true

const stopDetailRefresh = () => {
  if (detailTimer) clearInterval(detailTimer)
  if (tickTimer) clearInterval(tickTimer)
  detailTimer = null
  tickTimer = null
}

const stopListRefresh = () => {
  if (listTimer) clearInterval(listTimer)
  listTimer = null
}

const refreshDetail = async () => {
  const current = selectedTrace.value
  // 上一轮还没回来（接口慢）：这一轮跳过，不叠加请求
  if (!current || refreshing) return
  refreshing = true
  try {
    const trace = await fetchTrace(current.traceUuid)
    // 请求期间用户已经返回列表 / 换了别的详情
    if (selectedTrace.value?.traceUuid !== current.traceUuid) return
    selectedTrace.value = trace
    now.value = Date.now()
    fetchedAt.value = now.value
    // 事件轨迹跟着走（面板自己的静默刷新：不转圈、不收起已展开的消息）
    journalRef.value?.refresh?.()
    // 执行中的费用跟着步骤长：账本每一步落账
    await loadCost(current.traceUuid)
  } catch {
    // 自动刷新失败不打扰：保留当前内容，下个周期再试
  } finally {
    refreshing = false
  }
}

/** 按当前状态重排定时器：执行中的详情每 3 秒刷新，看得见的列表里有执行中的行才每 5 秒刷新 */
const syncTimers = () => {
  stopDetailRefresh()
  stopListRefresh()
  if (!active) return
  if (isRunning.value) {
    detailTimer = setInterval(refreshDetail, DETAIL_REFRESH_MS)
    tickTimer = setInterval(() => {
      now.value = Date.now()
    }, TICK_MS)
  }
  if (listLive.value) {
    listTimer = setInterval(() => loadData(true), LIST_REFRESH_MS)
  }
}

watch([isRunning, listLive], syncTimers)
onActivated(() => {
  active = true
  syncTimers()
})
const deactivate = () => {
  active = false
  syncTimers()
}
onDeactivated(deactivate)
onBeforeUnmount(deactivate)

// === 标签辅助：文案在语言包 trace.status.* / trace.stepType.*（键 = 枚举值），颜色表兼作"认不认得这个值" ===
const statusLabel = (status: string) => (status in TRACE_STATUS_COLOR ? t(`trace.status.${status}`) : status)
const statusTagType = (status: string) => TRACE_STATUS_COLOR[status] || 'info'
const statusCardColor = (status: string): 'success' | 'danger' | 'warning' =>
  status === 'SUCCESS' ? 'success' : status === 'FAILED' ? 'danger' : 'warning'
const stepLabel = (type: string) => (type in STEP_TYPE_COLOR ? t(`trace.stepType.${type}`) : type)
const stepTagType = (type: string) => STEP_TYPE_COLOR[type] || 'info'

onMounted(() => {
  loadAgentOptions()
  loadData()
  // 审计页等处带 ?traceUuid= 直达某次执行的推理链
  const traceUuid = route.query.traceUuid
  if (typeof traceUuid === 'string' && traceUuid) {
    showDetail({ traceUuid })
  }
})
</script>

<style scoped>
.trace-page {
  padding: 0;
}

.trace-page__toolbar {
  display: flex;
  justify-content: space-between;
  align-items: center;
  gap: var(--lumina-spacing-md);
  flex-wrap: wrap;
}

.trace-page__filters {
  display: flex;
  align-items: center;
  gap: var(--lumina-spacing-sm);
  flex-wrap: wrap;
}

.trace-page__filter-agent {
  width: 180px;
}

.trace-page__filter-status {
  width: 120px;
}

.trace-page__live {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  font-size: 12px;
  color: var(--lumina-text-secondary);
}

.trace-page__spin {
  margin-right: 4px;
}

.trace-page__notice {
  margin-bottom: var(--lumina-spacing-md);
}

.trace-page__notice-text {
  margin: 0;
  line-height: 1.6;
}

.trace-page__notice-row {
  display: flex;
  align-items: center;
  gap: var(--lumina-spacing-sm);
  flex-wrap: wrap;
  margin-top: var(--lumina-spacing-xs);
}

.trace-page__mono {
  font-family: var(--lumina-font-mono);
  font-size: 12px;
  color: var(--lumina-text-secondary);
  word-break: break-all;
}

.trace-page__muted {
  color: var(--lumina-text-secondary);
}

.trace-page__pre {
  white-space: pre-wrap;
  word-break: break-word;
}

/* 费用带货币符号：卡片里不折行（货币符号单独占一行读不出金额） */
.trace-page__cost-card :deep(.lum-stat-card__value) {
  white-space: nowrap;
  font-variant-numeric: tabular-nums;
}

.trace-page__step-head {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: var(--lumina-spacing-sm);
  margin-bottom: var(--lumina-spacing-sm);
}

.trace-page__step-name {
  font-weight: 600;
}

.trace-page__step-meta {
  font-size: 12px;
  color: var(--lumina-text-secondary);
  white-space: nowrap;
}

.trace-page__model {
  font-family: var(--lumina-font-mono);
  font-size: 12px;
  color: var(--lumina-text-secondary);
}

.trace-page__step-cost {
  margin-left: auto;
  font-family: var(--lumina-font-mono);
  font-size: 12px;
  font-variant-numeric: tabular-nums;
  white-space: nowrap;
  color: var(--lumina-text-regular);
}

.trace-page__step-running {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  color: var(--lumina-text-secondary);
}
</style>
