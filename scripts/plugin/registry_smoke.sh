#!/usr/bin/env bash
# 插件注册表起步（路线图 Q4：C1）冒烟：真实进程 + 真实模型
#
#   bash scripts/plugin/registry_smoke.sh
#     1) 注册表总览接口：鉴权、已加载的插件、三类扩展点（工具 / Agent 类型 / 模型提供者）的登记与来源、发布的服务
#     2) 模型提供者注册表：Agent 的模型经注册表创建（真实模型回答）
#     3) Agent 类型分发注册表：PlanAndExecute 走同步路径；MultiAgent 走流式路径（此前流式入口静默按 ReAct
#        执行、专家配置被忽略）；没有登记的类型走默认
#     4) 不支持的模型类型：错误信息列出注册表里的类型
#     5) 清理回基线
#
# 前置：
#   - 单体进程已启动，并且配置了可用的模型（LLM_TYPE / LLM_API_KEY / LLM_BASE_URL / LLM_MODEL）
#   - node、curl、mysql 客户端（MYSQL_BIN 覆盖）；管理员账号 admin / admin123（ADMIN_USER / ADMIN_PASSWORD 覆盖）
#   - APP_LOG 指向单体进程的输出日志时，额外核对分发日志（不给则跳过这几项）
#   - CLEANUP=0 保留现场（默认清理）：脚本自己建的 Agent、任务、会话等按开工前记下的最大 id 清掉
set -u
BASE=${BASE:-http://127.0.0.1:8080}
ADMIN_USER=${ADMIN_USER:-admin}
ADMIN_PASSWORD=${ADMIN_PASSWORD:-admin123}
MYSQL_BIN=${MYSQL_BIN:-"/c/Program Files/MySQL/MySQL Server 8.0/bin/mysql.exe"}
MYSQL_PASSWORD=${MYSQL_PASSWORD:-123456}
APP_LOG=${APP_LOG:-}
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
  // 正文 = 正文增量 + 终态（终态与增量重复时不重复计）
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
contains() { if printf '%s' "$3" | grep -q -- "$2"; then ok "$1"; else bad "$1: [$3] lacks [$2]"; fi; }
ge() { if [ "${3:-0}" -ge "$2" ] 2>/dev/null; then ok "$1 -> $3 (>= $2)"; else bad "$1: expected >= $2 got [$3]"; fi; }
nonempty() { if [ -n "$2" ]; then ok "$1 -> $(printf '%s' "$2" | cut -c1-60)…"; else bad "$1: empty"; fi; }
sql() { "$MYSQL_BIN" -uroot -p"$MYSQL_PASSWORD" -h127.0.0.1 lumina_dev --default-character-set=utf8mb4 -N -B -e "$1" 2>&1 | grep -v "Warning" | tr -d '\r'; }
call() { # token method path [curl args...]；请求体经 stdin；输出 HTTP 状态码，响应体在 $OUT
  local token=$1 method=$2 path=$3; shift 3
  curl -s -o "$OUT" -w "%{http_code}" -X "$method" "$BASE$path" -H "Content-Type: application/json" \
    ${token:+-H "Authorization: Bearer $token"} "$@"
}
api() { call "$JWT" "$@"; }
finish() { echo; echo "passed: $pass, failed: $fail"; [ "$fail" = 0 ]; }
login() {
  JWT=$(printf '{"username":"%s","password":"%s"}' "$ADMIN_USER" "$ADMIN_PASSWORD" | call "" POST /api/v1/base/auth/login --data-binary @- >/dev/null; jp data.token)
  [ -n "$JWT" ] || { echo "login failed: $(raw | cut -c1-200)"; exit 1; }
}

A=""; B=""; C=""; D=""; E=""
BASELINES_READY=""
log_mark() { if [ -n "$APP_LOG" ]; then wc -l < "$APP_LOG"; else echo 0; fi; }
log_since() { # $1=mark $2=pattern；mark 之后的新日志里匹配的行数
  if [ -n "$APP_LOG" ]; then tail -n +"$(( $1 + 1 ))" "$APP_LOG" | grep -c -- "$2"; else echo ""; fi
}

purge() { # 清理用的批量 DELETE：出错不能被吞掉（否则"清回基线"的检查只看到结果、看不到原因）
  local out
  out=$(sql "DELETE FROM lumina_agent_credential WHERE agent_id > $BEFORE_AGENT;
       DELETE FROM lumina_agent_knowledge_base WHERE agent_id > $BEFORE_AGENT;
       DELETE FROM lumina_agent WHERE agent_id > $BEFORE_AGENT;
       DELETE FROM lumina_session_event WHERE id > $BEFORE_EVENT;
       DELETE FROM lumina_session_run WHERE id > $BEFORE_RUN;
       DELETE FROM lumina_agent_task WHERE id > $BEFORE_TASK;
       DELETE FROM lumina_agent_trace WHERE trace_id > $BEFORE_TRACE;
       DELETE FROM lumina_tool_approval WHERE create_time >= '$SMOKE_START';
       DELETE FROM lumina_tool_usage WHERE id > $BEFORE_USAGE;
       DELETE FROM lumina_message WHERE message_id > $BEFORE_MSG;
       DELETE FROM lumina_conversation WHERE conversation_id > $BEFORE_CONV;
       DELETE FROM lumina_notification WHERE id > $BEFORE_NOTIF;
       DELETE FROM lumina_audit_log WHERE audit_id > $BEFORE_AUDIT;")
  case "$out" in *ERROR*) bad "cleanup statement failed: $(printf '%s' "$out" | head -2)";; esac
}

cleanup() {
  [ "$CLEANUP" = "1" ] || { echo "  SKIP  CLEANUP=0，保留现场"; return; }
  [ "$BASELINES_READY" = "1" ] || return
  purge
  # 审计 / 通知都是异步落库的：隔几秒再清一遍，兜住第一遍时还在路上的
  sleep 3
  purge
}
trap 'cleanup; rm -rf "$WORK"' EXIT

create_agent() { # $1=名称 $2=类型 $3=llmConfig JSON（可空） $4=subAgents JSON（可空）；打印 agentId
  node -e '
    const [name, type, llm, sub] = process.argv.slice(1);
    const body = { agentName: name, agentType: type, description: "C1 插件注册表冒烟临时 Agent" };
    if (llm) body.llmConfig = JSON.parse(llm);
    if (sub) body.subAgents = sub;
    process.stdout.write(JSON.stringify(body));' "$1" "$2" "${3:-}" "${4:-}" | api POST /api/v1/agents --data-binary @- >/dev/null
  jp data.agentId
}

STREAM_MAX_TIME=${STREAM_MAX_TIME:-90}
stream_once() { # $1=agentId $2=task；SSE 存到 $WORK/sse.out，结果进 STREAM_TYPES / STREAM_FINAL / STREAM_ERROR
  # 任务文本经文件传：Git Bash on Windows 会把命令行参数里的中文转成带替换字符的编码（服务端收到的是乱码），
  # 模型要花大量推理去猜原题，推理撑满输出上限时正文为空
  printf '%s' "$2" > "$WORK/task.txt"
  # curl 是 Windows 原生程序，读不了 MSYS 的 /tmp 路径：换成带盘符的写法
  TASK_FILE=$(cygpath -m "$WORK/task.txt")
  curl -s -o "$WORK/sse.out" --max-time "$STREAM_MAX_TIME" -X POST "$BASE/api/v1/agents/$1/execute/stream" \
    --data-urlencode "task@$TASK_FILE" -H "Authorization: Bearer $JWT" -H "Accept: text/event-stream"
  eval "$(node "$WORK/sse.js" < "$WORK/sse.out")"
}
stream_run() { # 外部模型偶发挂起或空回复（真实进程里各见到过一次：工具调用之后第二次模型调用一直不返回；
               # 推理撑满输出上限、正文为空）——都不属于被测对象：没有正文且没有报错时重试一次
  stream_once "$1" "$2"
  if [ -z "$STREAM_FINAL" ] && [ -z "$STREAM_ERROR" ]; then
    echo "  RETRY empty answer and no error, retrying once"
    stream_once "$1" "$2"
  fi
}

wait_task() { # $1=taskUuid；等到任务终态，打印 status
  local status=""
  for i in $(seq 1 150); do
    status=$(sql "SELECT status FROM lumina_agent_task WHERE task_uuid = '$1'")
    case "$status" in COMPLETED|FAILED|INTERRUPTED|CANCELLED) echo "$status"; return;; esac
    sleep 2
  done
  echo "${status:-TIMEOUT}"
}

code=$(curl -s -o /dev/null -w "%{http_code}" "$BASE/actuator/health" 2>/dev/null)
for i in 1 2 3 4 5; do [ "$code" = "200" ] && break; sleep 2; code=$(curl -s -o /dev/null -w "%{http_code}" "$BASE/actuator/health" 2>/dev/null); done
check "app is up" 200 "$code"
SMOKE_START=$(sql "SELECT NOW()")
BEFORE_AGENT=$(sql "SELECT COALESCE(MAX(agent_id),0) FROM lumina_agent")
BEFORE_TASK=$(sql "SELECT COALESCE(MAX(id),0) FROM lumina_agent_task")
BEFORE_TRACE=$(sql "SELECT COALESCE(MAX(trace_id),0) FROM lumina_agent_trace")
BEFORE_RUN=$(sql "SELECT COALESCE(MAX(id),0) FROM lumina_session_run")
BEFORE_EVENT=$(sql "SELECT COALESCE(MAX(id),0) FROM lumina_session_event")
BEFORE_USAGE=$(sql "SELECT COALESCE(MAX(id),0) FROM lumina_tool_usage")
BEFORE_CONV=$(sql "SELECT COALESCE(MAX(conversation_id),0) FROM lumina_conversation")
BEFORE_MSG=$(sql "SELECT COALESCE(MAX(message_id),0) FROM lumina_message")
BEFORE_NOTIF=$(sql "SELECT COALESCE(MAX(id),0) FROM lumina_notification")
BEFORE_AUDIT=$(sql "SELECT COALESCE(MAX(audit_id),0) FROM lumina_audit_log")
BASELINES_READY=1
login
ok "admin logged in"
# 登录审计由异步线程落库：等它落下来再继续（清理时才不会漏掉一条还在路上的）
audit_waited=0
for i in $(seq 1 40); do
  [ "$(sql "SELECT COUNT(*) FROM lumina_audit_log WHERE audit_id > $BEFORE_AUDIT")" -ge 1 ] && break
  sleep 0.5; audit_waited=$((audit_waited + 1))
done
check "login audit row landed (async, within 20s)" 1 "$(sql "SELECT ($audit_waited < 40)")"

echo "== 1. 注册表总览（插件宿主就绪后的样子）"
check "GET /agents/extensions without token" 401 "$(call "" GET /api/v1/agents/extensions)"
check "GET /agents/extensions with token" 200 "$(api GET /api/v1/agents/extensions)"
check "  business code" 0 "$(jp errCode)"
PLUGINS_BEFORE=$(jp 'eval:v.data.plugins')
check "namespaces adopted (工具 / 模型提供者 / Agent 类型)" "tool,modelProvider,agentType" "$(jp 'eval:v.data.namespaces.map(n => n.name).join(",")')"
contains "built-in plugin loaded (OpenAI 兼容预设的模型提供者)" '"name":"openai-preset-providers","loaded":true' "$PLUGINS_BEFORE"
ge "  its effects: one provider per preset" 7 "$(jp 'eval:v.data.plugins.filter(p => p.name === "openai-preset-providers").map(p => p.effects)[0]')"
check "agent types registered by the engine" "multiagent,planandexecute,react" "$(jp 'eval:v.data.namespaces.filter(n => n.name === "agentType").map(n => n.entries.map(e => e.key).join(","))[0]')"
check "  all from the engine" "engine" "$(jp 'eval:[...new Set(v.data.namespaces.filter(n => n.name === "agentType")[0].entries.map(e => e.source))].join(",")')"
check "protocol providers registered by the model factory" "anthropic,claude,dashscope,gemini,google,ollama,openai" "$(jp 'eval:v.data.namespaces.filter(n => n.name === "modelProvider")[0].entries.filter(e => e.source === "chat-model-factory").map(e => e.key).join(",")')"
contains "preset providers registered by the plugin" "deepseek,doubao,glm,kimi" "$(jp 'eval:v.data.namespaces.filter(n => n.name === "modelProvider")[0].entries.filter(e => e.source === "openai-preset-providers").map(e => e.key).join(",")')"
ge "tools registered" 1 "$(jp 'eval:v.data.namespaces.filter(n => n.name === "tool")[0].count')"
ge "  from the annotation scan" 1 "$(jp 'eval:v.data.namespaces.filter(n => n.name === "tool")[0].entries.filter(e => e.source === "annotation-scan").length')"
check "services published to plugins" "AgentTypeRegistry,ModelProviderRegistry,ToolNamespace" "$(jp 'eval:v.data.services.slice().sort().join(",")')"

echo "== 2. 模型提供者注册表：模型经注册表创建"
MARK=$(log_mark)
A=$(create_agent "c1-smoke-react" "ReAct")
nonempty "agent A created (ReAct, default LLM)" "$A"
stream_run "$A" "不要调用任何工具，用一句话直接回答：1 加 1 等于几？"
contains "stream ends with a FINAL answer" "FINAL" "$STREAM_TYPES"
nonempty "  answer" "$STREAM_FINAL"
check "  no error chunk" "" "$STREAM_ERROR"
if [ -n "$APP_LOG" ]; then
  # 模型实例带缓存（30 分钟）：冷进程里能看到经注册表创建模型的日志，缓存命中时没有这一行
  if [ "$(log_since "$MARK" 'ChatModel 缓存未命中')" -ge 1 ]; then
    ge "model created through the registry (type from the environment)" 1 "$(log_since "$MARK" '创建聊天模型: type=')"
  else
    ok "model cache warm on this process (creation log not expected)"
  fi
fi

echo "== 3. Agent 类型分发注册表"
MARK=$(log_mark)
B=$(create_agent "c1-smoke-plan" "PlanAndExecute")
nonempty "agent B created (PlanAndExecute)" "$B"
printf '{"task":"%s"}' "分两步完成并给出最终答案：先列出 3 个质数，再求它们的和。" | api POST "/api/v1/agents/$B/execute/async" --data-binary @- >/dev/null
TASK_B=$(jp data.taskUuid)
STATUS_B=$(wait_task "$TASK_B")
check "sync path: PlanAndExecute task completes" COMPLETED "$STATUS_B"
nonempty "  result" "$(sql "SELECT result FROM lumina_agent_task WHERE task_uuid = '$TASK_B'")"
check "  trace row carries the agent type" "PlanAndExecute" "$(sql "SELECT agent_type FROM lumina_agent_trace WHERE agent_id = $B AND agent_type <> 'INTERNAL_LLM' ORDER BY trace_id DESC LIMIT 1")"

MARK=$(log_mark)
SUB_AGENTS='[{"name":"analyst","description":"擅长分析问题并给出要点","sysPrompt":"你是分析专家，用中文简洁回答。"},{"name":"writer","description":"擅长把要点写成通顺的短文","sysPrompt":"你是写作专家，用中文简洁回答。"}]'
C=$(create_agent "c1-smoke-multi" "MultiAgent" "" "$SUB_AGENTS")
nonempty "agent C created (MultiAgent with 2 experts)" "$C"
stream_run "$C" "请交给最合适的专家回答：远程办公有哪些好处？用两句话。"
contains "stream path: MultiAgent ends with a FINAL answer" "FINAL" "$STREAM_TYPES"
nonempty "  answer" "$STREAM_FINAL"
check "  no error chunk" "" "$STREAM_ERROR"
if [ -n "$APP_LOG" ]; then
  ge "  the supervisor ran with both experts (stream path used to run ReAct silently)" 1 "$(log_since "$MARK" 'MultiAgent 配置: 2 个专家')"
fi

D=$(create_agent "c1-smoke-unregistered-type" "RAG")
nonempty "agent D created (type RAG: not registered as its own executor)" "$D"
stream_run "$D" "用一句话回答：中国的首都是哪里？"
contains "unregistered type falls back to the default (ReAct)" "FINAL" "$STREAM_TYPES"
nonempty "  answer" "$STREAM_FINAL"

echo "== 4. 不支持的模型类型：错误信息来自注册表"
E=$(create_agent "c1-smoke-bad-protocol" "ReAct" '{"modelType":"no-such-protocol","modelName":"m"}')
nonempty "agent E created (unknown model protocol)" "$E"
stream_run "$E" "你好"
contains "stream reports the unsupported type" "不支持的模型类型: no-such-protocol" "$STREAM_ERROR"
contains "  and lists the registered types" "可用的类型: " "$STREAM_ERROR"
check "  its trace row is closed (no row left running)" "FAILED" "$(sql "SELECT status FROM lumina_agent_trace WHERE agent_id = $E ORDER BY trace_id DESC LIMIT 1")"

echo "== 5. 注册表在执行前后一致"
api GET /api/v1/agents/extensions >/dev/null
check "plugins unchanged after executions" "$PLUGINS_BEFORE" "$(jp 'eval:v.data.plugins')"

cleanup
BASELINES_READY=""
echo "== 6. 清理回基线"
check "agent rows" "$BEFORE_AGENT" "$(sql "SELECT COALESCE(MAX(agent_id),0) FROM lumina_agent")"
check "task rows" "$BEFORE_TASK" "$(sql "SELECT COALESCE(MAX(id),0) FROM lumina_agent_task")"
check "trace rows" "$BEFORE_TRACE" "$(sql "SELECT COALESCE(MAX(trace_id),0) FROM lumina_agent_trace")"
check "run rows" "$BEFORE_RUN" "$(sql "SELECT COALESCE(MAX(id),0) FROM lumina_session_run")"
check "event rows" "$BEFORE_EVENT" "$(sql "SELECT COALESCE(MAX(id),0) FROM lumina_session_event")"
check "conversation rows" "$BEFORE_CONV" "$(sql "SELECT COALESCE(MAX(conversation_id),0) FROM lumina_conversation")"
check "message rows" "$BEFORE_MSG" "$(sql "SELECT COALESCE(MAX(message_id),0) FROM lumina_message")"
check "notification rows" "$BEFORE_NOTIF" "$(sql "SELECT COALESCE(MAX(id),0) FROM lumina_notification")"
check "audit rows" "$BEFORE_AUDIT" "$(sql "SELECT COALESCE(MAX(audit_id),0) FROM lumina_audit_log")"
check "usage rows" "$BEFORE_USAGE" "$(sql "SELECT COALESCE(MAX(id),0) FROM lumina_tool_usage")"

finish
