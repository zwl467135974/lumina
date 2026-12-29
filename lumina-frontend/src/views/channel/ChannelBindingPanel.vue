<template>
  <div class="binding-panel">
    <div class="binding-desc">{{ t('binding.description') }}</div>

    <el-table v-loading="loading" :data="rows" stripe>
      <el-table-column :label="t('binding.channel')" min-width="180" show-overflow-tooltip>
        <template #default="{ row }">{{ row.name }}</template>
      </el-table-column>
      <el-table-column :label="t('channel.type')" width="110">
        <template #default="{ row }">
          <el-tag :type="typeTag(row.channelType)" size="small">{{ typeLabel(row.channelType) }}</el-tag>
        </template>
      </el-table-column>
      <el-table-column :label="t('binding.status')" min-width="240" show-overflow-tooltip>
        <template #default="{ row }">
          <template v-if="row.identity">
            <el-tag type="success" size="small">{{ t('binding.bound') }}</el-tag>
            <code class="mono-text identity-id">{{ row.identity.platformUserId }}</code>
          </template>
          <el-tag v-else-if="row.allowUnbound === 1" type="warning" size="small">{{ t('binding.anonymousAllowed') }}</el-tag>
          <el-tag v-else type="info" size="small">{{ t('binding.anonymousNotAllowed') }}</el-tag>
        </template>
      </el-table-column>
      <el-table-column :label="t('common.actions')" width="120">
        <template #default="{ row }">
          <el-button v-if="row.identity" link type="danger" @click="handleUnbind(row)">
            {{ t('binding.unbind') }}
          </el-button>
          <el-button v-else link type="primary" :loading="issuingId === row.id" @click="handleIssue(row)">
            {{ t('binding.getBindCode') }}
          </el-button>
        </template>
      </el-table-column>
    </el-table>
    <el-empty v-if="!loading && !rows.length" :description="t('binding.empty')" />

    <!-- 绑定码：明文只显示这一次，关闭即从内存清掉 -->
    <el-dialog
      v-model="codeDialogVisible"
      :title="`${code.channelName} · ${t('binding.codeTitle')}`"
      width="560px"
      :close-on-click-modal="false"
      @close="clearCode"
    >
      <el-alert type="warning" :closable="false" show-icon class="code-alert">{{ t('binding.codeOnce') }}</el-alert>
      <div class="send-to">{{ t('binding.sendTo', { platform: typeLabel(code.type) }) }}</div>
      <div class="credential-row">
        <code class="credential-value">{{ code.instruction }}</code>
        <el-button type="primary" plain size="small" @click="copy(code.instruction)">
          <el-icon><CopyDocument /></el-icon>
          {{ t('binding.copyCode') }}
        </el-button>
      </div>
      <template #footer>
        <el-button type="primary" @click="codeDialogVisible = false">{{ t('binding.done') }}</el-button>
      </template>
    </el-dialog>
  </div>
</template>

<script setup lang="ts">

defineOptions({ name: 'ChannelBindingPanel' })
import { reactive, ref, onMounted } from 'vue'
import { useI18n } from 'vue-i18n'
import { ElMessage, ElMessageBox } from 'element-plus'
import { CopyDocument } from '@element-plus/icons-vue'
import { copyText } from '@/utils/clipboard'
import {
  listBindingOptions, listMyBindings, issueBindCode, unbindMine,
  type ChannelIdentityVO, type ChannelOptionVO, type ChannelType
} from '@/api/modules/channel'

/** 可绑定通道 + 我在它上面的绑定（没有就是未绑定） */
type BindingRow = ChannelOptionVO & { identity?: ChannelIdentityVO }

const TYPE_TAG: Record<ChannelType, 'primary' | 'success' | 'warning'> = {
  DINGTALK: 'primary', WECOM: 'success', FEISHU: 'warning'
}

const { t } = useI18n()
const loading = ref(false)
const issuingId = ref<number | null>(null)
const rows = ref<BindingRow[]>([])

const codeDialogVisible = ref(false)
const code = reactive({ channelName: '', type: 'DINGTALK' as ChannelType, instruction: '' })

const typeLabel = (type: ChannelType) => t(`channel.type${type.charAt(0)}${type.slice(1).toLowerCase()}`)

/** 表格插槽里的 row 是 any：这里收窄，避免用任意字符串索引类型表 */
const typeTag = (type: ChannelType) => TYPE_TAG[type] ?? 'info'

async function loadData() {
  loading.value = true
  try {
    // 绑定是个人数据，通道是租户数据：分开取，任何一边失败都不影响另一边渲染
    const [optionsRes, mineRes] = await Promise.all([
      listBindingOptions().catch(() => ({ data: [] as ChannelOptionVO[] })),
      listMyBindings().catch(() => ({ data: [] as ChannelIdentityVO[] }))
    ])
    const mine = mineRes.data || []
    rows.value = (optionsRes.data || []).map(option => ({
      ...option,
      identity: mine.find(identity => identity.channelId === option.id)
    }))
  } finally {
    loading.value = false
  }
}

async function handleIssue(row: BindingRow) {
  issuingId.value = row.id
  try {
    const res = await issueBindCode(row.id)
    ElMessage.success(t('binding.codeIssued'))
    code.channelName = res.data?.channelName ?? row.name
    code.type = res.data?.channelType ?? row.channelType
    code.instruction = res.data?.instruction ?? ''
    codeDialogVisible.value = true
  } catch (error) {
    console.error('签发绑定码失败:', error)
  } finally {
    issuingId.value = null
  }
}

async function handleUnbind(row: BindingRow) {
  if (!row.identity) return
  try {
    await ElMessageBox.confirm(t('binding.unbindConfirm'), t('common.tip'), { type: 'warning' })
  } catch {
    return
  }
  await unbindMine(row.identity.id)
  ElMessage.success(t('binding.unbindSuccess'))
  loadData()
}

function clearCode() {
  code.instruction = ''
}

async function copy(text: string) {
  if (await copyText(text)) {
    ElMessage.success(t('common.copySuccess'))
  } else {
    ElMessage.error(t('binding.copyFailed'))
  }
}

defineExpose({ rows, code, codeDialogVisible, handleIssue, handleUnbind, clearCode, copy })

onMounted(loadData)
</script>

<style scoped>
.binding-panel { max-width: 760px; }

.binding-desc {
  margin-bottom: 16px;
  color: var(--lumina-text-secondary);
  line-height: var(--lumina-line-height-relaxed);
}

.mono-text {
  font-family: var(--lumina-font-mono);
  color: var(--lumina-text-secondary);
}

.identity-id {
  margin-left: 8px;
  font-size: 12px;
}
.code-alert { margin-bottom: 16px; }

.send-to {
  margin-bottom: 8px;
  color: var(--lumina-text-regular);
}

.credential-row {
  display: flex;
  align-items: center;
  gap: 12px;
  padding: 10px 12px;
  background: var(--lumina-bg-elevated);
  border-radius: 6px;
}

.credential-value {
  flex: 1;
  min-width: 0;
  word-break: break-all;
  font-family: var(--lumina-font-mono);
  font-size: var(--lumina-font-size-md);
  color: var(--lumina-text-primary);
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
