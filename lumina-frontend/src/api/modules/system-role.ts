/**
 * 角色管理 API
 */
import request from '../request'
import type { R, PageResult } from '@/types/api'
import type {
  RoleVO,
  CreateRoleDTO,
  UpdateRoleDTO,
  QueryRoleDTO
} from '@/types/api'

/**
 * 查询角色列表（分页）
 */
export function getRoleList(params: QueryRoleDTO) {
  return request.get<R<PageResult<RoleVO>>>('/api/v1/base/roles', { params })
}

/**
 * 查询所有角色（不分页）
 */
export function getAllRoles() {
  return request.get<R<RoleVO[]>>('/api/v1/base/roles/all')
}

/**
 * 根据ID查询角色
 */
export function getRoleById(id: number) {
  return request.get<R<RoleVO>>(`/api/v1/base/roles/${id}`)
}

/**
 * 创建角色
 */
export function createRole(data: CreateRoleDTO) {
  return request.post<R<RoleVO>>('/api/v1/base/roles', data)
}

/**
 * 更新角色
 */
export function updateRole(id: number, data: UpdateRoleDTO) {
  return request.put<R<RoleVO>>(`/api/v1/base/roles/${id}`, data)
}

/**
 * 删除角色
 */
export function deleteRole(id: number) {
  return request.delete<R<void>>(`/api/v1/base/roles/${id}`)
}

/**
 * 分配角色权限
 */
export function assignPermissions(roleId: number, permissionIds: number[]) {
  return request.post<R<void>>(`/api/v1/base/roles/${roleId}/permissions`, {
    permissionIds
  })
}

/**
 * 启用/禁用角色
 *
 * 后端没有单独的状态接口，状态走通用的更新接口（UpdateRoleDTO.status，其余字段为 null 时不改）；
 * 此前前端调的是不存在的 PUT /roles/{id}/status，开关从未成功过。
 */
export function updateRoleStatus(id: number, status: number) {
  return request.put<R<void>>(`/api/v1/base/roles/${id}`, { status })
}
