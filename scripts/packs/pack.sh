#!/usr/bin/env bash
# 行业包安装 / 卸载 / 查看
#
#   bash scripts/packs/pack.sh list                                   # 列出 packs/ 下的行业包与安装状态
#   bash scripts/packs/pack.sh install packs/gov-service-guide        # 安装（同一租户只装一份；重复安装先卸载）
#   bash scripts/packs/pack.sh install packs/gov-service-guide --check  # 安装后各跑一次评测门禁（会用真实模型，产生费用）
#   bash scripts/packs/pack.sh install packs/gov-service-guide --no-knowledge  # 不装知识库（进程没配向量模型时）
#   bash scripts/packs/pack.sh uninstall packs/gov-service-guide      # 卸载安装时创建的全部资源
#   bash scripts/packs/pack.sh check packs/gov-service-guide          # 只对已安装的包跑一次评测门禁
#
# 一个行业包 = 若干「数字员工」（角色），每个角色装成：
#   系统提示（Prompt 管理，名称 = Agent 类型，发布后对这个类型的 Agent 生效）
#   + 角色包（Agent 模板 + 技能：打成 lumina-bundle zip，经分享中心导入后实例化成 Agent）
#   + 身份（用途 / 权限范围，D5）+ 评测集与评测门禁（D3）+ 预算规则。包格式见 packs/README.md。
#   包里带 knowledge 时另建一个知识库（上传 knowledge/*.md），挂给包里的每个数字员工——需要进程启用了知识库
#   （RAG_ENABLED=true + 向量模型 RAG_EMBEDDING_*）；内存向量库（默认）重启后会自动按 chunk 原文重建。
#
# 前置：
#   - 单体进程已启动（BASE，默认 http://127.0.0.1:8080）；node、curl
#   - 管理员账号 admin / admin123（ADMIN_USER / ADMIN_PASSWORD 覆盖）
#   - 打角色包 zip 需要 zip、jar（JDK 自带）或 python3 三者之一
# 状态：
#   安装时创建的资源 id 逐行记在状态文件里（PACK_STATE_DIR，默认 ~/.lumina/packs），卸载按它删；
#   每创建一样就落一次盘，中途失败也能卸干净
set -u
BASE=${BASE:-http://127.0.0.1:8080}
ADMIN_USER=${ADMIN_USER:-admin}
ADMIN_PASSWORD=${ADMIN_PASSWORD:-admin123}
PACK_STATE_DIR=${PACK_STATE_DIR:-$HOME/.lumina/packs}
ROOT="$(cd "$(dirname "$0")/../.." && pwd)"
WORK=$(mktemp -d)
OUT="$WORK/out.json"
trap 'rm -rf "$WORK"' EXIT
# curl / jar 是 Windows 原生程序，读不了 MSYS 的 /tmp 路径：换成带盘符的写法（非 Windows 原样返回）
if command -v cygpath >/dev/null 2>&1; then winpath() { cygpath -m "$1"; }; else winpath() { echo "$1"; }; fi

cat > "$WORK/jp.js" <<'EOF'
// stdin: JSON；argv[2]: 点路径（支持 a[0].b），"eval:<表达式>" 以 v 为根求值
let d = '';
process.stdin.on('data', c => d += c).on('end', () => {
  let v;
  try { v = JSON.parse(d); } catch (e) { console.log(''); return; }
  if (process.argv[2].startsWith('eval:')) {
    const r = new Function('v', 'return (' + process.argv[2].slice(5) + ')')(v);
    console.log(r === undefined || r === null ? '' : (typeof r === 'object' ? JSON.stringify(r) : r));
    return;
  }
  for (const k of process.argv[2].split('.')) {
    if (k === '') continue;
    if (v == null) break;
    const m = k.match(/^(.*)\[(\d+)\]$/);
    v = m ? v[m[1]][Number(m[2])] : v[k];
  }
  console.log(v === undefined || v === null ? '' : (typeof v === 'object' ? JSON.stringify(v) : v));
});
EOF
jp() { node "$WORK/jp.js" "$1" < "$OUT"; }

cat > "$WORK/pack.js" <<'EOF'
// argv: <packDir> <command> [args...]；按命令输出字段（制表符分隔）或请求体 JSON
const fs = require('fs'), path = require('path');
const [dir, cmd, ...args] = process.argv.slice(2);
const pack = JSON.parse(fs.readFileSync(path.join(dir, 'pack.json'), 'utf8'));
const role = () => pack.roles[Number(args[0])];
const read = rel => fs.readFileSync(path.join(dir, rel), 'utf8');
const out = value => process.stdout.write(typeof value === 'string' ? value : JSON.stringify(value));
switch (cmd) {
  case 'meta':
    out([pack.format, pack.version, pack.id, pack.name, pack.industry].join('\t'));
    break;
  case 'summary':
    out(pack.summary + '\n' + (pack.disclaimer || ''));
    break;
  case 'role-count':
    out(String(pack.roles.length));
    break;
  case 'role': {
    const r = role();
    out([r.id, r.name, r.agentType, r.dir, r.purpose || '', r.permissionScope || '', r.prompt].join('\t'));
    break;
  }
  case 'prompt-body': {
    const r = role();
    // 提示词名称 = Agent 类型（小写）：引擎按类型取当前生效的提示词
    out(JSON.stringify({ name: r.agentType, description: r.promptDescription || r.name, agentType: r.agentType, content: read(r.prompt) }));
    break;
  }
  case 'identity-body':
    out(JSON.stringify({ purpose: role().purpose, permissionScope: role().permissionScope }));
    break;
  case 'dataset-body': {
    const r = role();
    out(JSON.stringify({ name: r.eval.name, description: r.eval.description || '', agentType: r.agentType, casesYaml: read(r.eval.cases) }));
    break;
  }
  case 'gate-body': {
    const r = role();
    out(JSON.stringify({
      name: r.name + '-门禁', datasetId: Number(args[1]), agentId: Number(args[2]),
      scoringMethod: r.eval.scoringMethod, threshold: r.eval.threshold, minPassRate: r.eval.minPassRate,
      maxRegressed: 0, enabled: true, description: '行业包「' + pack.name + '」自带门禁'
    }));
    break;
  }
  case 'budget-body': {
    const r = role();
    out(JSON.stringify({ ruleName: r.name + '-' + r.budget.periodType + '预算', scopeType: 'AGENT', scopeId: Number(args[1]),
      periodType: r.budget.periodType, limitAmount: r.budget.limitAmount }));
    break;
  }
  case 'knowledge': {
    // 包级 knowledge：没有、或没列文档时输出空（安装时据此跳过）
    const k = pack.knowledge;
    if (!k || !Array.isArray(k.documents) || k.documents.length === 0) { out(''); break; }
    out([k.name || pack.name + '（知识库）', k.description || '', k.documents.join(',')].join('\t'));
    break;
  }
  case 'knowledge-body':
    out(JSON.stringify({ name: pack.knowledge.name || pack.name + '（知识库）', description: pack.knowledge.description || '', visibility: 'PRIVATE' }));
    break;
  case 'bundle': {
    // 把角色目录整理成 lumina-bundle：agent.json + manifest.json + skills/<name>/SKILL.md
    const r = role(), staging = args[1];
    const agent = JSON.parse(fs.readFileSync(path.join(dir, r.dir, 'agent.json'), 'utf8'));
    fs.writeFileSync(path.join(staging, 'agent.json'), JSON.stringify(agent, null, 2));
    fs.writeFileSync(path.join(staging, 'manifest.json'), JSON.stringify({ format: 'lumina-bundle', version: 1, exportedAt: new Date().toISOString(), skills: (agent.skills || []).length }, null, 2));
    const skillsSrc = path.join(dir, r.dir, 'skills');
    if (fs.existsSync(skillsSrc)) fs.cpSync(skillsSrc, path.join(staging, 'skills'), { recursive: true });
    out(String((agent.skills || []).length));
    break;
  }
  default:
    console.error('unknown pack.js command: ' + cmd);
    process.exit(2);
}
EOF
pack() { node "$WORK/pack.js" "$@"; }

# ---- HTTP -----------------------------------------------------------------------------------------
call() { # token method path [curl args...]；请求体经 stdin 或 --data-binary；输出 HTTP 状态码，响应体在 $OUT
  local token=$1 method=$2 path=$3; shift 3
  curl -s -o "$OUT" -w "%{http_code}" --max-time 120 -X "$method" "$BASE$path" \
    ${token:+-H "Authorization: Bearer $token"} "$@"
}
JWT=""
api() { call "$JWT" "$@"; }
# 一次业务调用：HTTP 200 且业务码 0 才算成功；$1=说明，失败时带着响应体退出
step() { # step <说明> <method> <path> [curl args...]
  local what=$1 method=$2 path=$3; shift 3
  local status
  status=$(api "$method" "$path" "$@")
  if [ "$status" != "200" ] || [ "$(jp errCode)" != "0" ]; then
    fail "$what: HTTP $status, code=$(jp code), errCode=$(jp errCode), msg=$(jp msg)"
  fi
}
fail() { echo "  FAIL  $1" >&2; echo "       response: $(head -c 300 "$OUT" 2>/dev/null)" >&2; exit 1; }

login() {
  JWT=$(printf '{"username":"%s","password":"%s"}' "$ADMIN_USER" "$ADMIN_PASSWORD" | call "" POST /api/v1/base/auth/login -H "Content-Type: application/json" --data-binary @- >/dev/null; jp data.token)
  [ -n "$JWT" ] || { echo "login failed: $(head -c 300 "$OUT")" >&2; exit 1; }
  TENANT=$(jp data.tenantId)
}
# 经 stdin 传值：Git Bash 把中文命令行参数传给原生程序会变成乱码（路径同理，见 winpath）
urlencode() { printf '%s' "$1" | node -e 'let d="";process.stdin.on("data",c=>d+=c).on("end",()=>process.stdout.write(encodeURIComponent(d)))'; }

state_file() { echo "$PACK_STATE_DIR/$1-tenant${TENANT}.state"; }
state_add() { printf '%s\t%s\t%s\n' "$1" "$2" "$3" >> "$STATE"; }

skill_ids() { # 当前租户的全部技能："id<TAB>name" 逐行
  step "list skills" GET "/api/v1/skills?pageNum=1&pageSize=500"
  jp 'eval:v.data.map(s => s.id + "\t" + s.name).join("\n")'
}

make_zip() { # make_zip <stagingDir> <out.zip>
  local staging=$1 zip; zip=$(winpath "$2")
  ( cd "$staging" || exit 1
    if command -v zip >/dev/null 2>&1; then zip -q -r "$zip" agent.json manifest.json skills 2>/dev/null || zip -q -r "$zip" agent.json manifest.json
    elif command -v jar >/dev/null 2>&1; then
      if [ -d skills ]; then jar cfM "$zip" agent.json manifest.json skills; else jar cfM "$zip" agent.json manifest.json; fi
    elif command -v python3 >/dev/null 2>&1 && python3 -c 'import zipfile' 2>/dev/null; then
      python3 - "$zip" <<'PY'
import os, sys, zipfile
out = sys.argv[1]
with zipfile.ZipFile(out, 'w', zipfile.ZIP_DEFLATED) as z:
    for name in ('agent.json', 'manifest.json'):
        z.write(name, name)
    for root, _, files in os.walk('skills'):
        for f in files:
            p = os.path.join(root, f)
            z.write(p, p.replace(os.sep, '/'))
PY
    else
      echo "  FAIL  打角色包需要 zip、jar 或 python3 三者之一" >&2; exit 1
    fi )
}

install_pack() { # install_pack <packDir> [--check] [--no-knowledge]
  local dir=$1; shift
  local run_check="" with_knowledge=1 flag
  for flag in "$@"; do
    case "$flag" in
      --check)        run_check=1;;
      --no-knowledge) with_knowledge="";;
      *) echo "unknown option: $flag（可用：--check、--no-knowledge）" >&2; exit 2;;
    esac
  done
  [ -f "$dir/pack.json" ] || { echo "not a pack: $dir/pack.json not found" >&2; exit 1; }
  IFS=$'\t' read -r FORMAT VERSION PACK_ID PACK_NAME PACK_INDUSTRY < <(pack "$dir" meta)
  [ "$FORMAT" = "lumina-industry-pack" ] || { echo "unknown pack format: $FORMAT" >&2; exit 1; }
  login
  STATE=$(state_file "$PACK_ID")
  mkdir -p "$PACK_STATE_DIR"
  if [ -f "$STATE" ]; then
    echo "「$PACK_NAME」在这个租户已经装过（状态文件 $STATE）——先 uninstall 再装" >&2; exit 1
  fi
  : > "$STATE"
  echo "== 安装行业包：$PACK_NAME（$PACK_INDUSTRY）"
  pack "$dir" summary
  echo
  # 包级 knowledge：建一次知识库、挂给包里的每个数字员工；--no-knowledge 或包里没带时跳过
  local knowledge_meta="" kb_id=""
  knowledge_meta=$(pack "$dir" knowledge)
  if [ -z "$with_knowledge" ]; then
    [ -n "$knowledge_meta" ] && echo "-- 跳过知识库（--no-knowledge）"
    knowledge_meta=""
  fi
  local count i
  count=$(pack "$dir" role-count)
  for ((i = 0; i < count; i++)); do
    local rid name agent_type role_dir purpose scope prompt_file
    IFS=$'\t' read -r rid name agent_type role_dir purpose scope prompt_file < <(pack "$dir" role "$i")
    echo "-- 角色 $((i + 1))/$count：$name（Agent 类型 $agent_type）"

    # 同名的生效提示词已存在：装上去会直接改掉那个类型的全部 Agent 的系统提示，不能覆盖
    step "check active prompt" GET "/api/v1/prompts/$(urlencode "$agent_type")/active"
    [ -z "$(jp data.id)" ] || fail "已存在名称为 $agent_type 的生效提示词（Prompt 管理），安装会改变同类型 Agent 的行为——先处理它再装"

    skill_ids > "$WORK/skills-before.tsv"

    # 1. 系统提示
    pack "$dir" prompt-body "$i" > "$WORK/prompt.json"
    step "create prompt" POST /api/v1/prompts -H "Content-Type: application/json" --data-binary "@$(winpath "$WORK/prompt.json")"
    local prompt_id; prompt_id=$(jp data.id)
    [ -n "$prompt_id" ] || fail "create prompt: no id"
    state_add "$i" prompt "$prompt_id"
    step "publish prompt" POST "/api/v1/prompts/$prompt_id/publish"
    echo "  提示词 #$prompt_id 已发布（名称 $agent_type）"

    # 2. 角色包：Agent 模板 + 技能
    local staging="$WORK/bundle-$i"; rm -rf "$staging"; mkdir -p "$staging"
    local skill_count; skill_count=$(pack "$dir" bundle "$i" "$staging")
    make_zip "$staging" "$WORK/bundle-$i.zip"
    step "import role bundle" POST /api/v1/agent-templates/import -F "file=@$(winpath "$WORK/bundle-$i.zip");type=application/zip"
    local template_id; template_id=$(jp data.id)
    [ -n "$template_id" ] || fail "import bundle: no id"
    state_add "$i" template "$template_id"
    echo "  角色包 #$template_id 已导入（$skill_count 个技能）"

    # 3. 实例化成 Agent
    step "instantiate agent" POST "/api/v1/agent-templates/$template_id/instantiate?name=$(urlencode "$name")"
    local agent_id; agent_id=$(jp data.agentId)
    [ -n "$agent_id" ] || fail "instantiate: no agentId"
    state_add "$i" agent "$agent_id"
    echo "  Agent #$agent_id「$(jp data.agentName)」已创建"

    # 3.5 知识库：包里带 knowledge 时建一次、挂给包里的每个数字员工。卸载时删知识库会连带文档与挂载关系；
    #     进程没启用知识库（没有向量模型）时上传文档会报错——配好 RAG_EMBEDDING_* 再装，或加 --no-knowledge
    if [ -n "$knowledge_meta" ]; then
      if [ -z "$kb_id" ]; then
        pack "$dir" knowledge-body > "$WORK/kb.json"
        step "create knowledge base" POST /api/v1/knowledge-bases -H "Content-Type: application/json" --data-binary "@$(winpath "$WORK/kb.json")"
        kb_id=$(jp data.id)
        [ -n "$kb_id" ] || fail "create knowledge base: no id"
        state_add "$i" knowledge "$kb_id"
        local kb_docs rel doc_count=0
        IFS=$'\t' read -r _ _ kb_docs <<< "$knowledge_meta"
        while IFS= read -r rel; do
          [ -n "$rel" ] || continue
          [ -f "$dir/$rel" ] || fail "knowledge document not found: $rel"
          upload_knowledge_document "$dir/$rel" "$kb_id"
          doc_count=$((doc_count + 1))
        done <<< "${kb_docs//,/$'\n'}"
        echo "  知识库 #$kb_id 已创建（$doc_count 份文档已入库）"
      fi
      step "mount knowledge base" POST "/api/v1/knowledge-bases/$kb_id/agents/$agent_id/mount"
      echo "  知识库 #$kb_id 已挂到 Agent #$agent_id"
    fi

    # 4. 身份：用途与权限范围
    if [ -n "$purpose" ] || [ -n "$scope" ]; then
      pack "$dir" identity-body "$i" > "$WORK/identity.json"
      step "set identity" PUT "/api/v1/agents/$agent_id/identity" -H "Content-Type: application/json" --data-binary "@$(winpath "$WORK/identity.json")"
      echo "  身份：$(jp data.purpose | cut -c1-40)…（权限范围：${scope:-无}）"
    fi

    # 5. 评测集 + 门禁
    pack "$dir" dataset-body "$i" > "$WORK/dataset.json"
    step "create dataset" POST /api/v1/evaluations/datasets -H "Content-Type: application/json" --data-binary "@$(winpath "$WORK/dataset.json")"
    local dataset_id; dataset_id=$(jp data.id)
    [ -n "$dataset_id" ] || fail "create dataset: no id"
    state_add "$i" dataset "$dataset_id"
    pack "$dir" gate-body "$i" "$dataset_id" "$agent_id" > "$WORK/gate.json"
    step "create gate" POST /api/v1/evaluations/gates -H "Content-Type: application/json" --data-binary "@$(winpath "$WORK/gate.json")"
    local gate_id; gate_id=$(jp data.id)
    [ -n "$gate_id" ] || fail "create gate: no id"
    state_add "$i" gate "$gate_id"
    echo "  评测集 #$dataset_id、门禁 #$gate_id 已创建"

    # 6. 预算规则
    pack "$dir" budget-body "$i" "$agent_id" > "$WORK/budget.json"
    step "create budget rule" POST /api/v1/budget/rules -H "Content-Type: application/json" --data-binary "@$(winpath "$WORK/budget.json")"
    local rule_id; rule_id=$(jp data.id)
    [ -n "$rule_id" ] || fail "create budget rule: no id"
    state_add "$i" budget "$rule_id"
    echo "  预算规则 #$rule_id 已创建"

    # 7. 这次导入新建的技能记下来（已存在的同名技能不归这个包管，卸载时不删）
    skill_ids > "$WORK/skills-after.tsv"
    local created
    created=$(comm -13 <(cut -f2 "$WORK/skills-before.tsv" | sort) <(cut -f2 "$WORK/skills-after.tsv" | sort))
    while IFS= read -r skill_name; do
      [ -n "$skill_name" ] || continue
      local skill_id; skill_id=$(awk -F'\t' -v n="$skill_name" '$2 == n { print $1; exit }' "$WORK/skills-after.tsv")
      [ -n "$skill_id" ] && state_add "$i" skill "$skill_id"
    done <<< "$created"
    echo "  技能：$(printf '%s' "$created" | tr '\n' ' ')"
  done
  echo "已安装：$PACK_NAME（状态文件 $STATE）"
  [ -n "$run_check" ] || return 0
  local g
  for ((i = 0; i < count; i++)); do
    g=$(awk -F'\t' -v r="$i" '$1 == r && $2 == "gate" { print $3 }' "$STATE" | tail -1)
    run_gate "$g" "$i"
  done
}

upload_knowledge_document() { # upload_knowledge_document <file> <kbId> —— 上传并等到入库完成
  local file=$1 kb=$2 uuid status="" tries=0
  step "upload knowledge document ($(basename "$file"))" POST /api/v1/knowledge/documents \
    -F "file=@$(winpath "$file");filename=$(basename "$file")" -F "kbId=$kb"
  uuid=$(jp data)
  [ -n "$uuid" ] || fail "upload knowledge document: no uuid"
  # 同步入库（没有 RocketMQ 时）返回时已经是已完成；异步入库要等消费者处理完
  while [ "$tries" -lt 60 ]; do
    step "document status" GET "/api/v1/knowledge/documents/$uuid/status"
    status=$(jp data.status)
    [ "$status" != "0" ] && break
    sleep 2; tries=$((tries + 1))
  done
  [ "$status" = "1" ] || fail "knowledge document $(basename "$file") did not finish indexing (status=${status:-unknown})"
}

run_gate() { # run_gate <gateId> <roleIndex>
  echo "-- 评测门禁 #$1（真实模型逐条执行评测集）"
  local status
  # 每条用例一次模型调用：给足时间（call 默认 120 秒）
  status=$(api POST "/api/v1/evaluations/gates/$1/check" --max-time 900)
  [ "$status" = "200" ] && [ "$(jp errCode)" = "0" ] || fail "check gate #$1: HTTP $status, $(jp msg)"
  echo "  结论 $(jp data.verdict)：通过 $(jp data.passedCases)/$(jp data.totalCases)，通过率 $(jp data.passRate)"
  jp 'eval:v.data.reasons.join("；")' | sed 's/^/  /'
  state_add "$2" run "$(jp data.runId)"
}

uninstall_pack() { # uninstall_pack <packDir>
  local dir=$1
  [ -f "$dir/pack.json" ] || { echo "not a pack: $dir/pack.json not found" >&2; exit 1; }
  IFS=$'\t' read -r FORMAT VERSION PACK_ID PACK_NAME PACK_INDUSTRY < <(pack "$dir" meta)
  login
  STATE=$(state_file "$PACK_ID")
  if [ ! -f "$STATE" ]; then
    echo "「$PACK_NAME」在这个租户没有安装记录（$STATE）"; return 0
  fi
  echo "== 卸载行业包：$PACK_NAME"
  REMOVED=0
  # 先删引用方（门禁 / 预算规则引用评测集、把评测记录当基线——留着它们，评测记录删不掉），再按安装的逆序删其余
  # （后面的资源引用前面的：Agent 引用模板）
  local _ kind id
  while IFS=$'\t' read -r _ kind id; do
    case "$kind" in gate|budget) remove_resource "$kind" "$id";; esac
  done < <(tac "$STATE" | tr -d '\r')
  while IFS=$'\t' read -r _ kind id; do
    case "$kind" in gate|budget) continue;; esac
    remove_resource "$kind" "$id"
  done < <(tac "$STATE" | tr -d '\r')
  rm -f "$STATE"
  echo "已卸载：$PACK_NAME（删除 $REMOVED 项，明细见上）"
}

remove_resource() { # remove_resource <kind> <id> —— 删一项；成功返回 0
  local kind=$1 id=$2 path status
  case "$kind" in
    budget)   path="/api/v1/budget/rules/$id";;
    gate)     path="/api/v1/evaluations/gates/$id";;
    dataset)  path="/api/v1/evaluations/datasets/$id";;
    run)      path="/api/v1/evaluations/runs/$id";;
    agent)    path="/api/v1/agents/$id";;
    knowledge) path="/api/v1/knowledge-bases/$id";;
    template) path="/api/v1/agent-templates/$id";;
    prompt)   path="/api/v1/prompts/$id";;
    skill)    path="/api/v1/skills/$id";;
    *)        echo "  SKIP  未知资源 $kind#$id"; return 1;;
  esac
  status=$(api DELETE "$path")
  if [ "$status" = "200" ] && [ "$(jp errCode)" = "0" ]; then
    REMOVED=$((REMOVED + 1)); echo "  已删除 $kind #$id"
    return 0
  fi
  echo "  FAIL  删除 $kind #$id: HTTP $status, $(jp msg)"
  return 1
}

list_packs() {
  local d
  printf '%-26s %-12s %-28s %s\n' "ID" "行业" "名称" "状态"
  for d in "$ROOT"/packs/*/; do
    [ -f "$d/pack.json" ] || continue
    local meta id name industry mark="未安装"
    meta=$(pack "$d" meta) || continue
    IFS=$'\t' read -r _ _ id name industry <<< "$meta"
    # 没登录就看不到租户：按状态文件名粗判（任意租户装过就算已安装）
    if ls "$PACK_STATE_DIR"/"$id"-tenant*.state >/dev/null 2>&1; then mark="已安装"; fi
    printf '%-26s %-12s %-28s %s\n' "$id" "$industry" "$name" "$mark"
  done
}

check_pack() { # check_pack <packDir>
  local dir=$1
  IFS=$'\t' read -r FORMAT VERSION PACK_ID PACK_NAME PACK_INDUSTRY < <(pack "$dir" meta)
  login
  STATE=$(state_file "$PACK_ID")
  [ -f "$STATE" ] || { echo "「$PACK_NAME」未安装" >&2; exit 1; }
  local i g
  for ((i = 0; ; i++)); do
    g=$(awk -F'\t' -v r="$i" '$1 == r && $2 == "gate" { print $3 }' "$STATE" | tail -1)
    [ -n "$g" ] || break
    run_gate "$g" "$i"
  done
}

cmd=${1:-list}; shift || true
case "$cmd" in
  install)   install_pack "$@";;
  uninstall) uninstall_pack "$@";;
  list)      list_packs;;
  check)     check_pack "$@";;
  *) echo "usage: pack.sh install <pack-dir> [--check] [--no-knowledge] | uninstall <pack-dir> | check <pack-dir> | list" >&2; exit 2;;
esac
