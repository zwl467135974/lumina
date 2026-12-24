#!/usr/bin/env bash
# Lumina 会话事件日志（C2 SessionEvent 轨迹）冒烟：对一个运行中的真实进程走完整条链路
# （V69 表结构 → 同步执行落盘 → 查询接口 → 异步任务按任务 UUID 归 Turn → 审批等待期间的写前日志
#   → 参数校验 / 跨租户隔离 / 权限 → 清理）。
#
# 前置：
#   - 单体进程已启动（默认 http://127.0.0.1:8080，可用 BASE 覆盖），且配置了可用的 LLM：
#       第 3、4、5 步会真实执行 3 次 Agent（第 5 步批准后会真实请求一次 https://example.com/）
#     LUMINA_TOOL_APPROVAL_TIMEOUT 建议 ≥ 30：第 5 步要在审批等待期间查事件（默认 10 秒也够，但机器慢时会挤）
#   - 本机有 node、curl、mysql 客户端（MYSQL_BIN / MYSQL_PASSWORD 覆盖）、redis-cli（REDIS_CLI 覆盖；不存在则跳过）
#   - 管理员账号 admin / admin123（ADMIN_USER / ADMIN_PASSWORD 覆盖）；AGENT_ID 默认 1，须是启用状态、未限定工具的 Agent
#   - APP_LOG 指向进程日志（可选）：结束时核对日志里没有"事件日志不可写"一类的告警
#   - PAUSE_BEFORE_APPROVAL=<秒>（可选）：第 6 步在批准前停一会儿，留出时间到推理链页目检"等待审批期间"的轨迹
#     （脚本会打印要打开的 trace）；要小于进程的审批超时
#
# 用法：bash scripts/journal/session_event_smoke.sh
#
# 说明：脚本自己建 2 个会话、1 个"另一个租户"的只读用户（直接写库：租户 2 + 只有 agent:trace 的角色，
#       密码哈希复用管理员的）、1 个没有任何权限的用户，结束时清理本次产生的全部数据（CLEANUP=0 保留现场）。
set -u
BASE=${BASE:-http://127.0.0.1:8080}
ADMIN_USER=${ADMIN_USER:-admin}
ADMIN_PASSWORD=${ADMIN_PASSWORD:-admin123}
AGENT_ID=${AGENT_ID:-1}
MYSQL_BIN=${MYSQL_BIN:-"/c/Program Files/MySQL/MySQL Server 8.0/bin/mysql.exe"}
MYSQL_PASSWORD=${MYSQL_PASSWORD:-123456}
REDIS_CLI=${REDIS_CLI:-/d/Redis/redis-cli.exe}
APP_LOG=${APP_LOG:-}
OTHER_TENANT=${OTHER_TENANT:-2}
CLEANUP=${CLEANUP:-1}
PAUSE_BEFORE_APPROVAL=${PAUSE_BEFORE_APPROVAL:-0}
WORK=$(mktemp -d)
trap 'rm -rf "$WORK"' EXIT
OUT="$WORK/out.json"
touch "$WORK/mem-before.txt" "$WORK/mem-after.txt" "$WORK/state-before.txt" "$WORK/state-after.txt"
# SDK 的 Agent 状态键（lumina:agent:state:*）：v3.15.0 起引擎不再接 AgentStateStore（会话历史只由引擎加载），
# 任何执行都不该写。开工前记一份，结束时新出现的键全部删掉（兜底历史版本留下的键）
state_keys() { [ -x "$REDIS_CLI" ] && "$REDIS_CLI" keys 'lumina:agent:state:*' 2>/dev/null | tr -d '\r' | sort; }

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
# events.js: stdin 为事件接口的 JSON；校验 seq 从 1 起连续且与接口数组顺序一致
cat > "$WORK/events.js" <<'EOF'
let d = '';
process.stdin.on('data', c => d += c).on('end', () => {
  const v = JSON.parse(d); const list = v.data || [];
  const contiguous = list.every((e, i) => e.seq === i + 1);
  console.log(contiguous ? 'yes' : 'no');
});
EOF
events_contiguous() { node "$WORK/events.js" < "$OUT"; }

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
urlenc() { node -e 'process.stdout.write(encodeURIComponent(process.argv[1]))' "$1"; }
runs_api() { api GET "/api/v1/agents/session-events/runs?turnId=$1"; }
events_api() { api GET "/api/v1/agents/session-events?runId=$1"; }
context_api() { api GET "/api/v1/agents/session-events/context?turnId=$1"; }

finish() { echo; echo "passed: $pass, failed: $fail"; [ "$fail" = 0 ]; }
abort() { bad "$1"; cleanup; finish; exit 1; }

JWT="" X_JWT="" X_USER_ID="" X_ROLE_ID="" N_JWT="" N_USER_ID="" N_ROLE_ID=""
CONV_A="" TRACE_A="" TRACE_SYNC="" TASK="" SSE_PID="" SMOKE_START="" BASELINES_READY=0
BEFORE_AUDIT=0 BEFORE_RUN=0 BEFORE_EVENT=0 BEFORE_TASK=0 BEFORE_CONV=0 BEFORE_MSG=0 BEFORE_TRACE=0
BEFORE_USAGE=0 BEFORE_APPROVAL=0 BEFORE_USERS=0 BEFORE_ROLES=0 BEFORE_USER_ROLE=0 BEFORE_ROLE_PERM=0

cleanup() {
  [ "$CLEANUP" = "1" ] || { echo "  SKIP  CLEANUP=0，保留现场"; return; }
  [ -n "$SSE_PID" ] && kill "$SSE_PID" 2>/dev/null
  # 没有 permissions 的用户走接口删（撤销会话、清身份快照），再物理清掉逻辑删除行
  if [ -n "$N_USER_ID" ]; then
    [ -n "$N_JWT" ] && call "$N_JWT" POST /api/v1/base/auth/logout >/dev/null
    api DELETE "/api/v1/base/users/$N_USER_ID" >/dev/null
    [ -n "$N_ROLE_ID" ] && api DELETE "/api/v1/base/roles/$N_ROLE_ID" >/dev/null
    sql "DELETE FROM lumina_user_role WHERE user_id = $N_USER_ID;
         DELETE FROM lumina_user WHERE user_id = $N_USER_ID;
         DELETE FROM lumina_role_permission WHERE role_id = $N_ROLE_ID;
         DELETE FROM lumina_role WHERE role_id = $N_ROLE_ID;" >/dev/null
  fi
  # 另一个租户的用户是直接写库建的，撤销会话后物理删除
  if [ -n "$X_USER_ID" ]; then
    [ -n "$X_JWT" ] && call "$X_JWT" POST /api/v1/base/auth/logout >/dev/null
    sql "DELETE FROM lumina_user_role WHERE user_id = $X_USER_ID;
         DELETE FROM lumina_user WHERE user_id = $X_USER_ID;
         DELETE FROM lumina_role_permission WHERE role_id = $X_ROLE_ID;
         DELETE FROM lumina_role WHERE role_id = $X_ROLE_ID;" >/dev/null
  fi
  [ "$BASELINES_READY" = "1" ] || return
  # 事件行只能按 run 找：先删本次 Run 下的事件，再删 Run 行，最后兜底删掉残留的事件行
  sql "DELETE e FROM lumina_session_event e JOIN lumina_session_run r ON r.run_id = e.run_id WHERE r.id > $BEFORE_RUN;
       DELETE FROM lumina_session_event WHERE id > $BEFORE_EVENT;
       DELETE FROM lumina_session_run WHERE id > $BEFORE_RUN;
       DELETE FROM lumina_tool_approval WHERE create_time > '$SMOKE_START' OR (conversation_uuid IS NOT NULL AND conversation_uuid = '$CONV_A');
       DELETE FROM lumina_tool_usage WHERE id > $BEFORE_USAGE;
       DELETE m FROM lumina_message m JOIN lumina_conversation c ON c.conversation_id = m.conversation_id
         WHERE c.conversation_id > $BEFORE_CONV;
       DELETE FROM lumina_conversation WHERE conversation_id > $BEFORE_CONV;
       DELETE FROM lumina_agent_trace WHERE trace_id > $BEFORE_TRACE;
       DELETE FROM lumina_agent_task WHERE id > $BEFORE_TASK;
       DELETE FROM lumina_audit_log WHERE audit_id > $BEFORE_AUDIT;" >/dev/null
  if [ -x "$REDIS_CLI" ]; then
    "$REDIS_CLI" keys 'lumina:agent:memory:*' 2>/dev/null | tr -d '\r' | sort > "$WORK/mem-after.txt"
    comm -13 "$WORK/mem-before.txt" "$WORK/mem-after.txt" | xargs -r "$REDIS_CLI" del >/dev/null 2>&1
    "$REDIS_CLI" keys 'lumina:agent:state:*' 2>/dev/null | tr -d '\r' | sort > "$WORK/state-after.txt"
    comm -13 "$WORK/state-before.txt" "$WORK/state-after.txt" | xargs -r "$REDIS_CLI" del >/dev/null 2>&1
  fi
}

echo "== 1. 登录 + 基线"
BEFORE_AUDIT=$(sql "SELECT COALESCE(MAX(audit_id),0) FROM lumina_audit_log")   # 登录本身会写审计：基线取在登录之前
status=$(printf '{"username":"%s","password":"%s"}' "$ADMIN_USER" "$ADMIN_PASSWORD" | call "" POST /api/v1/base/auth/login --data-binary @-)
JWT=$(jp data.token)
check "login" 200 "$status"
[ -n "$JWT" ] || abort "login returned no token: $(raw | cut -c1-200)"
ADMIN_USER_ID=$(sql "SELECT user_id FROM lumina_user WHERE username = '$ADMIN_USER' AND tenant_id = 0")
[ -n "$ADMIN_USER_ID" ] && ok "admin user id $ADMIN_USER_ID" || abort "admin user not found"
SMOKE_START=$(sql "SELECT DATE_FORMAT(NOW(3), '%Y-%m-%d %H:%i:%s.%f')")
BEFORE_RUN=$(sql "SELECT COALESCE(MAX(id),0) FROM lumina_session_run")
BEFORE_EVENT=$(sql "SELECT COALESCE(MAX(id),0) FROM lumina_session_event")
BEFORE_TASK=$(sql "SELECT COALESCE(MAX(id),0) FROM lumina_agent_task")
BEFORE_CONV=$(sql "SELECT COALESCE(MAX(conversation_id),0) FROM lumina_conversation")
BEFORE_MSG=$(sql "SELECT COALESCE(MAX(message_id),0) FROM lumina_message")
BEFORE_TRACE=$(sql "SELECT COALESCE(MAX(trace_id),0) FROM lumina_agent_trace")
BEFORE_USAGE=$(sql "SELECT COALESCE(MAX(id),0) FROM lumina_tool_usage")
BEFORE_APPROVAL=$(sql "SELECT COUNT(*) FROM lumina_tool_approval")
BEFORE_USERS=$(sql "SELECT COUNT(*) FROM lumina_user")
BEFORE_ROLES=$(sql "SELECT COUNT(*) FROM lumina_role")
BEFORE_USER_ROLE=$(sql "SELECT COUNT(*) FROM lumina_user_role")
BEFORE_ROLE_PERM=$(sql "SELECT COUNT(*) FROM lumina_role_permission")
[ -x "$REDIS_CLI" ] && "$REDIS_CLI" keys 'lumina:agent:memory:*' 2>/dev/null | tr -d '\r' | sort > "$WORK/mem-before.txt"
state_keys > "$WORK/state-before.txt"
BASELINES_READY=1
check "agent $AGENT_ID is enabled" 1 "$(sql "SELECT status FROM lumina_agent WHERE agent_id = $AGENT_ID")"

echo "== 2. V69 表结构"
check "flyway 69 applied" 1 "$(sql "SELECT success FROM flyway_schema_history WHERE version = '69'")"
check "lumina_session_run columns" \
  "id tenant_id turn_id run_id run_no agent_id agent_name agent_type conversation_uuid task_uuid user_id kind resumed_from_run_id resumed_by status incomplete create_time finish_time" \
  "$(sql "SELECT GROUP_CONCAT(COLUMN_NAME ORDER BY ORDINAL_POSITION SEPARATOR ' ') FROM information_schema.COLUMNS WHERE TABLE_SCHEMA = 'lumina_dev' AND TABLE_NAME = 'lumina_session_run'")"
check "lumina_session_event columns" \
  "id tenant_id turn_id run_id run_no seq event_type message_id tool_call_id model_visible payload agent_id conversation_uuid task_uuid user_id create_time" \
  "$(sql "SELECT GROUP_CONCAT(COLUMN_NAME ORDER BY ORDINAL_POSITION SEPARATOR ' ') FROM information_schema.COLUMNS WHERE TABLE_SCHEMA = 'lumina_dev' AND TABLE_NAME = 'lumina_session_event'")"
check "run: run_id unique" 1 "$(sql "SELECT COUNT(DISTINCT INDEX_NAME) FROM information_schema.STATISTICS WHERE TABLE_SCHEMA = 'lumina_dev' AND TABLE_NAME = 'lumina_session_run' AND NON_UNIQUE = 0 AND COLUMN_NAME = 'run_id' AND SEQ_IN_INDEX = 1")"
check "run: (turn_id, run_no) unique" "turn_id run_no" "$(sql "SELECT GROUP_CONCAT(COLUMN_NAME ORDER BY SEQ_IN_INDEX SEPARATOR ' ') FROM information_schema.STATISTICS WHERE TABLE_SCHEMA = 'lumina_dev' AND TABLE_NAME = 'lumina_session_run' AND INDEX_NAME = 'uk_session_run_turn_no'")"
check "event: (run_id, seq) unique" "run_id seq" "$(sql "SELECT GROUP_CONCAT(COLUMN_NAME ORDER BY SEQ_IN_INDEX SEPARATOR ' ') FROM information_schema.STATISTICS WHERE TABLE_SCHEMA = 'lumina_dev' AND TABLE_NAME = 'lumina_session_event' AND INDEX_NAME = 'uk_session_event_run_seq' AND NON_UNIQUE = 0")"
check "event: payload is JSON" json "$(sql "SELECT DATA_TYPE FROM information_schema.COLUMNS WHERE TABLE_SCHEMA = 'lumina_dev' AND TABLE_NAME = 'lumina_session_event' AND COLUMN_NAME = 'payload'")"
check "event: (tenant_id, create_time) indexed" "tenant_id create_time" "$(sql "SELECT GROUP_CONCAT(COLUMN_NAME ORDER BY SEQ_IN_INDEX SEPARATOR ' ') FROM information_schema.STATISTICS WHERE TABLE_SCHEMA = 'lumina_dev' AND TABLE_NAME = 'lumina_session_event' AND INDEX_NAME = 'idx_session_event_tenant_time'")"
check "event: create_time indexed (retention cleanup)" "create_time" "$(sql "SELECT GROUP_CONCAT(COLUMN_NAME ORDER BY SEQ_IN_INDEX SEPARATOR ' ') FROM information_schema.STATISTICS WHERE TABLE_SCHEMA = 'lumina_dev' AND TABLE_NAME = 'lumina_session_event' AND INDEX_NAME = 'idx_session_event_time'")"
check "run: (tenant_id, create_time) indexed" "tenant_id create_time" "$(sql "SELECT GROUP_CONCAT(COLUMN_NAME ORDER BY SEQ_IN_INDEX SEPARATOR ' ') FROM information_schema.STATISTICS WHERE TABLE_SCHEMA = 'lumina_dev' AND TABLE_NAME = 'lumina_session_run' AND INDEX_NAME = 'idx_session_run_tenant_time'")"
check "both tables carry tenant_id" 2 "$(sql "SELECT COUNT(DISTINCT TABLE_NAME) FROM information_schema.COLUMNS WHERE TABLE_SCHEMA = 'lumina_dev' AND TABLE_NAME IN ('lumina_session_run','lumina_session_event') AND COLUMN_NAME = 'tenant_id'")"

echo "== 3. 同步执行（真实模型，带只读工具调用）"
# 模型对"要不要调工具"并不总是听话（系统提示里带当前时间时尤其容易直接作答）：这一步只要求拿到一条真实轨迹；
# 工具循环的结构性断言收在 run_tool_loop_checks 里，这一步有工具调用就跑，第 6 步的审批调用必定触发工具、再跑一遍
TOOL_MARK="837219"
TOOL_PROMPT="Use the util.calculate tool to compute (837219 * 491573 + 6266) / 7 with 4 decimal places. Do not do the arithmetic yourself: call the tool and reply with only the number it returns."
run_with_tool() { # prompt 尝试序号 → 结果写进 TRACE_SYNC / TOOL_CALLS / TOOL_MARK（不走标准输出：断言的 PASS 行也在里面）
  local mark status
  mark=$(sql "SELECT COALESCE(MAX(trace_id),0) FROM lumina_agent_trace")
  status=$(printf '{"task":"%s","sessionMode":"BUILD"}' "$1" | api POST "/api/v1/agents/$AGENT_ID/execute" --max-time 180 --data-binary @-)
  check "sync execute (attempt $2)" 200 "$status"
  [ -n "$(jp data)" ] && ok "agent answered: $(jp data | cut -c1-80)" || bad "empty answer: $(raw | cut -c1-200)"
  TRACE_SYNC=$(sql "SELECT trace_uuid FROM lumina_agent_trace WHERE trace_id > $mark AND agent_id = $AGENT_ID ORDER BY trace_id DESC LIMIT 1")
  [ -n "$TRACE_SYNC" ] || abort "no trace row for the sync run"
  TOOL_CALLS=$(sql "SELECT COUNT(*) FROM lumina_session_event WHERE run_id = '$TRACE_SYNC' AND event_type = 'TOOL_CALL_STARTED'")
}
run_with_tool "$TOOL_PROMPT" 1
if [ "${TOOL_CALLS:-0}" = "0" ]; then
  # 没调工具也是一条合法的轨迹（没有工具事件）：落盘必须照样自洽，再换一个提示重试一次
  check "no-tool run: events are still a consistent sequence" "RUN_STARTED MODEL_INPUT MODEL_CALL_FINISHED CHECKPOINT RUN_FINISHED" "$(sql "SELECT GROUP_CONCAT(event_type ORDER BY seq SEPARATOR ' ') FROM lumina_session_event WHERE run_id = '$TRACE_SYNC'")"
  check "no-tool run: finished successfully" "SUCCESS|1|0|false" "$(sql "SELECT CONCAT_WS('|', JSON_UNQUOTE(JSON_EXTRACT(payload, '$.status')), JSON_EXTRACT(payload, '$.modelCalls'), JSON_EXTRACT(payload, '$.toolCalls'), JSON_EXTRACT(payload, '$.incomplete')) FROM lumina_session_event WHERE run_id = '$TRACE_SYNC' AND event_type = 'RUN_FINISHED'")"
  ok "note: the model answered without calling the tool on attempt 1; retrying once with another tool"
  TOOL_MARK="getCurrentTime"
  run_with_tool "Call the util.getCurrentTime tool to get the current time, then tell me the time in one short sentence." 2
fi
ok "trace recorded $TRACE_SYNC"
TOOL_NAME=$(sql "SELECT JSON_UNQUOTE(JSON_EXTRACT(payload, '$.toolName')) FROM lumina_session_event WHERE run_id = '$TRACE_SYNC' AND event_type = 'TOOL_CALL_STARTED' ORDER BY seq LIMIT 1")
ok "sample: tool calls=$TOOL_CALLS tool=$TOOL_NAME"

run_tool_loop_checks() { # runId —— 一条确实发生过工具调用的轨迹：工具事件、增量编码、结果回灌
  local r=$1
  ge "  events: at least one tool call" 1 "$(sql "SELECT COUNT(*) FROM lumina_session_event WHERE run_id = '$r' AND event_type = 'TOOL_CALL_STARTED'")"
  contains "  events: tool names recorded on the intent" "util." "$(sql "SELECT GROUP_CONCAT(DISTINCT JSON_UNQUOTE(JSON_EXTRACT(payload, '$.toolName'))) FROM lumina_session_event WHERE run_id = '$r' AND event_type = 'TOOL_CALL_STARTED'")"
  check "  events: every started tool call has a result" 0 "$(sql "SELECT COUNT(*) FROM lumina_session_event s WHERE s.run_id = '$r' AND s.event_type = 'TOOL_CALL_STARTED' AND NOT EXISTS (SELECT 1 FROM lumina_session_event f WHERE f.run_id = s.run_id AND f.tool_call_id = s.tool_call_id AND f.event_type IN ('TOOL_CALL_FINISHED','TOOL_CALL_FAILED'))")"
  ge "  events: at least two model calls (tool loop)" 2 "$(sql "SELECT COUNT(*) FROM lumina_session_event WHERE run_id = '$r' AND event_type = 'MODEL_INPUT'")"
  check "  model input: later calls send only the suffix (keep < count)" 0 "$(sql "SELECT COUNT(*) FROM lumina_session_event WHERE run_id = '$r' AND event_type = 'MODEL_INPUT' AND JSON_EXTRACT(payload, '$.call') > 1 AND JSON_EXTRACT(payload, '$.keep') >= JSON_EXTRACT(payload, '$.count')")"
  check "  model input: stored messages == count - keep" 0 "$(sql "SELECT COUNT(*) FROM lumina_session_event WHERE run_id = '$r' AND event_type = 'MODEL_INPUT' AND JSON_LENGTH(payload, '$.messages') <> JSON_EXTRACT(payload, '$.count') - JSON_EXTRACT(payload, '$.keep')")"
  check "  model input: count grows with the loop (results are fed back)" 1 "$(sql "SELECT (SELECT JSON_EXTRACT(payload, '$.count') FROM lumina_session_event WHERE run_id = '$r' AND event_type = 'MODEL_INPUT' ORDER BY seq DESC LIMIT 1) > (SELECT JSON_EXTRACT(payload, '$.count') FROM lumina_session_event WHERE run_id = '$r' AND event_type = 'MODEL_INPUT' ORDER BY seq LIMIT 1)")"
  check "  model input: the tool result is fed back as a TOOL message" 1 "$(sql "SELECT COUNT(*) FROM lumina_session_event WHERE run_id = '$r' AND event_type = 'MODEL_INPUT' AND JSON_EXTRACT(payload, '$.call') > 1 AND JSON_SEARCH(payload, 'one', 'TOOL', NULL, '$.messages[*].role') IS NOT NULL")"
  check "  tool call started: the call's input is stored" 1 "$(sql "SELECT COUNT(*) >= 1 FROM lumina_session_event WHERE run_id = '$r' AND event_type = 'TOOL_CALL_STARTED' AND JSON_EXTRACT(payload, '$.input') IS NOT NULL")"
  check "  tool call started: linked to the assistant message that asked for it" 1 "$(sql "SELECT COUNT(*) >= 1 FROM lumina_session_event WHERE run_id = '$r' AND event_type = 'TOOL_CALL_STARTED' AND message_id IS NOT NULL")"
  check "  tool call finished: state, result text, duration" 1 "$(sql "SELECT COUNT(*) >= 1 FROM lumina_session_event WHERE run_id = '$r' AND event_type = 'TOOL_CALL_FINISHED' AND JSON_UNQUOTE(JSON_EXTRACT(payload, '$.state')) IS NOT NULL AND CHAR_LENGTH(JSON_UNQUOTE(JSON_EXTRACT(payload, '$.resultText'))) > 0 AND JSON_EXTRACT(payload, '$.durationMs') >= 0")"
  check "  write-ahead: intent is stored no later than its result" 0 "$(sql "SELECT COUNT(*) FROM lumina_session_event s JOIN lumina_session_event f ON f.run_id = s.run_id AND f.tool_call_id = s.tool_call_id AND f.event_type IN ('TOOL_CALL_FINISHED','TOOL_CALL_FAILED') WHERE s.run_id = '$r' AND s.event_type = 'TOOL_CALL_STARTED' AND s.create_time > f.create_time")"
  check "  events: a checkpoint is written when the loop is clean" 1 "$(sql "SELECT COUNT(*) >= 1 FROM lumina_session_event WHERE run_id = '$r' AND event_type = 'CHECKPOINT'")"
}

check "run row: one per execution" 1 "$(sql "SELECT COUNT(*) FROM lumina_session_run WHERE run_id = '$TRACE_SYNC'")"
check "run row: initial run, number 1" "1|INITIAL" "$(sql "SELECT CONCAT_WS('|', run_no, kind) FROM lumina_session_run WHERE run_id = '$TRACE_SYNC'")"
check "run row: finished successfully, complete" "SUCCESS|0" "$(sql "SELECT CONCAT_WS('|', status, incomplete) FROM lumina_session_run WHERE run_id = '$TRACE_SYNC'")"
check "run row: interactive turn = own trace" 1 "$(sql "SELECT turn_id = run_id FROM lumina_session_run WHERE run_id = '$TRACE_SYNC'")"
check "run row: tenant / agent / requester" "0|$AGENT_ID|$ADMIN_USER_ID" "$(sql "SELECT CONCAT_WS('|', tenant_id, agent_id, user_id) FROM lumina_session_run WHERE run_id = '$TRACE_SYNC'")"
check "run row: no task for interactive runs" 1 "$(sql "SELECT task_uuid IS NULL FROM lumina_session_run WHERE run_id = '$TRACE_SYNC'")"
[ -n "$(sql "SELECT finish_time FROM lumina_session_run WHERE run_id = '$TRACE_SYNC'")" ] && ok "run row: finish_time recorded" || bad "run row: finish_time is empty"
EVENTS_SYNC=$(sql "SELECT COUNT(*) FROM lumina_session_event WHERE run_id = '$TRACE_SYNC'")
if [ "$TOOL_CALLS" = "0" ]; then
  # 无工具轨迹：RUN_STARTED → MODEL_INPUT → MODEL_CALL_FINISHED → CHECKPOINT → RUN_FINISHED
  check "events written (no tool call)" 5 "$EVENTS_SYNC"
else
  ge "events written" 8 "$EVENTS_SYNC"
fi
check "events: seq starts at 1 and is contiguous" "1|$EVENTS_SYNC|$EVENTS_SYNC" "$(sql "SELECT CONCAT_WS('|', MIN(seq), MAX(seq), COUNT(DISTINCT seq)) FROM lumina_session_event WHERE run_id = '$TRACE_SYNC'")"
check "events: first is RUN_STARTED, last is RUN_FINISHED" "RUN_STARTED RUN_FINISHED" "$(sql "SELECT GROUP_CONCAT(event_type ORDER BY seq SEPARATOR ' ') FROM lumina_session_event WHERE run_id = '$TRACE_SYNC' AND seq IN (1, (SELECT MAX(seq) FROM lumina_session_event WHERE run_id = '$TRACE_SYNC'))")"
check "events: all rows carry the run's tenant and turn" 0 "$(sql "SELECT COUNT(*) FROM lumina_session_event WHERE run_id = '$TRACE_SYNC' AND (tenant_id <> 0 OR turn_id <> '$TRACE_SYNC' OR run_no <> 1)")"
check "events: one model-call-finished per model input" 0 "$(sql "SELECT (SELECT COUNT(*) FROM lumina_session_event WHERE run_id = '$TRACE_SYNC' AND event_type = 'MODEL_INPUT') - (SELECT COUNT(*) FROM lumina_session_event WHERE run_id = '$TRACE_SYNC' AND event_type = 'MODEL_CALL_FINISHED')")"
MODEL_INPUTS=$(sql "SELECT COUNT(*) FROM lumina_session_event WHERE run_id = '$TRACE_SYNC' AND event_type = 'MODEL_INPUT'")
check "events: no failed tool call on the happy path" 0 "$(sql "SELECT COUNT(*) FROM lumina_session_event WHERE run_id = '$TRACE_SYNC' AND event_type = 'TOOL_CALL_FAILED'")"
check "events: a checkpoint is written when the loop is clean" 1 "$(sql "SELECT COUNT(*) >= 1 FROM lumina_session_event WHERE run_id = '$TRACE_SYNC' AND event_type = 'CHECKPOINT'")"
check "model input: the tool list the model saw is recorded" 1 "$(sql "SELECT JSON_LENGTH(payload, '$.tools.schemas') > 0 FROM lumina_session_event WHERE run_id = '$TRACE_SYNC' AND event_type = 'MODEL_INPUT' ORDER BY seq LIMIT 1")"
check "model input: first call is the full input" "1|0" "$(sql "SELECT CONCAT_WS('|', JSON_EXTRACT(payload, '$.call'), JSON_EXTRACT(payload, '$.keep')) FROM lumina_session_event WHERE run_id = '$TRACE_SYNC' AND event_type = 'MODEL_INPUT' ORDER BY seq LIMIT 1")"
check "model input: stored messages == count - keep" 0 "$(sql "SELECT COUNT(*) FROM lumina_session_event WHERE run_id = '$TRACE_SYNC' AND event_type = 'MODEL_INPUT' AND JSON_LENGTH(payload, '$.messages') <> JSON_EXTRACT(payload, '$.count') - JSON_EXTRACT(payload, '$.keep')")"
check "model input: message roles are SYSTEM then USER" "SYSTEM|USER" "$(sql "SELECT CONCAT_WS('|', JSON_UNQUOTE(JSON_EXTRACT(payload, '$.messages[0].role')), JSON_UNQUOTE(JSON_EXTRACT(payload, '$.messages[1].role'))) FROM lumina_session_event WHERE run_id = '$TRACE_SYNC' AND event_type = 'MODEL_INPUT' ORDER BY seq LIMIT 1")"
check "model input: the user's task is in the input" 1 "$(sql "SELECT COUNT(*) FROM lumina_session_event WHERE run_id = '$TRACE_SYNC' AND event_type = 'MODEL_INPUT' AND seq = (SELECT MIN(seq) FROM lumina_session_event WHERE run_id = '$TRACE_SYNC' AND event_type = 'MODEL_INPUT') AND payload LIKE '%$TOOL_MARK%'")"
check "model call finished: usage and duration recorded" 0 "$(sql "SELECT COUNT(*) FROM lumina_session_event WHERE run_id = '$TRACE_SYNC' AND event_type = 'MODEL_CALL_FINISHED' AND (JSON_EXTRACT(payload, '$.usage.total') <= 0 OR JSON_EXTRACT(payload, '$.durationMs') < 0 OR JSON_EXTRACT(payload, '$.message') IS NULL)")"
check "model call finished: the full assistant message is stored (blocks)" 1 "$(sql "SELECT JSON_LENGTH(payload, '$.message.blocks') >= 1 FROM lumina_session_event WHERE run_id = '$TRACE_SYNC' AND event_type = 'MODEL_CALL_FINISHED' ORDER BY seq LIMIT 1")"
check "run finished: status / counters / completeness / no unfinished calls" "SUCCESS|$MODEL_INPUTS|$TOOL_CALLS|false|0" "$(sql "SELECT CONCAT_WS('|', JSON_UNQUOTE(JSON_EXTRACT(payload, '$.status')), JSON_EXTRACT(payload, '$.modelCalls'), JSON_EXTRACT(payload, '$.toolCalls'), JSON_EXTRACT(payload, '$.incomplete'), JSON_LENGTH(payload, '$.unfinishedToolCalls')) FROM lumina_session_event WHERE run_id = '$TRACE_SYNC' AND event_type = 'RUN_FINISHED'")"
check "run finished: the final answer is archived" 1 "$(sql "SELECT CHAR_LENGTH(JSON_UNQUOTE(JSON_EXTRACT(payload, '$.outputText'))) > 0 FROM lumina_session_event WHERE run_id = '$TRACE_SYNC' AND event_type = 'RUN_FINISHED'")"
check "run started: the input text is archived" 1 "$(sql "SELECT payload LIKE '%$TOOL_MARK%' FROM lumina_session_event WHERE run_id = '$TRACE_SYNC' AND event_type = 'RUN_STARTED'")"
check "model_visible flag: only content the model saw" 0 "$(sql "SELECT COUNT(*) FROM lumina_session_event WHERE run_id = '$TRACE_SYNC' AND model_visible <> (event_type IN ('MODEL_INPUT','MODEL_CALL_FINISHED','TOOL_CALL_STARTED','TOOL_CALL_FINISHED','TOOL_CALL_FAILED'))")"
check "events: create_time never goes backwards" 0 "$(sql "SELECT COUNT(*) FROM lumina_session_event a JOIN lumina_session_event b ON b.run_id = a.run_id AND b.seq = a.seq + 1 WHERE a.run_id = '$TRACE_SYNC' AND b.create_time < a.create_time")"
if [ "$TOOL_CALLS" -ge 1 ]; then
  run_tool_loop_checks "$TRACE_SYNC"
else
  echo "  SKIP  tool-loop structure for this sample (the model did not call the tool twice); it is verified on the approval run in step 6"
fi
# 无会话的执行不带任何历史：模型第一次收到的输入里不能有别的执行留下的助手 / 工具消息，也不该写 Agent 状态
FIRST_INPUT=$(sql "SELECT MIN(seq) FROM lumina_session_event WHERE run_id = '$TRACE_SYNC' AND event_type = 'MODEL_INPUT'")
check "first model input: no history left by other executions" "0|SYSTEM" "$(sql "SELECT CONCAT_WS('|', (SELECT COUNT(*) FROM lumina_session_event WHERE run_id = '$TRACE_SYNC' AND seq = $FIRST_INPUT AND (JSON_SEARCH(payload, 'one', 'ASSISTANT', NULL, '\$.messages[*].role') IS NOT NULL OR JSON_SEARCH(payload, 'one', 'TOOL', NULL, '\$.messages[*].role') IS NOT NULL)), (SELECT JSON_UNQUOTE(JSON_EXTRACT(payload, '\$.messages[0].role')) FROM lumina_session_event WHERE run_id = '$TRACE_SYNC' AND seq = $FIRST_INPUT))")"
ok "first model input: $(sql "SELECT CONCAT(JSON_EXTRACT(payload, '\$.count'), ' messages: ', JSON_UNQUOTE(JSON_EXTRACT(payload, '\$.messages[*].role'))) FROM lumina_session_event WHERE run_id = '$TRACE_SYNC' AND seq = $FIRST_INPUT")"
state_keys > "$WORK/state-now.txt"
check "conversation-less execution writes no agent state" 0 "$(comm -13 "$WORK/state-before.txt" "$WORK/state-now.txt" | grep -c .)"

echo "== 4. 查询接口"
status=$(runs_api "$TRACE_SYNC")
check "GET /runs" 200 "$status"
check "  one run" 1 "$(jp 'eval:v.data.length')"
check "  run id / number / kind" "$TRACE_SYNC|1|INITIAL" "$(jp 'eval:[v.data[0].runId, v.data[0].runNo, v.data[0].kind].join("|")')"
check "  status / incomplete" "SUCCESS|false" "$(jp 'eval:[v.data[0].status, v.data[0].incomplete].join("|")')"
check "  counters from RUN_FINISHED" "$MODEL_INPUTS|$TOOL_CALLS" "$(jp 'eval:[v.data[0].modelCalls, v.data[0].toolCalls].join("|")')"
check "  no unfinished tool calls" 0 "$(jp 'eval:v.data[0].unfinishedToolCalls.length')"
check "  agent / requester" "$(sql "SELECT CONCAT(agent_name, '|', $ADMIN_USER_ID) FROM lumina_agent WHERE agent_id = $AGENT_ID")" "$(jp 'eval:[v.data[0].agentName, v.data[0].userId].join("|")')"
status=$(events_api "$TRACE_SYNC")
check "GET / (events)" 200 "$status"
check "  all events, in order" "$EVENTS_SYNC|yes" "$(jp 'eval:v.data.length')|$(events_contiguous)"
check "  seq / runId / type of the first row" "1|$TRACE_SYNC|RUN_STARTED" "$(jp 'eval:[v.data[0].seq, v.data[0].runId, v.data[0].eventType].join("|")')"
check "  payload comes back as a JSON object" "object" "$(jp 'eval:typeof v.data[1].payload')"
check "  tool call rows carry the tool call id (and only they do)" "true|true|$(sql "SELECT COUNT(*) FROM lumina_session_event WHERE run_id = '$TRACE_SYNC' AND event_type IN ('TOOL_CALL_STARTED', 'TOOL_CALL_FINISHED', 'TOOL_CALL_FAILED')")" "$(jp 'eval:(() => { const t = ["TOOL_CALL_STARTED", "TOOL_CALL_FINISHED", "TOOL_CALL_FAILED"]; return [v.data.filter(e => t.includes(e.eventType)).every(e => !!e.toolCallId), v.data.filter(e => !t.includes(e.eventType)).every(e => !e.toolCallId), v.data.filter(e => !!e.toolCallId).length].join("|"); })()')"
check "  modelVisible is a boolean" "boolean" "$(jp 'eval:typeof v.data[0].modelVisible')"
status=$(context_api "$TRACE_SYNC")
check "GET /context" 200 "$status"
check "  complete, nothing dropped, no gaps" "true|0|0" "$(jp 'eval:[v.data.complete, v.data.droppedBlocks, v.data.gaps.length].join("|")')"
check "  messageCount matches" "$(jp 'eval:v.data.messages.length')" "$(jp data.messageCount)"
ge "  at least system + user + assistant" 3 "$(jp 'eval:v.data.messages.length')"
check "  starts with the system prompt and the user's task" "SYSTEM|USER" "$(jp 'eval:[v.data.messages[0].role, v.data.messages[1].role].join("|")')"
contains "  the user's task is replayed" "$TOOL_MARK" "$(jp 'eval:v.data.messages[1].text')"
check "  nothing is synthesized on the happy path" 0 "$(jp 'eval:v.data.messages.filter(m => m.synthetic).length')"
if [ "$TOOL_CALLS" -ge 1 ]; then
  check "  the assistant's tool call is replayed" "$TOOL_NAME" "$(jp 'eval:v.data.messages.filter(m => m.role === "ASSISTANT" && m.toolCalls.length > 0).map(m => m.toolCalls[0].name).join(",")')"
  check "  the tool result is replayed with its state" "TOOL|SUCCESS" "$(jp 'eval:v.data.messages.filter(m => m.role === "TOOL").map(m => m.role + "|" + m.toolResult.state).join(",")')"
  check "  the tool result text is present" "true|$TOOL_CALLS" "$(jp 'eval:[v.data.messages.filter(m => m.role === "TOOL").every(m => (m.toolResult.text || "").length > 0), v.data.messages.filter(m => m.role === "TOOL").length].join("|")')"
else
  check "  no tool message is replayed for a no-tool run" 0 "$(jp 'eval:v.data.messages.filter(m => m.role === "TOOL").length')"
fi

echo "== 5. 异步任务：Turn = 任务 UUID"
status=$(printf '{"task":"Call the util.getCurrentTime tool and reply with the time in one short sentence."}' \
  | api POST "/api/v1/agents/$AGENT_ID/execute/async" --data-binary @-)
check "submit async task" 200 "$status"
TASK=$(jp data.taskUuid)
[ -n "$TASK" ] || abort "no task uuid: $(raw | cut -c1-200)"
for i in $(seq 1 120); do
  TASK_STATUS=$(api GET "/api/v1/agents/tasks/$TASK" >/dev/null; jp data.status)
  case "$TASK_STATUS" in RUNNING|PENDING|"") sleep 2 ;; *) break ;; esac
done
check "task finished" "COMPLETED" "$TASK_STATUS"
RUN_ASYNC=$(sql "SELECT run_id FROM lumina_session_run WHERE task_uuid = '$TASK'")
[ -n "$RUN_ASYNC" ] && ok "run recorded for the task: $RUN_ASYNC" || abort "no run row for the async task"
check "run row: turn is the task uuid" "$TASK|$TASK" "$(sql "SELECT CONCAT_WS('|', turn_id, task_uuid) FROM lumina_session_run WHERE run_id = '$RUN_ASYNC'")"
check "run row: run id is its own trace (not the task)" "1|$RUN_ASYNC" "$(sql "SELECT CONCAT_WS('|', run_id <> task_uuid, run_id) FROM lumina_session_run WHERE run_id = '$RUN_ASYNC'")"
check "run row: the trace exists" 1 "$(sql "SELECT COUNT(*) FROM lumina_agent_trace WHERE trace_uuid = '$RUN_ASYNC'")"
check "events carry the task uuid" 0 "$(sql "SELECT COUNT(*) FROM lumina_session_event WHERE run_id = '$RUN_ASYNC' AND (task_uuid <> '$TASK' OR turn_id <> '$TASK')")"
status=$(runs_api "$TASK")
check "GET /runs?turnId=<task>" 200 "$status"
check "  finds the task's run" "$RUN_ASYNC|1" "$(jp 'eval:[v.data[0].runId, v.data.length].join("|")')"
check "  run reports the task" "$TASK" "$(jp 'eval:v.data[0].taskUuid')"
status=$(context_api "$TASK")
check "GET /context?turnId=<task>" 200 "$status"
check "  complete" true "$(jp data.complete)"

echo "== 6. 写前日志：审批等待期间意图已落盘"
status=$(api POST "/api/v1/conversations?agentId=$AGENT_ID&title=journal-smoke-approve")
CONV_A=$(jp data.conversationUuid)
check "conversation for the approval path" 200 "$status"
[ -n "$CONV_A" ] || abort "no conversation uuid: $(raw | cut -c1-200)"
APPROVAL_PROMPT="Call the util.httpRequest tool to GET https://example.com/ and tell me in one short sentence whether the request succeeded. You must call the tool."
curl -s -N --max-time 240 -o "$WORK/sse_a.txt" -X POST \
  "$BASE/api/v1/agents/$AGENT_ID/execute/stream?task=$(urlenc "$APPROVAL_PROMPT")&conversationId=$CONV_A" \
  -H "Authorization: Bearer $JWT" -H "Accept: text/event-stream" &
SSE_PID=$!
APPROVAL_A=""; TRACE_A=""
for i in $(seq 1 90); do   # 最长 90s 等审批发起
  ROW=$(sql "SELECT CONCAT(approval_id, ' ', COALESCE(trace_uuid, '-')) FROM lumina_tool_approval WHERE conversation_uuid = '$CONV_A' AND status = 'PENDING' ORDER BY create_time LIMIT 1")
  [ -n "$ROW" ] && break
  sleep 1
done
read -r APPROVAL_A TRACE_A <<< "$ROW"
[ -n "$APPROVAL_A" ] && [ "$TRACE_A" != "-" ] && ok "approval requested: $APPROVAL_A (trace $TRACE_A)" || abort "no approval was requested: $(head -c 300 "$WORK/sse_a.txt" 2>/dev/null)"
# 此刻工具还没执行（在等审批）：意图必须已经在事件日志里
check "pending call: intent is on disk before execution" "1|0" "$(sql "SELECT CONCAT_WS('|', (SELECT COUNT(*) FROM lumina_session_event WHERE run_id = '$TRACE_A' AND event_type = 'TOOL_CALL_STARTED' AND JSON_UNQUOTE(JSON_EXTRACT(payload, '$.toolName')) = 'util.httpRequest'), (SELECT COUNT(*) FROM lumina_session_event WHERE run_id = '$TRACE_A' AND event_type IN ('TOOL_CALL_FINISHED','TOOL_CALL_FAILED')))")"
check "pending call: no result and no RUN_FINISHED yet" 0 "$(sql "SELECT COUNT(*) FROM lumina_session_event WHERE run_id = '$TRACE_A' AND event_type IN ('TOOL_CALL_FINISHED','TOOL_CALL_FAILED','RUN_FINISHED','CHECKPOINT')")"
check "pending call: the run is still RUNNING" RUNNING "$(sql "SELECT status FROM lumina_session_run WHERE run_id = '$TRACE_A'")"
status=$(context_api "$TRACE_A")
check "GET /context while waiting" 200 "$status"
check "  the dangling call is reported as an unknown-outcome gap" "1|util.httpRequest|unknown" "$(jp 'eval:[v.data.gaps.length, v.data.gaps[0].toolName, v.data.gaps[0].outcome].join("|")')"
contains "  the gap explains itself" "可能已执行" "$(jp 'eval:v.data.gaps[0].detail')"
check "  the missing result is synthesized and flagged" "TOOL|INTERRUPTED|unknown" "$(jp 'eval:(() => { const l = v.data.messages[v.data.messages.length - 1]; return [l.role, l.toolResult.state, l.synthetic].join("|"); })()')"
check "  no RUN_FINISHED, but the context so far is complete" true "$(jp data.complete)"
check "  events: the intent row is visible through the API" 1 "$(events_api "$TRACE_A" >/dev/null; jp 'eval:v.data.filter(e => e.eventType === "TOOL_CALL_STARTED").length')"
if [ "$PAUSE_BEFORE_APPROVAL" -gt 0 ]; then
  echo "  -- 暂停 ${PAUSE_BEFORE_APPROVAL}s 再批准：现在可以打开 $BASE/agent/trace?traceUuid=$TRACE_A 目检 --"
  sleep "$PAUSE_BEFORE_APPROVAL"
fi
# 批准这次调用（模型可能再调一次：流没结束前把这条会话下所有待审批的调用都批掉）
DECIDED=" "
for round in $(seq 1 6); do
  for id in $(sql "SELECT approval_id FROM lumina_tool_approval WHERE conversation_uuid = '$CONV_A' AND status = 'PENDING'"); do
    case "$DECIDED" in *" $id "*) continue ;; esac
    api POST "/api/v1/agents/tools/approvals/$id?approved=true" >/dev/null
    DECIDED="$DECIDED$id "
  done
  kill -0 "$SSE_PID" 2>/dev/null || break
  sleep 3
done
for i in $(seq 1 180); do kill -0 "$SSE_PID" 2>/dev/null || break; sleep 1; done
kill -0 "$SSE_PID" 2>/dev/null && bad "stream did not finish within the window" || ok "stream finished after approval"
check "approved call: the intent now has a result" 0 "$(sql "SELECT COUNT(*) FROM lumina_session_event s WHERE s.run_id = '$TRACE_A' AND s.event_type = 'TOOL_CALL_STARTED' AND NOT EXISTS (SELECT 1 FROM lumina_session_event f WHERE f.run_id = s.run_id AND f.tool_call_id = s.tool_call_id AND f.event_type IN ('TOOL_CALL_FINISHED','TOOL_CALL_FAILED'))")"
check "approved call: the result was recorded after the intent" 1 "$(sql "SELECT COUNT(*) >= 1 FROM lumina_session_event s JOIN lumina_session_event f ON f.run_id = s.run_id AND f.tool_call_id = s.tool_call_id AND f.event_type IN ('TOOL_CALL_FINISHED','TOOL_CALL_FAILED') WHERE s.run_id = '$TRACE_A' AND s.event_type = 'TOOL_CALL_STARTED' AND s.create_time <= f.create_time")"
contains "approved call: the result names the tool" "util.httpRequest" "$(sql "SELECT GROUP_CONCAT(DISTINCT JSON_UNQUOTE(JSON_EXTRACT(payload, '$.toolName'))) FROM lumina_session_event WHERE run_id = '$TRACE_A' AND event_type IN ('TOOL_CALL_FINISHED','TOOL_CALL_FAILED')")"
check "approved call: RUN_FINISHED written" 1 "$(sql "SELECT COUNT(*) FROM lumina_session_event WHERE run_id = '$TRACE_A' AND event_type = 'RUN_FINISHED'")"
check "approved call: run left RUNNING" 1 "$(sql "SELECT status <> 'RUNNING' FROM lumina_session_run WHERE run_id = '$TRACE_A'")"
check "approved call: run status matches RUN_FINISHED" "$(sql "SELECT status FROM lumina_session_run WHERE run_id = '$TRACE_A'")" "$(sql "SELECT JSON_UNQUOTE(JSON_EXTRACT(payload, '$.status')) FROM lumina_session_event WHERE run_id = '$TRACE_A' AND event_type = 'RUN_FINISHED'")"
status=$(context_api "$TRACE_A")
check "GET /context after the result" 200 "$status"
check "  no gaps left" 0 "$(jp 'eval:v.data.gaps.length')"
check "  nothing synthesized" 0 "$(jp 'eval:v.data.messages.filter(m => m.synthetic).length')"
check "  seq stays contiguous" yes "$(events_api "$TRACE_A" >/dev/null; events_contiguous)"
echo "  -- tool-loop structure on the approval run (this sample always has a tool call) --"
run_tool_loop_checks "$TRACE_A"
check "approval run: the tool result is recorded with its outcome" 1 "$(sql "SELECT COUNT(*) >= 1 FROM lumina_session_event WHERE run_id = '$TRACE_A' AND ((event_type = 'TOOL_CALL_FINISHED' AND JSON_UNQUOTE(JSON_EXTRACT(payload, '$.state')) IS NOT NULL) OR (event_type = 'TOOL_CALL_FAILED' AND JSON_EXTRACT(payload, '$.error') IS NOT NULL))")"

echo "== 7. 参数校验、跨租户隔离、权限"
status=$(api GET "/api/v1/agents/session-events/runs")
check "runs without turnId is rejected" 400 "$(jp code)"
status=$(api GET "/api/v1/agents/session-events/runs?turnId=")
check "runs with blank turnId is rejected" 400 "$(jp code)"
status=$(api GET "/api/v1/agents/session-events?runId=")
check "events with blank runId is rejected" 400 "$(jp code)"
status=$(api GET "/api/v1/agents/session-events/context?turnId=$(printf 'x%.0s' $(seq 1 65))")
check "context with an over-long turnId is rejected" 400 "$(jp code)"
status=$(api GET "/api/v1/agents/session-events/runs?turnId=$(printf 'x%.0s' $(seq 1 65))")
check "runs with an over-long turnId is rejected" 400 "$(jp code)"
status=$(runs_api "turn-does-not-exist")
check "unknown turn: runs -> 200" 200 "$status"
check "unknown turn: empty list" "[]" "$(jp data)"
status=$(events_api "run-does-not-exist")
check "unknown run: events -> empty" "[]" "$(jp data)"
status=$(context_api "turn-does-not-exist")
check "unknown turn: context says not_found" "false|not_found|0" "$(jp 'eval:[v.data.complete, v.data.incompleteReason, v.data.messageCount].join("|")')"
# 另一个租户的只读用户：有 agent:trace，但看不到租户 0 的轨迹
TRACE_PERM=$(sql "SELECT permission_id FROM lumina_permission WHERE permission_code = 'agent:trace'")
[ -n "$TRACE_PERM" ] && ok "permission in catalog: agent:trace=$TRACE_PERM" || abort "agent:trace missing from the catalog"
check "other tenant exists" 1 "$(sql "SELECT COUNT(*) FROM lumina_tenant WHERE tenant_id = $OTHER_TENANT")"
sql "INSERT INTO lumina_role (tenant_id, role_code, role_name, description, sort_order, status) VALUES ($OTHER_TENANT, 'SMOKE_JOURNAL_X', 'smoke journal reader', 'journal smoke', 0, 1);
     SET @r = LAST_INSERT_ID();
     INSERT INTO lumina_role_permission (role_id, permission_id) VALUES (@r, $TRACE_PERM);
     INSERT INTO lumina_user (tenant_id, username, password, nickname, status) SELECT $OTHER_TENANT, 'smoke_journal_x', password, 'smoke journal reader', 1 FROM lumina_user WHERE username = '$ADMIN_USER' AND tenant_id = 0;
     SET @u = LAST_INSERT_ID();
     INSERT INTO lumina_user_role (user_id, role_id) VALUES (@u, @r);
     SELECT @r, @u;" >/dev/null
read -r X_ROLE_ID X_USER_ID <<< "$(sql "SELECT CONCAT(r.role_id, ' ', u.user_id) FROM lumina_role r JOIN lumina_user_role ur ON ur.role_id = r.role_id JOIN lumina_user u ON u.user_id = ur.user_id WHERE r.role_code = 'SMOKE_JOURNAL_X' AND u.username = 'smoke_journal_x'")"
check "other-tenant user created" "$OTHER_TENANT|$OTHER_TENANT|1" "$(sql "SELECT CONCAT_WS('|', (SELECT tenant_id FROM lumina_user WHERE user_id = $X_USER_ID), (SELECT tenant_id FROM lumina_role WHERE role_id = $X_ROLE_ID), (SELECT COUNT(*) FROM lumina_role_permission WHERE role_id = $X_ROLE_ID))")"
status=$(printf '{"username":"smoke_journal_x","password":"%s","tenantId":%s}' "$ADMIN_PASSWORD" "$OTHER_TENANT" | call "" POST /api/v1/base/auth/login --data-binary @-)
X_JWT=$(jp data.token)
check "other-tenant user login" 200 "$status"
[ -n "$X_JWT" ] || abort "other-tenant user got no token: $(raw | cut -c1-200)"
check "the rows really exist for tenant 0" 1 "$(sql "SELECT COUNT(*) FROM lumina_session_run WHERE run_id = '$TRACE_SYNC' AND tenant_id = 0")"
status=$(call "$X_JWT" GET "/api/v1/agents/session-events/runs?turnId=$TRACE_SYNC")
check "other tenant: runs -> 200" 200 "$status"
check "other tenant: sees no runs" "[]" "$(jp data)"
status=$(call "$X_JWT" GET "/api/v1/agents/session-events?runId=$TRACE_SYNC")
check "other tenant: sees no events" "[]" "$(jp data)"
status=$(call "$X_JWT" GET "/api/v1/agents/session-events/context?turnId=$TRACE_SYNC")
check "other tenant: context is not_found for them" "false|not_found" "$(call "$X_JWT" GET "/api/v1/agents/session-events/context?turnId=$TRACE_SYNC" >/dev/null; jp 'eval:[v.data.complete, v.data.incompleteReason].join("|")')"
status=$(call "$X_JWT" GET "/api/v1/agents/session-events/runs?turnId=$TASK")
check "other tenant: the task's turn is invisible too" "[]" "$(jp data)"
# 没有任何权限的用户：接口一律 403
status=$(printf '{"roleCode":"SMOKE_JOURNAL_N","roleName":"smoke journal none","description":"journal smoke","permissionIds":[]}' | api POST /api/v1/base/roles --data-binary @-)
N_ROLE_ID=$(jp data)
check "create a role without permissions" 200 "$status"
[ -n "$N_ROLE_ID" ] || abort "no role id: $(raw | cut -c1-200)"
N_PASSWORD="Smoke$(date +%s)"
status=$(printf '{"username":"smoke_journal_n","password":"%s","nickname":"smoke journal none","roleIds":[%s]}' "$N_PASSWORD" "$N_ROLE_ID" | api POST /api/v1/base/users --data-binary @-)
N_USER_ID=$(jp data)
check "create a user holding only that role" 200 "$status"
[ -n "$N_USER_ID" ] || abort "no user id: $(raw | cut -c1-200)"
status=$(printf '{"username":"smoke_journal_n","password":"%s"}' "$N_PASSWORD" | call "" POST /api/v1/base/auth/login --data-binary @-)
N_JWT=$(jp data.token)
check "no-permission user login" 200 "$status"
status=$(api GET "/api/v1/agents/session-events/events?runId=$TRACE_SYNC")
check "unknown sub-path -> 404 (not a 500)" 404 "$(jp code)"
for path in "runs?turnId=$TRACE_SYNC" "context?turnId=$TRACE_SYNC" "events?runId=$TRACE_SYNC"; do
  # events?runId=… 是列表本体的查询串（不是子路径）：把 "…/events?" 换回 "…?"
  url="/api/v1/agents/session-events/$path"; url="${url/\/events\?/?}"
  status=$(call "$N_JWT" GET "$url")
  check "no agent:trace: ${path%%\?*} -> 403" 403 "$(jp code)"
  lacks "  no data leaks" "traceUuid\\|runId\\|messages" "$(raw | cut -c1-200)"
done
check "runs belong to real executions only (internal LLM calls open no run)" "equal|0" "$(sql "SELECT CONCAT_WS('|', IF((SELECT COUNT(*) FROM lumina_session_run WHERE id > $BEFORE_RUN) = (SELECT COUNT(*) FROM lumina_agent_trace WHERE trace_id > $BEFORE_TRACE AND agent_name NOT LIKE 'internal_llm%'), 'equal', 'DIFFERENT'), (SELECT COUNT(*) FROM lumina_session_run WHERE id > $BEFORE_RUN AND agent_name LIKE 'InternalLlm%'))")"
if [ -n "$APP_LOG" ]; then
  check "app log: no journal write failures" 0 "$(grep -a -c "事件日志不可写\|事件日志收尾失败\|工具调用意图写入事件日志失败" "$APP_LOG")"
fi

echo "== 8. 清理"
cleanup
check "run rows" "$BEFORE_RUN" "$(sql "SELECT COALESCE(MAX(id),0) FROM lumina_session_run")"
check "event rows" "$BEFORE_EVENT" "$(sql "SELECT COALESCE(MAX(id),0) FROM lumina_session_event")"
check "task rows" "$BEFORE_TASK" "$(sql "SELECT COALESCE(MAX(id),0) FROM lumina_agent_task")"
check "conversation rows" "$BEFORE_CONV" "$(sql "SELECT COALESCE(MAX(conversation_id),0) FROM lumina_conversation")"
check "message rows" "$BEFORE_MSG" "$(sql "SELECT COALESCE(MAX(message_id),0) FROM lumina_message")"
check "trace rows" "$BEFORE_TRACE" "$(sql "SELECT COALESCE(MAX(trace_id),0) FROM lumina_agent_trace")"
check "tool usage rows" "$BEFORE_USAGE" "$(sql "SELECT COALESCE(MAX(id),0) FROM lumina_tool_usage")"
check "approval ledger rows" "$BEFORE_APPROVAL" "$(sql "SELECT COUNT(*) FROM lumina_tool_approval")"
check "audit rows" "$BEFORE_AUDIT" "$(sql "SELECT COALESCE(MAX(audit_id),0) FROM lumina_audit_log")"
check "user rows" "$BEFORE_USERS" "$(sql "SELECT COUNT(*) FROM lumina_user")"
check "role rows" "$BEFORE_ROLES" "$(sql "SELECT COUNT(*) FROM lumina_role")"
check "user-role rows" "$BEFORE_USER_ROLE" "$(sql "SELECT COUNT(*) FROM lumina_user_role")"
check "role-permission rows" "$BEFORE_ROLE_PERM" "$(sql "SELECT COUNT(*) FROM lumina_role_permission")"
if [ -x "$REDIS_CLI" ]; then
  "$REDIS_CLI" keys 'lumina:agent:memory:*' 2>/dev/null | tr -d '\r' | sort > "$WORK/mem-after.txt"
  check "new conversation memory keys removed" 0 "$(comm -13 "$WORK/mem-before.txt" "$WORK/mem-after.txt" | grep -c .)"
  "$REDIS_CLI" keys 'lumina:agent:state:*' 2>/dev/null | tr -d '\r' | sort > "$WORK/state-after.txt"
  check "new agent state keys removed" 0 "$(comm -13 "$WORK/state-before.txt" "$WORK/state-after.txt" | grep -c .)"
fi

finish
