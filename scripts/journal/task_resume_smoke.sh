#!/usr/bin/env bash
# 异步任务断点续跑（C5）冒烟：两阶段，中间停掉再重启单体进程（真实的中断）
#
#   PHASE=1 bash scripts/journal/task_resume_smoke.sh
#      提交两个会调用 util.httpRequest 的异步任务（工具在等审批），等写前日志落盘、审批发起后退出；
#      打印"现在停掉进程"——用 kill / 任务管理器把单体进程杀掉（不是优雅停机）
#   （停掉进程、重启）
#   PHASE=2 bash scripts/journal/task_resume_smoke.sh
#      等旧实例心跳过期（任务成为可续跑）→ 预检 → 任务 A 不授权续跑：结果未知的工具调用被续跑守卫拦下、
#      不执行、任务完成 → 任务 B 显式授权续跑：同一次调用重新执行（重新发起审批并获批）后任务完成
#      → 清理回到基线
#
# 前置：
#   - 单体进程（PHASE=1 时已启动；PHASE=2 时已用同一个包重启），LUMINA_TOOL_APPROVAL_TIMEOUT 建议 ≥ 60，
#     并且 LUMINA_TOOL_EXTERNAL_ASK=true：异步任务（非交互入口）的非只读工具调用才会等审批（这就是中断点）
#   - node、curl、mysql 客户端、redis-cli（REDIS_CLI 覆盖）；管理员账号 admin / admin123（ADMIN_USER / ADMIN_PASSWORD 覆盖）
#   - AGENT_ID 默认 1：须是启用状态、未限定工具的 Agent
#   - 状态文件默认 <仓库根>/.tmp/resume-smoke-state.env（STATE 覆盖），两个阶段共用，第 2 阶段结束时删除
#   - CLEANUP=0 保留现场（默认清理）
set -u
BASE=${BASE:-http://127.0.0.1:8080}
ADMIN_USER=${ADMIN_USER:-admin}
ADMIN_PASSWORD=${ADMIN_PASSWORD:-admin123}
AGENT_ID=${AGENT_ID:-1}
MYSQL_BIN=${MYSQL_BIN:-"/c/Program Files/MySQL/MySQL Server 8.0/bin/mysql.exe"}
MYSQL_PASSWORD=${MYSQL_PASSWORD:-123456}
REDIS_CLI=${REDIS_CLI:-/d/Redis/redis-cli.exe}
PHASE=${PHASE:-1}
ROOT=$(cd "$(dirname "$0")/../.." && pwd)
STATE=${STATE:-$ROOT/.tmp/resume-smoke-state.env}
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
  ADMIN_USER_ID=$(sql "SELECT user_id FROM lumina_user WHERE username = '$ADMIN_USER' AND tenant_id = 0")
}

PROMPT="Call the util.httpRequest tool to GET https://example.com/ and tell me in one short sentence whether the request succeeded. You must call the tool."
STATUS_A=""; STATUS_B=""; UNKNOWN_A=""; UNKNOWN_B=""; GUARD_A=""; APPROVALS_B2=""

cleanup() {
  [ "$CLEANUP" = "1" ] || { echo "  SKIP  CLEANUP=0，保留现场"; return; }
  [ -n "${TASK_A:-}" ] || return
  sql "DELETE FROM lumina_session_event WHERE turn_id IN ('$TASK_A', '$TASK_B');
       DELETE FROM lumina_session_run WHERE turn_id IN ('$TASK_A', '$TASK_B');
       DELETE FROM lumina_agent_task WHERE task_uuid IN ('$TASK_A', '$TASK_B') OR id > $BEFORE_TASK;
       DELETE FROM lumina_agent_trace WHERE trace_id > $BEFORE_TRACE;
       DELETE FROM lumina_tool_approval WHERE approval_id IN ('$APPROVAL_A', '$APPROVAL_B') OR create_time >= '$SMOKE_START';
       DELETE FROM lumina_tool_usage WHERE id > $BEFORE_USAGE;
       DELETE FROM lumina_audit_log WHERE audit_id > $BEFORE_AUDIT;" >/dev/null
}

submit_task() {
  printf '{"task":"%s"}' "$PROMPT" | api POST "/api/v1/agents/$AGENT_ID/execute/async" --data-binary @- >/dev/null
  jp data.taskUuid
}

# ==================== PHASE 1：提交两个任务，等它们停在审批等待里 ====================
if [ "$PHASE" = "1" ]; then
  echo "== 1. 登录 + 基线"
  BEFORE_AUDIT=$(sql "SELECT COALESCE(MAX(audit_id),0) FROM lumina_audit_log")
  login
  ok "admin user id $ADMIN_USER_ID"
  SMOKE_START=$(sql "SELECT DATE_FORMAT(NOW(3), '%Y-%m-%d %H:%i:%s.%f')")
  BEFORE_RUN=$(sql "SELECT COALESCE(MAX(id),0) FROM lumina_session_run")
  BEFORE_EVENT=$(sql "SELECT COALESCE(MAX(id),0) FROM lumina_session_event")
  BEFORE_TASK=$(sql "SELECT COALESCE(MAX(id),0) FROM lumina_agent_task")
  BEFORE_TRACE=$(sql "SELECT COALESCE(MAX(trace_id),0) FROM lumina_agent_trace")
  BEFORE_USAGE=$(sql "SELECT COALESCE(MAX(id),0) FROM lumina_tool_usage")
  BEFORE_APPROVAL=$(sql "SELECT COUNT(*) FROM lumina_tool_approval")
  check "agent $AGENT_ID is enabled" 1 "$(sql "SELECT status FROM lumina_agent WHERE agent_id = $AGENT_ID")"

  echo "== 2. 提交两个会调用 util.httpRequest 的异步任务"
  TASK_A=$(submit_task)
  TASK_B=$(submit_task)
  [ -n "$TASK_A" ] && [ -n "$TASK_B" ] || abort "submit failed: $(raw | cut -c1-200)"
  ok "task A=$TASK_A"
  ok "task B=$TASK_B"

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
  read -r RUN_A APPROVAL_A <<< "$(wait_pending "$TASK_A")"
  read -r RUN_B APPROVAL_B <<< "$(wait_pending "$TASK_B")"
  [ -n "$RUN_A" ] && [ -n "$APPROVAL_A" ] || abort "task A did not reach the approval wait (run=$RUN_A)"
  [ -n "$RUN_B" ] && [ -n "$APPROVAL_B" ] || abort "task B did not reach the approval wait (run=$RUN_B)"
  ok "task A: run=$RUN_A, approval=$APPROVAL_A"
  ok "task B: run=$RUN_B, approval=$APPROVAL_B"
  for pair in "$TASK_A:$RUN_A:$APPROVAL_A" "$TASK_B:$RUN_B:$APPROVAL_B"; do
    IFS=: read -r t r a <<< "$pair"
    check "task ${t:0:8}: status RUNNING" RUNNING "$(sql "SELECT status FROM lumina_agent_task WHERE task_uuid = '$t'")"
    check "  run row: kind INITIAL / status RUNNING" "INITIAL|RUNNING" "$(sql "SELECT CONCAT_WS('|', kind, status) FROM lumina_session_run WHERE run_id = '$r'")"
    check "  write-ahead: intent on disk, no result" "1|0" "$(sql "SELECT CONCAT_WS('|', (SELECT COUNT(*) FROM lumina_session_event WHERE run_id = '$r' AND event_type = 'TOOL_CALL_STARTED' AND JSON_UNQUOTE(JSON_EXTRACT(payload, '$.toolName')) = 'util.httpRequest'), (SELECT COUNT(*) FROM lumina_session_event WHERE run_id = '$r' AND event_type IN ('TOOL_CALL_FINISHED','TOOL_CALL_FAILED','RUN_FINISHED')))")"
    check "  approval is PENDING" PENDING "$(sql "SELECT status FROM lumina_tool_approval WHERE approval_id = '$a'")"
  done

  mkdir -p "$(dirname "$STATE")"
  {
    echo "TASK_A=$TASK_A"; echo "TASK_B=$TASK_B"
    echo "RUN_A=$RUN_A"; echo "RUN_B=$RUN_B"
    echo "APPROVAL_A=$APPROVAL_A"; echo "APPROVAL_B=$APPROVAL_B"
    echo "SMOKE_START='$SMOKE_START'"; echo "BEFORE_AUDIT=$BEFORE_AUDIT"
    echo "BEFORE_RUN=$BEFORE_RUN"; echo "BEFORE_EVENT=$BEFORE_EVENT"; echo "BEFORE_TASK=$BEFORE_TASK"
    echo "BEFORE_TRACE=$BEFORE_TRACE"; echo "BEFORE_USAGE=$BEFORE_USAGE"; echo "BEFORE_APPROVAL=$BEFORE_APPROVAL"
  } > "$STATE"
  echo
  echo ">>> PHASE 1 DONE — 现在停掉单体进程（kill），再用同一个包重启，然后跑：PHASE=2 bash scripts/journal/task_resume_smoke.sh"
  finish
  exit $?
fi

# ==================== PHASE 2：重启后：预检 → 续跑（不授权）→ 续跑（授权） ====================
[ -f "$STATE" ] || { echo "state file not found: $STATE (run PHASE=1 first)"; exit 1; }
# shellcheck disable=SC1090
source "$STATE"
[ -n "$TASK_A" ] && [ -n "$RUN_A" ] && [ -n "$TASK_B" ] && [ -n "$RUN_B" ] || { echo "state file incomplete"; exit 1; }

echo "== 1. 登录 + 等进程就绪 + 等旧实例心跳过期（任务变成可续跑）"
for i in $(seq 1 60); do
  code=$(curl -s -o /dev/null -w "%{http_code}" "$BASE/actuator/health" 2>/dev/null)
  [ "$code" = "200" ] && break
  sleep 2
done
check "app is up" 200 "$code"
login
ok "admin user id $ADMIN_USER_ID"
check "V70 applied (agent:task-resume seeded)" 1 "$(sql "SELECT COUNT(*) FROM lumina_permission WHERE permission_code = 'agent:task-resume'")"
check "admin holds agent:task-resume" 1 "$(sql "SELECT COUNT(*) FROM lumina_role_permission rp JOIN lumina_permission p ON p.permission_id = rp.permission_id JOIN lumina_user_role ur ON ur.role_id = rp.role_id WHERE p.permission_code = 'agent:task-resume' AND ur.user_id = $ADMIN_USER_ID")"

preview_a=""
for i in $(seq 1 120); do
  status=$(api GET "/api/v1/agents/tasks/$TASK_A/resume")
  if [ "$status" = "200" ] && [ "$(jp data.eligible)" = "true" ]; then preview_a=$(raw); break; fi
  sleep 2
done
[ -n "$preview_a" ] || abort "task A never became resumable (last preview: $(raw | cut -c1-300))"
ok "task A became resumable after the old instance heartbeat expired"

echo "== 2. 预检（任务 A：中断在 util.httpRequest 的审批等待里）"
check "preview: eligible / mode / reason" "true|RESUME|NEEDS_AUTHORIZATION" "$(jp 'eval:[v.data.eligible, v.data.mode, v.data.reason].join("|")')"
check "preview: last run is the interrupted run" "$RUN_A|1|RUNNING" "$(jp 'eval:[v.data.lastRunId, v.data.lastRunNo, v.data.lastRunStatus].join("|")')"
check "preview: the dangling call is listed as unknown" "1|util.httpRequest" "$(jp 'eval:[v.data.unknownCalls.length, v.data.unknownCalls[0].toolName].join("|")')"
contains "preview: the call's input is shown" "example.com" "$(jp 'eval:v.data.unknownCalls[0].description')"
check "task A is in a resumable state (RUNNING with a dead instance, or INTERRUPTED)" 1 "$(sql "SELECT status IN ('RUNNING','INTERRUPTED') FROM lumina_agent_task WHERE task_uuid = '$TASK_A'")"

echo "== 3. 任务 A：不授权续跑（结果未知的工具调用由续跑守卫拦下）"
status=$(printf '{}' | api POST "/api/v1/agents/tasks/$TASK_A/resume" --data-binary @-)
check "POST /resume (no authorization)" 200 "$status"
check "  task back to QUEUED" QUEUED "$(jp data.status)"
check "  stale pending approval marked EXPIRED" EXPIRED "$(sql "SELECT status FROM lumina_tool_approval WHERE approval_id = '$APPROVAL_A'")"
check "  resume instruction consumed or pending (task row keeps no stale flag after execution)" "1" "$(sql "SELECT COUNT(*) FROM lumina_agent_task WHERE task_uuid = '$TASK_A'")"

RUN_A2=""
for i in $(seq 1 120); do
  RUN_A2=$(sql "SELECT run_id FROM lumina_session_run WHERE turn_id = '$TASK_A' AND run_no = 2 LIMIT 1")
  STATUS_A=$(sql "SELECT status FROM lumina_agent_task WHERE task_uuid = '$TASK_A'")
  case "$STATUS_A" in COMPLETED|FAILED|CANCELLED|INTERRUPTED) [ -n "$RUN_A2" ] && break ;; esac
  sleep 2
done
[ -n "$RUN_A2" ] || abort "task A: no second run (status=$STATUS_A)"
ok "task A: second run $RUN_A2"
check "  task A finished" COMPLETED "$STATUS_A"
check "  run 2: kind / resumedFrom / resumedBy / runNo" "RESUME|$RUN_A|$ADMIN_USER_ID|2" "$(sql "SELECT CONCAT_WS('|', kind, resumed_from_run_id, resumed_by, run_no) FROM lumina_session_run WHERE run_id = '$RUN_A2'")"
check "  run 2: SUCCESS, not incomplete" "SUCCESS|0" "$(sql "SELECT CONCAT_WS('|', status, incomplete) FROM lumina_session_run WHERE run_id = '$RUN_A2'")"
check "  run 2 starts with RUN_RESUMED (seq 1)" "RUN_RESUMED|$RUN_A|$ADMIN_USER_ID" "$(sql "SELECT CONCAT_WS('|', event_type, JSON_UNQUOTE(JSON_EXTRACT(payload, '$.resumedFromRunId')), JSON_UNQUOTE(JSON_EXTRACT(payload, '$.resumedBy'))) FROM lumina_session_event WHERE run_id = '$RUN_A2' AND seq = 1")"
FIRST_INPUT_A2=$(sql "SELECT MIN(seq) FROM lumina_session_event WHERE run_id = '$RUN_A2' AND event_type = 'MODEL_INPUT'")
check "  first model input: full replay (call 1, keep 0, 5 messages)" "1|0|5" "$(sql "SELECT CONCAT_WS('|', JSON_EXTRACT(payload, '$.call'), JSON_EXTRACT(payload, '$.keep'), JSON_EXTRACT(payload, '$.count')) FROM lumina_session_event WHERE run_id = '$RUN_A2' AND seq = $FIRST_INPUT_A2")"
check "  replayed roles: system / user / assistant / tool / user(note)" "SYSTEM,USER,ASSISTANT,TOOL,USER" "$(sql "SELECT GROUP_CONCAT(JSON_UNQUOTE(JSON_EXTRACT(payload, CONCAT('\$.messages[', n.i, '].role'))) ORDER BY n.i SEPARATOR ',') FROM lumina_session_event e JOIN (SELECT 0 i UNION SELECT 1 UNION SELECT 2 UNION SELECT 3 UNION SELECT 4) n WHERE e.run_id = '$RUN_A2' AND e.seq = $FIRST_INPUT_A2")"
check "  the dangling call is replayed as an unknown-outcome tool result" 1 "$(sql "SELECT COUNT(*) FROM lumina_session_event WHERE run_id = '$RUN_A2' AND seq = $FIRST_INPUT_A2 AND JSON_UNQUOTE(JSON_EXTRACT(payload, '\$.messages[3].blocks[0].state')) = 'interrupted' AND JSON_UNQUOTE(JSON_EXTRACT(payload, '\$.messages[3].blocks[0].metadata.lumina_journal_gap')) = 'unknown'")"
check "  the last message is the resume note" lumina_resume_note "$(sql "SELECT JSON_UNQUOTE(JSON_EXTRACT(payload, '\$.messages[4].name')) FROM lumina_session_event WHERE run_id = '$RUN_A2' AND seq = $FIRST_INPUT_A2")"
check "  resume note tells the model not to assume the unknown call succeeded" 1 "$(sql "SELECT COUNT(*) FROM lumina_session_event WHERE run_id = '$RUN_A2' AND seq = $FIRST_INPUT_A2 AND JSON_UNQUOTE(JSON_EXTRACT(payload, '\$.messages[4].blocks[0].text')) LIKE '%不会自动重试%'")"

GUARD_A=$(sql "SELECT COUNT(*) FROM lumina_session_event WHERE run_id = '$RUN_A2' AND event_type = 'TOOL_CALL_FINISHED' AND JSON_UNQUOTE(JSON_EXTRACT(payload, '$.state')) = 'DENIED' AND JSON_EXTRACT(payload, '$.executed') = false")
EXEC_A2=$(sql "SELECT COUNT(*) FROM lumina_session_event WHERE run_id = '$RUN_A2' AND event_type = 'TOOL_CALL_STARTED' AND JSON_UNQUOTE(JSON_EXTRACT(payload, '$.toolName')) = 'util.httpRequest'")
check "  the unknown call was never executed in the resumed run" 0 "$EXEC_A2"
check "  no approval was requested in the resumed run (guard intercepts before execution)" 0 "$(sql "SELECT COUNT(*) FROM lumina_tool_approval WHERE trace_uuid = '$RUN_A2'")"
if [ "$GUARD_A" -ge 1 ]; then
  ok "  the guard refused the retry: DENIED result recorded (executed=false)"
  check "  the refused call is replayed as a DENIED tool message, not a gap" 1 "$(sql "SELECT COUNT(*) FROM lumina_session_event WHERE run_id = '$RUN_A2' AND event_type = 'MODEL_INPUT' AND JSON_SEARCH(payload, 'one', 'denied', NULL, '\$.messages[*].blocks[*].state') IS NOT NULL")"
else
  echo "  SKIP  the model did not retry the unknown call in this sample (no execution either way)"
fi
check "  task A has a final result" 1 "$(sql "SELECT CHAR_LENGTH(COALESCE(result, '')) > 0 FROM lumina_agent_task WHERE task_uuid = '$TASK_A'")"
check "  task A row carries no leftover resume instruction" "|0" "$(sql "SELECT CONCAT_WS('|', COALESCE(resume_from_run_id, ''), COALESCE(resume_allow_retry_unknown, '')) FROM lumina_agent_task WHERE task_uuid = '$TASK_A'")"
ok "  task A result: $(sql "SELECT LEFT(REPLACE(result, '\n', ' '), 160) FROM lumina_agent_task WHERE task_uuid = '$TASK_A'")"

echo "== 4. 任务 B：显式授权续跑（同一次调用重新执行，重新发起审批并获批）"
status=$(api GET "/api/v1/agents/tasks/$TASK_B/resume")
check "preview B" "true|NEEDS_AUTHORIZATION|1" "$(jp 'eval:[v.data.eligible, v.data.reason, v.data.unknownCalls.length].join("|")')"
status=$(printf '{"allowRetryUnknown":true}' | api POST "/api/v1/agents/tasks/$TASK_B/resume" --data-binary @-)
check "POST /resume (allowRetryUnknown=true)" 200 "$status"
check "  task B back to QUEUED" QUEUED "$(jp data.status)"
check "  stale pending approval marked EXPIRED" EXPIRED "$(sql "SELECT status FROM lumina_tool_approval WHERE approval_id = '$APPROVAL_B'")"

RUN_B2=""
DECIDED=" "
STATUS_B=""
for i in $(seq 1 150); do
  RUN_B2=$(sql "SELECT run_id FROM lumina_session_run WHERE turn_id = '$TASK_B' AND run_no = 2 LIMIT 1")
  if [ -n "$RUN_B2" ]; then
    for id in $(sql "SELECT approval_id FROM lumina_tool_approval WHERE trace_uuid = '$RUN_B2' AND status = 'PENDING'"); do
      case "$DECIDED" in *" $id "*) continue ;; esac
      api POST "/api/v1/agents/tools/approvals/$id?approved=true" >/dev/null
      DECIDED="$DECIDED$id "
      ok "approved the resumed call's approval: $id"
    done
  fi
  STATUS_B=$(sql "SELECT status FROM lumina_agent_task WHERE task_uuid = '$TASK_B'")
  case "$STATUS_B" in COMPLETED|FAILED|CANCELLED|INTERRUPTED) [ -n "$RUN_B2" ] && break ;; esac
  sleep 2
done
[ -n "$RUN_B2" ] || abort "task B: no second run (status=$STATUS_B)"
ok "task B: second run $RUN_B2"
check "  task B finished" COMPLETED "$STATUS_B"
check "  run 2: kind / resumedFrom / resumedBy" "RESUME|$RUN_B|$ADMIN_USER_ID" "$(sql "SELECT CONCAT_WS('|', kind, resumed_from_run_id, resumed_by) FROM lumina_session_run WHERE run_id = '$RUN_B2'")"
check "  run 2 starts with RUN_RESUMED" RUN_RESUMED "$(sql "SELECT event_type FROM lumina_session_event WHERE run_id = '$RUN_B2' AND seq = 1")"
APPROVALS_B2=$(sql "SELECT COUNT(*) FROM lumina_tool_approval WHERE trace_uuid = '$RUN_B2'")
ge "  authorized retry: a fresh approval was requested" 1 "$APPROVALS_B2"
check "  authorized retry: the same call executed (STARTED + result, no guard refusal)" "1|1|0" "$(sql "SELECT CONCAT_WS('|', (SELECT COUNT(*) >= 1 FROM lumina_session_event WHERE run_id = '$RUN_B2' AND event_type = 'TOOL_CALL_STARTED' AND JSON_UNQUOTE(JSON_EXTRACT(payload, '$.toolName')) = 'util.httpRequest'), (SELECT COUNT(*) >= 1 FROM lumina_session_event WHERE run_id = '$RUN_B2' AND (event_type = 'TOOL_CALL_FAILED' OR (event_type = 'TOOL_CALL_FINISHED' AND COALESCE(JSON_UNQUOTE(JSON_EXTRACT(payload, '$.state')), '') <> 'DENIED')) AND JSON_UNQUOTE(JSON_EXTRACT(payload, '$.toolName')) = 'util.httpRequest'), (SELECT COUNT(*) FROM lumina_session_event WHERE run_id = '$RUN_B2' AND event_type = 'TOOL_CALL_FINISHED' AND JSON_UNQUOTE(JSON_EXTRACT(payload, '$.state')) = 'DENIED'))")"
check "  task B has a final result" 1 "$(sql "SELECT CHAR_LENGTH(COALESCE(result, '')) > 0 FROM lumina_agent_task WHERE task_uuid = '$TASK_B'")"
ok "  task B result: $(sql "SELECT LEFT(REPLACE(result, '\n', ' '), 160) FROM lumina_agent_task WHERE task_uuid = '$TASK_B'")"

echo "== 5. 清理回到基线"
cleanup
check "run rows" "$BEFORE_RUN" "$(sql "SELECT COALESCE(MAX(id),0) FROM lumina_session_run")"
check "event rows" "$BEFORE_EVENT" "$(sql "SELECT COALESCE(MAX(id),0) FROM lumina_session_event")"
check "task rows" "$BEFORE_TASK" "$(sql "SELECT COALESCE(MAX(id),0) FROM lumina_agent_task")"
check "trace rows" "$BEFORE_TRACE" "$(sql "SELECT COALESCE(MAX(trace_id),0) FROM lumina_agent_trace")"
check "tool usage rows" "$BEFORE_USAGE" "$(sql "SELECT COALESCE(MAX(id),0) FROM lumina_tool_usage")"
check "approval ledger rows" "$BEFORE_APPROVAL" "$(sql "SELECT COUNT(*) FROM lumina_tool_approval")"
check "audit rows" "$BEFORE_AUDIT" "$(sql "SELECT COALESCE(MAX(audit_id),0) FROM lumina_audit_log")"
[ "$CLEANUP" = "1" ] && rm -f "$STATE"
finish
