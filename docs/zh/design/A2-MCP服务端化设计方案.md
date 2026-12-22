# A2 MCP 服务端化设计方案

> 路线图：Q2 · 线 A 第 2 项。目标：把 Lumina 自身暴露为 MCP Server，让 Claude / Cursor / IDE 插件 / 其它 Agent 把
> "Lumina 的 Agent、工作流、知识库、技能"当工具直接挂上——不打入口之争，做入口背后的供给方。
> 落地过程中先堵住了两个会让这条通路不可信的前置问题：API Token 可以签出超过属主权限的 scope；
> MCP SDK 0.11.x 与 AgentScope 2.0.0 在 json-schema-validator 上主版本冲突。

## 1. 范围与结论

| 项 | 结论 |
|---|---|
| 传输 | Streamable HTTP **无状态**端点 `POST /mcp`（SDK `HttpServletStatelessServerTransport`） |
| 认证 | 复用现有链路：微服务模式网关校验 `sk-` API Token / `sk-agent-` 凭据；单体模式 `StandaloneJwtFilter`（JWT 或 sk-） |
| 工具 | 6 个：Agent 执行、工作流触发、知识库检索、技能目录 + 两个发现类只读工具 |
| 权限 | 工具按主体权限校验（Token scope / 用户权限 / Agent 凭据 scope），`ToolAnnotations` 与只读判定同口径 |
| 安全边界 | 原生 Servlet 不走 MVC 拦截器：`McpGuardFilter`（Origin/Host/网关信任/认证）+ `McpTransportShieldFilter`（响应护栏） |
| 不做 | 资源（resources）、提示词（prompts）、服务端主动通知、带会话的 Streamable HTTP、YOLO 会话模式 |

## 2. 传输选型：无状态 Streamable HTTP

选 `McpServer.sync(McpStatelessServerTransport)` 而非带会话的 `HttpServletStreamableServerTransportProvider`：

- 网关后多实例轮询时不需要粘性会话；
- 每个请求独立认证，不存在"会话被另一个 Token 接管"的面；
- 服务端不保留会话状态，没有会话回收的泄漏面（0.11.x 的带会话传输只在 DELETE / 关闭时回收）。

代价：不支持服务端主动通知（`GET /mcp` 返回 405），工具调用结果随 POST 响应返回。工具集是静态的，不需要会话状态。

装配（`McpServerConfig`，`lumina.mcp.server.enabled=true` 默认开启）：

```
McpTransportShieldFilter（响应护栏）
  └─ McpGuardFilter（Origin / Host / 网关信任 / 认证 → 固化调用方主体）
       └─ HttpServletStatelessServerTransport（SDK 传输 Servlet，/mcp）
            └─ McpStatelessSyncServer → McpToolCatalog → LuminaMcpTool*
```

- 工具在请求线程内联执行（`immediateExecution(true)`）：`BaseContext`（租户隔离 / 权限）在调用期间始终有效。
- JSON 走应用统一的 `ObjectMapper`（`JacksonMcpJsonMapper`），与 REST 面同一套序列化规则。
- 关闭时 `McpStatelessSyncServer.close()`。

## 3. 认证、信任与守卫（`McpGuardFilter`）

SDK 的 HTTP 传输默认不认证、也不校验 Origin（官方文档明示的 DNS rebinding 风险）；而 `/mcp` 是原生 Servlet，
`GatewayTrustInterceptor` / `TenantIsolationInterceptor` / `PermissionCheckInterceptor` 这些 MVC 拦截器都不经过它。
守卫按顺序做五件事：

1. **方法**：只放行 POST / GET / DELETE；`OPTIONS` 与其它方法 405（不提供跨域预检，浏览器来源需显式加入白名单）。
2. **Origin**：带 `Origin` 的请求必须命中 `lumina.mcp.server.allowed-origins`，否则 403（MCP 客户端不是浏览器，正常不带）。
3. **Host**：配置了 `allowed-hosts` 时，`Host` 头必须命中，否则 403。
4. **网关信任**：复用 `GatewayTrustInterceptor.isTrusted(request)`——微服务模式要求请求带网关内部令牌，
   直连服务端口的人随手写的 `X-User-Id: 1` / `X-Roles: SUPER_ADMIN` 在这里被挡下（401）。
5. **认证**：`TenantIsolationInterceptor.populateContext(request)` 恢复 `BaseContext`，再由 `McpCaller.current()`
   固化主体；既无用户也无 Agent 身份 → 401（JSON-RPC `-32001` + `WWW-Authenticate: Bearer`）。

单体模式下第 4 步恒为可信（未配置网关令牌），认证由 `StandaloneJwtFilter`（order=1）在守卫之前完成：
匿名请求得到的是平台统一的 401 错误体；守卫自己的 401 只在"可信转发但没有身份头"的异常装配下出现。
**`/mcp` 不能进白名单**（`lumina.security.whitelist.paths`），否则匿名可达。

调用方主体（`McpCaller`）放进 `McpTransportContext`，工具执行前据此恢复上下文。

## 4. 响应护栏（`McpTransportShieldFilter`）

SDK 0.17.0 的无状态传输在处理失败时，把 `McpError` **整个异常对象**序列化给客户端——连同 `stackTrace`
（类名、文件名、行号），HTTP 500；消息格式错误 / 缺 Accept 头时同样如此（400）；对未声明能力的方法
（如 `resources/list`）也走这条路径，而不是 JSON-RPC 的 `-32601`。

护栏包在传输外面缓冲响应，只改写"序列化的 Java 异常"这一种报文：

| 情形 | 响应 |
|---|---|
| 未支持的方法 | HTTP 200 + `{"error":{"code":-32601,"message":"Method not found: resources/list"}}` |
| 其它服务端失败 | HTTP 500 + `-32603`，只带一个可查日志的 `reference` |
| 请求格式问题 | 保留原状态码（4xx）+ `-32600`，保留 SDK 的说明文字 |

正常报文原样透传；无状态端点的响应是一次性 JSON（或单条 SSE 事件），不需要流式转发。

## 5. 工具目录（`McpToolCatalog` / `LuminaMcpTool`）

| 工具 | 权限（任一） | 注解 | 审计 |
|---|---|---|---|
| `lumina_list_agents` | `agent:list` / `agent:execute` | 只读、幂等 | 否 |
| `lumina_execute_agent` | `agent:execute` | 非只读、开放世界 | 是 |
| `lumina_list_workflows` | `workflow:list` / `workflow:execute` | 只读、幂等 | 否 |
| `lumina_run_workflow` | `workflow:execute` | 非只读、**destructiveHint**、开放世界 | 是 |
| `lumina_search_knowledge` | `knowledge:list` | 只读、幂等 | 否 |
| `lumina_list_skills` | `skill:list` | 只读、幂等 | 否 |

- **发现类工具同时接受执行权限**：能执行的主体必须能发现可执行对象，否则只带默认 scope（`agent:execute`）
  的 API Token 用不了 MCP 服务端——与 `/v1/models` 的口径一致。
- **注解与 `ReadOnlyToolClassifier` 同语义**：只有可证明无副作用的工具才标 `readOnlyHint`。
- **权限按 OR 语义校验**（与 `@RequirePermission` 默认一致），超级管理员拥有全部权限。
- **调用链**：恢复调用方上下文 → 校验权限 → 校验参数结构 → 执行 → JSON 结果；任何错误都以 `isError=true`
  的 `CallToolResult` 返回，不中断协议。未预期异常的 message（可能带连接串、SQL 片段）只进日志与审计，
  客户端只拿到 `reference`。
- **参数结构校验**：SDK 不在服务端按 `inputSchema` 校验实参。工具 Schema 声明了 `additionalProperties:false`，
  服务端自己兑现——未声明的参数、缺失的必填参数在进工具之前拦下；参数类型由各工具的解析逻辑收口
  （缺参、非法值、超长输入 → `McpToolException`）。Schema 在装配期解析一次，写坏了应用起不来。
- **审计**（`module=mcp_server`、`action=EXECUTE`、`targetType=McpTool`、`requestMethod=MCP`）：会改变状态的工具
  无论成败都留痕（权限拒绝同样记录），只读工具不写；参数校验失败不写——对应 Controller 上 `@Valid` 拦下的 400。
  Agent 凭据调用按 `agentId` 归因。
- **会话模式只开放 PLAN / BUILD**：MCP 客户端没有交互式审批界面，YOLO 不对外开放；BUILD 下非只读工具仍走通知审批链路。
- **Agent 凭据不能调用 `lumina_execute_agent`**：凭据只能执行自身绑定的 Agent（D5 最小权限边界），经 MCP 调用恒为
  自执行——除了一层层递归调用自己、耗尽 Token 与线程之外没有别的用途。
- **一次性执行**：`lumina_execute_agent` 不带会话（`conversationUuid=null`），不落会话与消息，Token 用量进 `lumina_agent_trace`。

## 6. 前置修复：API Token 的 scope 不能超过属主权限

v3.15 之前 `ApiTokenServiceImpl.createToken` 把 DTO 里的 `scopes` 原样落库、校验时原样下发：任何能建 Token 的用户都能
给自己签任意 scope。当时 sk- 令牌只被 `/v1/**` 认可（只看 `agent:execute`），影响面有限；MCP 服务端把
`workflow:execute` 等更多权限带到 sk- 面之后，这个缺口就成了提权路径。

- **签发**：scope 去空白、去重，逐项校验不超过创建者自己的权限（`BaseContext.hasPermission`，支持通配），否则
  403 `API_TOKEN_SCOPE_EXCEEDS_OWNER`（`errCode=1008`）并列出超出的项。
- **校验**：每次校验（含缓存命中）都与属主当前权限取交集（`UserIdentityService.currentPermissions`：优先身份快照，
  无快照回源数据库；超级管理员折叠为 `*`）。缓存里始终保存 Token 自身申请的 scope，属主重新获得权限后 Token 自动恢复；
  属主权限被收回则立即失效，不等 5 分钟缓存过期。
- **Agent 凭据不走属主收敛**：它的 scope 由凭据签发规则约束（仅 `agent:execute`）。
- 升级前签发、超出属主权限的存量 Token：不会沿用，也不会整体作废——收敛为交集（可能为空）。

## 7. 依赖对齐：MCP SDK 0.11.3 → 0.17.0

AgentScope 2.0.0 自己声明 `json-schema-validator 2.0.0`，其 `ToolValidator` 直接使用 2.x API；MCP SDK 0.11.3 的服务端路径
依赖 1.5.7（`SpecVersion$VersionFlag`）。同一类路径上二者只能活一个——服务端 Bean 构造时
`NoClassDefFoundError`，而把 networknt 钉回 1.x 会打断 AgentScope 的工具参数校验（核心执行路径）。
唯一正确的做法是把 MCP SDK 对齐到 AgentScope 声明的 0.17.0：

- `mcp` 0.17.0 是聚合包（`mcp-core` + `mcp-json-jackson2`），后者依赖 networknt 2.0.0，冲突消失；
- 客户端差异仅 1 处：`StdioClientTransport` 构造器改为 `(ServerParameters, McpJsonMapper)`；
- 服务端 API：`McpTransportContext` 迁到 `io.modelcontextprotocol.common` 且不可变（`create(Map)`）；
  `Tool.builder().inputSchema(..)` 接收 `JsonSchema` 记录而非字符串；传输构建器用 `jsonMapper(McpJsonMapper)`；
  `contextExtractor` 为单参 `extract(HttpServletRequest)`。

这次对齐属于"修正现状类路径的不一致"，不是路线图里说的依赖升级窗口（AgentScope 2.1 / MCP SDK 2.x / A2A 1.0）——
后者仍按原触发条件另行评估。

## 8. 网关与单体放行

- 网关：`ApiTokenAuthGlobalFilter.isOpenApiPath` 覆盖 `/mcp`（及其子路径；`/mcpx` 这类只是前缀相似的路径不算）；
  `nacos-config/lumina-gateway.yaml` 新增路由 `lumina-agent-mcp-server-route`（`Path=/mcp` → `lb://lumina-agent-service`，
  `StripPrefix=0`），JWT 白名单加入 `/mcp`——网关模式下 `/mcp` 只接受 `sk-` Token，JWT 不再被接受。
- 单体：`lumina-standalone/src/main/resources/application.yml` 新增 `lumina.mcp.server` 块；`/mcp` 不进白名单。
- 配置（`lumina.mcp.server.*`）：

| 键 | 默认 | 说明 |
|---|---|---|
| `enabled` | `true` | 关闭后端点、Servlet、守卫一并不装配 |
| `endpoint` | `/mcp` | 改路径时网关路由与白名单必须同步 |
| `name` / `version` | `lumina` / `3.15.0` | `initialize` 返回的 `serverInfo` |
| `allowed-origins` | 空 | 允许的浏览器来源；带 `Origin` 的请求必须命中 |
| `allowed-hosts` | 空 | 允许的 `Host` 头（含端口）；留空不校验，生产建议配置 |

## 9. 客户端接入

通用（任何支持 Streamable HTTP 的 MCP 客户端）：

```json
{
  "mcpServers": {
    "lumina": {
      "type": "http",
      "url": "https://<lumina-host>/mcp",
      "headers": { "Authorization": "Bearer <sk- API Token>" }
    }
  }
}
```

Lumina 自己作为客户端挂自己（`lumina.mcp.servers[]`，或经 `POST /api/v1/mcp/servers` 运行时注册）：

```yaml
lumina:
  mcp:
    enabled: true
    servers:
      - name: lumina-self
        transport: streamable-http
        url: http://127.0.0.1:8080/mcp
        headers:
          Authorization: "Bearer ${LUMINA_SELF_TOKEN}"
```

Token 的 scope 决定能用到哪些工具：默认 scope（`agent:execute`）可发现 Agent 并执行；工作流 / 知识库 / 技能目录
需要对应权限的 scope。

## 10. 验证

- 单元 / 协议级（business-agent）：守卫 8、响应护栏与协议 10（装配复用 `McpServerConfig` 的 Bean 方法，按 JSON-RPC 报文进出）、
  工具目录 17、六个工具 20、工具定义对账 4（每个工具声明权限、只读提示与权限层级一致、Schema 是关闭的 object）、
  网关路由对账 2、权限码存在性 2（含 MCP 工具）；客户端 40、网关 10（`/mcp` 的放行与拒绝）；base：Token scope 13、身份服务 +5。
- 真实进程（单体模式，`scripts/mcp/mcp_server_smoke.sh`，47 项）：sk- Token 经 `StandaloneJwtFilter` 进入 `/mcp`，
  `initialize` / `tools/list` / `tools/call` 正常；`lumina_execute_agent` 经真实模型返回（约 1s，Token 用量入 trace）；
  默认 scope 的 Token 可发现 Agent、不能跑工作流；仅 `agent:list` 的 Token 能列不能执行；未声明参数被拒；匿名 401、
  外来 Origin 403、GET 405、畸形 JSON 400（`-32600`）、未支持方法 200（`-32601`，无堆栈）、吊销后 401；
  审计表记录 3 次拒绝 + 1 次成功；Lumina 自己的 MCP 客户端（SDK 0.17.0 streamable-http）从 Lumina 服务端拉到 6 个工具。

## 11. 已知边界与后续

- **自环的嵌套深度**：Agent 凭据调用 `lumina_execute_agent` 已被拒绝；用户 Token 配置自环（Agent 的 MCP 客户端指回本平台
  并持有可执行自身的 Token）时，嵌套执行深度没有平台级上限——A2A / OpenAI 兼容 / MCP 共有的问题，
  建议引入跨请求的调用深度预算（网关注入、逐跳递增）。
- **前端 Token 表单不暴露 scope**：需要 `workflow:execute` 等 scope 的 Token 目前只能经 REST API 创建；
  可在表单里按属主权限给出可勾选的 scope 列表。
- **无服务端通知**：需要进度推送的客户端应改用 `lumina_execute_agent` 的同步结果或 AG-UI / OpenAI 兼容流式端点。
- **会话态工具**：所有工具无状态；带会话的对话式接入走 B5 通道 SPI。
