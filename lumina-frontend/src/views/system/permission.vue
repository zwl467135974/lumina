<template>
  <div class="system-permission-page">
    <page-header :title="t('system.permission.title')">
      <el-button v-permission="'system:permission:create'" type="primary" @click="handleCreate">
        <el-icon><Plus /></el-icon>
        {{ t('common.create') }}
      </el-button>
    </page-header>

    <el-card>
      <!-- 权限树接口不收查询参数：按名称 / 编码在前端过滤（命中节点的子树原样保留） -->
      <el-form :model="queryForm" inline @submit.prevent="loadPermissionTree">
        <el-form-item :label="t('system.permission.permissionName')">
          <el-input v-model="queryForm.permissionName" :placeholder="t('system.permission.permissionNamePlaceholder')" clearable />
        </el-form-item>
        <el-form-item :label="t('system.permission.permissionCode')">
          <el-input v-model="queryForm.permissionCode" :placeholder="t('system.permission.permissionCodePlaceholder')" clearable />
        </el-form-item>
        <el-form-item>
          <el-button @click="resetQuery">{{ t('common.reset') }}</el-button>
          <el-button @click="expandAll">{{ t('system.permission.expandAll') }}</el-button>
          <el-button @click="collapseAll">{{ t('system.permission.collapseAll') }}</el-button>
        </el-form-item>
      </el-form>

      <el-table
        ref="tableRef"
        v-loading="loading"
        :data="visibleTree"
        row-key="permissionId"
        :tree-props="{ children: 'children', hasChildren: 'hasChildren' }"
        :default-expand-all="false"
      >
        <el-table-column prop="permissionId" label="ID" width="80" />
        <el-table-column prop="permissionName" :label="t('system.permission.permissionName')" width="170" show-overflow-tooltip />
        <el-table-column prop="permissionCode" :label="t('system.permission.permissionCode')" width="170" show-overflow-tooltip />
        <el-table-column :label="t('system.permission.permissionType')" width="120" align="center">
          <template #default="{ row }">
            <el-tag size="small" :type="row.permissionType === PERMISSION_TYPE_MENU ? 'primary' : 'info'">
              {{ typeLabel(row.permissionType) }}
            </el-tag>
          </template>
        </el-table-column>
        <el-table-column prop="path" :label="t('system.permission.path')" min-width="136" show-overflow-tooltip />
        <el-table-column prop="createTime" :label="t('common.createTime')" width="166">
          <template #default="{ row }">{{ formatDate(row.createTime) }}</template>
        </el-table-column>
        <el-table-column :label="t('common.actions')" width="220" fixed="right">
          <template #default="{ row }">
            <el-button v-permission="'system:permission:create'" link type="primary" @click="handleCreateChild(row)">
              {{ t('system.permission.addChild') }}
            </el-button>
            <el-button v-permission="'system:permission:update'" link type="primary" @click="handleEdit(row)">
              {{ t('common.edit') }}
            </el-button>
            <el-button v-permission="'system:permission:delete'" link type="danger" @click="handleDelete(row)">
              {{ t('common.delete') }}
            </el-button>
          </template>
        </el-table-column>
      </el-table>
    </el-card>

    <!-- 创建/编辑权限对话框 -->
    <el-dialog
      v-model="dialogVisible"
      :title="dialogTitle"
      width="600px"
      :close-on-click-modal="false"
      @close="handleDialogClose"
    >
      <el-form ref="formRef" :model="formData" :rules="formRules" label-width="auto">
        <el-form-item :label="t('system.permission.permissionType')" prop="permissionType">
          <!-- 后端更新接口不改类型：编辑时只读 -->
          <el-select v-model="formData.permissionType" :disabled="isEdit" class="full-width">
            <el-option v-for="type in PERMISSION_TYPES" :key="type.value" :label="t(type.labelKey)" :value="type.value" />
          </el-select>
        </el-form-item>
        <el-form-item :label="t('system.permission.permissionName')" prop="permissionName">
          <el-input v-model="formData.permissionName" :placeholder="t('system.permission.permissionNamePlaceholder')" />
        </el-form-item>
        <el-form-item :label="t('system.permission.permissionCode')" prop="permissionCode">
          <!-- 后端更新接口不改编码：编辑时只读 -->
          <el-input
            v-model="formData.permissionCode"
            :placeholder="t('system.permission.permissionCodeEditPlaceholder')"
            :disabled="isEdit"
          />
        </el-form-item>
        <el-form-item :label="t('system.permission.parent')" prop="parentId">
          <el-tree-select
            v-model="formData.parentId"
            :data="permissionTree"
            :props="{ label: 'permissionName', value: 'permissionId', children: 'children' }"
            :placeholder="isEdit ? t('system.permission.parentFixed') : t('system.permission.parentPlaceholder')"
            :disabled="isEdit"
            clearable
            check-strictly
            :render-after-expand="false"
            class="full-width"
          />
        </el-form-item>
        <template v-if="formData.permissionType === PERMISSION_TYPE_MENU">
          <el-form-item :label="t('system.permission.path')" prop="path">
            <el-input v-model="formData.path" :placeholder="t('system.permission.pathPlaceholder')" />
          </el-form-item>
          <el-form-item :label="t('system.permission.component')" prop="component">
            <el-input v-model="formData.component" :placeholder="t('system.permission.componentPlaceholder')" />
          </el-form-item>
          <el-form-item :label="t('system.permission.icon')" prop="icon">
            <el-input v-model="formData.icon" :placeholder="t('system.permission.iconPlaceholder')" />
          </el-form-item>
        </template>
        <el-form-item :label="t('system.permission.sortOrder')" prop="sortOrder">
          <el-input-number v-model="formData.sortOrder" :min="0" :max="999" />
        </el-form-item>
        <el-form-item v-if="formData.permissionType === PERMISSION_TYPE_MENU" :label="t('system.permission.visible')">
          <el-switch v-model="formData.visible" :active-value="1" :inactive-value="0" />
        </el-form-item>
        <el-form-item :label="t('common.status')">
          <el-switch v-model="formData.status" :active-value="1" :inactive-value="0" />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="dialogVisible = false">{{ t('common.cancel') }}</el-button>
        <el-button type="primary" :loading="submitting" @click="handleSubmit">{{ t('common.ok') }}</el-button>
      </template>
    </el-dialog>
  </div>
</template>

<script setup lang="ts">

defineOptions({ name: 'SystemPermission' })
import { ref, reactive, onMounted, computed } from 'vue'
import { useI18n } from 'vue-i18n'
import { ElMessage, ElMessageBox, type FormInstance, type FormRules } from 'element-plus'
import { Plus } from '@element-plus/icons-vue'
import {
  getPermissionTree,
  createPermission,
  updatePermission,
  deletePermission
} from '@/api/modules/system-permission'
import type { PermissionVO, CreatePermissionDTO, UpdatePermissionDTO, QueryPermissionDTO } from '@/types/api'
import { formatDate } from '@/utils/format'
import PageHeader from '@/components/common/PageHeader.vue'

const { t } = useI18n()

/** 权限类型（后端 permission_type） */
const PERMISSION_TYPE_MENU = 1
const PERMISSION_TYPES = [
  { value: 1, labelKey: 'system.permission.menu' },
  { value: 2, labelKey: 'system.permission.button' },
  { value: 3, labelKey: 'system.permission.api' }
] as const
const typeLabel = (type?: number) => {
  const known = PERMISSION_TYPES.find(item => item.value === type)
  return known ? t(known.labelKey) : '-'
}

const queryForm = reactive<QueryPermissionDTO>({
  permissionName: '',
  permissionCode: ''
})

const loading = ref(false)
const submitting = ref(false)
const permissionTree = ref<PermissionVO[]>([])
const tableRef = ref()

/** 按名称 / 编码过滤：命中的节点整棵子树保留，没命中的节点只在下面有命中时保留 */
const visibleTree = computed(() => {
  const name = queryForm.permissionName?.trim().toLowerCase() || ''
  const code = queryForm.permissionCode?.trim().toLowerCase() || ''
  if (!name && !code) return permissionTree.value
  const filter = (nodes: PermissionVO[]): PermissionVO[] =>
    nodes.flatMap(node => {
      const hit = (!name || node.permissionName.toLowerCase().includes(name))
        && (!code || node.permissionCode.toLowerCase().includes(code))
      if (hit) return [node]
      const children = node.children ? filter(node.children) : []
      return children.length ? [{ ...node, children }] : []
    })
  return filter(permissionTree.value)
})

// 对话框相关
const dialogVisible = ref(false)
const dialogTitle = ref('')
const isEdit = ref(false)
const editingPermissionId = ref<number | null>(null)
const formRef = ref<FormInstance>()

interface PermissionFormData {
  permissionType: number
  permissionName: string
  permissionCode: string
  parentId?: number
  path: string
  component: string
  icon: string
  sortOrder: number
  /** 0-隐藏，1-可见（菜单位是否显示） */
  visible: number
  /** 0-禁用，1-启用 */
  status: number
}

const emptyForm = (permissionType = 2): PermissionFormData => ({
  permissionType,
  permissionName: '',
  permissionCode: '',
  parentId: undefined,
  path: '',
  component: '',
  icon: '',
  sortOrder: 99,
  visible: 1,
  status: 1
})

const formData = reactive<PermissionFormData>(emptyForm())

const formRules: FormRules = {
  permissionType: [{ required: true, message: t('system.permission.typeRequired'), trigger: 'change' }],
  permissionName: [
    { required: true, message: t('system.permission.permissionNameRequired'), trigger: 'blur' }
  ],
  permissionCode: [
    { required: true, message: t('system.permission.permissionCodeRequired'), trigger: 'blur' },
    { pattern: /^[a-zA-Z0-9:_-]+$/, message: t('system.permission.permissionCodeInvalid'), trigger: 'blur' }
  ],
  // 路由路径只有菜单类型才有意义：菜单必填，其它类型随意
  path: [
    {
      validator: (_rule: unknown, value: string, callback: (error?: Error) => void) => {
        if (formData.permissionType === PERMISSION_TYPE_MENU && !value?.trim()) {
          callback(new Error(t('system.permission.pathMenuRequired')))
        } else {
          callback()
        }
      },
      trigger: 'blur'
    }
  ]
}

// 加载权限树
const loadPermissionTree = async () => {
  loading.value = true
  try {
    const res = await getPermissionTree()
    permissionTree.value = res.data || []
  } catch {
    permissionTree.value = []
  } finally {
    loading.value = false
  }
}

// 重置查询表单
const resetQuery = () => {
  queryForm.permissionName = ''
  queryForm.permissionCode = ''
}

// 展开全部 / 折叠全部
const setExpanded = (rows: PermissionVO[], expanded: boolean) => {
  rows.forEach(row => {
    tableRef.value?.toggleRowExpansion(row, expanded)
    if (row.children) {
      setExpanded(row.children, expanded)
    }
  })
}
const expandAll = () => setExpanded(visibleTree.value, true)
const collapseAll = () => setExpanded(visibleTree.value, false)

const openCreateDialog = (parentId?: number) => {
  dialogTitle.value = parentId ? t('system.permission.createChild') : t('system.permission.create')
  isEdit.value = false
  editingPermissionId.value = null
  Object.assign(formData, emptyForm(), { parentId })
  dialogVisible.value = true
}

// 创建权限
const handleCreate = () => openCreateDialog()

// 创建子权限
const handleCreateChild = (row: PermissionVO) => openCreateDialog(row.permissionId)

// 编辑权限
const handleEdit = (row: PermissionVO) => {
  dialogTitle.value = t('system.permission.edit')
  isEdit.value = true
  editingPermissionId.value = row.permissionId
  Object.assign(formData, emptyForm(row.permissionType ?? 2), {
    permissionName: row.permissionName,
    permissionCode: row.permissionCode,
    parentId: row.parentId,
    path: row.path || '',
    component: row.component || '',
    icon: row.icon || '',
    sortOrder: row.sortOrder ?? 99,
    visible: row.visible ?? 1,
    status: row.status ?? 1
  })
  dialogVisible.value = true
}

// 提交表单
const handleSubmit = async () => {
  if (!formRef.value) return
  await formRef.value.validate(async (valid) => {
    if (!valid) return
    submitting.value = true
    try {
      if (isEdit.value && editingPermissionId.value) {
        // 后端更新接口不改编码 / 类型 / 上级
        const updateData: UpdatePermissionDTO = {
          permissionName: formData.permissionName,
          path: formData.path.trim() || undefined,
          component: formData.component.trim() || undefined,
          icon: formData.icon.trim() || undefined,
          sortOrder: formData.sortOrder,
          visible: formData.visible,
          status: formData.status
        }
        await updatePermission(editingPermissionId.value, updateData)
        ElMessage.success(t('common.updateSuccess'))
      } else {
        const createData: CreatePermissionDTO = {
          parentId: formData.parentId ?? 0,
          permissionCode: formData.permissionCode.trim(),
          permissionName: formData.permissionName.trim(),
          permissionType: formData.permissionType,
          path: formData.path.trim() || undefined,
          component: formData.component.trim() || undefined,
          icon: formData.icon.trim() || undefined,
          sortOrder: formData.sortOrder,
          visible: formData.visible
        }
        await createPermission(createData)
        ElMessage.success(t('common.createSuccess'))
      }
      dialogVisible.value = false
      loadPermissionTree()
    } catch {
      // handled by interceptor
    } finally {
      submitting.value = false
    }
  })
}

// 关闭对话框
const handleDialogClose = () => {
  formRef.value?.resetFields()
  editingPermissionId.value = null
  Object.assign(formData, emptyForm())
}

// 删除权限
const handleDelete = async (row: PermissionVO) => {
  // 检查是否有子权限
  if (row.children && row.children.length > 0) {
    ElMessage.warning(t('system.permission.hasChildren'))
    return
  }

  try {
    await ElMessageBox.confirm(
      t('system.permission.deleteConfirm', { name: row.permissionName }),
      t('common.tip'),
      { type: 'warning' }
    )
    await deletePermission(row.permissionId)
    ElMessage.success(t('common.deleteSuccess'))
    loadPermissionTree()
  } catch {
    // 用户取消
  }
}

onMounted(() => {
  loadPermissionTree()
})
</script>

<style scoped lang="scss">
.system-permission-page {
  :deep(.el-table) {
    .el-table__row {
      .el-table__expand-icon {
        margin-right: 8px;
      }
    }
  }
}

.full-width {
  width: 100%;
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
