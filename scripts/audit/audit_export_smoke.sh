#!/usr/bin/env bash
# Lumina 审计导出 + AI 事件视图冒烟：对一个运行中的真实进程走完整条链路
# （模块目录 → 列表筛选 → 流式导出 CSV → 导出权限单独授予 → 运行时审计 → 审批台账 → 落库核对 → 清理）。
#
# 前置：
#   - 单体进程已启动（默认 http://127.0.0.1:8080，可用 BASE 覆盖），且带下面的配置：
#       MODEL_ROUTING_ENABLED=true  MODEL_ROUTING_SIMPLE=<可用模型>  MODEL_ROUTING_COMPLEX=<可用模型>
#         （第 6 步要产生 model_route 审计；路由前后都得是真实可用的模型）
#       LUMINA_TOOL_APPROVAL_TIMEOUT=10          第 7 步的超时分支要等审批过期
#       --lumina.audit.export.max-rows=7         第 4 步的截断分支（期望值用 EXPORT_MAX_ROWS 覆盖）
#     并配置了可用的 LLM：第 6、7 步会真实执行 3 次 Agent，第 7 步批准后会真实请求一次 https://example.com/
#   - 本机有 node、curl、mysql 客户端（MYSQL_BIN / MYSQL_PASSWORD 覆盖）、redis-cli（REDIS_CLI 覆盖；不存在则跳过）
#   - 管理员账号 admin / admin123（ADMIN_USER / ADMIN_PASSWORD 覆盖）；AGENT_ID 默认 1，须是启用状态、未限定工具的 Agent
#
# 用法：bash scripts/audit/audit_export_smoke.sh
#
# 说明：脚本自己建"仅审计只读权限"的角色与用户、3 行合成审计行（公式注入防护用）、2 个会话，
#       结束时清理本次产生的全部数据（CLEANUP=0 保留现场）。冒烟用户的密码只在本次 shell 变量里。
set -u
BASE=${BASE:-http://127.0.0.1:8080}
ADMIN_USER=${ADMIN_USER:-admin}
ADMIN_PASSWORD=${ADMIN_PASSWORD:-admin123}
AGENT_ID=${AGENT_ID:-1}
EXPORT_MAX_ROWS=${EXPORT_MAX_ROWS:-7}
APPROVAL_TIMEOUT=${APPROVAL_TIMEOUT:-10}
MYSQL_BIN=${MYSQL_BIN:-"/c/Program Files/MySQL/MySQL Server 8.0/bin/mysql.exe"}
MYSQL_PASSWORD=${MYSQL_PASSWORD:-123456}
REDIS_CLI=${REDIS_CLI:-/d/Redis/redis-cli.exe}
CLEANUP=${CLEANUP:-1}
WORK=$(mktemp -d)
trap 'rm -rf "$WORK"' EXIT
OUT="$WORK/out.json"; HDR="$WORK/hdr.txt"; CSV="$WORK/export.csv"
touch "$WORK/mem-before.txt" "$WORK/mem-after.txt"

cat > "$WORK/jp.js" <<'EOF'
// stdin: JSON；argv[2]: 点路径（支持 a[0].b），"raw" 原样输出
let d = '';
process.stdin.on('data', c => d += c).on('end', () => {
  if (process.argv[2] === 'raw') { process.stdout.write(d); return; }
  let v;
  try { v = JSON.parse(d); } catch (e) { console.log(''); return; }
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
jpc() { node "$WORK/jp.js" "$1" < "$CSV"; }   # 导出接口的响应体落在 $CSV（成功时是 CSV，失败时是统一响应体）
rawc() { node "$WORK/jp.js" raw < "$CSV"; }

cat > "$WORK/records.js" <<'EOF'
// stdin: 列表接口的 JSON；argv[2]: records | every <字段> <期望值> | inset <字段> <允许值，空格分隔>
// every / inset 输出 "<违例数>/<记录数>"（列表的分页结构是 PageResult：list / total / pages）
let d = '';
process.stdin.on('data', c => d += c).on('end', () => {
  let v;
  try { v = JSON.parse(d); } catch (e) { console.log('parse-error/0'); return; }
  const r = (v && v.data && (Array.isArray(v.data) ? v.data : v.data.list)) || [];
  if (process.argv[2] === 'records') { console.log(r.length); return; }
  const field = process.argv[3];
  let bad;
  if (process.argv[2] === 'every') {
    const want = process.argv[4];
    bad = r.filter(x => String(x[field]) !== want).length;
  } else {
    const allowed = new Set(process.argv.slice(4));
    bad = r.filter(x => !allowed.has(String(x[field]))).length;
  }
  console.log(bad + '/' + r.length);
});
EOF
records() { node "$WORK/records.js" records < "$OUT"; }
every() { # label field value —— data.records 每条记录的 field 都等于 value（且非空）
  local r; r=$(node "$WORK/records.js" every "$2" "$3" < "$OUT")
  [ "$r" = "parse-error/0" ] && { bad "$1: response has no records"; return; }
  [ "${r%%/*}" = "0" ] && [ "${r##*/}" -gt 0 ] && ok "$1 -> $r" || bad "$1: $r"
}
every_or_empty() { # 同 every，但没有符合条件的行也算过
  local r; r=$(node "$WORK/records.js" every "$2" "$3" < "$OUT")
  [ "${r%%/*}" = "0" ] && ok "$1 -> $r" || bad "$1: $r"
}
every_in() { # label field allowed...
  local r; r=$(node "$WORK/records.js" inset "$2" "${@:3}" < "$OUT")
  [ "${r%%/*}" = "0" ] && ok "$1 -> $r" || bad "$1: $r"
}

cat > "$WORK/csv.js" <<'EOF'
// stdin: CSV 文本（RFC 4180，带 BOM）；argv[2]: count | header | col <下标> | badcols <列数> | ordered
let d = '';
process.stdin.on('data', c => d += c).on('end', () => {
  if (d.charCodeAt(0) === 0xFEFF) d = d.slice(1);
  const rows = []; let row = [], f = '', q = false;
  for (let i = 0; i < d.length; i++) {
    const c = d[i];
    if (q) {
      if (c === '"') { if (d[i + 1] === '"') { f += '"'; i++; } else q = false; } else f += c;
    } else if (c === '"') q = true;
    else if (c === ',') { row.push(f); f = ''; }
    else if (c === '\n') { row.push(f); rows.push(row); row = []; f = ''; }
    else if (c !== '\r') f += c;
  }
  if (f !== '' || row.length) { row.push(f); rows.push(row); }
  const data = rows.slice(1).filter(r => r.length > 1 || r[0] !== '');
  switch (process.argv[2]) {
    case 'count': console.log(data.length); break;
    case 'header': console.log(JSON.stringify(rows[0] || [])); break;
    case 'col': console.log(JSON.stringify(data.map(r => r[Number(process.argv[3])]))); break;
    case 'badcols': { const n = Number(process.argv[3]); console.log(rows.filter(r => r.length !== n).length); break; }
    case 'ordered': { const ids = data.map(r => Number(r[0])); console.log(ids.every((v, i) => i === 0 || v < ids[i - 1]) ? 'yes' : 'no'); break; }
    case 'everycol': { const n = Number(process.argv[3]), want = process.argv[4]; console.log(data.filter(r => r[n] !== want).length); break; }
    default: process.stdout.write(d);
  }
});
EOF
csv() { node "$WORK/csv.js" "$1" "${2:-}" < "$CSV"; }
csv_header() { node "$WORK/csv.js" header < "$CSV"; }
csv_col() { node "$WORK/csv.js" col "$1" < "$CSV"; }

pass=0; fail=0
ok()  { echo "  PASS  $1"; pass=$((pass+1)); }
bad() { echo "  FAIL  $1"; fail=$((fail+1)); }
check() { if [ "$2" = "$3" ]; then ok "$1 -> $3"; else bad "$1: expected [$2] got [$3]"; fi; }
contains() { if printf '%s' "$3" | grep -q -- "$2"; then ok "$1"; else bad "$1: [$3] lacks [$2]"; fi; }
lacks() { if printf '%s' "$3" | grep -q -- "$2"; then bad "$1: [$3] contains [$2]"; else ok "$1"; fi; }
has_token() { case " $2 " in *" $1 "*) ok "catalog lists $1";; *) bad "catalog lacks $1";; esac; }
lacks_token() { case " $2 " in *" $1 "*) bad "catalog lists $1";; *) ok "catalog does not list $1";; esac; }
sql() { "$MYSQL_BIN" -uroot -p"$MYSQL_PASSWORD" -h127.0.0.1 lumina_dev --default-character-set=utf8mb4 -N -B -e "$1" 2>/dev/null | tr -d '\r'; }

call() { # token method path [curl args...]；请求体经 stdin；输出 HTTP 状态码，响应体在 $OUT
  local token=$1 method=$2 path=$3; shift 3
  curl -s -o "$OUT" -w "%{http_code}" -X "$method" "$BASE$path" -H "Content-Type: application/json" \
    ${token:+-H "Authorization: Bearer $token"} "$@"
}
api() { call "$JWT" "$@"; }
do_export() { # query [token] → HTTP 状态码；响应头在 $HDR，响应体在 $CSV
  curl -s -D "$HDR" -o "$CSV" -w "%{http_code}" "$BASE/api/v1/audit-logs/export?$1" -H "Authorization: Bearer ${2:-$JWT}"
}
hdr() { grep -i "^$1:" "$HDR" | tail -1 | sed 's/^[^:]*:[[:space:]]*//' | tr -d '\r'; }
urlenc() { node -e 'process.stdout.write(encodeURIComponent(process.argv[1]))' "$1"; }

finish() { echo; echo "passed: $pass, failed: $fail"; [ "$fail" = 0 ]; }
abort() { bad "$1"; cleanup; finish; exit 1; }

JWT="" SMOKE_JWT="" SMOKE_USER_ID="" ROLE_ID="" APPROVAL_A="" TRACE_A="" APPROVAL_B="" TRACE_B=""
CONV_A="" CONV_B="" TRACE_SYNC="" SSE_PID="" SMOKE_START="" EXPORT_CALLS=0 DECIDED=" " BASELINES_READY=0
BEFORE_AUDIT=0 BEFORE_USAGE=0 BEFORE_TASK=0 BEFORE_CONV=0 BEFORE_TRACE=0

cleanup() {
  [ "$CLEANUP" = "1" ] || { echo "  SKIP  CLEANUP=0，保留现场"; return; }
  [ -n "$SSE_PID" ] && kill "$SSE_PID" 2>/dev/null
  # 冒烟用户 / 角色：先走接口删（撤销会话、清身份快照），再物理清掉逻辑删除行——
  # 用户名 / 角色编码的唯一键不含 deleted 列，留着会挡住下次冒烟
  if [ -n "$SMOKE_USER_ID" ]; then
    [ -n "$SMOKE_JWT" ] && call "$SMOKE_JWT" POST /api/v1/base/auth/logout >/dev/null
    api DELETE "/api/v1/base/users/$SMOKE_USER_ID" >/dev/null
    [ -n "$ROLE_ID" ] && api DELETE "/api/v1/base/roles/$ROLE_ID" >/dev/null
    sql "DELETE FROM lumina_user_role WHERE user_id = $SMOKE_USER_ID;
         DELETE FROM lumina_user WHERE user_id = $SMOKE_USER_ID;
         DELETE FROM lumina_role_permission WHERE role_id = $ROLE_ID;
         DELETE FROM lumina_role WHERE role_id = $ROLE_ID;"
  fi
  [ "$BASELINES_READY" = "1" ] || return
  local convs="'$CONV_A'"; [ -n "$CONV_B" ] && convs="$convs,'$CONV_B'"
  sql "DELETE FROM lumina_tool_approval WHERE conversation_uuid IN ($convs) OR create_time > '$SMOKE_START';
       DELETE FROM lumina_tool_usage WHERE id > $BEFORE_USAGE;
       DELETE m FROM lumina_message m JOIN lumina_conversation c ON c.conversation_id = m.conversation_id
         WHERE c.conversation_id > $BEFORE_CONV;
       DELETE FROM lumina_conversation WHERE conversation_id > $BEFORE_CONV;
       DELETE FROM lumina_agent_trace WHERE trace_id > $BEFORE_TRACE;
       DELETE FROM lumina_agent_task WHERE id > $BEFORE_TASK;
       DELETE FROM lumina_audit_log WHERE audit_id > $BEFORE_AUDIT;"
  # 会话记忆键：只删本次新出现的
  if [ -x "$REDIS_CLI" ]; then
    "$REDIS_CLI" keys 'lumina:agent:memory:*' 2>/dev/null | tr -d '\r' | sort > "$WORK/mem-after.txt"
    comm -13 "$WORK/mem-before.txt" "$WORK/mem-after.txt" | xargs -r "$REDIS_CLI" del >/dev/null 2>&1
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
BEFORE_USAGE=$(sql "SELECT COALESCE(MAX(id),0) FROM lumina_tool_usage")
BEFORE_TASK=$(sql "SELECT COALESCE(MAX(id),0) FROM lumina_agent_task")
BEFORE_CONV=$(sql "SELECT COALESCE(MAX(conversation_id),0) FROM lumina_conversation")
BEFORE_MSG=$(sql "SELECT COALESCE(MAX(message_id),0) FROM lumina_message")
BEFORE_TRACE=$(sql "SELECT COALESCE(MAX(trace_id),0) FROM lumina_agent_trace")
BEFORE_APPROVAL=$(sql "SELECT COUNT(*) FROM lumina_tool_approval")
BEFORE_USERS=$(sql "SELECT COUNT(*) FROM lumina_user")
BEFORE_ROLES=$(sql "SELECT COUNT(*) FROM lumina_role")
BEFORE_USER_ROLE=$(sql "SELECT COUNT(*) FROM lumina_user_role")
BEFORE_ROLE_PERM=$(sql "SELECT COUNT(*) FROM lumina_role_permission")
[ -x "$REDIS_CLI" ] && "$REDIS_CLI" keys 'lumina:agent:memory:*' 2>/dev/null | tr -d '\r' | sort > "$WORK/mem-before.txt"
BASELINES_READY=1
check "agent $AGENT_ID is enabled" 1 "$(sql "SELECT status FROM lumina_agent WHERE agent_id = $AGENT_ID")"

echo "== 2. 模块目录（AI 事件 / 平台事件）"
status=$(api GET /api/v1/audit-logs/modules)
check "modules catalog" 200 "$status"
AI_MODULES=$(node -e 'let d="";process.stdin.on("data",c=>d+=c).on("end",()=>{const v=JSON.parse(d).data||[];console.log(v.filter(m=>m.aiEvent===true).map(m=>m.module).join(" "))})' < "$OUT")
PLATFORM_MODULES=$(node -e 'let d="";process.stdin.on("data",c=>d+=c).on("end",()=>{const v=JSON.parse(d).data||[];console.log(v.filter(m=>m.aiEvent!==true).map(m=>m.module).join(" "))})' < "$OUT")
for m in model_route retrieval tool_approval agent knowledge evaluation; do has_token "$m" "$AI_MODULES"; done
for m in user role audit_log tenant; do has_token "$m" "$PLATFORM_MODULES"; done
for m in user audit_log; do lacks_token "$m" "$AI_MODULES"; done
for m in model_route tool_approval; do lacks_token "$m" "$PLATFORM_MODULES"; done

echo "== 3. 列表筛选"
status=$(api GET "/api/v1/audit-logs?aiEvent=true&pageNum=1&pageSize=200")
check "aiEvent=true" 200 "$status"
every_in "every row is an AI event" module $AI_MODULES
status=$(api GET "/api/v1/audit-logs?module=model_route&aiEvent=true&pageSize=50")
check "module + aiEvent" 200 "$status"
every_or_empty "rows are all model_route" module model_route
status=$(api GET "/api/v1/audit-logs?module=user&aiEvent=true")
check "platform module under the AI scope" 200 "$status"
check "  yields nothing" 0 "$(jp data.total)"
status=$(api GET "/api/v1/audit-logs?module=agent&status=0&pageSize=200")
check "status filter (failure)" 200 "$status"
every "rows are all failures" status 0
status=$(api GET "/api/v1/audit-logs?module=agent&status=1&pageSize=200")
every "rows are all successes" status 1
status=$(api GET "/api/v1/audit-logs?startTime=2999-01-01T00:00:00&endTime=3000-01-01T00:00:00")
check "time range in the future" 200 "$status"
check "  yields nothing" 0 "$(jp data.total)"
status=$(api GET "/api/v1/audit-logs?startTime=3000-01-01T00:00:00&endTime=2999-01-01T00:00:00")
check "inverted time range rejected" 400 "$(jp code)"
status=$(api GET "/api/v1/audit-logs?pageSize=2")
check "pageSize is honoured" 2 "$(records)"
status=$(api GET "/api/v1/audit-logs?pageSize=201")
check "pageSize over 200 rejected" 400 "$(jp code)"
status=$(api GET "/api/v1/audit-logs?pageNum=0")
check "pageNum below 1 rejected" 400 "$(jp code)"
status=$(api GET "/api/v1/audit-logs?username=$ADMIN_USER&pageSize=200")
every "rows are all the operator's" username "$ADMIN_USER"

echo "== 4. 导出 CSV（上限 $EXPORT_MAX_ROWS 行）"
EXPORT_CALLS=$((EXPORT_CALLS+1))
status=$(do_export "")
check "export (all)" 200 "$status"
check "content type" "text/csv;charset=UTF-8" "$(hdr Content-Type | tr -d ' ')"
contains "attachment filename" 'attachment; filename="audit_logs_' "$(hdr Content-Disposition)"
check "X-Export-Max-Rows" "$EXPORT_MAX_ROWS" "$(hdr X-Export-Max-Rows)"
TOTAL=$(hdr X-Export-Total)
check "X-Export-Truncated" true "$(hdr X-Export-Truncated)"
check "only the newest max-rows are written" "$EXPORT_MAX_ROWS" "$(csv count)"
# 导出自己的那条 EXPORT 审计在方法返回后异步落库：统计时它可能已经进表，所以允许差这一条
DB_NOW=$(sql "SELECT COUNT(*) FROM lumina_audit_log WHERE tenant_id = 0")
[ "$TOTAL" = "$DB_NOW" ] || [ "$TOTAL" = "$((DB_NOW - 1))" ] && ok "X-Export-Total is the full tenant-visible count ($TOTAL)" || bad "X-Export-Total [$TOTAL] vs tenant rows [$DB_NOW]"
check "UTF-8 BOM" efbbbf "$(head -c 3 "$CSV" | od -An -tx1 | tr -d ' \n')"
check "header" '["audit_id","tenant_id","create_time","user_id","username","agent_id","module","action","status","target_type","target_id","description","request_method","request_url","request_ip","duration_ms","trace_uuid","conversation_uuid","error_msg"]' "$(csv_header)"
check "every row has 19 columns" 0 "$(csv badcols 19)"
check "rows are ordered by audit_id desc" yes "$(csv ordered)"
EXPORT_CALLS=$((EXPORT_CALLS+1))
status=$(do_export "module=agent")
check "export (module filter, above the cap)" 200 "$status"
check "X-Export-Truncated" true "$(hdr X-Export-Truncated)"
check "X-Export-Total is the filtered count" "$(sql "SELECT COUNT(*) FROM lumina_audit_log WHERE tenant_id = 0 AND module = 'agent'")" "$(hdr X-Export-Total)"
check "rows are all agent rows" 0 "$(node "$WORK/csv.js" everycol 6 agent < "$CSV")"
EXPORT_CALLS=$((EXPORT_CALLS+1))
status=$(do_export "module=user&startTime=2999-01-01T00:00:00&endTime=3000-01-01T00:00:00")
check "export (no matching rows)" 200 "$status"
check "  X-Export-Total" 0 "$(hdr X-Export-Total)"
check "  header only" 0 "$(csv count)"
EXPORT_CALLS=$((EXPORT_CALLS+1))
status=$(do_export "startTime=3000-01-01T00:00:00&endTime=2999-01-01T00:00:00")
check "export with an inverted range rejected" 400 "$(jpc code)"
EXPORT_CALLS=$((EXPORT_CALLS-1))
lacks "  no CSV for a rejected export" "audit_id" "$(rawc | cut -c1-200)"

# 公式注入防护：合成 3 行描述以 = 和带前导空格的 + 开头的审计行，外加一行含逗号与双引号的
sql "INSERT INTO lumina_audit_log (tenant_id, user_id, username, module, action, description, request_method, status) VALUES
      (0, $ADMIN_USER_ID, '$ADMIN_USER', 'smoke_export', 'TEST', '=1+1', 'GET', 1),
      (0, $ADMIN_USER_ID, '$ADMIN_USER', 'smoke_export', 'TEST', '  +SUM(A1:A9)', 'GET', 1),
      (0, $ADMIN_USER_ID, '$ADMIN_USER', 'smoke_export', 'TEST', 'plain, \"quoted\" text', 'GET', 1);"
check "synthetic rows inserted" 3 "$(sql "SELECT COUNT(*) FROM lumina_audit_log WHERE module = 'smoke_export'")"
EXPORT_CALLS=$((EXPORT_CALLS+1))
status=$(do_export "module=smoke_export")
check "export (synthetic rows, below the cap)" 200 "$status"
check "  not truncated" false "$(hdr X-Export-Truncated)"
check "  rows written == total" "$(hdr X-Export-Total)" "$(csv count)"
api GET "/api/v1/audit-logs?module=smoke_export&pageSize=1" >/dev/null
check "  first row matches the list's first row" "$(jp data.list[0].auditId)" "$(node -e 'console.log(JSON.parse(process.argv[1])[0])' "$(csv_col 0)")"
cat > "$WORK/expect.json" <<'EOF'
["plain, \"quoted\" text","'  +SUM(A1:A9)","'=1+1"]
EOF
check "formula cells are neutralised, quotes and commas survive the round trip" "$(cat "$WORK/expect.json")" "$(csv_col 11)"
# 未防护时这一格会以 = 开头、直接挨在前一个逗号后面
lacks "raw formula is not exported as-is" ",=1+1," "$(csv default)"

echo "== 5. 导出权限单独授予"
AUDIT_PERM=$(sql "SELECT permission_id FROM lumina_permission WHERE permission_code = 'system:audit'")
EXPORT_PERM=$(sql "SELECT permission_id FROM lumina_permission WHERE permission_code = 'system:audit:export'")
[ -n "$AUDIT_PERM" ] && [ -n "$EXPORT_PERM" ] && ok "permissions in catalog: system:audit=$AUDIT_PERM system:audit:export=$EXPORT_PERM" || abort "export permission missing from the catalog"
status=$(printf '{"roleCode":"SMOKE_AUDIT_EXPORT","roleName":"smoke audit export","description":"audit export smoke","permissionIds":[%s]}' "$AUDIT_PERM" | api POST /api/v1/base/roles --data-binary @-)
ROLE_ID=$(jp data)
check "create a role holding only system:audit" 200 "$status"
[ -n "$ROLE_ID" ] || abort "no role id: $(raw | cut -c1-200)"
SMOKE_PASSWORD="Smoke$(date +%s)"
status=$(printf '{"username":"smoke_audit_export","password":"%s","nickname":"smoke audit export","roleIds":[%s]}' "$SMOKE_PASSWORD" "$ROLE_ID" | api POST /api/v1/base/users --data-binary @-)
SMOKE_USER_ID=$(jp data)
check "create a user holding only that role" 200 "$status"
[ -n "$SMOKE_USER_ID" ] || abort "no user id: $(raw | cut -c1-200)"
status=$(printf '{"username":"smoke_audit_export","password":"%s"}' "$SMOKE_PASSWORD" | call "" POST /api/v1/base/auth/login --data-binary @-)
SMOKE_JWT=$(jp data.token)
check "smoke user login" 200 "$status"
[ -n "$SMOKE_JWT" ] || abort "smoke user got no token: $(raw | cut -c1-200)"
status=$(call "$SMOKE_JWT" GET "/api/v1/audit-logs?pageSize=5")
check "system:audit alone: list" 200 "$status"
status=$(call "$SMOKE_JWT" GET /api/v1/audit-logs/modules)
check "system:audit alone: modules catalog" 200 "$status"
status=$(do_export "" "$SMOKE_JWT")
check "system:audit alone: export denied" 403 "$(jpc code)"
check "  errCode PERMISSION_DENIED" 12003 "$(jpc errCode)"
lacks "  no CSV leaks" "audit_id" "$(rawc | cut -c1-200)"
check "  the denied call leaves no EXPORT audit row" 0 "$(sql "SELECT COUNT(*) FROM lumina_audit_log WHERE module = 'audit_log' AND action = 'EXPORT' AND user_id = $SMOKE_USER_ID")"
status=$(call "$SMOKE_JWT" GET "/api/v1/agents/tools/approvals")
check "approval ledger needs agent:tool-approval" 403 "$(jp code)"

echo "== 6. 运行时审计（真实模型）"
status=$(printf '{"task":"Call the util.getCurrentTime tool to get the current time, then tell me the time in one short sentence.","sessionMode":"BUILD"}' \
  | api POST "/api/v1/agents/$AGENT_ID/execute" --max-time 180 --data-binary @-)
check "sync execute" 200 "$status"
[ -n "$(jp data)" ] && ok "agent answered: $(jp data | cut -c1-80)" || bad "empty answer: $(raw | cut -c1-200)"
TRACE_SYNC=$(sql "SELECT trace_uuid FROM lumina_agent_trace WHERE trace_id > $BEFORE_TRACE AND agent_id = $AGENT_ID ORDER BY trace_id DESC LIMIT 1")
[ -n "$TRACE_SYNC" ] && ok "trace recorded $TRACE_SYNC" || bad "no trace row for the sync run"
check "model_route audit carries the trace" 1 "$(sql "SELECT COUNT(*) FROM lumina_audit_log WHERE module = 'model_route' AND action = 'EXECUTE' AND trace_uuid = '$TRACE_SYNC' AND request_method = 'ENGINE'")"
contains "model_route description" "模型路由" "$(sql "SELECT description FROM lumina_audit_log WHERE module = 'model_route' AND trace_uuid = '$TRACE_SYNC' LIMIT 1")"
check "model_route attribution (agent)" "$AGENT_ID" "$(sql "SELECT agent_id FROM lumina_audit_log WHERE module = 'model_route' AND trace_uuid = '$TRACE_SYNC' LIMIT 1")"
check "model_route attribution (tenant)" 0 "$(sql "SELECT tenant_id FROM lumina_audit_log WHERE module = 'model_route' AND trace_uuid = '$TRACE_SYNC' LIMIT 1")"
# 引擎在工作线程上发布的事件只带 user_id：操作人姓名在落库时按 user_id 补齐（用户名快照）
check "model_route audit names the operator" "$ADMIN_USER" "$(sql "SELECT COALESCE(username,'') FROM lumina_audit_log WHERE module = 'model_route' AND trace_uuid = '$TRACE_SYNC' LIMIT 1")"
USAGE_SYNC=$(sql "SELECT COUNT(*) FROM lumina_tool_usage WHERE trace_uuid = '$TRACE_SYNC'")
[ "${USAGE_SYNC:-0}" -ge 1 ] && ok "tool usage rows carry the trace ($USAGE_SYNC)" || bad "no tool usage row for the trace (model may not have called the tool)"
contains "tool usage names the tool" "util.getCurrentTime" "$(sql "SELECT GROUP_CONCAT(tool_name) FROM lumina_tool_usage WHERE trace_uuid = '$TRACE_SYNC'")"
status=$(api POST "/api/v1/knowledge/search?query=lumina&limit=3")
check "knowledge search" 200 "$status"
check "retrieval audit (HTTP entry, request thread)" 1 "$(sql "SELECT COUNT(*) FROM lumina_audit_log WHERE module = 'retrieval' AND action = 'EXECUTE' AND request_method = 'POST' AND user_id = $ADMIN_USER_ID")"
status=$(api GET "/api/v1/audit-logs?traceUuid=$TRACE_SYNC&aiEvent=true")
check "AI event view by trace" 200 "$status"
[ "$(jp data.total)" -ge 1 ] && ok "AI events for the trace: $(jp data.total)" || bad "no AI events for the trace"
every "  rows all belong to the trace" traceUuid "$TRACE_SYNC"

echo "== 7. 审批台账（发起 → 批准 / 发起 → 超时）"
APPROVAL_PROMPT="Call the util.httpRequest tool to GET https://example.com/ and tell me in one short sentence whether the request succeeded. You must call the tool."
start_sse() { # conversation prompt outfile → 后台发起流式执行，PID 存 SSE_PID
  curl -s -N --max-time 150 -o "$WORK/$3" -X POST \
    "$BASE/api/v1/agents/$AGENT_ID/execute/stream?task=$(urlenc "$2")&conversationId=$1" \
    -H "Authorization: Bearer $JWT" -H "Accept: text/event-stream" &
  SSE_PID=$!
}
wait_pending() { # conversation → "<approvalId> <traceUuid>"（最长 60s）
  local i row=""
  for i in $(seq 1 60); do
    row=$(sql "SELECT CONCAT(approval_id, ' ', COALESCE(trace_uuid, '-')) FROM lumina_tool_approval WHERE conversation_uuid = '$1' ORDER BY create_time LIMIT 1")
    [ -n "$row" ] && break
    sleep 1
  done
  echo "$row"
}
wait_stream() { local i; for i in $(seq 1 150); do kill -0 "$SSE_PID" 2>/dev/null || return 0; sleep 1; done; return 1; }

status=$(api POST "/api/v1/conversations?agentId=$AGENT_ID&title=audit-smoke-approve")
CONV_A=$(jp data.conversationUuid)
check "conversation for the approve path" 200 "$status"
[ -n "$CONV_A" ] || abort "no conversation uuid: $(raw | cut -c1-200)"
start_sse "$CONV_A" "$APPROVAL_PROMPT" sse_a.txt
ROW=$(wait_pending "$CONV_A")
read -r APPROVAL_A TRACE_A <<< "$ROW"
[ -n "$APPROVAL_A" ] && ok "approval requested: $APPROVAL_A (trace $TRACE_A)" || bad "no approval was requested for the approve path: $(head -c 300 "$WORK/sse_a.txt" 2>/dev/null)"
if [ -n "$APPROVAL_A" ]; then
  check "ledger: agent" "$AGENT_ID" "$(sql "SELECT agent_id FROM lumina_tool_approval WHERE approval_id = '$APPROVAL_A'")"
  check "ledger: conversation" "$CONV_A" "$(sql "SELECT conversation_uuid FROM lumina_tool_approval WHERE approval_id = '$APPROVAL_A'")"
  check "ledger: requester" "$ADMIN_USER_ID" "$(sql "SELECT requester_user_id FROM lumina_tool_approval WHERE approval_id = '$APPROVAL_A'")"
  check "ledger: tenant" 0 "$(sql "SELECT tenant_id FROM lumina_tool_approval WHERE approval_id = '$APPROVAL_A'")"
  check "ledger: tool" util.httpRequest "$(sql "SELECT tool_name FROM lumina_tool_approval WHERE approval_id = '$APPROVAL_A'")"
  contains "ledger: params preview shows the target" "example.com" "$(sql "SELECT params_preview FROM lumina_tool_approval WHERE approval_id = '$APPROVAL_A'")"
  contains "ledger: reason" "需要确认" "$(sql "SELECT reason FROM lumina_tool_approval WHERE approval_id = '$APPROVAL_A'")"
  check "ledger: status while waiting" PENDING "$(sql "SELECT status FROM lumina_tool_approval WHERE approval_id = '$APPROVAL_A'")"
  # 过期时刻在插库之前取的 now 上加超时秒数，比 create_time 早几毫秒：按毫秒比，不按整秒截断
  EXPIRY_MS=$(sql "SELECT TIMESTAMPDIFF(MICROSECOND, create_time, expires_at) DIV 1000 FROM lumina_tool_approval WHERE approval_id = '$APPROVAL_A'")
  [ "$EXPIRY_MS" -ge $((APPROVAL_TIMEOUT * 1000 - 1500)) ] && [ "$EXPIRY_MS" -le $((APPROVAL_TIMEOUT * 1000 + 200)) ] \
    && ok "ledger: expiry = timeout seconds after creation (${EXPIRY_MS} ms)" || bad "ledger: expiry offset ${EXPIRY_MS} ms"
  status=$(api GET "/api/v1/agents/tools/approvals/$APPROVAL_A")
  check "ledger detail via API" 200 "$status"
  check "  status" PENDING "$(jp data.status)"
  check "  toolName" util.httpRequest "$(jp data.toolName)"
  check "  traceUuid" "$TRACE_A" "$(jp data.traceUuid)"
  check "  requesterUserId" "$ADMIN_USER_ID" "$(jp data.requesterUserId)"
  check "tool_approval/CREATE audit carries the approval and the trace" 1 "$(sql "SELECT COUNT(*) FROM lumina_audit_log WHERE module = 'tool_approval' AND action = 'CREATE' AND target_id = '$APPROVAL_A' AND trace_uuid = '$TRACE_A'")"
  check "tool_approval audit is written by the engine" ENGINE "$(sql "SELECT request_method FROM lumina_audit_log WHERE module = 'tool_approval' AND action = 'CREATE' AND target_id = '$APPROVAL_A'")"
  check "tool_approval/CREATE audit names the requester" "$ADMIN_USER" "$(sql "SELECT COALESCE(username,'') FROM lumina_audit_log WHERE module = 'tool_approval' AND action = 'CREATE' AND target_id = '$APPROVAL_A'")"
  status=$(api GET "/api/v1/agents/tools/approvals?traceUuid=$TRACE_A")
  check "ledger list by trace" 200 "$status"
  [ "$(jp data.total)" -ge 1 ] && ok "ledger rows for the trace: $(jp data.total)" || bad "ledger list by trace is empty"
  # 流没结束前，把这条会话下所有待审批的调用都批掉（模型可能再调一次）
  i=0
  while kill -0 "$SSE_PID" 2>/dev/null && [ $i -lt 150 ]; do
    for id in $(sql "SELECT approval_id FROM lumina_tool_approval WHERE conversation_uuid = '$CONV_A' AND status = 'PENDING'"); do
      case "$DECIDED" in *" $id "*) continue;; esac
      status=$(api POST "/api/v1/agents/tools/approvals/$id?approved=true")
      check "approve $id" 200 "$status"
      check "  decision took effect" true "$(jp data)"
      DECIDED="$DECIDED$id "
    done
    sleep 1; i=$((i+1))
  done
  wait_stream && ok "stream finished" || bad "stream did not finish within 150s"
  check "ledger after approval" APPROVED "$(sql "SELECT status FROM lumina_tool_approval WHERE approval_id = '$APPROVAL_A'")"
  check "  decided_by" "$ADMIN_USER_ID" "$(sql "SELECT decided_by FROM lumina_tool_approval WHERE approval_id = '$APPROVAL_A'")"
  [ -n "$(sql "SELECT decided_at FROM lumina_tool_approval WHERE approval_id = '$APPROVAL_A'")" ] && ok "  decided_at recorded" || bad "  decided_at is empty"
  check "every approval of the run was approved" 0 "$(sql "SELECT COUNT(*) FROM lumina_tool_approval WHERE conversation_uuid = '$CONV_A' AND status <> 'APPROVED'")"
  status=$(api GET "/api/v1/agents/tools/approvals/$APPROVAL_A")
  check "ledger detail after approval" APPROVED "$(jp data.status)"
  # 审批人的决定本身有一条 HTTP 审计（谁批的）；引擎侧只对超时写审计——批准的调用不该有"超时"审计
  check "the approver's decision is audited" 1 "$(sql "SELECT COUNT(*) FROM lumina_audit_log WHERE module = 'tool_approval' AND action = 'UPDATE' AND target_id = '$APPROVAL_A' AND request_method = 'POST' AND user_id = $ADMIN_USER_ID")"
  check "no timeout audit for an approved call" 0 "$(sql "SELECT COUNT(*) FROM lumina_audit_log WHERE module = 'tool_approval' AND action = 'UPDATE' AND target_id = '$APPROVAL_A' AND description LIKE '%超时%'")"
  check "tool usage rows carry the stream run's trace" 1 "$(sql "SELECT COUNT(*) >= 1 FROM lumina_tool_usage WHERE trace_uuid = '$TRACE_A'")"
  status=$(api GET "/api/v1/audit-logs?conversationUuid=$CONV_A&aiEvent=true")
  [ "$(jp data.total)" -ge 1 ] && ok "AI events for the conversation: $(jp data.total)" || bad "no AI events for the conversation"
fi
status=$(api GET /api/v1/agents/tools/approvals/approval-does-not-exist)
check "unknown approval" 404 "$(jp code)"

status=$(api POST "/api/v1/conversations?agentId=$AGENT_ID&title=audit-smoke-timeout")
CONV_B=$(jp data.conversationUuid)
check "conversation for the timeout path" 200 "$status"
[ -n "$CONV_B" ] || abort "no conversation uuid: $(raw | cut -c1-200)"
start_sse "$CONV_B" "$APPROVAL_PROMPT" sse_b.txt
ROW=$(wait_pending "$CONV_B")
read -r APPROVAL_B TRACE_B <<< "$ROW"
[ -n "$APPROVAL_B" ] && ok "approval requested: $APPROVAL_B (trace $TRACE_B)" || bad "no approval was requested for the timeout path: $(head -c 300 "$WORK/sse_b.txt" 2>/dev/null)"
if [ -n "$APPROVAL_B" ]; then
  wait_stream && ok "stream finished (approval left unanswered)" || bad "stream did not finish within 150s"
  check "ledger after the timeout" EXPIRED "$(sql "SELECT status FROM lumina_tool_approval WHERE approval_id = '$APPROVAL_B'")"
  check "  decided_by stays empty" "" "$(sql "SELECT COALESCE(decided_by, '') FROM lumina_tool_approval WHERE approval_id = '$APPROVAL_B'")"
  contains "tool_approval/UPDATE audit says timeout" "超时" "$(sql "SELECT description FROM lumina_audit_log WHERE module = 'tool_approval' AND action = 'UPDATE' AND target_id = '$APPROVAL_B'")"
  check "timeout audit carries the trace" 1 "$(sql "SELECT COUNT(*) FROM lumina_audit_log WHERE module = 'tool_approval' AND action = 'UPDATE' AND target_id = '$APPROVAL_B' AND trace_uuid = '$TRACE_B'")"
  # 没有人做出决定：超时审计归到发起这次调用的用户
  check "timeout audit is attributed to the requester" "$ADMIN_USER_ID" "$(sql "SELECT COALESCE(user_id,'') FROM lumina_audit_log WHERE module = 'tool_approval' AND action = 'UPDATE' AND target_id = '$APPROVAL_B' AND description LIKE '%超时%'")"
  check "  and names them" "$ADMIN_USER" "$(sql "SELECT COALESCE(username,'') FROM lumina_audit_log WHERE module = 'tool_approval' AND action = 'UPDATE' AND target_id = '$APPROVAL_B' AND description LIKE '%超时%'")"
  check "every approval of the run expired" 0 "$(sql "SELECT COUNT(*) FROM lumina_tool_approval WHERE conversation_uuid = '$CONV_B' AND status <> 'EXPIRED'")"
  status=$(api POST "/api/v1/agents/tools/approvals/$APPROVAL_B?approved=true")
  check "deciding after the timeout no longer takes effect" false "$(jp data)"
  status=$(api GET "/api/v1/agents/tools/approvals/$APPROVAL_B")
  check "ledger detail after the timeout" EXPIRED "$(jp data.status)"
fi

echo "== 8. 导出本身的审计"
EXPORTS_BY_ADMIN=$(sql "SELECT COUNT(*) FROM lumina_audit_log WHERE module = 'audit_log' AND action = 'EXPORT' AND user_id = $ADMIN_USER_ID AND status = 1")
[ "$EXPORTS_BY_ADMIN" -ge "$EXPORT_CALLS" ] && ok "audit_log/EXPORT rows for the admin's $EXPORT_CALLS successful exports: $EXPORTS_BY_ADMIN" || bad "EXPORT audit rows [$EXPORTS_BY_ADMIN] vs exports [$EXPORT_CALLS]"

echo "== 9. 清理"
cleanup
check "audit rows" "$BEFORE_AUDIT" "$(sql "SELECT COALESCE(MAX(audit_id),0) FROM lumina_audit_log")"
check "synthetic rows" 0 "$(sql "SELECT COUNT(*) FROM lumina_audit_log WHERE module = 'smoke_export'")"
check "tool usage rows" "$BEFORE_USAGE" "$(sql "SELECT COALESCE(MAX(id),0) FROM lumina_tool_usage")"
check "task rows" "$BEFORE_TASK" "$(sql "SELECT COALESCE(MAX(id),0) FROM lumina_agent_task")"
check "conversation rows" "$BEFORE_CONV" "$(sql "SELECT COALESCE(MAX(conversation_id),0) FROM lumina_conversation")"
check "message rows" "$BEFORE_MSG" "$(sql "SELECT COALESCE(MAX(message_id),0) FROM lumina_message")"
check "trace rows" "$BEFORE_TRACE" "$(sql "SELECT COALESCE(MAX(trace_id),0) FROM lumina_agent_trace")"
check "approval ledger rows" "$BEFORE_APPROVAL" "$(sql "SELECT COUNT(*) FROM lumina_tool_approval")"
check "user rows" "$BEFORE_USERS" "$(sql "SELECT COUNT(*) FROM lumina_user")"
check "role rows" "$BEFORE_ROLES" "$(sql "SELECT COUNT(*) FROM lumina_role")"
check "user-role rows" "$BEFORE_USER_ROLE" "$(sql "SELECT COUNT(*) FROM lumina_user_role")"
check "role-permission rows" "$BEFORE_ROLE_PERM" "$(sql "SELECT COUNT(*) FROM lumina_role_permission")"
if [ -x "$REDIS_CLI" ]; then
  "$REDIS_CLI" keys 'lumina:agent:memory:*' 2>/dev/null | tr -d '\r' | sort > "$WORK/mem-after.txt"
  check "new conversation memory keys removed" 0 "$(comm -13 "$WORK/mem-before.txt" "$WORK/mem-after.txt" | grep -c .)"
fi

finish
