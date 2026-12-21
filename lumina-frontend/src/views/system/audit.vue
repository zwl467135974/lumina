<template>
  <div class="audit-page">
    <PageHeader :title="t('system.audit.title')" :description="t('system.audit.description')" />

    <el-card shadow="never">
      <el-form :inline="true" class="filter-form">
        <el-form-item :label="t('system.audit.module')">
          <el-select v-model="filterModule" :placeholder="t('common.all')" clearable style="width: 140px" @change="loadData">
            <el-option :label="t('system.audit.moduleUser')" value="user" />
            <el-option :label="t('system.audit.moduleRole')" value="role" />
            <el-option :label="t('system.audit.modulePermission')" value="permission" />
            <el-option :label="t('system.audit.moduleTenant')" value="tenant" />
            <el-option label="Agent" value="agent" />
          </el-select>
        </el-form-item>
        <el-form-item :label="t('common.actions')">
          <el-input v-model="filterAction" :placeholder="t('system.audit.actionPlaceholder')" clearable style="width: 160px" @change="loadData" />
        </el-form-item>
        <el-form-item :label="t('system.audit.agentId')">
          <el-input v-model="filterAgentId" :placeholder="t('system.audit.agentIdPlaceholder')" clearable style="width: 140px" @change="loadData" />
        </el-form-item>
        <el-form-item>
          <el-button type="primary" @click="loadData">{{ t('common.query') }}</el-button>
          <el-button @click="resetFilter">{{ t('common.reset') }}</el-button>
        </el-form-item>
      </el-form>

      <el-table v-loading="loading" :data="logs" stripe>
        <el-table-column prop="auditId" label="ID" width="70" />
        <el-table-column prop="username" :label="t('system.audit.operator')" width="100" />
        <el-table-column :label="t('system.audit.agentId')" width="90">
          <template #default="{ row }">{{ row.agentId ?? '-' }}</template>
        </el-table-column>
        <el-table-column prop="module" :label="t('system.audit.module')" width="100" />
        <el-table-column prop="action" :label="t('common.actions')" width="100" />
        <el-table-column prop="description" :label="t('common.description')" min-width="200" show-overflow-tooltip />
        <el-table-column prop="requestMethod" :label="t('system.audit.method')" width="70" />
        <el-table-column :label="t('common.status')" width="80">
          <template #default="{ row }">
            <el-tag :type="row.status === 1 ? 'success' : 'danger'" size="small">
              {{ row.status === 1 ? '成功' : '失败' }}
            </el-tag>
          </template>
        </el-table-column>
        <el-table-column :label="t('system.audit.duration')" width="80">
          <template #default="{ row }">{{ row.durationMs ? row.durationMs + 'ms' : '-' }}</template>
        </el-table-column>
        <el-table-column prop="requestIp" label="IP" width="120" />
        <el-table-column prop="createTime" :label="t('system.audit.time')" width="170" />
      </el-table>

      <div class="pagination-wrapper">
        <el-pagination
          v-model:current-page="pageNum"
          v-model:page-size="pageSize"
          :total="total"
          :page-sizes="[20, 50, 100]"
          layout="total, sizes, prev, pager, next"
          @size-change="loadData"
          @current-change="loadData"
        />
      </div>
    </el-card>
  </div>
</template>

<script setup lang="ts">

defineOptions({ name: 'SystemAudit' })
import { onMounted, ref } from 'vue'
import { useI18n } from 'vue-i18n'
import PageHeader from '@/components/common/PageHeader.vue'
import { listAuditLogs, type AuditLogVO } from '@/api/modules/audit-log'

const { t } = useI18n()

const loading = ref(false)
const logs = ref<AuditLogVO[]>([])
const total = ref(0)
const pageNum = ref(1)
const pageSize = ref(20)
const filterModule = ref('')
const filterAction = ref('')
const filterAgentId = ref('')

const loadData = async () => {
  loading.value = true
  try {
    const parsedAgentId = Number(filterAgentId.value.trim())
    const res = await listAuditLogs({
      module: filterModule.value || undefined,
      action: filterAction.value || undefined,
      agentId: Number.isInteger(parsedAgentId) && parsedAgentId > 0 ? parsedAgentId : undefined,
      pageNum: pageNum.value,
      pageSize: pageSize.value
    })
    logs.value = res.data.list || []
    total.value = res.data.total || 0
  } finally {
    loading.value = false
  }
}

const resetFilter = () => {
  filterModule.value = ''
  filterAction.value = ''
  filterAgentId.value = ''
  pageNum.value = 1
  loadData()
}

onMounted(loadData)
</script>

<style scoped>
.filter-form { margin-bottom: 16px; }
.pagination-wrapper { margin-top: 16px; display: flex; justify-content: flex-end; }

@media (max-width: 768px) {
  :deep(.el-col) {
    max-width: 100%;
    flex: 0 0 100%;
  }
  :deep(.el-form--inline .el-form-item) {
    display: block;
    margin-right: 0;
  }
  :deep(.el-table) {
    font-size: 12px;
  }
}
</style>
