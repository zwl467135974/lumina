/**
 * 用户管理 API
 */
import request from '../request'
import type { R, PageResult } from '@/types/api'
import type {
  UserVO,
  CreateUserDTO,
  UpdateUserDTO,
  QueryUserDTO,
  ResetPasswordDTO
} from '@/types/api'

/**
 * 查询用户列表（分页）
 */
export function getUserList(params: QueryUserDTO) {
  return request.get<R<PageResult<UserVO>>>('/api/v1/base/users', { params })
}

/**
 * 根据ID查询用户
 */
export function getUserById(id: number) {
  return request.get<R<UserVO>>(`/api/v1/base/users/${id}`)
}

/**
 * 创建用户
 */
export function createUser(data: CreateUserDTO) {
  return request.post<R<UserVO>>('/api/v1/base/users', data)
}

/**
 * 更新用户
 */
export function updateUser(id: number, data: UpdateUserDTO) {
  return request.put<R<UserVO>>(`/api/v1/base/users/${id}`, data)
}

/**
 * 删除用户
 */
export function deleteUser(id: number) {
  return request.delete<R<void>>(`/api/v1/base/users/${id}`)
}

/**
 * 重置用户密码
 *
 * 后端是 PUT /users/{userId}/password，且 confirmPassword 必填；
 * 此前前端调的是不存在的 POST /users/reset-password，按钮从未成功过。
 * 重置对话框只有一次输入，确认密码按同值提交。
 */
export function resetPassword(data: ResetPasswordDTO) {
  return request.put<R<boolean>>(`/api/v1/base/users/${data.userId}/password`, {
    newPassword: data.newPassword,
    confirmPassword: data.newPassword
  })
}

/**
 * 自助修改密码（当前登录用户）
 */
export function changePassword(data: { oldPassword: string; newPassword: string; confirmPassword: string }) {
  return request.put<R<boolean>>('/api/v1/base/users/me/password', data)
}

/**
 * 分配用户角色
 */
export function assignRoles(userId: number, roleIds: number[]) {
  return request.post<R<void>>(`/api/v1/base/users/${userId}/roles`, { roleIds })
}

/**
 * 启用/禁用用户
 *
 * 后端没有单独的状态接口，状态走通用的更新接口（UpdateUserDTO.status，其余字段为 null 时不改）；
 * 此前前端调的是不存在的 PUT /users/{id}/status，开关从未成功过。
 */
export function updateUserStatus(id: number, status: number) {
  return request.put<R<void>>(`/api/v1/base/users/${id}`, { status })
}
