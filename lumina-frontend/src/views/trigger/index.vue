<template>
  <div class="trigger-page">
    <PageHeader :title="t('trigger.title')" :description="t('trigger.description')">
      <template #actions>
        <el-button type="primary" @click="handleCreate">
          <el-icon><Plus /></el-icon>
          {{ t('trigger.create') }}
        </el-button>
      </template>
    </PageHeader>

    <el-card v-loading="loading">
      <el-table :data="list" stripe>
        <el-table-column prop="name" :label="t('trigger.name')" min-width="88" show-overflow-tooltip />
        <el-table-column prop="triggerType" :label="t('trigger.type')" width="104">
          <template #default="{ row }">
            <el-tag :type="isWebhook(row) ? 'warning' : 'info'" size="small">
              {{ isWebhook(row) ? t('trigger.typeWebhook') : t('trigger.typeCron') }}
            </el-tag>
          </template>
        </el-table-column>
        <el-table-column :label="t('trigger.schedule')" min-width="136" show-overflow-tooltip>
          <template #default="{ row }">
            <code v-if="isWebhook(row)" class="mono-text">{{ webhookUrl(row.webhookPath, origin) }}</code>
            <code v-else class="mono-text">{{ row.cronExpr }}</code>
          </template>
        </el-table-column>
        <el-table-column prop="agentId" :label="t('trigger.agentId')" width="84" show-overflow-tooltip>
          <template #default="{ row }">{{ agentName(row.agentId) }}</template>
        </el-table-column>
        <el-table-column prop="enabled" :label="t('common.status')" width="78">
          <template #default="{ row }">
            <el-tag :type="row.enabled === 1 ? 'success' : 'info'" size="small">
              {{ row.enabled === 1 ? t('trigger.enabled') : t('trigger.paused') }}
            </el-tag>
          </template>
        </el-table-column>
        <el-table-column prop="lastFireAt" :label="t('trigger.lastFireAt')" width="146">
          <template #default="{ row }">{{ formatTime(row.lastFireAt) }}</template>
        </el-table-column>
        <el-table-column prop="nextFireAt" :label="t('trigger.nextFireAt')" width="146">
          <template #default="{ row }">{{ row.enabled === 1 ? formatTime(row.nextFireAt) : '-' }}</template>
        </el-table-column>
        <el-table-column prop="lastStatus" :label="t('trigger.lastStatus')" width="102">
          <template #default="{ row }">
            <el-tooltip v-if="row.lastStatus === 'FAILED' && row.lastError" :content="row.lastError" placement="top">
              <el-tag type="danger" size="small">FAILED ({{ row.failCount }})</el-tag>
            </el-tooltip>
            <el-tag v-else-if="row.lastStatus === 'SUCCESS'" type="success" size="small">SUCCESS</el-tag>
            <span v-else>-</span>
          </template>
        </el-table-column>
        <el-table-column :label="t('common.actions')" width="190" fixed="right">
          <template #default="{ row }">
            <el-button v-if="row.enabled === 1" link type="warning" @click="handlePause(row)">{{ t('trigger.pause') }}</el-button>
            <el-button v-else link type="success" @click="handleResume(row)">{{ t('trigger.resume') }}</el-button>
            <el-button link type="primary" :loading="firingId === row.id" @click="handleTriggerNow(row)">{{ t('trigger.triggerNow') }}</el-button>
            <el-dropdown trigger="click" @command="(cmd: string) => handleRowCommand(cmd, row)">
              <el-button link type="primary">
                {{ t('common.more') }}
                <el-icon class="el-icon--right"><ArrowDown /></el-icon>
              </el-button>
              <template #dropdown>
                <el-dropdown-menu>
                  <el-dropdown-item v-if="isWebhook(row)" command="copyUrl">{{ t('trigger.copyUrl') }}</el-dropdown-item>
                  <el-dropdown-item v-if="isWebhook(row)" command="rotateSecret">{{ t('trigger.rotateSecret') }}</el-dropdown-item>
                  <el-dropdown-item v-if="isWebhook(row)" command="rotateUrl">{{ t('trigger.rotateUrl') }}</el-dropdown-item>
                  <el-dropdown-item command="delete" divided>{{ t('common.delete') }}</el-dropdown-item>
                </el-dropdown-menu>
              </template>
            </el-dropdown>
          </template>
        </el-table-column>
      </el-table>
      <el-empty v-if="!loading && !list.length" :description="t('trigger.empty')">
        <el-button type="primary" @click="handleCreate">{{ t('trigger.create') }}</el-button>
      </el-empty>
      <div v-if="pagination.total > 0" class="pagination-wrapper">
        <el-pagination
          v-model:current-page="pagination.pageNum"
          v-model:page-size="pagination.pageSize"
          :total="pagination.total"
          :page-sizes="[10, 20, 50]"
          layout="total, sizes, prev, pager, next"
          @current-change="loadData"
          @size-change="onSizeChange"
        />
      </div>
    </el-card>

    <!-- 创建对话框 -->
    <el-dialog v-model="createDialogVisible" :title="t('trigger.create')" width="640px" @close="handleCreateDialogClose">
      <!-- 规则随类型切换（computed）：关掉 validate-on-rule-change，否则一切换类型整张表立刻校验、没碰过的字段全红 -->
      <el-form ref="formRef" :model="formData" :rules="formRules" :validate-on-rule-change="false" label-width="110px">
        <el-form-item :label="t('trigger.name')" prop="name">
          <el-input v-model="formData.name" :placeholder="t('trigger.namePlaceholder')" maxlength="64" />
        </el-form-item>
        <el-form-item :label="t('trigger.type')" prop="triggerType">
          <el-radio-group v-model="formData.triggerType" @change="onTypeChange">
            <el-radio-button value="CRON">{{ t('trigger.typeCron') }}</el-radio-button>
            <el-radio-button value="WEBHOOK">{{ t('trigger.typeWebhook') }}</el-radio-button>
          </el-radio-group>
        </el-form-item>
        <el-form-item :label="t('trigger.agentId')" prop="agentId">
          <el-select v-model="formData.agentId" filterable :placeholder="t('trigger.agentPlaceholder')" style="width: 100%">
            <el-option v-for="a in agents" :key="a.agentId" :label="a.agentName" :value="a.agentId" />
          </el-select>
        </el-form-item>

        <template v-if="formData.triggerType === 'CRON'">
          <el-form-item :label="t('trigger.cronExpr')" prop="cronExpr">
            <el-input v-model="formData.cronExpr" :placeholder="t('trigger.cronPlaceholder')" maxlength="64" />
            <div class="form-tip">{{ t('trigger.cronTip') }}</div>
          </el-form-item>
        </template>
        <template v-else>
          <el-form-item :label="t('trigger.payloadTemplate')" prop="payloadTemplate">
            <el-input
              v-model="formData.payloadTemplate"
              type="textarea"
              :rows="4"
              :placeholder="t('trigger.payloadTemplatePlaceholder')"
              maxlength="2000"
            />
            <div class="form-tip">{{ t('trigger.payloadTemplateTip') }}</div>
          </el-form-item>
          <el-form-item :label="t('trigger.webhookSecret')" prop="webhookSecret">
            <el-input
              v-model="formData.webhookSecret"
              type="password"
              show-password
              autocomplete="new-password"
              :placeholder="t('trigger.webhookSecretPlaceholder')"
              maxlength="128"
            />
          </el-form-item>
        </template>

        <el-form-item :label="t('trigger.inputText')" prop="inputText">
          <el-input v-model="formData.inputText" type="textarea" :rows="3" :placeholder="t('trigger.inputPlaceholder')" />
        </el-form-item>
        <el-form-item v-if="formData.triggerType === 'CRON'" :label="t('trigger.misfirePolicy')" prop="misfirePolicy">
          <el-select v-model="formData.misfirePolicy" style="width: 100%">
            <el-option :label="t('trigger.misfireFireOnce')" value="FIRE_ONCE" />
            <el-option :label="t('trigger.misfireSkip')" value="SKIP" />
          </el-select>
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="createDialogVisible = false">{{ t('common.cancel') }}</el-button>
        <el-button type="primary" :loading="creating" @click="handleSubmit">{{ t('common.ok') }}</el-button>
      </template>
    </el-dialog>

    <!-- Webhook 凭据：密钥明文只显示这一次 -->
    <el-dialog
      v-model="credentialDialogVisible"
      :title="t('trigger.webhookCredentialTitle')"
      width="700px"
      :close-on-click-modal="false"
      @close="clearCredential"
    >
      <el-alert type="warning" :closable="false" show-icon class="credential-alert">
        {{ t('trigger.webhookSecretOnce') }}
      </el-alert>
      <div class="credential-row">
        <span class="credential-label">{{ t('trigger.webhookUrl') }}</span>
        <code class="credential-value">{{ credential.url }}</code>
        <el-button type="primary" plain size="small" @click="copy(credential.url)">
          <el-icon><CopyDocument /></el-icon>
          {{ t('common.copy') }}
        </el-button>
      </div>
      <div class="credential-row">
        <span class="credential-label">{{ t('trigger.webhookSecret') }}</span>
        <code class="credential-value credential-secret">{{ credential.secret }}</code>
        <el-button type="primary" plain size="small" @click="copy(credential.secret)">
          <el-icon><CopyDocument /></el-icon>
          {{ t('common.copy') }}
        </el-button>
      </div>
      <div class="form-tip signature-hint">{{ t('trigger.signatureHint') }}</div>
      <pre class="signing-example">{{ signingExample }}</pre>
      <template #footer>
        <el-button type="primary" @click="credentialDialogVisible = false">{{ t('trigger.savedConfirm') }}</el-button>
      </template>
    </el-dialog>
  </div>
</template>

<script setup lang="ts">

defineOptions({ name: 'AgentTriggers' })
import { computed, reactive, ref, onMounted } from 'vue'
import { useI18n } from 'vue-i18n'
import { ElMessage, ElMessageBox, type FormInstance, type FormRules } from 'element-plus'
import { Plus, ArrowDown, CopyDocument } from '@element-plus/icons-vue'
import {
  listTriggers, createTrigger, deleteTrigger, pauseTrigger, resumeTrigger, triggerNow,
  rotateWebhookSecret, rotateWebhookToken,
  type AgentTriggerVO
} from '@/api/modules/trigger'
import { listAgents } from '@/api/modules/agent'
import type { AgentVO } from '@/types/api'
import { copyText } from '@/utils/clipboard'
import { appOrigin } from '@/utils/base'
import { formatDate } from '@/utils/format'
import { PageHeader } from '@/components/common'
import {
  buildCreatePayload, emptyTriggerForm, resetTypeSpecificFields, signingExample as buildSigningExample, webhookUrl,
  type TriggerFormState
} from './trigger-form'

/** WEBHOOK 行：回调路径一定存在（列表接口对每个 Webhook 触发器都返回 webhookPath） */
type WebhookTrigger = AgentTriggerVO & { webhookPath: string }

function isWebhook(row: AgentTriggerVO): row is WebhookTrigger {
  return row.triggerType === 'WEBHOOK' && !!row.webhookPath
}

const { t } = useI18n()
const loading = ref(false)
const list = ref<AgentTriggerVO[]>([])
const agents = ref<AgentVO[]>([])
const pagination = reactive({ pageNum: 1, pageSize: 20, total: 0 })
const firingId = ref<number | null>(null)
// Webhook 地址要带部署路径（子路径部署时 window.location.origin 不够）
const origin = appOrigin()

// 创建对话框
const createDialogVisible = ref(false)
const creating = ref(false)
const formRef = ref<FormInstance>()
const formData = reactive<TriggerFormState>(emptyTriggerForm())

// 类型相关的规则随类型切换：WEBHOOK 不校验 cron，CRON 不校验密钥
const formRules = computed<FormRules>(() => ({
  name: [{ required: true, message: t('trigger.nameRequired'), trigger: 'blur' }],
  agentId: [{ required: true, message: t('trigger.agentRequired'), trigger: 'change' }],
  cronExpr: formData.triggerType === 'CRON' ? [
    { required: true, message: t('trigger.cronRequired'), trigger: 'blur' },
    { pattern: /^\S+\s+\S+\s+\S+\s+\S+\s+\S+\s+\S+$/, message: t('trigger.cronInvalid'), trigger: 'blur' }
  ] : [],
  webhookSecret: formData.triggerType === 'WEBHOOK' ? [
    { min: 16, max: 128, message: t('trigger.webhookSecretInvalid'), trigger: 'blur' }
  ] : [],
  inputText: [{ required: true, message: t('trigger.inputRequired'), trigger: 'blur' }]
}))

// Webhook 凭据对话框：密钥明文只在这里出现一次，关闭即从内存清掉
const credentialDialogVisible = ref(false)
const credential = reactive({ url: '', secret: '' })
const signingExample = computed(() => (credential.url ? buildSigningExample(credential.url) : ''))

// 列表里到分钟就够了（到秒会把列撑到换行）
const formatTime = (dt?: string) => (dt ? formatDate(dt, 'YYYY-MM-DD HH:mm') : '-')

const agentName = (agentId: number) => {
  const agent = agents.value.find(a => a.agentId === agentId)
  return agent ? agent.agentName : `#${agentId}`
}

async function loadData() {
  loading.value = true
  try {
    const res = await listTriggers({ pageNum: pagination.pageNum, pageSize: pagination.pageSize })
    list.value = res.data.list || []
    pagination.total = res.data.total || 0
  } catch { list.value = [] }
  finally { loading.value = false }
}

async function loadAgents() {
  try {
    const res = await listAgents({ pageNum: 1, pageSize: 100 })
    agents.value = res.data.list || []
  } catch { agents.value = [] }
}

const onSizeChange = (size: number) => { pagination.pageSize = size; pagination.pageNum = 1; loadData() }

function handleCreate() {
  createDialogVisible.value = true
}

function onTypeChange() {
  resetTypeSpecificFields(formData)
  // 另一种类型的字段已卸载，连带清掉它留下的校验提示
  formRef.value?.clearValidate()
}

async function handleSubmit() {
  if (!formRef.value) return
  await formRef.value.validate(async (valid) => {
    if (!valid) return
    const payload = buildCreatePayload(formData)
    if (!payload) return
    creating.value = true
    try {
      const res = await createTrigger(payload)
      createDialogVisible.value = false
      ElMessage.success(t('trigger.createSuccess'))
      if (res.data?.webhookSecret) {
        showCredential(res.data.webhookPath, res.data.webhookSecret)
      }
      loadData()
    } catch (error) {
      console.error('创建失败:', error)
    } finally {
      creating.value = false
    }
  })
}

function handleCreateDialogClose() {
  formRef.value?.resetFields()
  Object.assign(formData, emptyTriggerForm())
}

function showCredential(path: string | undefined, secret: string) {
  credential.url = webhookUrl(path, origin)
  credential.secret = secret
  credentialDialogVisible.value = true
}

function clearCredential() {
  credential.url = ''
  credential.secret = ''
}

async function copy(text: string) {
  if (await copyText(text)) {
    ElMessage.success(t('common.copySuccess'))
  } else {
    ElMessage.error(t('trigger.copyFailed'))
  }
}

async function handlePause(row: AgentTriggerVO) {
  await pauseTrigger(row.id)
  ElMessage.success(t('trigger.pauseSuccess'))
  loadData()
}

async function handleResume(row: AgentTriggerVO) {
  await resumeTrigger(row.id)
  ElMessage.success(t('trigger.resumeSuccess'))
  loadData()
}

async function handleTriggerNow(row: AgentTriggerVO) {
  firingId.value = row.id
  try {
    await triggerNow(row.id)
    ElMessage.success(t('trigger.triggerNowSuccess'))
    loadData()
  } finally {
    firingId.value = null
  }
}

async function confirm(message: string): Promise<boolean> {
  try {
    await ElMessageBox.confirm(message, t('common.tip'), { type: 'warning' })
    return true
  } catch {
    return false
  }
}

async function handleRowCommand(cmd: string, row: AgentTriggerVO) {
  if (cmd === 'copyUrl' && isWebhook(row)) {
    copy(webhookUrl(row.webhookPath, origin))
  } else if (cmd === 'rotateSecret' && isWebhook(row)) {
    await handleRotateSecret(row)
  } else if (cmd === 'rotateUrl' && isWebhook(row)) {
    await handleRotateUrl(row)
  } else if (cmd === 'delete') {
    await handleDelete(row)
  }
}

async function handleRotateSecret(row: WebhookTrigger) {
  if (!await confirm(t('trigger.rotateSecretConfirm', { name: row.name }))) return
  const res = await rotateWebhookSecret(row.id)
  ElMessage.success(t('trigger.rotateSecretSuccess'))
  if (res.data?.webhookSecret) {
    showCredential(res.data.webhookPath ?? row.webhookPath, res.data.webhookSecret)
  }
  loadData()
}

async function handleRotateUrl(row: WebhookTrigger) {
  if (!await confirm(t('trigger.rotateUrlConfirm', { name: row.name }))) return
  await rotateWebhookToken(row.id)
  ElMessage.success(t('trigger.rotateUrlSuccess'))
  loadData()
}

async function handleDelete(row: AgentTriggerVO) {
  if (!await confirm(t('trigger.deleteConfirm', { name: row.name }))) return
  await deleteTrigger(row.id)
  ElMessage.success(t('common.deleteSuccess'))
  loadData()
}

defineExpose({
  formData, credential, credentialDialogVisible, formRules, handleCreate, onTypeChange, handleSubmit,
  handleRowCommand, handleRotateSecret, handleRotateUrl, handleDelete, clearCredential, copy
})

onMounted(() => {
  loadData()
  loadAgents()
})
</script>

<style scoped>
.trigger-page { padding: 0; }

.mono-text {
  font-family: var(--lumina-font-mono);
  color: var(--lumina-text-secondary);
}

.form-tip {
  font-size: 12px;
  color: var(--lumina-text-secondary);
  line-height: 1.5;
  margin-top: 4px;
}

.pagination-wrapper {
  margin-top: 16px;
  display: flex;
  justify-content: flex-end;
}

.credential-alert { margin-bottom: 16px; }

.credential-row {
  display: flex;
  align-items: center;
  gap: 12px;
  padding: 10px 12px;
  margin-bottom: 8px;
  background: var(--lumina-bg-elevated);
  border-radius: 6px;
}

.credential-label {
  flex-shrink: 0;
  color: var(--lumina-text-secondary);
  font-size: 12px;
}

.credential-value {
  flex: 1;
  min-width: 0;
  word-break: break-all;
  font-family: var(--lumina-font-mono);
  font-size: var(--lumina-font-size-sm);
  color: var(--lumina-text-primary);
}
.signature-hint { margin-top: 8px; }

.signing-example {
  margin: 8px 0 0;
  padding: 10px 12px;
  border: 1px solid var(--lumina-border-light);
  border-radius: var(--lumina-radius-md);
  background: var(--lumina-bg-elevated);
  color: var(--lumina-text-regular);
  font-family: var(--lumina-font-mono);
  font-size: var(--lumina-font-size-xs);
  line-height: var(--lumina-line-height-relaxed);
  white-space: pre-wrap;
  word-break: break-all;
}

@media (max-width: 768px) {
  :deep(.el-table) {
    font-size: 12px;
  }

  .credential-row {
    flex-wrap: wrap;
  }
}
</style>
