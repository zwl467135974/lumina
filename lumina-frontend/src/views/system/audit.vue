<template>
  <div class="audit-page">
    <PageHeader :title="t('system.audit.title')" :description="t('system.audit.description')">
      <template #actions>
        <el-button
          v-permission="'system:audit:export'"
          type="primary"
          plain
          :loading="exporting"
          @click="handleExport"
        >
          {{ t('system.audit.exportCsv') }}
        </el-button>
      </template>
    </PageHeader>

    <el-card shadow="never">
      <el-form :inline="true" class="filter-form" @submit.prevent="loadData">
        <el-form-item :label="t('system.audit.scope')">
          <el-radio-group v-model="aiOnly" @change="handleScopeChange">
            <el-radio-button :value="false">{{ t('system.audit.scopeAll') }}</el-radio-button>
            <el-radio-button :value="true">{{ t('system.audit.scopeAi') }}</el-radio-button>
          </el-radio-group>
        </el-form-item>
        <el-form-item :label="t('system.audit.module')">
          <el-select
            v-model="filterModule"
            :placeholder="t('common.all')"
            clearable
            filterable
            style="width: 180px"
            @change="loadData"
          >
            <el-option-group v-if="!aiOnly" :label="t('system.audit.groupPlatform')">
              <el-option v-for="m in platformModules" :key="m.module" :label="m.module" :value="m.module" />
            </el-option-group>
            <el-option-group :label="t('system.audit.groupAi')">
              <el-option v-for="m in aiModules" :key="m.module" :label="m.module" :value="m.module" />
            </el-option-group>
          </el-select>
        </el-form-item>
        <el-form-item :label="t('system.audit.action')">
          <el-input v-model="filterAction" :placeholder="t('system.audit.actionPlaceholder')" clearable style="width: 150px" @change="loadData" />
        </el-form-item>
        <el-form-item :label="t('system.audit.operator')">
          <el-input v-model="filterUsername" :placeholder="t('system.audit.operatorPlaceholder')" clearable style="width: 130px" @change="loadData" />
        </el-form-item>
        <el-form-item :label="t('system.audit.agentId')">
          <el-input v-model="filterAgentId" :placeholder="t('system.audit.agentIdPlaceholder')" clearable style="width: 110px" @change="loadData" />
        </el-form-item>
        <el-form-item :label="t('common.status')">
          <el-select v-model="filterStatus" style="width: 110px" @change="loadData">
            <el-option :label="t('common.all')" value="" />
            <el-option :label="t('system.audit.statusSuccess')" value="1" />
            <el-option :label="t('system.audit.statusFailure')" value="0" />
          </el-select>
        </el-form-item>
        <el-form-item :label="t('system.audit.timeRange')">
          <el-date-picker
            v-model="timeRange"
            type="datetimerange"
            value-format="YYYY-MM-DDTHH:mm:ss"
            :start-placeholder="t('system.audit.startTime')"
            :end-placeholder="t('system.audit.endTime')"
            :range-separator="t('system.audit.rangeSeparator')"
            style="width: 350px"
            @change="loadData"
          />
        </el-form-item>
        <el-form-item>
          <el-button type="primary" @click="loadData">{{ t('common.query') }}</el-button>
          <el-button @click="resetFilter">{{ t('common.reset') }}</el-button>
        </el-form-item>
      </el-form>

      <el-table v-loading="loading" :data="logs" stripe>
        <el-table-column prop="auditId" label="ID" width="64" />
        <el-table-column :label="t('system.audit.time')" width="146">
          <template #default="{ row }">
            <el-tooltip v-if="row.createTime" :content="formatDate(row.createTime)" placement="top">
              <span>{{ formatDate(row.createTime, 'YYYY-MM-DD HH:mm') }}</span>
            </el-tooltip>
            <span v-else>-</span>
          </template>
        </el-table-column>
        <el-table-column :label="t('system.audit.operator')" width="88" show-overflow-tooltip>
          <template #default="{ row }">{{ operatorLabel(row) }}</template>
        </el-table-column>
        <el-table-column :label="t('system.audit.agentId')" width="76">
          <template #default="{ row }">{{ row.agentId ?? '-' }}</template>
        </el-table-column>
        <el-table-column prop="module" :label="t('system.audit.module')" width="112" show-overflow-tooltip />
        <el-table-column :label="t('system.audit.action')" width="88">
          <template #default="{ row }">
            <div class="audit-action">{{ row.action || '-' }}</div>
            <!-- 请求方法：ENGINE = 引擎在工作线程上记的运行时事件，其余是 HTTP 方法；与动作名相同（DELETE / DELETE）时不重复 -->
            <div v-if="row.requestMethod && row.requestMethod !== row.action" class="audit-method">{{ row.requestMethod }}</div>
          </template>
        </el-table-column>
        <el-table-column :label="t('common.status')" width="64">
          <template #default="{ row }">
            <el-tag :type="row.status === 1 ? 'success' : 'danger'" size="small">
              {{ row.status === 1 ? t('system.audit.statusSuccess') : t('system.audit.statusFailure') }}
            </el-tag>
          </template>
        </el-table-column>
        <el-table-column :label="t('common.description')" min-width="180" show-overflow-tooltip>
          <template #default="{ row }">
            <el-button
              v-if="canOpenApproval(row)"
              link
              type="primary"
              class="approval-link"
              :title="row.description"
              @click="openApproval(row.targetId)"
            >
              {{ row.description || t('system.audit.approvalDetail') }}
            </el-button>
            <span v-else>{{ row.description || row.errorMsg || '-' }}</span>
          </template>
        </el-table-column>
        <el-table-column :label="t('system.audit.duration')" width="84">
          <template #default="{ row }"><span class="audit-nowrap">{{ row.durationMs ? row.durationMs + 'ms' : '-' }}</span></template>
        </el-table-column>
        <el-table-column label="IP" width="92" show-overflow-tooltip>
          <template #default="{ row }">{{ formatIp(row.requestIp) }}</template>
        </el-table-column>
        <el-table-column :label="t('system.audit.related')" width="64">
          <template #default="{ row }">
            <el-button
              v-if="row.traceUuid && canViewTrace"
              link
              type="primary"
              size="small"
              @click="openTrace(row.traceUuid)"
            >
              {{ t('system.audit.traceLink') }}
            </el-button>
            <el-tooltip v-else-if="row.conversationUuid" :content="row.conversationUuid" placement="top">
              <span class="audit-related-text">{{ shortId(row.conversationUuid) }}</span>
            </el-tooltip>
            <span v-else>-</span>
          </template>
        </el-table-column>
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

    <el-drawer
      v-model="approvalVisible"
      :title="t('system.audit.approvalDetail')"
      size="480px"
      class="audit-approval-drawer"
    >
      <div v-loading="approvalLoading" class="approval-body">
        <el-empty v-if="!approvalLoading && !approval" :description="t('system.audit.approvalNotFound')" />
        <el-descriptions v-else-if="approval" :column="1" border>
          <el-descriptions-item :label="t('system.audit.approvalTool')">{{ approval.toolName }}</el-descriptions-item>
          <el-descriptions-item v-if="approval.category" :label="t('system.audit.approvalCategory')">{{ approval.category }}</el-descriptions-item>
          <el-descriptions-item :label="t('common.status')">
            <el-tag :type="approvalTagType(approval.status)" size="small">{{ approval.status }}</el-tag>
          </el-descriptions-item>
          <el-descriptions-item :label="t('system.audit.approvalReason')">{{ approval.reason || '-' }}</el-descriptions-item>
          <el-descriptions-item :label="t('system.audit.approvalParams')">
            <pre class="approval-params">{{ approval.paramsPreview || '-' }}</pre>
          </el-descriptions-item>
          <el-descriptions-item :label="t('system.audit.approvalRequester')">{{ approval.requesterUserId ?? '-' }}</el-descriptions-item>
          <el-descriptions-item :label="t('system.audit.agentId')">{{ approval.agentId ?? '-' }}</el-descriptions-item>
          <el-descriptions-item :label="t('system.audit.approvalCreatedAt')">{{ approval.createTime ? formatDate(approval.createTime) : '-' }}</el-descriptions-item>
          <el-descriptions-item :label="t('system.audit.approvalExpiresAt')">{{ approval.expiresAt ? formatDate(approval.expiresAt) : '-' }}</el-descriptions-item>
          <el-descriptions-item :label="t('system.audit.approvalDecidedBy')">{{ approval.decidedBy ?? '-' }}</el-descriptions-item>
          <!-- 超时结算没有人做决定：这一行是过期时刻 -->
          <el-descriptions-item :label="approval.status === 'EXPIRED' ? t('system.audit.approvalExpiredAt') : t('system.audit.approvalDecidedAt')">{{ approval.decidedAt ? formatDate(approval.decidedAt) : '-' }}</el-descriptions-item>
          <el-descriptions-item :label="t('system.audit.related')">
            <el-button v-if="approval.traceUuid && canViewTrace" link type="primary" size="small" @click="openTrace(approval.traceUuid)">
              {{ t('system.audit.traceLink') }}
            </el-button>
            <span v-else>-</span>
          </el-descriptions-item>
        </el-descriptions>
      </div>
    </el-drawer>
  </div>
</template>

<script setup lang="ts">
defineOptions({ name: 'SystemAudit' })
import { computed, onMounted, ref } from 'vue'
import { useI18n } from 'vue-i18n'
import { useRouter } from 'vue-router'
import { ElMessage } from 'element-plus'
import PageHeader from '@/components/common/PageHeader.vue'
import { usePermissionStore } from '@/stores'
import {
  listAuditLogs, listAuditModules, exportAuditLogs,
  type AuditLogVO, type AuditModuleVO, type AuditLogQuery
} from '@/api/modules/audit-log'
import { getToolApproval, type ToolApprovalVO } from '@/api/modules/tool-approval'
import { downloadBlob } from '@/utils/download'
import { formatDate } from '@/utils/format'

const { t } = useI18n()
const router = useRouter()
const permissionStore = usePermissionStore()

/** 模块目录（后端 AuditModules 为准，不在这里写死） */
const modules = ref<AuditModuleVO[]>([])
const aiModules = computed(() => modules.value.filter(m => m.aiEvent))
const platformModules = computed(() => modules.value.filter(m => !m.aiEvent))

// Trace 与审批详情各有自己的权限：没有就不给入口（路由 / 接口同样会拦）
const canViewTrace = computed(() => permissionStore.hasPermission('agent:trace'))
const canViewApproval = computed(() => permissionStore.hasPermission('agent:tool-approval'))

const loading = ref(false)
const logs = ref<AuditLogVO[]>([])
const total = ref(0)
const pageNum = ref(1)
const pageSize = ref(20)

const aiOnly = ref(false)
const filterModule = ref('')
const filterAction = ref('')
const filterUsername = ref('')
const filterAgentId = ref('')
const filterStatus = ref<'' | '1' | '0'>('')
const timeRange = ref<[string, string] | null>(null)

/** 列表与导出共用同一份查询条件 */
function buildQuery(): AuditLogQuery {
  const parsedAgentId = Number(filterAgentId.value.trim())
  return {
    module: filterModule.value || undefined,
    action: filterAction.value.trim() || undefined,
    username: filterUsername.value.trim() || undefined,
    agentId: Number.isInteger(parsedAgentId) && parsedAgentId > 0 ? parsedAgentId : undefined,
    status: filterStatus.value === '' ? undefined : Number(filterStatus.value),
    startTime: timeRange.value?.[0],
    endTime: timeRange.value?.[1],
    aiEvent: aiOnly.value ? true : undefined
  }
}

const loadData = async () => {
  loading.value = true
  try {
    const res = await listAuditLogs({ ...buildQuery(), pageNum: pageNum.value, pageSize: pageSize.value })
    logs.value = res.data.list || []
    total.value = res.data.total || 0
  } finally {
    loading.value = false
  }
}

const loadModules = async () => {
  try {
    const res = await listAuditModules()
    modules.value = res.data || []
  } catch {
    // 目录拉不到不影响查询，只是下拉为空
  }
}

/** 切到"仅 AI 事件"时，已选的平台模块要清掉（否则两个条件叠加查不到东西） */
const handleScopeChange = () => {
  if (aiOnly.value && filterModule.value && !aiModules.value.some(m => m.module === filterModule.value)) {
    filterModule.value = ''
  }
  pageNum.value = 1
  loadData()
}

const resetFilter = () => {
  aiOnly.value = false
  filterModule.value = ''
  filterAction.value = ''
  filterUsername.value = ''
  filterAgentId.value = ''
  filterStatus.value = ''
  timeRange.value = null
  pageNum.value = 1
  loadData()
}

const exporting = ref(false)
const handleExport = async () => {
  exporting.value = true
  try {
    const result = await exportAuditLogs(buildQuery())
    downloadBlob(result.blob, result.filename)
    if (result.info.truncated) {
      ElMessage.warning(t('system.audit.exportTruncated', { exported: result.info.maxRows, total: result.info.total }))
    } else {
      ElMessage.success(t('system.audit.exportDone', { total: result.info.total }))
    }
  } catch {
    // 条件非法 / 无导出权限 / 网络失败：原因已由请求层提示，这里只保证按钮恢复、不留未处理的 rejection
  } finally {
    exporting.value = false
  }
}

const openTrace = (traceUuid: string) => {
  router.push({ path: '/agent/trace', query: { traceUuid } })
}

const shortId = (value: string) => (value.length > 12 ? `${value.slice(0, 12)}…` : value)

/** 操作人：有用户名用用户名；只有 user_id 的（历史行）退回用户 ID；引擎事件没有用户时才是 Agent */
const operatorLabel = (row: AuditLogVO) =>
  row.username || (row.userId ? `user #${row.userId}` : row.agentId ? `agent #${row.agentId}` : '-')

/** IP 列：IPv6 回环与 IPv4 映射地址写成常见形式，列宽有限 */
const formatIp = (ip?: string) => {
  if (!ip) return '-'
  if (/^0:0:0:0:0:0:0:1$/.test(ip) || ip === '::1') return '::1'
  const mapped = ip.match(/^::ffff:(\d+\.\d+\.\d+\.\d+)$/i)
  return mapped ? mapped[1] : ip
}

// === 审批详情（审计行 targetId = approvalId） ===
const approvalVisible = ref(false)
const approvalLoading = ref(false)
const approval = ref<ToolApprovalVO | null>(null)

const openApproval = async (approvalId: string) => {
  approvalVisible.value = true
  approvalLoading.value = true
  approval.value = null
  try {
    const res = await getToolApproval(approvalId)
    approval.value = res.data
  } catch {
    approval.value = null
  } finally {
    approvalLoading.value = false
  }
}

const approvalTagType = (status: string): 'success' | 'danger' | 'warning' | 'info' => {
  if (status === 'APPROVED') return 'success'
  if (status === 'REJECTED') return 'danger'
  if (status === 'EXPIRED') return 'warning'
  return 'info'
}

/** 审批类审计行可点开台账详情（需要审批权限） */
const canOpenApproval = (row: AuditLogVO) =>
  row.module === 'tool_approval' && !!row.targetId && canViewApproval.value

defineExpose({
  loadData, handleExport, handleScopeChange, openApproval, buildQuery, resetFilter, operatorLabel, formatIp,
  logs, total, exporting, approval, approvalVisible, canOpenApproval,
  aiOnly, filterModule, filterAction, filterUsername, filterAgentId, filterStatus, timeRange
})

onMounted(() => {
  loadModules()
  loadData()
})
</script>

<style scoped lang="scss">
.filter-form {
  margin-bottom: var(--lumina-spacing-md);
}

.pagination-wrapper {
  margin-top: var(--lumina-spacing-md);
  display: flex;
  justify-content: flex-end;
}

.audit-related-text {
  font-family: var(--lumina-font-mono);
  font-size: 12px;
  color: var(--lumina-text-secondary);
}

// 操作列：动作名 + 下一行弱化的请求方法
.audit-action {
  line-height: 20px;
}

.audit-method {
  font-size: 12px;
  line-height: 16px;
  color: var(--lumina-text-secondary);
}

// 审批行的描述是文字链入口：在单元格里按省略号截断（button 默认不截断，会把单元格撑破）
.approval-link {
  display: inline-block;
  max-width: 100%;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
  vertical-align: bottom;
  font-size: inherit;
}

// 窄列里的短文本不折行（"5312ms" 会断成两行、动作名会被拆开）
.audit-nowrap,
.audit-action,
.audit-method {
  white-space: nowrap;
}

.approval-body {
  min-height: 120px;
}

.approval-params {
  margin: 0;
  font-family: var(--lumina-font-mono);
  font-size: 12px;
  white-space: pre-wrap;
  word-break: break-all;
  color: var(--lumina-text-primary);
}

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
