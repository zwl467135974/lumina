<template>
  <div class="cost-page">
    <PageHeader :title="t('cost.title')" :description="t('cost.description')">
      <el-radio-group v-model="days" class="cost-page__range" :aria-label="t('cost.range')" @change="loadAll">
        <el-radio-button :value="7">{{ t('cost.days7') }}</el-radio-button>
        <el-radio-button :value="30">{{ t('cost.days30') }}</el-radio-button>
        <el-radio-button :value="90">{{ t('cost.days90') }}</el-radio-button>
        <el-radio-button :value="365">{{ t('cost.days365') }}</el-radio-button>
      </el-radio-group>
    </PageHeader>

    <div v-loading="loading" class="cost-page__body">
      <!-- 概况 -->
      <el-row :gutter="16">
        <el-col :xs="12" :sm="6">
          <LumStatCard
            :label="t('cost.totalCost')"
            :value="summary ? `¥ ${money(summary.totalCost)}` : '-'"
            :suffix="summary?.currency ?? 'CNY'"
            icon="Coin"
            color="primary"
          />
        </el-col>
        <el-col :xs="12" :sm="6">
          <LumStatCard :label="t('cost.modelCalls')" :value="count(summary?.modelCalls)" icon="ChatDotRound" color="info" />
        </el-col>
        <el-col :xs="12" :sm="6">
          <LumStatCard :label="t('cost.executions')" :value="count(summary?.traceCount)" icon="Histogram" color="success" />
        </el-col>
        <el-col :xs="12" :sm="6">
          <LumStatCard :label="t('cost.toolCalls')" :value="count(summary?.toolCalls)" icon="Tools" color="warning" />
        </el-col>
      </el-row>

      <p v-if="summary" class="cost-page__tokens" data-testid="token-breakdown">
        <span class="cost-page__tokens-total">{{ t('cost.totalTokens') }} {{ count(summary.totalTokens) }}</span>
        <span>{{ t('cost.inputTokens') }} {{ count(summary.totalPromptTokens) }}</span>
        <span>{{ t('cost.outputTokens') }} {{ count(summary.totalCompletionTokens) }}</span>
        <span>{{ t('cost.cachedTokens') }} {{ count(summary.cachedTokens) }}</span>
      </p>

      <!-- 没有按模型定价的调用：费用只是粗估，要让看的人知道 -->
      <el-alert
        v-if="summary && unpricedCalls > 0"
        type="warning"
        show-icon
        :closable="false"
        class="cost-page__alert"
        data-testid="unpriced-alert"
        :title="t('cost.unpriced.title', { count: unpricedCalls })"
      >
        <p class="cost-page__alert-line">
          <span v-if="summary.fallbackPricedCalls > 0">{{ t('cost.unpriced.fallback', { count: summary.fallbackPricedCalls }) }}</span>
          <span v-if="summary.defaultPricedCalls > 0">{{ t('cost.unpriced.default', { count: summary.defaultPricedCalls }) }}</span>
        </p>
        <p class="cost-page__alert-line">{{ t('cost.unpriced.hint') }}</p>
      </el-alert>

      <p v-if="ledgerSince" class="cost-page__since" data-testid="ledger-since">
        {{ t('cost.ledgerSince', { date: ledgerSince }) }}
      </p>

      <!-- 费用构成：主 Agent / 子 Agent / 内部 LLM 调用 / 升级前的异步任务 -->
      <el-card shadow="never" class="cost-page__card" data-testid="composition">
        <template #header>{{ t('cost.composition') }}</template>
        <template v-if="composition.length > 0">
          <div
            class="cost-page__composition-bar"
            role="img"
            :aria-label="composition.map(part => `${actorTypeLabel(part.key)} ${percentText(part.percent)}`).join(', ')"
          >
            <span
              v-for="part in composition"
              :key="part.key"
              class="cost-page__composition-segment"
              :style="{ width: `${Math.max(part.percent ?? 0, 0.75)}%`, background: ACTOR_COLORS[part.key] }"
            />
          </div>
          <ul class="cost-page__legend">
            <li v-for="part in composition" :key="part.key" class="cost-page__legend-item">
              <span class="cost-page__dot" :style="{ background: ACTOR_COLORS[part.key] }" aria-hidden="true" />
              <span class="cost-page__legend-name">{{ actorTypeLabel(part.key) }}</span>
              <span class="cost-page__legend-meta">{{ count(part.calls) }} {{ t('cost.col.calls') }}</span>
              <span class="cost-page__legend-cost">¥ {{ money(part.cost) }}</span>
              <span class="cost-page__legend-percent">{{ percentText(part.percent) }}%</span>
            </li>
          </ul>
        </template>
        <el-empty v-else :description="t('common.noData')" :image-size="60" />
      </el-card>

      <!-- 成本归因 -->
      <el-card shadow="never" class="cost-page__card" data-testid="attribution">
        <template #header>
          <div class="cost-page__card-header">
            <span>{{ t('cost.attribution') }}</span>
            <el-radio-group v-model="dimension" size="small" :aria-label="t('cost.attribution')">
              <el-radio-button value="agent">{{ t('cost.dimension.agent') }}</el-radio-button>
              <el-radio-button value="conversation">{{ t('cost.dimension.conversation') }}</el-radio-button>
              <el-radio-button value="subAgent">{{ t('cost.dimension.subAgent') }}</el-radio-button>
              <el-radio-button value="model">{{ t('cost.dimension.model') }}</el-radio-button>
              <el-radio-button value="tool">{{ t('cost.dimension.tool') }}</el-radio-button>
            </el-radio-group>
          </div>
        </template>
        <p class="cost-page__hint">{{ t('cost.attributionHint', { limit: ATTRIBUTION_LIMIT }) }}</p>
        <p v-if="dimension === 'tool'" class="cost-page__hint">{{ t('cost.toolHint') }}</p>

        <el-table v-if="buckets && buckets.length > 0" :data="buckets" stripe>
          <el-table-column :label="t('cost.col.name')" min-width="200">
            <template #default="{ row }">
              <div class="cost-page__name" :class="{ 'cost-page__name--mono': dimension === 'conversation' || dimension === 'tool' }" :title="row.name || row.key">
                {{ bucketLabel(row) }}
              </div>
              <div v-if="bucketDetail(row)" class="cost-page__name-detail">{{ bucketDetail(row) }}</div>
            </template>
          </el-table-column>
          <el-table-column :label="t('cost.col.calls')" width="90">
            <template #default="{ row }">
              <span>{{ count(row.calls) }}</span>
              <el-text v-if="row.failures > 0" type="danger" size="small" class="cost-page__failures">
                （{{ t('cost.col.failures') }} {{ count(row.failures) }}）
              </el-text>
            </template>
          </el-table-column>
          <template v-if="dimension === 'tool'">
            <el-table-column :label="t('cost.col.inputChars')" width="110">
              <template #default="{ row }">{{ count(row.inputChars) }}</template>
            </el-table-column>
            <el-table-column :label="t('cost.col.resultChars')" width="110">
              <template #default="{ row }">{{ count(row.resultChars) }}</template>
            </el-table-column>
            <el-table-column :label="t('cost.col.estTokens')" width="170">
              <template #default="{ row }">
                <span class="cost-page__est" :title="t('cost.toolHint')">≈ {{ count(row.estTokens) }}</span>
              </template>
            </el-table-column>
          </template>
          <template v-else>
            <el-table-column :label="t('cost.col.tokens')" width="180">
              <template #default="{ row }">
                <span>{{ count(row.inputTokens) }} / {{ count(row.outputTokens) }}</span>
                <div v-if="row.cachedTokens > 0" class="cost-page__name-detail">
                  {{ t('cost.cachedTokens') }} {{ count(row.cachedTokens) }}
                </div>
              </template>
            </el-table-column>
            <el-table-column :label="t('cost.col.cost')" width="130">
              <template #default="{ row }">¥ {{ money(row.cost) }}</template>
            </el-table-column>
            <el-table-column :label="t('cost.col.share')" width="170">
              <template #default="{ row }">
                <div class="cost-page__share">
                  <span class="cost-page__share-track" aria-hidden="true">
                    <span class="cost-page__share-fill" :style="{ width: `${Math.min(Math.max(row.percent, 0), 100)}%` }" />
                  </span>
                  <span>{{ percentText(row.percent) }}%</span>
                </div>
              </template>
            </el-table-column>
          </template>
          <el-table-column :label="t('cost.col.duration')" width="84">
            <template #default="{ row }">{{ formatDuration(row.durationMs) }}</template>
          </el-table-column>
          <el-table-column :label="t('cost.col.lastActive')" width="146">
            <template #default="{ row }">{{ row.lastActiveAt ? formatDate(row.lastActiveAt, 'YYYY-MM-DD HH:mm') : '-' }}</template>
          </el-table-column>
        </el-table>
        <el-empty v-else-if="!loading" :description="t('common.noData')" :image-size="60" />
      </el-card>

      <!-- 趋势 -->
      <el-card shadow="never" class="cost-page__card">
        <template #header>{{ t('cost.trend') }}</template>
        <div v-loading="trendLoading" class="cost-page__chart">
          <v-chart v-if="trendOption" :option="trendOption" autoresize style="height: 320px" />
          <el-empty v-else :description="t('common.noData')" :image-size="60" />
        </div>
      </el-card>
    </div>
  </div>
</template>

<script setup lang="ts">
defineOptions({ name: 'CostDashboard' })
import { ref, computed, onMounted } from 'vue'
import { useI18n } from 'vue-i18n'
import { use } from 'echarts/core'
import { CanvasRenderer } from 'echarts/renderers'
import { LineChart, BarChart } from 'echarts/charts'
import { GridComponent, TooltipComponent, LegendComponent } from 'echarts/components'
import VChart from 'vue-echarts'
import PageHeader from '@/components/common/PageHeader.vue'
import LumStatCard from '@/components/common/LumStatCard.vue'
import { useAppStore } from '@/stores'
import {
  getCostSummary,
  getCostTrend,
  getCostAttribution,
  type CostSummary,
  type CostTrendPoint,
  type CostAttribution,
  type CostBucket,
  type CostDimension
} from '@/api/modules/cost'
import { formatDate, formatNumber, formatDuration } from '@/utils/format'

use([CanvasRenderer, LineChart, BarChart, GridComponent, TooltipComponent, LegendComponent])

const { t, te } = useI18n()
const appStore = useAppStore()

/** 每个维度取前几项（后端上限 100） */
const ATTRIBUTION_LIMIT = 10

/** 费用构成的颜色：按执行者类型固定，亮暗两套主题都用设计系统的 token */
const ACTOR_COLORS: Record<string, string> = {
  MAIN: 'var(--lumina-primary)',
  SUB_AGENT: 'var(--lumina-info)',
  INTERNAL_LLM: 'var(--lumina-warning)',
  TASK_BACKFILL: 'var(--lumina-text-muted)'
}

const loading = ref(false)
const trendLoading = ref(false)
const days = ref(30)
const dimension = ref<CostDimension>('agent')
const summary = ref<CostSummary | null>(null)
const attribution = ref<CostAttribution | null>(null)
const trendData = ref<CostTrendPoint[]>([])

// 没取到数据时显示 "-"，不显示成 0
const count = (value: number | null | undefined): string => (value == null ? '-' : formatNumber(value))
const money = (value: number | null | undefined): string =>
  value == null ? '-' : Number(value).toLocaleString('en-US', { minimumFractionDigits: 4, maximumFractionDigits: 4 })
const percentText = (value: number | null | undefined): string => (value == null ? '-' : Number(value).toFixed(1))

/** 没有按模型定价的调用数（内置价 + 兜底价） */
const unpricedCalls = computed(() => (summary.value?.fallbackPricedCalls ?? 0) + (summary.value?.defaultPricedCalls ?? 0))

/** 账本从哪天开始有逐笔明细 */
const ledgerSince = computed(() => attribution.value?.ledgerSince ?? null)

const actorTypeLabel = (type: string): string => {
  const key = `cost.actorType.${type}`
  // 执行者类型是后端的枚举：没有文案时原样显示类型码，不显示成 key
  return te(key) ? t(key) : type
}

const composition = computed<CostBucket[]>(() => (attribution.value?.byActorType ?? []).filter(part => (part.cost ?? 0) > 0))

const buckets = computed<CostBucket[] | null>(() => {
  const data = attribution.value
  if (!data) return null
  switch (dimension.value) {
    case 'conversation': return data.byConversation ?? []
    case 'subAgent': return data.bySubAgent ?? []
    case 'model': return data.byModel ?? []
    case 'tool': return data.byTool ?? []
    default: return data.byAgent ?? []
  }
})

const bucketLabel = (row: CostBucket): string => {
  if (dimension.value === 'conversation') {
    // 没有归属会话的执行（触发器、OpenAI 兼容入口…）归到一项，不显示成空白
    return row.key === '' ? t('cost.noConversation') : shortUuid(row.key)
  }
  if (dimension.value === 'model') {
    // 协议与模型都是 default = 调用没记下模型（升级前回填的任务里就有这种）：不把 "default" 当成模型名给人看
    if (row.name === 'default' && row.detail === 'default') return t('cost.unknownModel')
    return row.name || t('cost.unknownModel')
  }
  return row.name || row.key || '-'
}

const bucketDetail = (row: CostBucket): string => {
  if (dimension.value === 'agent') return row.key ? `ID ${row.key}` : ''
  if (dimension.value === 'subAgent') return row.detail ? `${t('cost.col.parentAgent')}：${row.detail}` : ''
  if (dimension.value === 'model') return row.name === 'default' && row.detail === 'default' ? '' : row.detail || ''
  return ''
}

/** 会话 UUID 只露头尾，完整的放在 title 里 */
const shortUuid = (value: string): string => (value.length > 16 ? `${value.slice(0, 8)}…${value.slice(-4)}` : value)

/** 画布不认 CSS 变量：从根元素上把设计系统的颜色读出来给 ECharts；读不到就不指定，用图表默认色 */
const cssColor = (name: string): string | undefined => {
  if (typeof window === 'undefined') return undefined
  const value = getComputedStyle(document.documentElement).getPropertyValue(name).trim()
  return value || undefined
}

const trendOption = computed(() => {
  if (trendData.value.length === 0) return null
  // 轴与文字的颜色随主题变：依赖 theme，切主题时重算
  const dark = appStore.theme === 'dark'
  const textColor = cssColor('--lumina-text-secondary')
  const lineColor = cssColor('--lumina-border-light')

  const dates = trendData.value.map(d => d.date)
  const tokens = trendData.value.map(d => d.totalTokens)
  const costs = trendData.value.map(d => d.cost)
  const calls = trendData.value.map(d => d.modelCalls)

  return {
    tooltip: {
      trigger: 'axis',
      axisPointer: { type: 'cross' }
    },
    legend: {
      data: [t('cost.legend.tokens'), t('cost.legend.cost'), t('cost.legend.calls')],
      top: 0,
      textStyle: { color: textColor }
    },
    grid: {
      left: '3%',
      right: '4%',
      bottom: '3%',
      containLabel: true
    },
    xAxis: {
      type: 'category',
      data: dates,
      axisLabel: { rotate: dates.length > 15 ? 45 : 0, color: textColor },
      axisLine: { lineStyle: { color: lineColor } }
    },
    yAxis: [
      {
        type: 'value',
        name: 'Token',
        position: 'left',
        axisLabel: { color: textColor },
        splitLine: { lineStyle: { color: lineColor } }
      },
      {
        type: 'value',
        name: t('cost.legend.cost'),
        position: 'right',
        axisLabel: { color: textColor },
        splitLine: { show: false }
      }
    ],
    series: [
      {
        name: t('cost.legend.tokens'),
        type: 'bar',
        data: tokens,
        itemStyle: { color: cssColor('--lumina-primary') },
        barMaxWidth: 30
      },
      {
        name: t('cost.legend.cost'),
        type: 'line',
        yAxisIndex: 1,
        data: costs,
        smooth: true,
        itemStyle: { color: cssColor('--lumina-success') },
        lineStyle: { width: 2 },
        areaStyle: { opacity: dark ? 0.18 : 0.1 }
      },
      {
        name: t('cost.legend.calls'),
        type: 'line',
        data: calls,
        smooth: true,
        itemStyle: { color: cssColor('--lumina-warning') },
        lineStyle: { width: 1, type: 'dashed' }
      }
    ]
  }
})

/** 范围变化时汇总、归因、趋势一起换：三者说的是同一段时间 */
const loadAll = async () => {
  loading.value = true
  trendLoading.value = true
  const requestedDays = days.value
  try {
    const [summaryRes, attributionRes, trendRes] = await Promise.allSettled([
      getCostSummary(requestedDays),
      getCostAttribution(requestedDays, ATTRIBUTION_LIMIT),
      getCostTrend(requestedDays)
    ])
    // 请求期间用户又换了范围：晚到的响应不覆盖新的
    if (requestedDays !== days.value) return
    summary.value = summaryRes.status === 'fulfilled' ? summaryRes.value.data : null
    attribution.value = attributionRes.status === 'fulfilled' ? attributionRes.value.data : null
    trendData.value = trendRes.status === 'fulfilled' ? (trendRes.value.data ?? []) : []
  } finally {
    if (requestedDays === days.value) {
      loading.value = false
      trendLoading.value = false
    }
  }
}

onMounted(loadAll)

defineExpose({
  days,
  dimension,
  summary,
  attribution,
  trendData,
  trendOption,
  buckets,
  composition,
  unpricedCalls,
  ledgerSince,
  loadAll
})
</script>

<style scoped>
.cost-page {
  padding: 0;
}

.cost-page__range {
  margin-left: var(--lumina-spacing-md);
}

.cost-page__body {
  min-height: 160px;
}

.cost-page__tokens {
  display: flex;
  flex-wrap: wrap;
  gap: var(--lumina-spacing-sm) var(--lumina-spacing-lg);
  margin: var(--lumina-spacing-md) 0 0;
  font-size: 13px;
  color: var(--lumina-text-secondary);
}

.cost-page__tokens-total {
  color: var(--lumina-text-regular);
  font-weight: 600;
}

.cost-page__alert {
  margin-top: var(--lumina-spacing-md);
}

.cost-page__alert-line {
  margin: var(--lumina-spacing-xs) 0 0;
  line-height: 1.6;
}

.cost-page__alert-line span + span {
  margin-left: var(--lumina-spacing-md);
}

.cost-page__since {
  margin: var(--lumina-spacing-sm) 0 0;
  font-size: 12px;
  line-height: 1.6;
  color: var(--lumina-text-secondary);
}

.cost-page__card {
  margin-top: var(--lumina-spacing-md);
}

.cost-page__card-header {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: var(--lumina-spacing-md);
  flex-wrap: wrap;
}

.cost-page__hint {
  margin: 0 0 var(--lumina-spacing-md);
  font-size: 12px;
  line-height: 1.6;
  color: var(--lumina-text-secondary);
}

.cost-page__composition-bar {
  display: flex;
  height: 12px;
  overflow: hidden;
  border-radius: var(--lumina-radius-sm);
  background: var(--lumina-bg-elevated);
}

.cost-page__composition-segment + .cost-page__composition-segment {
  margin-left: 2px;
}

.cost-page__legend {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: var(--lumina-spacing-sm) var(--lumina-spacing-xl);
  margin: var(--lumina-spacing-md) 0 0;
  padding: 0;
  list-style: none;
}

.cost-page__legend-item {
  display: grid;
  grid-template-columns: 10px minmax(96px, auto) 1fr auto auto;
  align-items: center;
  gap: var(--lumina-spacing-sm);
  font-size: 13px;
}

.cost-page__dot {
  width: 10px;
  height: 10px;
  border-radius: 50%;
}

.cost-page__legend-name {
  color: var(--lumina-text-regular);
}

.cost-page__legend-meta {
  font-size: 12px;
  color: var(--lumina-text-secondary);
}

.cost-page__legend-cost {
  font-family: var(--lumina-font-mono);
  font-variant-numeric: tabular-nums;
  white-space: nowrap;
}

.cost-page__legend-percent {
  min-width: 56px;
  text-align: right;
  font-variant-numeric: tabular-nums;
  color: var(--lumina-text-secondary);
}

.cost-page__name {
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.cost-page__name--mono {
  font-family: var(--lumina-font-mono);
  font-size: 12px;
}

.cost-page__name-detail {
  font-size: 12px;
  color: var(--lumina-text-secondary);
  white-space: nowrap;
}

.cost-page__failures {
  white-space: nowrap;
}

.cost-page__est {
  font-variant-numeric: tabular-nums;
}

.cost-page__share {
  display: flex;
  align-items: center;
  gap: var(--lumina-spacing-sm);
  font-variant-numeric: tabular-nums;
  white-space: nowrap;
}

.cost-page__share-track {
  flex: 1 1 auto;
  min-width: 48px;
  height: 6px;
  overflow: hidden;
  border-radius: var(--lumina-radius-sm);
  background: var(--lumina-bg-elevated);
}

.cost-page__share-fill {
  display: block;
  height: 100%;
  border-radius: var(--lumina-radius-sm);
  background: var(--lumina-primary);
}

.cost-page__chart {
  min-height: 320px;
}

@media (max-width: 767px) {
  .cost-page__legend {
    grid-template-columns: minmax(0, 1fr);
  }

  .cost-page :deep(.el-col) {
    margin-bottom: var(--lumina-spacing-sm);
  }
}
</style>
