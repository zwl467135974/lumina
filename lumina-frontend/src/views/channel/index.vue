<template>
  <div class="channel-page">
    <PageHeader :title="t('channel.title')" :description="t('channel.description')">
      <template #actions>
        <el-button type="primary" @click="handleCreate">
          <el-icon><Plus /></el-icon>
          {{ t('channel.create') }}
        </el-button>
      </template>
    </PageHeader>

    <el-card v-loading="loading">
      <el-table :data="list" stripe>
        <el-table-column prop="name" :label="t('channel.name')" min-width="110" show-overflow-tooltip />
        <el-table-column prop="channelType" :label="t('channel.type')" width="92">
          <template #default="{ row }">
            <el-tag :type="typeTag(row.channelType)" size="small">{{ typeLabel(row.channelType) }}</el-tag>
          </template>
        </el-table-column>
        <el-table-column prop="agentName" :label="t('channel.agent')" width="110" show-overflow-tooltip>
          <template #default="{ row }">{{ row.agentName || `#${row.agentId}` }}</template>
        </el-table-column>
        <el-table-column :label="t('channel.callback')" min-width="200" show-overflow-tooltip>
          <template #default="{ row }">
            <code class="mono-text">{{ joinCallbackUrl(row.callbackPath, origin) }}</code>
          </template>
        </el-table-column>
        <el-table-column :label="t('channel.anonymous')" width="92">
          <template #default="{ row }">
            <el-tag :type="row.allowUnbound === 1 ? 'warning' : 'info'" size="small">
              {{ row.allowUnbound === 1 ? t('channel.allowUnbound') : t('channel.bindRequired') }}
            </el-tag>
          </template>
        </el-table-column>
        <el-table-column prop="enabled" :label="t('common.status')" width="78">
          <template #default="{ row }">
            <el-tag :type="row.enabled === 1 ? 'success' : 'info'" size="small">
              {{ row.enabled === 1 ? t('channel.enabled') : t('channel.disabled') }}
            </el-tag>
          </template>
        </el-table-column>
        <el-table-column prop="createTime" :label="t('channel.createTime')" width="146">
          <template #default="{ row }">{{ formatTime(row.createTime) }}</template>
        </el-table-column>
        <el-table-column :label="t('common.actions')" width="190" fixed="right">
          <template #default="{ row }">
            <el-button link type="primary" @click="handleCopy(row)">{{ t('channel.copyCallback') }}</el-button>
            <el-button link type="primary" @click="handleEdit(row)">{{ t('common.edit') }}</el-button>
            <el-dropdown trigger="click" @command="(cmd: string) => handleRowCommand(cmd, row)">
              <el-button link type="primary">
                {{ t('common.more') }}
                <el-icon class="el-icon--right"><ArrowDown /></el-icon>
              </el-button>
              <template #dropdown>
                <el-dropdown-menu>
                  <el-dropdown-item command="verify">{{ t('channel.verify') }}</el-dropdown-item>
                  <el-dropdown-item command="rotate">{{ t('channel.rotateCallback') }}</el-dropdown-item>
                  <el-dropdown-item command="toggle">{{ row.enabled === 1 ? t('channel.disable') : t('channel.enable') }}</el-dropdown-item>
                  <el-dropdown-item command="identities">{{ t('channel.identities') }}</el-dropdown-item>
                  <el-dropdown-item command="conversations">{{ t('channel.conversations') }}</el-dropdown-item>
                  <el-dropdown-item command="delete" divided>{{ t('common.delete') }}</el-dropdown-item>
                </el-dropdown-menu>
              </template>
            </el-dropdown>
          </template>
        </el-table-column>
      </el-table>
      <el-empty v-if="!loading && !list.length" :description="t('channel.empty')">
        <el-button type="primary" @click="handleCreate">{{ t('channel.create') }}</el-button>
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

    <!-- 新建 / 编辑 -->
    <el-dialog
      v-model="formDialogVisible"
      :title="editing ? t('channel.edit') : t('channel.create')"
      width="680px"
      :close-on-click-modal="false"
      @close="handleFormDialogClose"
    >
      <el-alert v-if="editing" type="info" :closable="false" show-icon class="edit-alert">
        {{ t('channel.secretsEditHint', { keys: (editingChannel?.secretKeys ?? []).join(', ') || t('channel.notConfigured') }) }}
      </el-alert>
      <!-- 凭据规则随平台切换（computed）：关掉 validate-on-rule-change，否则一换平台整张表立刻校验 -->
      <el-form ref="formRef" :model="formData" :rules="formRules" :validate-on-rule-change="false" label-width="130px">
        <el-form-item :label="t('channel.name')" prop="name">
          <el-input v-model="formData.name" :placeholder="t('channel.namePlaceholder')" maxlength="100" />
        </el-form-item>
        <el-form-item :label="t('channel.type')" prop="channelType">
          <el-radio-group v-model="formData.channelType" :disabled="editing" @change="onTypeChange">
            <el-radio-button v-for="type in CHANNEL_TYPES" :key="type" :value="type">{{ typeLabel(type) }}</el-radio-button>
          </el-radio-group>
        </el-form-item>
        <el-form-item :label="t('channel.agent')" prop="agentId">
          <el-select v-model="formData.agentId" filterable :placeholder="t('channel.agentPlaceholder')" style="width: 100%">
            <el-option v-for="a in agents" :key="a.agentId" :label="a.agentName" :value="a.agentId" />
          </el-select>
        </el-form-item>

        <el-divider content-position="left">{{ t('channel.secrets') }}</el-divider>
        <el-form-item
          v-for="field in secretFields"
          :key="field.key"
          :label="field.key"
          :prop="`secrets.${field.key}`"
          :required="field.required"
        >
          <el-input
            v-model="formData.secrets[field.key]"
            type="password"
            show-password
            autocomplete="new-password"
            :placeholder="secretPlaceholder(field)"
          />
          <div class="form-tip">{{ t(`channel.secretHints.${field.key}`) }}</div>
        </el-form-item>

        <el-divider content-position="left">{{ t('channel.behavior') }}</el-divider>
        <el-form-item :label="t('channel.anonymous')" prop="allowUnbound">
          <el-switch v-model="formData.allowUnbound" />
          <div class="form-tip">{{ t('channel.allowUnboundTip') }}</div>
        </el-form-item>
        <el-form-item :label="t('channel.sessionMode')" prop="sessionMode">
          <el-select v-model="formData.sessionMode" style="width: 100%">
            <el-option v-for="mode in SESSION_MODES" :key="mode" :label="mode" :value="mode" />
          </el-select>
          <div class="form-tip">{{ t('channel.sessionModeTip') }}</div>
        </el-form-item>
        <el-form-item :label="t('channel.sessionTimeout')" prop="sessionTimeoutMinutes">
          <el-input-number v-model="formData.sessionTimeoutMinutes" :min="1" :max="10080" />
          <div class="form-tip">{{ t('channel.sessionTimeoutTip') }}</div>
        </el-form-item>
        <el-form-item :label="t('channel.welcomeMessage')" prop="welcomeMessage">
          <el-input
            v-model="formData.welcomeMessage"
            type="textarea"
            :rows="2"
            :placeholder="t('channel.welcomeMessagePlaceholder')"
            maxlength="500"
          />
        </el-form-item>
        <el-form-item :label="t('channel.remark')" prop="remark">
          <el-input v-model="formData.remark" maxlength="500" />
        </el-form-item>
        <el-form-item :label="t('common.status')" prop="enabled">
          <el-switch v-model="formData.enabled" />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="formDialogVisible = false">{{ t('common.cancel') }}</el-button>
        <el-button type="primary" :loading="submitting" @click="handleSubmit">{{ t('common.ok') }}</el-button>
      </template>
    </el-dialog>

    <!-- 回调地址 + 平台侧配置步骤 -->
    <el-dialog v-model="callbackDialogVisible" :title="t('channel.callback')" width="680px" @close="clearCallback">
      <el-alert type="warning" :closable="false" show-icon class="credential-alert">
        {{ t('channel.callbackOnce') }}
      </el-alert>
      <div class="credential-row">
        <span class="credential-label">{{ t('channel.callback') }}</span>
        <code class="credential-value">{{ callback.url }}</code>
        <el-button type="primary" plain size="small" @click="copy(callback.url)">
          <el-icon><CopyDocument /></el-icon>
          {{ t('common.copy') }}
        </el-button>
      </div>
      <div class="setup-title">{{ t('channel.setupTitle') }}</div>
      <ol class="setup-steps">
        <li v-for="(step, index) in setupSteps" :key="index">{{ step }}</li>
      </ol>
      <template #footer>
        <el-button type="primary" @click="callbackDialogVisible = false">{{ t('channel.savedConfirm') }}</el-button>
      </template>
    </el-dialog>

    <!-- 账号绑定 -->
    <el-dialog v-model="identitiesVisible" :title="`${activeChannel?.name ?? ''} · ${t('channel.identities')}`" width="820px">
      <el-table v-loading="identitiesLoading" :data="identities" max-height="420">
        <el-table-column prop="platformUserId" :label="t('channel.platformUser')" min-width="160" show-overflow-tooltip>
          <template #default="{ row }">
            <span>{{ row.platformUserName || row.platformUserId }}</span>
            <span v-if="row.platformUserName" class="secondary-text">（{{ row.platformUserId }}）</span>
          </template>
        </el-table-column>
        <el-table-column prop="username" :label="t('channel.luminaUser')" min-width="110">
          <template #default="{ row }">{{ row.username || `#${row.userId}` }}</template>
        </el-table-column>
        <el-table-column prop="boundAt" :label="t('channel.boundAt')" width="146">
          <template #default="{ row }">{{ formatTime(row.boundAt) }}</template>
        </el-table-column>
        <el-table-column prop="lastSeenAt" :label="t('channel.lastSeenAt')" width="146">
          <template #default="{ row }">{{ formatTime(row.lastSeenAt) }}</template>
        </el-table-column>
        <el-table-column :label="t('common.actions')" width="80" fixed="right">
          <template #default="{ row }">
            <el-button link type="danger" @click="handleUnbind(row)">{{ t('channel.unbind') }}</el-button>
          </template>
        </el-table-column>
      </el-table>
      <div v-if="identityPagination.total > 0" class="pagination-wrapper">
        <el-pagination
          v-model:current-page="identityPagination.pageNum"
          :page-size="identityPagination.pageSize"
          :total="identityPagination.total"
          layout="total, prev, pager, next"
          @current-change="loadIdentities"
        />
      </div>
    </el-dialog>

    <!-- 会话记录 -->
    <el-dialog v-model="conversationsVisible" :title="`${activeChannel?.name ?? ''} · ${t('channel.conversations')}`" width="860px">
      <el-table v-loading="conversationsLoading" :data="conversations" max-height="420">
        <el-table-column prop="platformChatId" :label="t('channel.platformChat')" min-width="170" show-overflow-tooltip>
          <template #default="{ row }"><code class="mono-text">{{ row.platformChatId }}</code></template>
        </el-table-column>
        <el-table-column prop="platformUserId" :label="t('channel.platformUser')" min-width="140" show-overflow-tooltip />
        <el-table-column prop="conversationUuid" :label="t('channel.conversationUuid')" min-width="200" show-overflow-tooltip>
          <template #default="{ row }"><code class="mono-text">{{ row.conversationUuid }}</code></template>
        </el-table-column>
        <el-table-column prop="messageCount" :label="t('channel.messageCount')" width="84" align="right" />
        <el-table-column prop="lastActiveAt" :label="t('channel.lastActiveAt')" width="146">
          <template #default="{ row }">{{ formatTime(row.lastActiveAt) }}</template>
        </el-table-column>
      </el-table>
      <div v-if="conversationPagination.total > 0" class="pagination-wrapper">
        <el-pagination
          v-model:current-page="conversationPagination.pageNum"
          :page-size="conversationPagination.pageSize"
          :total="conversationPagination.total"
          layout="total, prev, pager, next"
          @current-change="loadConversations"
        />
      </div>
    </el-dialog>
  </div>
</template>

<script setup lang="ts">

defineOptions({ name: 'AgentChannels' })
import { computed, reactive, ref, onMounted } from 'vue'
import { useI18n } from 'vue-i18n'
import { ElMessage, ElMessageBox, type FormInstance, type FormRules } from 'element-plus'
import { Plus, ArrowDown, CopyDocument } from '@element-plus/icons-vue'
import {
  listChannels, createChannel, updateChannel, deleteChannel, rotateChannelToken, verifyChannel,
  listChannelIdentities, unbindChannelIdentity, listChannelConversations,
  type ChannelType, type ChannelConversationVO, type ChannelIdentityVO, type InboundChannelVO
} from '@/api/modules/channel'
import { listAgents } from '@/api/modules/agent'
import type { AgentVO } from '@/types/api'
import { copyText } from '@/utils/clipboard'
import { appOrigin } from '@/utils/base'
import { formatDate } from '@/utils/format'
import { PageHeader } from '@/components/common'
import {
  buildCreatePayload, buildUpdatePayload, callbackUrl as joinCallbackUrl, emptyChannelForm, formFromChannel,
  resetSecretFields, secretsTouched, SECRET_FIELDS, SESSION_MODES, setupSteps as splitSteps,
  type ChannelFormState, type SecretField
} from './channel-form'

const CHANNEL_TYPES: ChannelType[] = ['DINGTALK', 'WECOM', 'FEISHU']
const TYPE_TAG: Record<ChannelType, 'primary' | 'success' | 'warning'> = {
  DINGTALK: 'primary', WECOM: 'success', FEISHU: 'warning'
}

const { t } = useI18n()
const loading = ref(false)
const list = ref<InboundChannelVO[]>([])
const agents = ref<AgentVO[]>([])
const pagination = reactive({ pageNum: 1, pageSize: 20, total: 0 })
// 回调地址要带部署路径（子路径部署时 window.location.origin 不够）
const origin = appOrigin()

// 新建 / 编辑对话框
const formDialogVisible = ref(false)
const submitting = ref(false)
const editing = ref(false)
const editingChannel = ref<InboundChannelVO | null>(null)
const formRef = ref<FormInstance>()
const formData = reactive<ChannelFormState>(emptyChannelForm())

// 回调地址对话框
const callbackDialogVisible = ref(false)
const callback = reactive({ url: '', type: 'DINGTALK' as ChannelType })

// 账号绑定 / 会话记录
const activeChannel = ref<InboundChannelVO | null>(null)
const identitiesVisible = ref(false)
const identities = ref<ChannelIdentityVO[]>([])
const identitiesLoading = ref(false)
const identityPagination = reactive({ pageNum: 1, pageSize: 10, total: 0 })
const conversationsVisible = ref(false)
const conversations = ref<ChannelConversationVO[]>([])
const conversationsLoading = ref(false)
const conversationPagination = reactive({ pageNum: 1, pageSize: 10, total: 0 })

const typeLabel = (type: ChannelType) => t(`channel.type${type.charAt(0)}${type.slice(1).toLowerCase()}`)

/** 表格插槽里的 row 是 any：这里收窄，避免用任意字符串索引类型表 */
const typeTag = (type: ChannelType) => TYPE_TAG[type] ?? 'info'

const secretFields = computed<SecretField[]>(() => SECRET_FIELDS[formData.channelType])

const setupSteps = computed(() => splitSteps(t(`channel.setup${callback.type.charAt(0)}${callback.type.slice(1).toLowerCase()}`)))

// 凭据规则随平台切换：只校验当前平台的必填项（编辑态留空 = 不改）
const formRules = computed<FormRules>(() => {
  const rules: FormRules = {
    name: [{ required: true, message: t('channel.nameRequired'), trigger: 'blur' }],
    agentId: [{ required: true, message: t('channel.agentRequired'), trigger: 'change' }]
  }
  for (const field of secretFields.value) {
    rules[`secrets.${field.key}`] = field.required ? [{
      validator: (_rule: unknown, value: string, callback: (error?: Error) => void) => {
        // 编辑态整体留空是合法的（保持原凭据）；但只要动了凭据，必填项就得齐全
        if (editing.value && !secretsTouched(formData)) return callback()
        if ((value ?? '').trim()) return callback()
        callback(new Error(t('channel.secretRequired', { key: field.key })))
      },
      trigger: 'blur'
    }] : []
  }
  return rules
})

/** 编辑态已配置的键留空即不改；创建态选填项标"选填" */
function secretPlaceholder(field: SecretField): string {
  if (editing.value && editingChannel.value?.secretKeys?.includes(field.key)) {
    return t('channel.secretKeep')
  }
  return field.required ? t('channel.secretRequiredPlaceholder') : t('channel.secretOptional')
}

// 列表里到分钟就够了（到秒会把列撑到换行）
const formatTime = (dt?: string) => (dt ? formatDate(dt, 'YYYY-MM-DD HH:mm') : '-')

async function loadData() {
  loading.value = true
  try {
    const res = await listChannels({ pageNum: pagination.pageNum, pageSize: pagination.pageSize })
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
  editing.value = false
  editingChannel.value = null
  Object.assign(formData, emptyChannelForm())
  formDialogVisible.value = true
}

function handleEdit(row: InboundChannelVO) {
  editing.value = true
  editingChannel.value = row
  Object.assign(formData, formFromChannel(row))
  formDialogVisible.value = true
}

function onTypeChange() {
  resetSecretFields(formData)
  // 另一平台的字段已卸载，连带清掉它留下的校验提示
  formRef.value?.clearValidate()
}

async function handleSubmit() {
  if (!formRef.value) return
  await formRef.value.validate(async (valid) => {
    if (!valid) return
    // 编辑态动了凭据就必须把必填项填齐（规则只在单字段上看不到"其它必填项是否留空"）
    if (editing.value && secretsTouched(formData)) {
      const missing = SECRET_FIELDS[formData.channelType]
        .filter(field => field.required && !(formData.secrets[field.key] ?? '').trim())
        .map(field => field.key)
      if (missing.length) {
        ElMessage.warning(t('channel.secretsIncomplete', { keys: missing.join(', ') }))
        return
      }
    }
    submitting.value = true
    try {
      if (editing.value && editingChannel.value) {
        const payload = buildUpdatePayload(formData)
        if (!payload) return
        await updateChannel(editingChannel.value.id, payload)
        formDialogVisible.value = false
        ElMessage.success(t('channel.editSuccess'))
        loadData()
      } else {
        const payload = buildCreatePayload(formData)
        if (!payload) return
        const res = await createChannel(payload)
        formDialogVisible.value = false
        ElMessage.success(t('channel.createSuccess'))
        if (res.data?.callbackPath) showCallback(res.data)
        loadData()
      }
    } catch (error) {
      console.error('保存通道失败:', error)
    } finally {
      submitting.value = false
    }
  })
}

function handleFormDialogClose() {
  formRef.value?.resetFields()
  resetSecretFields(formData)
}

function showCallback(channel: Pick<InboundChannelVO, 'callbackPath' | 'channelType'>) {
  callback.url = joinCallbackUrl(channel.callbackPath, origin)
  callback.type = channel.channelType
  callbackDialogVisible.value = true
}

function clearCallback() {
  callback.url = ''
}

async function copy(text: string) {
  if (await copyText(text)) {
    ElMessage.success(t('common.copySuccess'))
  } else {
    ElMessage.error(t('channel.copyFailed'))
  }
}

function handleCopy(row: InboundChannelVO) {
  copy(joinCallbackUrl(row.callbackPath, origin))
}

async function confirm(message: string): Promise<boolean> {
  try {
    await ElMessageBox.confirm(message, t('common.tip'), { type: 'warning' })
    return true
  } catch {
    return false
  }
}

async function handleRowCommand(cmd: string, row: InboundChannelVO) {
  if (cmd === 'verify') {
    await handleVerify(row)
  } else if (cmd === 'rotate') {
    await handleRotate(row)
  } else if (cmd === 'toggle') {
    await handleToggle(row)
  } else if (cmd === 'identities') {
    await openIdentities(row)
  } else if (cmd === 'conversations') {
    await openConversations(row)
  } else if (cmd === 'delete') {
    await handleDelete(row)
  }
}

/** 调用平台接口验证凭据：结果用对话框展示（平台返回的说明可能较长） */
async function handleVerify(row: InboundChannelVO) {
  ElMessage.info(t('channel.verifying'))
  try {
    const res = await verifyChannel(row.id)
    const verified = res.data?.verified === true
    await ElMessageBox.alert(
      res.data?.detail ?? '',
      verified ? t('channel.verifySuccess') : t('channel.verifyFailed'),
      { type: verified ? 'success' : 'error', confirmButtonText: t('common.ok') }
    )
  } catch (error) {
    console.error('验证凭据失败:', error)
  }
}

async function handleRotate(row: InboundChannelVO) {
  if (!await confirm(t('channel.rotateCallbackConfirm', { name: row.name }))) return
  const res = await rotateChannelToken(row.id)
  ElMessage.success(t('channel.rotateCallbackSuccess'))
  if (res.data?.callbackPath) showCallback(res.data)
  loadData()
}

/** 启用 / 停用走更新接口：带上当前的全部可改字段（不传 secrets 即不改凭据） */
async function handleToggle(row: InboundChannelVO) {
  const enable = row.enabled !== 1
  await updateChannel(row.id, {
    name: row.name,
    agentId: row.agentId,
    allowUnbound: row.allowUnbound === 1,
    sessionMode: row.sessionMode,
    sessionTimeoutMinutes: row.sessionTimeoutMinutes,
    welcomeMessage: row.welcomeMessage ?? '',
    remark: row.remark ?? '',
    enabled: enable
  })
  ElMessage.success(enable ? t('channel.enableSuccess') : t('channel.disableSuccess'))
  loadData()
}

async function openIdentities(row: InboundChannelVO) {
  activeChannel.value = row
  identityPagination.pageNum = 1
  identityPagination.total = 0
  identities.value = []
  identitiesVisible.value = true
  await loadIdentities()
}

async function loadIdentities() {
  if (!activeChannel.value) return
  identitiesLoading.value = true
  try {
    const res = await listChannelIdentities(activeChannel.value.id, {
      pageNum: identityPagination.pageNum, pageSize: identityPagination.pageSize
    })
    identities.value = res.data.list || []
    identityPagination.total = res.data.total || 0
  } catch { identities.value = [] }
  finally { identitiesLoading.value = false }
}

async function handleUnbind(row: ChannelIdentityVO) {
  if (!activeChannel.value) return
  const name = row.username || row.platformUserId
  if (!await confirm(t('channel.unbindConfirm', { name }))) return
  await unbindChannelIdentity(activeChannel.value.id, row.id)
  ElMessage.success(t('channel.unbindSuccess'))
  loadIdentities()
}

async function openConversations(row: InboundChannelVO) {
  activeChannel.value = row
  conversationPagination.pageNum = 1
  conversationPagination.total = 0
  conversations.value = []
  conversationsVisible.value = true
  await loadConversations()
}

async function loadConversations() {
  if (!activeChannel.value) return
  conversationsLoading.value = true
  try {
    const res = await listChannelConversations(activeChannel.value.id, {
      pageNum: conversationPagination.pageNum, pageSize: conversationPagination.pageSize
    })
    conversations.value = res.data.list || []
    conversationPagination.total = res.data.total || 0
  } catch { conversations.value = [] }
  finally { conversationsLoading.value = false }
}

async function handleDelete(row: InboundChannelVO) {
  if (!await confirm(t('channel.deleteConfirm', { name: row.name }))) return
  await deleteChannel(row.id)
  ElMessage.success(t('common.deleteSuccess'))
  loadData()
}

defineExpose({
  formData, callback, editing, formDialogVisible, callbackDialogVisible, identitiesVisible, conversationsVisible,
  formRules, identities, conversations, handleCreate, handleEdit, onTypeChange, handleSubmit, handleRowCommand,
  handleCopy, handleVerify, handleRotate, handleToggle, handleUnbind, handleDelete, clearCallback, copy
})

onMounted(() => {
  loadData()
  loadAgents()
})
</script>

<style scoped>
.channel-page { padding: 0; }

.mono-text {
  font-family: var(--lumina-font-mono);
  color: var(--lumina-text-secondary);
}

.secondary-text {
  color: var(--lumina-text-secondary);
  font-size: 12px;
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
.edit-alert { margin-bottom: 16px; }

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

.setup-title {
  margin-top: 16px;
  font-weight: 600;
  color: var(--lumina-text-primary);
}

.setup-steps {
  margin: 8px 0 0;
  padding-left: 20px;
  color: var(--lumina-text-regular);
  line-height: var(--lumina-line-height-relaxed);
}
.setup-steps li + li { margin-top: 6px; }

@media (max-width: 768px) {
  :deep(.el-table) {
    font-size: 12px;
  }

  .credential-row {
    flex-wrap: wrap;
  }
}
</style>
