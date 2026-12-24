#!/usr/bin/env bash
# 推理链执行中可见（Q4：补 Q3 的已知边界）冒烟：两阶段，中间把单体进程杀掉（真实的中断）
#
#   PHASE=1 bash scripts/journal/trace_live_smoke.sh
#     1) 提交一个会等审批的异步任务：执行还没结束，推理链页就能看到它——trace 行 RUNNING（带实例标识、
#        推理步骤已落盘），详情接口的耗时在长，列表筛选 / 事件日志接口在执行结束前都可达；
#        审批通过后收尾成 SUCCESS，耗时不再变，一次执行只有一行
#     2) 流式执行：客户端中途断开 → trace 行收尾成 INTERRUPTED（结果未知），不是成功也不是失败
#     3) 再提交一个会等审批的任务，停在审批等待里——打印"现在杀掉进程"
#   （用 kill / 任务管理器杀掉单体进程——不是优雅停机——再用同一个包重启）
#   PHASE=2 bash scripts/journal/trace_live_smoke.sh
#     等旧实例心跳过期 → 周期对账把残留的"执行中"改成 INTERRUPTED（结果未知）；
#     已经收尾的行不被对账碰 → 清理回到基线
#
# 前置：
#   - 单体进程（PHASE=1 时已启动；PHASE=2 时已用同一个包重启），LUMINA_TOOL_APPROVAL_TIMEOUT 建议 ≥ 120，
#     并且 LUMINA_TOOL_EXTERNAL_ASK=true：异步任务（非交互入口）的非只读工具调用才会等审批（这就是"执行还在进行"的停点）
#   - node、curl、mysql 客户端（MYSQL_BIN 覆盖）；管理员账号 admin / admin123（ADMIN_USER / ADMIN_PASSWORD 覆盖）
#   - AGENT_ID 默认 1：须是启用状态、未限定工具的 Agent
#   - 状态文件默认 <仓库根>/.tmp/trace-live-smoke-state.env（STATE 覆盖），两个阶段共用，第 2 阶段结束时删除
#   - CLEANUP=0 保留现场（默认清理）；APP_LOG 指向单体进程日志时，第 2 阶段额外核对对账日志行
set -u
BASE=${BASE:-http://127.0.0.1:8080}
ADMIN_USER=${ADMIN_USER:-admin}
ADMIN_PASSWORD=${ADMIN_PASSWORD:-admin123}
AGENT_ID=${AGENT_ID:-1}
MYSQL_BIN=${MYSQL_BIN:-"/c/Program Files/MySQL/MySQL Server 8.0/bin/mysql.exe"}
MYSQL_PASSWORD=${MYSQL_PASSWORD:-123456}
PHASE=${PHASE:-1}
ROOT=$(cd "$(dirname "$0")/../.." && pwd)
STATE=${STATE:-$ROOT/.tmp/trace-live-smoke-state.env}
CLEANUP=${CLEANUP:-1}
WORK=$(mktemp -d)
OUT="$WORK/out.json"
trap 'rm -rf "$WORK"' EXIT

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

pass=0; fail=0
ok()  { echo "  PASS  $1"; pass=$((pass+1)); }
bad() { echo "  FAIL  $1"; fail=$((fail+1)); }
check() { if [ "$2" = "$3" ]; then ok "$1 -> $3"; else bad "$1: expected [$2] got [$3]"; fi; }
ge()   { if [ "${3:-0}" -ge "$2" ] 2>/dev/null; then ok "$1 -> $3 (>= $2)"; else bad "$1: expected >= $2 got [$3]"; fi; }
contains() { if printf '%s' "$3" | grep -q -- "$2"; then ok "$1"; else bad "$1: [$3] lacks [$2]"; fi; }
lacks() { if printf '%s' "$3" | grep -q -- "$2"; then bad "$1: [$3] contains [$2]"; else ok "$1"; fi; }
sql() { "$MYSQL_BIN" -uroot -p"$MYSQL_PASSWORD" -h127.0.0.1 lumina_dev --default-character-set=utf8mb4 -N -B -e "$1" 2>&1 | grep -v "Warning" | tr -d '\r'; }
call() { # token method path [curl args...]；请求体经 stdin；输出 HTTP 状态码，响应体在 $OUT
  local token=$1 method=$2 path=$3; shift 3
  curl -s -o "$OUT" -w "%{http_code}" -X "$method" "$BASE$path" -H "Content-Type: application/json" \
    ${token:+-H "Authorization: Bearer $token"} "$@"
}
api() { call "$JWT" "$@"; }
finish() { echo; echo "passed: $pass, failed: $fail"; [ "$fail" = 0 ]; }
abort() { bad "$1"; finish; exit 1; }
login() {
  JWT=$(printf '{"username":"%s","password":"%s"}' "$ADMIN_USER" "$ADMIN_PASSWORD" | call "" POST /api/v1/base/auth/login --data-binary @- >/dev/null; jp data.token)
  [ -n "$JWT" ] || { echo "login failed: $(raw | cut -c1-200)"; exit 1; }
}

PROMPT="Call the util.httpRequest tool to GET https://example.com/ and tell me in one short sentence whether the request succeeded. You must call the tool."
LONG_PROMPT="Write a very long, detailed essay of at least 3000 words about distributed consensus algorithms (Paxos, Raft and ZAB), with one chapter each."
LONG_PREFIX="Write a very long, detailed essay%"

TASK_A=""; RUN_A=""; APPROVAL_A=""; TRACE_A=""; TRACE_S=""
TASK_C=""; RUN_C=""; TRACE_C=""
BASELINES_READY=""

cleanup() {
  [ "$CLEANUP" = "1" ] || { echo "  SKIP  CLEANUP=0，保留现场"; return; }
  [ "$BASELINES_READY" = "1" ] || return
  sql "DELETE FROM lumina_session_event WHERE turn_id IN ('$TASK_A', '$TASK_C') OR id > $BEFORE_EVENT;
       DELETE FROM lumina_session_run WHERE turn_id IN ('$TASK_A', '$TASK_C') OR id > $BEFORE_RUN;
       DELETE FROM lumina_agent_task WHERE task_uuid IN ('$TASK_A', '$TASK_C') OR id > $BEFORE_TASK;
       DELETE FROM lumina_agent_trace WHERE trace_id > $BEFORE_TRACE;
       DELETE FROM lumina_tool_approval WHERE create_time >= '$SMOKE_START';
       DELETE FROM lumina_tool_usage WHERE id > $BEFORE_USAGE;
       DELETE FROM lumina_message WHERE message_id > $BEFORE_MSG;
       DELETE FROM lumina_conversation WHERE conversation_id > $BEFORE_CONV;
       DELETE FROM lumina_notification WHERE id > $BEFORE_NOTIF;
       DELETE FROM lumina_audit_log WHERE audit_id > $BEFORE_AUDIT;" >/dev/null
}

submit_task() {
  printf '{"task":"%s"}' "$PROMPT" | api POST "/api/v1/agents/$AGENT_ID/execute/async" --data-binary @- >/dev/null
  jp data.taskUuid
}

wait_pending() { # $1=taskUuid；等到写前日志有 util.httpRequest 且审批 PENDING，打印 "run approval"
  local task=$1 row="" run="" appr=""
  for i in $(seq 1 120); do
    run=$(sql "SELECT run_id FROM lumina_session_run WHERE turn_id = '$task' LIMIT 1")
    if [ -n "$run" ]; then
      local started
      started=$(sql "SELECT COUNT(*) FROM lumina_session_event WHERE run_id = '$run' AND event_type = 'TOOL_CALL_STARTED' AND JSON_UNQUOTE(JSON_EXTRACT(payload, '$.toolName')) = 'util.httpRequest'")
      appr=$(sql "SELECT approval_id FROM lumina_tool_approval WHERE trace_uuid = '$run' AND status = 'PENDING' LIMIT 1")
      if [ "$started" -ge 1 ] && [ -n "$appr" ]; then
        echo "$run $appr"
        return 0
      fi
    fi
    sleep 1
  done
  return 1
}

wait_running_trace() { # $1=runId（= 这次执行的 trace_uuid）；等到 trace 行落库且推理步骤已刷出去，打印步骤数
  # 不能按 task_uuid 取"最新一行"：同一任务的内部 LLM 调用（复杂度路由）也带 task_uuid，且可能更晚落库
  local uuid=$1 steps=""
  for i in $(seq 1 40); do
    steps=$(sql "SELECT COALESCE(JSON_LENGTH(steps), 0) FROM lumina_agent_trace WHERE trace_uuid = '$uuid'")
    [ -n "$steps" ] && [ "$steps" -ge 1 ] && { echo "$steps"; return 0; }
    sleep 0.5
  done
  echo "${steps:-0}"
  return 1
}

trace_row() { # $1=traceUuid → "status|finished_at已写|instance_id非空"
  sql "SELECT CONCAT_WS('|', status, finished_at IS NOT NULL, instance_id IS NOT NULL) FROM lumina_agent_trace WHERE trace_uuid = '$1'"
}

# ==================== PHASE 1 ====================
if [ "$PHASE" = "1" ]; then
  echo "== 1. 登录 + 基线"
  BEFORE_AUDIT=$(sql "SELECT COALESCE(MAX(audit_id),0) FROM lumina_audit_log")
  login
  ok "admin logged in"
  SMOKE_START=$(sql "SELECT DATE_FORMAT(NOW(3), '%Y-%m-%d %H:%i:%s.%f')")
  BEFORE_RUN=$(sql "SELECT COALESCE(MAX(id),0) FROM lumina_session_run")
  BEFORE_EVENT=$(sql "SELECT COALESCE(MAX(id),0) FROM lumina_session_event")
  BEFORE_TASK=$(sql "SELECT COALESCE(MAX(id),0) FROM lumina_agent_task")
  BEFORE_TRACE=$(sql "SELECT COALESCE(MAX(trace_id),0) FROM lumina_agent_trace")
  BEFORE_USAGE=$(sql "SELECT COALESCE(MAX(id),0) FROM lumina_tool_usage")
  BEFORE_CONV=$(sql "SELECT COALESCE(MAX(conversation_id),0) FROM lumina_conversation")
  BEFORE_MSG=$(sql "SELECT COALESCE(MAX(message_id),0) FROM lumina_message")
  # 审批请求与任务完成都会给发起人发通知
  BEFORE_NOTIF=$(sql "SELECT COALESCE(MAX(id),0) FROM lumina_notification")
  BASELINES_READY=1
  {
    echo "TASK_A=$TASK_A"; echo "TASK_C=$TASK_C"; echo "TRACE_A=$TRACE_A"; echo "TRACE_C=$TRACE_C"; echo "TRACE_S=$TRACE_S"
    echo "SMOKE_START='$SMOKE_START'"; echo "BEFORE_AUDIT=$BEFORE_AUDIT"
    echo "BEFORE_RUN=$BEFORE_RUN"; echo "BEFORE_EVENT=$BEFORE_EVENT"; echo "BEFORE_TASK=$BEFORE_TASK"
    echo "BEFORE_TRACE=$BEFORE_TRACE"; echo "BEFORE_USAGE=$BEFORE_USAGE"
    echo "BEFORE_CONV=$BEFORE_CONV"; echo "BEFORE_MSG=$BEFORE_MSG"; echo "BEFORE_NOTIF=$BEFORE_NOTIF"; echo "BASELINES_READY=1"
  } > "$STATE"
  check "agent $AGENT_ID is enabled" 1 "$(sql "SELECT status FROM lumina_agent WHERE agent_id = $AGENT_ID")"
  check "V74 applied (instance_id on lumina_agent_trace)" 1 "$(sql "SELECT COUNT(*) FROM information_schema.columns WHERE table_schema = DATABASE() AND table_name = 'lumina_agent_trace' AND column_name = 'instance_id'")"

  echo "== 2. 等审批的异步任务：执行没结束，推理链已经看得到"
  TASK_A=$(submit_task)
  [ -n "$TASK_A" ] || abort "submit failed: $(raw | cut -c1-200)"
  read -r RUN_A APPROVAL_A <<< "$(wait_pending "$TASK_A")"
  [ -n "$RUN_A" ] && [ -n "$APPROVAL_A" ] || abort "task A did not reach the approval wait (run=$RUN_A)"
  ok "task A=$TASK_A run=$RUN_A approval=$APPROVAL_A"
  # 这次执行的 Trace UUID 就是 Run ID
  TRACE_A=$RUN_A
  STEPS_A=$(wait_running_trace "$TRACE_A")
  [ -n "$TRACE_A" ] || abort "no trace row for task A while it is waiting for approval"
  check "trace row is on disk while the task waits (status|finished_at|instance_id)" "RUNNING|0|1" "$(trace_row "$TRACE_A")"
  ge "the reasoning step that led to the tool call is already on disk" 1 "$STEPS_A"
  check "  first step is the reasoning step" REASONING "$(sql "SELECT JSON_UNQUOTE(JSON_EXTRACT(steps, '\$[0].type')) FROM lumina_agent_trace WHERE trace_uuid = '$TRACE_A'")"
  check "  no tool step yet (the tool is still waiting for approval)" 0 "$(sql "SELECT COUNT(*) FROM lumina_agent_trace t, JSON_TABLE(t.steps, '\$[*]' COLUMNS (step_type VARCHAR(32) PATH '\$.type')) s WHERE t.trace_uuid = '$TRACE_A' AND s.step_type = 'TOOL_CALL'")"

  status=$(api GET "/api/v1/agent-traces/$TRACE_A")
  check "GET /agent-traces/{uuid} answers before the execution ends" 200 "$status"
  check "  status / task" "RUNNING|$TASK_A" "$(jp 'eval:[v.data.status, v.data.taskUuid].join("|")')"
  D1=$(jp data.durationMs)
  sleep 2
  api GET "/api/v1/agent-traces/$TRACE_A" >/dev/null
  D2=$(jp data.durationMs)
  check "  elapsed keeps growing while running (2s apart)" 1 "$(node -e "const [a, b] = process.argv.slice(1).map(Number); console.log(a > 0 && b >= a + 1500 ? 1 : 0)" "$D1" "$D2")"
  # 详情接口的 steps 是 JSON 字符串（页面自己解析）
  ge "  steps returned so far" 1 "$(jp 'eval:JSON.parse(v.data.steps).length')"
  api GET "/api/v1/agent-traces?status=RUNNING&pageSize=50" >/dev/null
  contains "GET /agent-traces?status=RUNNING lists it" "$TRACE_A" "$(jp 'eval:v.data.list.map(t => t.traceUuid).join(",")')"
  status=$(api GET "/api/v1/agents/session-events?runId=$RUN_A")
  ge "GET /agents/session-events answers before the run finishes (event journal panel entry)" 1 "$(jp 'eval:v.data.length')"

  echo "== 3. 审批通过 → 收尾成 SUCCESS"
  api POST "/api/v1/agents/tools/approvals/$APPROVAL_A?approved=true" >/dev/null
  STATUS_A=""
  for i in $(seq 1 150); do
    STATUS_A=$(sql "SELECT status FROM lumina_agent_task WHERE task_uuid = '$TASK_A'")
    case "$STATUS_A" in COMPLETED|FAILED|CANCELLED|INTERRUPTED) break ;; esac
    sleep 2
  done
  check "task A finished" COMPLETED "$STATUS_A"
  check "trace row closes as SUCCESS with finished_at" "SUCCESS|1|1" "$(trace_row "$TRACE_A")"
  ge "final steps: reasoning + tool + reasoning" 3 "$(sql "SELECT COALESCE(JSON_LENGTH(steps), 0) FROM lumina_agent_trace WHERE trace_uuid = '$TRACE_A'")"
  check "one row for the whole execution (progress updates the same row)" 1 "$(sql "SELECT COUNT(*) FROM lumina_agent_trace WHERE trace_uuid = '$TRACE_A'")"
  check "tokens are on the row" 1 "$(sql "SELECT total_tokens > 0 FROM lumina_agent_trace WHERE trace_uuid = '$TRACE_A'")"
  api GET "/api/v1/agent-traces/$TRACE_A" >/dev/null
  D3=$(jp data.durationMs)
  sleep 1
  api GET "/api/v1/agent-traces/$TRACE_A" >/dev/null
  check "elapsed is frozen once finished" "$D3" "$(jp data.durationMs)"
  check "  detail status" SUCCESS "$(jp data.status)"
  {
    echo "TASK_A=$TASK_A"; echo "TASK_C=$TASK_C"; echo "TRACE_A=$TRACE_A"; echo "TRACE_C=$TRACE_C"; echo "TRACE_S=$TRACE_S"
    echo "SMOKE_START='$SMOKE_START'"; echo "BEFORE_AUDIT=$BEFORE_AUDIT"
    echo "BEFORE_RUN=$BEFORE_RUN"; echo "BEFORE_EVENT=$BEFORE_EVENT"; echo "BEFORE_TASK=$BEFORE_TASK"
    echo "BEFORE_TRACE=$BEFORE_TRACE"; echo "BEFORE_USAGE=$BEFORE_USAGE"
    echo "BEFORE_CONV=$BEFORE_CONV"; echo "BEFORE_MSG=$BEFORE_MSG"; echo "BEFORE_NOTIF=$BEFORE_NOTIF"; echo "BASELINES_READY=1"
  } > "$STATE"

  echo "== 4. 流式执行：客户端中途断开 → 已中断（结果未知）"
  curl -s -o "$WORK/stream.out" --max-time 6 -X POST "$BASE/api/v1/agents/$AGENT_ID/execute/stream" \
    --data-urlencode "task=$LONG_PROMPT" -H "Authorization: Bearer $JWT" -H "Accept: text/event-stream" &
  CURL_PID=$!
  sleep 3
  ROW_S0=$(sql "SELECT CONCAT_WS('|', status, COALESCE(JSON_LENGTH(steps), 0)) FROM lumina_agent_trace WHERE input_text LIKE '$LONG_PREFIX' ORDER BY trace_id DESC LIMIT 1")
  check "streaming row is on disk while the client is still connected" RUNNING "${ROW_S0%%|*}"
  wait $CURL_PID; CURL_RC=$?
  check "client dropped mid-stream (curl --max-time)" 28 "$CURL_RC"
  TRACE_S=$(sql "SELECT trace_uuid FROM lumina_agent_trace WHERE input_text LIKE '$LONG_PREFIX' ORDER BY trace_id DESC LIMIT 1")
  ROW_S=""
  for i in $(seq 1 60); do
    ROW_S=$(sql "SELECT CONCAT_WS('|', status, finished_at IS NOT NULL) FROM lumina_agent_trace WHERE trace_uuid = '$TRACE_S'")
    [ "$ROW_S" = "INTERRUPTED|1" ] && break
    sleep 1
  done
  check "stream row closes as INTERRUPTED, not success / failure" "INTERRUPTED|1" "$ROW_S"
  contains "  reason: result unknown" "连接断开或被取消" "$(sql "SELECT output_text FROM lumina_agent_trace WHERE trace_uuid = '$TRACE_S'")"
  api GET "/api/v1/agent-traces/$TRACE_S" >/dev/null
  check "  detail status" INTERRUPTED "$(jp data.status)"
  api GET "/api/v1/agent-traces?status=INTERRUPTED&pageSize=50" >/dev/null
  contains "GET /agent-traces?status=INTERRUPTED lists it" "$TRACE_S" "$(jp 'eval:v.data.list.map(t => t.traceUuid).join(",")')"

  echo "== 5. 再提交一个等审批的任务，停在审批等待里"
  TASK_C=$(submit_task)
  [ -n "$TASK_C" ] || abort "submit failed: $(raw | cut -c1-200)"
  read -r RUN_C APPROVAL_C <<< "$(wait_pending "$TASK_C")"
  [ -n "$RUN_C" ] && [ -n "$APPROVAL_C" ] || abort "task C did not reach the approval wait (run=$RUN_C)"
  TRACE_C=$RUN_C
  STEPS_C=$(wait_running_trace "$TRACE_C")
  [ -n "$TRACE_C" ] || abort "no trace row for task C"
  check "trace row C is RUNNING on disk" "RUNNING|0|1" "$(trace_row "$TRACE_C")"
  ok "task C=$TASK_C run=$RUN_C approval=$APPROVAL_C trace=$TRACE_C"
  {
    echo "TASK_A=$TASK_A"; echo "TASK_C=$TASK_C"; echo "TRACE_A=$TRACE_A"; echo "TRACE_C=$TRACE_C"; echo "TRACE_S=$TRACE_S"
    echo "SMOKE_START='$SMOKE_START'"; echo "BEFORE_AUDIT=$BEFORE_AUDIT"
    echo "BEFORE_RUN=$BEFORE_RUN"; echo "BEFORE_EVENT=$BEFORE_EVENT"; echo "BEFORE_TASK=$BEFORE_TASK"
    echo "BEFORE_TRACE=$BEFORE_TRACE"; echo "BEFORE_USAGE=$BEFORE_USAGE"
    echo "BEFORE_CONV=$BEFORE_CONV"; echo "BEFORE_MSG=$BEFORE_MSG"; echo "BEFORE_NOTIF=$BEFORE_NOTIF"; echo "BASELINES_READY=1"
  } > "$STATE"
  echo
  echo ">>> PHASE 1 DONE — 现在杀掉单体进程（kill，不是优雅停机），再用同一个包重启，然后跑：PHASE=2 bash scripts/journal/trace_live_smoke.sh"
  finish
  exit $?
fi

# ==================== PHASE 2：重启后：等对账把残留的"执行中"改成已中断 ====================
[ -f "$STATE" ] || { echo "state file not found: $STATE (run PHASE=1 first)"; exit 1; }
# shellcheck disable=SC1090
source "$STATE"
[ -n "$TASK_C" ] && [ -n "$TRACE_C" ] || { echo "state file incomplete"; exit 1; }
trap 'cleanup; [ "$CLEANUP" = "1" ] && rm -f "$STATE"' EXIT

echo "== 1. 等进程就绪"
code=""
for i in $(seq 1 60); do
  code=$(curl -s -o /dev/null -w "%{http_code}" "$BASE/actuator/health" 2>/dev/null)
  [ "$code" = "200" ] && break
  sleep 2
done
check "app is up" 200 "$code"
login
ok "admin logged in"
ROW_C0=$(sql "SELECT status FROM lumina_agent_trace WHERE trace_uuid = '$TRACE_C'")
case "$ROW_C0" in RUNNING|INTERRUPTED) ok "the row survived the crash (status now: $ROW_C0)" ;; *) bad "trace row C vanished or changed unexpectedly: [$ROW_C0]" ;; esac
contains "the row still names the dead instance" 1 "$(sql "SELECT instance_id IS NOT NULL AND instance_id <> '' FROM lumina_agent_trace WHERE trace_uuid = '$TRACE_C'")"

echo "== 2. 等旧实例心跳过期（TTL 90s）→ 周期对账（启动后 60s 首跑，之后每 300s）"
ROW_C=""
for i in $(seq 1 240); do
  ROW_C=$(sql "SELECT CONCAT_WS('|', status, COALESCE(output_text, '')) FROM lumina_agent_trace WHERE trace_uuid = '$TRACE_C'")
  case "$ROW_C" in INTERRUPTED\|*) break ;; esac
  sleep 2
done
check "dead instance's running trace is reconciled" INTERRUPTED "${ROW_C%%|*}"
contains "  reason: the instance heartbeat disappeared" "心跳消失" "$ROW_C"
contains "  reason says the result is unknown" "结果未知" "$ROW_C"
check "  finished_at written" "INTERRUPTED|1|1" "$(trace_row "$TRACE_C")"
ge "  duration recorded" 1 "$(sql "SELECT COALESCE(duration_ms, 0) > 0 FROM lumina_agent_trace WHERE trace_uuid = '$TRACE_C'")"
check "the task row is reconciled too (existing behaviour)" INTERRUPTED "$(sql "SELECT status FROM lumina_agent_task WHERE task_uuid = '$TASK_C'")"
check "finished rows are untouched by reconciliation" "SUCCESS,INTERRUPTED" "$(sql "SELECT GROUP_CONCAT(status ORDER BY trace_id) FROM lumina_agent_trace WHERE trace_uuid IN ('$TRACE_A', '$TRACE_S')")"
if [ -n "${APP_LOG:-}" ] && [ -f "$APP_LOG" ]; then
  contains "reconcile log line" "推理链对账" "$(grep -a '推理链对账' "$APP_LOG" | tail -1)"
fi
api GET "/api/v1/agent-traces/$TRACE_C" >/dev/null
check "detail status" INTERRUPTED "$(jp data.status)"
api GET "/api/v1/agent-traces?status=INTERRUPTED&pageSize=50" >/dev/null
contains "GET /agent-traces?status=INTERRUPTED lists both interrupted rows" "$(printf '%s\n' "$TRACE_C" "$TRACE_S" | sort | paste -sd, -)" "$(jp 'eval:v.data.list.map(t => t.traceUuid).sort().join(",")')"

echo "== 3. 清理回到基线"
cleanup
check "run rows" "$BEFORE_RUN" "$(sql "SELECT COALESCE(MAX(id),0) FROM lumina_session_run")"
check "event rows" "$BEFORE_EVENT" "$(sql "SELECT COALESCE(MAX(id),0) FROM lumina_session_event")"
check "task rows" "$BEFORE_TASK" "$(sql "SELECT COALESCE(MAX(id),0) FROM lumina_agent_task")"
check "trace rows" "$BEFORE_TRACE" "$(sql "SELECT COALESCE(MAX(trace_id),0) FROM lumina_agent_trace")"
check "tool usage rows" "$BEFORE_USAGE" "$(sql "SELECT COALESCE(MAX(id),0) FROM lumina_tool_usage")"
check "conversation rows" "$BEFORE_CONV" "$(sql "SELECT COALESCE(MAX(conversation_id),0) FROM lumina_conversation")"
check "message rows" "$BEFORE_MSG" "$(sql "SELECT COALESCE(MAX(message_id),0) FROM lumina_message")"
check "notification rows" "$BEFORE_NOTIF" "$(sql "SELECT COALESCE(MAX(id),0) FROM lumina_notification")"
check "approval ledger is empty again" 0 "$(sql "SELECT COUNT(*) FROM lumina_tool_approval")"
check "audit rows" "$BEFORE_AUDIT" "$(sql "SELECT COALESCE(MAX(audit_id),0) FROM lumina_audit_log")"
finish
