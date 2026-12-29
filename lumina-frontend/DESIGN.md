# Lumina Design State v2 — "Studio Indigo"

> This file is the persistent source of truth for Lumina's UI design.
> The frontend design skill reads this before every UI task.
> Update this file when design tokens, patterns, or principles change.

## Brand Identity

- **Name**: Studio Indigo
- **Primary**: Indigo `#4f46e5` (Tailwind Indigo-600) — professional, trustworthy, modern
- **Accent**: Indigo `#6366f1` (Indigo-500, same family — NO separate warm accent)
- **Philosophy**: 企业级、克制、专业。参考 Linear / Notion 的设计语言——单一品牌色 + 中性灰 + 语义色。
- **Themes**: 亮色默认（`#ffffff` 基底）+ 暗色可选（`<html class="dark">` 切换）

## Migration Notes (v1 → v2)

| 维度 | v1 "Luminous" | v2 "Studio Indigo" |
|---|---|---|
| 主色 | 紫 #7c3aed × 琥珀 #f59e0b | 靛蓝 #4f46e5 单色 |
| 辅色 | 琥珀到处用 | 无独立辅色，靛蓝同系 |
| 渐变 | 到处双色渐变 | 仅 logo，其余纯色 |
| 发光 glow | 大量 0 0 20px | **全砍**，改 focus ring 0 0 0 3px |
| 主题 | 暗色唯一 | **亮色默认 + 暗色可切** |
| 组件 | EP 原子 + 1800 行覆盖 | `Lum*` 业务组件封装（Phase 2） |

## Color System

### Brand Colors (Tailwind Indigo)
| Token | Value | Usage |
|-------|-------|-------|
| `--lumina-primary` | `#4f46e5` | Buttons, links, active states, focus |
| `--lumina-primary-light` | `#818cf8` | Hover accents |
| `--lumina-primary-dark` | `#3730a3` | Pressed states |
| `--lumina-accent` | `#6366f1` | Secondary brand (same family) |

### Semantic Colors (亮暗通用)
| Token | Value | Usage |
|-------|-------|-------|
| `--lumina-success` | `#10b981` | Success messages, completed status |
| `--lumina-warning` | `#f59e0b` | Warnings, pending status |
| `--lumina-danger` | `#ef4444` | Errors, delete actions |
| `--lumina-info` | `#3b82f6` | Info messages |

**语义色当文字用时**（`el-alert` / `el-tag` 的 success / warning / danger / info，`index.scss` 里已按此实现）：亮色下用基础色——`-light` 浅色调印在浅底上读不出来；`.dark` 下换对应的 `-light`。每种语义色只用自己的 token：不要把 warning 的文字写成 `--lumina-accent-light`（品牌浅色，警示会显示成靛蓝）。

### Surface Palette — 亮色（默认 `:root`）
| Token | Value | Usage |
|-------|-------|-------|
| `--lumina-bg-base` | `#ffffff` | Page background |
| `--lumina-bg-elevated` | `#f8fafc` | Panels, sidebar, header |
| `--lumina-bg-card` | `#ffffff` | Cards |
| `--lumina-bg-input` | `#ffffff` | Input fields |
| `--lumina-bg-hover` | `rgba(0,0,0,0.03)` | Hover overlay |
| `--lumina-bg-active` | `rgba(79,70,229,0.06)` | Active/selected |

### Surface Palette — 暗色（`.dark` 覆盖）
| Token | Value | Usage |
|-------|-------|-------|
| `--lumina-bg-base` | `#0f172a` | Page background |
| `--lumina-bg-elevated` | `#1e293b` | Panels, sidebar |
| `--lumina-bg-card` | `#1e293b` | Cards |
| `--lumina-bg-hover` | `rgba(255,255,255,0.04)` | Hover overlay |

### Text Hierarchy — 亮色
| Token | Value | Usage |
|-------|-------|-------|
| `--lumina-text-primary` | `#0f172a` | Headlines |
| `--lumina-text-regular` | `#334155` | Body text |
| `--lumina-text-secondary` | `#64748b` | Labels |
| `--lumina-text-muted` | `#94a3b8` | Placeholders |
| `--lumina-text-on-brand` | `#ffffff` | 白字印在 primary/success/warning/danger 等饱和背景上（亮暗通用，**勿用 text-inverse**——暗色下变深色会丢对比度） |

### Border — 亮色
| Token | Value | Usage |
|-------|-------|-------|
| `--lumina-border` | `#e2e8f0` | Default borders |
| `--lumina-border-light` | `#f1f5f9` | Subtle dividers |
| `--lumina-border-hover` | `#4f46e5` | Hover/focus borders |

## Typography

| Role | Font | Weight |
|------|------|--------|
| Display (titles) | Outfit | 600-700 |
| Body | IBM Plex Sans | 400-500 |
| Code/Mono | JetBrains Mono | 400 |

## Spacing Scale

4px (xs) → 8px (sm) → 16px (md) → 24px (lg) → 32px (xl) → 48px (2xl) → 64px (3xl)

## Motion

| Token | Duration | Usage |
|-------|----------|-------|
| `--lumina-transition-fast` | 150ms | Hover, toggle |
| `--lumina-transition-base` | 200ms | Card transitions |
| `--lumina-transition-slow` | 350ms | Page transitions |

Easing: `cubic-bezier(0.4, 0, 0.2, 1)` for all transitions.

## Shadow System (企业级 elevation — 去 glow)

| Token | Value | Usage |
|-------|-------|-------|
| `--lumina-shadow-sm` | `0 1px 2px rgba(0,0,0,0.05)` | Subtle elevation |
| `--lumina-shadow-md` | `0 4px 12px rgba(0,0,0,0.08)` | Cards, dropdowns |
| `--lumina-shadow-lg` | `0 8px 24px rgba(0,0,0,0.12)` | Modals |
| `--lumina-shadow-glow` | `0 0 0 3px rgba(79,70,229,0.12)` | Focus ring (NOT glow) |

## Theme Switching

- **默认**: 亮色（`:root` 定义所有 token）
- **暗色**: `<html class="dark">` 触发 `.dark` 选择器覆盖 token
- **切换**: `appStore.toggleTheme()` → `document.documentElement.classList.toggle('dark')`
- **持久化**: `localStorage('lumina-app')` via pinia-persist
- **初始化**: `main.ts` → `useAppStore().initTheme()` 在 mount 前应用
- **EP 暗色**: `element-plus/theme-chalk/dark/css-vars.css` 已引入

## Layout Architecture (方案 A — Flex)

- `#app { display: flex; height: 100vh; overflow: hidden }`
- `.lumina-layout { display: flex }` — Sidebar + Main 横向 flex
- `.main-container { flex: 1; min-width: 0 }` — 关键：允许收缩
- Header `position: sticky; top: 0`
- Sidebar `flex-shrink: 0; width: 220px/64px`
- **不用 fixed + margin-left 补偿**

## Component Patterns

### Sidebar
- 背景: `var(--lumina-bg-elevated)` 纯色（去渐变）
- Active indicator: 3px 左侧竖条 `var(--lumina-primary)`
- Collapse to 64px

### Header
- 背景: `var(--lumina-bg-base)` 纯色 + 1px border-bottom
- 主题切换按钮（Sun/Moon 图标）
- 语言切换 segmented button

### Tables
- Action column: 前 2 个高频按钮 + `el-dropdown` 折叠其余
- `overflow-x: auto` on page-content
- 1440 宽视口下表格容器约 1074px：列宽合计压到这个数以内（el-tag 列 ≥ 104px、`YYYY-MM-DD HH:mm` 列 ≥ 146px、三个链接按钮的操作列 190px）
- 纯 ID 列 ≥ 64px（56px 时 4 位数折行）；裸 `el-table` 的容器是 1064px。审计页（11 列）的分配：ID 64 / 时间 146（秒放 tooltip）/ 操作人 88 / Agent 76 / 模块 112 / 操作 88（动作 + 请求方法两行，相同时不重复）/ 状态 64 / 描述 min 180 / 耗时 84 / IP 92 / 关联 64
- 评测历史表（评测页，1064px）：ID 64 / 评测集 min-width 240（两行：名称 + 副行 `Agent #id · 模型 (协议) · 提示词 vN`）/ 打分方式 150 / 状态 100 / 通过率 86 / 平均分 80 / 时间 146 / 操作 160（查看、对比 + 「更多」下拉：标记基线 / 删除）
- **副行里有长标识符时按内容给列宽**：`overflow-wrap: anywhere / break-word` 在 Chromium 下仍会把没有空格的标识符（模型名 `deepseek-v4.1-flash-1214`）从中间断开去填满一行——评测集列给到 240px 以上，折行才落在空格上；时间列低于 146px 会把日期和时间拆成两行
- **时间列**：接口回的 `LocalDateTime` 已在 axios 拦截器里归一化成 `YYYY-MM-DD HH:mm:ss`（`utils/format.ts` 的 `normalizeDateTimes`），列表列用 `formatDate(value, 'YYYY-MM-DD HH:mm')` + 146px；直接显示 19 字符（带秒）要 ≥ 160px，160 以下会拆成两行。不要再在页面里 `replace('T', ' ')`
- **列宽按英文算**：表头是大写 11px + 0.06em 字距，`PERMISSION TYPE` 约 100px、`LAST TRIGGERED` 约 125px——按中文标签定的 84 / 110px 列在英文下表头折成三行、时间列被固定的操作列盖住。新增或改列时在 EN 下看一眼 1440 视口
- **树形表格的 ID 列**：首列要同时放展开箭头（20px）+ 层级缩进（16px/层）+ 数字，给到 80px（64px 时数字被挤到第二行）

### 表单对话框
- `el-form` 一律 `label-width="auto"`（`LumFormDialog` 的默认值也是 auto）：中英文标签长度差一倍，写死 100px 时英文的 Permission Type / Parent Permission 折成两行
- 状态标签用状态词（Enabled / Disabled，`common.enabled` / `common.disabled`），按钮与确认文案才用动词（`common.enable` / `common.disable`）

### 一次性凭据对话框（API Token / Webhook 密钥）
- `el-alert(type="warning" show-icon)` 说明"只显示一次" + 若干"标签 + 等宽代码 + 复制按钮"行（背景 `--lumina-bg-elevated`）+ 可选的 `pre` 示例块
- 密钥只放在对话框自己的状态里，`@close` 清空，不进列表数据、不进 localStorage；示例文本用 `$SECRET` 占位符，不放真实密钥

### 只进不出的平台凭据（入站通道页）
- 平台凭据（钉钉 appSecret / 企微 aesKey / 飞书 encryptKey…）后端不回显：编辑对话框顶部 `el-alert(info)` 写明"已配置：键名，全部留空保持不变；填任一则整体替换"，输入框标签直接用凭据键名（等宽）+ 下方一行用途提示
- 回调地址对话框沿用"一次性凭据对话框"的排版，额外用 `<ol>` 列出该平台的配置步骤（语言包里按平台存成 `\n` 分隔的一段文本，`setupSteps()` 拆开）
- 个人自助的"IM 账号绑定"放在个人中心页签（`ChannelBindingPanel`），一次性绑定码对话框只显示一次、`@close` 清空

### Buttons (v2 — 纯色企业级)
- Primary: `background: var(--lumina-primary)` 纯色，hover 变 `--lumina-primary-dark`
- **去渐变、去微光伪元素、去 glow shadow、去 translateY**
- **Link（`link`）**：无底、无边框、`padding: 2px`、按类型着色，hover 浅底 `rgba(primary, .08)`——表格行操作与单元格里的跳转入口统一用它。类型规则（实心底色 / 白字）与尺寸规则（内边距）不区分变体，`index.scss` 里 `&.is-link` 还原块必须排在它们之后
- **Plain**：透明底 + 1px currentColor 边框，文字用对应强调色
- **暗色对比度**：品牌色当文字用时在卡片底上只有约 3:1——`.dark` 下 link / plain 的 primary / danger 文字换 `--lumina-primary-light` / `--lumina-danger-light`（实心按钮是底色 + 白字，不受影响）
- **下载类接口**：`responseType: 'blob'` 的响应先过 `readJsonBlob`——后端按统一响应体回的 JSON 错误不能当文件下载

### 事件轨迹面板（推理链详情页的检视区）
- 嵌在卡片内的区块：上边框（`--lumina-border-light`）+ `--lumina-spacing-lg` 上间距与上方内容分隔，不再套一层卡片；标题行右侧放结论标签（`el-tag effect="plain"`：完整 = success / 不完整 = warning，原因进 tooltip）
- 分段切换（Run 条）：原生 `<button>` + `aria-pressed`，选中态 `border-color: var(--lumina-primary)` + 背景 `--lumina-bg-active`，`focus-visible` 用 `--lumina-shadow-glow` 焦点环；必须可换行（`flex-wrap`）
- 消息列表：左侧 3px 角色色条（system = `--lumina-border`、user = `--lumina-primary`、assistant = `--lumina-success`、tool = `--lumina-warning`），底色 `--lumina-bg-elevated`；正文等宽字体 + `white-space: pre-wrap`，长文本默认折叠到 72px，「展开 / 收起」用 link 按钮（`aria-expanded`）
- **非真实数据必须带可见标记**：补出的结果、结果未知一类的条目用 `el-tag type="warning"` 标明，不能与真实数据同形；结果未知的条目另在区块顶部 `el-alert(type="warning")` 置顶
- **占位符按"有没有内容"判断**：只带工具调用的助手消息没有正文，调用块（标题行里的 `el-tag type="warning" effect="plain"`）就是内容，正文位置不再补 `-`；只有连结果文本都没有的消息才留占位符。标题行是最后一行时去掉它的下边距
- 载荷展示设上限（2 万字符）：单个事件可达 512KB，整段进 DOM 会卡；按对象缓存格式化结果
- **未结束的 Run 没有统计**：没有 RUN_FINISHED 的 Run（执行中 / 中途被杀）后端给 `unfinishedToolCalls = null`、调用次数为 null——不显示"0 次模型调用"，用 `unfinishedOf(run) = run.unfinishedToolCalls ?? []` 兜住空数组（否则渲染时抛异常，整个面板被全局错误边界吞掉）
- **进行中 ≠ 结果未知**：执行还在进行时，"写了意图还没有结果"的调用后端给 `in_flight`——置顶提示用 `el-alert(type="info")`（「N 个工具调用正在执行」），缺口标签 primary；有 unknown / not_started 才是 warning。`hasUnknownOutcome(gaps)` 决定提示级别
- **静默刷新**（`refresh()`，推理链详情页每 3 秒调一次）：不转圈、不收起已展开的长消息、保留选中的 Run；首次加载在途时让开。与 `load()` 分开——周期性整套重置会让用户正在看的内容不停跳动
- 内部 LLM 调用（`agent_type = INTERNAL_LLM`）的详情不挂这个面板：它们的 Trace 行带着任务的 `task_uuid`，按它取数会把主执行的事件挂在内部调用名下

### 推理链页（执行中 / 已中断）
- Trace 行开始执行即落库，页面上会读到 `RUNNING` 与 `INTERRUPTED`（结果未知）两种非成功状态；状态标签：成功 = success、执行中 / 已中断 = warning（执行中另加 `el-icon.is-loading` 转圈）、失败 = danger——与任务页同一套颜色
- 列表：只在其中有执行中的行时每 5 秒静默刷新，表头用 `role="status"` 的小字说明（`--lumina-text-secondary`）；自动刷新不置 loading
- 详情：执行中 = `el-alert(type="info")` + 头部「执行中，每 3 秒刷新」+ 耗时每秒走一格（按"最近一次取回的耗时 + 经过的时间"，不拿本地时钟减开始时间）；已中断 = `el-alert(type="warning")` 讲清"结果未知"，异步任务给 `agent:task-resume` 才可见的续跑入口；统计卡片 `LumStatCard` 必须带 `icon`（不带就是一个空的色块占位）
- 占位按状态分：执行中没有输出 =「执行中，最终回复还没有落下」、没有步骤 =「执行中，等待第一步…」，时间线末尾挂一个"进行中"节点；终态才用 `-` / `el-empty`
- 耗时用 `formatDuration`（毫秒 → 一位小数的秒 → 时分）：执行中的耗时持续增长，一长串毫秒读不出来
- keep-alive 页面：定时器在 `onDeactivated` 停、`onActivated` 按状态重排（`onBeforeUnmount` 切走时不触发）

### 续跑对话框（任务页 → 续跑）
- 嵌在 `el-dialog`（860px）里：上方预检结论（`el-alert`：可续跑 = success / 结果未知的调用 = warning + 调用清单（等宽字体 `toolName(input)`）+ 默认不重放的说明 + 可选"允许重试"复选框 / 只差结算 = info + 最终回复预览 / 不可续跑 = warning + 原因），下方分隔线后嵌入事件轨迹面板（`SessionJournalPanel`，按任务 UUID 取 Turn）
- 确认按钮只在预检 `eligible` 时可点；不勾选授权也能续跑（结果未知的调用由续跑守卫拦下，模型会被告知结果未知），勾选后才带 `allowRetryUnknown=true`
- 预检失败给内联错误 + 重试按钮，不关闭对话框；确认失败（如状态已变化）由请求拦截器提示并重新预检

### 策略护栏页（系统管理 → 策略护栏，D6）
- `el-card` + `el-tabs` 两个页签：策略规则 / 扣留复核（后者只对有 `system:policy:review` 的用户显示）；筛选行与审计页一致（`el-form :inline` + 表格 + 右对齐分页）
- 效果标签按"风险高低"配色：脱敏输入 = info、脱敏输出 = primary、扣留输出 = warning、中断输出 = danger；匹配方式用 `el-tag type="info" effect="plain"` + 等宽 `code` 展示匹配内容
- 自然语言编译对话框：输入框 → 「编译」→ 草稿表（与规则表同样的标签写法）+ 每条警告一行 `el-alert(type="warning")` → 「保存全部草稿」（逐条创建，失败时提示已保存几条）
- 扣留详情对话框：`el-descriptions`（复核单号 / 命中规则 / 状态 / Agent / 发起人 / 扣留原因）+ 原文用 `pre` 等宽块（最高 240px 内部滚动）+ 待复核时可填复核意见与「通过 / 拒绝」，已处理显示复核人与时间

### 评测门禁页（Agent 评估 → 评测门禁，D3）
- `el-card` + `el-tabs` 两个页签：评测门禁 / 轨迹抽样评分；路由 `/evaluation/gate`，`activeMenu: '/evaluation'`（侧边栏高亮「评测门禁」，菜单权限 `evaluation:gate` 挂在 `evaluation` 下 path = gate）
- 门禁表：门禁名称 / 数据集 / Agent / 打分方式 / 最低通过率 / 允许回归用例数 / 启用 / 操作（检查、历史结论、编辑、删除，操作列 240px）；停用的门禁「检查」置灰并用 `el-tooltip` 包一层 `span` 说明原因
- 检查结果对话框：`el-alert`（success / error 标题「通过 / 未通过 · 门禁名」）+ `el-descriptions`（通过率 / 平均分 / 通过用例 / 回归用例 / 评测 Run / 基线 Run）+ 每条原因一行 `el-alert`；底部「关闭」（`evalGate.close`）+「历史结论」
- 历史结论对话框（1080px）：时间 / 结论标签（`effect="plain"` success / danger）/ 通过率 / 平均分 / 通过用例 / 回归用例 / Run / 触发方式 / 原因（多条分行）+ 分页
- 新建 / 编辑表单对话框（620px，`top="5vh"`）：数据集 / Agent 下拉、打分方式、两个滑杆（分数线 / 最低通过率）、允许回归用例数 + 提示、可选基线 Run（留空 = 数据集当前基线）、启用、说明
- 轨迹抽样评分页签：抽样表单（Agent / 条数 1..50 / 只评失败的执行 / 抽样评审）+ 结果摘要 `el-alert(info)` + 筛选（Agent / 是否及格）+ 表格（评分时间 / 轨迹短码 `code` / Agent / 输入 / 输出 / 得分 / 是否及格 / 原因 / 转数据集）+ 分页；转数据集对话框展示样本输入输出 + 目标数据集 / 期望回答 / 分类

### 成本仪表盘与成本归因（成本仪表盘，D7）
- 页头：标题 + 一句话写明口径（每一次模型调用、工具调用都记进成本账本）+ 时间范围 `el-radio-button`（近 7 / 30 / 90 天 / 近一年）
- 四张 `LumStatCard`（模型调用费用 `¥ 0.0994` + 副行币种 / 模型调用 / 执行数 / 工具调用）+ 一行 Token 用量（合计加粗，输入 / 输出 / 缓存命中）；下面依次是"没有按模型定价"的 `el-alert(warning)`（标题带次数）、一行账本说明（逐笔明细起始日；升级前的消耗只来自回填）
- 费用构成：一条按执行者类型分段的横条（主 Agent = 品牌色、子 Agent = 天蓝、内部 LLM 调用 = 琥珀、升级前的异步任务 = 灰）+ 两列图例（名称 / 调用 / `¥` 费用 / 占比）；占比很小的分段也要看得见（最小宽度 0.75%）
- 成本归因：卡片头右侧放维度切换 `el-radio-button size="small"`（Agent / 会话 / 子 Agent / 模型 / 工具）+ 一行说明（每个维度取费用最高的前 10 项、占比相对模型调用费用、金额 4 位小数）；表格列：名称（副行：ID / 所属 Agent / 协议）/ 调用 / TOKEN（输入 / 输出，副行缓存命中）/ 费用 / 占比条 / 耗时 / 最近发生；工具维度没有费用与占比（显示 `-`，按估算占用的上下文排序、失败数标红）
- 归因桶的身份是后端给的 `key`（`agentId/callerName`、`provider/model`…），`name` 是显示名、`detail` 是副行；没有内容的副行不渲染：`default/default` 的模型显示「未知模型」、没有归属会话的执行显示「未关联会话」。金额等宽对齐（`tabular-nums`）、4 位小数、千分位
- 推理链详情页（`/agent/trace?traceUuid=`）：五张统计卡（状态 / Token / 费用 / 耗时 / 步骤数，`:sm` 4 / 4 / 6 / 5 / 5）——费用 `¥0.0124` 不带空格、不折行；每个步骤的头部带步骤类型标签（推理 = primary、工具 = warning）+ 执行者标签（主 Agent / 子 Agent: 名字 / 内部 LLM）+ 模型 + 缓存命中 + 步骤费用，失败 / 结果未知的步骤带 danger 标签

### 评测页（Agent 评估 → 评测历史）
- 历史列表每条记录带一行副行（`runMeta`：`Agent #id · 模型名 (协议) · 提示词 v版本`，用 ` · ` 连接）——评测记录要能回答"这次测的是哪套配置"；老记录没有模型 / 提示词字段时只显示 `Agent #id`，不补占位符。报告卡片的标题行右侧放同一段文字（`.report-meta`，`--lumina-text-secondary`）
- 操作列：查看、对比两个 link 按钮 + `el-dropdown`「更多」（有 `evaluation:run` 或 `evaluation:delete` 任一权限才显示；「标记基线」`v-permission="'evaluation:run'"`、「删除」`v-permission="'evaluation:delete'"`，删除项用 danger 色与「标记基线」区分——下拉挂在 body 下，选择器要写 `:global(.el-dropdown-menu__item.eval-actions__danger)`，普通的 scoped 写法匹配不上）；删除走 `ElMessageBox.confirm`，确认文案写明评测集名称与不可恢复，取消不提示，后端拒绝（正在执行 / 被当基线）由请求拦截器带出原因
- 删除当前正在看的那条记录后收起报告卡片并刷新列表（不留一份指向已删记录的报告）

### Agent 表单的模型配置（继承开关 + 备选 Provider）
- 模型配置一节的分隔线标题下放 `el-switch`「使用全局默认模型配置」（`data-testid="inherit-global-llm"`）+ 一行弱化说明；开关开着时专属配置整段不渲染，只显示一段只读摘要（`<dl class="llm-summary">`：两列网格、1px `--lumina-border` 边框、背景 `--lumina-bg-input`；协议 / 模型（等宽）/ 接口地址 / Key 是否已配置——`el-tag effect="plain"` success「已配置全局 Key」或 danger「未配置」），摘要的数据来自 `GET /api/v1/agents/model-defaults`，不放进表单状态
- 默认值：新建时配了全局 Key 就默认继承（开关开）；没配全局 Key 时开关可以开，但给 `el-alert(type="warning")` 讲清"这样建出来的 Agent 跑不起来"。编辑时按"有没有专属配置"回填开关；把开关打开 = 提交 `llmConfig: {}` 清掉专属配置
- 开关改变必填规则：`el-form` 加 `:validate-on-rule-change="false"`，`watch` 开关后 `clearValidate()`——否则一打开开关，隐藏掉的输入框的规则立刻触发，满屏红字
- 「Provider 主备切换」：每条备选一个带边框的区块（`.fallback-item`：1px `--lumina-border-light` 边框、`--lumina-radius-sm` 圆角、无底色），头部「备选 N」+ 右侧 danger link「删除」，里面是协议（`el-select`，与主配置同一个选项表）/ 模型 / API Key / 接口地址四项；Key 的占位符写明语义（「留空则沿用已保存的 Key（没有则使用全局 Key）」）；区块下方 link 按钮「添加备选 Provider」，到上限（5）禁用并说明；备选的 Key 回包不回显，回填成空
- 提交：开关开 → 编辑态有专属配置才提交 `{}`；开关关 → 只在"新建 / 原本没有专属配置 / 这一节改过（`llmSnapshot` 含备选）"时提交，备选里模型名为空的行不提交

## Implemented Components (Phase 2 ✅)

| Component | Purpose | Usage |
|-----------|---------|-------|
| `LumTablePanel` | 搜索表单 + 表格 + 分页组合 | 配置式 searchFields + default slot 表格列 |
| `LumFormDialog` | 表单对话框标准封装 | v-model + rules + auto validate |
| `LumStatCard` | 统计卡片（Dashboard） | icon + label + value + 5 色变体 |
| `LumSearchInput` | 搜索输入（防抖 + icon） | v-model + @search |
| `LumEmptyState` | 空状态 | icon + description + action slot |

使用方式：`import { LumTablePanel, type SearchField } from '@/components/common'`

### LumTablePanel 迁移模式
- 标准 CRUD 页面：searchFields 配置式 + 表格列 default slot
- 无分页：不传 `:pagination` prop
- 特殊控件（auto-refresh/input-number）：放 `toolbar-right` slot
- 迁移 7 个页面：agent/prompt/workflow/task + system/tenant/role/user

## Responsive

- **断点**：`sm:640 / md:768 / lg:1024`（mixins.scss `$breakpoints`）
- **scss 文件**：用 `@include respond-below('md')` / `respond-below('sm')`
- **css 文件**（`<style scoped>` 无 lang）：直接写 `@media (max-width: 767px)`（md-1）/ `@media (max-width: 639px)`（sm-1）
- **必断点**：任何含固定宽度面板（≥200px）或 ≥3 列 grid 的组件，必须有 `respond-below('md')` 退化方案
- **窄屏 dialog**：el-dialog 默认 `max-width: calc(100% - 30px)` 会自动收缩，固定 px width 在窄屏不溢出，无需特殊处理

## What NOT to Do

- ❌ Hardcode hex colors in `.vue` files — use `var(--lumina-*)`
- ❌ Use `transition: all` — use `@include transition-colors()` mixin
- ❌ Use `position: fixed` for Header/Sidebar — use flex
- ❌ Use `box-shadow: 0 0 20px` glow — use elevation shadow or focus ring
- ❌ Use gradient backgrounds on buttons — use solid colors
- ❌ Define scoped `:root` token overrides in page components
- ❌ Stack `overflow: hidden` on multiple ancestors
- ❌ Put 6+ buttons in a table action column — use `el-dropdown`
- ❌ Mix font families — stick to Outfit/IBM Plex/JetBrains Mono
- ❌ Use `z-index: 9999` — use `--lumina-z-*` scale
- ❌ Use `var(--lumina-text-inverse)` for text on saturated brand/semantic backgrounds — use `--lumina-text-on-brand`（inverse 在暗色下变深色，丢对比度）
- ❌ Use `var(--lumina-bg-secondary, #f5f7fa)` —— **该 token 不存在**，永远回退浅色。用 `--lumina-bg-elevated`
- ❌ Hardcode `rgba(15,23,42,*)` / `rgba(51,65,85,*)`（slate 暗色）—— 暗色残留，用 `--lumina-bg-mask` / `--lumina-border-light`
- ❌ 直接调 `navigator.clipboard`（只在 HTTPS / localhost 下存在，内网纯 HTTP 下是 undefined）—— 复制按钮一律用 `copyText`（`@/utils/clipboard`），成功 / 失败按返回值提示
- ❌ `window.location.origin + 路径` 拼站内地址（分享链接 / 嵌入地址 / 回调地址 / `location.href` 跳转）—— 用 `appUrl` / `appOrigin`（带部署路径 `VITE_BASE_PATH`）；路由跳转用 `router.push`
-  把接口回包直接 `v-model` 给表单——回包与请求体不对称的字段（Agent 的 `tools` 是逗号文本、`llmConfig` 是 JSON 文本且 Key 已脱敏）要在换算层收口（`views/agent/formModel.ts`）；编辑态对回显为脱敏值 / 默认值的字段"没改过就不提交"
-  整节的说明文字挂在某个字段下面——用 `.form-tip--section`（分隔线下一行弱化文字），字段级的提示才用 `.form-tip`
