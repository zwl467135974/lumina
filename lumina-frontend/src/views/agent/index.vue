<template>
  <div class="agent-list-page">
    <PageHeader :title="t('agent.list')" />

    <LumTablePanel
      v-model:search-model="queryForm"
      v-model:pagination="pagination"
      :data="tableData"
      :loading="loading"
      :search-fields="searchFields"
      @search="reloadSearch"
      @reset="handleReset"
      @page-change="handlePageChange"
      @size-change="handleSizeChange"
    >
      <template #toolbar-left>
        <!-- 创建 / 编辑的路由本身按 agent:create / agent:update 守卫，按钮同步显隐，避免点进去是 404 -->
        <el-button v-permission="'agent:create'" type="primary" @click="handleCreate">
          <el-icon><Plus /></el-icon>
          {{ t('agent.create') }}
        </el-button>
      </template>

      <el-table-column prop="agentId" label="ID" width="60" />
      <el-table-column prop="agentName" :label="t('agent.name')" min-width="120" />
      <el-table-column prop="agentType" :label="t('agent.type')" width="130" />
      <el-table-column :label="t('agent.runtimePrompt')" min-width="180">
        <template #default="{ row }">
          <div class="prompt-cell">
            <template v-if="activePromptMap[getPromptKey(row.agentType)]">
              <el-tag size="small" type="success">{{ t('agent.promptActive') }}</el-tag>
              <span class="prompt-name">
                {{ activePromptMap[getPromptKey(row.agentType)]?.name }}
                v{{ activePromptMap[getPromptKey(row.agentType)]?.version }}
              </span>
            </template>
            <template v-else>
              <el-tag size="small" type="info">{{ t('agent.promptFallback') }}</el-tag>
              <span class="prompt-name">prompts/{{ getPromptKey(row.agentType) }}.txt</span>
            </template>
          </div>
        </template>
      </el-table-column>
      <el-table-column prop="description" :label="t('agent.description')" min-width="134" show-overflow-tooltip />
      <el-table-column prop="status" :label="t('common.status')" width="80">
        <template #default="{ row }">
          <el-switch
            :model-value="row.status === 1"
            :loading="row._switching"
            :disabled="!canUpdate"
            @change="(val: boolean) => handleStatusToggle(row, val)"
          />
        </template>
      </el-table-column>
      <el-table-column prop="createTime" :label="t('common.createTime')" width="146">
        <template #default="{ row }">{{ row.createTime ? formatDate(row.createTime, 'YYYY-MM-DD HH:mm') : '-' }}</template>
      </el-table-column>
      <el-table-column :label="t('common.actions')" width="210" fixed="right">
        <template #default="{ row }">
          <el-button link type="primary" @click="handleView(row)">{{ t('common.view') }}</el-button>
          <el-button v-permission="'agent:update'" link type="primary" @click="handleEdit(row)">{{ t('common.edit') }}</el-button>
          <el-button v-permission="'share:list'" link type="success" @click="handleExportBundle(row)">{{ t('share.exportBundle') }}</el-button>
          <el-button v-permission="'agent:delete'" link type="danger" @click="handleDelete(row)">{{ t('common.delete') }}</el-button>
        </template>
      </el-table-column>
    </LumTablePanel>
  </div>
</template>

<script setup lang="ts">

defineOptions({ name: 'AgentList' })
import { reactive, ref, computed, onMounted } from 'vue'
import { useRouter } from 'vue-router'
import { useI18n } from 'vue-i18n'
import { ElMessage, ElMessageBox } from 'element-plus'
import { Plus } from '@element-plus/icons-vue'
import { listAgents, deleteAgent, updateAgent } from '@/api/modules/agent'
import { exportBundle } from '@/api/modules/share'
import { getActivePrompt, type PromptVO } from '@/api/modules/prompt'
import type { AgentVO, QueryAgentDTO } from '@/types/api'
import { useTable } from '@/composables/useTable'
import { usePermissionStore } from '@/stores'
import { PageHeader, LumTablePanel, type SearchField } from '@/components/common'
import { serverMessage } from '@/utils/error'
import { formatDate } from '@/utils/format'

const router = useRouter()
const { t } = useI18n()
const permissionStore = usePermissionStore()
// 启用 / 停用走的是更新接口，后端要 agent:update；没有权限时开关置灰而不是藏起来（状态本身仍然可见）
const canUpdate = computed(() => permissionStore.hasPermission('agent:update'))

const queryForm = reactive<QueryAgentDTO>({
  agentName: '',
  agentType: ''
})

const searchFields = computed<SearchField[]>(() => [
  { prop: 'agentName', label: t('agent.name'), type: 'input', placeholder: t('common.pleaseInput') },
  {
    prop: 'agentType',
    label: t('agent.type'),
    type: 'select',
    placeholder: t('common.pleaseSelect'),
    options: [
      { label: 'ReAct', value: 'ReAct' },
      { label: 'Simple', value: 'simple' },
      { label: 'Tool', value: 'tool' },
      { label: 'PlanAndExecute', value: 'PlanAndExecute' }
    ]
  }
])

const { loading, tableData, pagination, loadData } = useTable<AgentVO>(
  (params) => listAgents({ ...queryForm, ...params })
)

const activePromptMap = ref<Record<string, PromptVO | null>>({})

const getPromptKey = (agentType?: string) => (agentType || '').toLowerCase()

const loadPromptUsage = async () => {
  const promptNames = Array.from(new Set(tableData.value.map((item) => getPromptKey(item.agentType)).filter(Boolean)))
  await Promise.all(promptNames.map(async (name) => {
    try {
      const res = await getActivePrompt(name)
      activePromptMap.value[name] = res.data || null
    } catch {
      activePromptMap.value[name] = null
    }
  }))
}

const reloadData = async () => {
  await loadData()
  await loadPromptUsage()
}

// 搜索/重置：pageNum 归 1 后重新加载列表与 prompt 用量（等价于 useTable.search 再附加 prompt 刷新）
const reloadSearch = async () => {
  pagination.pageNum = 1
  await reloadData()
}

const handlePageChange = async (page: number) => {
  pagination.pageNum = page
  await reloadData()
}

const handleSizeChange = async (size: number) => {
  pagination.pageSize = size
  pagination.pageNum = 1
  await reloadData()
}

const handleCreate = () => router.push('/agent/create')
const handleView = (row: AgentVO) => router.push(`/agent/detail/${row.agentId}`)
const handleEdit = (row: AgentVO) => router.push(`/agent/edit/${row.agentId}`)

const handleExportBundle = async (row: AgentVO) => {
  try {
    const res = await exportBundle(row.agentId)
    const url = URL.createObjectURL(res.data)
    const link = document.createElement('a')
    link.href = url
    link.download = `lumina-bundle-${row.agentName}.zip`
    link.click()
    URL.revokeObjectURL(url)
  } catch (e) {
    ElMessage.error(serverMessage(e) ?? t('common.saveFailed'))
  }
}

const handleDelete = async (row: AgentVO) => {  try {
    await ElMessageBox.confirm(t('agent.deleteConfirm'), t('common.tip'), { type: 'warning' })
  } catch {
    return // 用户取消
  }
  try {
    await deleteAgent(row.agentId)
    ElMessage.success(t('common.success'))
    reloadData()
  } catch {
    // 拦截器已弹错
  }
}

const handleReset = () => {
  queryForm.agentName = ''
  queryForm.agentType = ''
  reloadSearch()
}

const handleStatusToggle = async (row: AgentVO & { _switching?: boolean }, val: boolean) => {
  row._switching = true
  try {
    await updateAgent(row.agentId, { status: val ? 1 : 0 })
    row.status = val ? 1 : 0
    ElMessage.success(val ? t('common.enableSuccess') : t('common.disableSuccess'))
  } catch {
    // handled by interceptor
  } finally {
    row._switching = false
  }
}

onMounted(() => reloadData())
</script>

<style scoped>
.prompt-cell {
  display: flex;
  align-items: center;
  gap: var(--lumina-spacing-sm);
}

.prompt-name {
  color: var(--lumina-text-secondary);
  font-size: var(--lumina-font-size-sm);
}
</style>
