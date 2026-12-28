#!/usr/bin/env bash
# 评测记录的"测的是哪套配置"与删除语义 冒烟：真实进程 + 真实模型
#
#   bash scripts/eval/run_lifecycle_smoke.sh
#     1) 同步评测：运行记录写下当时生效的模型（Agent 继承全局 → 全局默认模型）与提示词（请求没指定 → 该类型当前生效的）
#     2) 请求里指定了提示词：照请求记
#     3) 异步评测的占位行（插入时）就带着模型与提示词
#     4) 门禁检查产生的评测记录同样带；被门禁当作基线的记录不能删（409 + 原因）；被门禁引用的数据集不能删
#     5) 删门禁 → 结论一并删；之后记录、数据集都能删，数据集连带它剩下的记录
#     6) 清理回基线
#
# 前置：
#   - 单体进程已启动，并且配置了可用的模型（LLM_TYPE / LLM_API_KEY / LLM_BASE_URL / LLM_MODEL）
#   - node、curl、mysql 客户端（MYSQL_BIN 覆盖）；管理员账号 admin / admin123（ADMIN_USER / ADMIN_PASSWORD 覆盖）
#   - CLEANUP=0 保留现场（默认清理）：脚本自己建的 Agent、评测集、记录、门禁按开工前记下的最大 id 清掉
set -u
BASE=${BASE:-http://127.0.0.1:8080}
ADMIN_USER=${ADMIN_USER:-admin}
ADMIN_PASSWORD=${ADMIN_PASSWORD:-admin123}
MYSQL_BIN=${MYSQL_BIN:-"/c/Program Files/MySQL/MySQL Server 8.0/bin/mysql.exe"}
MYSQL_PASSWORD=${MYSQL_PASSWORD:-123456}
CLEANUP=${CLEANUP:-1}
WORK=$(mktemp -d)
OUT="$WORK/out.json"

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
// stdin: SSE 响应；输出 shell 赋值：STREAM_TYPES（事件类型序列）、STREAM_FINAL（终态正文）、STREAM_ERROR（错误正文）
let d = '';
process.stdin.on('data', c => d += c).on('end', () => {
  const types = [], texts = [], finals = [], errors = [];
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
  }
  let answer = texts.join('');
  for (const piece of finals) {
    if (piece && !answer.includes(piece)) answer += piece;
  }
  const q = s => "'" + String(s).replace(/'/g, "'\\''") + "'";
  console.log('STREAM_TYPES=' + q(types.join(',')));
  console.log('STREAM_FINAL=' + q(answer));
  console.log('STREAM_ERROR=' + q(errors.join('')));
});
EOF

pass=0; fail=0
ok()  { echo "  PASS  $1"; pass=$((pass+1)); }
bad() { echo "  FAIL  $1"; fail=$((fail+1)); }
check() { if [ "$2" = "$3" ]; then ok "$1 -> $3"; else bad "$1: expected [$2] got [$3]"; fi; }
# 固定串匹配：断言里有 JSON 的方括号 / 花括号，不能当正则用
contains() { if printf '%s' "$3" | grep -qF -- "$2"; then ok "$1"; else bad "$1: [$3] lacks [$2]"; fi; }
lacks() { if printf '%s' "$3" | grep -qF -- "$2"; then bad "$1: contains [$2]"; else ok "$1"; fi; }
nonempty() { if [ -n "$2" ]; then ok "$1 -> $(printf '%s' "$2" | cut -c1-70)…"; else bad "$1: empty"; fi; }
empty() { if [ -z "$2" ]; then ok "$1"; else bad "$1: expected empty got [$2]"; fi; }
ge() { if [ "${3:-0}" -ge "$2" ] 2>/dev/null; then ok "$1 -> $3 (>= $2)"; else bad "$1: expected >= $2 got [$3]"; fi; }
sql() { "$MYSQL_BIN" -uroot -p"$MYSQL_PASSWORD" -h127.0.0.1 lumina_dev --default-character-set=utf8mb4 --raw -N -B -e "$1" 2>&1 | grep -v "Warning" | tr -d '\r'; }
call() { # token method path [curl args...]；请求体经 stdin；输出 HTTP 状态码，响应体在 $OUT
  local token=$1 method=$2 path=$3; shift 3
  curl -s -o "$OUT" -w "%{http_code}" -X "$method" "$BASE$path" -H "Content-Type: application/json" \
    ${token:+-H "Authorization: Bearer $token"} "$@"
}
api() { call "$JWT" "$@"; }
code() { jp code; }
finish() { echo; echo "passed: $pass, failed: $fail"; [ "$fail" = 0 ]; }
login() {
  JWT=$(printf '{"username":"%s","password":"%s"}' "$ADMIN_USER" "$ADMIN_PASSWORD" | call "" POST /api/v1/base/auth/login --data-binary @- >/dev/null; jp data.token)
  [ -n "$JWT" ] || { echo "login failed: $(raw | cut -c1-200)"; exit 1; }
}
log_mark() { if [ -n "$APP_LOG" ]; then wc -l < "$APP_LOG"; else echo 0; fi; }
log_since() { # $1=mark $2=pattern；mark 之后的新日志里匹配的行数
  if [ -n "$APP_LOG" ]; then tail -n +"$(( $1 + 1 ))" "$APP_LOG" | grep -c -- "$2"; else echo ""; fi; }
stream_once() { # $1=agentId $2=task 文本文件；结果进 STREAM_TYPES / STREAM_FINAL / STREAM_ERROR
  # 任务文本经文件传：Git Bash on Windows 会把命令行参数里的中文转成带替换字符的编码
  TASK_FILE=$(cygpath -m "$2")
  curl -s -o "$WORK/sse.out" --max-time "$STREAM_MAX_TIME" -X POST "$BASE/api/v1/agents/$1/execute/stream" \
    --data-urlencode "task@$TASK_FILE" -H "Authorization: Bearer $JWT" -H "Accept: text/event-stream"
  eval "$(node "$WORK/sse.js" < "$WORK/sse.out")"
}
stream_run() { # 外部模型偶发空回复（推理撑满输出上限、正文为空）——不属于被测对象：没有正文且没有报错时重试一次
  stream_once "$1" "$2"
  if [ -z "$STREAM_FINAL" ] && [ -z "$STREAM_ERROR" ]; then
    echo "  RETRY empty answer and no error, retrying once"
    stream_once "$1" "$2"
  fi
}
create_agent() { # stdin: 请求体；输出 agentId
  api POST /api/v1/agents --data-binary @- >/dev/null
  [ "$(code)" = "200" ] || { echo "create agent failed: $(raw | cut -c1-200)"; exit 1; }
  jp data.agentId
}
winfile() { cygpath -m "$1"; }

# 开工前记下各表主键的最大 id：清理时按它删（只删这次冒烟建的；评测集是逻辑删除，这里物理清掉）
PURGE_TABLES="lumina_agent_credential:id lumina_agent_knowledge_base:id lumina_cost_span:id lumina_agent:agent_id
  lumina_session_event:id lumina_session_run:id lumina_agent_task:id lumina_agent_trace:trace_id
  lumina_tool_approval:approval_id lumina_tool_usage:id lumina_message:message_id lumina_conversation:conversation_id
  lumina_notification:id lumina_audit_log:audit_id
  lumina_eval_trace_score:id lumina_evaluation_regression_rule:id lumina_eval_gate_verdict:id lumina_eval_gate:id
  lumina_evaluation_run:id lumina_evaluation_dataset:id"
declare -A BEFORE
for entry in $PURGE_TABLES; do
  BEFORE[$entry]=$(sql "SELECT COALESCE(MAX(${entry#*:}),0) FROM ${entry%:*}")
done

purge() { # 清理用的批量 DELETE：出错不能被吞掉（否则"清回基线"的检查只看到结果、看不到原因）
  local out statements="" entry
  for entry in $PURGE_TABLES; do
    statements+=" DELETE FROM ${entry%:*} WHERE ${entry#*:} > ${BEFORE[$entry]};"
  done
  out=$(sql "$statements")
  case "$out" in *ERROR*) bad "cleanup statement failed: $(printf '%s' "$out" | head -2)";; esac
}
cleanup() {
  [ "$CLEANUP" = "1" ] || { echo "  SKIP  CLEANUP=0，保留现场"; return; }
  purge
  # 审计 / 通知 / 账本都是异步落库的：隔几秒再清一遍，兜住第一遍时还在路上的
  sleep 4
  purge
  for entry in $PURGE_TABLES; do
    check "${entry%:*} back to baseline" "0" "$(sql "SELECT COUNT(*) FROM ${entry%:*} WHERE ${entry#*:} > ${BEFORE[$entry]}")"
  done
}
trap cleanup EXIT

login

echo "== 1. 继承全局模型的 Agent + 一个两条用例的评测集"
AGENT=$(printf '{"agentName":"smoke-run-lifecycle","agentType":"ReAct","description":"smoke","tools":["none"]}' | create_agent)
api GET /api/v1/agents/model-defaults >/dev/null
GLOBAL_MODEL=$(jp data.modelName); GLOBAL_TYPE=$(jp data.modelType)
# 该类型当前生效的提示词（没有就是空）：运行记录里的提示词要和它一致
api GET /api/v1/prompts/react/active >/dev/null
ACTIVE_PROMPT=$(jp data.name); ACTIVE_VERSION=$(jp data.version)
# 请求体用 node 拼（YAML 多行文本进 JSON 要转义，shell 里手写转义容易错）
printf 'cases:\n  - id: c1\n    input: Reply with exactly the word PINEAPPLE and nothing else.\n    expected: PINEAPPLE\n  - id: c2\n    input: Reply with exactly the word MELON and nothing else.\n    expected: MELON\n' > "$WORK/cases.yaml"
node -e 'const fs = require("fs"); process.stdout.write(JSON.stringify({ name: "smoke-run-lifecycle", description: "smoke", agentType: "ReAct", casesYaml: fs.readFileSync(process.argv[1], "utf8") }))' \
  "$(cygpath -m "$WORK/cases.yaml")" > "$WORK/dataset.json"
api POST /api/v1/evaluations/datasets --data-binary @"$(cygpath -m "$WORK/dataset.json")" >/dev/null
check "create dataset" "200" "$(code)"
[ "$(code)" = "200" ] || { bad "cannot continue without a dataset: $(raw | cut -c1-200)"; finish; exit 1; }
DATASET=$(jp data.id)

echo "== 2. 同步评测：记录写下当时生效的模型与提示词"
printf '{"agentId":%s,"scoringMethod":"CONTAINS","threshold":0.7}' "$AGENT" | api POST "/api/v1/evaluations/datasets/$DATASET/runs" --max-time 300 --data-binary @- >/dev/null
check "run evaluation" "200" "$(code)"
RUN=$(jp data.runId)
check "model = global default (the agent inherits it)" "$GLOBAL_MODEL" "$(sql "SELECT model_name FROM lumina_evaluation_run WHERE id = $RUN")"
check "provider = global default" "$GLOBAL_TYPE" "$(sql "SELECT provider FROM lumina_evaluation_run WHERE id = $RUN")"
check "prompt = the one in effect for the agent type" "${ACTIVE_PROMPT:-NULL}|${ACTIVE_VERSION:-NULL}" \
  "$(sql "SELECT CONCAT_WS('|', COALESCE(prompt_name,'NULL'), COALESCE(prompt_version,'NULL')) FROM lumina_evaluation_run WHERE id = $RUN")"
api GET "/api/v1/evaluations/runs?datasetId=$DATASET" >/dev/null
contains "the run list carries model / prompt for the page" "\"modelName\":\"$GLOBAL_MODEL\"" "$(raw)"
contains "the run list carries the prompt version" "\"promptVersion\":${ACTIVE_VERSION:-null}" "$(raw)"

echo "== 3. 请求里指定了提示词：照请求记"
printf '{"agentId":%s,"scoringMethod":"CONTAINS","threshold":0.7,"promptName":"smoke-explicit","promptVersion":7}' "$AGENT" \
  | api POST "/api/v1/evaluations/datasets/$DATASET/runs" --max-time 300 --data-binary @- >/dev/null
check "run with an explicit prompt" "200" "$(code)"
RUN2=$(jp data.runId)
check "prompt name / version as requested" "smoke-explicit|7" "$(sql "SELECT CONCAT_WS('|', prompt_name, prompt_version) FROM lumina_evaluation_run WHERE id = $RUN2")"

echo "== 4. 异步评测：占位行就带着模型与提示词"
printf '{"agentId":%s,"scoringMethod":"CONTAINS","threshold":0.7}' "$AGENT" | api POST "/api/v1/evaluations/datasets/$DATASET/runs/async" --data-binary @- >/dev/null
check "async run accepted" "200" "$(code)"
RUN3=$(jp data)
check "placeholder row has the model" "$GLOBAL_MODEL" "$(sql "SELECT model_name FROM lumina_evaluation_run WHERE id = $RUN3")"
check "placeholder row has the prompt" "${ACTIVE_PROMPT:-NULL}" "$(sql "SELECT COALESCE(prompt_name,'NULL') FROM lumina_evaluation_run WHERE id = $RUN3")"

echo "== 5. 门禁：结论带的评测记录同样有模型；基线记录与被引用的数据集受保护"
printf '{"name":"smoke-gate","datasetId":%s,"agentId":%s,"scoringMethod":"CONTAINS","threshold":0.7,"minPassRate":0.5,"maxRegressed":0,"baselineRunId":%s,"enabled":true}' \
  "$DATASET" "$AGENT" "$RUN" | api POST /api/v1/evaluations/gates --data-binary @- >/dev/null
check "create gate with the run as baseline" "200" "$(code)"
GATE=$(jp data.id)
api POST "/api/v1/evaluations/gates/$GATE/check" --max-time 300 --data-binary '{}' >/dev/null
check "gate check" "200" "$(code)"
VERDICT_RUN=$(jp data.runId); VERDICT_ID=$(jp data.id)
check "the gate's run records the model" "$GLOBAL_MODEL" "$(sql "SELECT model_name FROM lumina_evaluation_run WHERE id = $VERDICT_RUN")"
check "verdict row written" "1" "$(sql "SELECT COUNT(*) FROM lumina_eval_gate_verdict WHERE id = $VERDICT_ID")"

api DELETE "/api/v1/evaluations/runs/$RUN" >/dev/null
check "DELETE the baseline run -> 409" "409" "$(code)"
contains "reason names the gate" "smoke-gate" "$(jp msg)"
check "baseline run still there" "1" "$(sql "SELECT COUNT(*) FROM lumina_evaluation_run WHERE id = $RUN")"

api DELETE "/api/v1/evaluations/datasets/$DATASET" >/dev/null
check "DELETE a dataset referenced by a gate -> 409" "409" "$(code)"
contains "reason names the gate" "smoke-gate" "$(jp msg)"

echo "== 6. 删门禁 → 结论一并删；之后记录与数据集都能删"
api DELETE "/api/v1/evaluations/gates/$GATE" >/dev/null
check "delete gate" "200" "$(code)"
check "its verdicts are gone" "0" "$(sql "SELECT COUNT(*) FROM lumina_eval_gate_verdict WHERE gate_id = $GATE")"

api DELETE "/api/v1/evaluations/runs/$RUN" >/dev/null
check "delete the former baseline run" "200" "$(code)"
check "run row gone" "0" "$(sql "SELECT COUNT(*) FROM lumina_evaluation_run WHERE id = $RUN")"

api DELETE "/api/v1/evaluations/datasets/$DATASET" >/dev/null
check "delete dataset" "200" "$(code)"
check "the dataset's remaining runs are gone" "0" "$(sql "SELECT COUNT(*) FROM lumina_evaluation_run WHERE dataset_id = $DATASET")"

finish
