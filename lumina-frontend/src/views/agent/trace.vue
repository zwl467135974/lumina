<template>
  <div class="trace-page">
    <!-- 列表区 -->
    <el-card v-if="!selectedTrace">
      <template #header>
        <div class="trace-page__toolbar">
          <span>推理追踪</span>
          <div class="trace-page__filters">
            <!-- 有执行中的推理链时静默自动刷新（不转圈） -->
            <span v-if="listLive" class="trace-page__live" role="status">
              <el-icon class="is-loading"><Loading /></el-icon>
              有执行中的推理链，每 5 秒自动刷新
            </span>
            <el-select v-model="filterAgentId" placeholder="Agent" clearable filterable size="small" class="trace-page__filter-agent">
              <el-option v-for="a in agentOptions" :key="a.agentId" :label="a.agentName" :value="a.agentId" />
            </el-select>
            <el-select v-model="filterStatus" placeholder="状态" clearable size="small" class="trace-page__filter-status">
              <el-option label="成功" value="SUCCESS" />
              <el-option label="失败" value="FAILED" />
              <el-option label="执行中" value="RUNNING" />
              <el-option label="已中断" value="INTERRUPTED" />
            </el-select>
            <el-button size="small" @click="loadData()">刷新</el-button>
          </div>
        </div>
      </template>

      <el-table :data="tableData" v-loading="loading" border>
        <el-table-column prop="agentName" label="Agent" width="120" />
        <el-table-column prop="inputText" label="输入" min-width="200" show-overflow-tooltip />
        <el-table-column prop="status" label="状态" width="100">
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
        <el-table-column label="耗时" width="100" align="center">
          <template #default="{ row }">{{ row.durationMs != null ? formatDuration(row.durationMs) : '-' }}</template>
        </el-table-column>
        <el-table-column prop="startedAt" label="开始时间" width="180" />
        <el-table-column label="操作" width="80">
          <template #default="{ row }">
            <el-button size="small" link @click="showDetail(row)">详情</el-button>
          </template>
        </el-table-column>
      </el-table>

      <el-pagination
        v-model:current-page="pagination.pageNum"
        v-model:page-size="pagination.pageSize"
        :total="pagination.total"
        @current-change="loadData()"
        style="margin-top: 16px; justify-content: flex-end"
      />
    </el-card>

    <!-- 详情区 -->
    <el-card v-else>
      <template #header>
        <div class="trace-page__toolbar">
          <span>推理链详情: {{ selectedTrace.agentName }}</span>
          <div class="trace-page__filters">
            <span v-if="isRunning" class="trace-page__live" role="status">
              <el-icon class="is-loading"><Loading /></el-icon>
              执行中，每 3 秒刷新
            </span>
            <el-button size="small" @click="backToList">返回列表</el-button>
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
        <template #title>已中断：结果未知</template>
        <p class="trace-page__notice-text">
          这次执行没有走到正常结束（连接断开、被取消，或服务重启 / 崩溃）。已记录的步骤是真实发生的，最终回复没有落下；
          写操作是否已生效无法确定，只有只读操作可以安全地重做。
        </p>
        <div v-if="selectedTrace.taskUuid" class="trace-page__notice-row">
          <el-button v-if="canResume" link type="primary" @click="goToTasks">到「异步任务」续跑</el-button>
          <span class="trace-page__mono">任务 {{ selectedTrace.taskUuid }}</span>
        </div>
      </el-alert>
      <el-alert
        v-else-if="isRunning"
        type="info"
        show-icon
        :closable="false"
        class="trace-page__notice"
        title="执行中：步骤、Token 与耗时随执行刷新"
      />

      <!-- 概况卡片 -->
      <el-row :gutter="16" style="margin-bottom: 16px">
        <el-col :span="6">
          <LumStatCard label="状态" :value="statusLabel(selectedTrace.status)" icon="Odometer" :color="statusCardColor(selectedTrace.status)" />
        </el-col>
        <el-col :span="6">
          <LumStatCard label="Token 总计" :value="selectedTrace.totalTokens ?? 0" icon="Coin" color="primary" />
        </el-col>
        <el-col :span="6">
          <LumStatCard label="耗时" :value="elapsedMs != null ? formatDuration(elapsedMs) : '-'" icon="Timer" color="warning" />
        </el-col>
        <el-col :span="6">
          <LumStatCard label="步骤数" :value="selectedTrace.steps?.length ?? 0" icon="Operation" color="info" />
        </el-col>
      </el-row>

      <!-- 输入输出 -->
      <el-descriptions :column="1" border style="margin-bottom: 16px">
        <el-descriptions-item label="输入">{{ selectedTrace.inputText || '-' }}</el-descriptions-item>
        <el-descriptions-item label="输出">
          <span v-if="selectedTrace.outputText" class="trace-page__pre">{{ selectedTrace.outputText }}</span>
          <span v-else-if="isRunning" class="trace-page__muted">执行中，最终回复还没有落下</span>
          <template v-else>-</template>
        </el-descriptions-item>
      </el-descriptions>

      <!-- 步骤时间线 -->
      <h4 style="margin-bottom: 12px">推理步骤</h4>
      <el-timeline v-if="selectedTrace.steps && selectedTrace.steps.length > 0">
        <el-timeline-item
          v-for="step in selectedTrace.steps"
          :key="step.seq"
          :type="stepTagType(step.type)"
          :timestamp="formatDuration(step.durationMs)"
          placement="top"
        >
          <el-card shadow="never">
            <div style="display: flex; align-items: center; gap: 8px; margin-bottom: 8px">
              <el-tag :type="stepTagType(step.type)" size="small">{{ stepLabel(step.type) }}</el-tag>
              <span style="font-weight: 600">{{ step.name }}</span>
              <span v-if="step.promptTokens" style="color: var(--el-text-color-secondary); font-size: 12px">
                {{ step.promptTokens }} + {{ step.completionTokens }} Token
              </span>
            </div>
            <div v-if="step.input" style="margin-bottom: 4px">
              <span style="color: var(--el-text-color-secondary)">输入: </span>
              <span style="font-family: monospace; font-size: 12px">{{ step.input }}</span>
            </div>
            <div v-if="step.output">
              <span style="color: var(--el-text-color-secondary)">输出: </span>
              <span style="font-family: monospace; font-size: 12px">{{ step.output }}</span>
            </div>
          </el-card>
        </el-timeline-item>
        <!-- 执行中：末尾挂一个进行中的节点，下一步完成后自动接上 -->
        <el-timeline-item v-if="isRunning" type="warning" timestamp="进行中" placement="top">
          <el-card shadow="never">
            <span class="trace-page__step-running">
              <el-icon class="is-loading"><Loading /></el-icon>
              正在执行，下一步完成后自动出现
            </span>
          </el-card>
        </el-timeline-item>
      </el-timeline>
      <el-empty v-else-if="isRunning" description="执行中，等待第一步…" />
      <el-empty v-else description="暂无推理步骤数据" />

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
import { ref, reactive, computed, watch, onMounted, onBeforeUnmount, onActivated, onDeactivated } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { Loading } from '@element-plus/icons-vue'
import { listAgentTraces, getAgentTraceDetail } from '@/api/modules/agent-trace'
import { listAgents } from '@/api/modules/agent'
import type { AgentTraceVO } from '@/types/agent-trace'
import type { AgentVO } from '@/types/api'
import { STEP_TYPE_TAG, TRACE_STATUS_TAG } from '@/types/agent-trace'
import { formatDuration } from '@/utils/format'
import { usePermissionStore } from '@/stores'
import LumStatCard from '@/components/common/LumStatCard.vue'
import SessionJournalPanel from '@/components/agent/SessionJournalPanel.vue'

// 执行中的详情 / 列表的自动刷新间隔；详情的耗时每秒走一格
const DETAIL_REFRESH_MS = 3000
const LIST_REFRESH_MS = 5000
const TICK_MS = 1000

const route = useRoute()
const router = useRouter()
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

// === 查看详情 ===
const fetchTrace = async (traceUuid: string) => {
  const res = await getAgentTraceDetail(traceUuid)
  const trace = res.data
  // steps 从后端返回的是 JSON 字符串，需要解析为数组
  if (trace.steps && typeof trace.steps === 'string') {
    try {
      ;(trace as any).steps = JSON.parse(trace.steps as any)
    } catch {
      ;(trace as any).steps = []
    }
  }
  return trace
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
}

const backToList = () => {
  detailSeq++
  selectedTrace.value = null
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

// === 标签辅助 ===
const statusLabel = (status: string) => TRACE_STATUS_TAG[status]?.label || status
const statusTagType = (status: string) => TRACE_STATUS_TAG[status]?.color || 'info'
const statusCardColor = (status: string): 'success' | 'danger' | 'warning' =>
  status === 'SUCCESS' ? 'success' : status === 'FAILED' ? 'danger' : 'warning'
const stepLabel = (type: string) => STEP_TYPE_TAG[type]?.label || type
const stepTagType = (type: string) => STEP_TYPE_TAG[type]?.color || 'info'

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
.trace-page__step-running {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  color: var(--lumina-text-secondary);
}
</style>
