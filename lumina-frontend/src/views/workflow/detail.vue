<template>
  <div class="workflow-detail-page">
    <PageHeader :title="t('workflow.detail')" :description="t('workflow.instanceDesc', { id: instanceId })">
      <template #actions>
        <el-button @click="router.back()">{{ t('workflow.back') }}</el-button>
        <el-button @click="loadData">{{ t('common.refresh') }}</el-button>
      </template>
    </PageHeader>

    <!-- 实例概览 -->
    <el-card v-loading="loading" shadow="never" class="overview-card">
      <el-descriptions :column="4" border>
        <el-descriptions-item :label="t('workflow.title')">{{ instance?.definitionName || '-' }}</el-descriptions-item>
        <el-descriptions-item :label="t('workflow.version')">v{{ instance?.definitionVersion || '-' }}</el-descriptions-item>
        <el-descriptions-item :label="t('common.status')">
          <el-tag :type="statusType(instance?.status)" size="small">{{ instance?.status ? instanceStatusLabel(instance.status) : '-' }}</el-tag>
        </el-descriptions-item>
        <el-descriptions-item :label="t('workflow.currentNode')">{{ instance?.currentNodeId || '-' }}</el-descriptions-item>
        <el-descriptions-item :label="t('workflow.execTime')">{{ formatDate(instance?.createTime) }}</el-descriptions-item>
        <el-descriptions-item :label="t('workflow.updateTime')">{{ formatDate(instance?.updateTime) }}</el-descriptions-item>
        <el-descriptions-item :label="t('task.input')" :span="2">
          <pre class="json-output">{{ formatJson(instance?.input) }}</pre>
        </el-descriptions-item>
        <el-descriptions-item :label="t('workflow.output')" :span="2">
          <pre class="json-output">{{ formatJson(instance?.output) }}</pre>
        </el-descriptions-item>
        <el-descriptions-item v-if="instance?.errorMessage" :label="t('workflow.error')" :span="4">
          <span class="error-text">{{ instance.errorMessage }}</span>
        </el-descriptions-item>
      </el-descriptions>
    </el-card>

    <!-- 执行计划（审批投影，v3.14 批次 3.3）：autonomy 节点启动时的静态计划 -->
    <el-card v-if="planRows.length" shadow="never" class="timeline-card">
      <template #header>{{ t('workflow.planProjection') }}</template>
      <div v-for="plan in planRows" :key="plan.id" class="plan-block">
        <el-steps :active="reachedStageIndex(plan)" finish-status="success" align-center class="plan-steps">
          <el-step v-for="(stage, i) in planStages(plan)" :key="i" :title="stage" />
        </el-steps>
        <div v-if="planAgents(plan).length" class="plan-agents">
          <span class="io-label">{{ t('workflow.planAgents') }}：</span>
          <el-tag v-for="(a, i) in planAgents(plan)" :key="i" size="small" type="info" class="plan-agent-tag">{{ a }}</el-tag>
        </div>
      </div>
    </el-card>

    <!-- 阶段进度：phase(title) 钩子事件回放 -->
    <el-card v-if="phaseRows.length" shadow="never" class="timeline-card">
      <template #header>{{ t('workflow.phaseProgress') }}（{{ phaseRows.length }}）</template>
      <el-timeline>
        <el-timeline-item v-for="row in phaseRows" :key="row.id" type="primary" :timestamp="formatDate(row.createTime)">
          {{ row.nodeName }}　{{ row.output }}
        </el-timeline-item>
      </el-timeline>
    </el-card>

    <!-- 报告面板：artifact.report 发布的 chart/table/metrics（数据不进模型上下文，仅呈现） -->
    <el-card v-if="reportRows.length" shadow="never" class="timeline-card">
      <template #header>{{ t('workflow.reportPanels') }}（{{ reportRows.length }}）</template>
      <div class="report-grid">
        <div v-for="rep in reportRows" :key="rep.id" class="report-item">
          <div class="report-header">
            <span class="report-title">{{ rep.nodeName }}</span>
            <el-tag size="small" :type="rep.type === 'chart' ? 'warning' : rep.type === 'metrics' ? 'success' : 'info'">
              {{ t(`workflow.report${cap(rep.type)}`) }}
            </el-tag>
          </div>
          <VChart v-if="rep.type === 'chart'" :option="chartOption(rep.data)" :autoresize="true" class="report-chart" />
          <el-table v-else-if="rep.type === 'table' && isTableData(rep.data)" :data="tableRows(rep.data)" size="small" border>
            <el-table-column v-for="(col, i) in tableColumns(rep.data)" :key="i" :prop="String(i)" :label="String(col)" />
          </el-table>
          <div v-else-if="rep.type === 'metrics' && Array.isArray(rep.data)" class="metrics-grid">
            <div v-for="(m, i) in metricItems(rep.data)" :key="i" class="metric-tile">
              <div class="metric-value">{{ m?.value ?? '-' }}<span v-if="m?.unit" class="metric-unit">{{ m.unit }}</span></div>
              <div class="metric-label">{{ m?.label ?? '-' }}</div>
            </div>
          </div>
          <pre v-else class="json-output">{{ formatJson(rep.rawOutput) }}</pre>
        </div>
      </div>
    </el-card>

    <!-- 多 Agent 对话视图 -->
    <el-card shadow="never" class="timeline-card">
      <template #header>
        <div class="card-header-row">
          <span class="card-title">{{ t('workflow.multiAgentProcess', { n: agentLogs.length }) }}</span>
        </div>
      </template>

      <div v-if="agentLogs.length === 0 && !loading" class="empty-tip">{{ t('workflow.noLogs') }}</div>

      <div v-else class="agent-conversation">
        <!-- 用户输入 -->
        <div class="conv-bubble conv-user">
          <div class="bubble-avatar">👤</div>
          <div class="bubble-body">
            <div class="bubble-role">{{ t('workflow.userInput') }}</div>
            <div class="bubble-content-text">{{ formatJson(instance?.input) }}</div>
          </div>
        </div>

        <template v-for="log in agentLogs" :key="log.id">
          <div class="conv-arrow">↓</div>
          <div :class="['conv-bubble', `conv-${log.nodeType}`, { 'conv-error': log.status === 'FAILED' }]">
            <div class="bubble-avatar">{{ nodeIcon(log.nodeType) }}</div>
            <div class="bubble-body">
              <div class="bubble-header">
                <span class="bubble-name">{{ log.nodeName || log.nodeId }}</span>
                <el-tag size="small" type="info">{{ log.nodeType }}</el-tag>
                <span v-if="log.status === 'COMPLETED'" class="bubble-status completed">✓ {{ log.durationMs }}ms</span>
                <span v-else-if="log.status === 'FAILED'" class="bubble-status failed">❌ {{ t('task.failed') }}</span>
                <span v-else class="bubble-status">{{ instanceStatusLabel(log.status) }}</span>
              </div>
              <div v-if="log.output" class="bubble-result">{{ truncateOutput(log.output) }}</div>
              <div v-if="log.errorMessage" class="bubble-error">{{ log.errorMessage }}</div>
            </div>
          </div>
        </template>
      </div>
    </el-card>

    <!-- 原始执行日志（折叠） -->
    <el-card shadow="never" class="timeline-card">
      <template #header>{{ t('workflow.rawLogs') }}</template>

      <div v-if="logs.length === 0 && !loading" class="empty-tip">{{ t('workflow.noLogs') }}</div>

      <el-timeline v-else>
        <el-timeline-item
          v-for="log in logs"
          :key="log.id"
          :type="logStatusType(log.status)"
          :timestamp="formatDate(log.createTime)"
          placement="top"
        >
          <div class="log-node">
            <div class="log-header">
              <el-tag :type="logStatusType(log.status)" size="small">{{ instanceStatusLabel(log.status) }}</el-tag>
              <span class="log-node-id">{{ log.nodeId }}</span>
              <el-tag size="small" type="info">{{ log.nodeType }}</el-tag>
              <span v-if="log.durationMs" class="log-duration">{{ log.durationMs }}ms</span>
            </div>
            <div v-if="log.nodeName" class="log-name">{{ log.nodeName }}</div>
            <div v-if="log.input" class="log-io">
              <span class="io-label">{{ t('task.input') }}：</span>
              <pre class="json-output">{{ formatJson(log.input) }}</pre>
            </div>
            <div v-if="log.output" class="log-io">
              <span class="io-label">{{ t('workflow.outputLabel') }}</span>
              <pre class="json-output">{{ formatJson(log.output) }}</pre>
            </div>
            <div v-if="log.errorMessage" class="error-text">{{ log.errorMessage }}</div>
          </div>
        </el-timeline-item>
      </el-timeline>
    </el-card>
  </div>
</template>

<script setup lang="ts">

defineOptions({ name: 'WorkflowDetail' })
import { ref, computed, onMounted } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { useI18n } from 'vue-i18n'
import { use } from 'echarts/core'
import { CanvasRenderer } from 'echarts/renderers'
import { LineChart, BarChart } from 'echarts/charts'
import { GridComponent, TooltipComponent, LegendComponent } from 'echarts/components'
import VChart from 'vue-echarts'
import PageHeader from '@/components/common/PageHeader.vue'
import { getInstanceLogs, listInstances, type WorkflowInstanceVO, type WorkflowExecutionLogVO } from '@/api/modules/workflow'

use([CanvasRenderer, LineChart, BarChart, GridComponent, TooltipComponent, LegendComponent])

const route = useRoute()
const router = useRouter()
const { t, te } = useI18n()
const instanceId = Number(route.params.id)

/** 详情页没有单个实例的接口：实例信息从分页列表里找，找不到时只有 id（页头各项显示 -） */
const instance = ref<Partial<WorkflowInstanceVO> | null>(null)
const logs = ref<WorkflowExecutionLogVO[]>([])
const loading = ref(false)

const loadData = async () => {
  loading.value = true
  try {
    const logRes = await getInstanceLogs(instanceId)
    logs.value = logRes.data || []

    const instRes = await listInstances({ pageNum: 1, pageSize: 100 })
    instance.value = instRes.data.list.find(i => i.id === instanceId) ?? { id: instanceId }
  } catch {
    // ignore
  } finally {
    loading.value = false
  }
}

const formatDate = (dt?: string) => {
  if (!dt) return '-'
  return dt.replace('T', ' ').substring(0, 19)
}

const formatJson = (str?: string) => {
  if (!str) return '-'
  try { return JSON.stringify(JSON.parse(str), null, 2) } catch { return str }
}

const statusType = (status?: string) => {
  const map: Record<string, string> = {
    COMPLETED: 'success', FAILED: 'danger', RUNNING: 'warning',
    PAUSED: 'info', PENDING: '', CANCELLED: 'info'
  }
  return status ? (map[status] || '') : ''
}

/** 实例 / 节点状态文案：认识的走语言包（workflow.instanceStatus.*），节点日志里的其它状态（如 PLAN）原样显示 */
const instanceStatusLabel = (status: string) => {
  const key = `workflow.instanceStatus.${status}`
  return te(key) ? t(key) : status
}

const logStatusType = (status: string) => {
  const map: Record<string, string> = {
    COMPLETED: 'success', FAILED: 'danger', RUNNING: 'warning',
    SKIPPED: 'info', WAITING: 'info'
  }
  return map[status] || ''
}

const agentLogs = computed(() => logs.value.filter(l => l.output || l.errorMessage || l.nodeType === 'agent'))

// ==================== 审批投影 / 阶段进度 / 报告面板（v3.14 批次 3.3） ====================

/** REPORT 行 output 里的数据 JSON（artifact.report 发布）：按类型有三种形态 */
interface ChartReportData {
  labels?: unknown[]
  series?: Array<{ name?: unknown; values?: unknown[] }>
}
interface TableReportData {
  columns?: unknown[]
  rows?: unknown[][]
}
interface MetricItem {
  label?: unknown
  value?: unknown
  unit?: unknown
}
type ReportData = ChartReportData | TableReportData | MetricItem[] | null

interface ReportRow {
  id?: number
  nodeId?: string
  nodeName?: string
  type: string
  data: ReportData
  rawOutput?: string
}

const isPlainObject = (value: unknown): value is Record<string, unknown> =>
  typeof value === 'object' && value !== null && !Array.isArray(value)

/** output 是节点写出的 JSON：不是对象 / 数组（或根本不是 JSON）就按"没有数据"处理 */
function parseReportData(output?: string | null): ReportData {
  try {
    const parsed: unknown = JSON.parse(output || 'null')
    return isPlainObject(parsed) || Array.isArray(parsed) ? (parsed as ReportData) : null
  } catch {
    return null
  }
}

const isTableData = (data: ReportData): data is TableReportData => isPlainObject(data) && Array.isArray(data.columns)
const tableColumns = (data: ReportData): unknown[] => (isTableData(data) ? data.columns ?? [] : [])
const metricItems = (data: ReportData): MetricItem[] => (Array.isArray(data) ? (data as MetricItem[]) : [])

/** PLAN 行（autonomy 节点启动时的静态计划投影） */
const planRows = computed(() => logs.value.filter(l => l.status === 'PLAN'))

const parsePlan = (row: WorkflowExecutionLogVO): { stages: string[]; agents: string[] } => {
  try {
    const parsed = JSON.parse(row.output || '{}')
    return { stages: Array.isArray(parsed.stages) ? parsed.stages : [], agents: Array.isArray(parsed.agents) ? parsed.agents : [] }
  } catch {
    return { stages: [], agents: [] }
  }
}

const planStages = (row: WorkflowExecutionLogVO) => parsePlan(row).stages
const planAgents = (row: WorkflowExecutionLogVO) => parsePlan(row).agents

/** 计划步骤点亮进度：该节点已产出的 PHASE 行数（阶段声明到达即点亮） */
const reachedStageIndex = (planRow: WorkflowExecutionLogVO) => {
  return logs.value.filter(l => l.status === 'PHASE' && l.nodeId === planRow.nodeId).length
}

/** PHASE 行（phase(title) 钩子回放） */
const phaseRows = computed(() => logs.value.filter(l => l.status === 'PHASE'))

/** REPORT 行：状态格式 REPORT:{type}#{seq}，output 为数据 JSON */
const reportRows = computed<ReportRow[]>(() =>
  logs.value
    .filter(l => (l.status || '').startsWith('REPORT:'))
    .map(l => {
      const type = (l.status || '').split('#')[0].split(':')[1] || 'table'
      return { id: l.id, nodeId: l.nodeId, nodeName: l.nodeName, type, data: parseReportData(l.output), rawOutput: l.output }
    })
)

const cap = (s: string) => (s ? s.charAt(0).toUpperCase() + s.slice(1) : '')

const chartOption = (data: ReportData) => {
  const chart: ChartReportData = isPlainObject(data) ? (data as ChartReportData) : {}
  const labels = Array.isArray(chart.labels) ? chart.labels : []
  const series = Array.isArray(chart.series) ? chart.series : []
  return {
    tooltip: { trigger: 'axis' },
    legend: { top: 0 },
    grid: { left: 40, right: 16, top: 32, bottom: 24 },
    xAxis: { type: 'category', data: labels },
    yAxis: { type: 'value' },
    series: series.map(s => ({
      name: s?.name ?? '',
      type: 'bar',
      data: Array.isArray(s?.values) ? s.values : []
    }))
  }
}

/** 表格的行：每行是数组时按下标当列（"0"、"1"…），不是数组时整行放进第 0 列 */
const tableRows = (data: ReportData): Record<string, unknown>[] => {
  const table: TableReportData = isPlainObject(data) ? (data as TableReportData) : {}
  if (!Array.isArray(table.rows)) return []
  return table.rows.map((r: unknown[]) => Object.fromEntries((Array.isArray(r) ? r : [r]).map((v, i) => [String(i), v])))
}

const truncateOutput = (text: string): string => {
  if (!text) return ''
  const cleaned = text.replace(/^"|"$/g, '').replace(/\\n/g, '\n')
  return cleaned.length > 300 ? cleaned.substring(0, 300) + '...' : cleaned
}

const nodeIcon = (nodeType?: string): string => {
  const icons: Record<string, string> = {
    agent: '🤖', condition: '🔀', parallel: '⚡', loop: '🔁', transform: '🔄', human: '✋'
  }
  return nodeType ? (icons[nodeType] || '📦') : '📦'
}

onMounted(loadData)
</script>

<style scoped>
.workflow-detail-page { padding: 0; }
.overview-card { margin-bottom: 12px; }
.timeline-card { margin-bottom: 12px; }

.card-title {
  font-weight: 600;
  font-size: 15px;
}

.empty-tip {
  text-align: center;
  padding: 40px;
  color: var(--el-text-color-placeholder);
}

.json-output {
  font-family: Consolas, Monaco, monospace;
  font-size: 12px;
  max-height: 200px;
  overflow-y: auto;
  margin: 0;
  white-space: pre-wrap;
  word-break: break-word;
}

.error-text {
  color: var(--el-color-danger);
  font-size: 13px;
}

.card-header-row {
  display: flex;
  align-items: center;
}

/* 多 Agent 对话气泡 */
.agent-conversation {
  max-height: 600px;
  overflow-y: auto;
  padding: 4px;
}

.conv-bubble {
  display: flex;
  gap: 10px;
  padding: 10px;
  border-radius: 8px;
  background: var(--el-fill-color-light);
  border: 1px solid var(--el-border-color-lighter);
}
.conv-bubble.conv-agent { border-left: 3px solid var(--el-color-primary); }
.conv-bubble.conv-condition { border-left: 3px solid var(--el-color-warning); }
.conv-bubble.conv-parallel { border-left: 3px solid var(--el-color-success); }
.conv-bubble.conv-user { border-left: 3px solid var(--el-color-info); }
.conv-bubble.conv-error { border-left: 3px solid var(--el-color-danger); }

.bubble-avatar {
  width: 32px; height: 32px; border-radius: 50%;
  display: flex; align-items: center; justify-content: center;
  font-size: 18px; flex-shrink: 0; background: var(--el-fill-color);
}

.bubble-body {
  flex: 1;
  min-width: 0;
}

.bubble-header {
  display: flex; align-items: center; gap: 6px; margin-bottom: 4px; flex-wrap: wrap;
}

.bubble-name {
  font-weight: 600;
  font-size: 14px;
}

.bubble-role {
  font-size: 12px;
  color: var(--el-text-color-secondary);
  margin-bottom: 4px;
}

.bubble-status {
  font-size: 12px;
  margin-left: auto;
}
.bubble-status.completed { color: var(--el-color-success); }
.bubble-status.failed { color: var(--el-color-danger); }

.bubble-content-text {
  font-size: 12px; line-height: 1.6; white-space: pre-wrap; word-break: break-word;
  font-family: Consolas, Monaco, monospace; max-height: 100px; overflow-y: auto;
}

.bubble-result {
  font-size: 12px; line-height: 1.6; color: var(--el-text-color-regular);
  white-space: pre-wrap; word-break: break-word;
  background: var(--el-fill-color); padding: 8px; border-radius: 4px;
  max-height: 120px; overflow-y: auto;
  font-family: Consolas, Monaco, monospace;
}

.bubble-error {
  color: var(--el-color-danger);
  font-size: 12px;
  margin-top: 4px;
}

.conv-arrow {
  text-align: center;
  color: var(--el-text-color-placeholder);
  font-size: 16px;
  padding: 4px 0;
}

/* 执行计划投影 / 报告面板（v3.14 批次 3.3） */
.plan-block { margin-bottom: 12px; }
.plan-block:last-child { margin-bottom: 0; }
.plan-steps { margin-bottom: 8px; }

.plan-agents {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 6px;
}

.plan-agent-tag {
  max-width: 320px;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.report-grid {
  display: grid;
  grid-template-columns: repeat(auto-fill, minmax(380px, 1fr));
  gap: 12px;
}

.report-item {
  border: 1px solid var(--el-border-color-lighter);
  border-radius: 8px;
  padding: 10px;
  background: var(--el-fill-color-light);
}

.report-header {
  display: flex; align-items: center; gap: 8px; margin-bottom: 8px;
}

.report-title { font-weight: 600; font-size: 14px; flex: 1; min-width: 0;
  overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }

.report-chart {
  height: 220px;
  width: 100%;
}

.metrics-grid {
  display: grid;
  grid-template-columns: repeat(auto-fill, minmax(120px, 1fr));
  gap: 8px;
}

.metric-tile {
  padding: 12px 8px; text-align: center; border-radius: 6px;
  background: var(--el-fill-color);
}

.metric-value {
  font-size: 20px;
  font-weight: 700;
  color: var(--el-color-primary);
}

.metric-unit {
  font-size: 12px;
  margin-left: 2px;
  color: var(--el-text-color-secondary);
}

.metric-label {
  font-size: 12px;
  color: var(--el-text-color-secondary);
  margin-top: 4px;
}

.log-node {
  .log-header {
    display: flex;
    align-items: center;
    gap: 8px;
    margin-bottom: 4px;
  }

  .log-node-id {
    font-weight: 600;
    font-size: 14px;
  }

  .log-duration {
    font-size: 12px;
    color: var(--el-text-color-secondary);
  }

  .log-name {
    font-size: 13px;
    color: var(--el-text-color-secondary);
    margin-bottom: 4px;
  }
  .log-io { margin-top: 4px; }

  .io-label {
    font-size: 12px;
    color: var(--el-text-color-placeholder);
  }
}

@media (max-width: 768px) {
  :deep(.el-col) {
    max-width: 100%;
    flex: 0 0 100%;
  }

  :deep(.el-form--inline .el-form-item) {
    display: block;
    margin-right: 0;
  }

  :deep(.el-table) {
    font-size: 12px;
  }
}
</style>
