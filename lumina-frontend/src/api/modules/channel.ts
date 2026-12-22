/**
 * 入站通道 API（钉钉 / 企业微信 / 飞书作为对话入口）+ 普通用户的 IM 账号自助绑定
 */
import request from '../request'
import type { R, PageResult } from '@/types/api'

/** 平台类型（与后端 lumina_inbound_channel.channel_type 一致） */
export type ChannelType = 'DINGTALK' | 'WECOM' | 'FEISHU'

/** 已绑定用户的会话模式（未绑定一律 PLAN） */
export type ChannelSessionMode = 'PLAN' | 'BUILD' | 'YOLO'

/** 通道 VO——平台凭据明文任何接口都不返回，只给已配置的键名 */
export interface InboundChannelVO {
  id: number
  name: string
  channelType: ChannelType
  agentId: number
  agentName?: string
  /** 回调路径（相对应用根，拼上站点 origin 即完整地址） */
  callbackPath?: string
  callbackToken?: string
  /** 已配置的平台凭据键名（不含值） */
  secretKeys?: string[]
  /** 1 = 未绑定的 IM 用户也可匿名对话 */
  allowUnbound: number
  sessionMode: ChannelSessionMode
  sessionTimeoutMinutes: number
  welcomeMessage?: string
  enabled: number
  remark?: string
  createdBy?: number
  createTime?: string
  updateTime?: string
}

/** 创建通道 DTO：secrets 是平台凭据明文，只在请求里出现 */
export interface CreateInboundChannelDTO {
  name: string
  channelType: ChannelType
  agentId: number
  secrets: Record<string, string>
  allowUnbound?: boolean
  sessionMode?: ChannelSessionMode
  sessionTimeoutMinutes?: number
  welcomeMessage?: string
  remark?: string
  enabled?: boolean
}

/** 更新通道 DTO：类型不可改；secrets 传了就整体替换 */
export interface UpdateInboundChannelDTO {
  name: string
  agentId: number
  secrets?: Record<string, string>
  allowUnbound?: boolean
  sessionMode?: ChannelSessionMode
  sessionTimeoutMinutes?: number
  welcomeMessage?: string
  remark?: string
  enabled?: boolean
}

/** 平台凭据连通性验证结果 */
export interface ChannelVerifyVO {
  verified: boolean
  detail: string
}

/** IM 用户 ↔ Lumina 账号绑定 */
export interface ChannelIdentityVO {
  id: number
  channelId: number
  channelName?: string
  channelType?: ChannelType
  /** 钉钉 senderStaffId / 企微 userid / 飞书 open_id */
  platformUserId: string
  platformUserName?: string
  userId: number
  username?: string
  boundAt?: string
  lastSeenAt?: string
}

/** IM 会话 ↔ Lumina 会话映射 */
export interface ChannelConversationVO {
  id: number
  channelId: number
  platformChatId: string
  platformUserId: string
  conversationUuid: string
  messageCount: number
  lastActiveAt?: string
  createTime?: string
}

/** 普通用户可见的通道精简信息 */
export interface ChannelOptionVO {
  id: number
  name: string
  channelType: ChannelType
  allowUnbound: number
  bound: boolean
}

/** 绑定码——明文只在签发响应里出现一次 */
export interface ChannelBindCodeVO {
  channelId: number
  channelName: string
  channelType: ChannelType
  code: string
  expiresInSeconds: number
  /** 要在 IM 里发给机器人的那句话 */
  instruction: string
}

const BASE_URL = '/api/v1/agents/channels'
const BINDING_URL = '/api/v1/channels/bindings'

// ==================== 通道管理（agent:channel）====================

export function createChannel(data: CreateInboundChannelDTO) {
  return request.post<R<InboundChannelVO>>(BASE_URL, data)
}

export function listChannels(params: { pageNum?: number; pageSize?: number; channelType?: ChannelType; enabled?: boolean }) {
  return request.get<R<PageResult<InboundChannelVO>>>(BASE_URL, { params })
}

export function getChannel(id: number) {
  return request.get<R<InboundChannelVO>>(`${BASE_URL}/${id}`)
}

export function updateChannel(id: number, data: UpdateInboundChannelDTO) {
  return request.put<R<InboundChannelVO>>(`${BASE_URL}/${id}`, data)
}

/** 删除通道（同时清除其绑定与会话映射） */
export function deleteChannel(id: number) {
  return request.delete<R<void>>(`${BASE_URL}/${id}`)
}

/** 轮换回调地址标识：旧地址立即 404 */
export function rotateChannelToken(id: number) {
  return request.post<R<InboundChannelVO>>(`${BASE_URL}/${id}/callback-token/rotate`)
}

/** 调用平台接口验证凭据可用 */
export function verifyChannel(id: number) {
  return request.post<R<ChannelVerifyVO>>(`${BASE_URL}/${id}/verify`)
}

export function listChannelIdentities(id: number, params: { pageNum?: number; pageSize?: number }) {
  return request.get<R<PageResult<ChannelIdentityVO>>>(`${BASE_URL}/${id}/identities`, { params })
}

/** 管理员解绑某个 IM 用户 */
export function unbindChannelIdentity(id: number, identityId: number) {
  return request.delete<R<void>>(`${BASE_URL}/${id}/identities/${identityId}`)
}

export function listChannelConversations(id: number, params: { pageNum?: number; pageSize?: number }) {
  return request.get<R<PageResult<ChannelConversationVO>>>(`${BASE_URL}/${id}/conversations`, { params })
}

// ==================== IM 账号自助绑定（agent:execute）====================

/** 当前租户可绑定的通道（含我是否已绑定） */
export function listBindingOptions() {
  return request.get<R<ChannelOptionVO[]>>(`${BINDING_URL}/options`)
}

/** 我的 IM 账号绑定 */
export function listMyBindings() {
  return request.get<R<ChannelIdentityVO[]>>(`${BINDING_URL}/mine`)
}

/** 为当前用户签发一次性绑定码 */
export function issueBindCode(channelId: number) {
  return request.post<R<ChannelBindCodeVO>>(`${BINDING_URL}/${channelId}/bind-code`)
}

/** 解绑我的一个 IM 账号 */
export function unbindMine(identityId: number) {
  return request.delete<R<void>>(`${BINDING_URL}/${identityId}`)
}
