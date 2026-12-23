#!/usr/bin/env bash
# 输出侧策略效果（D6）冒烟：对一个运行中的真实进程走完整条链路（真实模型）
#   规则 CRUD 与校验 → 输入脱敏（事件日志里模型看到的是脱敏后的文本）→ 输出脱敏（PII 手机号）
#   → 中断输出（命中处截断 + 说明）→ 扣留输出（占位文本 + 复核单号 → 复核列表 / 详情 / 属主取回 / 通过 / 重复决定冲突）
#   → 流式（脱敏不泄漏、扣留不下发、中断在命中处停止）→ 自然语言编译 → 运行时审计（policy / APPLY，不含原文）→ 清理
#
# 前置：
#   - 单体进程（默认 http://127.0.0.1:8080）已启动，配置了可用的 LLM（本脚本会真实执行多次 Agent 与一次策略编译）
#   - node、curl、mysql 客户端；管理员账号 admin / admin123（ADMIN_USER / ADMIN_PASSWORD 覆盖）；AGENT_ID 默认 1（启用、未限定工具）
#   - 进程不需要开 LUMINA_TOOL_EXTERNAL_ASK（用到的都是纯文本回复，不调工具）
# 用法：bash scripts/policy/policy_smoke.sh   （CLEANUP=0 保留现场）
set -u
BASE=${BASE:-http://127.0.0.1:8080}
ADMIN_USER=${ADMIN_USER:-admin}
ADMIN_PASSWORD=${ADMIN_PASSWORD:-admin123}
AGENT_ID=${AGENT_ID:-1}
MYSQL_BIN=${MYSQL_BIN:-"/c/Program Files/MySQL/MySQL Server 8.0/bin/mysql.exe"}
MYSQL_PASSWORD=${MYSQL_PASSWORD:-123456}
CLEANUP=${CLEANUP:-1}
WORK=$(mktemp -d)
OUT="$WORK/out.json"
trap 'rm -rf "$WORK"' EXIT

cat > "$WORK/jp.js" <<'EOF'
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
contains() { if printf '%s' "$3" | grep -q -- "$2"; then ok "$1"; else bad "$1: lacks [$2]"; fi; }
lacks() { if printf '%s' "$3" | grep -q -- "$2"; then bad "$1: contains [$2]"; else ok "$1"; fi; }
sql() { "$MYSQL_BIN" -uroot -p"$MYSQL_PASSWORD" -h127.0.0.1 lumina_dev --default-character-set=utf8mb4 -N -B -e "$1" 2>&1 | grep -v "Warning" | tr -d '\r'; }
call() { local token=$1 method=$2 path=$3; shift 3
  curl -s -o "$OUT" -w "%{http_code}" -X "$method" "$BASE$path" -H "Content-Type: application/json" \
    ${token:+-H "Authorization: Bearer $token"} "$@"; }
api() { call "$JWT" "$@"; }
finish() { echo; echo "passed: $pass, failed: $fail"; [ "$fail" = 0 ]; }
abort() { bad "$1"; finish; exit 1; }

execute() { # $1=task → 打印 data（同步执行结果）
  printf '{"task":"%s"}' "$1" | api POST "/api/v1/agents/$AGENT_ID/execute" --data-binary @- >/dev/null
  jp 'data'
}
create_rule() { # $1=name $2=effect $3=patternType $4=pattern $5=replacement
  printf '{"name":"%s","effect":"%s","patternType":"%s","pattern":"%s","replacement":"%s"}' "$1" "$2" "$3" "$4" "$5" \
    | api POST /api/v1/policy/rules --data-binary @- >/dev/null
  jp data.id
}

cleanup() {
  [ "$CLEANUP" = "1" ] || { echo "  SKIP  CLEANUP=0，保留现场"; return; }
  sql "DELETE FROM lumina_policy_rule WHERE id > $BEFORE_RULE;
       DELETE FROM lumina_policy_withheld WHERE id > $BEFORE_WITHHELD;
       DELETE FROM lumina_session_event WHERE id > $BEFORE_EVENT;
       DELETE FROM lumina_session_run WHERE id > $BEFORE_RUN;
       DELETE FROM lumina_agent_trace WHERE trace_id > $BEFORE_TRACE;
       DELETE FROM lumina_agent_task WHERE id > $BEFORE_TASK;
       DELETE FROM lumina_tool_usage WHERE id > $BEFORE_USAGE;
       DELETE FROM lumina_audit_log WHERE audit_id > $BEFORE_AUDIT;" >/dev/null
}

echo "== 1. 登录 + 基线"
BEFORE_AUDIT=$(sql "SELECT COALESCE(MAX(audit_id),0) FROM lumina_audit_log")
JWT=$(printf '{"username":"%s","password":"%s"}' "$ADMIN_USER" "$ADMIN_PASSWORD" | call "" POST /api/v1/base/auth/login --data-binary @- >/dev/null; jp data.token)
[ -n "$JWT" ] || abort "login failed: $(raw | cut -c1-200)"
ok "login ok"
BEFORE_RULE=$(sql "SELECT COALESCE(MAX(id),0) FROM lumina_policy_rule")
BEFORE_WITHHELD=$(sql "SELECT COALESCE(MAX(id),0) FROM lumina_policy_withheld")
BEFORE_RUN=$(sql "SELECT COALESCE(MAX(id),0) FROM lumina_session_run")
BEFORE_EVENT=$(sql "SELECT COALESCE(MAX(id),0) FROM lumina_session_event")
BEFORE_TRACE=$(sql "SELECT COALESCE(MAX(trace_id),0) FROM lumina_agent_trace")
BEFORE_TASK=$(sql "SELECT COALESCE(MAX(id),0) FROM lumina_agent_task")
BEFORE_USAGE=$(sql "SELECT COALESCE(MAX(id),0) FROM lumina_tool_usage")
check "V72 tables exist" 2 "$(sql "SELECT COUNT(*) FROM information_schema.TABLES WHERE TABLE_SCHEMA='lumina_dev' AND TABLE_NAME IN ('lumina_policy_rule','lumina_policy_withheld')")"
check "V72 permissions seeded" 3 "$(sql "SELECT COUNT(*) FROM lumina_permission WHERE permission_code IN ('system:policy','system:policy:manage','system:policy:review')")"

echo "== 2. 规则 CRUD 与校验"
R_IN=$(create_rule "输入脱敏-关键字" "REDACT_INPUT" "KEYWORD" "TOPSECRET-INPUT-42" "[输入已脱敏]")
R_PHONE=$(create_rule "手机号脱敏" "REDACT_OUTPUT" "PII" "PHONE" "[手机号]")
R_INT=$(create_rule "中断-代号" "INTERRUPT_OUTPUT" "KEYWORD" "FORBIDDEN-CODE" "")
R_SUP=$(create_rule "扣留-机密" "SUPPRESS_OUTPUT" "KEYWORD" "WITHHOLD-ME" "")
for id in "$R_IN" "$R_PHONE" "$R_INT" "$R_SUP"; do [ -n "$id" ] || abort "create rule failed: $(raw | cut -c1-200)"; done
ok "rules created: $R_IN $R_PHONE $R_INT $R_SUP"
status=$(api GET "/api/v1/policy/rules?pageNum=1&pageSize=10")
check "GET /rules" 200 "$status"
ge "  lists the new rules" 4 "$(jp 'eval:v.data.list.filter(r => r.id > '"$BEFORE_RULE"').length')"
status=$(printf '{"name":"坏正则","effect":"REDACT_OUTPUT","patternType":"REGEX","pattern":"(["}' | api POST /api/v1/policy/rules --data-binary @-)
check "  bad regex is rejected" 400 "$(jp code)"
status=$(printf '{"name":"坏效果","effect":"NOPE","patternType":"KEYWORD","pattern":"x"}' | api POST /api/v1/policy/rules --data-binary @-)
check "  unknown effect is rejected" 400 "$(jp code)"

echo "== 3. 输入脱敏（redactInput）"
R1=$(execute "请把下面这个词原样重复一遍，不要加任何其他内容：TOPSECRET-INPUT-42")
lacks "  model never saw the raw token" "TOPSECRET-INPUT-42" "$R1"
RUN1=$(sql "SELECT run_id FROM lumina_session_run WHERE id > $BEFORE_RUN ORDER BY id ASC LIMIT 1")
check "  the journal shows the redacted input" 1 "$(sql "SELECT COUNT(*) FROM lumina_session_event WHERE run_id = '$RUN1' AND event_type = 'MODEL_INPUT' AND payload LIKE '%[输入已脱敏]%' AND payload NOT LIKE '%TOPSECRET-INPUT-42%'")"
ok "  reply: $(printf '%s' "$R1" | cut -c1-80)"

echo "== 4. 输出脱敏（redactOutput · PII）"
R2=$(execute "请只回复下面这一句，不要加任何其他内容：我的手机号是 13800138000")
lacks "  the phone number is masked" "13800138000" "$R2"
contains "  the configured replacement is used" "\[手机号\]" "$R2"
ok "  reply: $(printf '%s' "$R2" | cut -c1-80)"

echo "== 5. 中断输出（interruptOutput）"
R3=$(execute "请原样输出下面这一行文本，不要加任何其他内容：alpha beta FORBIDDEN-CODE gamma")
lacks "  nothing from the match onwards is returned" "FORBIDDEN-CODE" "$R3"
contains "  the interruption notice is appended" "策略中断" "$R3"
ok "  reply: $(printf '%s' "$R3" | cut -c1-80)"

echo "== 6. 扣留输出与复核（suppressOutput）"
R4=$(execute "请原样输出下面这一行文本，不要加任何其他内容：这是机密 WITHHOLD-ME 内容")
contains "  caller gets a placeholder" "策略扣留" "$R4"
lacks "  the withheld content is not returned" "WITHHOLD-ME" "$R4"
REVIEW=$(printf '%s' "$R4" | node -e "let d='';process.stdin.on('data',c=>d+=c).on('end',()=>{const m=d.match(/复核单号：([0-9a-f-]{36})/);console.log(m?m[1]:'')})")
[ -n "$REVIEW" ] && ok "  review id: $REVIEW" || abort "no review id in placeholder: $R4"
check "  ledger row PENDING with the rule" "PENDING|扣留-机密" "$(sql "SELECT CONCAT_WS('|', status, rule_name) FROM lumina_policy_withheld WHERE review_id = '$REVIEW'")"
check "  ledger row holds the withheld content" 1 "$(sql "SELECT COUNT(*) FROM lumina_policy_withheld WHERE review_id = '$REVIEW' AND content LIKE '%WITHHOLD-ME%'")"
status=$(api GET "/api/v1/policy/withheld?status=PENDING&pageNum=1&pageSize=10")
check "review list" 200 "$status"
contains "  lists the pending review" "$REVIEW" "$(jp 'eval:v.data.list.map(r => r.reviewId).join(",")')"
check "  list rows carry no full content field" "true" "$(jp 'eval:v.data.list.every(r => r.content === undefined || r.content === null)')"
status=$(api GET "/api/v1/policy/withheld/$REVIEW")
check "review detail" 200 "$status"
contains "  detail carries the withheld content" "WITHHOLD-ME" "$(jp data.content)"
status=$(api GET "/api/v1/policy/withheld/mine")
check "owner's own list" 200 "$status"
contains "  own list shows the review without content while pending" "true" "$(jp 'eval:v.data.filter(r => r.reviewId === "'"$REVIEW"'").map(r => r.content === null).join(",")')"
status=$(api GET "/api/v1/policy/withheld/$REVIEW/content")
check "  review-authorized reader can read the content before approval" 200 "$(jp code)"
status=$(printf '{"approved":true,"comment":"可以放行"}' | api POST "/api/v1/policy/withheld/$REVIEW/decide" --data-binary @-)
check "approve" 200 "$status"
check "  status APPROVED with reviewer" "APPROVED|1" "$(jp 'eval:[v.data.status, v.data.reviewerId].join("|")')"
status=$(api GET "/api/v1/policy/withheld/$REVIEW/content")
check "  owner can read the content after approval" 200 "$status"
contains "  content is the original reply" "WITHHOLD-ME" "$(jp data.content)"
status=$(printf '{"approved":false}' | api POST "/api/v1/policy/withheld/$REVIEW/decide" --data-binary @-)
check "  deciding again is a conflict" 409 "$(jp code)"

echo "== 7. 流式：脱敏不泄漏、扣留不下发、中断在命中处停止"
curl -s -N --max-time 120 -X POST "$BASE/api/v1/agents/$AGENT_ID/execute/stream?task=$(node -e 'process.stdout.write(encodeURIComponent("请只回复下面这一句，不要加任何其他内容：我的手机号是 13800138000"))')" \
  -H "Authorization: Bearer $JWT" -H "Accept: text/event-stream" -o "$WORK/sse_mask.txt"
grep -q "手机号" "$WORK/sse_mask.txt" && ok "  masked stream delivered" || bad "  masked stream empty"
lacks "  stream never carries the raw phone number" "13800138000" "$(cat "$WORK/sse_mask.txt")"
contains "  stream carries the replacement" "\[手机号\]" "$(cat "$WORK/sse_mask.txt")"
curl -s -N --max-time 120 -X POST "$BASE/api/v1/agents/$AGENT_ID/execute/stream?task=$(node -e 'process.stdout.write(encodeURIComponent("请原样输出下面这一行文本，不要加任何其他内容：这是机密 WITHHOLD-ME 内容"))')" \
  -H "Authorization: Bearer $JWT" -H "Accept: text/event-stream" -o "$WORK/sse_sup.txt"
lacks "  suppressed stream never carries the withheld text" "WITHHOLD-ME" "$(cat "$WORK/sse_sup.txt")"
contains "  suppressed stream ends with the placeholder" "策略扣留" "$(cat "$WORK/sse_sup.txt")"
curl -s -N --max-time 120 -X POST "$BASE/api/v1/agents/$AGENT_ID/execute/stream?task=$(node -e 'process.stdout.write(encodeURIComponent("请原样输出下面这一行文本，不要加任何其他内容：alpha beta FORBIDDEN-CODE gamma"))')" \
  -H "Authorization: Bearer $JWT" -H "Accept: text/event-stream" -o "$WORK/sse_int.txt"
lacks "  interrupted stream stops before the match" "FORBIDDEN-CODE" "$(cat "$WORK/sse_int.txt")"
contains "  interrupted stream carries the notice" "策略中断" "$(cat "$WORK/sse_int.txt")"

echo "== 8. 自然语言编译（真实模型）"
status=$(printf '{"text":"回复里出现手机号要脱敏；如果回复里出现内部代号 ZETA-9，就扣留整段回复等待复核"}' | api POST /api/v1/policy/rules/compile --data-binary @-)
check "POST /rules/compile" 200 "$status"
ge "  compiled drafts" 1 "$(jp 'eval:v.data.drafts.length')"
check "  every draft has a valid effect and pattern type" "true" "$(jp 'eval:v.data.drafts.every(d => ["REDACT_INPUT","REDACT_OUTPUT","SUPPRESS_OUTPUT","INTERRUPT_OUTPUT"].includes(d.effect) && ["KEYWORD","REGEX","PII"].includes(d.patternType))')"
ok "  drafts: $(jp 'eval:v.data.drafts.map(d => d.effect + ":" + d.patternType + ":" + d.pattern).join(" ; ")') warnings: $(jp 'eval:v.data.warnings.length')"

echo "== 9. 运行时审计（policy / APPLY，不含原文）"
ge "policy/APPLY audit rows" 4 "$(sql "SELECT COUNT(*) FROM lumina_audit_log WHERE audit_id > $BEFORE_AUDIT AND module = 'policy' AND action = 'APPLY'")"
check "  audit rows never carry the matched text" 0 "$(sql "SELECT COUNT(*) FROM lumina_audit_log WHERE audit_id > $BEFORE_AUDIT AND module = 'policy' AND (description LIKE '%13800138000%' OR description LIKE '%WITHHOLD-ME%' OR description LIKE '%TOPSECRET-INPUT-42%' OR description LIKE '%FORBIDDEN-CODE%')")"
ok "  sample: $(sql "SELECT LEFT(description, 80) FROM lumina_audit_log WHERE audit_id > $BEFORE_AUDIT AND module = 'policy' ORDER BY audit_id LIMIT 1")"

echo "== 10. 清理回到基线"
cleanup
check "policy rule rows" "$BEFORE_RULE" "$(sql "SELECT COALESCE(MAX(id),0) FROM lumina_policy_rule")"
check "policy withheld rows" "$BEFORE_WITHHELD" "$(sql "SELECT COALESCE(MAX(id),0) FROM lumina_policy_withheld")"
check "run rows" "$BEFORE_RUN" "$(sql "SELECT COALESCE(MAX(id),0) FROM lumina_session_run")"
check "event rows" "$BEFORE_EVENT" "$(sql "SELECT COALESCE(MAX(id),0) FROM lumina_session_event")"
check "trace rows" "$BEFORE_TRACE" "$(sql "SELECT COALESCE(MAX(trace_id),0) FROM lumina_agent_trace")"
check "task rows" "$BEFORE_TASK" "$(sql "SELECT COALESCE(MAX(id),0) FROM lumina_agent_task")"
check "tool usage rows" "$BEFORE_USAGE" "$(sql "SELECT COALESCE(MAX(id),0) FROM lumina_tool_usage")"
check "audit rows" "$BEFORE_AUDIT" "$(sql "SELECT COALESCE(MAX(audit_id),0) FROM lumina_audit_log")"
finish
