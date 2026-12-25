# D5 Agent 身份与注册表设计方案

> 路线图：Q1 · 线 D 第 5 项。目标：把 Agent 当作有负责人、用途、权限范围、生命周期的"数字员工"来管理，
> 而不是借用某个用户的身份或一个长期 sk- token；补齐按 Agent 归因的审计、短期可撤销凭据，以及 WAG 形状的对外授权说明。

## 1. 注册表字段（迁移 V64）

`lumina_agent` 新增列：

| 列 | 说明 |
|---|---|
| `owner_user_id` | 负责人用户 ID（数字员工的人类负责人；创建时默认创建人） |
| `purpose` | 用途说明 |
| `permission_scope` | 权限范围：允许使用的工具名白名单（逗号分隔，NULL=不额外限制） |
| `lifecycle_status` | 生命周期：`DRAFT` / `ACTIVE` / `SUSPENDED` / `RETIRED`（存量默认 ACTIVE） |
| `lifecycle_reason` | 最近一次生命周期变更原因 |
| `registered_at` | 身份注册（首次激活）时间（存量回填为 `create_time`） |

`lumina_audit_log` 新增 `agent_id BIGINT NULL`（+ 索引 `idx_audit_agent`），`lumina_audit_log` 在
`TenantLineHandler.ALWAYS_IGNORE` 中，查询仍手动按 `tenant_id` 过滤并支持可选的 `agentId` 过滤。

新建表 `lumina_agent_credential`：`credential_id`（UUID，对外 ID）、`agent_id`、`tenant_id`、`name`、
`token_hash`（SHA-256，唯一索引）、`token_prefix`（仅展示）、`scopes`（当前仅支持 `agent:execute`）、
`expires_at`（短期，60s~86400s，默认 3600s）、`revoked` / `revoked_at` / `revoked_by`、`last_used_at`、
`issued_by`、`create_time` / `update_time` / `deleted`。

## 2. 生命周期状态机（领域方法 `Agent.changeLifecycle` / `Agent.ensureExecutable`）

```
DRAFT ──→ ACTIVE（写 registered_at）
  │          │  ↑
  │          ↓  │
  │      SUSPENDED
  │          │
  └──→ RETIRED ←┘（终态，不可再变更）
```

- `DRAFT`：未激活，不可执行（400 `errCode=20012`）；
- `ACTIVE`：正常；仍需 `status=1`（禁用返回 `AGENT_NOT_ACTIVE`）；
- `SUSPENDED`：治理暂停，执行拒绝（403 `errCode=20013`）、公开分享不可用、凭据失效，且**撤销该 Agent 全部凭据**；
- `RETIRED`：退役（403 `errCode=20014`），同样撤销全部凭据，终态不可恢复；
- 非法转换返回 400 `errCode=20015`（`AGENT_LIFECYCLE_TRANSITION_INVALID`）。

执行入口强制校验：`AgentServiceImpl.buildExecutionConfig` 调用 `agent.ensureExecutable()`（同步、流式、多模态、
异步任务、触发器、工作流等所有执行路径共用）。公开分享（B3）与 Agent 凭据校验同样要求 `status=1 && lifecycle=ACTIVE`。

### 权限范围执行

`permission_scope` 非空时，`buildExecutionConfig` 把 `AgentConfig.toolConfig.tools` 与白名单取交集
（去重、trim；收窄时记录日志）。空/NULL 表示不额外限制（受 Agent 自身 tools 配置约束）。

> **v3.15 修正（行业包落地时发现）**：引擎里"空白名单"的含义是"全部已发现工具"，所以收窄的结果不能是空列表——
> 此前没配工具白名单的 Agent 与任何范围取交集都是空，权限范围对它完全不生效；白名单与权限范围没有交集时落成空列表，
> 反而变成全部工具。现在的三条规则（`AgentServiceImpl.narrowToolsByScope`）：
> ① 配置的就是"一个工具都不要"（白名单只写 `none`）：原样保留；
> ② 没配白名单（= 全部工具）：交集就是权限范围本身；
> ③ 配了白名单但与权限范围没有交集：写成显式的 `none`，一个工具都不注册。
> 权限范围里一个有效工具名都没有（如只有逗号）按"不额外限制"处理并记告警。

## 3. 短期可撤销凭据

### 3.1 签发 / 列表 / 撤销（`AgentIdentityController`）

| 方法 | 路径 | 权限 | 说明 |
|---|---|---|---|
| GET | `/api/v1/agents/{agentId}/identity` | `agent:list` | 身份与注册表（含负责人用户名、有效凭据数） |
| PUT | `/api/v1/agents/{agentId}/identity` | `agent:update` | 更新负责人/用途/权限范围/生命周期（`@Audit module=agent_identity`） |
| GET | `/api/v1/agents/{agentId}/credentials` | `agent:update` | 凭据列表（不含明文） |
| POST | `/api/v1/agents/{agentId}/credentials` | `agent:update` | 签发（仅 ACTIVE 且启用；明文只在本次响应返回） |
| POST | `/api/v1/agents/{agentId}/credentials/{credentialId}/revoke` | `agent:update` | 撤销（幂等、立即生效） |

- 明文格式 `sk-agent-<32 位 Base62>`，仍以 `sk-` 开头以复用现有 API Token 认证链路；DB 仅存 SHA-256 与 16 字符前缀；
- `ttlSeconds` 默认 3600，范围 60~86400；
- `scopes` 仅支持 `agent:execute`（超出返回 `AGENT_CREDENTIAL_INVALID_SCOPE`）。

### 3.2 校验与独立主体

- 校验入口复用 `ApiTokenServiceImpl.validateToken`：先查用户 API Token（Redis 5 分钟缓存），哈希未命中时回源
  `AgentCredentialValidationMapper`（JOIN `lumina_agent`），**每次回源 DB 不缓存**——撤销、过期、停用、暂停、退役立即生效；
- 校验同时检查：未撤销、未过期、`agent.status=1`、`lifecycle_status=ACTIVE`、凭据租户与 Agent 租户一致；
- 返回 `ApiTokenUserVO`：`agentId` 非空、`userId` 为空、`username=Agent 名称`、`roles=AGENT_CLIENT`、`scopes=凭据 scope`；
- 网关 `ApiTokenAuthGlobalFilter` 与单体 `StandaloneJwtFilter` 在该场景只注入 `X-Agent-Id`（不伪造 `X-User-Id`）；
  `TenantIsolationInterceptor` 把 `X-Agent-Id` 写入 `BaseContext`（`AGENT_ID` 审计归因 + `CALLER_AGENT_ID` 调用方主体）；
  `PermissionCheckInterceptor` 允许 `userId==null && agentId!=null` 的已认证主体按 `X-Permissions` 鉴权；
- 最小权限边界：`AgentServiceImpl` 在同步/流式/多模态执行入口校验 `CALLER_AGENT_ID`——Agent 凭据只能调用自身绑定的 Agent，
  调用其它 Agent 返回 403；非 `agent:execute` 的管理端点因 scope 不足返回 403。

## 4. 按 Agent 归因的审计

- `BaseContext` 新增 `getAgentId/setAgentId/clearAgentId`，并注册 `AgentIdThreadLocalAccessor` 到
  `ContextPropagationAutoConfiguration`，随 Reactor 上下文传播到工具/引擎线程；
- `AuditEvent` / `AuditLogDO` / `AuditLogVO` 新增 `agentId`；`AuditAspect` 读取 `BaseContext.getAgentId()`；
- 归因来源：① Agent 凭据调用（`X-Agent-Id` 注入）；② 用户执行 Agent 时由 `buildExecutionConfig` 写入目标 Agent；
  ③ 公开分享对话由执行管线写入被分享 Agent；
- 查询：`GET /api/v1/audit-logs?agentId=...`（`AuditLogService.listAuditLogs` 新增 6 参重载并过滤 `agent_id`），
  前端审计页新增 Agent 列与按 Agent ID 过滤。

## 5. 与 WAG 的关系（只跟随标准，不绑定草案）

WAG（Workload Authorization Grant，Anthropic 2026-12 提出的基于 OAuth 的个人草案）的形状：
工作负载身份提供方签发短期 JWT（`typ: oauth-wag+jwt`、不可重新分配的 `sub`），再经 RFC 7523 JWT bearer 换取受限 token。

本实现的对应关系与刻意差异：

| WAG 草案要素 | Lumina D5 现状 | 说明 |
|---|---|---|
| 工作负载独立身份 | `lumina_agent` 注册表 + `X-Agent-Id` / `BaseContext.agentId` | 自有能力先行 |
| 短期凭据 | `lumina_agent_credential`（最长 24h，SHA-256 存库） | 草案未定义撤销，本实现每请求回源 DB 支持即时撤销 |
| 受限 token / resource | 凭据 scope 仅 `agent:execute`；模型/Agent 边界限制 | 不实现 OAuth 交换端点 |
| 提供方注册 | 每个 Agent 绑定自身凭据 | 无需逐 agent 注册也能内网使用 |

待 IETF 草案稳定后再评估增加 `/oauth/token` 交换端点（签发短期 JWT + RFC 7523），当前不引入外部授权服务器依赖。

## 6. 测试

- business-agent：`AgentLifecycleTest`（9：可执行判定、状态迁移、终态、非法目标）、`AgentIdentityServiceImplTest`（8：
  身份查询、负责人租户校验、字段归一化与清空、暂停/退役撤销凭据、非法迁移、DRAFT→ACTIVE 注册时间）、
  `AgentCredentialServiceImplTest`（7：签发哈希/前缀/过期、TTL 边界、scope 校验、暂停不可签发、列表标志、撤销幂等、归一化）。
- base：`ApiTokenServiceImplAgentCredentialTest`（8：有效凭据独立主体、撤销/过期/停用/暂停/退役/租户不一致、
  普通 Token 路径不受影响、非 Agent 未知 Token 走凭据查询）。
- framework：`ContextPropagationTest` 补 agentId 嵌套线程传播；`PermissionCheckInterceptor` 相关用例沿用。
- gateway：`ApiTokenAuthGlobalFilterTest` 新增 Agent 凭据只注入 `X-Agent-Id` 的用例；standalone：`StandaloneJwtFilterTest`
  新增 Agent 凭据头用例。
- 前端：`AgentIdentityPanel.test.ts`（8：展示、保存、清空负责人、暂停带原因、取消提示、签发明文一次性、撤销、权限隐藏）。
