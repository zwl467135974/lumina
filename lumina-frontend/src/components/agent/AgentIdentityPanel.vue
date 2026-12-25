<template>
  <div class="agent-identity-panel" v-loading="loading">
    <template v-if="identity">
      <div class="identity-head">
        <div class="identity-tags">
          <span class="identity-label">{{ t('agent.identity.lifecycle') }}</span>
          <el-tag :type="lifecycleTagType(identity.lifecycleStatus)" size="small">
            {{ lifecycleLabel(identity.lifecycleStatus) }}
          </el-tag>
          <span v-if="identity.lifecycleReason" class="reason-text">{{ identity.lifecycleReason }}</span>
        </div>
        <div v-if="canManage" class="lifecycle-actions">
          <el-button v-for="action in lifecycleActions" :key="action.target" size="small"
                     :type="action.danger ? 'danger' : 'primary'" plain @click="changeLifecycle(action.target)">
            {{ action.label }}
          </el-button>
        </div>
      </div>

      <el-descriptions :column="2" border size="small" class="identity-desc">
        <el-descriptions-item :label="t('agent.identity.owner')">
          <template v-if="canManage">
            <el-input v-model="form.ownerUserId" size="small" :placeholder="t('agent.identity.ownerPlaceholder')" clearable />
          </template>
          <template v-else>
            {{ identity.ownerUsername || (identity.ownerUserId ? '#' + identity.ownerUserId : '-') }}
          </template>
        </el-descriptions-item>
        <el-descriptions-item :label="t('agent.identity.registeredAt')">
          {{ identity.registeredAt || '-' }}
        </el-descriptions-item>
        <el-descriptions-item :label="t('agent.identity.purpose')" :span="2">
          <el-input v-if="canManage" v-model="form.purpose" size="small" maxlength="500"
                    :placeholder="t('agent.identity.purposePlaceholder')" />
          <span v-else>{{ identity.purpose || '-' }}</span>
        </el-descriptions-item>
        <el-descriptions-item :label="t('agent.identity.permissionScope')" :span="2">
          <el-input v-if="canManage" v-model="form.permissionScope" size="small" maxlength="500"
                    :placeholder="t('agent.identity.permissionScopePlaceholder')" />
          <span v-else>{{ identity.permissionScope || '-' }}</span>
        </el-descriptions-item>
      </el-descriptions>
      <div v-if="canManage" class="identity-save">
        <el-button type="primary" size="small" :loading="saving" @click="saveIdentity">
          {{ t('agent.identity.save') }}
        </el-button>
      </div>

      <div class="cred-section">
        <div class="cred-head">
          <div>
            <span class="cred-title">{{ t('agent.identity.credentials') }}</span>
            <span class="cred-tip">{{ t('agent.identity.credentialsTip') }}</span>
          </div>
          <el-button v-if="canManage" type="primary" size="small" plain @click="openIssue">
            {{ t('agent.identity.issue') }}
          </el-button>
        </div>
        <el-table :data="credentials" size="small" stripe>
          <el-table-column prop="name" :label="t('agent.identity.credentialName')" min-width="130" show-overflow-tooltip />
          <el-table-column :label="t('agent.identity.prefix')" width="150">
            <template #default="{ row }"><span class="mono">{{ row.tokenPrefix }}…</span></template>
          </el-table-column>
          <el-table-column :label="t('agent.identity.credentialStatus')" width="90">
            <template #default="{ row }">
              <el-tag v-if="row.revoked" type="danger" size="small">{{ t('agent.identity.statusRevoked') }}</el-tag>
              <el-tag v-else-if="row.expired" type="info" size="small">{{ t('agent.identity.statusExpired') }}</el-tag>
              <el-tag v-else type="success" size="small">{{ t('agent.identity.statusValid') }}</el-tag>
            </template>
          </el-table-column>
          <el-table-column :label="t('agent.identity.expiresAt')" width="165">
            <template #default="{ row }">{{ row.expiresAt || '-' }}</template>
          </el-table-column>
          <el-table-column :label="t('agent.identity.lastUsedAt')" width="165">
            <template #default="{ row }">{{ row.lastUsedAt || '-' }}</template>
          </el-table-column>
          <el-table-column v-if="canManage" :label="t('agent.share.actions')" width="90" fixed="right">
            <template #default="{ row }">
              <el-button v-if="!row.revoked" link type="danger" size="small" @click="revoke(row)">
                {{ t('agent.identity.revoke') }}
              </el-button>
            </template>
          </el-table-column>
          <template #empty>
            <el-empty :description="t('agent.identity.emptyCredentials')" :image-size="48" />
          </template>
        </el-table>
      </div>
    </template>

    <!-- 签发凭据 -->
    <el-dialog v-model="issueVisible" :title="t('agent.identity.issueTitle')" width="440px">
      <el-form label-width="88px">
        <el-form-item :label="t('agent.identity.credentialName')">
          <el-input v-model="issueForm.name" maxlength="100" :placeholder="t('agent.identity.credentialNamePlaceholder')" />
        </el-form-item>
        <el-form-item :label="t('agent.identity.ttl')">
          <el-select v-model="issueForm.ttlSeconds" style="width: 100%">
            <el-option :value="3600" :label="t('agent.identity.ttl1h')" />
            <el-option :value="21600" :label="t('agent.identity.ttl6h')" />
            <el-option :value="86400" :label="t('agent.identity.ttl24h')" />
          </el-select>
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="issueVisible = false">{{ t('agent.identity.close') }}</el-button>
        <el-button type="primary" :loading="issuing" @click="submitIssue">{{ t('agent.identity.issue') }}</el-button>
      </template>
    </el-dialog>

    <!-- 明文只显示一次 -->
    <el-dialog v-model="tokenVisible" :title="t('agent.identity.issuedTitle')" width="520px">
      <div class="token-box">
        <span class="mono token-text">{{ issuedToken }}</span>
        <el-button size="small" type="primary" @click="copy(issuedToken)">{{ t('agent.identity.copy') }}</el-button>
      </div>
      <template #footer>
        <el-button type="primary" @click="tokenVisible = false">{{ t('agent.identity.close') }}</el-button>
      </template>
    </el-dialog>
  </div>
</template>

<script setup lang="ts">
import { computed, onMounted, reactive, ref } from 'vue'
import { useI18n } from 'vue-i18n'
import { ElMessage, ElMessageBox } from 'element-plus'
import { copyText } from '@/utils/clipboard'
import { usePermissionStore } from '@/stores'
import {
  getAgentIdentity,
  updateAgentIdentity,
  listAgentCredentials,
  issueAgentCredential,
  revokeAgentCredential,
  type AgentIdentityVO,
  type AgentCredentialVO,
  type AgentLifecycleStatus
} from '@/api/modules/agent-identity'

const props = defineProps<{ agentId: number }>()

const { t } = useI18n()
const permissionStore = usePermissionStore()
const canManage = computed(() => permissionStore.hasPermission('agent:update'))

const loading = ref(false)
const saving = ref(false)
const issuing = ref(false)
const identity = ref<AgentIdentityVO | null>(null)
const credentials = ref<AgentCredentialVO[]>([])

const form = reactive({
  ownerUserId: '' as string,
  purpose: '',
  permissionScope: ''
})

const issueVisible = ref(false)
const issueForm = reactive({ name: '', ttlSeconds: 3600 })
const tokenVisible = ref(false)
const issuedToken = ref('')

interface LifecycleAction {
  target: AgentLifecycleStatus
  label: string
  danger?: boolean
}

const lifecycleActions = computed<LifecycleAction[]>(() => {
  const status = identity.value?.lifecycleStatus || 'ACTIVE'
  if (status === 'DRAFT') {
    return [
      { target: 'ACTIVE', label: t('agent.identity.activate') },
      { target: 'RETIRED', label: t('agent.identity.retire'), danger: true }
    ]
  }
  if (status === 'ACTIVE') {
    return [
      { target: 'SUSPENDED', label: t('agent.identity.suspend'), danger: true },
      { target: 'RETIRED', label: t('agent.identity.retire'), danger: true }
    ]
  }
  if (status === 'SUSPENDED') {
    return [
      { target: 'ACTIVE', label: t('agent.identity.reactivate') },
      { target: 'RETIRED', label: t('agent.identity.retire'), danger: true }
    ]
  }
  return []
})

const lifecycleTagType = (status: string) => {
  if (status === 'ACTIVE') return 'success'
  if (status === 'SUSPENDED') return 'warning'
  if (status === 'RETIRED') return 'danger'
  return 'info'
}

const lifecycleLabel = (status: string) => {
  if (status === 'ACTIVE') return t('agent.identity.statusActive')
  if (status === 'SUSPENDED') return t('agent.identity.statusSuspended')
  if (status === 'RETIRED') return t('agent.identity.statusRetired')
  return t('agent.identity.statusDraft')
}

const loadAll = async () => {
  loading.value = true
  try {
    const res = await getAgentIdentity(props.agentId)
    identity.value = res.data
    form.ownerUserId = res.data?.ownerUserId ? String(res.data.ownerUserId) : ''
    form.purpose = res.data?.purpose || ''
    form.permissionScope = res.data?.permissionScope || ''
    if (canManage.value) {
      const credRes = await listAgentCredentials(props.agentId)
      credentials.value = credRes.data || []
    }
  } finally {
    loading.value = false
  }
}

const saveIdentity = async () => {
  saving.value = true
  try {
    const rawOwner = form.ownerUserId.trim()
    const payload: Record<string, unknown> = {
      purpose: form.purpose,
      permissionScope: form.permissionScope
    }
    if (rawOwner === '') {
      // 只有原本有负责人才发送清空（0）
      if (identity.value?.ownerUserId != null) payload.ownerUserId = 0
    } else {
      const parsed = Number(rawOwner)
      if (!Number.isInteger(parsed) || parsed <= 0) {
        ElMessage.warning(t('agent.identity.ownerInvalid'))
        return
      }
      payload.ownerUserId = parsed
    }
    const res = await updateAgentIdentity(props.agentId, payload)
    identity.value = res.data
    form.ownerUserId = res.data?.ownerUserId ? String(res.data.ownerUserId) : ''
    form.purpose = res.data?.purpose || ''
    form.permissionScope = res.data?.permissionScope || ''
    ElMessage.success(t('agent.identity.saved'))
  } finally {
    saving.value = false
  }
}

const changeLifecycle = async (target: AgentLifecycleStatus) => {
  let reason = ''
  try {
    const result = await ElMessageBox.prompt(t('agent.identity.lifecycleReasonPlaceholder'),
      t('agent.identity.lifecycleReasonTitle'), {
        confirmButtonText: t('common.confirm'),
        cancelButtonText: t('common.cancel'),
        inputPlaceholder: t('agent.identity.lifecycleReasonPlaceholder')
      })
    reason = (result as { value?: string }).value || ''
  } catch {
    return
  }
  const res = await updateAgentIdentity(props.agentId, { lifecycleStatus: target, lifecycleReason: reason })
  identity.value = res.data
  ElMessage.success(t('agent.identity.lifecycleChanged'))
  await loadAll()
}

const openIssue = () => {
  issueForm.name = ''
  issueForm.ttlSeconds = 3600
  issueVisible.value = true
}

const submitIssue = async () => {
  issuing.value = true
  try {
    const res = await issueAgentCredential(props.agentId, {
      name: issueForm.name || undefined,
      ttlSeconds: issueForm.ttlSeconds
    })
    issueVisible.value = false
    issuedToken.value = res.data?.token || ''
    tokenVisible.value = true
    ElMessage.success(t('agent.identity.issued'))
    const credRes = await listAgentCredentials(props.agentId)
    credentials.value = credRes.data || []
  } finally {
    issuing.value = false
  }
}

const revoke = async (row: AgentCredentialVO) => {
  try {
    await ElMessageBox.confirm(t('agent.identity.revokeConfirm'), t('common.tips'), { type: 'warning' })
  } catch {
    return
  }
  await revokeAgentCredential(props.agentId, row.credentialId)
  ElMessage.success(t('agent.identity.revoked'))
  const credRes = await listAgentCredentials(props.agentId)
  credentials.value = credRes.data || []
}

const copy = async (text: string) => {
  if (await copyText(text)) {
    ElMessage.success(t('agent.identity.copied'))
  } else {
    ElMessage.error(t('agent.identity.copyFailed'))
  }
}

onMounted(loadAll)

defineExpose({ changeLifecycle, revoke, submitIssue })
</script>

<style scoped lang="scss">
.agent-identity-panel {
  min-height: 120px;
}

.identity-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  margin-bottom: 12px;
  flex-wrap: wrap;
}

.identity-tags {
  display: flex;
  align-items: center;
  gap: 8px;
  min-width: 0;
}

.identity-label {
  color: var(--lumina-text-secondary);
  font-size: var(--lumina-font-size-sm);
}

.reason-text {
  color: var(--lumina-text-muted);
  font-size: var(--lumina-font-size-xs);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
  max-width: 360px;
}

.lifecycle-actions {
  display: flex;
  gap: 8px;
}

.identity-desc {
  margin-bottom: 12px;
}

.identity-save {
  display: flex;
  justify-content: flex-end;
  margin-bottom: 18px;
}

.cred-section {
  border-top: 1px solid var(--lumina-border-lighter);
  padding-top: 14px;
}

.cred-head {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: 12px;
  margin-bottom: 10px;
}

.cred-title {
  color: var(--lumina-text-primary);
  font-weight: var(--lumina-font-weight-medium);
  margin-right: 8px;
}

.cred-tip {
  color: var(--lumina-text-secondary);
  font-size: var(--lumina-font-size-xs);
  line-height: var(--lumina-line-height-relaxed);
}

.mono {
  font-family: var(--lumina-font-mono);
  font-size: var(--lumina-font-size-xs);
}

.token-box {
  display: flex;
  align-items: center;
  gap: 10px;
  padding: 12px;
  border: 1px solid var(--lumina-border-light);
  border-radius: var(--lumina-radius-md);
  background: var(--lumina-bg-elevated);
}

.token-text {
  flex: 1;
  word-break: break-all;
  color: var(--lumina-text-primary);
}
</style>
