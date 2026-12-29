<template>
  <div class="eval-gate-page">
    <PageHeader :title="t('evalGate.title')" :description="t('evalGate.description')" />

    <el-card shadow="never">
      <el-tabs v-model="activeTab">
        <!-- 评测门禁 -->
        <el-tab-pane :label="t('evalGate.tabGates')" name="gates">
          <div class="gate-toolbar">
            <el-button size="small" @click="loadGates">{{ t('common.refresh') }}</el-button>
            <el-button v-permission="'evaluation:create'" type="primary" size="small" @click="openGateForm()">{{ t('evalGate.createGate') }}</el-button>
          </div>
          <el-table v-loading="gatesLoading" :data="gates" size="small" border>
            <el-table-column prop="name" :label="t('evalGate.gateName')" min-width="150" show-overflow-tooltip />
            <el-table-column :label="t('evalGate.dataset')" min-width="140" show-overflow-tooltip>
              <template #default="{ row }">{{ row.datasetName || `#${row.datasetId}` }}</template>
            </el-table-column>
            <el-table-column :label="t('evalGate.agent')" width="90">
              <template #default="{ row }">#{{ row.agentId }}</template>
            </el-table-column>
            <el-table-column :label="t('evalGate.scoringMethod')" width="130">
              <template #default="{ row }">{{ scoringLabel(row.scoringMethod) }}</template>
            </el-table-column>
            <el-table-column :label="t('evalGate.minPassRate')" width="100">
              <template #default="{ row }">{{ percent(row.minPassRate) }}</template>
            </el-table-column>
            <el-table-column :label="t('evalGate.maxRegressed')" width="96">
              <template #default="{ row }">{{ row.maxRegressed }}</template>
            </el-table-column>
            <el-table-column :label="t('evalGate.enabled')" width="84">
              <template #default="{ row }">
                <el-tag size="small" effect="plain" :type="row.enabled ? 'success' : 'info'">
                  {{ row.enabled ? t('evalGate.enabledOn') : t('evalGate.enabledOff') }}
                </el-tag>
              </template>
            </el-table-column>
            <el-table-column :label="t('common.actions')" width="240" fixed="right">
              <template #default="{ row }">
                <el-tooltip :disabled="row.enabled" :content="t('evalGate.disabledHint')" placement="top">
                  <span>
                    <el-button
                      v-permission="'evaluation:run'"
                      link
                      type="primary"
                      :loading="checkingId === row.id"
                      :disabled="!row.enabled"
                      @click="handleCheck(row)"
                    >{{ t('evalGate.check') }}</el-button>
                  </span>
                </el-tooltip>
                <el-button link type="info" @click="openVerdicts(row)">{{ t('evalGate.verdicts') }}</el-button>
                <el-button v-permission="'evaluation:create'" link type="primary" @click="openGateForm(row)">{{ t('common.edit') }}</el-button>
                <el-button v-permission="'evaluation:delete'" link type="danger" @click="handleDeleteGate(row)">{{ t('common.delete') }}</el-button>
              </template>
            </el-table-column>
          </el-table>
          <p v-if="!gatesLoading && gates.length === 0" class="gate-empty-hint">{{ t('evalGate.noGates') }}</p>
        </el-tab-pane>

        <!-- 轨迹抽样评分 -->
        <el-tab-pane :label="t('evalGate.tabTraceScores')" name="traces">
          <el-form :inline="true" class="gate-filter" @submit.prevent="handleSample">
            <el-form-item :label="t('evalGate.agent')">
              <el-select v-model="sampleForm.agentId" clearable :placeholder="t('common.all')" style="width: 200px">
                <el-option v-for="a in agents" :key="a.agentId" :label="`${a.agentName} (#${a.agentId})`" :value="a.agentId" />
              </el-select>
            </el-form-item>
            <el-form-item :label="t('evalGate.sampleLimit')">
              <el-input-number v-model="sampleForm.limit" :min="1" :max="50" controls-position="right" style="width: 100px" />
            </el-form-item>
            <el-form-item>
              <el-checkbox v-model="sampleForm.onlyFailed">{{ t('evalGate.onlyFailed') }}</el-checkbox>
            </el-form-item>
            <el-form-item>
              <el-button v-permission="'evaluation:run'" type="primary" :loading="sampling" @click="handleSample">{{ t('evalGate.sampleAction') }}</el-button>
            </el-form-item>
          </el-form>
          <el-alert
            v-if="sampleResult"
            type="info"
            :closable="false"
            class="gate-sample-alert"
            :title="t('evalGate.sampleSummary', { sampled: sampleResult.sampled, skipped: sampleResult.skipped, failed: sampleResult.failed })"
          />
          <el-form :inline="true" class="gate-filter" @submit.prevent="loadTraceScores">
            <el-form-item :label="t('evalGate.agent')">
              <el-select v-model="traceFilter.agentId" clearable :placeholder="t('common.all')" style="width: 200px" @change="resetTracePage">
                <el-option v-for="a in agents" :key="a.agentId" :label="`${a.agentName} (#${a.agentId})`" :value="a.agentId" />
              </el-select>
            </el-form-item>
            <el-form-item :label="t('evalGate.passedFilter')">
              <el-select v-model="traceFilter.passed" clearable :placeholder="t('common.all')" style="width: 130px" @change="resetTracePage">
                <el-option :label="t('evalGate.passedYes')" :value="true" />
                <el-option :label="t('evalGate.passedNo')" :value="false" />
              </el-select>
            </el-form-item>
            <el-form-item>
              <el-button @click="loadTraceScores">{{ t('common.search') }}</el-button>
            </el-form-item>
          </el-form>
          <el-table v-loading="scoresLoading" :data="traceScores" size="small" border>
            <el-table-column prop="createTime" :label="t('evalGate.scoredAt')" width="146" show-overflow-tooltip />
            <el-table-column :label="t('evalGate.trace')" width="92">
              <template #default="{ row }"><code>{{ row.traceUuid ? row.traceUuid.slice(0, 8) : '-' }}</code></template>
            </el-table-column>
            <el-table-column :label="t('evalGate.agent')" width="110" show-overflow-tooltip>
              <template #default="{ row }">{{ row.agentName || (row.agentId ? `#${row.agentId}` : '-') }}</template>
            </el-table-column>
            <el-table-column :label="t('evaluation.input')" min-width="140" show-overflow-tooltip>
              <template #default="{ row }">{{ row.inputText || '-' }}</template>
            </el-table-column>
            <el-table-column :label="t('evalGate.output')" min-width="140" show-overflow-tooltip>
              <template #default="{ row }">{{ row.outputText || '-' }}</template>
            </el-table-column>
            <el-table-column :label="t('evaluation.score')" width="72">
              <template #default="{ row }">{{ row.score != null ? Number(row.score).toFixed(2) : '-' }}</template>
            </el-table-column>
            <el-table-column :label="t('evalGate.passedFilter')" width="76">
              <template #default="{ row }">
                <el-tag size="small" effect="plain" :type="row.passed ? 'success' : 'danger'">
                  {{ row.passed ? t('evalGate.passedYes') : t('evalGate.passedNo') }}
                </el-tag>
              </template>
            </el-table-column>
            <el-table-column :label="t('evalGate.reason')" min-width="150" show-overflow-tooltip>
              <template #default="{ row }">{{ row.reason || '-' }}</template>
            </el-table-column>
            <el-table-column :label="t('common.actions')" width="90" fixed="right">
              <template #default="{ row }">
                <el-button v-permission="'evaluation:run'" link type="primary" @click="openToDataset(row)">{{ t('evalGate.toDataset') }}</el-button>
              </template>
            </el-table-column>
          </el-table>
          <p v-if="!scoresLoading && traceScores.length === 0" class="gate-empty-hint">{{ t('evalGate.noTraceScores') }}</p>
          <div class="gate-pager">
            <el-pagination
              v-model:current-page="tracePage.pageNum"
              v-model:page-size="tracePage.pageSize"
              :total="tracePage.total"
              :page-sizes="[10, 20, 50]"
              layout="total, sizes, prev, pager, next"
              @current-change="loadTraceScores"
              @size-change="loadTraceScores"
            />
          </div>
        </el-tab-pane>
      </el-tabs>
    </el-card>

    <!-- 门禁表单 -->
    <el-dialog v-model="gateFormVisible" :title="gateForm.id ? t('evalGate.editGate') : t('evalGate.createGate')" width="620px" top="5vh" :close-on-click-modal="false">
      <el-form :model="gateForm" label-width="120px">
        <el-form-item :label="t('evalGate.gateName')" required>
          <el-input v-model="gateForm.name" maxlength="100" show-word-limit :placeholder="t('evalGate.gateNamePlaceholder')" />
        </el-form-item>
        <el-form-item :label="t('evalGate.dataset')" required>
          <el-select v-model="gateForm.datasetId" style="width: 100%" :placeholder="t('evalGate.datasetPlaceholder')">
            <el-option v-for="d in datasets" :key="d.id" :label="`${d.name} (#${d.id})`" :value="d.id" />
          </el-select>
        </el-form-item>
        <el-form-item :label="t('evalGate.agent')" required>
          <el-select v-model="gateForm.agentId" style="width: 100%" :placeholder="t('evalGate.agentPlaceholder')">
            <el-option v-for="a in agents" :key="a.agentId" :label="`${a.agentName} (#${a.agentId})`" :value="a.agentId" />
          </el-select>
        </el-form-item>
        <el-form-item :label="t('evalGate.scoringMethod')" required>
          <el-select v-model="gateForm.scoringMethod" style="width: 100%">
            <el-option :label="t('evaluation.exactMatch')" value="EXACT_MATCH" />
            <el-option :label="t('evaluation.contains')" value="CONTAINS" />
            <el-option :label="t('evaluation.semanticSimilarity')" value="SEMANTIC_SIMILARITY" />
            <el-option :label="t('evaluation.llmJudge')" value="LLM_JUDGE" />
          </el-select>
        </el-form-item>
        <el-form-item :label="t('evalGate.threshold')">
          <el-slider v-model="gateForm.threshold" :min="0" :max="1" :step="0.05" show-input style="max-width: 420px" />
        </el-form-item>
        <el-form-item :label="t('evalGate.minPassRate')" required>
          <el-slider v-model="gateForm.minPassRate" :min="0" :max="1" :step="0.05" show-input style="max-width: 420px" />
        </el-form-item>
        <el-form-item :label="t('evalGate.maxRegressed')">
          <el-input-number v-model="gateForm.maxRegressed" :min="0" :max="1000" controls-position="right" />
          <span class="gate-form-hint">{{ t('evalGate.maxRegressedHint') }}</span>
        </el-form-item>
        <el-form-item :label="t('evalGate.baselineRun')">
          <el-input v-model="gateForm.baselineRunId" clearable :placeholder="t('evalGate.baselineRunPlaceholder')" />
        </el-form-item>
        <el-form-item :label="t('evalGate.enabled')">
          <el-switch v-model="gateForm.enabled" />
        </el-form-item>
        <el-form-item :label="t('evalGate.descriptionLabel')">
          <el-input v-model="gateForm.description" type="textarea" :rows="2" maxlength="500" show-word-limit />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="gateFormVisible = false">{{ t('common.cancel') }}</el-button>
        <el-button type="primary" :loading="gateSaving" @click="submitGate">{{ t('common.confirm') }}</el-button>
      </template>
    </el-dialog>

    <!-- 检查结果 -->
    <el-dialog v-model="checkResultVisible" :title="t('evalGate.checkResult')" width="640px">
      <template v-if="checkResult">
        <el-alert
          :type="checkResult.verdict === 'PASS' ? 'success' : 'error'"
          :closable="false"
          show-icon
          :title="`${checkResult.verdict === 'PASS' ? t('evalGate.pass') : t('evalGate.fail')} · ${checkResult.gateName || ''}`"
          class="gate-sample-alert"
        />
        <el-descriptions :column="2" border size="small">
          <el-descriptions-item :label="t('evaluation.passRate')">{{ percent(checkResult.passRate) }}</el-descriptions-item>
          <el-descriptions-item :label="t('evalGate.avgScore')">{{ checkResult.avgScore != null ? Number(checkResult.avgScore).toFixed(3) : '-' }}</el-descriptions-item>
          <el-descriptions-item :label="t('evalGate.passedCases')">{{ checkResult.passedCases }}/{{ checkResult.totalCases }}</el-descriptions-item>
          <el-descriptions-item :label="t('evalGate.regressedCases')">{{ checkResult.regressedCases }}</el-descriptions-item>
          <el-descriptions-item :label="t('evalGate.run')">{{ checkResult.runId ? `#${checkResult.runId}` : '-' }}</el-descriptions-item>
          <el-descriptions-item :label="t('evalGate.baselineRun')">{{ checkResult.baselineRunId ? `#${checkResult.baselineRunId}` : '-' }}</el-descriptions-item>
        </el-descriptions>
        <el-alert
          v-for="(reason, i) in checkResult.reasons ?? []"
          :key="i"
          :type="checkResult.verdict === 'PASS' ? 'success' : 'warning'"
          :closable="false"
          :title="reason"
          class="gate-reason-alert"
        />
      </template>
      <template #footer>
        <el-button @click="checkResultVisible = false">{{ t('evalGate.close') }}</el-button>
        <el-button v-if="lastCheckedGate" type="primary" @click="openVerdicts(lastCheckedGate)">{{ t('evalGate.verdicts') }}</el-button>
      </template>
    </el-dialog>

    <!-- 门禁历史结论 -->
    <el-dialog v-model="verdictVisible" :title="t('evalGate.verdictsTitle', { name: verdictGate?.name || '' })" width="1080px">
      <el-table v-loading="verdictLoading" :data="verdicts" size="small" border max-height="460">
        <el-table-column prop="createTime" :label="t('evalGate.checkedAt')" width="150" show-overflow-tooltip />
        <el-table-column :label="t('evalGate.verdict')" width="84">
          <template #default="{ row }">
            <el-tag size="small" effect="plain" :type="row.verdict === 'PASS' ? 'success' : 'danger'">
              {{ row.verdict === 'PASS' ? t('evalGate.pass') : t('evalGate.fail') }}
            </el-tag>
          </template>
        </el-table-column>
        <el-table-column :label="t('evaluation.passRate')" width="90">
          <template #default="{ row }">{{ percent(row.passRate) }}</template>
        </el-table-column>
        <el-table-column :label="t('evalGate.avgScore')" width="90">
          <template #default="{ row }">{{ row.avgScore != null ? Number(row.avgScore).toFixed(3) : '-' }}</template>
        </el-table-column>
        <el-table-column :label="t('evalGate.passedCases')" width="90">
          <template #default="{ row }">{{ row.passedCases }}/{{ row.totalCases }}</template>
        </el-table-column>
        <el-table-column prop="regressedCases" :label="t('evalGate.regressedCases')" width="80" />
        <el-table-column :label="t('evalGate.run')" width="90">
          <template #default="{ row }">{{ row.runId ? `#${row.runId}` : '-' }}</template>
        </el-table-column>
        <el-table-column :label="t('evalGate.triggerSource')" width="84">
          <template #default="{ row }">{{ row.triggerSource }}</template>
        </el-table-column>
        <el-table-column :label="t('evalGate.reason')" min-width="180">
          <template #default="{ row }">
            <div v-for="(reason, i) in row.reasons ?? []" :key="i" class="gate-reason-line">{{ reason }}</div>
          </template>
        </el-table-column>
      </el-table>
      <div class="gate-pager">
        <el-pagination
          v-model:current-page="verdictPage.pageNum"
          v-model:page-size="verdictPage.pageSize"
          :total="verdictPage.total"
          layout="total, prev, pager, next"
          @current-change="loadVerdicts"
        />
      </div>
    </el-dialog>

    <!-- 转数据集用例 -->
    <el-dialog v-model="toDatasetVisible" :title="t('evalGate.toDatasetTitle')" width="620px" :close-on-click-modal="false">
      <template v-if="toDatasetRow">
        <el-descriptions :column="1" border size="small">
          <el-descriptions-item :label="t('evaluation.input')">{{ toDatasetRow.inputText || '-' }}</el-descriptions-item>
          <el-descriptions-item :label="t('evalGate.output')">{{ toDatasetRow.outputText || '-' }}</el-descriptions-item>
        </el-descriptions>
        <el-form :model="toDatasetForm" label-width="110px" class="gate-to-dataset-form">
          <el-form-item :label="t('evalGate.dataset')" required>
            <el-select v-model="toDatasetForm.datasetId" style="width: 100%" :placeholder="t('evalGate.datasetPlaceholder')">
              <el-option v-for="d in datasets" :key="d.id" :label="`${d.name} (#${d.id})`" :value="d.id" />
            </el-select>
          </el-form-item>
          <el-form-item :label="t('evalGate.expected')" required>
            <el-input v-model="toDatasetForm.expected" type="textarea" :rows="3" maxlength="4000" show-word-limit :placeholder="t('evalGate.expectedPlaceholder')" />
          </el-form-item>
          <el-form-item :label="t('evaluation.category')">
            <el-input v-model="toDatasetForm.category" maxlength="100" :placeholder="t('evalGate.categoryPlaceholder')" />
          </el-form-item>
        </el-form>
      </template>
      <template #footer>
        <el-button @click="toDatasetVisible = false">{{ t('common.cancel') }}</el-button>
        <el-button type="primary" :loading="toDatasetSaving" @click="submitToDataset">{{ t('common.confirm') }}</el-button>
      </template>
    </el-dialog>
  </div>
</template>

<script setup lang="ts">
defineOptions({ name: 'EvaluationGate' })
import { onMounted, reactive, ref } from 'vue'
import { useI18n } from 'vue-i18n'
import { ElMessage, ElMessageBox } from 'element-plus'
import { PageHeader } from '@/components/common'
import { listAgents } from '@/api/modules/agent'
import type { AgentVO } from '@/types/api'
import {
  checkEvalGate,
  createEvalGate,
  deleteEvalGate,
  listEvalGates,
  listEvalGateVerdicts,
  listEvaluationDatasets,
  listTraceScores,
  sampleTraces,
  traceScoreToDataset,
  updateEvalGate,
  type EvalGate,
  type EvalGateDTO,
  type EvalGateVerdict,
  type EvaluationDataset,
  type ScoringMethod,
  type TraceSampleResult,
  type TraceScore
} from '@/api/modules/evaluation'

const { t } = useI18n()

const activeTab = ref<'gates' | 'traces'>('gates')
const datasets = ref<EvaluationDataset[]>([])
const agents = ref<AgentVO[]>([])

const percent = (value?: number | string | null) => `${((Number(value) || 0) * 100).toFixed(1)}%`
const scoringLabel = (method: string) => {
  const map: Record<string, string> = {
    EXACT_MATCH: t('evaluation.exactMatch'),
    CONTAINS: t('evaluation.contains'),
    SEMANTIC_SIMILARITY: t('evaluation.semanticSimilarity'),
    LLM_JUDGE: t('evaluation.llmJudge')
  }
  return map[method] || method
}

const loadDatasets = async () => {
  try {
    const res = await listEvaluationDatasets()
    datasets.value = res.data || []
  } catch {
    datasets.value = []
  }
}

// ==================== 门禁 ====================
const gates = ref<EvalGate[]>([])
const gatesLoading = ref(false)
const checkingId = ref<number | null>(null)
const checkResult = ref<EvalGateVerdict | null>(null)
const checkResultVisible = ref(false)
const lastCheckedGate = ref<EvalGate | null>(null)

const loadGates = async () => {
  gatesLoading.value = true
  try {
    const res = await listEvalGates()
    gates.value = res.data || []
  } finally {
    gatesLoading.value = false
  }
}

const gateFormVisible = ref(false)
const gateSaving = ref(false)
const gateForm = reactive({
  id: 0,
  name: '',
  datasetId: undefined as number | undefined,
  agentId: undefined as number | undefined,
  scoringMethod: 'CONTAINS' as ScoringMethod,
  threshold: 0.7,
  minPassRate: 0.8,
  maxRegressed: 0,
  baselineRunId: '',
  enabled: true,
  description: ''
})

const openGateForm = (row?: EvalGate) => {
  if (row) {
    Object.assign(gateForm, {
      id: row.id,
      name: row.name,
      datasetId: row.datasetId,
      agentId: row.agentId,
      scoringMethod: row.scoringMethod,
      threshold: Number(row.threshold ?? 0.7),
      minPassRate: Number(row.minPassRate ?? 0.8),
      maxRegressed: row.maxRegressed ?? 0,
      baselineRunId: row.baselineRunId ? String(row.baselineRunId) : '',
      enabled: row.enabled,
      description: row.description || ''
    })
  } else {
    Object.assign(gateForm, {
      id: 0, name: '', datasetId: undefined, agentId: undefined, scoringMethod: 'CONTAINS',
      threshold: 0.7, minPassRate: 0.8, maxRegressed: 0, baselineRunId: '', enabled: true, description: ''
    })
  }
  gateFormVisible.value = true
}

const submitGate = async () => {
  if (!gateForm.name.trim() || !gateForm.datasetId || !gateForm.agentId) {
    ElMessage.warning(t('evalGate.required'))
    return
  }
  let baselineRunId: number | null = null
  if (gateForm.baselineRunId.trim()) {
    const parsed = Number(gateForm.baselineRunId.trim())
    if (!Number.isInteger(parsed) || parsed <= 0) {
      ElMessage.warning(t('evalGate.baselineRunInvalid'))
      return
    }
    baselineRunId = parsed
  }
  const dto: EvalGateDTO = {
    name: gateForm.name.trim(),
    datasetId: gateForm.datasetId,
    agentId: gateForm.agentId,
    scoringMethod: gateForm.scoringMethod,
    threshold: gateForm.threshold,
    minPassRate: gateForm.minPassRate,
    baselineRunId,
    maxRegressed: gateForm.maxRegressed,
    enabled: gateForm.enabled,
    description: gateForm.description || null
  }
  gateSaving.value = true
  try {
    if (gateForm.id) {
      await updateEvalGate(gateForm.id, dto)
    } else {
      await createEvalGate(dto)
    }
    ElMessage.success(t('common.success'))
    gateFormVisible.value = false
    loadGates()
  } catch {
    // 失败原因由请求拦截器统一提示
  } finally {
    gateSaving.value = false
  }
}

const handleDeleteGate = async (row: EvalGate) => {
  await ElMessageBox.confirm(t('evalGate.deleteConfirm', { name: row.name }), t('common.tip'), { type: 'warning' })
  await deleteEvalGate(row.id)
  ElMessage.success(t('common.success'))
  loadGates()
}

const handleCheck = async (row: EvalGate) => {
  checkingId.value = row.id
  try {
    const res = await checkEvalGate(row.id, 'MANUAL')
    checkResult.value = res.data
    lastCheckedGate.value = row
    checkResultVisible.value = true
  } catch {
    // 失败原因由请求拦截器统一提示
  } finally {
    checkingId.value = null
  }
}

// 历史结论
const verdictVisible = ref(false)
const verdictLoading = ref(false)
const verdictGate = ref<EvalGate | null>(null)
const verdicts = ref<EvalGateVerdict[]>([])
const verdictPage = reactive({ pageNum: 1, pageSize: 10, total: 0 })

const openVerdicts = (row: EvalGate) => {
  verdictGate.value = row
  verdictPage.pageNum = 1
  verdictVisible.value = true
  loadVerdicts()
}

const loadVerdicts = async () => {
  if (!verdictGate.value) return
  verdictLoading.value = true
  try {
    const res = await listEvalGateVerdicts(verdictGate.value.id, {
      pageNum: verdictPage.pageNum,
      pageSize: verdictPage.pageSize
    })
    verdicts.value = res.data.list || []
    verdictPage.total = res.data.total || 0
  } finally {
    verdictLoading.value = false
  }
}

// ==================== 轨迹抽样评分 ====================
const sampling = ref(false)
const sampleResult = ref<TraceSampleResult | null>(null)
const sampleForm = reactive({
  agentId: undefined as number | undefined,
  limit: 5,
  onlyFailed: false
})

const handleSample = async () => {
  sampling.value = true
  try {
    const res = await sampleTraces({
      agentId: sampleForm.agentId || undefined,
      limit: sampleForm.limit,
      onlyFailed: sampleForm.onlyFailed
    })
    sampleResult.value = res.data
    if (res.data.sampled > 0) {
      ElMessage.success(t('evalGate.sampleDone', { sampled: res.data.sampled }))
    } else {
      ElMessage.info(t('evalGate.sampleEmpty'))
    }
    resetTracePage()
    loadTraceScores()
  } catch {
    // 失败原因由请求拦截器统一提示
  } finally {
    sampling.value = false
  }
}

const traceScores = ref<TraceScore[]>([])
const scoresLoading = ref(false)
const traceFilter = reactive<{ agentId: number | undefined; passed: boolean | '' | undefined }>({
  agentId: undefined,
  passed: ''
})
const tracePage = reactive({ pageNum: 1, pageSize: 10, total: 0 })

const resetTracePage = () => {
  tracePage.pageNum = 1
}

const loadTraceScores = async () => {
  scoresLoading.value = true
  try {
    const res = await listTraceScores({
      agentId: traceFilter.agentId || undefined,
      passed: traceFilter.passed === '' || traceFilter.passed === undefined ? undefined : traceFilter.passed,
      pageNum: tracePage.pageNum,
      pageSize: tracePage.pageSize
    })
    traceScores.value = res.data.list || []
    tracePage.total = res.data.total || 0
  } finally {
    scoresLoading.value = false
  }
}

// 转数据集用例
const toDatasetVisible = ref(false)
const toDatasetSaving = ref(false)
const toDatasetRow = ref<TraceScore | null>(null)
const toDatasetForm = reactive({
  datasetId: undefined as number | undefined,
  expected: '',
  category: 'bad_case'
})

const openToDataset = (row: TraceScore) => {
  toDatasetRow.value = row
  toDatasetForm.datasetId = undefined
  toDatasetForm.expected = ''
  toDatasetForm.category = 'bad_case'
  toDatasetVisible.value = true
}

const submitToDataset = async () => {
  if (!toDatasetRow.value) return
  if (!toDatasetForm.datasetId || !toDatasetForm.expected.trim()) {
    ElMessage.warning(t('evalGate.toDatasetRequired'))
    return
  }
  toDatasetSaving.value = true
  try {
    const res = await traceScoreToDataset(toDatasetRow.value.id, {
      datasetId: toDatasetForm.datasetId,
      expected: toDatasetForm.expected.trim(),
      category: toDatasetForm.category.trim() || undefined
    })
    ElMessage.success(t('evalGate.toDatasetDone', { caseId: res.data.caseId, caseCount: res.data.caseCount }))
    toDatasetVisible.value = false
  } catch {
    // 失败原因由请求拦截器统一提示
  } finally {
    toDatasetSaving.value = false
  }
}

onMounted(() => {
  loadGates()
  loadTraceScores()
  loadDatasets()
  listAgents({ pageNum: 1, pageSize: 100 }).then(res => { agents.value = res.data.list || [] }).catch(() => {})
})
</script>

<style scoped>
.eval-gate-page {
  padding: 0;
}

.gate-toolbar {
  display: flex;
  justify-content: flex-end;
  gap: var(--lumina-spacing-sm);
  margin-bottom: var(--lumina-spacing-sm);
}

.gate-filter {
  margin-bottom: var(--lumina-spacing-sm);
}

.gate-pager {
  display: flex;
  justify-content: flex-end;
  margin-top: var(--lumina-spacing-md);
}

.gate-empty-hint {
  margin: var(--lumina-spacing-md) 0;
  text-align: center;
  font-size: var(--lumina-font-size-sm);
  color: var(--lumina-text-secondary);
}

.gate-reason-line {
  line-height: 1.5;
}

.gate-reason-line + .gate-reason-line {
  margin-top: 2px;
}

.gate-reason-alert {
  margin-top: var(--lumina-spacing-sm);
}

.gate-form-hint {
  margin-left: var(--lumina-spacing-sm);
  font-size: var(--lumina-font-size-sm);
  color: var(--lumina-text-secondary);
}

.gate-to-dataset-form {
  margin-top: var(--lumina-spacing-md);
}

.gate-sample-alert {
  margin-bottom: var(--lumina-spacing-sm);
}

@media (max-width: 768px) {
  .gate-filter :deep(.el-form-item) {
    display: block;
    margin-right: 0;
  }
}
</style>
