# UI Learnings — Accumulated Discoveries

> This file is read before every UI task and updated after.
> Keep entries specific and actionable. Prune at ~80 lines.

## 2026-12-25 — 信创 / 内网部署的前端兼容（D4，可做的一半）

- Observation: ① `navigator.clipboard` 只在安全上下文（HTTPS / localhost）里有：企业内网常用纯 HTTP 部署，那里它是 undefined——8 处"复制"按钮（分享链接、API Token、Webhook 密钥、绑定码、回调地址…）全部只提示"复制失败"，本机开发（localhost）永远发现不了 ② 拼站内绝对地址用 `window.location.origin + 路径`：应用部署在子路径下（企业门户 `/lumina/`）时少了前缀，分享链接 404；路由 `createWebHistory()` 不带 base、`index.html` 的图标写死 `/vite.svg`、`location.href = '/login'` 同理 ③ 验证兜底时浏览器自动化的 `locator.click()` / `el.click()` 是合成点击，不算用户手势——`execCommand('copy')` 需要用户激活，会返回 false；用 `tab.cua.click({x, y})`（真实输入事件）才验得出"能复制" ④ 在 Git Bash 里给 Vite 传 `VITE_BASE_PATH=/lumina/`，MSYS 会把这个值当 POSIX 路径改写成 `C:/Program Files/Git/lumina/`，构建出来的资源全在错的路径下——加 `MSYS_NO_PATHCONV=1` ⑤ `vite preview` 可以直接拿来验子路径构建（`--outDir` 指向构建目录，带上同一个 `VITE_BASE_PATH`），不必搭 nginx
- Action: ① 复制一律走 `copyText`（Clipboard API → textarea + `execCommand` 兜底，返回是否成功），别直接调 `navigator.clipboard` ② 站内绝对地址用 `appUrl` / `appOrigin`，路由用 `createWebHistory(import.meta.env.BASE_URL)`，HTML 里用 `%BASE_URL%` ③④⑤ 见上；构建目标可用 `VITE_BUILD_TARGET` 降低（只降语法不补 API）
- Confidence: high（①③ 在真实浏览器里验过：非安全来源 + 真实点击 → 复制成功）

## 2026-12-25 — 成本归因（成本仪表盘 D7）与推理链详情的费用卡片

- Observation: ① `index.scss` 里 `el-tag--warning` 与 `el-alert--warning` 的文字颜色都写成了 `--lumina-accent-light`（品牌浅色）：警示标签 / 提示条一直显示成靛蓝，与旁边 success / danger 不是一个系列——单测不管样式，只有带着"这是什么颜色"的问题去看真实页面才发现 ② 亮色下语义色的文字用 `-light`（success 标签 #34d399 印在浅绿底上约 2:1）读不出来；暗色下反过来 ③ 推理链详情的五张统计卡在 1440 视口下费用 `¥ 0.0123` 折成两行（"¥"与数字分家）；单测断言的是文本，看不出折行 ④ 成本归因"按模型"里有一行名称 `default`、副行 `default`（模型没记下来的调用），看起来像个叫 default 的模型 ⑤ "按子 Agent"把两个 Agent 下的 `Summarizer` 并成一项、只挂第一个 Agent 的名字——展示层没错，是后端分组键只用调用者名字 ⑥ 全页截图（`fullPage`）在内嵌浏览器里会被拼成四块重复的图，页面滚动容器是 `.page-content`，要设它的 `scrollTop` 再截视口
- Action: ① 每个语义色只用自己的 token；加一种组件变体时对照着同系列的其它变体抄 ② 语义色当文字：亮色基础色、`.dark` 下 `-light`（`el-alert` / `el-tag` 已按此实现，见 DESIGN.md「Semantic Colors」）③ 数字卡片加 `white-space: nowrap` + `tabular-nums`，金额与币种符号之间不留空格；窄视口下再目检一遍 ④ 没有内容的副行不渲染，`default/default` 显示「未知模型」 ⑤ 分组身份用后端给的稳定 `key`（`agentId/callerName`），展示层不要假设名字唯一 ⑥ 目检用视口截图 + 滚动容器
- Confidence: high

## 2026-12-24 — 推理链页的"执行中 / 已中断"与事件轨迹面板的静默刷新

- Observation: ① 把脚本里的计算属性改名（`hasRunningRow` → `listLive`）后模板还在用旧名：不报错、`vue-tsc` 也不报，那一块只是永远不渲染——单测断言 `[role="status"]` 才抓到 ② `vi.useFakeTimers()` 下 `flushPromises()` 自己挂在 `setImmediate` 上，会一直等：改用 `vi.advanceTimersByTimeAsync(0)` 冲微任务；用完的页面要 `unmount()`，否则真定时器带着刷新请求跑进后面的用例 ③ `let resolve: (v: R<Run[]>) => void = () => {}` 的**下一行**直接写 `new Promise<R<Run[]>>(…)`，esbuild 会把它读成 `new Promise() < R(…)`（运行时报 `Promise resolver undefined is not a function`，位置指向那一行）；同文件里隔了一行的同样写法没事。泛型写到变量上（`const p: Promise<R<Run[]>> = new Promise(...)`）就对了 ④ 真实数据目检（执行停在审批等待里）才看得出：事件轨迹面板把还在跑的工具调用显示成「结果未知 / 中断」；流被取消的 Run 行状态是 `INTERRUPTED`，不在 `RUN_STATUSES` 里，显示成原始状态码 + 红色；`LumStatCard` 不传 `icon` 时是四个空的色块占位；内部 LLM 调用（复杂度路由）的 Trace 行带着任务的 `task_uuid`，它的详情把主执行的事件轨迹挂在了自己名下 ⑤ 默认排序列表的第一行是内部 LLM 调用（它比主执行晚开始），不是主执行 ⑥ keep-alive 页面切走时 `onBeforeUnmount` 不触发，自动刷新的定时器会在后台继续跑
- Action: ① 重命名后 grep 模板里的旧名；给"条件渲染的那块"留一条单测 ②③ 见上 ④ "进行中"是会被读到的状态：同一份数据在"进行中 / 已中断"下的文案要分开（后端给 `in_flight` 缺口，前端 `hasUnknownOutcome` 决定提示级别）；给状态枚举加值时把所有映射表（标签、颜色、i18n）一起过一遍；`LumStatCard` 必须带 `icon`；`agent_type = INTERNAL_LLM` 不挂事件轨迹面板 ⑤ 冒烟脚本按 Run ID 取 Trace（主执行的 Trace UUID = Run ID），不要按 `task_uuid` 取最新 ⑥ `onDeactivated` 停表、`onActivated` 按状态重排
- Confidence: high

## 2026-12-23 — 事件轨迹面板（SessionJournalPanel）与对应测试

- Observation: ① `shallowMount` 的自动替身把 prop 原样渲染成小写属性（`turnId` → `turnid="…"`，不是 kebab-case） ② `shallowMount` 会渲染子组件的默认插槽：列表页 `el-table-column` 插槽里的 `row` 在替身里是 undefined，渲染即抛 TypeError ③ 自动替身不会解析应用指令，`v-loading` 要在 `global.directives` 里给一个空指令 ④ vue-tsc 对 mock 返回值严格：`mockResolvedValue(ok({ list: [] }))` 过不了，要 `ok<PageResult<T>>(...)`；测试里 VO 类型要从各自的类型文件导入（不在 `@/types/api`） ⑤ 面板要显示"这条结果是补出来的"，而后端把缺口标记挂在 `ToolResultBlock` 的 metadata 上、不在 `Msg` 上——展示层读错位置标记就静默丢失（后端单测抓到；浏览器上只会表现为"少了标记"）
- Action: ① 断言父组件给子组件的入参用 `wrapper.findComponent(Child).props('x')`，不要找替身标签的属性 ② 只验证父组件给子组件传了什么时，给带作用域插槽的列一个不渲染插槽的替身 `{ template: '<div />' }` ③④ 新测试先跑一次 `vue-tsc` 再跑全量 ⑤ 跨层传递的"非真实数据"标记前后端各写一条断言：后端断言 VO 字段非空，前端断言标记文案出现在 DOM 里
- Confidence: high

## 2026-12-23 — 事件轨迹面板的真实数据目检（亮 / 暗）

- Observation: ① 真实数据里"只带工具调用的助手消息"正文为空，模板的 `v-else` 占位符给它补了一个孤零零的 `-`（夹在调用块和下一条消息之间像个残留）——测试夹具里助手消息的 text 同样是空的，但没有断言它渲染成什么 ② 暗色下 `el-tag effect="plain"` 的 primary / success / warning 文字、等宽正文在 `--lumina-bg-elevated` 上对比正常，不需要主题分支 ③ Trace 行在执行结束时才落库：进行中的执行在推理链页打不开详情，事件轨迹面板在执行结束前不可达；"结果未知"这种只在进行中 / 中断时才有的状态，界面入口要挂在按任务 UUID 组织的页面上 ④ 顶栏主题按钮的提示固定写"暗色主题"，暗色下点了其实是切回浅色（图标是对的，登录页的同一个按钮也是对的）⑤ 在开发服务器页面上，浏览器自动化点顶栏按钮会超时（可点击性检查过不去），`locator.evaluate(el => el.click())` 能触发
- Action: ① 占位符按"这条消息有没有内容"判断——工具调用块就是内容：`v-else-if="!row.toolCalls?.length"`；标题行成为最后一行时去掉下边距；补单测固定 ② — ③ C2 不改 Trace 的落库时机；入口随 C5 放到任务页（面板已支持按 `taskUuid` 取 Turn）——**Q4 起已改**：Trace 行开始执行即落库，推理链页在执行结束前可达，见 2026-12-24 的记录 ④ 提示随主题切换（`isDark ? lightMode : darkMode`）⑤ 同一个控件的状态相关文案（提示 / 无障碍名称）要跟视觉状态一起对：图标换了、文案没换，只有切到那个状态下目检才看得出来
- Confidence: high

## 2026-12-23 — 续跑对话框（任务页 → 续跑 → 事件轨迹面板）

- Observation: ① 把事件轨迹面板嵌进续跑对话框后整块面板不渲染、全局错误边界弹"页面发生异常"：`run.unfinishedToolCalls.length` 在**没有 RUN_FINISHED 的 Run**（中断 / 执行中）上是 null——后端的 VO 只在 RUN_FINISHED 到达时才填这个数组；C2 的测试夹具里都是已结束的 Run，所以测试和推理链页都没碰到，只有中断任务的真实数据会踩 ② 同一类 Run 的统计被 `?? 0` 显示成"0 次模型调用 · 0 次工具调用"，与旁边"1 个工具调用的结果未知"自相矛盾——没有 RUN_FINISHED 就是没有统计，不该显示成 0 ③ 嵌套对话框（el-dialog + 嵌入面板）在亮 / 暗两套主题下都可读；弹层打开时顶栏主题按钮被遮住，自动化用 `locator.evaluate(el => el.click())` 切换 ④ 续跑对话框里"结果未知的工具调用"要同时给出：计数 + 调用（工具名与入参）+ 默认不重放 / 勾选才重试的说明，三个都在同一屏里用户才敢点确认
- Action: ① 可空数组在模板里一律走 `unfinishedOf(run) = run.unfinishedToolCalls ?? []`，类型改成 `... | null`；补单测固定"unfinishedToolCalls 为 null 的 Run 照常渲染" ② `v-if="run.modelCalls != null"` 才显示调用统计；把 C2 里"没有 RUN_FINISHED 统计为 0"的断言改掉 ③④ 对话框的确认按钮只在预检 `eligible` 时可点，不勾授权也能续跑（守卫兜底）
- Confidence: high

## 2026-12-23 — 策略护栏页（规则管理 + 自然语言编译 + 扣留复核）

- Observation: ① 新增受控路由（`router/modules/index.ts` 的 system 子路由）后，`router/__tests__/permissions.test.ts` 的受控路由清单与实际路由"一一对应"断言失败——新路由名 `SystemPolicy` 要补进清单（`SystemPolicy: ['system:policy']`），菜单权限（V72 `permission_type = 1`、parent `system`、path `policy`）与路由子路径一致后侧边栏自动出现「策略护栏」② 四个效果标签的配色按风险梯度（info / primary / warning / danger），亮暗两套主题下都清楚 ③ 扣留复核页签按 `system:policy:review` 权限条件渲染，管理员（SUPER_ADMIN）可见 ④ 开发服务器页面上自动化点页签（`role=tab`）同样会可点击性超时，`locator.evaluate(el => el.click())` 能触发
- Action: ① 新增受控路由 = 路由 + 权限种子（V 迁移）+ `permissions.test.ts` 清单 + `locales` 文案四处一起改；②③ 表格里的 `el-tag` 颜色映射放在页面脚本里，不写死颜色值；④ —
- Confidence: high

## 2026-12-23 — 文字链按钮被渲染成实心块、下载接口的错误体、表格列宽预算

- Observation（浏览器目检才发现）: ① `index.scss` 给 `.el-button--primary/success/danger` 设了实心底色 + 边框 + 白字，`.el-button--small` 又给了内边距，而 Element 自己的 `.is-link` 规则与它们优先级相同、排在更前——全站 `link` 按钮（Agent 列表的"查看 / 编辑 / 删除"、审计页的 Trace 入口）实际是实心色块，行操作折成两行、单元格里的入口被撑破；② 暗色下品牌色 `#4f46e5` 当文字用时在卡片底上只有约 3:1；③ `responseType: 'blob'` 的请求被拦截器直接放行，后端按统一响应体回的 JSON 错误（条件非法 / 无权限）被当成文件下载并提示"导出成功"；④ 1440 视口下裸 `el-table` 容器 1064px，固定列宽合计 + 弹性列 min-width 超过它末列就被裁；`ID` 列 56px 时 4 位数折行（`.cell` 左右各 12px、14px 字号）；⑤ 开发服务器换端口 / 用 `127.0.0.1` 访问时登录 403：后端 CORS 只放行 `lumina.cors.allowed-origins` 里的来源（默认 `localhost:5173` / `localhost:3000`），`127.0.0.1` 与 `localhost` 是不同来源
- Action: ① `index.scss` 在类型 / 尺寸规则之后补 `&.is-link` 还原块（透明底、无边框、`padding: 2px`、`height: auto`、按类型着色、hover 浅底）；`.dark` 下 link / plain 的 primary / danger 文字换 `--lumina-primary-light` / `--lumina-danger-light`。新增 `link` / `plain` 按钮后在亮暗两套主题下都目检 ② `request.ts` 拦截器对 blob 响应先 `readJsonBlob`：`application/json` 且带数字 `code` 的按业务错误处理（提示 + reject），HTTP 错误体是 Blob 时读出服务端 `msg`；单测 `vi.mock('axios')` 捕获拦截器函数直接驱动 ③ 列宽先算总账再分配；窄列里的短文本加 `white-space: nowrap`；两行单元格（动作 + 请求方法）内容相同时不重复 ④ 单元格里的文字链入口要 `display: inline-block; max-width: 100%; text-overflow: ellipsis`（`el-button` 默认不截断）
- Confidence: high

## 2026-12-21 — 登录页租户字段、HTTP 503 与"不自动重试"的流式请求

- Observation: `@microsoft/fetch-event-source` 在 `onerror` 不 throw 时按退避自动重连（最多 5 次），对 POST 流就是重复执行；`onopen` 非 2xx 时 `response` 已被消耗，要 `response.text()` 再 `JSON.parse` 取后端 `R.msg` 才有可读提示。给 `el-input` 做对象替身时，`size="large"` / `prefix-icon` 等未声明的属性会透传到原生 `<input>`，触发 "Failed setting prop size" 警告。`request.ts` 拦截器此前只认 401：503（会话撤销存储不可用，fail-closed）落进 default 分支被误当普通错误处理。登录页的 `formRules` 里租户字段是否必填取决于异步拿到的 `login-config`，不能写成静态 `required`
- Action: 执行类 POST 流统一走 `openStream`：`onerror` 一律 `cb.onError` 后 `throw`（主动 `abort` 除外）、`onclose` 在 aborted 时不回调；失败保留一次发送记录，由对话页的显式"重试"按钮重新发送（新的 `requestId`，不重复插入用户消息）。HTTP 错误判定抽成纯函数 `resolveHttpError(status, body)` 单测：502/503/504 不登出、401 必登出、其余优先展示服务端 `msg`。替身 `el-input` 把 `size`/`prefixIcon`/`placeholder` 声明成 props；校验规则用 `validator` 读响应式状态。流函数测试 mock `@microsoft/fetch-event-source` 抓住 `init` 直接调用 `onopen/onerror/onclose/onmessage`
- Confidence: high


## 2026-12-21 — 按权限显隐（页签 / 按钮 / 路由）与对应测试
- Observation: `v-permission` 是在 `mounted` 时把 DOM 节点移除，用在 `el-tab-pane` 上页签头仍会注册进 `el-tabs`。后端接口按权限返回 403 时，路由没有 `meta.permissions` 的话用户能打开页面但满屏报错——后端注解一改，前端路由权限必须对齐
- Action: 按钮用 `v-permission`；页签 / 区块用 `computed(() => permissionStore.hasPermission('x'))` 配 `v-if`，对应的接口调用也用它短路。测试里 `setActivePinia(createPinia())` 后 `usePermissionStore().setPermissions([...])`，并注册真实指令 `directives: { permission }`；只验证页签时给 `el-tabs` 写 `{ template: '<div><slot /></div>' }` 替身、`el-tab-pane` 写只渲染 `name` 的替身。路由集合的类型用 `@/types/router` 的 `AppRouteRecordRaw`，不是 vue-router 的 `RouteRecordRaw`（与项目里可选的 `redirect` 不兼容，vue-tsc 报 TS2322）
- Confidence: high


## 2026-12-21 — 对话内的审批卡（ToolApprovalCard / AgentChat）与对应测试
- Observation: `AgentChat.handleChunk` 的 `default` 分支把未知事件当正文追加，新事件的 JSON 载荷会直接显示成回答。`stream-events.ts` 是无依赖的纯模块，而 `agent.ts` 依赖 axios 实例——解析函数放在 `agent.ts` 里的话，组件测试没法在整体 mock `agent.ts` 的同时用真实解析器。VTU 的 `findComponent('.selector')` 返回 `WrapperLike`，`.vm` 过不了 vue-tsc；`findComponent({ name })` 对 `global.stubs` 里的对象替身匹配不到。会话模式是受控开关（`:model-value` + `@update:model-value`），确认框被取消时不会自动回弹。决定接口返回 false 只表示"已被别处处理或已超时"，卡片不能据此显示"已超时"
- Action: 事件载荷类型与解析函数放 `stream-events.ts`，`agent.ts` 只留网络函数；组件从 `stream-events` 导入解析器，测试把 `agent.ts` 整体 mock 成"抓住回调"的桩（`vi.hoisted` 持有回调），再逐片喂事件。取替身实例写小助手 `stubOf(wrapper, selector)`（内部 `as VueWrapper`），用 `vm.$emit('update:modelValue', v)` 触发；带 `methods: { clear: vi.fn() }` 的替身给被父组件调方法的组件（如 `LumUploader.clear`）。"自动"（YOLO）切换前 `ElMessageBox.confirm`，取消则不改状态，且不落 localStorage。卡片加 `handled` 态（已在别处处理，等待执行结果），流里的结果事件优先于本地状态与倒计时；决定进行中忽略重复点击
- Confidence: high


## 2026-12-22 — 触发器页的 Webhook 类型与一次性凭据对话框（Q2 B4）
- Observation: vue-i18n 把 `{{payload}}` 当成插值语法，文案里要原样显示双花括号必须写字面量插值 `{'{{payload}}'}`；组件测试里 `useI18n` 被 mock 成 `key => key`，这种编译错误只有用真实 `createI18n` 渲染才暴露。模板里直接写导入的函数名（`<pre>{{ signingExample }}</pre>`）不会报错，渲染出来是函数源码而不是返回值。`el-dialog` 替身用 `v-if="modelValue"` 时，对话框里的 `ref="formRef"` 在对话框打开前是 null，`handleSubmit` 静默返回。`ElMessageBox.confirm` 的类型是重载联合，`vi.mocked(...).mockResolvedValue(...)` 要 `as never` 才过 vue-tsc
- Action: 带花括号的文案单独写一个 i18n 测试（真实 `createI18n` + 断言输出里仍是 `{{...}}` 且没有 `{'` 残留，并做中英文键对齐）。模板要用的派生值一律 `computed`，导入的纯函数起动词名（`buildXxx`）避免和同名 computed 混淆。提交类用例先 `vm.handleCreate()` + `await nextTick()` 再 `handleSubmit()`；`el-form` 替身给 `validate: done => done(true)`。密钥类数据只放在对话框自己的 reactive 状态里，`@close` 清空，不进列表数据
- Observation（浏览器目检才发现）: `el-form` 的 `rules` 用 computed 随类型切换时，默认的 `validate-on-rule-change` 会在规则对象变化的那一刻校验整张表——没碰过的字段全红；加一列之后表格超出容器，右侧固定列盖住末列，而 el-tag、日期、链接按钮各自有最小宽度（"Webhook" 标签要 104px 列，`YYYY-MM-DD HH:mm` 要 146px 列，三个链接按钮要 190px），宽度算错时标签被截成 "Webhook …"、日期折成两行、"更多"掉到第二行
- Action: 规则对象会变的表单显式写 `:validate-on-rule-change="false"`。1440 宽视口下表格容器约 1074px（侧栏 220 + 卡片内边距），列宽合计要压到这个数以内，并在页面里量 `.el-scrollbar__wrap` 的 `scrollWidth === clientWidth` 与被截断的 `.cell`；列表里的时间用 `formatDate(dt, 'YYYY-MM-DD HH:mm')`，原始 ISO 串带 T 且更长
- Confidence: high
- Observation: PowerShell `Set-Content` corrupts Chinese characters in `.vue` files, causing vue-tsc parse failures ("Could not find declaration file for module")
- Action: Use `[System.IO.File]::WriteAllBytes` with UTF8 encoding for bulk file edits, or use the Edit tool instead of PowerShell
- Confidence: high


## 2026-07-08 — vue-i18n in Tests
- Observation: Components using `useI18n()` fail in tests with "Need to install with `app.use` function" if vue-i18n isn't mocked
- Action: Add `vi.mock('vue-i18n', () => ({ useI18n: () => ({ t: (key: string) => key }) }))` to test files
- Confidence: high


## 2026-12-18 — 表格/列表里的条件操作按钮（ToolApprovalActions）
- Observation: `v-if="isX(row)"` 用普通布尔函数时，vue-tsc 不会收窄 `row.refId`（`string | undefined`），传给要求 `string` 的 prop 报 TS2322。测试里 `mount(Comp, { stubs })` 不生效，stubs 必须放在 `global.stubs`；给 `el-table-column` 做替身时用 `h()` + 插槽会因返回类型与 `h` 的 children 类型不兼容被 vue-tsc 拒绝。多行通知正文里的 `\n` 在弹层里会挤成一行
- Action: 谓词写成类型守卫 `function isX(row): row is T & { refId: string }`，模板里 `v-if` 之后直接用 `row.refId`。替身写法：`{ data: () => ({ row }), template: '<div><slot :row="row" /></div>' }`。操作按钮根节点加 `@click.stop`，避免触发条目的点击（标记已读 / 跳转）。展示 `\n` 分隔的正文要加 `white-space: pre-line`
- Confidence: high


## 2026-07-08 — Store Import Paths
- Observation: Dark theme redesign reintroduced `@/stores/app` import paths that don't resolve
- Action: Always use `@/stores` barrel export, not individual store files
- Confidence: high


## 2026-07-09 — Fixed 布局的三大陷阱（方案 C → 方案 A 迁移）
- Observation: Header/Sidebar 都用 `position: fixed` 导致：① z-index 战争（Sidebar 1001 > Header 1000 遮挡折叠按钮）② 需 margin-left + padding-top 手动补偿 ③ 三层 `overflow:hidden` 锁死横向滚动
- Action: 中后台布局统一用 **flex**（方案 A）：`.lumina-layout { display: flex }` + Sidebar `flex-shrink:0` + Header `sticky` + `.main-container { flex:1; min-width:0 }`。`min-width:0` 是允许 flex 子项收缩的关键
- Confidence: high


## 2026-07-09 — transition: all 的标准化替代
- Observation: index.scss 有 13 处 `transition: all var(--lumina-transition-xxx)`，违反 DESIGN.md 且影响性能（触发不必要的重绘）
- Action: 在 mixins.scss 加 `@mixin transition-colors($duration)` 和 `@mixin transition-interact($duration)`（含 transform），批量替换。Button 用 interact（有 translateY），其余用 colors
- Confidence: high


## 2026-07-09 — 表格操作列 dropdown 折叠模式
- Observation: prompt/workflow 主表 6 个按钮塞 280px 列，user 5 个塞 320px，英文 i18n 后更糟
- Action: 按钮 ≥ 4 时，前 2 个高频按钮直接显示 + `el-dropdown` 折叠其余。`@command="(cmd, row) => handleRowCommand(cmd, row)"` 统一分发。列宽收到 180-200px。`v-permission` 在 `el-dropdown-item` 上同样生效
- Confidence: high


## 2026-07-09 — 主题切换实现要点
- Observation: 从"暗色唯一"改"亮色默认+暗色可切"时，scoped :root 重复定义会覆盖全局 token
- Action: ① 删除 login/dashboard 的 scoped :root 重复定义（它们强制暗色）② app store 加 theme 状态 + applyTheme 操作 document.documentElement.classList ③ main.ts 在 pinia 后 initTheme() 恢复 localStorage ④ EP 的 dark/css-vars.css 配合 html.dark 自动切换 EP 组件
- Confidence: high


## 2026-07-09 — LumTablePanel 迁移的标签嵌套陷阱
- Observation: 从 el-card+el-table 迁移到 LumTablePanel 时，`</el-table></el-card>` 被替换为 `</LumTablePanel>`，但原来的最后一个 `</el-table-column>`（操作列关闭）仍保留，导致 `</el-table-column>` 出现两次，Vue SFC 编译报 "Invalid end tag"
- Action: 迁移时检查操作列的 `</el-table-column>` 是否重复。vue-tsc 不报此错，只有 vite build 会报
- Confidence: high


## 2026-07-09 — 废弃 CSS 清理时机
- Observation: dashboard 迁移到 LumStatCard 后，28 处 stat-card CSS 成为死代码（129 行），但不影响功能。留着增加维护噪音
- Action: 迁移组件后立即清理废弃 CSS，不要留到"以后"。用 PowerShell `[System.IO.File]::ReadAllLines` + 按行删除大范围 CSS 最可靠
- Confidence: high


## 2026-07-20 — 功能迭代期的暗色硬编码残留
- Observation: v1→v2 主题迁移做了 variables.scss 重写，但 dashboard/workflow designer 等后期加的功能页仍残留 v1 暗色硬编码（rgba(51,65,85)、rgba(15,23,42)、#dcdfe6、#fff 节点背景），亮色主题下是突兀深色横线/黑遮罩，暗色下 designer 节点是白块
- Action: 加功能时颜色必须 grep 确认用了 token。批量扫描：`node` 脚本扫 `.vue`/`.scss` 的 `#[0-9a-f]` 和 `rgba(15|51|224...` 即可定位残留。loading 遮罩用 `var(--lumina-bg-mask)`，表格边框用 `var(--lumina-border-light)`
- Confidence: high


## 2026-07-20 — 不存在的 token 与 CSS var 回退陷阱
- Observation: webhooks.vue/api-tokens.vue 写了 `var(--lumina-bg-secondary, #f5f7fa)`，但 `--lumina-bg-secondary` 从未定义，永远回退 #f5f7fa 浅灰，暗色下刺眼。CSS var 带回退值会掩盖"token 不存在"的 bug
- Action: 用 token 前先 grep variables.scss 确认存在。另外 `--lumina-text-inverse` 在暗色是 #0f172a（深色），印在饱和品牌色按钮上会丢对比度——品牌色上的白字必须用 `--lumina-text-on-brand`（亮暗同值 #fff）
- Confidence: high


## 2026-09-17 — axios 拦截器对 blob 下载的误判
- Observation: request.ts 响应拦截器统一按 R 结构解包（res.code === 200 判断），文件下载（responseType: 'blob'）没有 code 字段会掉进业务错误分支直接报"请求失败"
- Action: 下载需求必须在拦截器最前面加 `if (response.config.responseType === 'blob') return response` 直通分支，调用方用 `res.data as Blob` + URL.createObjectURL 触发下载；不要为绕过拦截器另建 axios 实例（会丢 token 注入）
- Confidence: high


## 2026-12-21 — 公开分享页 / 嵌入页 / 分享与身份管理面板（Q1 B3 + D5）
- Observation: 公开页没有登录态，复用 `request.ts` 的 axios 实例会在 401 时清本地 Token 并跳 `/login`（分享 token 失效也会被误当登录失效）；`fetchEventSource` 的 `onopen` 能拿到 `X-Conversation-Id` 响应头（需后端 CORS `exposedHeaders` 才跨域可读）。iframe 嵌入被 `nginx.conf` 的 `X-Frame-Options: SAMEORIGIN` 拒绝——`/embed/` 必须单独 location 改 CSP `frame-ancestors *`（location 一旦写 add_header 就不再继承 server 级头）。Element Plus `el-input` 测试替身渲染 `<input>` 会把 textarea 也变成 input，多输入表单按 `findAll('input')` 下标取值要按实际渲染顺序；同文案按钮（"签发凭据"在页头与弹窗 footer 各一个）用 `findAll('button').find(text)` 会点到第一个。`defineExpose` 的 `computed` 在 VTU `wrapper.vm` 上自动解包，断言直接读值不再 `.value`
- Action: 匿名 API 新建无拦截器的 `public-share.ts`（`fetch` + `fetchEventSource`，不自动重试，错误以 `PublicShareHttpError(status,message)` 抛出，视图同时处理非 2xx 与 body.code）；嵌入页单独 nginx location；管理面板/身份面板用 `usePermissionStore().hasPermission('agent:update')` 控制可编辑区，测试通过 `defineExpose` 暴露命令方法验证启停/重置/撤销/签发等交互，弹窗内按钮在 `.stub-dialog` 范围内查找
- Confidence: high


## 2026-12-22 — 聊天页正文流式与过程归属（Q1 A1 加固）
- Observation: 旧协议把模型正文与思考都塞在 `REASONING_CHUNK` 里，`finalText` 只在 `FINAL` 到达时一次性出现——"打字机效果"其实发生在折叠的推理区，且服务端每段结束会把全文重发一遍，推理区文本重复。正文增量（`TEXT_CHUNK`）不能直接 `+=` 到 `finalText`：`FINAL` 会再下发一遍全文，且工具调用之前的正文是过程叙述、不属于最终回答（落库只有 `FINAL`）
- Action: 增量先进"未定稿正文"（`liveText`）并与 `finalText` 并排渲染；`TOOL_CALL_START` 到达时把 `liveText` 移入思考区、工具名进"工具调用"区；`FINAL` 用 `isStreamedTerminal`（忽略换行的后缀比较，与后端 AG-UI 编码器同一规则）识别已显示过的部分不重复追加，多段 `FINAL` 逐段保留；气泡的 `v-if` 必须包含 `liveText`，否则流中断时已输出正文随气泡消失。VTU 在 `onChunk` 之后断言 DOM 前要 `await flushPromises()`
- Confidence: high


## 2026-12-22 — 通道管理页与"个人中心 → IM 账号绑定"面板（Q2 B5）

- Observation: 同一表单里"创建"与"编辑"两套凭据语义（创建必填 / 编辑留空=不改、填任一则整体替换）让 `el-form` 的 `validator` 不能只看单字段——必填项在编辑态整体留空时合法，但动了任意一项就必须填齐，单字段规则看不到"其它必填项是否留空"，要在提交处再做一次完整性检查并提示缺哪些键。`el-table-column` 替身不绑定 `row` 时插槽里的 `row.xxx` 直接抛 TypeError，要 `data: () => ({ row })`。`Record<ChannelType, ...>[row.channelType]` 在插槽 `row: any` 下报 TS7053，收窄成小函数 `typeTag(type)`。`el-table-column` 里 `@change` 用 `(cmd: string) =>` 写命令分发时，`defineExpose` 要额外暴露 `handleCopy` / `handleUnbind`（下拉里点不到的入口测试直接调）
- Action: 编辑态凭据对话框顶部用 `el-alert` 写明"已配置：键名，全部留空保持不变；填任一则整体替换"；`validate-on-rule-change=false` + 提交时完整性检查（`secretsIncomplete`）。切换平台用 `resetSecretFields(form)` 清空上一家的键并 `clearValidate()`。表格列宽继续按 1440 视口 1074px 预算排（名称 110 / 平台 92 / Agent 110 / 回调 min 200 / 匿名 92 / 状态 78 / 时间 146 / 操作 190）。平台配置步骤在语言包里按平台存成 `
` 分隔的一段文本，`setupSteps()` 拆成 `<ol>` 列表；i18n 测试同时校验中英文键一致（含嵌套 `secretHints`）与每条文案可编译且零告警
- Observation（浏览器目检才发现）: `el-button type="primary" plain` 在亮色主题下是白字 + 透明底（`.el-button--primary` 的 `color: var(--lumina-text-on-brand)` 被 `&.is-plain` 只重置了背景）——凭据对话框里的"复制"按钮几乎看不见；`&.is-plain` 必须按按钮类型把文字换回对应强调色（`index.scss` 已修）
- Action: 新增带 `plain` 的按钮后，在亮 / 暗两套主题下都目检一遍；`el-dialog` 里的复制按钮这种高频小控件尤其要看
- Confidence: high
- Confidence: high


## 2026-12-23 — 评测门禁页与轨迹抽样评分（Q3 D3）
- Observation: 页面上用了不存在的 i18n key（`common.close`）时，界面直接显示原始 key（检查结果对话框的关闭按钮），而语言包单测只校验中英文键一致、发现不了"模板里引用的 key 在语言包里不存在"；`el-dialog` 表单在 1440x900 视口下（默认 top 15vh）footer 会被挤出首屏，加 `top="5vh"` 才完整可见；真实轨迹里的内部 LLM 调用（`internal_llm:complexity-router`）会混进轨迹评分列表——筛选要在后端按 `agent_type=INTERNAL_LLM` 排除（前端拿不到足够信息判断）
- Action: 新页面/对话框用到的每个 key 先在 zh-CN 里 grep 确认；表单类对话框统一加 `top="5vh"`；抽样 / 列表类功能在真实进程里看一遍实际数据形态（内部调用、空输出、重复项）再定型
- Confidence: high


## 2026-12-25 — Agent 编辑表单回显 / 保存与「不使用任何工具」选项（Q4 行业包）
- Observation: 新增的「不使用任何工具」复选框单测全过，真实页面上却不显示为勾选——接口回包的 `tools` 是逗号分隔文本、`llmConfig` 是 JSON 文本（Key 脱敏后是 null），前端类型却按数组 / 对象声明，单测的 mock 也给的是数组。同一个根因还让编辑页：已保存的工具一个都不勾、模型配置显示成表单默认的 gpt-4、API Key 必填导致不填 Key 就改不了任何东西
- Action: 回包 → 表单的换算收口在 `formModel.ts`（`toToolList` / `toLlmFormValues` / `toLlmPayload` / `llmSnapshot`），类型按回包的真实形态声明；编辑态模型配置一节没改过就不提交、Key 不再必填（后端没收到 Key 就沿用已保存的）；没有专属配置的 Agent 在分隔线下用弱化文字说明"运行时使用全局默认"。**单测的 mock 必须按接口真实形态写**，新增表单功能后在真实页面上打开一条已有数据看回显
- Observation: 与一组多选框互斥的"都不选"选项（`none`）要与具体工具互斥——勾选组一次交上来的是整个新数组，勾上"都不选"后数组里同时有它和原来的具体工具，要用 watcher 按上一次的状态决定留哪边；回填时只有它一项不能被归一化成空数组（空数组在后端是"全部工具"）
- Action: `watch(selectedTools, (now, previous))` 里按 `previous` 是否含 `none` 决定结果；选项下写清两种"空"的语义。暗色主题下分隔线标题（`el-divider` 的文字）带一块深色底，属既有样式
- Confidence: high

## 2026-12-28 — Agent 表单「使用全局默认模型配置」开关 + 备选 Provider；评测历史的副行与「更多」（Q4 收尾速赢包）
- Observation: 评测历史的副行带模型名（`deepseek-v4.1-flash-1214`，没有空格），样式写成 `overflow-wrap: anywhere`——Chromium 为了填满一行会优先把模型名从中间断开，列窄时 `break-word` 也一样；单测断言的是拼接后的文本，看不出折行
- Action: 按内容给列宽——评测集列设成 min-width 240（1064px 容器里实际约 278px），折行落在 ` · ` 的空格上；时间列 132px 会把日期与时间拆成两行，回到 146px（从通过率 / 平均分各借 4px），总账仍 ≤ 1064px
- Observation: `evaluation/index.vue` 的 `<style scoped>` 是纯 CSS，加了一行 `//` 注释——vitest 不编译样式、全过，Vite dev server 起来后页面报 "Unknown word word-break"、整页起不来；`form.vue` 用的是 `lang="scss"`，同样的写法没问题
- Action: 纯 CSS 块只用 `/* */`；样式改动后要在真实进程（dev server）里打开页面看一眼，不能只跑单测
- Observation: 开关（`inheritGlobalLlm`）控制一段带必填规则的输入框显隐——一打开开关，被隐藏的 `el-form-item` 的规则立即触发，满屏红字；`shallowMount` 里 `el-form` 的桩没有 `validate` / `clearValidate`，提交与 watcher 都抛 "is not a function"
- Action: `el-form` 加 `:validate-on-rule-change="false"`，`watch(inheritGlobalLlm)` 后 `clearValidate()`；测试里把 `el-form` 换成带 `validate(cb)` / `clearValidate()` 的桩
- Observation: `el-switch` 渲染出的 role=switch 元素是隐藏的 input——Playwright 的 `click()` 一直等到超时
- Action: 给 `el-switch` 加 `data-testid`，用 `getByTestId(...).evaluate(el => el.click())` 点根元素
- Observation: `ElMessageBox.confirm` 的取消走 reject——删除处理的 catch 如果统一提示"删除失败"，用户点取消也会看到红条
- Action: catch 里不提示（请求拦截器已经提示过后端的拒绝原因），只有成功才 toast；「删除」在下拉里用 danger 色（`.dark` 下 `-light`）与「标记基线」区分
- Observation: 给 `el-dropdown-item` 加的类名在元素上，页面里写的 scoped 样式却不生效——下拉菜单挂在 body 下，传送过去的菜单项拿不到本组件的 `data-v` 属性（编译出的 `.eval-actions__danger[data-v-…]` 匹配不上）；计算色读出来「删除」和「标记基线」一样，单测不管样式
- Action: 这类选择器写成 `:global(.el-dropdown-menu__item.eval-actions__danger)`（不要求 scoped 属性），再用 `getComputedStyle` 读出两项的颜色对比 + 截图核对亮 / 暗
- Observation: 环境还原时对 Redis 做的"前后快照 diff 为空"是空转的 PASS——两份快照都是 `redis-cli` 的一行报错（`KEYS` 被吃成 `KES`）
- Action: 快照先看内容再 diff；改为按键清单核对（前缀 / TTL / 类型，黑名单键解码出签发时间），确认没有本次新增的键
- Confidence: high

## 2026-12-29 — 英文模式补齐、标签页标题、lint 工具链；真实进程目检修掉的存量缺陷
- Observation: 来自权限表的侧边栏菜单名（技能管理 / 分享中心 / 推理追踪）、详情页对话区、标签页标题在英文模式下仍是中文；MCP 管理页是硬编码英文（中文下也显示英文）；确认框标题直接显示键名 `common.tips`。把这些补上后单测没变——没有一道测试能发现"页面上显示了原始 key"或"英文里夹着中文"
- Action: 新增路由 = 路由 + 权限 + `titleKeyMap`（标题 → 语言键）+ 两份语言包 + `permissions.test.ts` 清单 + `keep-alive.test.ts`；`keys.test.ts` 扫全部字面量键、每条消息可编译、英文里无中文；`title.test.ts` 守护每个路由标题中英文都有。标签页标题在 `router/guards.ts` 按 `meta.title` 取语言包并 `watch(locale)`
- Observation: 把 `t` 整体 mock 成 `t => key` 的测试会把文案问题全部藏起来（它只校验键名）；而 `vi.mock('vue-i18n')` 整体替换会让 `utils/i18n.ts` 模块加载时报 `No "createI18n" export`
- Action: mock 要 partial（`importOriginal` 展开 + 只替换 `useI18n`）；需要看文案的用例直接用真实 `createI18n`
- Observation: vue-i18n 11 把 `{` `}` `@` `|` 当语法——JSON 示例占位符、`{变量名}`、`@BotFather`、正则示例 `[A-Z]{2}\d{4}` 在页面上要么整条消息编译失败、要么占位符被吃掉显示成空；英文里没给参数的 `{variable}` 渲染成空
- Action: 字面量写成 `{'{'}`…`{'}'}` / `{'@'}`（用模板字符串写，单引号里再套单引号会让 Vite "Transform failed"）；`keys.test.ts` 校验每条消息可编译
- Observation: keep-alive 从未对推理追踪 / 技能管理 / 分享中心生效——路由 `name` 与组件名（文件名 / `defineOptions`）不一致时 `<keep-alive :include>` 静默不缓存，没有任何报错
- Action: 路由 `name` 与页面组件 `defineOptions({ name })` 对齐；`keep-alive.test.ts` 读路由组件源码校验
- Observation: 业务代码里的 `any` 掩盖了一批契约漂移——权限 / 菜单页按不存在的字段创建（必失败）、blob 下载接口类型、`listWorkflows` 回包形态、评测 tooltip 把用户起的名字拼进 HTML（存储型 XSS）；`catch (e: any)` 遍地
- Action: ESLint 10 扁平配置 + typescript-eslint + eslint-plugin-vue 进 CI（`--max-warnings 0`），`no-explicit-any` 只在测试里放开；`catch (e)` + `utils/error.ts` 的 `errorMessage` / `serverMessage`；API 类型必须照后端 DTO / VO 字段声明
- Observation: 接口回的 `LocalDateTime` 是 ISO（`2026-12-23T18:10:02`）——后端 `JacksonConfig` 配的 `yyyy-MM-dd HH:mm:ss` 并没有生效（Spring 已把 `JavaTimeModule` 当知名模块注册，再注册同类型模块被 Jackson 跳过）。20 张列表的时间列直接显示带 T，四个页面各自 `replace('T', ' ')`
- Action: axios 响应拦截器统一归一化（`normalizeDateTimes`，只认无时区的 ISO 本地时间）；列表列用 `formatDate(x, 'YYYY-MM-DD HH:mm')` + 146px
- Observation: 仪表盘"近期任务"的状态映射是小写键、接口回大写——标签一直显示原始 `COMPLETED`、颜色恒为 info；"今日任务"其实是任务总数；Agent 列只显示数字 ID。单测没有覆盖仪表盘
- Action: 映射键与接口常量一致（大写），标签改名"任务总数"，Agent 名称由列表接口补齐（找不到回退 ID）
- Observation: 英文下按中文标签定的列宽会让表头折成三行（`PERMISSION TYPE` 在 84px 列里）、时间列被固定的操作列盖住；表单 `label-width="100px"` 让 Permission Type / Parent Permission 折成两行；登录页英文占位符被截断
- Action: 列宽按英文表头算（DESIGN.md「Tables」），表单一律 `label-width="auto"`；中 / 英 × 亮 / 暗都要目检，单测看不出折行
- Observation: 内嵌浏览器（IAB）在路由切换后第一次截图常是旧的合成帧——内容区空白但 DOM 已完整；全页 `goto` 后正常
- Action: 切换后等 3 秒以上、对 `main.page-content` 做一次 `display` 切换强制重绘再截图；不要把空白截图当成页面坏了，先用 `innerText` 核对 DOM
- Confidence: high
