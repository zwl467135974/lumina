# 行业包（数字员工样例）

一个行业包 = 某个行业里的一到几个「数字员工」：每个员工有自己的职责（系统提示）、权限范围（工具白名单）、技能（角色包里的
SKILL.md）、评测集与门禁、预算规则。装上就是一个可以直接对话、可以评测、受预算约束的 Agent。

| 包 | 行业 | 数字员工 | 做什么 |
|---|---|---|---|
| `gov-service-guide` | 政务服务 | 政务小助 | 办事指南问答：材料、流程、时限、费用、办理地点；范围外如实说明 |
| `bank-credit-precheck` | 银行 | 信贷预审助手 | 对公信贷资料预审：按清单核对缺件、提示待补充要素、测算基础指标；不做审批决定 |

两个包都是**随机抽取**的行业，包里的机构、城市、清单、标准全部是**虚构的样例数据**，不代表任何真实政策或制度。

## 用法

```bash
bash scripts/packs/pack.sh list                                        # 有哪些包、装没装
bash scripts/packs/pack.sh install packs/gov-service-guide             # 安装（包里带知识库时一并建好、挂上）
bash scripts/packs/pack.sh install packs/bank-credit-precheck --check  # 安装并跑一次评测门禁（用真实模型，产生费用）
bash scripts/packs/pack.sh install packs/gov-service-guide --no-knowledge  # 进程没配向量模型时不装知识库
bash scripts/packs/pack.sh check packs/gov-service-guide               # 只跑门禁
bash scripts/packs/pack.sh uninstall packs/gov-service-guide           # 卸载（知识库连同文档一起删）
```

环境变量：`BASE`（默认 `http://127.0.0.1:8080`）、`ADMIN_USER` / `ADMIN_PASSWORD`（默认 admin / admin123）、
`PACK_STATE_DIR`（安装记录，默认 `~/.lumina/packs`）。需要 node、curl；打角色包需要 `zip`、`jar` 或 `python3` 之一。

## 包格式

```
packs/<pack-id>/
  pack.json                  清单：行业、名称、说明、角色列表
  roles/<role-id>/
    agent.json               角色包的 agent.json：name / agentType / description / tools / skills
    skills/<skill>/SKILL.md  技能（Anthropic Agent Skills 格式：YAML frontmatter + Markdown 正文）
  prompts/<role-id>.md       系统提示全文
  eval/cases.yaml            评测用例：id / input / expected / category
  knowledge/*.md             给知识库用的行业知识（包级 knowledge 列了文档就随包安装，见下）
```

`pack.json` 里每个角色（数字员工）的字段：

| 字段 | 说明 |
|---|---|
| `name` | Agent 名称（实例化时用） |
| `agentType` | Agent 类型，同时是系统提示的名称：引擎按「Agent 类型（小写）」取当前生效的提示词，所以类型的命名要全局唯一 |
| `purpose` | 身份的用途说明（D5） |
| `permissionScope` | 权限范围（逗号分隔的工具名）；`none` 表示不使用任何工具 |
| `prompt` / `promptDescription` | 系统提示文件与说明 |
| `eval` | 评测集名称、用例文件、打分方式（`CONTAINS`：`expected` 按逗号拆成关键词，回复里命中的比例 ≥ `threshold` 算这条通过）、最低通过率 |
| `budget` | 预算规则：周期与限额（元） |

`tools` 写 `["none"]` 表示这个员工一个工具都不注册（只做知识问答）。一项都不写 / 空数组的含义是「全部可用工具」。
`permissionScope` 是身份的权限范围：实际工具集 = 配置工具 ∩ 权限范围；没配工具白名单的 Agent 按权限范围收窄，两者没有交集时
一个工具都不注册。

## 安装做了什么

对每个角色按顺序：在 Prompt 管理里创建并发布系统提示 → 把 `agent.json` 与技能打成角色包（lumina-bundle zip），经分享中心导入成
Agent 模板 → 实例化成 Agent → 挂知识库（包里带 `knowledge` 时）→ 写入身份（用途 / 权限范围）→ 创建评测集与评测门禁 → 创建预算规则。
每创建一样就把 id 追加到状态文件，中途失败也可以 `uninstall` 清干净：先删引用方（预算规则 → 门禁），再按安装的逆序删其余。
评测门禁产生的评测记录随数据集一起删、门禁结论随门禁一起删，知识库连同它的文档一起删，卸载后不留历史记录。

## 知识库

`pack.json` 顶层的 `knowledge` 是包级的：`name` / `description` 是知识库的名称与说明，`documents` 是要入库的文件（相对包目录）。
安装时建一个知识库、把文档逐个上传入库、挂给包里的**每一个**数字员工；进程没有启用知识库时上传会直接报错——
配好再装，或者加 `--no-knowledge`（数字员工不挂知识库也能用：样例包的业务知识同时写在系统提示里）。

进程侧的前提（单体模式）：

```bash
RAG_ENABLED=true                      # 默认 false
RAG_STORE_TYPE=memory                 # 默认就是内存向量库，不依赖 Qdrant；重启后按 MySQL 里的 chunk 原文自动重建
RAG_EMBEDDING_PROVIDER=openai         # 任何 OpenAI 兼容的向量接口（硅基流动 / OpenAI / 智谱…）
RAG_EMBEDDING_BASE_URL=https://api.siliconflow.cn/v1
RAG_EMBEDDING_API_KEY=<key>
RAG_EMBEDDING_MODEL=BAAI/bge-m3       # 硅基流动上免费的向量模型，1024 维
RAG_EMBEDDING_DIMENSIONS=1024
```

换向量模型要把知识库里的文档重新上传一遍：旧模型的向量与新模型的查询不可比，重建索引时也只补用当前模型入库的文档。
Agent 的检索只在自己的已挂载知识库里取（`RAG_RETRIEVE_POOL_SIZE` 是过滤前的候选数，多个租户 / 多个包装了相近内容时才需要调大）。

## 已知边界

- **技能不按 Agent 绑定，目录注入默认关闭**：角色包里的 SKILL.md 会导入到技能管理（租户级）。引擎的技能目录注入
  （`lumina.agent.skill.enabled`，默认 `false`）开启后是租户内全部启用技能对所有 Agent 可见；`agent.json` 的 `skills` 只决定导入哪些。
  数字员工的业务知识要写在 `prompts/*.md` 里（样例包就是这么做的，SKILL.md 是同一份内容的手册版）。
- **知识库与系统提示里的内容是同一份**：样例包把业务知识同时写进了 `prompts/*.md`（保证不配向量模型也能答）与 `knowledge/*.md`。
  挂了知识库后，执行时检索命中的片段会以 `RAG_SOURCES` 事件推给前端、并记进推理链的检索证据——这是判断"知识库到底有没有用上"的依据；
  写真实业务时建议系统提示只留行为规范，业务事实放进知识库。
- **不覆盖已有的提示词**：安装前会检查是否已有同名的生效提示词，有则中止——提示词按 Agent 类型生效，覆盖会改变同类型全部 Agent 的行为。
  卸载后可以重装（重建的提示词版本号接着已删除的版本往下走）。
- **评测关键词是区分大小写的字面包含**：数值只断言数字本身（回复是 `60.00%` 时关键词写 `60`，不要写 `60%`）；`minPassRate` 要能用
  整数条用例达到。
- **评测记录记得下"测的是哪套配置"**：运行记录写下当时生效的模型（Agent 专属配置，没有则全局默认）与提示词版本，评测页在
  记录副行与报告头显示——门禁结论能追溯到当时的模型与提示词。

写新包的步骤、权限范围语义与验证记录见 `docs/zh/guides/行业包与数字员工样例.md`。
