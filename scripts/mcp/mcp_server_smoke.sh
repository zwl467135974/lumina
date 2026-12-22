#!/usr/bin/env bash
# Lumina MCP Server 冒烟：对一个运行中的真实进程走完整条链路（认证 → /mcp → 工具 → 审计 → 自环）。
#
# 前置：
#   - 单体进程已启动（默认 http://127.0.0.1:8080，可用 BASE 覆盖），且 MCP_ENABLED=true（第 7 步自环需要客户端注册表）
#   - 配置了可用的 LLM（第 4 步真实执行一次 Agent）
#   - 本机有 node、curl；配置了 MySQL 客户端（第 6 步核对审计，可用 MYSQL_BIN / MYSQL_PASSWORD 覆盖）
#   - 管理员账号 admin / admin123（可用 ADMIN_USER / ADMIN_PASSWORD 覆盖）
#
# 用法：bash scripts/mcp/mcp_server_smoke.sh
#
# 说明：脚本自己创建所需 API Token 并在结束时吊销；Token 只存在于本次运行的 shell 变量里，不落盘。
#       它会留下少量真实业务数据（一次 Agent 执行的 trace、若干审计行），需要时自行清理。
set -u
BASE=${BASE:-http://127.0.0.1:8080}
ADMIN_USER=${ADMIN_USER:-admin}
ADMIN_PASSWORD=${ADMIN_PASSWORD:-admin123}
MYSQL_BIN=${MYSQL_BIN:-"/c/Program Files/MySQL/MySQL Server 8.0/bin/mysql.exe"}
MYSQL_PASSWORD=${MYSQL_PASSWORD:-123456}
WORK=$(mktemp -d)
trap 'rm -rf "$WORK"' EXIT
OUT="$WORK/out.json"

cat > "$WORK/jp.js" <<'EOF'
// stdin: JSON 或 SSE（取最后一条 data:）；argv[2]: 点路径（支持 a[0].b），"raw" 原样输出
let d = '';
process.stdin.on('data', c => d += c).on('end', () => {
  if (process.argv[2] === 'raw') { process.stdout.write(d); return; }
  if (/^event:|^data:/m.test(d)) {
    const lines = d.split(/\r?\n/).filter(l => l.startsWith('data:'));
    d = lines.length ? lines[lines.length - 1].slice(5).trim() : '';
  }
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

pass=0; fail=0
ok()  { echo "  PASS  $1"; pass=$((pass+1)); }
bad() { echo "  FAIL  $1"; fail=$((fail+1)); }
check() { if [ "$2" = "$3" ]; then ok "$1 -> $3"; else bad "$1: expected [$2] got [$3]"; fi; }
contains() { if printf '%s' "$3" | grep -q -- "$2"; then ok "$1"; else bad "$1: [$3] lacks [$2]"; fi; }
sql() { "$MYSQL_BIN" -uroot -p"$MYSQL_PASSWORD" -h127.0.0.1 lumina_dev -N -B -e "$1" 2>/dev/null | tr -d '\r'; }

http() { # method path token [curl args...]；请求体经 stdin；输出 HTTP 状态码，响应体在 $OUT
  local method=$1 path=$2 token=$3; shift 3
  curl -s -o "$OUT" -w "%{http_code}" -X "$method" "$BASE$path" -H "Content-Type: application/json" \
    ${token:+-H "Authorization: Bearer $token"} "$@"
}
mcp() { # token method params id [curl args...]
  local token=$1 method=$2 params=$3 id=$4; shift 4
  printf '{"jsonrpc":"2.0","id":%s,"method":"%s","params":%s}' "$id" "$method" "$params" \
  | curl -s -o "$OUT" -w "%{http_code}" -X POST "$BASE/mcp" -H "Content-Type: application/json" \
      -H "Accept: application/json, text/event-stream" -H "MCP-Protocol-Version: 2025-06-18" \
      ${token:+-H "Authorization: Bearer $token"} "$@" --data-binary @-
}
names_of() { # 从 stdin 的 JSON 数组里取 name，逗号拼接（$1: 可选过滤子串）
  node -e 'let d="";process.stdin.on("data",c=>d+=c).on("end",()=>{const f=process.argv[1];console.log(JSON.parse(d).filter(t=>!f||JSON.stringify(t).includes(f)).map(t=>t.name).join(","))})' "$1"
}

BEFORE_AUDIT=$(sql "SELECT COALESCE(MAX(audit_id),0) FROM lumina_audit_log")

echo "== 1. 登录 + 签发 API Token"
status=$(printf '{"username":"%s","password":"%s"}' "$ADMIN_USER" "$ADMIN_PASSWORD" | http POST /api/v1/base/auth/login "" --data-binary @-)
JWT=$(jp data.token)
check "login" 200 "$status"
[ -n "$JWT" ] && ok "jwt issued" || bad "no jwt: $(raw | cut -c1-200)"
status=$(printf '{"name":"mcp-smoke-default"}' | http POST /api/v1/base/api-tokens "$JWT" --data-binary @-)
TOKEN=$(jp data.token); TOKEN_ID=$(jp data.id)
check "create default-scope token (agent:execute)" 200 "$status"
case "$TOKEN" in sk-*) ok "token is sk-";; *) bad "unexpected token format";; esac
status=$(printf '{"name":"mcp-smoke-listonly","scopes":"agent:list"}' | http POST /api/v1/base/api-tokens "$JWT" --data-binary @-)
TOKEN_LIST=$(jp data.token); TOKEN_LIST_ID=$(jp data.id)
check "create agent:list-only token" 200 "$status"
status=$(printf '{"name":"mcp-smoke-workflow","scopes":"workflow:execute"}' | http POST /api/v1/base/api-tokens "$JWT" --data-binary @-)
TOKEN_WF=$(jp data.token); TOKEN_WF_ID=$(jp data.id)
check "create workflow:execute token" 200 "$status"

echo "== 2. initialize / tools-list（默认 scope：只有 agent:execute）"
status=$(mcp "$TOKEN" initialize '{"protocolVersion":"2025-06-18","capabilities":{},"clientInfo":{"name":"smoke","version":"1.0"}}' 1)
check "initialize status" 200 "$status"
check "serverInfo.name" lumina "$(jp result.serverInfo.name)"
contains "capabilities.tools declared" "listChanged" "$(jp result.capabilities.tools)"
status=$(mcp "$TOKEN" tools/list '{}' 2)
check "tools/list status" 200 "$status"
contains "tools/list has the six tools" "lumina_execute_agent,lumina_list_agents,lumina_list_skills,lumina_list_workflows,lumina_run_workflow,lumina_search_knowledge" "$(jp result.tools | node -e 'let d="";process.stdin.on("data",c=>d+=c).on("end",()=>console.log(JSON.parse(d).map(t=>t.name).join(",")))')"

echo "== 3. tools/call"
status=$(mcp "$TOKEN" tools/call '{"name":"lumina_list_agents","arguments":{}}' 3)
check "lumina_list_agents via discovery permission" 200 "$status"
check "lumina_list_agents isError" false "$(jp result.isError)"
contains "lumina_list_agents returns agents" '"agents"' "$(jp 'result.content[0].text')"
status=$(mcp "$TOKEN" tools/call '{"name":"lumina_run_workflow","arguments":{"workflowId":1}}' 4)
check "lumina_run_workflow without scope -> isError" true "$(jp result.isError)"
contains "permission denied names the scope" "workflow:execute" "$(jp 'result.content[0].text')"
status=$(mcp "$TOKEN_WF" tools/call '{"name":"lumina_run_workflow","arguments":{"workflowId":1,"surprise":true}}' 5)
contains "unknown argument rejected" "Unknown argument(s)" "$(jp 'result.content[0].text')"
status=$(mcp "$TOKEN_LIST" tools/call '{"name":"lumina_execute_agent","arguments":{"agentId":1,"task":"hi"}}' 6)
check "list-only token cannot execute agents" true "$(jp result.isError)"
status=$(mcp "$TOKEN_LIST" tools/call '{"name":"lumina_list_agents","arguments":{}}' 7)
check "list-only token can list agents" false "$(jp result.isError)"
status=$(mcp "$TOKEN_LIST" tools/call '{"name":"lumina_search_knowledge","arguments":{"query":"refund policy"}}' 8)
check "list-only token cannot search knowledge" true "$(jp result.isError)"

echo "== 4. lumina_execute_agent（真实模型）"
START=$(date +%s)
status=$(mcp "$TOKEN" tools/call '{"name":"lumina_execute_agent","arguments":{"agentId":1,"task":"Reply with exactly the single word: pong","sessionMode":"PLAN"}}' 9)
ELAPSED=$(( $(date +%s) - START ))
check "lumina_execute_agent status" 200 "$status"
check "lumina_execute_agent isError" false "$(jp result.isError)"
RESULT_TEXT=$(jp 'result.content[0].text')
contains "run reports success" '"success":true' "$RESULT_TEXT"
contains "token usage returned" '"totalTokens"' "$RESULT_TEXT"
contains "answer" "pong" "$(printf '%s' "$RESULT_TEXT" | tr 'A-Z' 'a-z')"
echo "        elapsed=${ELAPSED}s result=$(printf '%s' "$RESULT_TEXT" | cut -c1-160)"

echo "== 5. 负向路径"
status=$(mcp "" tools/list '{}' 10)
check "anonymous -> 401" 401 "$status"
contains "anonymous -> 401 body" '"code":401' "$(raw)"
status=$(mcp "$TOKEN" tools/list '{}' 11 -H "Origin: https://evil.example.com")
check "foreign Origin -> 403" 403 "$status"
status=$(curl -s -o "$OUT" -w "%{http_code}" "$BASE/mcp" -H "Authorization: Bearer $TOKEN")
check "GET -> 405 (无服务端主动事件流)" 405 "$status"
status=$(mcp "$TOKEN" resources/list '{}' 12)
check "unsupported method -> 200" 200 "$status"
check "unsupported method -> -32601" -32601 "$(jp error.code)"
contains "no stack trace in the body" '"Method not found' "$(raw)"
if raw | grep -q "stackTrace"; then bad "stack trace leaked"; else ok "no stackTrace field"; fi
status=$(printf '{"jsonrpc":"2.0","id":13,"method":' | curl -s -o "$OUT" -w "%{http_code}" -X POST "$BASE/mcp" -H "Content-Type: application/json" -H "Accept: application/json, text/event-stream" -H "Authorization: Bearer $TOKEN" --data-binary @-)
check "malformed JSON -> 400" 400 "$status"
check "malformed JSON -> -32600" -32600 "$(jp error.code)"
status=$(curl -s -o "$OUT" -w "%{http_code}" -X POST "$BASE/mcp" -H "Content-Type: application/json" -H "Accept: application/json, text/event-stream" -H "Authorization: Bearer sk-invalid-abcdefghijklmnopqrstuvwxyz012345" --data '{"jsonrpc":"2.0","id":1,"method":"tools/list"}')
check "invalid token -> 401" 401 "$status"

echo "== 6. 审计"
sleep 3
AUDIT=$(sql "SELECT action, target_id, status, user_id FROM lumina_audit_log WHERE audit_id > $BEFORE_AUDIT AND module='mcp_server' ORDER BY audit_id")
echo "$AUDIT" | sed 's/^/        /'
contains "execute_agent audited as success" "EXECUTE	lumina_execute_agent	1	" "$AUDIT"
contains "permission denial audited" "lumina_run_workflow	0	" "$AUDIT"

echo "== 7. 自环：Lumina 自己的 MCP 客户端 -> Lumina MCP 服务端"
printf '{"name":"lumina-self","transport":"streamable-http","url":"%s/mcp","headers":{"Authorization":"Bearer %s"}}' "$BASE" "$TOKEN" > "$WORK/reg.json"
status=$(http POST /api/v1/mcp/servers "$JWT" --data-binary @"$WORK/reg.json")
check "register lumina-self" 200 "$status"
check "register result" true "$(jp data)"
sleep 2
status=$(http GET /api/v1/mcp/tools "$JWT")
check "list registered tools" 200 "$status"
SELF_TOOLS=$(jp data | names_of "lumina-self")
contains "Lumina client pulled the six tools from the Lumina server" "lumina_search_knowledge" "$SELF_TOOLS"
echo "        tools=$SELF_TOOLS"
status=$(http DELETE "/api/v1/mcp/servers/lumina-self" "$JWT")
check "unregister lumina-self" 200 "$status"

echo "== 8. 清理"
status=$(http DELETE "/api/v1/base/api-tokens/$TOKEN_ID" "$JWT"); check "revoke default token" 200 "$status"
status=$(http DELETE "/api/v1/base/api-tokens/$TOKEN_LIST_ID" "$JWT"); check "revoke list-only token" 200 "$status"
status=$(http DELETE "/api/v1/base/api-tokens/$TOKEN_WF_ID" "$JWT"); check "revoke workflow token" 200 "$status"
status=$(mcp "$TOKEN" tools/list '{}' 20); check "revoked token -> 401" 401 "$status"

echo
echo "RESULT: pass=$pass fail=$fail  audit_before=$BEFORE_AUDIT"
[ "$fail" -eq 0 ]
