# AI 生态观察与 Lumina 演进方向研究

> **研究日期**：2026-11-20（首版）；2026-12-18（增量——证据集中在第九节，受影响的既有结论处带"12-18 增量"标注）
> **基线版本**：v3.14.0（两次研究之间仓库无代码提交，代码结论仍成立）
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
| **MCP** | agent ↔ 工具 | 事实标准：月 SDK 下载 9700 万、5800+ server、财富 500 强 28% 落地；规范已演进到 2026-07-28 版（OAuth 2.1、Streamable HTTP、SSE transport 废弃） | **Java SDK 已到 2.2.0**（2026-11-16；12-18 增量：2.2.1，2026-12-10）⚠️ 本项目用的 0.11.3 是 2025-08 的古董 |
| **A2A** | agent ↔ agent | Linux Foundation 托管，150+ 组织，v1.0 稳定（新增 JWS 签名 AgentCard、`tenant` 字段、`AUTH_REQUIRED` 状态、ListTasks） | **一等公民**：官方 a2a-java SDK 1.4.0.Final + Spring AI 官方集成 + AgentScope 自带 starter |
| **AG-UI** | agent ↔ 前端 | 1.0（2026-09-30），31 种事件定案，SSE 默认绑定，Google/Microsoft/Amazon/Oracle 采用 | 官方社区 Java SDK（`com.ag-ui.community`，含 Spring Boot starter，最小实现 = 1 接口 + 5 事件） |

**12-18 增量（协议之上的两层开始定型）**：
- **Agent 身份与授权**：Anthropic 2026-12-08 宣布支持 WAG（Workload Authorization Grant）——基于 OAuth 的开放标准，IETF 个人草案，由 Anthropic、OpenAI、Okta、Ping Identity 等共同署名；机制是 agent 平台签发短期 JWT，换取受限 token，无需逐 agent 注册。微软 Copilot Studio 2026-12-09 跟进 MCP Apps（预览）。详见 9.2 第 1 条。
- **MCP 节奏**：现行规范 2026-07-28，下一版计划 2027-03-30；MCP Apps（首个官方扩展，让 MCP server 在对话里渲染沙箱 iframe 界面）已被 ChatGPT、Claude、VS Code、Cursor、365 Copilot 支持（均为二手来源）。
- **跨 agent 可移植性**：2026-12-07 OpenAI、微软、NVIDIA、Notion 承诺支持开放标准，使知识库、技能、指令、产物可在 agent 间迁移——点名 MCP、AGENTS.md、Agent Skills、Agent Plugins；无时间表与治理结构，Anthropic 与 Google 未参与。**Lumina 的技能系统已是 SKILL.md 同构，这等于为"把技能与知识供给给别人的 agent"修了路。**

### 1.4 商业格局：应用赚真钱、公有云平台订阅被证伪

- **应用侧真金白银**（ARR 证据）：Sierra（客服）4 亿美元 ARR；Harvey（法律）4 亿+ ARR、估值 155 亿；Decagon 1 亿；Clay（销售）1.5 亿+。Agentforce >15 亿美元、ServiceNow AI ACV >10 亿美元（套件收编型平台上量）。
- **反面教材 ①（平台订阅）**：**Coze 企业版 2026-11-30 停售**（存量最晚 2027-12-31 下线），其 19.3% 市场份额第一对应的年收入仅约 4800 万元——中国公有云 agent 平台细分全年软件收入仅约 **2.5 亿元**；同期腾讯元器等多款下线，2026 年大厂清退逾 25 款 agent 产品。
- **反面教材 ②（纯降本叙事）**：Klarna 2024 年"AI 客服替代 700 坐席"翻车，2025 年重新招人转向人机混合。**客服 Agent 必须卖"人机协同 + 解决率可量化"**。
- **市场规模对照**：IDC 中国企业级智能体市场 2025 年 212 亿 → **2026 年预计 449 亿（+110%）** → 2029 年 3320 亿（CAGR 107%）；2026-27 是活跃智能体数量增长最快两年（单年 +200%+）。**钱在私有化交付和行业方案里，不在公有云订阅里。**
- **Gartner 关键预测**：到 2027 底 >40% agentic 项目将被取消；**到 2028 年 70% 企业将放弃厂商 FDE 代建的 agent**（转向自建）——后者是"让客户自己能建、能演进"平台定位的最佳背书。
- **买家决策实证**：CSA 2026-04 调查 82% 企业存在影子 agent；Okta 买家调查第一关注数据外泄、第二过度授权。**采购五件套：SSO/SAML、AI 级审计日志、数据驻留、token 级 FinOps、评测证据**。
- **12-18 增量（搭建器退潮再添样本）**：百度文心智能体平台 2026-12-16 公告 12-31 停止运营（能力并入数字人平台"百度一镜"），今年大厂已关停整合十余款智能体产品；Flowise 于 2026-08-31 终止（据报道原因是 coding agent 兴起超过低代码可视化搭建）；OpenAI Agent Builder 自 2026-11-30 起下线。**中间层搭建器不是安全的立足点，与"私有化交付 + 客户自建"的定位方向一致。**
- **12-18 增量（支出有两个口径）**：Menlo Ventures 称企业 AI 支出年化 1768 亿美元、约为计划的 2.5 倍，原因是 agent 的多轮调用（Menlo 是 Anthropic 投资方，口径为美国企业）；Citadel 与 Ramp 的数据则是单价下降抵消了用量增长、美元支出持平。两者均为二手来源。可取的只有一条：**token 量暴涨、单价暴跌，花多少钱取决于用哪家模型——这正是"算得清账"要回答的问题。**

---

## 二、Java 在 AI 生态的真实位置

**训练/推理前沿层：没有 Java 的位置，以后也不会有**（DeepInfer 要求 Python 3.12 + CUDA 13）。不用惦记。

**企业应用层：Java 正在成为第二增长曲线**：

- Spring AI 2.x 已发布（要求 Boot 4.x，多数生产仍在 Boot 3.x——真实摩擦点）；LangChain4j 1.17.2 新增 agent orchestration 模块；Google ADK / Genkit Java / Semantic Kernel 均有一等 Java 支持；Spring 之父 Rod Johnson 亲自下场做 Embabel，主张"Java 写 agent 更干净、更可扩展、代码更少"。
- RedMonk 判断：生产运行时（并发、稳定性、可观测）领域 JVM 领先 Python 且将持续领先。
- **信创结构性优势**：毕昇 JDK（鲲鹏 ARM 深度优化，openEuler 官方项目）、麒麟/统信对 OpenJDK 支持成熟、达梦 DM8 官方 JDBC、东方通中间件本身即 Java 系——Java 应用平迁信创栈的成本显著低于其他技术栈。国资委 79 号文要求央国企 **2027 底前完成信息化系统 100% 信创替代**，这是投标门槛而非加分项。

- **12-18 增量**：Java 侧 AI 基础设施在同步加速——Spring AI 2.1.0 GA（2026-11-20：决策模型 API、工具调用人工审批、每轮工具调用上限）、MCP Java SDK 2.2.1（2026-12-10）、LangChain4j 1.25.0（2026-12-10）、AgentScope Java 2.1.0-beta2（2026-12-07：断点续跑、A2A 1.0）。断点续跑、工具审批、决策调用这些 2026 年的平台刚需，Java 生态都已有对应物。版本明细见 9.5。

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

**12-18 增量**：对照表之外出现第 13 条共识——**agent 是有独立身份的一等公民**（证据见 9.2 第 1 条）。按 11 月盘点，Lumina 对外访问凭据是用户 JWT 或 sk- API Token，未见 agent 级身份、注册表与独立凭据，判定 ✗；落点为线 D 第 5 项。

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
| 新协议 LLM provider | 1 处（实现 `ModelProvider` 并登记；v3.15.0 之前是 switch 硬编码 2-3 处） | 优秀 |
| 新流事件类型 | 3-4 处（词汇表主权在外部 SDK） | 差 |
| 工作流节点类型 | 4-5 处（跨两引擎：NodeExecutor + FlowableBpmnConverter 分支 + Delegate） | 差 |
| 入站消息通道（如飞书对话） | 2+ 处（**无 channel 抽象**） | 差 |
| 远端 A2A agent 配为子 agent | 3+ 处（SubAgentSpec 需重构为执行器抽象） | 中等 |

**技术债 Top（研究① 12 项中影响最大的 7 项）**：

1. **5 处影子直连 AgentScope**（`ContextSummarizerImpl` / `ReflectiveMemoryServiceImpl` / `ComplexityModelRouter` / `MemoryCompactionJob` / `LlmJudgeScorer` 直接 `new ReActAgent().call().block()`）——**绕过 ToolSecurityPipeline、熔断、Hook、spill、预算、Trace 全部引擎级治理，是治理盲区**。
2. **同步审批阻塞线程池**：`NotificationToolApprovalPort` 阻塞 `future.get(approvalTimeoutSeconds)`，而 `agentTaskExecutor`（framework/AsyncConfig）max=12——审批高峰饿死异步任务。
3. 双工作流引擎语义漂移：自研引擎（SpEL、visited-set 仅 DAG、暂停态不持久化）vs Flowable `@Primary`（JUEL、multi-instance、实例持久化）静默切换，行为差异对用户不可见。
4. 双记忆体系并存：自研 `MemoryManager`（Redis 热记忆）与 AgentScope `RedisAgentStateStore` 同时启用，职责重叠。
   **v3.15.0 已处理**：引擎不再接 SDK 状态存储，历史只由 `MemoryManager` 加载，`RedisAgentStateStore` 移除——
   `docs/zh/design/提示词语义与会话历史单一来源.md`。
5. `Msg` 类型渗透最深：上下文构建、溢出压缩、续跑、Plan/MultiAgent 全以 `List<Msg>` 为通货——换 SDK 的改动面约 28 文件。
6. `toolkitCache`（按 agentId、30 分钟）无"工具集全局变更 → 全部 agent 失效"机制，与运行期可增删工具的 `EnhancedToolManager` 矛盾。
   **v3.15.0 已处理**：工具表改为带来源的注册表（`ToolNamespace`），工具集变化时执行引擎清全部 Toolkit 缓存——见 C1 落地记录。
7. ThreadLocal/Reactor 边界：`BaseContext`（租户/会话）跨 `boundedElastic`/守护线程池不传播，靠巧合而非显式上下文传递。

**12-18 增量（补一条此前未入榜、重要性上升的技术债）**：

8. **长任务无断点续跑**：`AgentTaskStartupReconciler` 把死实例的孤儿 RUNNING 任务标 FAILED，重启即丢进度，只能任务级重跑；自研工作流引擎的 `WorkflowContext` 暂停态也只在内存。此前不紧迫，因为模型只能跑几分钟的任务；GPT-6.3 Astra（2026-12-11）已可在单任务上连续工作超过一天，Google Gemini agent 支持云端常驻执行——**长时任务正在成为常态，这条从"技术债"升级为"能力缺口"**（落点见线 C 第 5 项）。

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

**12-18 增量（A2 与 A3 合并为一个"依赖升级窗口"）**：AgentScope Java 2.1.0-beta2（2026-12-07）同时牵动三件事——A2A 升到协议 1.0（agent card、JSON-RPC 方法、SDK 类型都变，对端需同步升级）、直接使用 MCP SDK 类的代码需按 2.0 重编译、MCP Java SDK 已到 2.2.1（2026-12-10）。三者分开做会互相返工，建议合并成一次升级并配回归测试。**触发条件**：AgentScope 2.1 转稳定版，或 A2A/MCP 对接出现实际兼容问题；beta 期间只做评估 spike，不进主线。

### 线 B：业务闭环线（价值最直接，多数小改动大收益）

1. **审批 UI**（前端一页 + SSE/轮询，后端全套现成）；同时把同步阻塞审批改异步挂起（工具调用挂起 → 恢复），解决线程池饿死。
2. **EMAIL/Slack 通知通道**：出站抽象已就位，照 `DingTalkSender` 模式加两个 Sender。
3. **公开分享页 + iframe embed**：带 token 的公开对话页（OpenAI 兼容端点 + sk- token 体系现成）、embed 代码生成——agent 才能到达"不登录管理台的人"。
4. **入站 Webhook 触发器**：`AgentTriggerController` 加 webhook 类型 + HMAC 验签（出站 Webhook 签名代码可复用）——外部事件驱动 agent，"数字员工"场景成立的前提。
5. **通道抽象（InboundChannel SPI）**：钉钉/企微/飞书作为**对话入口**而非仅通知出口（OpenClaw channel 插件模式的 Java 版：一个接口 + 每 IM 一实现 + 统一转 `AgentService.executeStream`）。中国 92% 企业办公在三大套件里，做它们的被调用方。
6. **Agent 版本/发布/灰度**：复用 Prompt/Workflow 已有版本机制给 Agent 本体加发布/回滚。
7. 身份深化：LDAP/AD、部门树（企业组织架构映射）、审计 CSV 导出。

**12-18 增量（B3、B5 优先级上调）**：国内三强争的是"企业上下文控制权"，入口都在办公套件手里（阿里千问办公提出"竞品也是我的入口"，2026-12-14 上线生态开放平台 `open.qwenwork.cn`）；同时 2026-12-07 的可移植标准承诺覆盖了 Agent Skills。对 Lumina 的含义是两面的：技能与知识要供给出去，走标准即可；用户触达却只能靠 B3（分享页/embed）与 B5（IM 通道）这两条自己修的路。

### 线 C：架构演进线（dsh 启发，控制节奏，不追新）

1. **Cordis-like 插件注册表**（自研几百行，不引 OSGi/PF4J）：
   - `Plugin.apply(PluginContext)` + 每个注册返回 disposer（**可逆 effect**，卸载按逆序回滚——Cordis 的灵魂）+ `inject(依赖服务, 回调)` 反应式激活 + 五模式事件总线（emit/waterfall/parallel/serial/bail，**waterfall 是审批/策略的天然形态**）+ scope 分层（`Map<ScopeKey, Layer>` 合并读，per-agent/per-tenant）。
   - 落点顺序：事件总线 → 工具注册表（顺带解决 toolkitCache 全局失效）→ agentType 分发注册表 → ChatModelFactory switch→registry。每一步消掉第三节"差"级接缝一处。社区已有 cordis4j 验证语义可移植。
   - **v3.15.0 起步已落地（Q4）**：内核（可逆 effect / `inject` 反应式激活 / 带来源的命名空间 / 五模式事件总线）+ 四个落点全部接上；**分层作用域未落地**（没有真实消费者，等第一个"同一扩展点在不同租户下换实现"的需求）。设计与边界见 `docs/zh/design/C1-插件注册表起步设计方案.md`。
2. **轨迹优先（SessionEvent 事件溯源）**：append-only 事件表（MySQL + Jackson，与 dsh JSONL 同构），铁律"模型可见即落日志"；Trace/审计/记忆/bad case 回流全部变投影。**一次解决评测、重放、合规审计四件事的地基**。不引 Axon 重框架，自建 "append + deriveMessages() 投影" 即可。
3. **收编 5 处影子直连**：全部改走引擎或抽 `InternalLlmClient`（带预算/熔断/Trace 的薄通道）。工作量小、消灭治理盲区，优先做。
   - 12-18 增量：接口形状对齐 Spring AI 2.1（2026-11-20 GA）的决策模型 API——类型化的 yes/no、choice、score 三类调用。路由器、摘要、反思记忆、记忆整理、LLM 评委五处本质都是决策调用，按这个形状收编，将来换实现或对齐生态都不必重写。
4. Loop 卫生 guard 起步：重复工具调用提醒、工具超时策略（dsh guard 家族的 Java 版，可作 Hook 机制的首批生产实现——顺手把"零实现"的 Hook 缝隙激活）。
5. **长时任务与断点续跑**（12-18 增量新增）：对应第 4.3 节第 8 条——任务重启后从最近检查点续跑，而不是任务级重跑。**优先借上游而非自研**：AgentScope Java 2.1.0-beta2 已提供 DurableRuntime（保存会话状态、模型回复与工具结果，另一实例可从最近检查点续跑同一轮次，客户端从已提交的事件游标重连）；Spring AI Alibaba 2.1 也提到"approval and checkpoint resume"。它仍是 beta，先做评估 spike；若采用，检查点事件流可直接作为 C2（SessionEvent 轨迹）的落地载体，两项合并设计。同版本的 Super Agent 模式（Router 把任务委派给各自拥有线程、工具、权限的 Worker，后台任务完成后唤醒空闲 Router）可对照 `MultiAgentSupervisor` 现状，评估是否替换。
6. **明确不做**：自研 agent loop 替换 AgentScope（改动面约 28 文件 vs 收益不成比；正确姿势是立自有 `ChatMessage`/`AgentEvent` 模型把 SDK 封闭在适配器里，保留更换自由）；OSGi/PF4J 全家桶；双工作流引擎合并（Flowable 定为生产路径，自研降级 fallback 并文档化语义差异）；JVM 语言级沙箱（SecurityManager 已被 JEP 411 弃用，无主流替代，不碰）；GraphRAG / 多 agent handoff（维持既定冻结决策）。

### 线 D：治理与合规范程（把强项变成可交付物）

对照采购五件套（SSO ✓OIDC 已有 / AI 级审计日志 / 数据驻留 / token FinOps ✓已有 / 评测证据 ✓引擎已有）：

1. **审计导出 + AI 特有事件视图**：`AuditLogController` 加 CSV 导出 + 覆盖"模型路由、工具调用、审批记录、检索证据"的视图（采购方明确"只记登录事件算红旗"）。
2. **PII 脱敏产品化**：合规门挂载点已设计好（Hook 接口 + security 包骨架），补可配置规则 + 可演示报告。
3. **评测门禁化 + 数据飞轮**：评测/AB 已有，补"回归门禁"（参考 promptfoo CI 模式；Java 侧可参考 Dokimos 的 JUnit5 门禁思路）+ 轨迹级 LLM-as-judge + 生产 trace 抽样评分 → bad case 转数据集 → 离线回归 → CI 门禁的闭环（Langfuse 飞轮模式）。注意 OpenAI Evals 已于 2026-11-30 关停，勿依赖。
4. **信创交付包**：毕昇 JDK + 麒麟/统信 + 达梦 JDBC + 东方通中间件认证矩阵与适配文档；叠加备案支持材料（全国已备案 1112 款生成式 AI 服务；接已备案模型目录可大幅降低客户合规负担；内部使用通常豁免备案，对外服务需安全评估）。
5. **Agent 身份与注册表**（12-18 增量新增，建议作为线 D 的首要增量）：把 agent 当作有负责人、有权限范围、有生命周期的"数字员工"来管理，而不是借用某个用户的身份或一个长期 sk- token。依据：Gartner 2027 十大趋势把"AI agent identity"列为其中之一（预测 2028 年 25% 的企业入侵事件可追溯到 agent 滥用）；2026-12-08 至 12-10 三天内 Anthropic（WAG）、Google（minis 团队版）、微软（Copilot Studio Agent Accounts，Frontier 预览）各自落地；国内字节"AI同事"自称"国内首个有独立身份和权限的团队智能体"，阿里千问办公 2.0 的数字员工"纳入人事与 IT 双轨管理"。**Lumina 的底座是现成的**：五表 RBAC、租户隔离、API Token、@Audit——要做的是在之上补 agent 注册表（负责人、用途、权限范围、生命周期状态）、按 agent 归因的审计、短期且可撤销的凭据，以及 WAG 形状的对外授权（标准仍在草案期，只跟随不绑定）。
6. **输出侧策略效果**（12-18 增量新增）：AWS AgentCore Policy 2026-12-15 在 permit/forbid 之外新增四种效果——`redactInput`、`redactOutput`、`suppressOutput`（扣留完整响应待检查）、`interruptOutput`（中断进行中的输出流），策略可用自然语言书写并编译为确定性检查。对照 Lumina：`onPreToolUse` 目前只支持 DENY，`onPostToolUse` 仅观测，`OutputGuardrail` 还是骨架——把这条管线的动作词汇扩到"脱敏、扣留、中断"，可与 D2（PII 脱敏产品化）合并设计。
7. **成本归因细化到 span 级**（12-18 增量新增）：AWS AgentCore Observability（预览）按 session、trace、span 给出估算成本，并按模型推理、计算、内存、网关、工具拆分。Lumina 已有 token 级预算与计价，下一步是同一口径的归因（每个 agent、每次会话、每个工具与子 agent 各花了多少）。依据是 OpenRouter 的数据：agent 已占近 80% 的 token，agent 单次请求 token 是人类的 24 倍。

**12-18 增量新增检查项**：记忆读取是否按用户权限过滤。微软在 Agent Accounts 预览中自己标注了共享记忆风险——共享给 agent 的文件与聊天内容可能出现在无权限用户的回复里，且预览期无法关闭。Lumina 的长期记忆与反思记忆在多用户、多会话场景下是否有同类越权面，需要专项核对（本轮未查代码）。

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

**12-18 增量（国内格局与政策）**：
- **三强数据**：千问办公月活 4670.9 万（多端口径，QuestMobile），企业标准版 198 元/席位/月；豆包工作日活 1200 万（上线 4 个月，2026-12-16 火山引擎 FORCE 大会），与飞书企业客户 ARR 合计超 65 亿元；腾讯 WorkBuddy 日活超 1000 万、日均 token 超 100 万亿、ARR 超 5 亿美元，企业版覆盖中国 500 强的 50%。三家 2027 上半年广告预算合计超 10 亿元。阿里 2026-12-09 成立企业 AI 事业部（千问办公、钉钉、Qoder、瓴羊并入同一汇报线），字节 2026-12-08 做五年来最大组织调整。
- **百度转向**：2026-12-10 发布"企业智能体落地五级能力模型"（L1 个人辅助到 L5 持续进化），文心智能体平台 12-31 停服，重心转向云底座、驻场交付与央国企项目。
- **行业现实**：IDC 口径超 60% 中国企业仍在评估试点，仅 18% 把智能体纳入核心业务；腾讯侧引述"80% 员工认为 AI 提升个人效率，仅 6% 组织获得显著回报"。
- **收费**：席位制被普遍视为过渡形态（agent 承接的工作越多，员工席位可能越少），方向是按结果付费。
- **政策**：中央经济工作会议提出"建立完善人工智能治理和风险防范处置体系"，AI 就业影响首次单列进就业政策部署；九部门印发"人工智能+城市治理"行动。
- **对本项目的含义**：三家的短板都在"深入核心系统"这一段——腾讯路径偏"轻"，深入 ERP、财务等核心系统集成能力较弱；阿里越深入核心定制交付成本越重；字节在传统行业与政企覆盖有限；百度则明确避开 IM 入口之争。**私有化、带人工审批工作流、能接存量系统的交付底座仍有空位**；但 2027 年央国企采购大概率会要求 agent 有身份、有审计（见线 D 第 5 项）。
- **computer use 提前兑现**：上面第②条判断（12 个月内进采购清单）正在提前发生——GPT-6.3 Astra、DeepSeek-V4.1-Flash-1214（桌面测试 24 项过 20 项）、dsh 0.3.0、微软 Copilot harness（预览）在同一个月出货，且全部带强约束（微软版仅公网 HTTPS、不能登录、截图留存 28 天；Apple 在 macOS 27.3 beta 为第三方 agent 拆分设备控制权限）。"以受治理形态接入"的判断不变。

---

## 七、12 个月节奏建议（供讨论，未立项）

| 阶段 | 主题 | 内容 |
|---|---|---|
| Q1 | 协议主权 + 补最后一公里 | A1 事件信封/AG-UI；B1 审批 UI；B2 EMAIL；B3 分享页；D5 agent 身份与注册表（12-18 增量） |
| Q2 | 供给方定位 | A2 MCP 服务端化 + 依赖升级窗口（AgentScope 2.1 / MCP SDK 2.x / A2A 1.0，视 beta 转稳定情况）；B4 入站 Webhook（B5 按 2026-12-22 决定移出 Q2、放到最后） |
| Q3 | 数据飞轮 | C2 SessionEvent 轨迹 + C5 断点续跑（合并设计，12-18 增量）；D3 评测门禁；D1 审计导出；D6 输出侧策略效果（12-18 增量） |
| Q4 | 交付物成型 | D4 信创包；数字员工行业包 1-2 个；C1 插件注册表起步；D7 span 级成本归因（12-18 增量） |
| 最后（待 IM 凭据） | B5 收尾 | 入站通道（钉钉 / 企微 / 飞书）真机联调与后续增强（卡片审批 / 被动应答 / 媒体消息 / sessionWebhook 过期判断）——代码与模拟回调验证已落地（v3.15.0），按 2026-12-22 决定移出 Q2、排到最后 |

**Q1 落地记录（v3.15.0，2026-12-21）**：A1（`AgentEvent` 信封 + `AgUiEventEncoder` + `POST /api/v1/agents/{id}/agui/run` + OpenAI 兼容修复）、
B1 残余（审批等待/工具执行移入虚拟线程调度器）、B2（EMAIL/Slack 通道）、B3（`lumina_agent_share` V63 + 公开页 `/share/{token}` /
嵌入页 `/embed/{token}` + 匿名限频 + 强制 PLAN）、D5（`lumina_agent` 身份/生命周期 V64 + `lumina_agent_credential` 短期可撤销凭据 +
`agent_id` 审计归因 + WAG 形状说明）均已完成并验收。设计文档：`docs/zh/design/A1-事件信封与AG-UI适配设计方案.md`、
`docs/zh/design/B3-公开分享与嵌入设计方案.md`、`docs/zh/design/D5-Agent身份与注册表设计方案.md`；变更明细见 `CHANGELOG.md`。

**Q2 落地记录（v3.15.0，2026-12-22；B5 已移出 Q2、放到最后，见下）**：A2 已完成——Lumina 作为 MCP Server（`POST /mcp`，Streamable HTTP 无状态，
6 个工具：Agent 执行 / 工作流触发 / 知识库检索 / 技能目录 + 两个发现类只读工具；守卫 + 响应护栏；网关与单体放行；真实进程 47 项冒烟通过，
含 Lumina 客户端 ↔ Lumina 服务端自环互通）。落地时先堵住两个前置问题：**API Token 的 scope 不能超过属主权限**（此前任何能建 Token 的
用户都能给自己签任意 scope，MCP 把更多权限带到 sk- 面后会放大）、**MCP SDK 对齐到 0.17.0**（0.11.x 与 AgentScope 2.0.0 在
json-schema-validator 上主版本冲突，服务端路径无法启动；这次对齐是修正现状类路径的不一致，不是下文的依赖升级窗口）。
第五节 A2 里"升级 0.11.3 → 2.x"与"叠 Spring Security 边界"两条据此修正：边界由端点守卫（Servlet Filter）承担，复用网关信任与身份链路，
无需引入 Spring Security；SDK 2.x 仍按依赖升级窗口的触发条件另行评估。设计文档：`docs/zh/design/A2-MCP服务端化设计方案.md`。
B4 已完成——入站 Webhook 触发器：触发器增加 `WEBHOOK` 类型（V65，存量全部按 CRON 处理），外部系统签名回调
`POST /api/v1/public/webhooks/triggers/{token}` 即提交一次 Agent 任务（HMAC-SHA256 over `timestamp.nonce.报文原始字节` + 5 分钟时间窗 +
nonce 防重放 + 每触发器每 IP 限频 + 请求体上限）；拒绝返回真实 HTTP 状态码（外部系统按状态码决定重试）；密钥只存密文、明文只返回一次、
密钥与地址均可轮换；真实进程 74 项冒烟通过（界面给出的签名示例原样执行、真实模型完成任务）。第五节 B4 里"通用 Webhook 接入"的
平台专有回调（钉钉 / 企微 / 飞书的加密回调与 URL 验证）不在这里做特判，归入 B5 通道 SPI。设计文档：`docs/zh/design/B4-入站Webhook触发器设计方案.md`。

**Q2 加固（收尾后两件优先小事）**：5 处影子直连清零——上下文摘要 / 反思记忆 / 复杂度路由 / 记忆整理 / LLM 评分统一走
`InternalLlmClient`（与引擎共用的熔断器、预算检查、`INTERNAL_LLM` Trace 与 token 指标）；记忆权限越权面核对结论为无跨用户 /
跨租户读取面（记忆按 `(user_id, agent_id)` 归属、读写两侧租户插件强制、匿名入口不注入不提取），并修复反思记忆异步线程丢租户
（记忆 `tenant_id` 恒写 0）与记忆整理处理匿名会话（重复 LLM 调用 + 孤儿记忆）两处；顺带修复 Trace 落库租户归属（异步线程读
`BaseContext` 恒为 0）。设计文档：`docs/zh/design/Q2-内部LLM收编与记忆权限核对设计方案.md`。
**依赖升级窗口未触发、按条件待命**：截至 2026-12-22 AgentScope Java 2.1.0-beta2（12-07）仍是 beta，MCP Java SDK 已到 2.2.1（12-10）；按触发条件（AgentScope 2.1 转稳定版，或 A2A/MCP 对接出现实际兼容问题）再合并做一次升级并配回归测试，beta 期间只做评估 spike、不进主线（A2 落地时对齐的 MCP SDK 0.17.0 是修正与 AgentScope 2.0.0 的类路径冲突，不属于这个窗口）。

**B5 入站通道（已实现；按 2026-12-22 决定移出 Q2、放到最后——真机联调待真实 IM 凭据）**：入站通道（钉钉 / 企业微信 / 飞书作为对话入口）：`InboundChannel` SPI（一个接口 + 每平台一实现 + 统一转
`AgentService.executeAgentStream`），三个适配器按各平台官方回调协议验签解密（钉钉 HMAC 签名 + sessionWebhook 回复；企微
`msg_signature` + AES-256-CBC + receiveid 校验 + `message/send`；飞书事件 v2 + `encrypt` 解密 + `X-Lark-Signature` + 回复卡片），
凭据只存密文、任何接口不回显（V67 三张表：通道 / 身份绑定 / 会话映射 + `agent:channel` 权限种子）。身份模型：默认匿名（可配置放开，
强制 PLAN 只读），一次性绑定码把 IM 账号绑到 Lumina 账号后以本人身份执行（权限、会话属主、审计归到人）；回调线程只去重入队并立即应答，
处理在独立线程池（同发送者串行），每条消息写 `inbound_channel / EXECUTE / requestMethod=IM` 审计。真实进程 155 项冒烟通过
（三平台模拟回调 + 真实模型执行，绑定 / 解绑 / 限频 / 轮换 / 停用全链路）。**真机联调**需要真实企业应用 / 机器人凭据（待提供后按
设计文档第 3 节逐平台核对回调地址、URL 验证、群聊 @ 行为与回复格式）；v1 只走主动回复，卡片式交互、媒体消息、钉钉
`sessionWebhook` 本地过期判断列为后续。设计文档：`docs/zh/design/B5-入站通道设计方案.md`。

**Q3 落地记录（v3.15.0，2026-12-23；D1、C2、C5、D6、D3 全部完成）**：D1 已完成——审计导出 CSV（流式写出、UTF-8 BOM、
公式注入中和、行数上限、导出权限 `system:audit:export` 单独授予、导出本身是一条审计）+ AI 事件视图（审计与工具用量带 Trace / 会话；
补上模型路由、检索证据、审批发起 / 超时等运行时审计；审批台账 `lumina_tool_approval`）；收尾中修掉跨域读不到下载响应头、下载接口的
错误体被当文件、全站文字链按钮是实心块三处；真实进程冒烟 147 项通过，浏览器目检亮 / 暗。C2 已完成——会话事件日志：模型实际收到的
消息、每次模型 / 工具调用的意图与结果按发生顺序落盘（append-only；写前日志：工具执行前意图必须先落盘，日志写不进去工具不执行，
只读工具豁免），可还原"模型看到了什么、哪些工具调用结果未知"；查询接口 + 推理链详情页的事件轨迹面板。**真实进程抓到两处只有
真实模型 + 真实工具循环才看得出来的全站问题**：开了动态模型路由时内部 LLM（复杂度判定）被当成主 Agent，真正的 Agent 整段漏记；
无会话的执行共用 Agent 名下的一份 Agent 状态（跨用户、跨租户读到同一份历史）。另修未知路径回 500。冒烟 177 项通过（八轮打磨），
后端全量 2052 项 / 前端 403 项。**当时只记录、v3.15.0 已修复的既有问题**：Agent 的 `promptTemplate` 同时当系统提示（`{task}` 不填充）与用户消息；
会话历史被加载两遍（SDK 持久化的 Agent 状态 + 引擎加载的历史）。修复：模板只走系统提示、历史只由引擎加载、在途的当前用户消息去重、
冷启排序按 `message_id` 定序——设计与验收见 `docs/zh/design/提示词语义与会话历史单一来源.md`。C5 已完成——断点续跑：
被中断的异步任务（进程被杀 / 失败 / 取消）可以从事件日志还原的模型可见上下文继续，在同一个 Turn 下开新的 Run（`kind=RESUME`、
首事件 `RUN_RESUMED`）；**结果未知的工具调用默认不重放**（续跑守卫在写前日志之前拦下、不执行、不发起审批，模型收到"结果未知"的拒绝
结果并被告知需要用户显式授权；可证明只读的工具照常执行），显式授权（`allowRetryUnknown`）后才重试；预检接口 + 任务页「续跑」对话框
（预检结论、结果未知的调用清单与授权复选框、只差结算时直接结算、嵌入中断前的事件轨迹）；权限 `agent:task-resume`（V70 / V71）。
**真实进程两阶段冒烟 65 项通过**（提交任务停在审批等待 → 杀进程 → 重启 → 预检 → 不授权续跑（守卫拦下同一次调用）→ 授权续跑
（重新发起审批并获批后执行）），浏览器目检亮 / 暗。**上游 DurableRuntime 评估**（路线图：优先借上游）：`agentscope-durable`（2.1+）已有
事件日志 + 检查点、MySQL / Redis 等存储、租约 + fenced 认领的自动恢复与默认 NEVER 的重放策略，语义与本设计一致；现在不直接依赖
（我们在 2.0.0、2.1 仍是 beta，且它要配套自己的 Runtime 与表结构），术语与语义对齐、实现自持，升级窗口触发时再评估迁移。**已知边界**：
Trace 行在执行结束时才落库，进行中 / 中途死亡的执行在推理链页不可达（事件轨迹的界面入口在任务页的续跑对话框）——**Q4 第一项已补齐，见下**。
D6 已完成——输出侧策略
效果（对标 AWS AgentCore Policy 的四种新效果）：`redactInput`（输入脱敏，模型看到的与落库的都是脱敏文本）、`redactOutput`、`suppressOutput`
（扣留整段回复待人工复核：占位文本 + 复核单号，台账 `lumina_policy_withheld`，通过后属主可取回原文）、`interruptOutput`（命中处中断输出）；
规则模型（关键字 / 正则 / 内置 PII 实体，落库前校验）+ 纯函数求值（扣留 > 中断 > 脱敏）+ **流式回扣缓冲**（命中片段在完整看到之前不会先流出去，
思考增量与正文走同一套规则）+ **自然语言编译**（内部 LLM 通道把一句话策略编译成确定性规则草稿，逐条校验后确认保存）；接口 `/api/v1/policy`
（查看 `system:policy`、管理 `system:policy:manage`、复核 `system:policy:review`，V72）、运行时审计 `policy / APPLY`（只记规则与命中次数）；
前端「系统管理 → 策略护栏」页（规则管理、自然语言编译、扣留复核）。**真实进程冒烟 57 项通过**（真实模型：输入 / 输出脱敏、中断、扣留与复核、
流式不泄漏、自然语言编译、审计不含原文），浏览器目检亮 / 暗。设计文档：`docs/zh/design/D6-输出侧策略效果设计方案.md`。
D3 已完成——评测门禁 + 轨迹抽样评分：门禁规则（数据集 + 被测 Agent + 打分方式 / 分数线 + 最低通过率 + 可选基线 run + 允许的回归
用例数，V73 `lumina_eval_gate`）+ 检查（同步跑一次评测，纯函数判定 PASS / FAIL 与逐条原因，结论落库 `lumina_eval_gate_verdict`）
+ **CI 入口**（`POST /gates/{id}/check?source=CI` 与 `scripts/eval/eval_gate.sh`，退出码 0 / 1 / 2）+ **轨迹抽样评分**
（`lumina_eval_trace_score`，`InternalLlmClient` 评审 1-5 分归一化成 0..1，同一条轨迹只评一次，跳过内部 LLM 调用）+
**bad case 转数据集**（追加用例到 `cases_yaml`，重复转换 409）；权限沿用 `evaluation:list / create / delete / run`，V73 只新增
菜单可见性权限 `evaluation:gate`；前端「Agent 评估 → 评测门禁」页（门禁列表 / 检查结果 / 历史结论 / 新建表单 / 轨迹评分 /
转数据集对话框）。**顺带修复的既有评测缺陷**：回归阈值 `0.0005` → `0.05`、批量回归按新建 run 与显式 / 数据集基线比对
（不再按时间猜最新）、失败 run 报告空安全、**评测执行配置改走 `AgentService.buildExecutionConfig`**（此前评测跑的是 classpath
默认提示词，不是被测 Agent 的生效 Prompt / 工具——真实进程冒烟抓到）。**真实进程冒烟 88 项通过**（真实模型：CRUD 与校验、
PASS / FAIL / 回归对比、CI 脚本退出码、轨迹评审与去重、转数据集与冲突），浏览器目检亮 / 暗。设计文档：
`docs/zh/design/D3-评测门禁设计方案.md`。
Q3 设计文档：`docs/zh/design/D1-审计导出与AI事件视图设计方案.md`、`docs/zh/design/C2-C5-会话事件轨迹与断点续跑设计方案.md`、
`docs/zh/design/D6-输出侧策略效果设计方案.md`、`docs/zh/design/D3-评测门禁设计方案.md`；变更明细见 `CHANGELOG.md`。

**Q4 落地记录（v3.15.0，2026-12-24；进行中）**：推理链执行中可见与中断闭合已完成——补掉 Q3 的已知边界：Trace 行开始执行即落库
（状态 RUNNING，带执行实例标识，V74），按步骤刷新进度，收尾必有终态（流被取消 / 连接断开 → `INTERRUPTED`，结果未知）；
进程死亡的 RUNNING 行由对账按实例心跳改成 `INTERRUPTED`（与异步任务同一套对账）。推理链页：执行中每 3 秒刷新（含事件轨迹面板）、
已中断讲清"结果未知"并给出续跑入口；查看执行中的 Trace 时，事件轨迹里"写了意图还没有结果"的调用按"正在执行"展示而不是"结果未知"
（续跑仍按中断处理）。**真实进程两阶段冒烟 53 项通过**（审批等待中的执行可查 → 审批后收尾；流式客户端中途断开 → 已中断；
杀进程 → 重启 → 心跳过期后对账），浏览器目检亮 / 暗。设计文档：`docs/zh/design/推理链执行中可见与中断闭合.md`。
C1 插件注册表起步已完成——内核（`io.lumina.agent.plugin`：`Plugin.apply(PluginContext)`，每次登记都是可逆 effect、卸载逆序撤销；
`inject` 反应式激活；带来源的命名空间；五模式事件总线，语义对齐 Cordis）落到四个扩展点上：模型工厂的 switch 换成
`ModelProvider` 注册表（别名共用同一提供者，预设由内置插件登记）；工具表换成 `ToolNamespace`，**工具集变化时清全部 Toolkit
缓存**（补掉技术债第 6 条）；Agent 类型同步 / 流式两条路径共用一张分发注册表——**顺带修掉一个静默分叉：MultiAgent 类型
此前从流式入口进来按 ReAct 执行、专家配置被忽略**；`GET /api/v1/agents/extensions` 查看插件与每个扩展点的登记与来源。
**真实进程冒烟 48 项通过**（真实模型：ReAct / PlanAndExecute / MultiAgent 流式 / 未登记类型走默认 / 不支持的模型类型报出
注册表清单）。落地中修掉三处只有测试与真实进程才看得出的问题（空回复在流式路径被静默吞掉、别名各登记一次、注入回调里
登记的条目来源记错）。设计文档：`docs/zh/design/C1-插件注册表起步设计方案.md`。
D7 span 级成本归因已完成——成本落成一本账（V75 `lumina_cost_span`：一次模型调用 / 工具调用一行，写入时按当时的价格计价并留下
单价快照），与推理链步骤同源同链（不另起采集点）；汇总、趋势、归因、预算、推理链详情都读它。此前成本从未落库——只有"已完成的
异步任务"在查询时现算，会话里的执行、内部 LLM 调用、子 Agent 的模型调用都没进过成本与预算，多轮执行只算最后一次模型调用。
步骤上带归因（谁发起的、用的哪个模型、缓存命中），按 Agent / 会话 / 子 Agent / 模型 / 工具 / 执行者类型归因；
`lumina_model_pricing` 加缓存价。**真实进程冒烟 152 项通过**（真实模型：ReAct 工具循环、PlanAndExecute 同步 + 流式、MultiAgent
流式、定价链 兜底价 → 按模型定价、每一行费用 = 单价快照 × 用量、汇总 / 趋势 / 归因 / 预算与 SQL 一致），浏览器目检亮 / 暗。
落地中修掉的问题：流式路径上编排类类型的模型调用一条都记不到（同步桥）、主 Agent 认定依赖事件日志、升级后首次启动新建的租户表
不带租户条件、执行结果上的用量只有最后一次调用、集成测试一直跑在"没有租户 SQL 过滤"的状态下、账本重复写入、
技术债 A21（计价硬编码 default）。设计文档：`docs/zh/design/D7-span级成本归因设计方案.md`。
D4 信创交付包（可做的一半）已完成——认证矩阵要在真实环境里逐格验证，本次做的是另一半：对代码库的**完整兼容性排查**
（数据库 / 中间件 / JDK 与本地库 / 前端 / 部署脚本与镜像）、改造清单与工作量、进真实环境后的验证步骤与认证矩阵模板。
结论：JDK / 操作系统层面预期平迁（龙芯因编排脚本引擎依赖的 GraalJS / Truffle 无端口是阻断项）；默认不需要东方通 / 宝兰德
（可执行 jar + 内嵌 Tomcat）；**数据库是主要工作量**——75 个迁移脚本全是 MySQL 方言，运行时 SQL 另有 `.last("LIMIT")` 26 处、
`DELETE … LIMIT` 4 处；**达梦没有 Flowable 的官方支持，选型前先定工作流表的归属**。不依赖真实环境就能确定安全的代码侧修正已落地：
事件流响应自动带 `X-Accel-Buffering: no`（此前只有 OpenAI 兼容入口写了，其余流式接口经反向代理会被缓冲）、纯 HTTP 内网下
"复制"按钮的兜底（8 处此前全部失效）、前端子路径部署与老内核构建目标可配、启动脚本不依赖 `jps`。以上都是静态排查与本机验证的
结论，**没有在信创环境里实测**。排查明细见 `docs/zh/deployment/信创环境适配指南.md`。
行业包样例 ×2 已完成（随机抽取的两个行业：政务服务「政务小助」办事指南问答、银行「信贷预审助手」对公信贷资料预审）——
一个行业包 = 若干"数字员工"，每个带职责（系统提示，名称 = Agent 类型）、权限（工具白名单 + 身份权限范围）、技能、评测集与
发布门禁、预算规则，一条命令安装 / 卸载（`scripts/packs/pack.sh`）；包里的机构、城市、清单与口径全部是虚构样例数据。
落地前先补上"一个工具都不用"的表达：空白名单在引擎里的含义是全部工具，只做问答的数字员工此前没法声明"不要工具"——白名单
写 `none` 即不注册任何工具（引擎 / 权限范围收窄 / 编辑表单三处）。**真实进程验证**：两个包安装 → 评测门禁（真实模型，两轮各
5/5 通过）→ 在线执行（政务小助零工具、信贷助手走计算工具）→ 卸载后重装；浏览器亮 / 暗目检编辑表单并真实保存。落地中修掉的真实
缺陷：权限范围对"没配工具白名单"的 Agent 完全不生效、白名单与权限范围没有交集时反而放大成全部工具；删除 Prompt 后无法再建
同名 Prompt（唯一键不看逻辑删除）；Agent 编辑页不回显已保存的工具与模型配置、保存会把模型换成表单默认值并清空 Key；
评测门禁的失败原因在取整后自相矛盾（"67% 低于 67%"）。说明见 `docs/zh/guides/行业包与数字员工样例.md`。

**版本原则**：每个版本必须有最终用户可感知的交付物；引擎类重构（线 C）搭车进版本，不单列版本主题。

**优先做的四件小事**（无论其余怎么排）：收编 5 处影子直连（治理盲区）；审批异步化（线程池饿死）；MCP SDK 升级评估（安全债）；记忆权限越权面核对（12-18 增量，微软共享记忆风险的同类问题）。
> 2026-12-22 四件全部落地：审批异步化见 Q1 B1 残余（虚拟线程调度器）；MCP SDK 对齐 0.17.0、2.x 随依赖升级窗口评估；收编 5 处影子直连（统一走 `InternalLlmClient` 薄通道：预算 / 熔断 / Trace / token 计量）与记忆权限核对（结论无跨用户 / 跨租户读取面；核对中修了反思记忆异步线程丢租户、记忆整理处理匿名会话两处 Bug）见 `docs/zh/design/Q2-内部LLM收编与记忆权限核对设计方案.md`。

---

## 八、风险与依赖

| 风险 | 影响 | 对策 |
|---|---|---|
| AgentScope Java SDK 社区活跃度（阿里系单点） | SDK 停更/破坏性变更 | 线 A1/C 的自有 `ChatMessage`/`AgentEvent` 模型隔离，把 SDK 封闭在适配器内（现状：20 文件 import，`Msg` 渗透最深） |
| Spring AI 2.x 要求 Boot 4.x | 升级窗口 | Lumina 在 Boot 3.3.5 暂不动；2027 年再评估（Spring AI 非当前依赖，仅作观察项） |
| MCP 0.11.3 → 2.x transport 断代 | 客户端注册/传输层重写 | 单独迁移版本 + 回归测试；`McpToolRegistrar` 的 ToolDefinition 抽象不受影响 |
| dsh 尚处 developer preview（官方明示破坏性变更） | 参照系漂移 | 借鉴其机制（effect/轨迹/渐进披露）而非对齐其 API |
| Coze 类市场证伪外溢 | 平台叙事受质疑 | 商业叙事锚定"私有化交付 + 客户自建"，用 IDC 449 亿与 Gartner 70% 数据对冲 |
| AgentScope 2.1 的断点续跑仍是 beta（12-18 增量） | 贸然升级引入不稳定；不升级则长任务能力缺口持续 | beta 期间只做评估 spike；自有 `AgentEvent` 模型先行，检查点事件不直接依赖 SDK 类型 |
| Agent 身份标准仍在草案期（WAG 为 IETF 个人草案，未定义撤销；12-18 增量） | 过早绑定导致返工 | 注册表与按 agent 归因审计是自有能力、先行；对外授权只跟随标准，不绑定单一草案 |

---

## 九、增量观察（2026-11-20 至 12-18）

> 本节是第二轮研究的证据主体；前八节带"12-18 增量"标注的结论，依据都在这里。方法：约 60 次检索，并对 Google Cloud 博客、微软 Copilot Studio 更新、WAG 解读、OpenRouter 报道、36氪与网易两篇国内报道、三个 Java 依赖的 GitHub releases、智能体评测周报做了原文阅读。未打开官方页的条目在 9.7 标明。

### 9.1 时间线

| 日期 | 事件 | 要点 |
|---|---|---|
| 11-20 | Spring AI 2.1.0 GA | 决策模型 API、工具调用人工审批、每轮工具调用上限 |
| 11-30 / 12-02 | OpenAI Agent Builder 下线；常驻 agent Dots 扩到 Plus | Dots 在 ChatGPT 企业版默认开启（二手） |
| 12-04 | Qwen4-35B-A3B 开源 | Apache 2.0，35B MoE，100 万上下文，原生图/视频输入 |
| 12-07 | OpenAI、微软、NVIDIA、Notion 承诺支持 agent 间可移植标准 | 覆盖 MCP、AGENTS.md、Agent Skills、Agent Plugins |
| 12-08 | Anthropic 宣布支持 WAG | 基于 OAuth 的 agent 身份标准，IETF 草案 |
| 12-08 | 字节五年来最大组织调整；OpenRouter 发布《State of AI 2026》 | CEO 兼管大模型；agent 占 token 近 80% |
| 12-09 | 阿里成立企业 AI 事业部 | 千问办公、钉钉、Qoder、瓴羊并入同一汇报线 |
| 12-09 / 12-10 | Google Gemini agent 全球放开并推出 minis；微软 Copilot Studio 推出 Agent Accounts | 两家都给 agent 发独立账号与身份 |
| 12-10 | 百度智能云发布"企业智能体落地五级能力模型" | L1 个人辅助到 L5 持续进化 |
| 12-11 | GPT-6.3 Astra | 原生音视频输入、约 105 万上下文、单任务可连续工作超过一天 |
| 12-12 | 昇腾开源软件大会 | 华为称将支撑下一代 10T 级模型预训练 |
| 12-14 | DeepSeek-V4.1-Flash-1214；千问办公生态开放平台上线 | computer use 与并行工具调用；价格不变 |
| 12-15 | AWS AgentCore Policy 新增四种效果 | 脱敏输入、脱敏输出、扣留响应、中断输出流 |
| 12-16 | 豆包工作披露数据；文心智能体平台公告停服 | 日活 1200 万；12-31 停止运营 |

### 9.2 七个方向

**1. Agent 身份成为一等公民**
- Gartner 2027 十大趋势（2026-10-20 发布）三大主题之一是"治理自主智能体"，含 AI 上下文平台、AI coding harness、AI agent identity、自主暴露面修复四条。AI agent identity 的定义是"把每个 agent 当作动态、策略控制的身份，而不是静态密码与密钥"；预测 2028 年 25% 的企业入侵事件可追溯到 agent 滥用。
- Google（2026-12-09 放开，12-10 博客）：minis 分个人版与团队版。团队版拥有独立 Workspace 账号（`name@agents.yourcompany.com`）、Google Cloud Identity 中密码学验证的企业身份（Microsoft Entra ID 支持即将推出）、零默认数据访问、指定的人类负责人、agent 注册表、最小权限范围、敏感操作前的确定性审批点。每个任务在临时、无特权的 micro-VM 沙箱里运行。同一个 agent 内管理员可选用 Claude Opus 5.5 与 Sonnet 5.5，OpenAI 模型随后一周进入预览。
- 微软（2026-12-09）：Copilot Studio 的 Agent Accounts（Frontier 预览）给 agent 发 M365 身份——Entra ID、邮箱、Teams 在线状态，由 Agent 365 治理。Agent 365 于 2026-05-01 GA，独立售价约 15 美元/用户/月，按用户而非按 agent 计费（据授权分析机构）。同批还有 MCP Apps（预览）、msagent CLI（预览，含 `eval` 命令，官方说明需团队自备发布门禁、审批人与执行预算）、computer use（预览）。
- Anthropic（2026-12-08）：WAG 的完整机制——agent 平台运行一个工作负载身份提供方，签发短期 JWT（`typ: oauth-wag+jwt`，含不可重新分配的 `sub`），经 RFC 7523 JWT bearer 与 RFC 8707 resource 参数向授权服务器换 token；授权服务器只需注册一次提供方。局限：早期个人草案、未定义撤销、无刷新 token、用户委托不在范围内。目前 Claude Tag 公测、Claude Managed Agents 私测，Datadog 与 PostHog 的 MCP server 已接受。
- 国内：字节"AI同事"自称"国内首个有独立身份和权限的团队智能体"（7×24 在线，可接入 MES/CRM）；阿里千问办公 2.0 的数字员工"纳入人事与 IT 双轨管理"。

**2. 上下文成为争夺焦点**
- Gartner：AI 上下文平台是"把分散的企业知识汇聚起来、让 agent 理解其所处业务的一层"，缺了它会导致"越权 agent、合规失败、浪费成本"。
- 阿里陈宇森（云栖大会）："Context is All You Need"——通用模型答不上"上个季度华东区毛利率"，因为它不知道企业内部的数据分布与财务口径。报道的判断是四家争的都是企业上下文控制权（数据、权限、系统、关系）。
- 可移植承诺见 1.3 的 12-18 增量。

**3. 长时任务与可恢复执行**
- 模型侧：GPT-6.3 Astra 可在单任务上连续工作超过一天；Gemini agent 支持分配多步目标或定时任务，关闭电脑后从任意设备取回结果。
- Java 侧：AgentScope Java 2.1.0-beta2（2026-12-07）的 DurableRuntime。同一版本还有 Super Agent 模式、按调用选模型（`RuntimeContext.modelId`）、结构化输出校验与重试、按需工具发现、长 ReAct 运行栈溢出修复（回归到 1,024 轮）。
- 评测侧：Arena（原 LMArena）2026-11-18 发布基于真实用户会话的 Agent Arena Index；BenchFlow v0.9 让评测与 RL 训练共用同一运行时。

**4. 成本治理精细化**
- OpenRouter《State of AI 2026》（2026-12-08）：
  - 全年约 3130 万亿 token（同比 25 倍）、2090 亿次请求，近一半 token 出现在最后八个完整周。
  - agent 占 token 的比例从 2025-12 的不到 20% 升到 2026-11 的近 80%；agent 单次请求平均 86,200 token，人类 3,500 token；agent 平均 112 轮，人类 6 轮。agent 流量只占支出的约 54%。
  - 开源权重模型占 token 从 31% 升到 73%–78%，但近 75% 的支出流向闭源模型。
  - 每百万 token 均价一年降 84%（$0.88 到 $0.14）；用量 52 倍而总支出只增 8.4%。
  - 缓存读占输入 token 从 55% 升到 91%；82% 的 token 流向三个月内的模型。
- AWS（2026-12-15）：AgentCore Policy 的新效果与 Observability 的成本拆分（见线 D 第 6、7 项）。
- 支出的两个口径见 1.4。GPT-6.3 Astra 单价不变（输入 8 美元、输出 40 美元/百万 token），但据 Orca Router 分析单任务成本约涨三倍（二手）。

**5. Computer use 一个月内产品化**
- 模型：GPT-6.3 Astra 在 computer use 上领先；DeepSeek-V4.1-Flash-1214（2026-12-14，权重当天开源）加入 computer use 与并行工具调用，桌面测试 24 项过 20 项，上一版 17 项。
- harness 与操作系统：dsh 0.3.0 在 12 月中旬加入 Computer Use（二手）；Apple 在 macOS 27.3 beta 里为第三方 agent 拆分设备控制权限并设沙箱规则。
- 约束：所有厂商都带着约束出货，微软版仅公网 HTTPS、不能登录、截图留存 28 天。

**6. 可视化搭建器退潮，harness 与技能生态上**
- 退出者：文心智能体平台与 Flowise（见 1.4）。
- 洗牌者：n8n 3.0 稳定版自 3.4.1 起（官方文档记 2026-11-26，另有 12-02 一说），自托管必须 Docker，据报道移除 30 余个旧节点并内置迁移报告；Dify 企业版 v3.13.3，A2A 客户端为自托管可选 beta，Dify Cloud 沙盒工作区自 2026-12-14 起每月 500 次应用运行；LangChain 1.5.3（2026-12-09）加入消息 ID、MCP 调用停滞超时与 `IncompleteStreamError`。
- 上来者：dsh 在 2026-11 中已有 154 万日活、约 3.5 万第三方插件；OpenClaw 12 月发布 ShellBench 更新（19 模型 × 5 harness，84,600 余次评测，二手）。
- Gartner 的"disposable applications"：为特定目的构建、目的结束即退役的软件，由 AI 辅助开发促成，将改变应用的采购、设计与预算方式。

**7. 安全成为头号落地障碍**
- 调研：LangChain《State of Agent Engineering 2027》（1106 人，11–12 月）把安全列为 agent 进生产的头号障碍；Gravitee 调查称 88% 已在生产运行 agent 的组织发生过确认或疑似安全事件（二手）。
- 策略：AWS 的四种新效果把管控从"允许或拒绝"扩展到输出侧。
- 共享记忆风险：微软在 Agent Accounts 预览中标注，共享给 agent 的文件与聊天内容可能被摘要后出现在任何用户的回复里，不论对方有无权限、不论敏感度标签，预览期无法关闭。
- 评测与治理合流：IBM watsonx.governance（2026-11-12）可直接接入 Langfuse 与 Arize AX 的运行时评测指标；Langfuse 2026-11-16 弃用 trace 级 LLM-as-judge 评测器（信号：评委的落点在从单条 trace 挪向数据集与实验层，Lumina 的 `LlmJudgeScorer` 值得对照）。

### 9.3 平台格局

| 类型 | 代表 | 近期动作 | 信号 |
|---|---|---|---|
| 办公套件 | Google Gemini agent + minis；微软 Copilot Studio + Agent 365；千问办公、豆包工作、WorkBuddy | agent 内置进现有套餐（Gemini agent 含在 Workspace Business 中）；Google 里可选用 Claude Opus 5.5 与 Sonnet 5.5 | 入口被套件收编；治理能力按用户收费 |
| 云控制面 | AWS AgentCore；Agent 365；IBM watsonx.governance | 策略效果、span 级成本、接入运行时评测 | 治理与可观测成为独立收费能力 |
| 开源 harness | dsh、OpenClaw | dsh 0.3.0 加 Computer Use；OpenClaw 发布 ShellBench 更新 | harness 层出现独立生态与基准 |
| 低代码与开源平台 | n8n、Dify、Flowise、文心智能体平台 | n8n 破坏性升级；Flowise 与文心退出 | 中间层洗牌 |
| RPA 与自动化 | UiPath Agent Gateway | 11 月 GA，可注册管理 MCP server 与 A2A agent | 存量系统接入统一走 MCP 和 A2A |
| 身份与标准 | WAG、MCP Apps、AAIF | WAG 草案；MCP 现行规范为 2026-07-28，下一版 2027-03-30（二手） | 2027 是 agent 身份与授权的落地年 |

### 9.4 国内补充数据

- 办公套件月活（QuestMobile，2026-10）：钉钉 1.7 亿、企业微信 1.3 亿、飞书 3300 万，三者 App 端重合用户仅 249.9 万；AI 办公赛道月活 10 月升至 1.93 亿，较 7 月增长 84.4%。
- 三强与百度的数据见第六节的 12-18 增量。
- 2026-12-12 昇腾开源软件大会：华为称将支撑下一代 10T 级大模型预训练；据报道 DeepSeek V5 计划以昇腾 950 为核心训练算力、2027 年落地（产业链传闻，未证实）。与第二节"信创结构性优势"同向。

### 9.5 Java 生态版本

| 依赖 | Lumina 当前 | 最新 | 与本项目相关的变化 |
|---|---|---|---|
| AgentScope Java | 2.0.0 | 2.1.0-beta2（2026-12-07）；稳定版 2.0.5（2026-11-14） | 断点续跑；Super Agent 模式（Router + Worker）；A2A 升到 1.0；直接用 MCP SDK 类的代码需按 2.0 重编译 |
| MCP Java SDK | 0.11.3 | 2.2.1（2026-12-10） | 2.2.0 起支持 2026-07-28 的无状态规范 |
| Spring Boot / Spring AI | Boot 3.3.5，未用 Spring AI | Boot 4.x；Spring AI 2.1.0（2026-11-20 GA，另有 2.0.3 维护版） | 决策模型 API、工具调用人工审批、每轮工具调用上限 |
| spring-ai-alibaba | 未用 | 2.1.0.0 | 工具确认、审批与检查点续跑（二手） |
| LangChain4j | 未用 | 1.25.0（2026-12-10）；稳定线 1.24.1（2026-11-27） | 参考 |

### 9.6 增量对路线图的影响汇总

| 增量 | 依据 | 落点（已并入的小节） |
|---|---|---|
| 新增线 D 第 5 项：agent 身份与注册表 | Gartner 2027 趋势；Anthropic、Google、微软三天内落地；字节、阿里同向 | 第三节、第五节线 D、第七节 Q1、第八节 |
| A2 与 A3 合并为一个依赖升级窗口 | AgentScope 2.1.0-beta2 同时牵动 A2A 1.0 与 MCP SDK 2.0 重编译 | 第五节线 A、第七节 Q2 |
| 新增线 C 第 5 项：长时任务与断点续跑，优先借上游 | DurableRuntime；第 4.3 节第 8 条能力缺口 | 第四节 4.3、第五节线 C、第七节 Q3、第八节 |
| 影子直连的收编形状对齐 Spring AI 2.1 决策模型 API | 五处影子直连本质都是决策调用 | 第五节线 C 第 3 项 |
| 新增线 D 第 6 项（输出侧策略效果）与第 7 项（span 级成本归因） | AWS 的四种新效果与 Observability；agent 占近 80% token | 第五节线 D、第七节 Q3/Q4 |
| "供给方"定位被验证，B3/B5 优先级上调 | 四家争企业上下文；可移植承诺覆盖 Agent Skills；搭建器退潮 | 第一节 1.3/1.4、第五节线 B、第六节 |
| 新增检查项：记忆读取是否按用户权限过滤 | 微软标注的共享记忆风险 | 第五节线 D、第七节 |

### 9.7 可信度说明

- **已读原文核实**：Google Cloud 博客、微软 Copilot Studio 12-09 更新（经 Power Platform Engineer 转述）、WAG、OpenRouter 报告（ZDNet）、36氪与网易两篇国内报道、三个 Java 依赖的 GitHub releases、智能体评测周报。
- **仅二手来源、未打开官方页**：GPT-6.3 Astra 细节（多家一致）；DeepSeek-V4.1-Flash-1214 跑分（DeepSeek 自述，Artificial Analysis 只测到 Terminal-Bench Science 约一半的提升，且发布未附跑分表）；Gartner 十大趋势原文（官方页返回 403，条目来自二手解读，与新闻稿标题一致）；Agent 365 定价；Flowise 终止；dsh 0.3.0 与日活/插件数；"Google Workspace 自 2027-02-01 起 agent 须走官方 MCP server"（未采信为结论）；DeepSeek V5 以昇腾预训练。
- **未查到或口径相反**："OpenAI 新安全边界"只找到 ChatGPT 层面的暴力内容防护；"企业 AI 预算持平"只有 Citadel 与 Ramp 一个口径，与 Menlo 相反；"OpenAI 因自主性安全问题搁置下一代模型"只见于单一来源，未采信。

---

## 十、关键来源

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

**增量来源（2026-12-18）**
- Gartner 2027 十大趋势新闻稿：https://www.gartner.com/en/newsroom/press-releases/2026-10-20-gartner-identifies-the-top-strategic-technology-trends-for-2027 ｜ 逐条解读（二手）：https://www.3ptechs.com/blog-gartner-top-technology-trends-2027
- Google Cloud（Gemini agent 与 minis）：https://cloud.google.com/blog/products/ai-machine-learning/whats-new-gemini-agent ｜ CNBC：https://www.cnbc.com/2026/12/09/google-gemini-minis-ai-agents.html
- 微软 Copilot Studio 12-09 更新：https://powerplatformengineer.com/copilot-studio-mcp-apps-msagent-cli-agent-accounts-governance ｜ Agent 365 概览：https://learn.microsoft.com/en-us/microsoft-agent-365/overview
- WAG 解读（WorkOS）：https://www.workos.com/blog/what-is-workload-authorization-grant-wag ｜ Permit.io：https://www.permit.io/blog/anthropic-workload-authorization-grant-ai-agents
- 可移植标准承诺：https://aksoft.dev/en/news/interoperable-context-ai-agents-standards-december-2026
- OpenRouter State of AI 2026（ZDNet）：https://www.zdnet.com/innovation/openrouter-state-of-ai-2026-findings ｜ Menlo Ventures：https://menlovc.com/perspective/2026-the-state-of-enterprise-ai ｜ 12-09 新闻汇总：https://n8nlab.io/news/ai-news-roundup-december-nine-agents-get-identities
- GPT-6.3 Astra（二手）：https://www.honeyhive.ai/learn/gpt-6-3 ｜ DeepSeek-V4.1-Flash-1214：https://www.marktechpost.com/2026/12/14/deepseek-v4-1-flash-1214-computer-use ｜ Qwen4-35B-A3B：https://www.alibabacloud.com/help/en/model-studio/newly-released-models
- AWS AgentCore 发布说明：https://docs.aws.amazon.com/bedrock-agentcore/latest/devguide/release-notes.html
- 36氪《改革者陈宇森，继承者陈宇森》：https://36kr.com/p/4095944860456577 ｜ 网易《字节、腾讯、百度、阿里，AI 办公的"组织进化赛"正式鸣枪》：https://www.163.com/dy/article/LEBH2UKP0556KBAF.html ｜ 文心智能体平台停服：https://www.sohu.com/a/1115725942_121117463
- AgentScope Java releases：https://github.com/agentscope-ai/agentscope-java/releases ｜ MCP Java SDK releases：https://github.com/modelcontextprotocol/java-sdk/releases ｜ LangChain4j releases：https://github.com/langchain4j/langchain4j/releases ｜ Spring AI 2.1.0 GA：https://spring.io/blog/2026/11/20/spring-ai-2-1-0-GA-available-now ｜ spring-ai-alibaba releases：https://github.com/alibaba/spring-ai-alibaba/releases
- 智能体评测周报（11-11 至 11-21）：https://dev.to/cognitalk/recent-news-in-agent-evaluation-nov-11-21-2b58 ｜ LangChain State of Agent Engineering：https://www.langchain.com/state-of-agent-engineering
- n8n 3.0 破坏性变更：https://docs.n8n.io/changelog/v30-breaking-changes ｜ Flowise 终止（二手）：https://gravity.fast/blog/flowise-alternatives ｜ UiPath 2026-11 发布说明：https://docs.uipath.com/zh-CN/orchestrator/automation-cloud/latest/release-notes/november-2026 ｜ DeepSeek Harness：https://github.com/deepseek-ai/deepseek-harness

> 注：Sierra/Decagon/Harvey/Clay 等 ARR 数字、Snyk 对 ClawHub 的审计比例等未取得原始直链的数据，引用时注明"据公开报道"；中国智能客服市场规模存在 480/320/600 亿元多口径；Text-to-SQL 无权威企业采用率数据。研究⑤已声明全部数据缺口，不做编造。
