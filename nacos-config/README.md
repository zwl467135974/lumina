# Nacos 配置目录

本目录下的 YAML 文件是需要导入到 Nacos 配置中心的服务配置。

## 架构说明

```
本地 application.yml（极简）          nacos-config/*.yaml（完整业务配置）
┌──────────────────────────┐         ┌──────────────────────────────┐
│ server.port              │         │ spring.datasource (MySQL)    │
│ spring.application.name  │         │ spring.data.redis (Redis)    │
│ spring.cloud.nacos       │ ──┐     │ spring.flyway                │
│ spring.config.import     │   │     │ mybatis-plus                 │
└──────────────────────────┘   │     │ lumina.* (JWT/LLM/RAG/...)   │
                               └────→│ spring.cloud.gateway.routes  │
                                     │ logging / management         │
                                     └──────────────────────────────┘
```

**本地 `application.yml` 只保留 Nacos 连接配置**，所有业务配置通过 `spring.config.import` 从 Nacos 拉取。

## 文件说明

| 文件 | Nacos Data ID | 服务 | 内容 |
|------|---------------|------|------|
| `lumina-gateway.yaml` | `lumina-gateway.yaml` | Gateway (8080) | 网关路由 + Redis + JWT + 限流 + 网关信任令牌（`lumina.security.gateway.token`）；MCP Server 端点路由 `lumina-agent-mcp-server-route`（`Path=/mcp`，只接受 sk- Token） |
| `lumina-business-base.yaml` | `lumina-business-base.yaml` | Base (8082) | MySQL + Flyway + MyBatis + JWT |
| `lumina-agent-service.yaml` | `lumina-agent-service.yaml` | Agent (8081) | MySQL + RocketMQ + LLM + RAG + 存储 + 工具安全与审批（`lumina.agent.tool.security`，默认非只读操作需确认；回退 `ask-non-readonly: false`）+ MCP 服务端（`lumina.mcp.server`） |

## Nacos 配置

- **Server**: `localhost:8848`
- **Namespace**: `dev`
- **Group**: `LUMINA_GROUP`
- **Data ID**: 文件名（如 `lumina-gateway.yaml`）
- **Format**: YAML

## 导入方式

1. 启动 Nacos
2. 在 Nacos 控制台创建 namespace `dev`
3. 在 `dev` namespace 下创建配置：
   - Group: `LUMINA_GROUP`
   - Data ID: `lumina-gateway.yaml` / `lumina-business-base.yaml` / `lumina-agent-service.yaml`
   - 格式: YAML
   - 内容: 复制本目录下对应文件的内容
4. 启动服务（自动从 Nacos 拉取配置）

## 环境变量

配置中使用 `${}` 占位符，可通过环境变量覆盖：

| 变量 | 默认值 | 说明 |
|------|--------|------|
| `NACOS_SERVER_ADDR` | `localhost:8848` | Nacos 地址 |
| `NACOS_NAMESPACE` | `dev` | Nacos namespace |
| `NACOS_GROUP` | `LUMINA_GROUP` | Nacos group |
| `SPRING_DATASOURCE_URL` | `jdbc:mysql://localhost:3306/lumina_dev...` | MySQL 连接 |
| `SPRING_DATASOURCE_PASSWORD` | `123456` | MySQL 密码 |
| `SPRING_DATA_REDIS_HOST` | `localhost` | Redis 地址 |
| `SPRING_DATA_REDIS_PASSWORD` | (空) | Redis 密码 |
| `LLM_API_KEY` | (空) | LLM API Key |
| `LLM_TYPE` | `dashscope` | LLM 提供商 |
| `LLM_MODEL` | `qwen-plus` | LLM 模型 |
| `RAG_ENABLED` | `false` | 是否启用 RAG |
| `LUMINA_GATEWAY_TOKEN` | (空，**必填**) | 网关 → 业务服务内部令牌（gateway / business-base / agent-service 必须一致，≥32 字符；未配置时服务拒绝启动） |
| `LUMINA_GATEWAY_REQUIRED` | `true` | 是否强制要求网关令牌（明确接受"端口只对网关可达"时才设 false） |
| `LUMINA_GATEWAY_PREVIOUS_TOKENS` | (空) | 轮转期仍接受的旧令牌，逗号分隔 |
| `LUMINA_REVOCATION_FAIL_MODE` | `closed` | 会话撤销状态存储（Redis）不可读时：closed = 拒绝并返回 503；open = 退回只信 JWT claims |
| `LUMINA_TENANT_ALLOW_PLATFORM_LOGIN` | `true` | 未提供租户编码时是否默认登录平台租户（系统管理员无需填写编码） |
| `LUMINA_TENANT_REQUIRE_CODE` | `false` | 登录是否必须提供租户编码（或经访问域名识别） |
| `LUMINA_TENANT_BASE_DOMAIN` | (空) | 多租户子域名基域（如 app.example.com：acme.app.example.com → 租户 ACME）；留空不启用 |
| `ROCKETMQ_NAME_SERVER` | `localhost:9876` | RocketMQ NameServer（broker 不可用时消费者后台重试，见配置说明"RocketMQ 消费者韧性"） |
| `ROCKETMQ_AUDIT_LOG_ENABLED` | `true` | 审计日志消费者是否启用（关闭时审计落库走本地事件） |
| `LUMINA_SHARE_RATE_LIMIT` | `20` | 公开分享对话限频：每分享每访客 IP 每分钟最大请求数 |
| `LUMINA_TRIGGER_WEBHOOK_RATE_LIMIT` | `60` | 入站 Webhook 触发器限频：每触发器每来源 IP 每分钟最大请求数（签名校验之前先计数；`<=0` 不限制，超出 429） |
| `LUMINA_TRIGGER_WEBHOOK_MAX_BODY_BYTES` | `65536` | 入站 Webhook 请求体上限（字节；超出返回 413，不读入内存） |
| `LUMINA_CHANNEL_RATE_LIMIT` | `20` | 入站通道限频：每通道每平台用户每分钟最大消息数（`<=0` 不限制；超限消息丢弃并提示一次） |
| `LUMINA_CHANNEL_MAX_BODY_BYTES` | `65536` | IM 平台回调请求体上限（字节；超出返回 400，不读入内存） |
| `LUMINA_CHANNEL_SEEN_TTL_SECONDS` | `600` | IM 消息去重窗口（秒）：平台重试同一条消息只处理一次 |
| `LUMINA_CHANNEL_BIND_CODE_TTL_SECONDS` | `600` | IM 账号绑定码有效期（秒），一次性 |
| `LUMINA_CHANNEL_BIND_MAX_ATTEMPTS` | `5` | 同一 IM 发送者连续输错绑定码的上限（超过后一个有效期内拒绝再试） |
| `LUMINA_CHANNEL_WORKER_CORE_SIZE` / `LUMINA_CHANNEL_WORKER_MAX_SIZE` | `8` / `32` | 通道线程池：回调线程只验签入队，Agent 执行在独立线程池（满了直接拒绝并提示稍后重试） |
| `MCP_SERVER_ENABLED` | `true` | Lumina 作为 MCP Server（`POST /mcp`，Streamable HTTP 无状态；关闭后端点、Servlet、守卫一并不装配） |
| `MCP_SERVER_ENDPOINT` | `/mcp` | MCP 端点路径；修改时 `lumina-gateway.yaml` 的路由 `lumina-agent-mcp-server-route` 与 JWT 白名单 `/mcp` 必须同步 |
| `MCP_SERVER_ALLOWED_ORIGINS` | (空) | 允许的浏览器来源（逗号分隔）；带 `Origin` 的请求必须命中，否则 403（防 DNS rebinding） |
| `MCP_SERVER_ALLOWED_HOSTS` | (空) | 允许的 `Host` 头（含端口，逗号分隔）；留空不校验，生产建议配置 |
| `NOTIFICATION_EMAIL_ENABLED` | `false` | 是否启用邮件通知渠道（EMAIL 类 webhook 的 url 为收件人邮箱） |
| `NOTIFICATION_EMAIL_HOST` / `NOTIFICATION_EMAIL_PORT` | (空) / `587` | SMTP 服务器与端口（587=STARTTLS，465=SMTPS） |
| `NOTIFICATION_EMAIL_USERNAME` / `NOTIFICATION_EMAIL_PASSWORD` | (空) | SMTP 认证凭据（用户名留空表示匿名发信） |
| `NOTIFICATION_EMAIL_FROM` | (空) | 发件人地址，为空时使用 username |
| `NOTIFICATION_EMAIL_STARTTLS` / `NOTIFICATION_EMAIL_SSL` | `true` / `false` | STARTTLS / SMTPS 开关 |
