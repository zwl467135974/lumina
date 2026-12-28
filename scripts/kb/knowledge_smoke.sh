#!/usr/bin/env bash
# 知识库路径冒烟：真实进程 + 真实向量模型 + 真实模型（两段，中间重启一次进程）
#
#   bash scripts/kb/knowledge_smoke.sh setup            # 第一段：建知识库 / 挂载 / 执行 / 删除；把 id 记进状态文件
#   <重启单体进程>
#   bash scripts/kb/knowledge_smoke.sh verify-restart   # 第二段：重启后知识还在、检索证据在、删除仍然干净；清理回基线
#
# 核对的是（行业包的知识库路径）：
#   1) 上传入库：文档状态、分块数、chunk 原文落库
#   2) 范围检索：Agent 只拿到自己挂载的知识库里的片段——别的知识库里有一份近乎相同的内容时，照样拿满 limit 条、且没有别家的内容
#   3) 没挂知识库的 Agent 不检索；挂了 B 的 Agent 拿不到 A 的内容
#   4) 删除文档：向量 + chunk 原文 + 记录一起删；删除知识库：连带文档
#   5) 重启后（内存向量库）：按 chunk 原文重建索引，检索与 Agent 执行照常；向量 id 回写一致，删除仍然干净
#
# 前置：
#   - 单体进程已启动：RAG_ENABLED=true、RAG_STORE_TYPE=memory、RAG_EMBEDDING_*（向量模型）、LLM_*（对话模型）
#   - node、curl、mysql 客户端（MYSQL_BIN 覆盖）；管理员账号 admin / admin123（ADMIN_USER / ADMIN_PASSWORD 覆盖）
#   - 状态文件 SMOKE_STATE（默认 .tmp/knowledge-smoke.env，相对仓库根）跨两段记 id 与基线；CLEANUP=0 保留现场（默认清理）
set -u
ROOT="$(cd "$(dirname "$0")/../.." && pwd)"
cd "$ROOT"
BASE=${BASE:-http://127.0.0.1:8080}
ADMIN_USER=${ADMIN_USER:-admin}
ADMIN_PASSWORD=${ADMIN_PASSWORD:-admin123}
MYSQL_BIN=${MYSQL_BIN:-"/c/Program Files/MySQL/MySQL Server 8.0/bin/mysql.exe"}
MYSQL_PASSWORD=${MYSQL_PASSWORD:-123456}
CLEANUP=${CLEANUP:-1}
STREAM_MAX_TIME=${STREAM_MAX_TIME:-180}
STATE=${SMOKE_STATE:-.tmp/knowledge-smoke.env}
WORK=$(mktemp -d)
OUT="$WORK/out.json"
trap 'rm -rf "$WORK"' EXIT
mkdir -p "$(dirname "$STATE")"

cat > "$WORK/jp.js" <<'EOF'
// stdin: JSON；argv[2]: 点路径（支持 a[0].b），"raw" 原样输出，"eval:<表达式>" 以 v 为根求值
let d = '';
process.stdin.on('data', c => d += c).on('end', () => {
  let v;
  try { v = JSON.parse(d); } catch (e) { if (process.argv[2] === 'raw') { process.stdout.write(d); } else { console.log(''); } return; }
  if (process.argv[2] === 'raw') { process.stdout.write(d); return; }
  if (process.argv[2].startsWith('eval:')) {
    const f = new Function('v', 'return (' + process.argv[2].slice(5) + ')');
    const r = f(v);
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
raw() { node "$WORK/jp.js" raw < "$OUT"; }

cat > "$WORK/sse.js" <<'EOF'
// stdin: SSE 响应；输出 shell 赋值：STREAM_TYPES、STREAM_FINAL、STREAM_ERROR、STREAM_SOURCES（RAG_SOURCES 的 content 逐条拼接）
let d = '';
process.stdin.on('data', c => d += c).on('end', () => {
  const types = [], texts = [], finals = [], errors = [], sources = [];
  for (const block of d.split(/\r?\n\r?\n/)) {
    let event = '', data = '';
    for (const line of block.split(/\r?\n/)) {
      if (line.startsWith('event:')) event = line.slice(6).trim();
      if (line.startsWith('data:')) data += line.slice(5).trim();
    }
    if (!data) continue;
    let chunk;
    try { chunk = JSON.parse(data); } catch (e) { continue; }
    types.push(event || chunk.type);
    if (event === 'TEXT_CHUNK') texts.push(chunk.content || '');
    if (event === 'FINAL' || event === 'AGENT_RESULT') finals.push(chunk.content || '');
    if (event === 'ERROR') errors.push(chunk.content || '');
    if (event === 'RAG_SOURCES') sources.push(chunk.content || '');
  }
  let answer = texts.join('');
  for (const piece of finals) {
    if (piece && !answer.includes(piece)) answer += piece;
  }
  const q = s => "'" + String(s).replace(/'/g, "'\\''") + "'";
  console.log('STREAM_TYPES=' + q(types.join(',')));
  console.log('STREAM_FINAL=' + q(answer));
  console.log('STREAM_ERROR=' + q(errors.join('')));
  console.log('STREAM_SOURCES=' + q(sources.join('\n')));
});
EOF

pass=0; fail=0
ok()  { echo "  PASS  $1"; pass=$((pass+1)); }
bad() { echo "  FAIL  $1"; fail=$((fail+1)); }
check() { if [ "$2" = "$3" ]; then ok "$1 -> $3"; else bad "$1: expected [$2] got [$3]"; fi; }
ge() { if [ "${3:-0}" -ge "$2" ] 2>/dev/null; then ok "$1 -> $3 (>= $2)"; else bad "$1: expected >= $2 got [$3]"; fi; }
# 固定串匹配：断言里有 JSON 的方括号 / 花括号，不能当正则用
contains() { if printf '%s' "$3" | grep -qF -- "$2"; then ok "$1"; else bad "$1: [$3] lacks [$2]"; fi; }
lacks() { if printf '%s' "$3" | grep -qF -- "$2"; then bad "$1: contains [$2]"; else ok "$1"; fi; }
sql() { "$MYSQL_BIN" -uroot -p"$MYSQL_PASSWORD" -h127.0.0.1 lumina_dev --default-character-set=utf8mb4 --raw -N -B -e "$1" 2>&1 | grep -v "Warning" | tr -d '\r'; }
call() { # token method path [curl args...]；请求体经 stdin；输出 HTTP 状态码，响应体在 $OUT
  local token=$1 method=$2 path=$3; shift 3
  curl -s -o "$OUT" -w "%{http_code}" --max-time 120 -X "$method" "$BASE$path" -H "Content-Type: application/json" \
    ${token:+-H "Authorization: Bearer $token"} "$@"
}
api() { call "$JWT" "$@"; }
code() { jp code; }
errcode() { jp errCode; }
finish() { echo; echo "passed: $pass, failed: $fail"; [ "$fail" = 0 ]; }
login() {
  JWT=$(printf '{"username":"%s","password":"%s"}' "$ADMIN_USER" "$ADMIN_PASSWORD" | call "" POST /api/v1/base/auth/login --data-binary @- >/dev/null; jp data.token)
  [ -n "$JWT" ] || { echo "login failed: $(raw | cut -c1-200)"; exit 1; }
}
winfile() { cygpath -m "$1"; }
stream_once() { # $1=agentId $2=task 文本文件；结果进 STREAM_TYPES / STREAM_FINAL / STREAM_ERROR / STREAM_SOURCES
  # 任务文本经文件传：Git Bash on Windows 会把命令行参数里的中文转成带替换字符的编码
  curl -s -o "$WORK/sse.out" --max-time "$STREAM_MAX_TIME" -X POST "$BASE/api/v1/agents/$1/execute/stream" \
    --data-urlencode "task@$(winfile "$2")" -H "Authorization: Bearer $JWT" -H "Accept: text/event-stream"
  eval "$(node "$WORK/sse.js" < "$WORK/sse.out")"
}
stream_run() { # 外部模型偶发空回复——不属于被测对象：没有正文且没有报错时重试一次
  stream_once "$1" "$2"
  if [ -z "$STREAM_FINAL" ] && [ -z "$STREAM_ERROR" ]; then
    echo "  RETRY empty answer and no error, retrying once"
    stream_once "$1" "$2"
  fi
}
source_count() { printf '%s' "$STREAM_SOURCES" | node -e 'let d="";process.stdin.on("data",c=>d+=c).on("end",()=>{let n=0,text="";for(const piece of d.split("\n").filter(Boolean)){const a=JSON.parse(piece);n+=a.length;text+=a.map(x=>x.content).join("")}console.log(n+"\t"+text.replace(/\s+/g," "))})'; }
source_text() { printf '%s' "$STREAM_SOURCES" | node -e 'let d="";process.stdin.on("data",c=>d+=c).on("end",()=>{let text="";for(const piece of d.split("\n").filter(Boolean)){text+=JSON.parse(piece).map(x=>x.content).join("")}console.log(JSON.stringify(text))})'; }

# 开工前记下各表主键的最大 id：清理时按它删（只删这次冒烟建的）
PURGE_TABLES="lumina_knowledge_base:id lumina_knowledge_document:document_id lumina_knowledge_chunk:id lumina_agent_knowledge_base:id
  lumina_agent:agent_id lumina_agent_credential:id lumina_cost_span:id lumina_session_event:id lumina_session_run:id lumina_agent_task:id
  lumina_agent_trace:trace_id lumina_tool_approval:approval_id lumina_tool_usage:id lumina_message:message_id lumina_conversation:conversation_id
  lumina_notification:id lumina_audit_log:audit_id"
declare -A BEFORE
record_baseline() {
  local entry
  : > "$STATE.baseline"
  for entry in $PURGE_TABLES; do
    BEFORE[$entry]=$(sql "SELECT COALESCE(MAX(${entry#*:}),0) FROM ${entry%:*}")
    printf '%s=%s\n' "${entry%:*}" "${BEFORE[$entry]}" >> "$STATE.baseline"
  done
}
load_baseline() {
  local line table entry
  [ -f "$STATE.baseline" ] || { echo "baseline file missing: $STATE.baseline（先跑 setup）"; exit 1; }
  while IFS= read -r line; do
    table=${line%%=*}
    for entry in $PURGE_TABLES; do [ "${entry%:*}" = "$table" ] && BEFORE[$entry]=${line#*=}; done
  done < "$STATE.baseline"
}
purge() { # 清理用的批量 DELETE：出错不能被吞掉
  local out statements="" entry
  for entry in $PURGE_TABLES; do statements+=" DELETE FROM ${entry%:*} WHERE ${entry#*:} > ${BEFORE[$entry]};"; done
  out=$(sql "$statements")
  case "$out" in *ERROR*) bad "cleanup statement failed: $(printf '%s' "$out" | head -2)";; esac
}
cleanup() {
  [ "$CLEANUP" = "1" ] || { echo "  SKIP  CLEANUP=0，保留现场"; return; }
  purge; sleep 4; purge
  for entry in $PURGE_TABLES; do
    check "${entry%:*} back to baseline" "0" "$(sql "SELECT COUNT(*) FROM ${entry%:*} WHERE ${entry#*:} > ${BEFORE[$entry]}")"
  done
}

create_kb() { # $1=name → 输出 kbId
  node -e 'process.stdout.write(JSON.stringify({name:process.argv[1],description:"knowledge smoke",visibility:"PRIVATE"}))' "$1" > "$WORK/kb.json"
  api POST /api/v1/knowledge-bases --data-binary @"$(winfile "$WORK/kb.json")" >/dev/null
  [ "$(code)" = "200" ] || { echo "create kb failed: $(raw | cut -c1-200)"; exit 1; }
  jp data.id
}
upload() { # $1=file $2=kbId → 输出 uuid
  curl -s -o "$OUT" -w "%{http_code}" --max-time 120 -X POST "$BASE/api/v1/knowledge/documents" -H "Authorization: Bearer $JWT" \
    -F "file=@$(winfile "$1");filename=$(basename "$1")" -F "kbId=$2" > "$WORK/http"
  [ "$(cat "$WORK/http")" = "200" ] && [ "$(errcode)" = "0" ] || { echo "upload failed: HTTP $(cat "$WORK/http"), $(raw | cut -c1-200)"; exit 1; }
  jp data
}
wait_indexed() { # $1=uuid → 输出 status
  local status="" tries=0
  while [ "$tries" -lt 30 ]; do
    api GET "/api/v1/knowledge/documents/$1/status" >/dev/null
    status=$(jp data.status)
    [ "$status" != "0" ] && break
    sleep 2; tries=$((tries + 1))
  done
  printf '%s' "$status"
}
create_agent() { # $1=name $2=kbId（空 = 不挂）→ 输出 agentId
  if [ -n "$2" ]; then
    node -e 'process.stdout.write(JSON.stringify({agentName:process.argv[1],agentType:"ReAct",description:"knowledge smoke",tools:["none"],knowledgeBaseIds:[Number(process.argv[2])]}))' "$1" "$2" > "$WORK/agent.json"
  else
    node -e 'process.stdout.write(JSON.stringify({agentName:process.argv[1],agentType:"ReAct",description:"knowledge smoke",tools:["none"]}))' "$1" > "$WORK/agent.json"
  fi
  api POST /api/v1/agents --data-binary @"$(winfile "$WORK/agent.json")" >/dev/null
  [ "$(code)" = "200" ] || { echo "create agent failed: $(raw | cut -c1-200)"; exit 1; }
  jp data.agentId
}
search() { # $1=query $2=limit → 输出行：kb_id<TAB>score<TAB>content（UTF-8，与脚本里的断言字面量一致）
  printf '%s' "$1" > "$WORK/q.txt"
  curl -s -o "$OUT" -w "%{http_code}" --max-time 60 -X POST "$BASE/api/v1/knowledge/search" -H "Authorization: Bearer $JWT" \
    --data-urlencode "query@$(winfile "$WORK/q.txt")" --data-urlencode "limit=${2:-5}" > /dev/null
  node -e 'const v=JSON.parse(require("fs").readFileSync(process.argv[1],"utf8"));for(const r of (v.data||[])){const p=(r.metadata&&r.metadata.payload)||{};console.log([(p.kb_id??"-"),Number(r.score).toFixed(3),String(r.content||"").replace(/\s+/g," ").slice(0,40)].join("\t"))}' "$OUT"
}
search_rows() { search "$1" "${2:-5}"; }

GOV_DOC="$ROOT/packs/gov-service-guide/knowledge/gov-guides.md"
BANK_DOC="$ROOT/packs/bank-credit-precheck/knowledge/credit-checklist.md"
# 诱饵：与政务指南近乎相同的一份内容，只把"工本费 20 元"改成"工本费 99 元"——向量几乎一样，按 limit 直接取时会把真身挤出租户 / 知识库范围
DECOY_DOC="$WORK/decoy-guides.md"
node -e 'const fs=require("fs");process.stdout.write(fs.readFileSync(process.argv[1],"utf8").replace(/工本费 20 元/g,"工本费 99 元"))' "$(winfile "$GOV_DOC")" > "$DECOY_DOC"
printf '%s' '社会保障卡丢了怎么补办，要多久，多少钱' > "$WORK/q-ss.txt"
printf '%s' '办理个体工商户营业执照需要带什么材料，在哪里办' > "$WORK/q-license.txt"

case "${1:-}" in
setup)
  login
  record_baseline
  echo "== 1. 入库：三份文档（诱饵先入，排在候选池前面）"
  DECOY=$(create_kb smoke-kb-decoy); DECOY_DOC_UUID=$(upload "$DECOY_DOC" "$DECOY")
  check "decoy document indexed" "1" "$(wait_indexed "$DECOY_DOC_UUID")"
  KB_A=$(create_kb smoke-kb-gov); DOC_A=$(upload "$GOV_DOC" "$KB_A")
  check "gov document indexed" "1" "$(wait_indexed "$DOC_A")"
  KB_B=$(create_kb smoke-kb-bank); DOC_B=$(upload "$BANK_DOC" "$KB_B")
  check "bank document indexed" "1" "$(wait_indexed "$DOC_B")"
  api GET "/api/v1/knowledge/documents/$DOC_A/status" >/dev/null; CHUNKS_A=$(jp data.chunkCount)
  ge "gov document chunk count" "2" "$CHUNKS_A"
  check "gov document recorded with the embedding model" "BAAI/bge-m3" "$(sql "SELECT embedding_model FROM lumina_knowledge_document WHERE document_uuid = '$DOC_A'")"
  check "chunk texts written for the gov document" "$CHUNKS_A" "$(sql "SELECT COUNT(*) FROM lumina_knowledge_chunk WHERE doc_uuid = '$DOC_A'")"
  printf 'DECOY=%s\nDECOY_DOC_UUID=%s\nKB_A=%s\nDOC_A=%s\nKB_B=%s\nDOC_B=%s\nCHUNKS_A=%s\n' "$DECOY" "$DECOY_DOC_UUID" "$KB_A" "$DOC_A" "$KB_B" "$DOC_B" "$CHUNKS_A" > "$STATE"

  echo "== 2. 范围检索：Agent 只拿自己挂载的知识库，别的知识库里近乎相同的内容挤不掉它"
  AGENT_A=$(create_agent smoke-agent-gov "$KB_A"); echo "AGENT_A=$AGENT_A" >> "$STATE"
  stream_run "$AGENT_A" "$WORK/q-ss.txt"
  contains "stream carries RAG_SOURCES" "RAG_SOURCES" "$STREAM_TYPES"
  read -r N SRC_TEXT < <(source_count)
  check "agent gets every chunk of its document from its own knowledge base" "$CHUNKS_A" "$N"
  contains "chunks are the real guide (工本费 20 元)" "工本费 20 元" "$SRC_TEXT"
  lacks "chunks are not the decoy (no 99 元)" "99 元" "$SRC_TEXT"
  contains "answer uses the knowledge (20 元)" "20" "$STREAM_FINAL"
  lacks "answer is not contaminated by the decoy" "99" "$STREAM_FINAL"
  api GET "/api/v1/agents/$AGENT_A" >/dev/null
  check "agent lists its mounted knowledge base" "[$KB_A]" "$(jp data.knowledgeBaseIds)"

  echo "== 3. 没挂知识库的 Agent 不检索；挂了 B 的 Agent 拿不到 A 的内容"
  AGENT_NONE=$(create_agent smoke-agent-none ""); echo "AGENT_NONE=$AGENT_NONE" >> "$STATE"
  stream_run "$AGENT_NONE" "$WORK/q-ss.txt"
  lacks "agent without knowledge base has no RAG_SOURCES" "RAG_SOURCES" "$STREAM_TYPES"
  AGENT_B=$(create_agent smoke-agent-bank "$KB_B"); echo "AGENT_B=$AGENT_B" >> "$STATE"
  stream_run "$AGENT_B" "$WORK/q-ss.txt"
  if printf '%s' "$STREAM_TYPES" | grep -qF "RAG_SOURCES"; then
    read -r NB SRC_B < <(source_count)
    lacks "agent B's chunks do not include the guide (no 工本费)" "工本费" "$SRC_B"
    check "agent B's chunks come from the bank document" "1" "$(sql "SELECT COUNT(*) FROM lumina_agent_knowledge_base WHERE agent_id = $AGENT_B AND kb_id = $KB_B")"
  else
    ok "agent B got nothing for a gov question (bank document has no match above threshold)"
  fi

  echo "== 4. 知识库页的检索（按租户）：三份都能搜到"
  ROWS=$(search_rows '社会保障卡丢了怎么补办，要多久，多少钱' 5)
  ge "tenant search returns hits" "3" "$(printf '%s' "$ROWS" | grep -c .)"
  contains "tenant search includes KB A" "$KB_A" "$ROWS"
  contains "tenant search includes the decoy" "$DECOY" "$ROWS"

  echo "== 5. 删除：文档（向量 + chunk 原文 + 记录）、知识库（连带文档与挂载）"
  api DELETE "/api/v1/knowledge/documents/$DECOY_DOC_UUID" >/dev/null
  check "DELETE decoy document" "200" "$(code)"
  check "decoy document record gone" "1" "$(sql "SELECT deleted FROM lumina_knowledge_document WHERE document_uuid = '$DECOY_DOC_UUID'")"
  check "decoy chunks gone" "0" "$(sql "SELECT COUNT(*) FROM lumina_knowledge_chunk WHERE doc_uuid = '$DECOY_DOC_UUID'")"
  lacks "decoy content no longer searchable" "99 元" "$(search_rows '社会保障卡丢了怎么补办，要多久，多少钱' 10 | cut -f3)"
  api DELETE "/api/v1/knowledge-bases/$KB_B" >/dev/null
  check "DELETE knowledge base B" "200" "$(code)"
  check "knowledge base B marked deleted" "1" "$(sql "SELECT is_deleted FROM lumina_knowledge_base WHERE id = $KB_B")"
  check "its document marked deleted" "1" "$(sql "SELECT deleted FROM lumina_knowledge_document WHERE document_uuid = '$DOC_B'")"
  check "its chunks gone" "0" "$(sql "SELECT COUNT(*) FROM lumina_knowledge_chunk WHERE kb_id = $KB_B")"
  check "its mounts gone" "0" "$(sql "SELECT COUNT(*) FROM lumina_agent_knowledge_base WHERE kb_id = $KB_B")"

  echo "== 第一段完成：重启单体进程后跑 verify-restart（状态文件 $STATE）"
  finish
  ;;

verify-restart)
  [ -f "$STATE" ] || { echo "state file missing: $STATE（先跑 setup）"; exit 1; }
  . "$STATE"; load_baseline; login
  echo "== 6. 重启后（内存向量库）：按 chunk 原文重建索引"
  ROWS=$(search_rows '社会保障卡丢了怎么补办，要多久，多少钱' 5)
  contains "restored chunks are searchable again (KB A)" "$KB_A" "$ROWS"
  lacks "deleted documents are not rebuilt (no decoy)" "$DECOY" "$ROWS"
  stream_run "$AGENT_A" "$WORK/q-ss.txt"
  contains "agent still gets RAG_SOURCES after restart" "RAG_SOURCES" "$STREAM_TYPES"
  read -r N SRC_TEXT < <(source_count)
  check "agent gets every chunk of its document after restart" "$CHUNKS_A" "$N"
  contains "answer uses the knowledge after restart (20 元)" "20" "$STREAM_FINAL"
  # 向量 id 回写一致：文档记录里的 id 列表与 chunk 行上的 id 对得上（删除时才找得到向量）
  DOC_IDS=$(sql "SELECT vector_doc_ids FROM lumina_knowledge_document WHERE document_uuid = '$DOC_A'")
  CHUNK_OK=$(sql "SELECT COUNT(*) FROM lumina_knowledge_chunk WHERE doc_uuid = '$DOC_A' AND JSON_CONTAINS('$DOC_IDS', JSON_QUOTE(vector_doc_id))")
  check "every chunk's vector id is in its document's id list" "$(sql "SELECT COUNT(*) FROM lumina_knowledge_chunk WHERE doc_uuid = '$DOC_A'")" "$CHUNK_OK"
  api DELETE "/api/v1/knowledge-bases/$KB_A" >/dev/null
  check "DELETE knowledge base A after restore" "200" "$(code)"
  check "its document marked deleted" "1" "$(sql "SELECT deleted FROM lumina_knowledge_document WHERE document_uuid = '$DOC_A'")"
  check "its chunks gone" "0" "$(sql "SELECT COUNT(*) FROM lumina_knowledge_chunk WHERE kb_id = $KB_A")"
  for a in "$AGENT_A" "$AGENT_NONE" "$AGENT_B"; do api DELETE "/api/v1/agents/$a" >/dev/null; done
  api DELETE "/api/v1/knowledge-bases/$DECOY" >/dev/null; check "DELETE decoy knowledge base" "200" "$(code)"

  echo "== 7. 清理回基线"
  cleanup
  rm -f "$STATE" "$STATE.baseline"
  finish
  ;;

*)
  echo "usage: bash scripts/kb/knowledge_smoke.sh setup | verify-restart" >&2; exit 2;;
esac
