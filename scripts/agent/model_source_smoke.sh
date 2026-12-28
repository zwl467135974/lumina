#!/usr/bin/env bash
# 模型来源（继承全局默认 / 单独配置）与 Provider 主备切换 冒烟：真实进程 + 真实模型
#
#   bash scripts/agent/model_source_smoke.sh
#     1) GET /api/v1/agents/model-defaults：全局默认模型；Key 只告知是否已配置、不回显
#     2) 创建时不带 llmConfig → 继承全局（库里没有专属配置），照样能执行
#     3) 单独配置 + 备选 Provider 落库（存在运行时读的那一层）；回包逐个脱敏；更新没重新输入 Key 时沿用已保存的
#     4) 改回继承全局（llmConfig 传空对象）→ 专属配置清空
#     5) 主备切换：主 Provider 连不上 → 流式与同步都切到备选并拿到回答；流式路径照样记到推理链步骤与费用
#     6) 清理回基线
#
# 前置：
#   - 单体进程已启动，并且配置了可用的模型（LLM_TYPE / LLM_API_KEY / LLM_BASE_URL / LLM_MODEL）
#   - node、curl、mysql 客户端（MYSQL_BIN 覆盖）；管理员账号 admin / admin123（ADMIN_USER / ADMIN_PASSWORD 覆盖）
#   - APP_LOG 指向单体进程的输出日志时，额外核对切换日志（不给则跳过）
#   - CLEANUP=0 保留现场（默认清理）：脚本自己建的 Agent、任务、会话等按开工前记下的最大 id 清掉
set -u
BASE=${BASE:-http://127.0.0.1:8080}
ADMIN_USER=${ADMIN_USER:-admin}
ADMIN_PASSWORD=${ADMIN_PASSWORD:-admin123}
MYSQL_BIN=${MYSQL_BIN:-"/c/Program Files/MySQL/MySQL Server 8.0/bin/mysql.exe"}
MYSQL_PASSWORD=${MYSQL_PASSWORD:-123456}
APP_LOG=${APP_LOG:-}
CLEANUP=${CLEANUP:-1}
STREAM_MAX_TIME=${STREAM_MAX_TIME:-180}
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

# 开工前记下各表主键的最大 id：清理时按它删（只删这次冒烟建的）
PURGE_TABLES="lumina_agent_credential:id lumina_agent_knowledge_base:id lumina_cost_span:id lumina_agent:agent_id
  lumina_session_event:id lumina_session_run:id lumina_agent_task:id lumina_agent_trace:trace_id
  lumina_tool_approval:approval_id lumina_tool_usage:id lumina_message:message_id lumina_conversation:conversation_id
  lumina_notification:id lumina_audit_log:audit_id"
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

echo "== 1. 全局默认模型"
api GET /api/v1/agents/model-defaults >/dev/null
check "GET /agents/model-defaults" "200" "$(code)"
GLOBAL_TYPE=$(jp data.modelType); GLOBAL_MODEL=$(jp data.modelName); GLOBAL_URL=$(jp data.baseUrl)
check "apiKeyConfigured is true" "true" "$(jp data.apiKeyConfigured)"
lacks "apiKey is not part of the payload" '"apiKey"' "$(raw)"
nonempty "global model" "$GLOBAL_MODEL"
nonempty "global base url" "$GLOBAL_URL"

echo "== 2. 创建时不带 llmConfig：继承全局默认模型"
INHERIT=$(printf '{"agentName":"smoke-inherit-global","agentType":"ReAct","description":"smoke","tools":["none"]}' | create_agent)
check "no own config stored (llm_config is NULL)" "NULL" "$(sql "SELECT llm_config FROM lumina_agent WHERE agent_id = $INHERIT")"
api GET /api/v1/agents/$INHERIT >/dev/null
empty "GET: llmConfig is empty" "$(jp data.llmConfig)"
printf '{"task":"Reply with exactly the word PINEAPPLE and nothing else."}' > "$WORK/exec.json"
api POST /api/v1/agents/$INHERIT/execute --data-binary @"$(winfile "$WORK/exec.json")" >/dev/null
check "sync execute on the global model" "200" "$(code)"
contains "answer from the model" "PINEAPPLE" "$(jp data)"

echo "== 3. 单独配置 + 备选 Provider 落库、脱敏、沿用"
OWN=$(printf '{"agentName":"smoke-own-with-fallback","agentType":"ReAct","description":"smoke","tools":["none"],
  "llmConfig":{"modelType":"openai","modelName":"%s","baseUrl":"%s","apiKey":"smoke-primary-key","temperature":0.2,
    "fallbackProviders":[{"modelType":"openai","modelName":"%s","baseUrl":"%s","apiKey":"smoke-fallback-key"}]}}' \
  "$GLOBAL_MODEL" "$GLOBAL_URL" "$GLOBAL_MODEL" "$GLOBAL_URL" | create_agent)
STORED=$(sql "SELECT llm_config FROM lumina_agent WHERE agent_id = $OWN")
contains "fallbackProviders stored where the runtime reads them" '"fallbackProviders":[{"modelType":"openai"' "$STORED"
contains "fallback key stored" '"apiKey":"smoke-fallback-key"' "$STORED"
contains "primary key stored" '"apiKey":"smoke-primary-key"' "$STORED"
api GET /api/v1/agents/$OWN >/dev/null
contains "GET masks the primary key" '"apiKey":null' "$(jp data.llmConfig)"
contains "GET masks the fallback key" '"fallbackProviders":[{"modelType":"openai","modelName":"'"$GLOBAL_MODEL"'","apiKey":null' "$(jp data.llmConfig)"
lacks "GET never echoes the primary key" "smoke-primary-key" "$(raw)"
lacks "GET never echoes the fallback key" "smoke-fallback-key" "$(raw)"
# 更新：没重新输入 Key（前端回显的是脱敏值，提交时不带）→ 沿用已保存的；改一个生成参数证明整节确实被更新
printf '{"agentName":"smoke-own-with-fallback","agentType":"ReAct","description":"smoke2","tools":["none"],
  "llmConfig":{"modelType":"openai","modelName":"%s","baseUrl":"%s","temperature":0.9,"maxTokens":1024,
    "fallbackProviders":[{"modelType":"openai","modelName":"%s","baseUrl":"%s"}]}}' \
  "$GLOBAL_MODEL" "$GLOBAL_URL" "$GLOBAL_MODEL" "$GLOBAL_URL" | api PUT /api/v1/agents/$OWN --data-binary @- >/dev/null
check "PUT without keys" "200" "$(code)"
STORED=$(sql "SELECT llm_config FROM lumina_agent WHERE agent_id = $OWN")
contains "primary key kept" '"apiKey":"smoke-primary-key"' "$STORED"
contains "fallback key kept for the same provider / model / url" '"apiKey":"smoke-fallback-key"' "$STORED"
contains "generation params updated" '"temperature":0.9' "$STORED"
# 备选换了提供商 / 模型：旧 Key 不跟着走（不能把这一家的 Key 发给另一家）
printf '{"agentName":"smoke-own-with-fallback","agentType":"ReAct","description":"smoke3","tools":["none"],
  "llmConfig":{"modelType":"openai","modelName":"%s","baseUrl":"%s","apiKey":"smoke-primary-key","temperature":0.9,
    "fallbackProviders":[{"modelType":"anthropic","modelName":"another-model"}]}}' \
  "$GLOBAL_MODEL" "$GLOBAL_URL" | api PUT /api/v1/agents/$OWN --data-binary @- >/dev/null
STORED=$(sql "SELECT llm_config FROM lumina_agent WHERE agent_id = $OWN")
contains "fallback for another provider stored" '"modelType":"anthropic","modelName":"another-model"' "$STORED"
lacks "fallback for another provider carries no stale key" "smoke-fallback-key" "$STORED"

echo "== 4. 改回继承全局：llmConfig 传空对象 → 专属配置清空"
printf '{"agentName":"smoke-own-with-fallback","agentType":"ReAct","tools":["none"],"llmConfig":{}}' | api PUT /api/v1/agents/$OWN --data-binary @- >/dev/null
check "PUT with a blank llmConfig" "200" "$(code)"
check "own config cleared" "" "$(sql "SELECT llm_config FROM lumina_agent WHERE agent_id = $OWN")"

echo "== 5. 主备切换：主 Provider 连不上，备选是全局模型"
FAILOVER=$(printf '{"agentName":"smoke-failover","agentType":"ReAct","description":"smoke","tools":["none"],
  "llmConfig":{"modelType":"openai","modelName":"unreachable-primary","baseUrl":"http://127.0.0.1:9/v1","apiKey":"dummy",
    "fallbackProviders":[{"modelType":"openai","modelName":"%s","baseUrl":"%s"}]}}' "$GLOBAL_MODEL" "$GLOBAL_URL" | create_agent)
printf 'Reply with exactly the word PINEAPPLE and nothing else.' > "$WORK/task.txt"
MARK=$(log_mark)
stream_run "$FAILOVER" "$WORK/task.txt"
empty "stream: no error surfaced" "$STREAM_ERROR"
contains "stream: answer came from the fallback provider" "PINEAPPLE" "$STREAM_FINAL"
if [ -n "$APP_LOG" ]; then
  ge "stream failover logged" 1 "$(log_since "$MARK" "流式 Failover 尝试")"
fi
MARK=$(log_mark)
api POST /api/v1/agents/$FAILOVER/execute --data-binary @"$(winfile "$WORK/exec.json")" >/dev/null
check "sync execute with failover" "200" "$(code)"
contains "sync: answer came from the fallback provider" "PINEAPPLE" "$(jp data)"
if [ -n "$APP_LOG" ]; then
  ge "sync failover logged" 1 "$(log_since "$MARK" "Failover 尝试")"
fi
# 流式路径照样记到推理链（Trace 行有步骤、账本有行）：主备链不丢 Trace
ge "stream trace has steps" 1 "$(sql "SELECT COALESCE(JSON_LENGTH(steps),0) FROM lumina_agent_trace WHERE agent_id = $FAILOVER ORDER BY trace_id DESC LIMIT 1")"
ge "cost ledger has rows for the failover runs" 1 "$(sql "SELECT COUNT(*) FROM lumina_cost_span c JOIN lumina_agent_trace t ON t.trace_uuid = c.trace_uuid WHERE t.agent_id = $FAILOVER")"

finish
