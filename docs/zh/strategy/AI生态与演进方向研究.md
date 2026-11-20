# AI 生态观察与 Lumina 演进方向研究

> **研究日期**：2026-11-20
> **基线版本**：v3.14.0
> **方法**：五路并行研究——① `lumina-agent-core`（143 文件）设计缝隙深度分析；② 业务面（26 Controller + 前端 38 视图 + 网关/部署）产品盘点；③ dsh / OpenClaw 架构机制级拆解；④ AG-UI / MCP / A2A 协议与评测工具链技术细节；⑤ 企业 Agent 落地商业案例（2025 底–2026 数据）。代码结论附文件路径，外部结论附来源 URL，查不到的数据明确标注。
> **性质**：研究沉淀文档，非执行计划。第五、七节的所有建议**均未开工**，待逐项拍板后另立设计文档。
> **关联文档**：`docs/zh/strategy/市场定位分析.md`（2026-07-17）、`docs/zh/roadmap/技术演进路线图.md`（2026-07-23，v3.6.0 基线）

---

## 一、2026-11 行业快照

### 1.1 DeepSeek 的开源组合拳：从"开权重"到"开家底"

本轮研究期内 DeepSeek 的开源已不是"放出一个模型权重"，而是一套组合拳：

| 时间 | 开源物 | 内容 | 意义 |
|---|---|---|---|
| 2026-08-13 | **DeepSeek Harness (dsh)** | MIT，基于 Cordis 插件框架的 agent harness，"一切皆插件"（连 agent loop 本身都是插件，"无特权内核可打补丁"） | 开源重心转移到 harness 层 |
| 2026-09 底 | **昇腾训练基建** | TileLangP 等面向华为昇腾的基础设施组件、FlashMLA 注意力算子库 | "怎么在国产卡上训练"的开源 |
| 2026-10-20 | **DeepInfer** | Apache 2.0，撑起线上单集群日吞 155 万亿 token 的生产级推理框架，兼容英伟达 CUDA 13 与昇腾 CANN 9.2 双平台；同步开源 Token 编解码组件 deepseek-recipe | "怎么低成本跑大模型"送全行业 |
| 2026-10-21 | **DeepEvolve** | 自进化智能体 | RSI（递归自我改进）成为行业热词 |

配套背景：模型侧 V4.1-Flash（2026-09-09，552B MoE，Causal-Encoder-Decoder，输入激活仅 8B）把成本打到极低；融资约 1055 亿元（投后约 6155 亿），计划部署 16 万颗国产芯片。Yann LeCun 评价："不是中国追上美国，而是**开源追上闭源**"。

**对本项目的核心信号**：模型在商品化，DeepSeek 把护城河换到基建层 + harness 层。对所有做 Agent 平台的人是同一句提醒——**价值不在"能调模型"，在模型之上的那一层**。

### 1.2 GitHub 热门与产品形态收敛

- **OpenClaw**：GitHub 史上增长最快项目（约 5 个月 346K stars，超过 React 十年记录），约 320 万活跃用户。形态 = 跑在自己设备上的**常驻个人 agent**（Gateway 守护进程 + 30+ 消息通道 + 44K 技能的 ClawHub 市场）。安全问题真实存在（CVE-2026-25253，CVSS 8.8，已修复）。
- **dsh**：8 月以来的主导性爆款（插件化 agent harness，"One Kernel, Five Shapes"：web/headless/sdk/sdk-minimal/acp 五种运行形态）。
- 常青树：n8n、Ollama、Crawl4AI。趋势汇总（agents-radar 2026-11-18）：**agentic workflow 主导开源生态，local-first、MCP server、coding agent、RAG 四个方向最热**。

### 1.3 协议层定型（2026 已收敛，2027 是采用年）

| 协议 | 连接对象 | 状态（2026-11） | Java 生态支持 |
|---|---|---|---|
| **MCP** | agent ↔ 工具 | 事实标准：月 SDK 下载 9700 万、5800+ server、财富 500 强 28% 落地；规范已演进到 2026-07-28 版（OAuth 2.1、Streamable HTTP、SSE transport 废弃） | **Java SDK 已到 2.2.0**（2026-11-16）⚠️ 本项目用的 0.11.3 是 2025-08 的古董 |
| **A2A** | agent ↔ agent | Linux Foundation 托管，150+ 组织，v1.0 稳定（新增 JWS 签名 AgentCard、`tenant` 字段、`AUTH_REQUIRED` 状态、ListTasks） | **一等公民**：官方 a2a-java SDK 1.4.0.Final + Spring AI 官方集成 + AgentScope 自带 starter |
| **AG-UI** | agent ↔ 前端 | 1.0（2026-09-30），31 种事件定案，SSE 默认绑定，Google/Microsoft/Amazon/Oracle 采用 | 官方社区 Java SDK（`com.ag-ui.community`，含 Spring Boot starter，最小实现 = 1 接口 + 5 事件） |

### 1.4 商业格局：应用赚真钱、公有云平台订阅被证伪

- **应用侧真金白银**（ARR 证据）：Sierra（客服）4 亿美元 ARR；Harvey（法律）4 亿+ ARR、估值 155 亿；Decagon 1 亿；Clay（销售）1.5 亿+。Agentforce >15 亿美元、ServiceNow AI ACV >10 亿美元（套件收编型平台上量）。
- **反面教材 ①（平台订阅）**：**Coze 企业版 2026-11-30 停售**（存量最晚 2027-12-31 下线），其 19.3% 市场份额第一对应的年收入仅约 4800 万元——中国公有云 agent 平台细分全年软件收入仅约 **2.5 亿元**；同期腾讯元器等多款下线，2026 年大厂清退逾 25 款 agent 产品。
- **反面教材 ②（纯降本叙事）**：Klarna 2024 年"AI 客服替代 700 坐席"翻车，2025 年重新招人转向人机混合。**客服 Agent 必须卖"人机协同 + 解决率可量化"**。
- **市场规模对照**：IDC 中国企业级智能体市场 2025 年 212 亿 → **2026 年预计 449 亿（+110%）** → 2029 年 3320 亿（CAGR 107%）；2026-27 是活跃智能体数量增长最快两年（单年 +200%+）。**钱在私有化交付和行业方案里，不在公有云订阅里。**
- **Gartner 关键预测**：到 2027 底 >40% agentic 项目将被取消；**到 2028 年 70% 企业将放弃厂商 FDE 代建的 agent**（转向自建）——后者是"让客户自己能建、能演进"平台定位的最佳背书。
- **买家决策实证**：CSA 2026-04 调查 82% 企业存在影子 agent；Okta 买家调查第一关注数据外泄、第二过度授权。**采购五件套：SSO/SAML、AI 级审计日志、数据驻留、token 级 FinOps、评测证据**。

---

## 二、Java 在 AI 生态的真实位置

**训练/推理前沿层：没有 Java 的位置，以后也不会有**（DeepInfer 要求 Python 3.12 + CUDA 13）。不用惦记。

**企业应用层：Java 正在成为第二增长曲线**：

- Spring AI 2.x 已发布（要求 Boot 4.x，多数生产仍在 Boot 3.x——真实摩擦点）；LangChain4j 1.17.2 新增 agent orchestration 模块；Google ADK / Genkit Java / Semantic Kernel 均有一等 Java 支持；Spring 之父 Rod Johnson 亲自下场做 Embabel，主张"Java 写 agent 更干净、更可扩展、代码更少"。
- RedMonk 判断：生产运行时（并发、稳定性、可观测）领域 JVM 领先 Python 且将持续领先。
- **信创结构性优势**：毕昇 JDK（鲲鹏 ARM 深度优化，openEuler 官方项目）、麒麟/统信对 OpenJDK 支持成熟、达梦 DM8 官方 JDBC、东方通中间件本身即 Java 系——Java 应用平迁信创栈的成本显著低于其他技术栈。国资委 79 号文要求央国企 **2027 底前完成信息化系统 100% 信创替代**，这是投标门槛而非加分项。

**结论**：AI 应用价值正从"研究侧"（Python）迁移到"生产侧"（治理、事务、集成、合规），后者存量资产压在 Java 上。Python 负责 demo 惊艳，Java 负责周末不出事故。

---

## 三、Harness 十二条设计共识 vs Lumina 对照

2026 年 dsh / OpenClaw / Claude Code / OpenAI AgentKit 收敛出的设计共识，逐条对照代码（判定依据见第二节研究①②）：

| # | 行业共识 | Lumina 现状 | 判定 |
|---|---|---|---|
| 1 | Loop 可替换（dsh 的 agent loop 本身是插件，无特权内核） | `DefaultAgentExecutionEngine` 2122 行上帝类、22 个注入点，`agentType` 用字符串 `equalsIgnoreCase` 分发（L969/972/1528） | ✗ |
| 2 | **轨迹优先**：append-only 会话事件日志为唯一事实源，模型历史/审计/telemetry 全是投影，可完美重放（dsh 铁律 "Model-visible means logged"） | 有 `AgentTraceController` 但只是观测记录非事实源；上下文每回合由 `buildContextMessages` 手工重建 | ✗（最值得补） |
| 3 | 技能即包：SKILL.md + 渐进披露（目录只给 name+description，工具按需取正文） | `SkillCatalogProvider` + `util.loadSkill` 按需加载、免缓存更新即生效——**与 dsh 机制完全同构** | ✓（缺版本/签名/依赖声明/资源附件/per-agent 子集） |
| 4 | 审批门：工具调用瞬间的人工决策（dsh waterfall deny/cancel/ask；AgentKit Approval 节点） | `ToolSecurityPipeline` 四段式 + fail-closed + 只读豁免 + 会话模式，**治理强度超过 OpenClaw**（其沙箱默认关闭） | ✓（但无前端 UI、同步阻塞） |
| 5 | 可插拔沙箱（dsh sandbox 全家桶 / OpenClaw 五种后端） | 仅 Autonomy 的 GraalJS 沙箱（`allowAllAccess(false)`） | ~ |
| 6 | 策略即代码："拒绝是结构性的，而非请求模型遵守"（OpenClaw 原话） | `SessionModeInterceptor` / `ReadOnlyToolClassifier` / 工具白名单交集冻结 | ✓ |
| 7 | MCP 是工具互连标准（dsh/OpenClaw/AgentKit 全部内置 MCP） | 客户端 ✓（三传输、annotations 参与只读分级）；**SDK 0.11.3 严重过时**（SSE transport 已在 2.0 废弃）；服务端 ✗ | ✗ |
| 8 | 外部 harness 可作子代理后端（dsh SubagentProvider：spawn/fork/acp/codex/claude-code） | A2A 只能以"工具"形态进 agent（`A2aClientToolProvider`，带 SSRF 双层防护）；`MultiAgentSupervisor.SubAgentSpec` 持有 `Model/Toolkit` 具体类型，远端 agent 进不了编排 | ~ |
| 9 | 通道即插件 + 常驻控制面（OpenClaw Gateway + 30+ channel 插件 + 统一调度器） | 通知只出不进（6 个出站通道）；**无入站对话通道抽象**；触发器仅 cron | ✗ |
| 10 | 文件即上下文（AGENTS.md/MEMORY.md，个人侧共识） | DB 存储（企业侧合理，不必改） | n/a |
| 11 | 供应链审查标配（ClawHub verify 信封 / dsh 插件索引兼容检查） | `SkillSecurityScanner` 导入 fail-closed + `PromptInjectionFilter`——**超前于多数开源平台** | ✓ |
| 12 | Loop 卫生组件化（dsh guard：重复工具提醒、超时策略） | 无 | ✗ |

**结论**：治理类共识（4/6/11）Lumina 站在行业前列——这部分**不需要再加码，需要的是包装成可交付物**（见线 D）；协议类（2/7/9）与插件类（1）是结构性欠账（见线 A/C）。

---

## 四、Lumina 三个结构性断点（全部代码证据）

### 4.1 断点一：协议主权不在手里

- **事件词汇表是 AgentScope 的**：`DefaultAgentExecutionEngine.toStreamChunk(Event)`（L849）里 `type = event.getType().name()` 直接透传 SDK 枚举名；`model/StreamEventType.java` 是字符串常量类（非枚举，编译期不可穷举）。
- **五条事件通道各自为政、无统一信封**：
  1. 对话 SSE：`Flux<ServerSentEvent<StreamChunk>>`（AgentController）
  2. 异步任务进度：`Flux<Map<String,Object>>`（裸 Map）
  3. 工作流 SSE：手拼 `HashMap("event"="NODE_STARTED"...)`（WorkflowServiceImpl L207）
  4. A2A：JSON-RPC 体
  5. OpenAI 兼容：手工映射（`OpenAiCompatServiceImpl.toDeltaChunk` L211，**ACTING/RAG_SOURCES 事件被静默丢弃**）
- **好消息**：`toStreamChunk` 是 AgentScope Event 的唯一收口——在这里一次翻译、双协议下发，全部下游通道受益。这是 AG-UI 适配的天然挂载点。
- 附带发现：`ChatModelFactory.create` 是编译期 switch 硬编码（非注册表）；MCP SDK 0.11.3 → 2.x 存在 transport 断代（SSE 废弃、Streamable HTTP 成标准）。

### 4.2 断点二：最后一公里断裂（离业务价值最近的缺口）

按严重度排序（依据研究②）：

1. **Agent 分发/消费链路断裂**：唯一消费路径 = 同事登录管理台 → 详情页聊天。无公开分享对话页、无 iframe embed、无对外 API 文档页（gateway 白名单不含 /swagger-ui）。`share/index.vue` 是角色包资产分享，不是应用分发。**离业务价值差的不是引擎，是最后一公里。**
2. **工具审批无前端 UI**（v3.11 卖点级功能）：只能 API/企微回调操作；企微未配置的企业，高危工具一律超时拒绝（fail-closed）。
3. **EMAIL/Slack 通知缺失**（`NotificationChannel.java:44` 注释"未来"）：不用 IM 机器人的外企/正式流程触达不了。
4. **身份集成只到 OIDC**：无 LDAP/AD、SAML、SCIM、部门树、MFA——中大型企业采购第一轮就卡。
5. **无入站 Webhook 触发器**：触发器仅 cron，外部系统事件（审批流/表单/工单）驱动不了 agent。
6. 审计无导出/报表；Agent 本体无版本/发布/回滚（Prompt/Workflow 有）。

### 4.3 断点三：执行面技术债（不挡业务，挡演进）

**可扩展性硬指标**（"新增一种能力要动几处"——研究①实测）：

| 新增能力 | 改动面 | 评价 |
|---|---|---|
| 本地工具（`@AgentTool` 方法） | 1 处 | 优秀 |
| MCP server 接入 | 0 处（纯配置） | 优秀 |
| 生命周期 Hook | 1 处（实现接口 + Bean） | 优秀（但全仓库零生产实现，`hooks.enabled` 默认 false——超前设计未验证） |
| OpenAI 兼容 LLM provider | 0-1 处（运行期预设注册） | 良好 |
| 新协议 LLM provider | 2-3 处（switch 硬编码） | 中等 |
| 新流事件类型 | 3-4 处（词汇表主权在外部 SDK） | 差 |
| 工作流节点类型 | 4-5 处（跨两引擎：NodeExecutor + FlowableBpmnConverter 分支 + Delegate） | 差 |
| 入站消息通道（如飞书对话） | 2+ 处（**无 channel 抽象**） | 差 |
| 远端 A2A agent 配为子 agent | 3+ 处（SubAgentSpec 需重构为执行器抽象） | 中等 |

**技术债 Top（研究① 12 项中影响最大的 7 项）**：

1. **5 处影子直连 AgentScope**（`ContextSummarizerImpl` / `ReflectiveMemoryServiceImpl` / `ComplexityModelRouter` / `MemoryCompactionJob` / `LlmJudgeScorer` 直接 `new ReActAgent().call().block()`）——**绕过 ToolSecurityPipeline、熔断、Hook、spill、预算、Trace 全部引擎级治理，是治理盲区**。
2. **同步审批阻塞线程池**：`NotificationToolApprovalPort` 阻塞 `future.get(approvalTimeoutSeconds)`，而 `agentTaskExecutor`（framework/AsyncConfig）max=12——审批高峰饿死异步任务。
3. 双工作流引擎语义漂移：自研引擎（SpEL、visited-set 仅 DAG、暂停态不持久化）vs Flowable `@Primary`（JUEL、multi-instance、实例持久化）静默切换，行为差异对用户不可见。
4. 双记忆体系并存：自研 `MemoryManager`（Redis 热记忆）与 AgentScope `RedisAgentStateStore` 同时启用，职责重叠。
5. `Msg` 类型渗透最深：上下文构建、溢出压缩、续跑、Plan/MultiAgent 全以 `List<Msg>` 为通货——换 SDK 的改动面约 28 文件。
6. `toolkitCache`（按 agentId、30 分钟）无"工具集全局变更 → 全部 agent 失效"机制，与运行期可增删工具的 `EnhancedToolManager` 矛盾。
7. ThreadLocal/Reactor 边界：`BaseContext`（租户/会话）跨 `boundedElastic`/守护线程池不传播，靠巧合而非显式上下文传递。

**既有资产确认**（修正早期讨论的两处误判）：
- **A2A 服务端其实已存在**：`A2aController`（`GET /v1/a2a/agents`、`/agents/{id}/card`、`POST /agents/{id}` JSON-RPC message/send、message/stream SSE、tasks/get、tasks/cancel），`A2aServiceImpl` 已映射 Task 状态机。真实缺口是：无 `pushNotificationConfig`、无 securitySchemes/signatures、输入仅提取 text parts、artifacts 无流式 delta、与 MultiAgent 未打通。
- **PII/内容安全已有设计好的挂载点**：`AgentLifecycleHook` 接口注释明确"企业合规门（脱敏、外发审计、输入风控、完成标准校验）实现本接口"，`security/` 包有 `ContentModerationService`/`OutputGuardrail`/`PromptInjectionFilter` 骨架——距采购清单级交付（可演示、可配置、可报告）差的是产品化包装而非架构。

---

## 五、能力路线图（四条线，均未开工）

### 线 A：协议主权线（最高优先级，改一处全局受益）

**A1. 自有事件信封 + AG-UI 1.0 适配**
- core 定义 `AgentEvent`（sealed interface + record，语义对齐 AG-UI 31 种事件）；`toStreamChunk()` 成为 AgentScope Event → AgentEvent 的唯一翻译点；下游加 `AgUiEventEncoder`（AG-UI 最小合法序列仅 5 事件：RunStarted → TextMessageStart/Content/End → RunFinished）。
- 现成轮子：AG-UI 官方社区 Java SDK（`com.ag-ui.community`，WebFlux/WebMVC Spring Boot starter，零运行时依赖，`Flow.Publisher<Event>` 与现有 Reactor 流天然衔接）——前端即可接 CopilotKit 组件生态。
- 顺带修复 OpenAI 兼容端点静默丢事件问题；新增 RUN_STARTED/RUN_FINISHED、工具调用粒度结构化事件、message id/增量游标。
- 前端收益：SSE 事件协议标准化后，五条通道收敛为一条。

**A2. MCP 双向化**
- 升级 0.11.3 → 2.x：transport 断代（SSE 废弃、Streamable HTTP 成标准），`McpClientRegistry` 三种传输需调整；单独一个迁移版本做，配回归测试。
- **服务端化（Lumina-as-MCP-Server）**：用 `McpServer.sync(transportProvider)` 把四类资产暴露为 MCP tools——agent 执行、工作流触发、知识库检索（`HybridKnowledge`）、技能目录。tool annotations 直接复用 `ReadOnlyToolClassifier` 判定；鉴权走现有 sk- API Token + 网关。
- 战略意义：钉钉"悟空"、SAP MCP Gateway（已 GA）、Claude/ZCode/dsh 用户都能直接把 Lumina 当工具挂上。**不打入口之争，做入口背后的供给方。**
- 安全注意：MCP Java SDK 官方文档明示 HTTP transport 默认未认证且不校验 Origin（DNS rebinding 风险）——必须叠 Spring Security 边界，正好复用现有网关体系。

**A3. A2A 补全 + 子代理联邦**
- 按 a2a-java 1.4.0.Final 与 v1.0 规范补：`pushNotificationConfig`（复用 HMAC `WebhookDispatcher`）、AgentCard `securitySchemes`/`signatures`、File/Data parts 多模态、artifact 流式 delta。
- `AUTH_REQUIRED` 状态正好映射工具审批（审批等待 = A2A 中断态，语义天衣无缝）。
- 把 `SubAgentSpec` 从持有 `Model/Toolkit` 具体类型重构为"执行器"接口——远端 A2A agent 即可进 `MultiAgentSupervisor` 编排，多智能体从"进程内"升级为"联邦"。

### 线 B：业务闭环线（价值最直接，多数小改动大收益）

1. **审批 UI**（前端一页 + SSE/轮询，后端全套现成）；同时把同步阻塞审批改异步挂起（工具调用挂起 → 恢复），解决线程池饿死。
2. **EMAIL/Slack 通知通道**：出站抽象已就位，照 `DingTalkSender` 模式加两个 Sender。
3. **公开分享页 + iframe embed**：带 token 的公开对话页（OpenAI 兼容端点 + sk- token 体系现成）、embed 代码生成——agent 才能到达"不登录管理台的人"。
4. **入站 Webhook 触发器**：`AgentTriggerController` 加 webhook 类型 + HMAC 验签（出站 Webhook 签名代码可复用）——外部事件驱动 agent，"数字员工"场景成立的前提。
5. **通道抽象（InboundChannel SPI）**：钉钉/企微/飞书作为**对话入口**而非仅通知出口（OpenClaw channel 插件模式的 Java 版：一个接口 + 每 IM 一实现 + 统一转 `AgentService.executeStream`）。中国 92% 企业办公在三大套件里，做它们的被调用方。
6. **Agent 版本/发布/灰度**：复用 Prompt/Workflow 已有版本机制给 Agent 本体加发布/回滚。
7. 身份深化：LDAP/AD、部门树（企业组织架构映射）、审计 CSV 导出。

### 线 C：架构演进线（dsh 启发，控制节奏，不追新）

1. **Cordis-like 插件注册表**（自研几百行，不引 OSGi/PF4J）：
   - `Plugin.apply(PluginContext)` + 每个注册返回 disposer（**可逆 effect**，卸载按逆序回滚——Cordis 的灵魂）+ `inject(依赖服务, 回调)` 反应式激活 + 五模式事件总线（emit/waterfall/parallel/serial/bail，**waterfall 是审批/策略的天然形态**）+ scope 分层（`Map<ScopeKey, Layer>` 合并读，per-agent/per-tenant）。
   - 落点顺序：事件总线 → 工具注册表（顺带解决 toolkitCache 全局失效）→ agentType 分发注册表 → ChatModelFactory switch→registry。每一步消掉第三节"差"级接缝一处。社区已有 cordis4j 验证语义可移植。
2. **轨迹优先（SessionEvent 事件溯源）**：append-only 事件表（MySQL + Jackson，与 dsh JSONL 同构），铁律"模型可见即落日志"；Trace/审计/记忆/bad case 回流全部变投影。**一次解决评测、重放、合规审计四件事的地基**。不引 Axon 重框架，自建 "append + deriveMessages() 投影" 即可。
3. **收编 5 处影子直连**：全部改走引擎或抽 `InternalLlmClient`（带预算/熔断/Trace 的薄通道）。工作量小、消灭治理盲区，优先做。
4. Loop 卫生 guard 起步：重复工具调用提醒、工具超时策略（dsh guard 家族的 Java 版，可作 Hook 机制的首批生产实现——顺手把"零实现"的 Hook 缝隙激活）。
5. **明确不做**：自研 agent loop 替换 AgentScope（改动面约 28 文件 vs 收益不成比；正确姿势是立自有 `ChatMessage`/`AgentEvent` 模型把 SDK 封闭在适配器里，保留更换自由）；OSGi/PF4J 全家桶；双工作流引擎合并（Flowable 定为生产路径，自研降级 fallback 并文档化语义差异）；JVM 语言级沙箱（SecurityManager 已被 JEP 411 弃用，无主流替代，不碰）；GraphRAG / 多 agent handoff（维持既定冻结决策）。

### 线 D：治理与合规范程（把强项变成可交付物）

对照采购五件套（SSO ✓OIDC 已有 / AI 级审计日志 / 数据驻留 / token FinOps ✓已有 / 评测证据 ✓引擎已有）：

1. **审计导出 + AI 特有事件视图**：`AuditLogController` 加 CSV 导出 + 覆盖"模型路由、工具调用、审批记录、检索证据"的视图（采购方明确"只记登录事件算红旗"）。
2. **PII 脱敏产品化**：合规门挂载点已设计好（Hook 接口 + security 包骨架），补可配置规则 + 可演示报告。
3. **评测门禁化 + 数据飞轮**：评测/AB 已有，补"回归门禁"（参考 promptfoo CI 模式；Java 侧可参考 Dokimos 的 JUnit5 门禁思路）+ 轨迹级 LLM-as-judge + 生产 trace 抽样评分 → bad case 转数据集 → 离线回归 → CI 门禁的闭环（Langfuse 飞轮模式）。注意 OpenAI Evals 已于 2026-11-30 关停，勿依赖。
4. **信创交付包**：毕昇 JDK + 麒麟/统信 + 达梦 JDBC + 东方通中间件认证矩阵与适配文档；叠加备案支持材料（全国已备案 1112 款生成式 AI 服务；接已备案模型目录可大幅降低客户合规负担；内部使用通常豁免备案，对外服务需安全评估）。

---

## 六、业务融合：场景优先级（数据支撑）

按"ARR 证据强度 × Lumina 现有能力匹配度"排序：

| 优先级 | 场景 | 依据 | Lumina 组合方式 | 前置缺口 |
|---|---|---|---|---|
| 1 | **数字员工**（知识问答 + 流程执行：审批/工单/报表） | 已刚需化（IDC：2026-27 单年增速 200%+；用友 12 个 HR 智能体、金蝶 28 个数字员工已规模化） | RAG + Flowable 人工节点 + 审批管线 + 触发器——**全部现成** | 入站 Webhook（B4）、IM 入口（B5） |
| 2 | 智能客服（人机协同叙事） | 最大 ARR 场景（Sierra 4 亿美元）；Klarna 教训：必须卖"人机协同 + 解决率可量化" | 评测体系（解决率证据）+ 分享页 + EMAIL 通道 | B2/B3 |
| 3 | 金融/央国企合规风控 + 私有化知识助手 | 付费意愿强（Harvey/Norm AI 证明单价）；信创 2027 大限 + 数据不出内网是天然护城河 | 私有化部署（已超配）+ 信创包 + 审计交付物 | D1/D4 |
| 4 | Text-to-SQL 问数 | 平台标配能力（钉钉已列为服务商标准能力），不是独立产品 | 只读 SQL 工具 + 只读分级豁免（现成）+ 评测集（框架现成） | 无 |

**商业模式**（对照 2026 真实数据）：避开已被证伪的公有云平台订阅（Coze 停售、细分市场全年仅 2.5 亿 vs 私有化交付 449 亿）；采用**平台许可（私有化）+ 行业应用包 + 可选算力**。Gartner"2028 年 70% 企业放弃厂商代建"预测正是"让客户自己能建、能演进"定位的背书——**121 篇 tutorials 不只是教学资产，是这条价值主张的交付物**。

**12 个月场景趋势判断**（研究⑤）：① 数字员工已刚需化；② browser/computer use 作为无 API 老系统的集成兜底，12 个月内进采购清单（Anthropic 2026-08 已 GA；以受治理形态接入即可，等 MCP server 生态成熟直接挂）；③ A2A 跨企业交易 12-24 个月；④ 全自主通用数字员工最远（Gartner：多数场景未就绪）。

---

## 七、12 个月节奏建议（供讨论，未立项）

| 阶段 | 主题 | 内容 |
|---|---|---|
| Q1 | 协议主权 + 补最后一公里 | A1 事件信封/AG-UI；B1 审批 UI；B2 EMAIL；B3 分享页 |
| Q2 | 供给方定位 | A2 MCP 服务端化 + SDK 升级迁移；B4 入站 Webhook；B5 通道抽象 |
| Q3 | 数据飞轮 | C2 SessionEvent 轨迹；D3 评测门禁；D1 审计导出 |
| Q4 | 交付物成型 | D4 信创包；数字员工行业包 1-2 个；C1 插件注册表起步 |

**版本原则**：每个版本必须有最终用户可感知的交付物；引擎类重构（线 C）搭车进版本，不单列版本主题。

**优先做的三件小事**（无论其余怎么排）：收编 5 处影子直连（治理盲区）；审批异步化（线程池饿死）；MCP SDK 升级评估（安全债）。

---

## 八、风险与依赖

| 风险 | 影响 | 对策 |
|---|---|---|
| AgentScope Java SDK 社区活跃度（阿里系单点） | SDK 停更/破坏性变更 | 线 A1/C 的自有 `ChatMessage`/`AgentEvent` 模型隔离，把 SDK 封闭在适配器内（现状：20 文件 import，`Msg` 渗透最深） |
| Spring AI 2.x 要求 Boot 4.x | 升级窗口 | Lumina 在 Boot 3.3.5 暂不动；2027 年再评估（Spring AI 非当前依赖，仅作观察项） |
| MCP 0.11.3 → 2.x transport 断代 | 客户端注册/传输层重写 | 单独迁移版本 + 回归测试；`McpToolRegistrar` 的 ToolDefinition 抽象不受影响 |
| dsh 尚处 developer preview（官方明示破坏性变更） | 参照系漂移 | 借鉴其机制（effect/轨迹/渐进披露）而非对齐其 API |
| Coze 类市场证伪外溢 | 平台叙事受质疑 | 商业叙事锚定"私有化交付 + 客户自建"，用 IDC 449 亿与 Gartner 70% 数据对冲 |

---

## 九、关键来源

**dsh / OpenClaw**
- dsh architecture：https://github.com/deepseek-ai/deepseek-harness/blob/master/docs/architecture.md
- dsh cordis-primer：https://github.com/deepseek-ai/deepseek-harness/blob/master/docs/cordis-primer.md
- Cordis 论文（时空可组合性）：https://arxiv.org/abs/2608.25512 ｜ cordis4j：https://github.com/1na-ko/cordis4j
- OpenClaw 架构：https://docs.openclaw.ai/concepts/architecture ｜ 沙箱：https://docs.openclaw.ai/gateway/sandboxing ｜ 记忆：https://docs.openclaw.ai/concepts/memory
- CVE-2026-25253：https://nvd.nist.gov/vuln/detail/cve-2026-25253

**协议与工具链**
- AG-UI 1.0：https://copilotkit.ai/blog/ag-ui-1-0 ｜ 事件规范：https://docs.ag-ui.com/concepts/events ｜ Java SDK：https://docs.ag-ui.com/sdk/java/overview
- MCP Java SDK releases：https://github.com/modelcontextprotocol/java-sdk/releases ｜ Server 文档：https://java.sdk.modelcontextprotocol.io/latest/server/ ｜ Authorization：https://modelcontextprotocol.io/docs/2026-07-28/tutorials/security/authorization
- A2A 规范：https://a2a-protocol.org/latest/specification ｜ a2a-java：https://github.com/a2aproject/a2a-java
- Langfuse 评测飞轮：https://langfuse.com/docs/evaluation/overview ｜ promptfoo CI：https://www.promptfoo.dev/docs/integrations/ci-cd ｜ Dokimos：https://dokimos.dev ｜ evals4j：https://github.com/dvarahq/evals4j

**商业与市场**
- Gartner 70% FDE 预测（2026-09-29）：https://www.gartner.com/en/newsroom/press-releases/2026-09-29-gartner-predicts-70-percent-of-enterprises-will-abandon-agentic-ai-built-by-vendor-forward-deployed-engineering-by-2028
- Gartner 40% 项目取消/40% 应用内嵌（2025-08-26）：https://www.gartner.com/en/newsroom/press-releases/2025-08-26-gartner-predicts-40-percent-of-enterprise-apps-will-feature-task-specific-ai-agents-by-2026-up-from-less-than-5-percent-in-2025
- Coze 停售：https://m.36kr.com/p/4053357449811588 ｜ 三大套件入口之争：https://m.36kr.com/p/3968795635668611
- SAP MCP Gateway：https://www.sap.com/products/technology-platform/integration-suite/enterprise-ai-gateway.html
- CSA 影子 agent 调查：https://cloudsecurityalliance.org/press-releases/2026/04/21/ ｜ Okta 买家调查：https://www.okta.com/newsroom/articles/enterprise-buyer-survey-ai-agent-security
- 网信办备案公告（2026-09-14）：https://www.cac.gov.cn/2026-09/14/c_1791136833136332.htm ｜ 《生成式 AI 暂行办法》：https://www.cac.gov.cn/2023-07/13/c_1690898327029107.htm
- 毕昇 JDK：https://www.openeuler.org/zh/other/projects/bishengjdk
- RedMonk Java AI：https://redmonk.com/jgovernor/java-relevance-in-the-ai-era-agent-frameworks-emerge ｜ Embabel：https://medium.com/@springrod/you-can-build-better-ai-agents-in-java-than-python-868eaf008493
- Klarna 回摆：https://conversationaltechsummit.com/klarnas-ai-u-turn-80-of-customer-service-is-automated-so-why-did-humans-come-back

**DeepSeek**
- V4.1-Flash：https://www.deepseek.com/zh/news/deepseek-v4-1-flash ｜ DeepInfer 开源报道：https://caifuhao.eastmoney.com/news/20261021140503265196550 ｜ 36kr 国产 AI 基建：https://m.36kr.com/p/4055459689567879

> 注：Sierra/Decagon/Harvey/Clay 等 ARR 数字、Snyk 对 ClawHub 的审计比例等未取得原始直链的数据，引用时注明"据公开报道"；中国智能客服市场规模存在 480/320/600 亿元多口径；Text-to-SQL 无权威企业采用率数据。研究⑤已声明全部数据缺口，不做编造。
