/**
 * API 类型定义
 * 与后端接口保持一致
 */

/**
 * 统一响应格式
 */
export interface R<T> {
  code: number
  msg: string
  data: T
  timestamp: number
}

/**
 * 分页结果
 */
export interface PageResult<T> {
  list: T[]
  total: number
  pageNum: number
  pageSize: number
  pages: number
}

/**
 * Agent 相关类型
 */
export interface FallbackProvider {
  modelType: string
  modelName: string
  /** 请求里带得走；回包里脱敏为 null，表单永远不回填 */
  apiKey?: string
  baseUrl?: string
}

export interface LlmConfig {
  provider: string
  modelName: string
  apiKey?: string
  baseUrl?: string
  temperature?: number
  maxTokens?: number
  topP?: number
  frequencyPenalty?: number
  presencePenalty?: number
  /** 主备切换（最多 5 个）：主 Provider 因网络 / 限流失败时按顺序切换；Key 留空 = 沿用全局 Key */
  fallbackProviders?: FallbackProvider[]
}

/** 全局默认模型（Agent 没有专属模型配置时运行时用的那一套）；Key 只告知是否已配置 */
export interface AgentModelDefaults {
  modelType: string
  modelName: string
  baseUrl: string | null
  apiKeyConfigured: boolean
}

export interface AgentVO {
  agentId: number
  agentName: string
  agentType: string
  description?: string
  /** 回包是 JSON 文本（字段名 modelType，apiKey 已脱敏为 null），与请求 DTO 的对象不对称；解析见 views/agent/formModel.ts */
  llmConfig?: string
  /** 回包是逗号分隔的文本；请求 DTO 传的是数组 */
  tools?: string
  knowledgeBaseIds?: number[]
  rateLimit?: number
  maxConcurrent?: number
  status: number
  createTime: string
  updateTime: string
}

export interface CreateAgentDTO {
  agentName: string
  agentType: string
  description?: string
  llmConfig?: LlmConfig
  /** 空数组在后端是"全部可用工具"；一个工具都不用传 ['none'] */
  tools?: string[]
  knowledgeBaseIds?: number[]
  rateLimit?: number
  maxConcurrent?: number
}

export interface UpdateAgentDTO {
  agentName?: string
  agentType?: string
  description?: string
  /** 不传 = 不改；传空对象 = 清掉专属模型配置，改为继承全局默认模型 */
  llmConfig?: LlmConfig | Record<string, never>
  /** 不传 = 不改；传空数组 = 恢复为全部可用工具 */
  tools?: string[]
  knowledgeBaseIds?: number[]
  rateLimit?: number
  maxConcurrent?: number
  status?: number
}

export interface QueryAgentDTO {
  agentName?: string
  agentType?: string
  pageNum?: number
  pageSize?: number
}

/**
 * 用户相关类型
 */
export interface UserInfo {
  userId: number
  username: string
  nickname?: string
  email?: string
  avatar?: string
  phone?: string
  roles?: string[]
  permissions?: string[]
}

export interface LoginDTO {
  username: string
  password: string
  /** 租户编码（大小写不敏感）；留空时按访问域名识别，仍未识别则登录平台租户 */
  tenantCode?: string
  /** @deprecated 兼容旧调用方；登录页请用 tenantCode */
  tenantId?: number
}

/** 登录页配置：租户字段的呈现方式 */
export interface LoginConfigVO {
  /** hidden（已按访问域名识别出租户）/ optional（留空登录平台租户）/ required */
  tenantField: 'hidden' | 'optional' | 'required'
  resolvedTenantCode?: string
  resolvedTenantName?: string
}

export interface LoginVO extends UserInfo {
  token: string
}

export interface UserVO {
  userId: number
  username: string
  nickname?: string
  email?: string
  phone?: string
  avatar?: string
  status: number
  tenantId?: number
  tenantName?: string
  roles?: RoleVO[]
  createTime: string
  updateTime: string
}

export interface CreateUserDTO {
  username: string
  password: string
  nickname?: string
  email?: string
  phone?: string
  roleIds?: number[]
}

export interface UpdateUserDTO {
  nickname?: string
  email?: string
  phone?: string
  status?: number
  roleIds?: number[]
}

export interface QueryUserDTO {
  username?: string
  nickname?: string
  email?: string
  status?: number
  pageNum?: number
  pageSize?: number
}

export interface ResetPasswordDTO {
  userId: number
  newPassword: string
}

/**
 * 角色相关类型
 */
export interface RoleVO {
  roleId: number
  roleName: string
  roleCode: string
  description?: string
  status: number
  permissions?: PermissionVO[]
  createTime: string
  updateTime: string
}

export interface CreateRoleDTO {
  roleName: string
  roleCode: string
  description?: string
  permissionIds?: number[]
}

export interface UpdateRoleDTO {
  roleName?: string
  description?: string
  status?: number
  permissionIds?: number[]
}

export interface QueryRoleDTO {
  roleName?: string
  roleCode?: string
  status?: number
  pageNum?: number
  pageSize?: number
}

/**
 * 权限相关类型
 *
 * 字段名以后端为准（PermissionVO / CreatePermissionDTO / UpdatePermissionDTO）：
 * 类型是 permissionType（不是 type）、路由路径是 path（不是 resourcePath）、显示与否是 visible。
 * 前端自己另起名字时页面看着正常、接口却收不到——菜单管理页曾因此整棵树是空的。
 */
export interface PermissionVO {
  permissionId: number
  parentId?: number
  permissionCode: string
  permissionName: string
  /** 1-菜单，2-按钮，3-接口 */
  permissionType?: number
  /** 路由路径（菜单类型专用） */
  path?: string
  /** 组件路径（菜单类型专用） */
  component?: string
  icon?: string
  sortOrder?: number
  /** 0-隐藏，1-可见 */
  visible?: number
  /** 0-禁用，1-启用 */
  status?: number
  children?: PermissionVO[]
  createTime: string
  updateTime: string
}

export interface CreatePermissionDTO {
  /** 父权限 ID（0 表示根节点），后端必填 */
  parentId: number
  permissionCode: string
  permissionName: string
  /** 1-菜单，2-按钮，3-接口，后端必填 */
  permissionType: number
  path?: string
  component?: string
  icon?: string
  sortOrder?: number
  /** 0-隐藏，1-可见 */
  visible?: number
}

/** 后端更新接口不改编码与上级，只能改这些 */
export interface UpdatePermissionDTO {
  permissionName?: string
  path?: string
  component?: string
  icon?: string
  sortOrder?: number
  visible?: number
  /** 0-禁用，1-启用 */
  status?: number
}

/** 权限树接口不收查询参数：按名称 / 编码的筛选在前端做，这两个字段只给页面用 */
export interface QueryPermissionDTO {
  permissionName?: string
  permissionCode?: string
}

/**
 * 租户相关类型
 */
export interface TenantVO {
  tenantId: number
  tenantName: string
  tenantCode: string
  contact?: string
  phone?: string
  email?: string
  status: number
  /** 过期时间（yyyy-MM-dd HH:mm:ss）；为空表示永久有效 */
  expireTime?: string | null
  createTime: string
  updateTime: string
}

export interface CreateTenantDTO {
  tenantName: string
  tenantCode: string
  contact?: string
  phone?: string
  email?: string
}

export interface UpdateTenantDTO {
  tenantName?: string
  contact?: string
  phone?: string
  email?: string
  /** 过期时间（yyyy-MM-dd HH:mm:ss，必须晚于当前时间）；不传表示保持不变 */
  expireTime?: string
  /** 设为永久有效（清除过期时间）；与 expireTime 不能同时提供 */
  permanent?: boolean
}

export interface QueryTenantDTO {
  tenantName?: string
  tenantCode?: string
  status?: number
  pageNum?: number
  pageSize?: number
}
