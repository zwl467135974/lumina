#!/usr/bin/env bash
# Lumina 入站 Webhook 触发器冒烟：对一个运行中的真实进程走完整条链路
# （创建 WEBHOOK 触发器 → 签名调用 → 真实模型执行 → 防重放 / 过期 / 伪造 / 超限 / 停用 / 限频 → 轮换 → 落库核对 → 清理）。
#
# 前置：
#   - 单体进程已启动（默认 http://127.0.0.1:8080，可用 BASE 覆盖），且配置了可用的 LLM（第 2 步起会真实执行几次 Agent）
#   - 本机有 node、curl、openssl；配置了 MySQL 客户端（第 6 步核对落库，可用 MYSQL_BIN / MYSQL_PASSWORD 覆盖）
#     与 redis-cli（第 2 步核对 nonce 记录，可用 REDIS_CLI 覆盖；命令不存在则跳过该项）
#   - 管理员账号 admin / admin123（可用 ADMIN_USER / ADMIN_PASSWORD 覆盖）；AGENT_ID 默认 1，须是启用状态的 Agent
#
# 用法：bash scripts/trigger/webhook_trigger_smoke.sh
#
# 说明：脚本自己创建触发器，结束时清理本次产生的触发器 / 任务 / 会话 / 消息 / 链路 / 工具用量 / 审计行
#       （CLEANUP=0 保留现场）。签名密钥只存在于本次运行的 shell 变量里，不落盘、不打印。
set -u
BASE=${BASE:-http://127.0.0.1:8080}
ADMIN_USER=${ADMIN_USER:-admin}
ADMIN_PASSWORD=${ADMIN_PASSWORD:-admin123}
AGENT_ID=${AGENT_ID:-1}
MYSQL_BIN=${MYSQL_BIN:-"/c/Program Files/MySQL/MySQL Server 8.0/bin/mysql.exe"}
MYSQL_PASSWORD=${MYSQL_PASSWORD:-123456}
REDIS_CLI=${REDIS_CLI:-/d/Redis/redis-cli.exe}
CLEANUP=${CLEANUP:-1}
WORK=$(mktemp -d)
trap 'rm -rf "$WORK"' EXIT
OUT="$WORK/out.json"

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

# SNIPPET-BEGIN —— 触发器页"Webhook 凭据"对话框给出的调用示例。与前端 src/views/trigger/trigger-form.ts 的
# signingExample() 逐行一致（前端单测守护）：这里原样执行，保证界面示例是验证过能跑通的。
read -r -d '' SNIPPET <<'EOF'
BODY='{"event":"deploy","ok":true}'
TS=$(date +%s); NONCE=$(openssl rand -hex 16)
SIG=$(printf '%s.%s.%s' "$TS" "$NONCE" "$BODY" \
  | openssl dgst -sha256 -hmac "$SECRET" | awk '{print $NF}')
curl -X POST '$URL' \
  -H 'Content-Type: application/json' \
  -H "X-Lumina-Timestamp: $TS" -H "X-Lumina-Nonce: $NONCE" \
  -H "X-Lumina-Signature: sha256=$SIG" -d "$BODY"
EOF
# SNIPPET-END

pass=0; fail=0
ok()  { echo "  PASS  $1"; pass=$((pass+1)); }
bad() { echo "  FAIL  $1"; fail=$((fail+1)); }
check() { if [ "$2" = "$3" ]; then ok "$1 -> $3"; else bad "$1: expected [$2] got [$3]"; fi; }
contains() { if printf '%s' "$3" | grep -q -- "$2"; then ok "$1"; else bad "$1: [$3] lacks [$2]"; fi; }
lacks() { if printf '%s' "$3" | grep -q -- "$2"; then bad "$1: [$3] contains [$2]"; else ok "$1"; fi; }
sql() { "$MYSQL_BIN" -uroot -p"$MYSQL_PASSWORD" -h127.0.0.1 lumina_dev -N -B -e "$1" 2>/dev/null | tr -d '\r'; }

api() { # method path [curl args...]（管理员 JWT）；请求体经 stdin；输出 HTTP 状态码，响应体在 $OUT
  local method=$1 path=$2; shift 2
  curl -s -o "$OUT" -w "%{http_code}" -X "$method" "$BASE$path" -H "Content-Type: application/json" \
    -H "Authorization: Bearer $JWT" "$@"
}
post() { # path body [curl args...] → HTTP 状态码，响应体在 $OUT（公开回调，不带 JWT）
  local path=$1 body=$2; shift 2
  curl -s -o "$OUT" -w "%{http_code}" -X POST "$BASE$path" -H "Content-Type: application/json" --data-binary "$body" "$@"
}
sign() { printf '%s.%s.%s' "$2" "$3" "$4" | openssl dgst -sha256 -hmac "$1" | awk '{print $NF}'; }
hook() { # path secret body timestamp nonce → 带完整签名头的调用
  local path=$1 secret=$2 body=$3 ts=$4 nonce=$5
  post "$path" "$body" -H "X-Lumina-Timestamp: $ts" -H "X-Lumina-Nonce: $nonce" \
    -H "X-Lumina-Signature: sha256=$(sign "$secret" "$ts" "$nonce" "$body")"
}
hook_file() { # path secret bodyfile timestamp nonce → 同 hook，报文从文件读（超限用例）
  local path=$1 secret=$2 file=$3 ts=$4 nonce=$5 sig
  sig=$({ printf '%s.%s.' "$ts" "$nonce"; cat "$file"; } | openssl dgst -sha256 -hmac "$secret" | awk '{print $NF}')
  curl -s -o "$OUT" -w "%{http_code}" -X POST "$BASE$path" -H "Content-Type: application/json" --data-binary "@$file" \
    -H "X-Lumina-Timestamp: $ts" -H "X-Lumina-Nonce: $nonce" -H "X-Lumina-Signature: sha256=$sig"
}
run_snippet() { # 原样执行界面示例：curl 被包一层以捕获状态码与响应体
  URL=$1; SECRET=$2; export URL SECRET
  local snippet=${SNIPPET/'$URL'/$URL}
  ( curl() { command curl -s -o "$OUT" -w "%{http_code}" "$@"; }; eval "$snippet" )
}
wait_task() { # taskUuid → 轮询到终态（最长 150s），输出状态
  local i status=""
  for i in $(seq 1 75); do
    local code; code=$(api GET "/api/v1/agents/tasks/$1")
    [ "$code" = 200 ] || { echo "HTTP_$code"; return; }
    status=$(jp data.status)
    case "$status" in COMPLETED|SUCCESS|FAILED|CANCELLED) echo "$status"; return;; esac
    sleep 2
  done
  echo "${status:-TIMEOUT}"
}
nonce=$(openssl rand -hex 16)
BODY='{"event":"deploy","ok":true}'
NOW=$(date +%s)
TASKS=()          # 本次受理的任务，清理前等它们跑完
ACCEPTED=0
JWT=""            # 登录后才有值；api() 引用它，set -u 下必须先声明

finish() { echo; echo "passed: $pass, failed: $fail"; [ "$fail" = 0 ]; }
abort() { # 登录 / 建触发器失败时没有后续可测：清理后直接退出
  bad "$1"
  cleanup
  finish
  exit 1
}

BEFORE_TRIGGER=$(sql "SELECT COUNT(*) FROM lumina_agent_trigger")
BEFORE_AUDIT=$(sql "SELECT COALESCE(MAX(audit_id),0) FROM lumina_audit_log")
BEFORE_TASK=$(sql "SELECT COALESCE(MAX(id),0) FROM lumina_agent_task")
BEFORE_CONV=$(sql "SELECT COALESCE(MAX(conversation_id),0) FROM lumina_conversation")
BEFORE_MSG=$(sql "SELECT COALESCE(MAX(message_id),0) FROM lumina_message")
BEFORE_TRACE=$(sql "SELECT COALESCE(MAX(trace_id),0) FROM lumina_agent_trace")
BEFORE_USAGE=$(sql "SELECT COALESCE(MAX(id),0) FROM lumina_tool_usage")
TRIGGER_IDS=""

cleanup() {
  [ "$CLEANUP" = "1" ] || { echo "  SKIP  CLEANUP=0，保留现场"; return; }
  [ -n "$TRIGGER_IDS" ] || return
  for id in ${TRIGGER_IDS//,/ }; do
    api DELETE "/api/v1/agents/triggers/$id" >/dev/null
    # nonce / 限频记录（本来会自己过期，顺手清掉）
    [ -x "$REDIS_CLI" ] && "$REDIS_CLI" keys "lumina:trigger:webhook:*:$id:*" 2>/dev/null | tr -d '\r' \
      | xargs -r "$REDIS_CLI" del >/dev/null 2>&1
  done
  # 本次任务 = 触发器任务行 + 同步管线为每次执行另记的 "(sync)" 行（trigger_id 为空）。用派生表而不是
  # 临时表，并显式 COLLATE：lumina_agent_task 的 *_uuid 是 utf8mb4_0900_ai_ci，trace / conversation 是
  # utf8mb4_unicode_ci，跨表比较会报 Illegal mix of collations
  local tasks="SELECT t.%s COLLATE utf8mb4_unicode_ci AS v FROM lumina_agent_task t WHERE t.trigger_id IN ($TRIGGER_IDS)
          OR (t.id > $BEFORE_TASK AND t.input_text = '(sync)' AND t.agent_id = $AGENT_ID)"
  local conv="SELECT x.v FROM ($(printf "$tasks" conversation_uuid)) x"
  local uuid="SELECT x.v FROM ($(printf "$tasks" task_uuid)) x"
  sql "DELETE m FROM lumina_message m JOIN lumina_conversation c ON c.conversation_id = m.conversation_id
         WHERE c.conversation_uuid IN ($conv);
       DELETE FROM lumina_conversation WHERE conversation_uuid IN ($conv);
       DELETE FROM lumina_agent_trace WHERE task_uuid IN ($uuid);
       DELETE FROM lumina_agent_task WHERE task_uuid IN ($uuid);
       DELETE FROM lumina_agent_trigger WHERE id IN ($TRIGGER_IDS);
       DELETE FROM lumina_tool_usage WHERE id > $BEFORE_USAGE;
       DELETE FROM lumina_audit_log WHERE audit_id > $BEFORE_AUDIT;"
}

echo "== 1. 登录 + 创建触发器"
status=$(printf '{"username":"%s","password":"%s"}' "$ADMIN_USER" "$ADMIN_PASSWORD" | api POST /api/v1/base/auth/login --data-binary @-)
JWT=$(jp data.token)
check "login" 200 "$status"
[ -n "$JWT" ] || abort "login returned no token: $(raw | cut -c1-200)"
status=$(printf '{"name":"smoke-webhook","triggerType":"WEBHOOK","agentId":%s,"inputText":"用一句话说明收到的事件。","payloadTemplate":"事件 {{payload.event}}，ok={{payload.ok}}，来源 {{header.X-Event}}"}' "$AGENT_ID" \
  | api POST /api/v1/agents/triggers --data-binary @-)
ID=$(jp data.id); SECRET=$(jp data.webhookSecret); PATH_A=$(jp data.webhookPath)
TRIGGER_IDS="${TRIGGER_IDS:+$TRIGGER_IDS,}$ID"
check "create WEBHOOK trigger" 200 "$status"
[ -n "$ID" ] && [ -n "$SECRET" ] && [ -n "$PATH_A" ] || abort "no usable trigger: $(raw | cut -c1-200)"
check "triggerType" WEBHOOK "$(jp data.triggerType)"
[ "$(printf '%s' "$SECRET" | wc -c)" = 43 ] && ok "secret is 43 chars" || bad "secret length $(printf '%s' "$SECRET" | wc -c)"
contains "webhookPath is the public endpoint" "/api/v1/public/webhooks/triggers/" "$PATH_A"
check "cronExpr is empty" "" "$(jp data.cronExpr)"
ENC=$(sql "SELECT webhook_secret_enc FROM lumina_agent_trigger WHERE id = $ID")
lacks "db stores the encrypted secret, not the plaintext" "$SECRET" "$ENC"
[ -n "$ENC" ] && ok "encrypted secret is non-empty" || bad "encrypted secret is empty"
status=$(printf '{"name":"x","triggerType":"WEBHOOK","agentId":%s,"inputText":"x","cronExpr":"0 0 9 * * *"}' "$AGENT_ID" | api POST /api/v1/agents/triggers --data-binary @-)
# 管理接口沿用平台约定：HTTP 200 + body.code（只有公开回调端点返回真实状态码）
check "WEBHOOK + cron rejected" 400 "$(jp code)"
check "  errCode AGENT_TRIGGER_TYPE_INVALID" 20082 "$(jp errCode)"
status=$(printf '{"name":"x","triggerType":"CRON","agentId":%s,"inputText":"x"}' "$AGENT_ID" | api POST /api/v1/agents/triggers --data-binary @-)
check "CRON without cron rejected" 400 "$(jp code)"
status=$(printf '{"name":"x","triggerType":"WEBHOOK","agentId":%s,"inputText":"x","payloadTemplate":"{{env.HOME}}"}' "$AGENT_ID" | api POST /api/v1/agents/triggers --data-binary @-)
check "unknown placeholder rejected" 400 "$(jp code)"
status=$(printf '{"name":"smoke-cron","triggerType":"CRON","agentId":%s,"inputText":"x","cronExpr":"0 0 9 * * *"}' "$AGENT_ID" | api POST /api/v1/agents/triggers --data-binary @-)
CRON_ID=$(jp data.id); TRIGGER_IDS="${TRIGGER_IDS:+$TRIGGER_IDS,}$CRON_ID"
check "create CRON trigger" 200 "$status"
status=$(api POST "/api/v1/agents/triggers/$CRON_ID/webhook-secret/rotate")
check "rotate secret on a CRON trigger rejected" 400 "$(jp code)"

echo "== 2. 签名调用（界面示例原样执行）→ 真实模型执行"
status=$(run_snippet "$BASE$PATH_A" "$SECRET")
check "signed callback accepted" 200 "$status"
check "accepted" true "$(jp data.accepted)"
TASK1=$(jp data.taskUuid); TASKS+=("$TASK1"); ACCEPTED=$((ACCEPTED+1))
[ -n "$TASK1" ] && ok "taskUuid returned" || bad "no taskUuid: $(raw | cut -c1-200)"
if [ -x "$REDIS_CLI" ]; then
  # Windows 版 redis-cli 的 --scan 不输出，开发库键少，直接 KEYS
  NONCE_KEYS=$("$REDIS_CLI" keys "lumina:trigger:webhook:nonce:$ID:*" 2>/dev/null | tr -d '\r' | grep -c "nonce:$ID:")
  check "nonce recorded in Redis (hashed, per trigger)" 1 "$NONCE_KEYS"
  TTL=$("$REDIS_CLI" keys "lumina:trigger:webhook:nonce:$ID:*" 2>/dev/null | tr -d '\r' | head -1 | xargs -r "$REDIS_CLI" ttl 2>/dev/null | tr -d '\r')
  [ -n "$TTL" ] && [ "$TTL" -le 600 ] && ok "nonce TTL within 10 min ($TTL s)" || bad "nonce TTL [$TTL]"
else
  echo "  SKIP  redis-cli not found: $REDIS_CLI"
fi
FINAL=$(wait_task "$TASK1")
check "task finished" COMPLETED "$FINAL"
api GET "/api/v1/agents/tasks/$TASK1" >/dev/null
INPUT=$(jp data.inputText)
contains "task input carries the rendered template" "事件 deploy，ok=true" "$INPUT"
contains "task input frames the payload as data" "----- WEBHOOK PAYLOAD" "$INPUT"
contains "task input keeps the trigger's instruction" "用一句话说明收到的事件。" "$INPUT"
check "task.triggerId" "$ID" "$(jp data.triggerId)"
[ "$(jp data.totalTokens)" -gt 0 ] && ok "model consumed tokens ($(jp data.totalTokens))" || bad "totalTokens=$(jp data.totalTokens)"
api GET "/api/v1/agents/triggers/$ID" >/dev/null
check "trigger lastStatus" SUCCESS "$(jp data.lastStatus)"
[ -n "$(jp data.lastFireAt)" ] && ok "trigger lastFireAt recorded" || bad "lastFireAt empty"
lacks "detail response never carries the secret" "webhookSecret" "$(raw)"
api GET "/api/v1/agents/triggers?pageNum=1&pageSize=50" >/dev/null
lacks "list response never carries the secret" "webhookSecret" "$(raw)"
check "db task.trigger_id" "$ID" "$(sql "SELECT trigger_id FROM lumina_agent_task WHERE task_uuid = '$TASK1'")"

echo "== 3. 拒绝路径"
TS=$((NOW - 30)); NONCE="replay-$nonce"
SIG="sha256=$(sign "$SECRET" "$TS" "$NONCE" "$BODY")"
status=$(post "$PATH_A" "$BODY" -H "X-Lumina-Timestamp: $TS" -H "X-Lumina-Nonce: $NONCE" -H "X-Lumina-Signature: $SIG")
check "valid signed request accepted (baseline for replay)" 200 "$status"
ACCEPTED=$((ACCEPTED+1)); T=$(jp data.taskUuid); TASKS+=("$T")
status=$(post "$PATH_A" "$BODY" -H "X-Lumina-Timestamp: $TS" -H "X-Lumina-Nonce: $NONCE" -H "X-Lumina-Signature: $SIG")
check "replayed request" 409 "$status"
check "  errCode AGENT_TRIGGER_WEBHOOK_REPLAYED" 20084 "$(jp errCode)"
status=$(hook "$PATH_A" "$SECRET" "$BODY" $((NOW - 600)) "expired-$nonce")
check "expired timestamp" 401 "$status"
check "  errCode AGENT_TRIGGER_WEBHOOK_UNAUTHORIZED" 20083 "$(jp errCode)"
status=$(hook "$PATH_A" "$SECRET" "$BODY" $((NOW + 600)) "future-$nonce")
check "future timestamp beyond the window" 401 "$status"
status=$(hook "$PATH_A" "not-the-right-secret-0123456789abcdef" "$BODY" "$NOW" "wrong-$nonce")
check "wrong secret" 401 "$status"
status=$(post "$PATH_A" '{"event":"deploy","ok":true}' -H "X-Lumina-Timestamp: $NOW" -H "X-Lumina-Nonce: tamper-$nonce" \
  -H "X-Lumina-Signature: sha256=$(sign "$SECRET" "$NOW" "tamper-$nonce" '{"event":"deploy","ok":false}')")
check "tampered body (signature computed over other bytes)" 401 "$status"
status=$(post "$PATH_A" "$BODY" -H "X-Lumina-Timestamp: $NOW" -H "X-Lumina-Signature: sha256=$(sign "$SECRET" "$NOW" "noheader-$nonce" "$BODY")")
check "missing nonce header" 401 "$status"
status=$(hook "$PATH_A" "$SECRET" "$BODY" "$NOW" "short")
check "nonce too short" 401 "$status"
status=$(post "$PATH_A" "$BODY" -H "X-Lumina-Timestamp: $NOW" -H "X-Lumina-Nonce: malsig-$nonce" -H "X-Lumina-Signature: sha256=zz")
check "malformed signature" 401 "$status"
status=$(post "$PATH_A" "$BODY")
check "no signature headers at all" 401 "$status"
# 大写十六进制：同一份签名改大写后仍应通过
status=$(post "$PATH_A" "$BODY" -H "X-Lumina-Timestamp: $NOW" -H "X-Lumina-Nonce: upper-$nonce" \
  -H "X-Lumina-Signature: sha256=$(sign "$SECRET" "$NOW" "upper-$nonce" "$BODY" | tr 'a-f' 'A-F')")
check "uppercase hex signature accepted" 200 "$status"
ACCEPTED=$((ACCEPTED+1)); TASKS+=("$(jp data.taskUuid)")
status=$(hook "/api/v1/public/webhooks/triggers/${PATH_A##*/}xxxx" "$SECRET" "$BODY" "$NOW" "unknown-$nonce")
check "unknown token" 404 "$status"
status=$(curl -s -o "$OUT" -w "%{http_code}" -X GET "$BASE$PATH_A")
check "GET on the callback URL" 405 "$status"
status=$(curl -s -o "$OUT" -w "%{http_code}" -X DELETE "$BASE$PATH_A")
check "DELETE on the callback URL" 405 "$status"
api PUT "/api/v1/agents/triggers/$ID/pause" >/dev/null
status=$(hook "$PATH_A" "$SECRET" "$BODY" "$NOW" "paused-$nonce")
check "paused trigger (genuine signature)" 409 "$status"
check "  errCode AGENT_TRIGGER_WEBHOOK_DISABLED" 20087 "$(jp errCode)"
status=$(hook "$PATH_A" "not-the-right-secret-0123456789abcdef" "$BODY" "$NOW" "paused-forged-$nonce")
check "paused trigger is not disclosed to a forged caller" 401 "$status"
check "  errCode is still UNAUTHORIZED" 20083 "$(jp errCode)"
api PUT "/api/v1/agents/triggers/$ID/resume" >/dev/null
status=$(hook "$PATH_A" "$SECRET" "$BODY" "$NOW" "resumed-$nonce")
check "resumed trigger accepts again" 200 "$status"
ACCEPTED=$((ACCEPTED+1)); TASKS+=("$(jp data.taskUuid)")

echo "== 4. 体积上限与限频"
# 报文走文件：命令行放不下 70KB 参数
head -c 70000 /dev/zero | tr '\0' x > "$WORK/huge.json"
status=$(hook_file "$PATH_A" "$SECRET" "$WORK/huge.json" "$NOW" "huge-$nonce")
check "body over max-body-bytes" 413 "$status"
check "  errCode AGENT_TRIGGER_WEBHOOK_TOO_LARGE" 20086 "$(jp errCode)"
status=$(printf '{"name":"smoke-webhook-rate","triggerType":"WEBHOOK","agentId":%s,"inputText":"x"}' "$AGENT_ID" | api POST /api/v1/agents/triggers --data-binary @-)
RATE_ID=$(jp data.id); PATH_B=$(jp data.webhookPath); TRIGGER_IDS="${TRIGGER_IDS:+$TRIGGER_IDS,}$RATE_ID"
check "create a second trigger for the rate-limit test" 200 "$status"
last=""
for i in $(seq 1 61); do last=$(post "$PATH_B" "$BODY" -H "X-Lumina-Signature: sha256=zz"); done
check "61st unsigned request within a minute" 429 "$last"
check "  errCode AGENT_TRIGGER_WEBHOOK_RATE_LIMITED" 20085 "$(jp errCode)"

echo "== 5. 轮换"
status=$(api POST "/api/v1/agents/triggers/$ID/webhook-secret/rotate")
NEW_SECRET=$(jp data.webhookSecret)
check "rotate secret" 200 "$status"
[ -n "$NEW_SECRET" ] && [ "$NEW_SECRET" != "$SECRET" ] && ok "new secret differs from the old one" || bad "secret not rotated"
status=$(hook "$PATH_A" "$SECRET" "$BODY" "$NOW" "oldsecret-$nonce")
check "old secret rejected after rotation" 401 "$status"
status=$(hook "$PATH_A" "$NEW_SECRET" "$BODY" "$NOW" "newsecret-$nonce")
check "new secret accepted" 200 "$status"
ACCEPTED=$((ACCEPTED+1)); TASKS+=("$(jp data.taskUuid)")
lacks "db stores the rotated secret encrypted" "$NEW_SECRET" "$(sql "SELECT webhook_secret_enc FROM lumina_agent_trigger WHERE id = $ID")"
status=$(api POST "/api/v1/agents/triggers/$ID/webhook-token/rotate")
NEW_PATH=$(jp data.webhookPath)
check "rotate token" 200 "$status"
[ -n "$NEW_PATH" ] && [ "$NEW_PATH" != "$PATH_A" ] && ok "new path differs from the old one" || bad "token not rotated"
status=$(hook "$PATH_A" "$NEW_SECRET" "$BODY" "$NOW" "oldpath-$nonce")
check "old address is 404 after rotation" 404 "$status"
status=$(hook "$NEW_PATH" "$NEW_SECRET" "$BODY" "$NOW" "newpath-$nonce")
check "new address accepted" 200 "$status"
ACCEPTED=$((ACCEPTED+1)); TASKS+=("$(jp data.taskUuid)")

echo "== 6. 落库与审计"
AUDIT=$(sql "SELECT COUNT(*) FROM lumina_audit_log WHERE audit_id > $BEFORE_AUDIT AND module = 'agent_trigger' AND action = 'EXECUTE' AND description = 'Webhook 触发' AND status = 1")
[ "$AUDIT" -eq "$ACCEPTED" ] && ok "one EXECUTE audit row per accepted callback ($AUDIT)" || bad "audit rows [$AUDIT] vs accepted [$ACCEPTED]"
TASK_ROWS=$(sql "SELECT COUNT(*) FROM lumina_agent_task WHERE trigger_id IN ($ID, $RATE_ID)")
check "one task row per accepted callback" "$ACCEPTED" "$TASK_ROWS"
for t in "${TASKS[@]}"; do [ -n "$t" ] && wait_task "$t" >/dev/null; done

echo "== 7. 清理"
cleanup
check "trigger rows back to the pre-smoke state" "$BEFORE_TRIGGER" "$(sql "SELECT COUNT(*) FROM lumina_agent_trigger")"
check "task rows" "$BEFORE_TASK" "$(sql "SELECT COALESCE(MAX(id),0) FROM lumina_agent_task")"
check "conversation rows" "$BEFORE_CONV" "$(sql "SELECT COALESCE(MAX(conversation_id),0) FROM lumina_conversation")"
check "message rows" "$BEFORE_MSG" "$(sql "SELECT COALESCE(MAX(message_id),0) FROM lumina_message")"
check "trace rows" "$BEFORE_TRACE" "$(sql "SELECT COALESCE(MAX(trace_id),0) FROM lumina_agent_trace")"
check "tool usage rows" "$BEFORE_USAGE" "$(sql "SELECT COALESCE(MAX(id),0) FROM lumina_tool_usage")"
check "audit rows" "$BEFORE_AUDIT" "$(sql "SELECT COALESCE(MAX(audit_id),0) FROM lumina_audit_log")"

finish
