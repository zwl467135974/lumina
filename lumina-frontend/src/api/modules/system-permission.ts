/**
 * 权限管理 API
 */
import request from '../request'
import type { R } from '@/types/api'
import type { PermissionVO, CreatePermissionDTO, UpdatePermissionDTO } from '@/types/api'

/**
 * 查询权限树（后端不收查询参数）
 */
export function getPermissionTree() {
  return request.get<R<PermissionVO[]>>('/api/v1/base/permissions/tree')
}

/**
 * 根据ID查询权限
 */
export function getPermissionById(id: number) {
  return request.get<R<PermissionVO>>(`/api/v1/base/permissions/${id}`)
}

/**
 * 创建权限，返回新权限的 ID
 */
export function createPermission(data: CreatePermissionDTO) {
  return request.post<R<number>>('/api/v1/base/permissions', data)
}

/**
 * 更新权限（不能改编码与上级）
 */
export function updatePermission(id: number, data: UpdatePermissionDTO) {
  return request.put<R<boolean>>(`/api/v1/base/permissions/${id}`, data)
}

/**
 * 删除权限
 */
export function deletePermission(id: number) {
  return request.delete<R<void>>(`/api/v1/base/permissions/${id}`)
}
