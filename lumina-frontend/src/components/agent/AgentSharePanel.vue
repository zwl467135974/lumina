<template>
  <div class="agent-share-panel" v-loading="loading">
    <div class="share-toolbar">
      <span class="share-tip">{{ t('agent.share.description') }}</span>
      <el-button v-if="canManage" type="primary" size="small" @click="openCreate">
        {{ t('agent.share.create') }}
      </el-button>
    </div>

    <el-table :data="shares" size="small" stripe>
      <el-table-column prop="name" :label="t('agent.share.name')" min-width="130" show-overflow-tooltip />
      <el-table-column :label="t('agent.share.link')" min-width="240">
        <template #default="{ row }">
          <div class="link-cell">
            <span class="link-text">{{ fullLink(row) }}</span>
            <el-button link type="primary" size="small" @click="copy(fullLink(row))">
              {{ t('agent.share.copyLink') }}
            </el-button>
          </div>
        </template>
      </el-table-column>
      <el-table-column :label="t('agent.share.status')" width="100">
        <template #default="{ row }">
          <el-tag v-if="row.expired" type="danger" size="small">{{ t('agent.share.expired') }}</el-tag>
          <el-tag v-else-if="row.enabled" type="success" size="small">{{ t('agent.share.enabled') }}</el-tag>
          <el-tag v-else type="info" size="small">{{ t('common.disable') }}</el-tag>
        </template>
      </el-table-column>
      <el-table-column :label="t('agent.share.expiresAt')" width="165">
        <template #default="{ row }">{{ row.expiresAt || t('agent.share.neverExpires') }}</template>
      </el-table-column>
      <el-table-column :label="t('agent.share.actions')" width="210" fixed="right">
        <template #default="{ row }">
          <el-button link type="primary" size="small" @click="openEmbed(row)">
            {{ t('agent.share.embedCode') }}
          </el-button>
          <el-dropdown v-if="canManage" trigger="click" @command="(cmd: string) => onCommand(cmd, row)">
            <el-button link type="primary" size="small" class="more-btn">
              {{ t('common.actions') }}<el-icon class="el-icon--right"><ArrowDown /></el-icon>
            </el-button>
            <template #dropdown>
              <el-dropdown-menu>
                <el-dropdown-item command="edit">{{ t('agent.share.edit') }}</el-dropdown-item>
                <el-dropdown-item command="toggle">
                  {{ row.enabled ? t('common.disable') : t('common.enable') }}
                </el-dropdown-item>
                <el-dropdown-item command="rotate">{{ t('agent.share.rotate') }}</el-dropdown-item>
                <el-dropdown-item command="delete" divided>{{ t('common.delete') }}</el-dropdown-item>
              </el-dropdown-menu>
            </template>
          </el-dropdown>
        </template>
      </el-table-column>
      <template #empty>
        <el-empty :description="t('agent.share.empty')" :image-size="60" />
      </template>
    </el-table>

    <!-- 创建 / 编辑 -->
    <el-dialog v-model="formVisible" :title="editingId ? t('agent.share.edit') : t('agent.share.create')" width="480px">
      <el-form label-width="88px">
        <el-form-item :label="t('agent.share.name')">
          <el-input v-model="form.name" :placeholder="t('agent.share.namePlaceholder')" maxlength="100" clearable />
        </el-form-item>
        <el-form-item :label="t('agent.share.welcomeMessage')">
          <el-input
            v-model="form.welcomeMessage"
            type="textarea"
            :rows="3"
            maxlength="500"
            :placeholder="t('agent.share.welcomeMessagePlaceholder')"
          />
        </el-form-item>
        <el-form-item :label="t('agent.share.expiresAt')">
          <el-date-picker
            v-model="form.expiresAt"
            type="datetime"
            value-format="YYYY-MM-DD HH:mm:ss"
            :placeholder="t('agent.share.expiresAtPlaceholder')"
            clearable
            style="width: 100%"
          />
        </el-form-item>
        <el-form-item :label="t('agent.share.enabled')">
          <el-switch v-model="form.enabled" />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="formVisible = false">{{ t('agent.share.cancel') }}</el-button>
        <el-button type="primary" :loading="saving" @click="submitForm">{{ t('agent.share.save') }}</el-button>
      </template>
    </el-dialog>

    <!-- 嵌入代码 -->
    <el-dialog v-model="embedVisible" :title="t('agent.share.embedTitle')" width="580px">
      <p class="embed-tip">{{ t('agent.share.embedTip') }}</p>
      <div class="embed-label">{{ t('agent.share.linkLabel') }}</div>
      <div class="embed-code">{{ embedTarget ? fullLink(embedTarget) : '' }}</div>
      <div class="embed-label">{{ t('agent.share.embedCodeLabel') }}</div>
      <div class="embed-code">{{ embedSnippet }}</div>
      <template #footer>
        <el-button @click="embedVisible = false">{{ t('agent.share.cancel') }}</el-button>
        <el-button type="primary" @click="copy(embedSnippet)">{{ t('agent.share.copyLink') }}</el-button>
      </template>
    </el-dialog>
  </div>
</template>

<script setup lang="ts">
import { computed, onMounted, reactive, ref } from 'vue'
import { useI18n } from 'vue-i18n'
import { ElMessage, ElMessageBox } from 'element-plus'
import { ArrowDown } from '@element-plus/icons-vue'
import { copyText } from '@/utils/clipboard'
import { appOrigin } from '@/utils/base'
import { usePermissionStore } from '@/stores'
import {
  listAgentShares,
  createAgentShare,
  updateAgentShare,
  deleteAgentShare,
  rotateAgentShareToken,
  type AgentShareVO,
  type UpdateAgentShareDTO
} from '@/api/modules/agent-share'

const props = defineProps<{ agentId: number }>()

const { t } = useI18n()
const permissionStore = usePermissionStore()
const canManage = computed(() => permissionStore.hasPermission('agent:update'))

const loading = ref(false)
const saving = ref(false)
const shares = ref<AgentShareVO[]>([])

const formVisible = ref(false)
const editingId = ref<number | null>(null)
const form = reactive({
  name: '',
  welcomeMessage: '',
  expiresAt: '' as string | null,
  enabled: true
})

const embedVisible = ref(false)
const embedTarget = ref<AgentShareVO | null>(null)

// 分享链接 / 嵌入地址要带部署路径（子路径部署时 window.location.origin 不够）
const origin = () => appOrigin()
const fullLink = (share: AgentShareVO) => `${origin()}${share.sharePath}`

const embedSnippet = computed(() => {
  if (!embedTarget.value) return ''
  const title = (embedTarget.value.name || 'Lumina').replace(/"/g, '&quot;')
  return `<iframe src="${origin()}${embedTarget.value.embedPath}" width="100%" height="640" frameborder="0" allow="clipboard-write" title="${title}"></iframe>`
})

const loadShares = async () => {
  loading.value = true
  try {
    const res = await listAgentShares(props.agentId)
    shares.value = res.data || []
  } finally {
    loading.value = false
  }
}

const openCreate = () => {
  editingId.value = null
  form.name = ''
  form.welcomeMessage = ''
  form.expiresAt = null
  form.enabled = true
  formVisible.value = true
}

const openEdit = (row: AgentShareVO) => {
  editingId.value = row.id
  form.name = row.name
  form.welcomeMessage = row.welcomeMessage || ''
  form.expiresAt = row.expiresAt || null
  form.enabled = row.enabled
  formVisible.value = true
}

const submitForm = async () => {
  saving.value = true
  try {
    if (editingId.value) {
      const payload: UpdateAgentShareDTO = {
        name: form.name,
        welcomeMessage: form.welcomeMessage,
        enabled: form.enabled
      }
      if (form.expiresAt) {
        payload.expiresAt = form.expiresAt
      } else {
        payload.clearExpiresAt = true
      }
      await updateAgentShare(props.agentId, editingId.value, payload)
      ElMessage.success(t('agent.share.updated'))
    } else {
      await createAgentShare(props.agentId, {
        name: form.name || undefined,
        welcomeMessage: form.welcomeMessage,
        enabled: form.enabled,
        expiresAt: form.expiresAt || null
      })
      ElMessage.success(t('agent.share.created'))
    }
    formVisible.value = false
    await loadShares()
  } finally {
    saving.value = false
  }
}

const openEmbed = (row: AgentShareVO) => {
  embedTarget.value = row
  embedVisible.value = true
}

const onCommand = async (command: string, row: AgentShareVO) => {
  if (command === 'edit') {
    openEdit(row)
    return
  }
  if (command === 'toggle') {
    await updateAgentShare(props.agentId, row.id, { enabled: !row.enabled })
    ElMessage.success(row.enabled ? t('agent.share.disableSuccess') : t('agent.share.enableSuccess'))
    await loadShares()
    return
  }
  if (command === 'rotate') {
    try {
      await ElMessageBox.confirm(t('agent.share.rotateConfirm'), t('common.tips'), { type: 'warning' })
    } catch {
      return
    }
    await rotateAgentShareToken(props.agentId, row.id)
    ElMessage.success(t('agent.share.rotated'))
    await loadShares()
    return
  }
  if (command === 'delete') {
    try {
      await ElMessageBox.confirm(t('agent.share.deleteConfirm'), t('common.tips'), { type: 'warning' })
    } catch {
      return
    }
    await deleteAgentShare(props.agentId, row.id)
    ElMessage.success(t('agent.share.deleted'))
    await loadShares()
  }
}

const copy = async (text: string) => {
  if (await copyText(text)) {
    ElMessage.success(t('agent.share.copied'))
  } else {
    ElMessage.error(t('agent.share.copyFailed'))
  }
}

onMounted(loadShares)

defineExpose({ fullLink, embedSnippet, openEmbed, onCommand })
</script>

<style scoped lang="scss">
.agent-share-panel {
  min-height: 120px;
}

.share-toolbar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  margin-bottom: 12px;
}

.share-tip {
  color: var(--lumina-text-secondary);
  font-size: var(--lumina-font-size-sm);
}

.link-cell {
  display: flex;
  align-items: center;
  gap: 6px;
  min-width: 0;
}

.link-text {
  flex: 1;
  min-width: 0;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
  color: var(--lumina-text-regular);
  font-family: var(--lumina-font-mono);
  font-size: var(--lumina-font-size-xs);
}

.more-btn {
  margin-left: 8px;
}

.embed-tip {
  margin: 0 0 12px;
  color: var(--lumina-text-secondary);
  font-size: var(--lumina-font-size-sm);
  line-height: var(--lumina-line-height-relaxed);
}

.embed-label {
  margin: 10px 0 6px;
  color: var(--lumina-text-primary);
  font-size: var(--lumina-font-size-sm);
  font-weight: var(--lumina-font-weight-medium);
}

.embed-code {
  padding: 10px 12px;
  border: 1px solid var(--lumina-border-light);
  border-radius: var(--lumina-radius-md);
  background: var(--lumina-bg-elevated);
  color: var(--lumina-text-regular);
  font-family: var(--lumina-font-mono);
  font-size: var(--lumina-font-size-xs);
  line-height: var(--lumina-line-height-relaxed);
  word-break: break-all;
  white-space: pre-wrap;
}
</style>
