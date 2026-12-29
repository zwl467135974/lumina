<template>
  <div class="system-menu-page">
    <PageHeader :title="t('system.menu.title')" :description="t('system.menu.description')" />

    <el-card shadow="never">
      <div class="menu-toolbar">
        <el-button v-permission="'system:permission:create'" type="primary" @click="handleCreate(null)">
          <el-icon><Plus /></el-icon>
          {{ t('system.menu.addTop') }}
        </el-button>
        <el-button @click="expandAll">{{ t('system.menu.expandAll') }}</el-button>
        <el-button @click="collapseAll">{{ t('system.menu.collapseAll') }}</el-button>
      </div>

      <el-table
        v-loading="loading"
        :data="menuTree"
        row-key="permissionId"
        :tree-props="{ children: 'children', hasChildren: 'hasChildren' }"
        :default-expand-all="false"
        stripe
      >
        <el-table-column prop="permissionName" :label="t('system.menu.name')" width="200" />
        <el-table-column prop="icon" :label="t('system.menu.icon')" width="80">
          <template #default="{ row }">
            <el-icon v-if="row.icon"><component :is="row.icon" /></el-icon>
            <span v-else>-</span>
          </template>
        </el-table-column>
        <el-table-column prop="path" :label="t('system.menu.path')" min-width="180" show-overflow-tooltip />
        <el-table-column prop="sortOrder" :label="t('system.menu.sort')" width="80" />
        <el-table-column prop="visible" :label="t('system.menu.visible')" width="90" align="center">
          <template #default="{ row }">
            <el-tag :type="row.visible === 1 ? 'success' : 'info'" size="small">
              {{ row.visible === 1 ? t('system.menu.shown') : t('system.menu.hidden') }}
            </el-tag>
          </template>
        </el-table-column>
        <el-table-column prop="status" :label="t('common.status')" width="90" align="center">
          <template #default="{ row }">
            <el-tag :type="row.status === 1 ? 'success' : 'info'" size="small">
              {{ row.status === 1 ? t('common.enabled') : t('common.disabled') }}
            </el-tag>
          </template>
        </el-table-column>
        <el-table-column :label="t('common.actions')" width="200" fixed="right">
          <template #default="{ row }">
            <el-button v-permission="'system:permission:create'" link type="primary" @click="handleCreate(row)">{{ t('system.menu.addChild') }}</el-button>
            <el-button v-permission="'system:permission:update'" link type="primary" @click="handleEdit(row)">{{ t('common.edit') }}</el-button>
            <el-button v-permission="'system:permission:delete'" link type="danger" @click="handleDelete(row)">{{ t('common.delete') }}</el-button>
          </template>
        </el-table-column>
      </el-table>
    </el-card>

    <!-- 创建/编辑对话框 -->
    <el-dialog v-model="dialogVisible" :title="dialogTitle" width="600px" @close="handleDialogClose">
      <el-form ref="formRef" :model="formData" :rules="formRules" label-width="auto">
        <el-form-item :label="t('system.menu.parentMenu')">
          <el-input :model-value="parentName" disabled />
        </el-form-item>
        <el-form-item :label="t('system.menu.name')" prop="permissionName" required>
          <el-input v-model="formData.permissionName" :placeholder="t('system.menu.namePlaceholder')" />
        </el-form-item>
        <el-form-item :label="t('system.menu.code')" prop="permissionCode" required>
          <!-- 后端更新接口不改编码：编辑时只读 -->
          <el-input v-model="formData.permissionCode" :placeholder="t('system.menu.permissionPlaceholder')" :disabled="isEdit" />
        </el-form-item>
        <el-form-item :label="t('system.menu.icon')" prop="icon">
          <el-input v-model="formData.icon" :placeholder="t('system.menu.iconPlaceholder')" />
        </el-form-item>
        <el-form-item :label="t('system.menu.path')" prop="path">
          <el-input v-model="formData.path" :placeholder="t('system.menu.pathPlaceholder')" />
        </el-form-item>
        <el-form-item :label="t('system.menu.sort')" prop="sortOrder">
          <el-input-number v-model="formData.sortOrder" :min="0" :max="999" />
        </el-form-item>
        <el-form-item :label="t('system.menu.visible')">
          <el-switch v-model="formData.visible" :active-value="1" :inactive-value="0" />
        </el-form-item>
        <el-form-item :label="t('common.status')">
          <el-switch v-model="formData.status" :active-value="1" :inactive-value="0" />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="dialogVisible = false">{{ t('common.cancel') }}</el-button>
        <el-button type="primary" :loading="saving" @click="handleSubmit">{{ t('common.ok') }}</el-button>
      </template>
    </el-dialog>
  </div>
</template>

<script setup lang="ts">

defineOptions({ name: 'SystemMenu' })
import { ref, reactive, onMounted } from 'vue'
import { useI18n } from 'vue-i18n'
import { ElMessage, ElMessageBox, type FormInstance, type FormRules } from 'element-plus'
import { Plus } from '@element-plus/icons-vue'
import {
  getPermissionTree, createPermission, updatePermission, deletePermission
} from '@/api/modules/system-permission'
import type { PermissionVO } from '@/types/api'
import { PageHeader } from '@/components/common'

const { t } = useI18n()
const loading = ref(false)
const tableRef = ref()
const menuTree = ref<PermissionVO[]>([])

/** 菜类型的权限（后端 permission_type：1-菜单，2-按钮，3-接口） */
const PERMISSION_TYPE_MENU = 1

const loadData = async () => {
  loading.value = true
  try {
    const res = await getPermissionTree()
    const filterMenus = (items: PermissionVO[]): PermissionVO[] =>
      items
        .filter(item => item.permissionType === PERMISSION_TYPE_MENU)
        .map(item => ({ ...item, children: item.children ? filterMenus(item.children) : [] }))
    menuTree.value = filterMenus(res.data || [])
  } catch {
    menuTree.value = []
  } finally {
    loading.value = false
  }
}

const toggleAll = (expand: boolean) => {
  const toggle = (data: PermissionVO[]) => {
    data.forEach(item => {
      tableRef.value?.toggleRowExpansion(item, expand)
      if (item.children) toggle(item.children)
    })
  }
  toggle(menuTree.value)
}
const expandAll = () => toggleAll(true)
const collapseAll = () => toggleAll(false)

// Dialog
const dialogVisible = ref(false)
const dialogTitle = ref('')
const isEdit = ref(false)
const editingId = ref<number | null>(null)
const parentId = ref(0)
const parentName = ref('')
const formRef = ref<FormInstance>()
const saving = ref(false)

interface MenuFormData {
  permissionName: string
  permissionCode: string
  icon: string
  path: string
  sortOrder: number
  /** 0-隐藏，1-可见（侧边栏是否显示） */
  visible: number
  /** 0-禁用，1-启用 */
  status: number
}

const emptyForm = (): MenuFormData => ({
  permissionName: '',
  permissionCode: '',
  icon: '',
  path: '',
  sortOrder: 99,
  visible: 1,
  status: 1
})

/** 按权限 ID 找菜单名（编辑框里显示"上级菜单是谁"） */
const findMenuName = (id?: number): string => {
  const walk = (nodes: PermissionVO[]): string => {
    for (const node of nodes) {
      if (node.permissionId === id) return node.permissionName
      const hit = node.children ? walk(node.children) : ''
      if (hit) return hit
    }
    return ''
  }
  return id ? walk(menuTree.value) : ''
}

const formData = reactive<MenuFormData>(emptyForm())

const formRules: FormRules = {
  permissionName: [{ required: true, message: t('system.menu.nameRequired'), trigger: 'blur' }],
  permissionCode: [{ required: true, message: t('system.menu.codeRequired'), trigger: 'blur' }]
}

const handleCreate = (parent: PermissionVO | null) => {
  dialogTitle.value = t('system.menu.create')
  isEdit.value = false
  editingId.value = null
  parentId.value = parent?.permissionId || 0
  parentName.value = parent?.permissionName || t('system.menu.topLevel')
  Object.assign(formData, emptyForm())
  dialogVisible.value = true
}

const handleEdit = (row: PermissionVO) => {
  dialogTitle.value = t('system.menu.edit')
  isEdit.value = true
  editingId.value = row.permissionId
  parentId.value = row.parentId || 0
  parentName.value = findMenuName(row.parentId) || t('system.menu.topLevel')
  Object.assign(formData, emptyForm(), {
    permissionName: row.permissionName,
    permissionCode: row.permissionCode,
    icon: row.icon || '',
    path: row.path || '',
    sortOrder: row.sortOrder ?? 99,
    visible: row.visible ?? 1,
    status: row.status ?? 1
  })
  dialogVisible.value = true
}

const handleSubmit = async () => {
  if (!formRef.value) return
  await formRef.value.validate(async (valid) => {
    if (!valid) return
    saving.value = true
    try {
      if (isEdit.value && editingId.value) {
        await updatePermission(editingId.value, {
          permissionName: formData.permissionName,
          path: formData.path || undefined,
          icon: formData.icon || undefined,
          sortOrder: formData.sortOrder,
          visible: formData.visible,
          status: formData.status
        })
        ElMessage.success(t('common.updateSuccess'))
      } else {
        await createPermission({
          parentId: parentId.value,
          permissionCode: formData.permissionCode,
          permissionName: formData.permissionName,
          permissionType: PERMISSION_TYPE_MENU,
          path: formData.path || undefined,
          icon: formData.icon || undefined,
          sortOrder: formData.sortOrder,
          visible: formData.visible
        })
        ElMessage.success(t('common.createSuccess'))
      }
      dialogVisible.value = false
      loadData()
    } catch {
      // handled by interceptor
    } finally {
      saving.value = false
    }
  })
}

const handleDialogClose = () => {
  formRef.value?.resetFields()
  editingId.value = null
}

const handleDelete = async (row: PermissionVO) => {
  try {
    await ElMessageBox.confirm(
      t('system.menu.deleteConfirm', { name: row.permissionName }),
      t('common.tip'),
      { type: 'warning' }
    )
    await deletePermission(row.permissionId)
    ElMessage.success(t('common.deleteSuccess'))
    loadData()
  } catch {
    // 用户取消
  }
}

onMounted(() => loadData())
</script>

<style scoped>
.menu-toolbar {
  display: flex;
  gap: 8px;
  margin-bottom: 16px;
}
</style>
