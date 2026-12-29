<template>
  <div class="lumina-dashboard">
    <!-- Page Header -->
    <PageHeader :title="t('dashboard.title')" :description="t('dashboard.description')" class="dashboard-header" />

    <!-- Stat Cards Row -->
    <div v-loading="statsLoading" class="stat-cards-grid">
      <LumStatCard
        v-for="(stat, idx) in statCards"
        :key="stat.key"
        :label="stat.label"
        :value="stat.value"
        :icon="stat.icon"
        :color="stat.color"
        :clickable="stat.clickable"
        :style="{ animationDelay: `${0.1 + idx * 0.08}s` }"
        @click="stat.clickable && stat.route ? router.push(stat.route) : undefined"
      />
    </div>

    <!-- Content Row: Tasks + Quick Actions -->
    <div class="content-grid">
      <!-- Recent Tasks -->
      <div class="content-card tasks-card">
        <div class="content-card__header">
          <h2 class="content-card__title">{{ t('dashboard.recentTasks') }}</h2>
          <div class="content-card__title-line" />
        </div>

        <el-table
          v-loading="loading"
          :data="recentTasks"
          class="lumina-table"
          :header-cell-class-name="() => 'lumina-table__header'"
          size="small"
        >
          <el-table-column prop="taskUuid" :label="t('dashboard.taskUuid')" width="110">
            <template #default="{ row }">
              <span class="table-uuid">{{ row.taskUuid?.substring(0, 8) }}…</span>
            </template>
          </el-table-column>
          <el-table-column :label="t('dashboard.agent')" width="140" show-overflow-tooltip>
            <template #default="{ row }">{{ row.agentName ?? row.agentId }}</template>
          </el-table-column>
          <el-table-column prop="inputText" :label="t('dashboard.input')" min-width="200" show-overflow-tooltip>
            <template #default="{ row }">{{ row.inputText || '-' }}</template>
          </el-table-column>
          <el-table-column :label="t('dashboard.status')" width="96">
            <template #default="{ row }">
              <span class="status-tag" :class="`status-tag--${taskStatusType(row.status)}`">
                {{ taskStatusLabel(row.status) }}
              </span>
            </template>
          </el-table-column>
          <el-table-column prop="createTime" :label="t('dashboard.time')" width="146">
            <template #default="{ row }">{{ row.createTime ? formatDate(row.createTime, 'YYYY-MM-DD HH:mm') : '-' }}</template>
          </el-table-column>
        </el-table>

        <div v-if="!loading && recentTasks.length === 0" class="empty-state">
          <el-icon :size="40"><Document /></el-icon>
          <span>{{ t('common.noData') }}</span>
        </div>
      </div>

      <!-- Quick Actions -->
      <div class="content-card actions-card">
        <div class="content-card__header">
          <h2 class="content-card__title">{{ t('dashboard.quickActions') }}</h2>
          <div class="content-card__title-line" />
        </div>

        <div class="action-tiles">
          <div class="action-tile" @click="router.push('/agent/create')">
            <div class="action-tile__icon action-tile__icon--primary">
              <el-icon :size="22"><Plus /></el-icon>
            </div>
            <div class="action-tile__text">
              <span class="action-tile__title">{{ t('dashboard.createAgent') }}</span>
              <span class="action-tile__desc">{{ t('dashboard.createAgentDesc') }}</span>
            </div>
          </div>
          <div class="action-tile" @click="router.push('/knowledge')">
            <div class="action-tile__icon action-tile__icon--success">
              <el-icon :size="22"><Upload /></el-icon>
            </div>
            <div class="action-tile__text">
              <span class="action-tile__title">{{ t('dashboard.uploadDoc') }}</span>
              <span class="action-tile__desc">{{ t('dashboard.uploadDocDesc') }}</span>
            </div>
          </div>
          <div class="action-tile" @click="router.push('/evaluation')">
            <div class="action-tile__icon action-tile__icon--accent">
              <el-icon :size="22"><DataAnalysis /></el-icon>
            </div>
            <div class="action-tile__text">
              <span class="action-tile__title">{{ t('dashboard.newEvaluation') }}</span>
              <span class="action-tile__desc">{{ t('dashboard.newEvaluationDesc') }}</span>
            </div>
          </div>
        </div>
      </div>
    </div>
  </div>
</template>

<script setup lang="ts">

defineOptions({ name: 'DashboardOverview' })
import { computed, onMounted, reactive, ref } from 'vue'
import { useRouter } from 'vue-router'
import { useI18n } from 'vue-i18n'
import { Plus, Upload, DataAnalysis, Document } from '@element-plus/icons-vue'
import { getStats, getRecentTasks, type DashboardStats, type RecentTaskVO } from '@/api/dashboard'
import { PageHeader, LumStatCard } from '@/components/common'
import { formatDate } from '@/utils/format'

const { t } = useI18n()
const router = useRouter()
const loading = ref(false)
const statsLoading = ref(false)

const stats = reactive<DashboardStats>({
  agentCount: 0,
  totalTasks: 0,
  totalTokens: 0,
  totalCost: 0,
})

const recentTasks = ref<RecentTaskVO[]>([])

interface StatCard {
  key: string
  color: 'primary' | 'success' | 'info' | 'danger'
  icon: string
  label: string
  value: string | number
  clickable: boolean
  route?: string
}

// Stat card definitions for template rendering
const statCards = computed<StatCard[]>(() => {
  const placeholder = '—'
  const tokens = stats.totalTokens
  return [
    {
      key: 'agents',
      color: 'primary',
      icon: 'Monitor',
      label: t('dashboard.agentCount'),
      value: statsLoading.value ? placeholder : stats.agentCount,
      clickable: true,
      route: '/agent/list',
    },
    {
      key: 'tasks',
      color: 'success',
      icon: 'List',
      label: t('dashboard.totalTasks'),
      value: statsLoading.value ? placeholder : stats.totalTasks,
      clickable: true,
      route: '/agent/tasks',
    },
    {
      key: 'tokens',
      color: 'info',
      icon: 'DataLine',
      label: t('dashboard.totalTokens'),
      value: statsLoading.value ? placeholder : tokens.toLocaleString(),
      clickable: false,
    },
    {
      key: 'cost',
      color: 'danger',
      icon: 'Money',
      label: t('dashboard.totalCost'),
      value: statsLoading.value ? placeholder : `¥ ${(stats.totalCost ?? 0).toFixed(4)}`,
      clickable: false,
    },
  ]
})

// 与任务列表页（views/task）的键一致：接口回的状态是大写的 QUEUED / RUNNING / COMPLETED …
const TASK_STATUS_LABELS: Record<string, string> = {
  QUEUED: 'task.queued',
  RUNNING: 'task.running',
  COMPLETED: 'task.completed',
  FAILED: 'task.failed',
  CANCELLED: 'task.cancelled',
  INTERRUPTED: 'task.interrupted',
}
const TASK_STATUS_TYPES: Record<string, 'info' | 'success' | 'danger' | 'warning'> = {
  QUEUED: 'info',
  RUNNING: 'warning',
  COMPLETED: 'success',
  FAILED: 'danger',
  CANCELLED: 'info',
  INTERRUPTED: 'warning',
}

/** 任务状态文案：认识的状态走语言包，其它的原样显示 */
function taskStatusLabel(status: string): string {
  const key = TASK_STATUS_LABELS[status]
  return key ? t(key) : status
}

function taskStatusType(status: string): 'info' | 'success' | 'danger' | 'warning' {
  return TASK_STATUS_TYPES[status] || 'info'
}

async function loadDashboard() {
  loading.value = true
  statsLoading.value = true
  try {
    const [statsData, tasks] = await Promise.all([getStats(), getRecentTasks()])
    Object.assign(stats, statsData)
    recentTasks.value = tasks
  } catch {
    // keep defaults; user can retry
  } finally {
    loading.value = false
    statsLoading.value = false
  }
}

onMounted(() => {
  loadDashboard()
})
</script>

<style scoped>
/* ================================================================
   Studio Indigo — Dashboard Styles
   ================================================================ */

/* ---- Design Tokens --------------------------------------------------- */
.lumina-dashboard {
  font-family: var(--lumina-font-body);
  color: var(--lumina-text-primary);
  padding: 24px;
  min-height: 100%;
  display: flex;
  flex-direction: column;
  gap: 24px;
}

/* ---- Page Header ----------------------------------------------------- */
.dashboard-header {
  animation: fade-in-up 0.5s ease both;
}

/* ---- Animations ------------------------------------------------------ */
@keyframes fade-in-up {
  from {
    opacity: 0;
    transform: translateY(16px);
  }

  to {
    opacity: 1;
    transform: translateY(0);
  }
}

/* ---- Stat Cards Grid ------------------------------------------------- */
.stat-cards-grid {
  display: grid;
  grid-template-columns: repeat(4, 1fr);
  gap: 16px;
}

/* ---- Content Grid ---------------------------------------------------- */
.content-grid {
  display: grid;
  grid-template-columns: 2fr 1fr;
  gap: 24px;
  animation: fade-in-up 0.5s ease 0.3s both;
}

/* ---- Shared Content Card --------------------------------------------- */
.content-card {
  background: var(--lumina-bg-card);
  border: 1px solid var(--lumina-border);
  border-radius: 12px;
  padding: 24px;
  overflow: hidden;
}

.content-card__header {
  display: flex;
  align-items: center;
  gap: 12px;
  margin-bottom: 20px;
}

.content-card__title {
  font-family: var(--lumina-font-display);
  font-size: 16px;
  font-weight: 600;
  color: var(--lumina-text-primary);
  margin: 0;
  white-space: nowrap;
}

.content-card__title-line {
  flex: 1;
  height: 1px;
  background: linear-gradient(90deg, var(--lumina-border), transparent);
}

/* ---- Lumina Table ---------------------------------------------------- */
.lumina-table {
  --el-table-bg-color: transparent;
  --el-table-tr-bg-color: transparent;
  --el-table-header-bg-color: rgba(var(--lumina-primary-rgb), 0.06);
  --el-table-row-hover-bg-color: rgba(var(--lumina-primary-rgb), 0.08);
  --el-table-border-color: var(--lumina-border);
  --el-table-text-color: var(--lumina-text-secondary);
  --el-table-header-text-color: var(--lumina-text-muted);
}

.lumina-table :deep(.lumina-table__header) {
  background: rgba(var(--lumina-primary-rgb), 0.06) !important;
}

.lumina-table :deep(.el-table__header-wrapper th) {
  font-family: var(--lumina-font-display);
  font-size: 11px;
  font-weight: 600;
  text-transform: uppercase;
  letter-spacing: 0.06em;
  color: var(--lumina-text-muted);
  border-bottom: 1px solid var(--lumina-border) !important;
  padding: 12px 0;
}

.lumina-table :deep(.el-table__body-wrapper td) {
  font-size: 13px;
  color: var(--lumina-text-secondary);
  border-bottom: 1px solid var(--lumina-border-light) !important;
  padding: 10px 0;
}

.lumina-table :deep(.el-table__body tr:hover > td) {
  background: rgba(var(--lumina-primary-rgb), 0.06) !important;
}

.table-uuid {
  font-family: 'SF Mono', 'Fira Code', monospace;
  font-size: 12px;
  color: var(--lumina-text-muted);
}

/* Custom Status Tags */
.status-tag {
  display: inline-block;
  padding: 2px 10px;
  border-radius: 20px;
  font-size: 11px;
  font-weight: 600;
  letter-spacing: 0.02em;
  line-height: 1.6;
}

.status-tag--success {
  background: rgba(var(--lumina-success-rgb), 0.15);
  color: var(--lumina-success);
}

.status-tag--info {
  background: rgba(var(--lumina-info-rgb), 0.15);
  color: var(--lumina-info);
}

.status-tag--warning {
  background: rgba(var(--lumina-warning-rgb), 0.15);
  color: var(--lumina-warning);
}

.status-tag--danger {
  background: rgba(var(--lumina-danger-rgb), 0.15);
  color: var(--lumina-danger);
}

/* Empty State */
.empty-state {
  display: flex;
  flex-direction: column;
  align-items: center;
  justify-content: center;
  gap: 8px;
  padding: 32px 0;
  color: var(--lumina-text-muted);
  font-size: 13px;
}

/* ---- Action Tiles ---------------------------------------------------- */
.action-tiles {
  display: flex;
  flex-direction: column;
  gap: 12px;
}

.action-tile {
  display: flex;
  align-items: center;
  gap: 14px;
  padding: 16px;
  border-radius: 10px;
  background: linear-gradient(135deg, rgba(var(--lumina-primary-rgb), 0.04), transparent);
  border: 1px solid transparent;
  cursor: pointer;
  transition: background var(--lumina-transition-base),
              border-color var(--lumina-transition-base),
              transform var(--lumina-transition-base);
}

.action-tile:hover {
  background: linear-gradient(135deg, rgba(var(--lumina-primary-rgb), 0.1), rgba(var(--lumina-primary-rgb), 0.02));
  border-color: var(--lumina-primary);
  transform: translateY(-2px);
}

.action-tile__icon {
  width: 44px;
  height: 44px;
  border-radius: 10px;
  display: flex;
  align-items: center;
  justify-content: center;
  flex-shrink: 0;
}

.action-tile__icon--primary {
  background: linear-gradient(135deg, rgba(var(--lumina-primary-rgb), 0.2), rgba(var(--lumina-primary-rgb), 0.08));
  color: var(--lumina-primary-light);
}

.action-tile__icon--success {
  background: linear-gradient(135deg, rgba(var(--lumina-success-rgb), 0.2), rgba(var(--lumina-success-rgb), 0.08));
  color: var(--lumina-success-light);
}

.action-tile__icon--accent {
  background: linear-gradient(135deg, rgba(var(--lumina-warning-rgb), 0.2), rgba(var(--lumina-warning-rgb), 0.08));
  color: var(--lumina-accent-light);
}

.action-tile__text {
  display: flex;
  flex-direction: column;
  gap: 2px;
  min-width: 0;
}

.action-tile__title {
  font-family: var(--lumina-font-display);
  font-size: 14px;
  font-weight: 600;
  color: var(--lumina-text-primary);
}

.action-tile__desc {
  font-size: 12px;
  color: var(--lumina-text-muted);
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
}

/* ---- Loading skeleton overrides -------------------------------------- */
.lumina-table :deep(.el-loading-mask) {
  background-color: var(--lumina-bg-mask);
  backdrop-filter: blur(2px);
}

/* ---- Responsive ------------------------------------------------------ */
@media (max-width: 1200px) {
  .stat-cards-grid {
    grid-template-columns: repeat(2, 1fr);
  }

  .content-grid {
    grid-template-columns: 1fr;
  }
}

@media (max-width: 640px) {
  .lumina-dashboard {
    padding: 16px;
    gap: 16px;
  }

  .stat-cards-grid {
    grid-template-columns: 1fr;
  }

  .stat-card {
    padding: 20px;
  }

  .stat-card__value {
    font-size: 26px;
  }
}
</style>
