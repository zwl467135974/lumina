<template>
  <div class="policy-page">
    <PageHeader :title="t('policy.title')" :description="t('policy.description')" />

    <el-card shadow="never">
      <el-tabs v-model="activeTab">
        <!-- 策略规则 -->
        <el-tab-pane :label="t('policy.tabRules')" name="rules">
          <el-form :inline="true" class="policy-filter" @submit.prevent="loadRules">
            <el-form-item :label="t('policy.effect')">
              <el-select v-model="ruleFilter.effect" clearable :placeholder="t('common.all')" style="width: 190px" @change="loadRules">
                <el-option v-for="e in EFFECTS" :key="e" :label="effectLabel(e)" :value="e" />
              </el-select>
            </el-form-item>
            <el-form-item :label="t('policy.enabled')">
              <el-select v-model="ruleFilter.enabled" clearable :placeholder="t('common.all')" style="width: 110px" @change="loadRules">
                <el-option :label="t('policy.enabledOn')" :value="true" />
                <el-option :label="t('policy.enabledOff')" :value="false" />
              </el-select>
            </el-form-item>
            <el-form-item :label="t('policy.keyword')">
              <el-input v-model="ruleFilter.keyword" clearable :placeholder="t('policy.keywordPlaceholder')" style="width: 200px" @change="loadRules" />
            </el-form-item>
            <el-form-item>
              <el-button type="primary" @click="loadRules">{{ t('common.search') }}</el-button>
              <el-button @click="resetRuleFilter">{{ t('common.reset') }}</el-button>
              <el-button v-permission="'system:policy:manage'" type="success" plain @click="openCompile">{{ t('policy.compileAction') }}</el-button>
              <el-button v-permission="'system:policy:manage'" type="primary" @click="openRuleForm()">{{ t('policy.createRule') }}</el-button>
            </el-form-item>
          </el-form>

          <el-table v-loading="rulesLoading" :data="rules" size="small" border>
            <el-table-column prop="name" :label="t('policy.name')" min-width="140" show-overflow-tooltip />
            <el-table-column :label="t('policy.effect')" width="120">
              <template #default="{ row }">
                <el-tag size="small" :type="effectTagType(row.effect)">{{ effectLabel(row.effect) }}</el-tag>
              </template>
            </el-table-column>
            <el-table-column :label="t('policy.matcher')" min-width="220" show-overflow-tooltip>
              <template #default="{ row }">
                <el-tag size="small" type="info" effect="plain">{{ patternTypeLabel(row.patternType) }}</el-tag>
                <code class="policy-pattern">{{ row.pattern }}</code>
              </template>
            </el-table-column>
            <el-table-column :label="t('policy.replacement')" width="130" show-overflow-tooltip>
              <template #default="{ row }">{{ row.replacement || '******' }}</template>
            </el-table-column>
            <el-table-column :label="t('policy.agentScope')" width="110">
              <template #default="{ row }">{{ row.agentId ? `#${row.agentId}` : t('policy.agentAll') }}</template>
            </el-table-column>
            <el-table-column :label="t('policy.enabled')" width="90">
              <template #default="{ row }">
                <el-tag size="small" :type="row.enabled ? 'success' : 'info'">{{ row.enabled ? t('policy.enabledOn') : t('policy.enabledOff') }}</el-tag>
              </template>
            </el-table-column>
            <el-table-column prop="updateTime" :label="t('policy.updatedAt')" width="170" />
            <el-table-column :label="t('common.actions')" width="130" fixed="right">
              <template #default="{ row }">
                <el-button v-permission="'system:policy:manage'" link type="primary" @click="openRuleForm(row)">{{ t('common.edit') }}</el-button>
                <el-button v-permission="'system:policy:manage'" link type="danger" @click="handleDeleteRule(row)">{{ t('common.delete') }}</el-button>
              </template>
            </el-table-column>
          </el-table>
          <div class="policy-pager">
            <el-pagination
              v-model:current-page="rulePage.pageNum"
              v-model:page-size="rulePage.pageSize"
              :total="rulePage.total"
              :page-sizes="[10, 20, 50]"
              layout="total, sizes, prev, pager, next"
              @current-change="loadRules"
              @size-change="loadRules"
            />
          </div>
        </el-tab-pane>

        <!-- 扣留复核（有复核权限才显示） -->
        <el-tab-pane v-if="canReview" :label="t('policy.tabWithheld')" name="withheld">
          <el-form :inline="true" class="policy-filter" @submit.prevent="loadWithheld">
            <el-form-item :label="t('common.status')">
              <el-select v-model="withheldFilter.status" clearable :placeholder="t('common.all')" style="width: 150px" @change="loadWithheld">
                <el-option v-for="s in WITHHELD_STATUSES" :key="s" :label="withheldStatusLabel(s)" :value="s" />
              </el-select>
            </el-form-item>
            <el-form-item>
              <el-button type="primary" @click="loadWithheld">{{ t('common.search') }}</el-button>
            </el-form-item>
          </el-form>

          <el-table v-loading="withheldLoading" :data="withheld" size="small" border>
            <el-table-column :label="t('policy.reviewId')" width="150">
              <template #default="{ row }"><code>{{ row.reviewId.slice(0, 8) }}</code></template>
            </el-table-column>
            <el-table-column prop="ruleName" :label="t('policy.hitRule')" width="140" show-overflow-tooltip />
            <el-table-column prop="contentPreview" :label="t('policy.preview')" min-width="220" show-overflow-tooltip />
            <el-table-column :label="t('common.status')" width="100">
              <template #default="{ row }">
                <el-tag size="small" :type="withheldStatusTagType(row.status)">{{ withheldStatusLabel(row.status) }}</el-tag>
              </template>
            </el-table-column>
            <el-table-column prop="createTime" :label="t('policy.createdAt')" width="170" />
            <el-table-column :label="t('common.actions')" width="100" fixed="right">
              <template #default="{ row }">
                <el-button link type="primary" @click="openWithheld(row)">{{ t('common.detail') }}</el-button>
              </template>
            </el-table-column>
          </el-table>
          <div class="policy-pager">
            <el-pagination
              v-model:current-page="withheldPage.pageNum"
              v-model:page-size="withheldPage.pageSize"
              :total="withheldPage.total"
              layout="total, prev, pager, next"
              @current-change="loadWithheld"
            />
          </div>
        </el-tab-pane>
      </el-tabs>
    </el-card>

    <!-- 规则表单 -->
    <el-dialog v-model="ruleFormVisible" :title="ruleForm.id ? t('policy.editRule') : t('policy.createRule')" width="620px" :close-on-click-modal="false">
      <el-form :model="ruleForm" label-width="auto">
        <el-form-item :label="t('policy.name')" required>
          <el-input v-model="ruleForm.name" maxlength="100" show-word-limit />
        </el-form-item>
        <el-form-item :label="t('policy.effect')" required>
          <el-select v-model="ruleForm.effect" style="width: 100%">
            <el-option v-for="e in EFFECTS" :key="e" :label="effectLabel(e)" :value="e" />
          </el-select>
          <div class="policy-hint">{{ effectHint(ruleForm.effect) }}</div>
        </el-form-item>
        <el-form-item :label="t('policy.patternType')" required>
          <el-select v-model="ruleForm.patternType" style="width: 100%">
            <el-option v-for="pt in PATTERN_TYPES" :key="pt" :label="patternTypeLabel(pt)" :value="pt" />
          </el-select>
        </el-form-item>
        <el-form-item :label="t('policy.pattern')" required>
          <el-select v-if="ruleForm.patternType === 'PII'" v-model="ruleForm.pattern" style="width: 100%">
            <el-option v-for="e in PII_ENTITIES" :key="e" :label="piiLabel(e)" :value="e" />
          </el-select>
          <el-input v-else v-model="ruleForm.pattern" maxlength="1000" :placeholder="ruleForm.patternType === 'REGEX' ? t('policy.patternRegexPlaceholder') : t('policy.patternKeywordPlaceholder')" />
        </el-form-item>
        <el-form-item v-if="ruleForm.effect === 'REDACT_INPUT' || ruleForm.effect === 'REDACT_OUTPUT'" :label="t('policy.replacement')">
          <el-input v-model="ruleForm.replacement" maxlength="100" :placeholder="t('policy.replacementPlaceholder')" />
        </el-form-item>
        <el-form-item :label="t('policy.agentScope')">
          <el-input v-model="ruleForm.agentId" :placeholder="t('policy.agentScopePlaceholder')" clearable />
        </el-form-item>
        <el-form-item :label="t('policy.descriptionLabel')">
          <el-input v-model="ruleForm.description" maxlength="500" />
        </el-form-item>
        <el-form-item :label="t('policy.enabled')">
          <el-switch v-model="ruleForm.enabled" />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="ruleFormVisible = false">{{ t('common.cancel') }}</el-button>
        <el-button type="primary" :loading="ruleSaving" @click="submitRule">{{ t('common.confirm') }}</el-button>
      </template>
    </el-dialog>

    <!-- 自然语言编译 -->
    <el-dialog v-model="compileVisible" :title="t('policy.compileTitle')" width="760px" :close-on-click-modal="false">
      <p class="policy-hint">{{ t('policy.compileHint') }}</p>
      <el-input v-model="compileText" type="textarea" :rows="4" maxlength="2000" show-word-limit :placeholder="t('policy.compilePlaceholder')" />
      <div class="policy-compile-actions">
        <el-button type="primary" :loading="compiling" :disabled="!compileText.trim()" @click="runCompile">{{ t('policy.compileAction') }}</el-button>
      </div>
      <template v-if="compileResult">
        <el-alert v-for="(w, i) in compileResult.warnings" :key="i" type="warning" :closable="false" :title="w" class="policy-compile-warning" />
        <el-table v-if="compileResult.drafts.length" :data="compileResult.drafts" size="small" border>
          <el-table-column prop="name" :label="t('policy.name')" width="140" />
          <el-table-column :label="t('policy.effect')" width="110">
            <template #default="{ row }"><el-tag size="small" :type="effectTagType(row.effect)">{{ effectLabel(row.effect) }}</el-tag></template>
          </el-table-column>
          <el-table-column :label="t('policy.matcher')" min-width="200">
            <template #default="{ row }">
              <el-tag size="small" type="info" effect="plain">{{ patternTypeLabel(row.patternType) }}</el-tag>
              <code class="policy-pattern">{{ row.pattern }}</code>
            </template>
          </el-table-column>
          <el-table-column :label="t('policy.replacement')" width="100">
            <template #default="{ row }">{{ row.replacement || '******' }}</template>
          </el-table-column>
        </el-table>
        <p v-else class="policy-hint">{{ t('policy.compileEmpty') }}</p>
      </template>
      <template #footer>
        <el-button @click="compileVisible = false">{{ t('common.cancel') }}</el-button>
        <el-button type="primary" :loading="savingDrafts" :disabled="!compileResult || !compileResult.drafts.length" @click="saveDrafts">
          {{ t('policy.saveDrafts') }}
        </el-button>
      </template>
    </el-dialog>

    <!-- 扣留详情与复核 -->
    <el-dialog v-model="withheldVisible" :title="t('policy.withheldDetail')" width="720px">
      <template v-if="withheldDetail">
        <el-descriptions :column="2" border size="small">
          <el-descriptions-item :label="t('policy.reviewId')" :span="2">{{ withheldDetail.reviewId }}</el-descriptions-item>
          <el-descriptions-item :label="t('policy.hitRule')">{{ withheldDetail.ruleName || '-' }}</el-descriptions-item>
          <el-descriptions-item :label="t('common.status')">
            <el-tag size="small" :type="withheldStatusTagType(withheldDetail.status)">{{ withheldStatusLabel(withheldDetail.status) }}</el-tag>
          </el-descriptions-item>
          <el-descriptions-item label="Agent">{{ withheldDetail.agentId ?? '-' }}</el-descriptions-item>
          <el-descriptions-item :label="t('policy.owner')">{{ withheldDetail.userId ?? '-' }}</el-descriptions-item>
          <el-descriptions-item :label="t('policy.reason')" :span="2">{{ withheldDetail.reason || '-' }}</el-descriptions-item>
        </el-descriptions>
        <div class="policy-withheld-content">
          <div class="policy-hint">{{ t('policy.content') }}</div>
          <pre class="policy-withheld-pre">{{ withheldDetail.content || '-' }}</pre>
        </div>
        <template v-if="withheldDetail.status === 'PENDING'">
          <el-form label-width="90px" class="policy-decide-form">
            <el-form-item :label="t('policy.reviewComment')">
              <el-input v-model="reviewComment" maxlength="500" :placeholder="t('policy.reviewCommentPlaceholder')" />
            </el-form-item>
          </el-form>
        </template>
        <template v-else>
          <p class="policy-hint">
            {{ t('policy.decidedBy', { reviewer: withheldDetail.reviewerId ?? '-', time: withheldDetail.decidedAt || '-' }) }}
            <template v-if="withheldDetail.reviewComment"> · {{ withheldDetail.reviewComment }}</template>
          </p>
        </template>
      </template>
      <template #footer>
        <el-button @click="withheldVisible = false">{{ t('common.cancel') }}</el-button>
        <template v-if="withheldDetail && withheldDetail.status === 'PENDING'">
          <el-button type="danger" :loading="deciding" @click="decide(false)">{{ t('policy.reject') }}</el-button>
          <el-button type="primary" :loading="deciding" @click="decide(true)">{{ t('policy.approve') }}</el-button>
        </template>
      </template>
    </el-dialog>
  </div>
</template>

<script setup lang="ts">
defineOptions({ name: 'SystemPolicy' })
import { computed, onMounted, reactive, ref } from 'vue'
import { useI18n } from 'vue-i18n'
import { ElMessage, ElMessageBox } from 'element-plus'
import { PageHeader } from '@/components/common'
import {
  compilePolicyRules,
  createPolicyRule,
  decidePolicyWithheld,
  deletePolicyRule,
  getPolicyWithheld,
  listPolicyRules,
  listPolicyWithheld,
  updatePolicyRule,
  type PolicyCompileDraft,
  type PolicyCompileVO,
  type PolicyEffect,
  type PolicyPatternType,
  type PolicyRuleDTO,
  type PolicyRuleVO,
  type PolicyWithheldVO
} from '@/api/modules/policy'
import { usePermissionStore } from '@/stores'

const EFFECTS: PolicyEffect[] = ['REDACT_INPUT', 'REDACT_OUTPUT', 'SUPPRESS_OUTPUT', 'INTERRUPT_OUTPUT']
const PATTERN_TYPES: PolicyPatternType[] = ['KEYWORD', 'REGEX', 'PII']
const PII_ENTITIES = ['PHONE', 'ID_CARD', 'BANK_CARD', 'EMAIL', 'SECRET']
const WITHHELD_STATUSES = ['PENDING', 'APPROVED', 'REJECTED']

const { t } = useI18n()
const permissionStore = usePermissionStore()
const canReview = computed(() => permissionStore.hasPermission('system:policy:review'))

const activeTab = ref<'rules' | 'withheld'>('rules')

const effectLabel = (effect: string) => t(`policy.effects.${effect}`)
const effectTagType = (effect: string) => {
  const map: Record<string, string> = {
    REDACT_INPUT: 'info',
    REDACT_OUTPUT: 'primary',
    SUPPRESS_OUTPUT: 'warning',
    INTERRUPT_OUTPUT: 'danger'
  }
  return map[effect] || 'info'
}
const effectHint = (effect: string) => t(`policy.effectHints.${effect}`)
const patternTypeLabel = (type: string) => t(`policy.patternTypes.${type}`)
const piiLabel = (entity: string) => t(`policy.pii.${entity}`)
const withheldStatusLabel = (status: string) => t(`policy.withheldStatus.${status}`)
const withheldStatusTagType = (status: string) => {
  const map: Record<string, string> = { PENDING: 'warning', APPROVED: 'success', REJECTED: 'danger' }
  return map[status] || 'info'
}

// ==================== 规则 ====================
const rules = ref<PolicyRuleVO[]>([])
const rulesLoading = ref(false)
const ruleFilter = reactive<{ effect: string; enabled: boolean | ''; keyword: string }>({ effect: '', enabled: '', keyword: '' })
const rulePage = reactive({ pageNum: 1, pageSize: 10, total: 0 })

const loadRules = async () => {
  rulesLoading.value = true
  try {
    const res = await listPolicyRules({
      effect: ruleFilter.effect || undefined,
      enabled: ruleFilter.enabled === '' ? undefined : ruleFilter.enabled,
      keyword: ruleFilter.keyword || undefined,
      pageNum: rulePage.pageNum,
      pageSize: rulePage.pageSize
    })
    rules.value = res.data.list || []
    rulePage.total = res.data.total || 0
  } finally {
    rulesLoading.value = false
  }
}

const resetRuleFilter = () => {
  ruleFilter.effect = ''
  ruleFilter.enabled = ''
  ruleFilter.keyword = ''
  rulePage.pageNum = 1
  loadRules()
}

const ruleFormVisible = ref(false)
const ruleSaving = ref(false)
const ruleForm = reactive({
  id: 0,
  name: '',
  effect: 'REDACT_OUTPUT' as PolicyEffect,
  patternType: 'KEYWORD' as PolicyPatternType,
  pattern: '',
  replacement: '',
  agentId: '',
  description: '',
  enabled: true
})

const openRuleForm = (row?: PolicyRuleVO) => {
  if (row) {
    Object.assign(ruleForm, {
      id: row.id,
      name: row.name,
      effect: row.effect,
      patternType: row.patternType,
      pattern: row.pattern,
      replacement: row.replacement || '',
      agentId: row.agentId ? String(row.agentId) : '',
      description: row.description || '',
      enabled: row.enabled
    })
  } else {
    Object.assign(ruleForm, {
      id: 0, name: '', effect: 'REDACT_OUTPUT', patternType: 'KEYWORD', pattern: '',
      replacement: '', agentId: '', description: '', enabled: true
    })
  }
  ruleFormVisible.value = true
}

const submitRule = async () => {
  if (!ruleForm.name.trim() || !ruleForm.pattern.trim()) {
    ElMessage.warning(t('policy.required'))
    return
  }
  const dto: PolicyRuleDTO = {
    name: ruleForm.name.trim(),
    description: ruleForm.description || null,
    effect: ruleForm.effect,
    patternType: ruleForm.patternType,
    pattern: ruleForm.pattern.trim(),
    replacement: ruleForm.replacement || null,
    agentId: ruleForm.agentId ? Number(ruleForm.agentId) : null,
    enabled: ruleForm.enabled
  }
  ruleSaving.value = true
  try {
    if (ruleForm.id) {
      await updatePolicyRule(ruleForm.id, dto)
    } else {
      await createPolicyRule(dto)
    }
    ElMessage.success(t('common.success'))
    ruleFormVisible.value = false
    loadRules()
  } catch {
    // 失败原因由请求拦截器统一提示
  } finally {
    ruleSaving.value = false
  }
}

const handleDeleteRule = async (row: PolicyRuleVO) => {
  await ElMessageBox.confirm(t('policy.deleteConfirm', { name: row.name }), t('common.tip'), { type: 'warning' })
  await deletePolicyRule(row.id)
  ElMessage.success(t('common.success'))
  loadRules()
}

// ==================== 自然语言编译 ====================
const compileVisible = ref(false)
const compileText = ref('')
const compiling = ref(false)
const savingDrafts = ref(false)
const compileResult = ref<PolicyCompileVO | null>(null)

const openCompile = () => {
  compileText.value = ''
  compileResult.value = null
  compileVisible.value = true
}

const runCompile = async () => {
  compiling.value = true
  compileResult.value = null
  try {
    const res = await compilePolicyRules(compileText.value.trim())
    compileResult.value = res.data
  } catch {
    // 拦截器已提示
  } finally {
    compiling.value = false
  }
}

const saveDrafts = async () => {
  if (!compileResult.value || !compileResult.value.drafts.length) return
  savingDrafts.value = true
  let saved = 0
  try {
    for (const draft of compileResult.value.drafts) {
      await createPolicyRule(toDto(draft, compileText.value.trim()))
      saved++
    }
    ElMessage.success(t('policy.draftsSaved', { count: saved }))
    compileVisible.value = false
    loadRules()
  } catch {
    if (saved > 0) {
      ElMessage.warning(t('policy.draftsPartial', { saved, total: compileResult.value.drafts.length }))
      loadRules()
    }
  } finally {
    savingDrafts.value = false
  }
}

const toDto = (draft: PolicyCompileDraft, sourceText: string): PolicyRuleDTO => ({
  name: draft.name,
  description: draft.description || null,
  effect: draft.effect,
  patternType: draft.patternType,
  pattern: draft.pattern,
  replacement: draft.replacement || null,
  sourceText,
  enabled: true
})

// ==================== 扣留复核 ====================
const withheld = ref<PolicyWithheldVO[]>([])
const withheldLoading = ref(false)
const withheldFilter = reactive({ status: '' })
const withheldPage = reactive({ pageNum: 1, pageSize: 10, total: 0 })
const withheldVisible = ref(false)
const withheldDetail = ref<PolicyWithheldVO | null>(null)
const reviewComment = ref('')
const deciding = ref(false)

const loadWithheld = async () => {
  withheldLoading.value = true
  try {
    const res = await listPolicyWithheld({
      status: withheldFilter.status || undefined,
      pageNum: withheldPage.pageNum,
      pageSize: withheldPage.pageSize
    })
    withheld.value = res.data.list || []
    withheldPage.total = res.data.total || 0
  } finally {
    withheldLoading.value = false
  }
}

const openWithheld = async (row: PolicyWithheldVO) => {
  const res = await getPolicyWithheld(row.reviewId)
  withheldDetail.value = res.data
  reviewComment.value = ''
  withheldVisible.value = true
}

const decide = async (approved: boolean) => {
  if (!withheldDetail.value) return
  deciding.value = true
  try {
    const res = await decidePolicyWithheld(withheldDetail.value.reviewId, { approved, comment: reviewComment.value || undefined })
    withheldDetail.value = res.data
    ElMessage.success(t('common.success'))
    loadWithheld()
  } catch {
    // 拦截器已提示
  } finally {
    deciding.value = false
  }
}

onMounted(() => {
  loadRules()
  if (canReview.value) {
    loadWithheld()
  }
})
</script>

<style scoped>
.policy-filter {
  margin-bottom: var(--lumina-spacing-sm);
}

.policy-pattern {
  margin-left: var(--lumina-spacing-xs);
  font-family: var(--lumina-font-mono);
  font-size: var(--lumina-font-size-sm);
  color: var(--lumina-text-regular);
  word-break: break-all;
}

.policy-pager {
  display: flex;
  justify-content: flex-end;
  margin-top: var(--lumina-spacing-md);
}

.policy-hint {
  margin: 0 0 var(--lumina-spacing-sm);
  font-size: var(--lumina-font-size-sm);
  color: var(--lumina-text-secondary);
}

.policy-compile-actions {
  margin: var(--lumina-spacing-sm) 0;
}

.policy-compile-warning {
  margin-bottom: var(--lumina-spacing-xs);
}

.policy-withheld-content {
  margin-top: var(--lumina-spacing-md);
}

.policy-withheld-pre {
  margin: 0;
  padding: var(--lumina-spacing-sm) var(--lumina-spacing-md);
  max-height: 240px;
  overflow: auto;
  white-space: pre-wrap;
  word-break: break-word;
  font-family: var(--lumina-font-mono);
  font-size: var(--lumina-font-size-sm);
  border: 1px solid var(--lumina-border-light);
  border-radius: var(--lumina-radius-sm);
  background: var(--lumina-bg-elevated);
}

.policy-decide-form {
  margin-top: var(--lumina-spacing-md);
}
</style>
