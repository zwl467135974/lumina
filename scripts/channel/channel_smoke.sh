#!/usr/bin/env bash
# Lumina 入站通道（B5：钉钉 / 企业微信 / 飞书对话入口）冒烟：对一个运行中的真实进程走完整条链路
# （建通道 → 三平台模拟回调验签/解密 → 匿名/绑定身份 → 真实模型执行 → 指令/限频/拒绝 → 落库核对 → 清理）。
#
# 前置：
#   - 单体进程已启动（默认 http://127.0.0.1:8080，可用 BASE 覆盖），且配置了可用的 LLM（会真实执行 5 次 Agent）
#   - 启动进程时设置 LUMINA_CHANNEL_RATE_LIMIT=3（本脚本的限频用例按 3 条/分钟验证；默认 20 时把 RATE_LIMIT 改成 20，
#     限频用例会多发 RATE_LIMIT+1 条"帮助"）
#   - 本机有 node、curl；配置了 MySQL 客户端（落库核对，可用 MYSQL_BIN / MYSQL_PASSWORD 覆盖）
#     与 redis-cli（绑定码消费 / 去重键核对，可用 REDIS_CLI 覆盖；命令不存在则跳过对应项）
#   - 管理员账号 admin / admin123（可用 ADMIN_USER / ADMIN_PASSWORD 覆盖）；AGENT_ID 默认 1，须是启用且 ACTIVE 的 Agent
#
# 用法：bash scripts/channel/channel_smoke.sh
#
# 说明：平台凭据（appSecret / aesKey 等）都是脚本现场生成的假凭据，只存在于本次运行的 shell 变量与库里（随通道删除）；
#       回复消息会真的去连平台域名（假凭据必然失败），脚本核对的是"发送失败被妥善吞掉、审计仍记为 replied"。
#       结束时清理本次产生的通道 / 绑定 / 会话映射 / 会话 / 消息 / 链路 / 工具用量 / 审计行与 Redis 键（CLEANUP=0 保留现场）。
set -u
BASE=${BASE:-http://127.0.0.1:8080}
ADMIN_USER=${ADMIN_USER:-admin}
ADMIN_PASSWORD=${ADMIN_PASSWORD:-admin123}
AGENT_ID=${AGENT_ID:-1}
RATE_LIMIT=${RATE_LIMIT:-3}
MYSQL_BIN=${MYSQL_BIN:-"/c/Program Files/MySQL/MySQL Server 8.0/bin/mysql.exe"}
MYSQL_PASSWORD=${MYSQL_PASSWORD:-123456}
REDIS_CLI=${REDIS_CLI:-/d/Redis/redis-cli.exe}
CLEANUP=${CLEANUP:-1}
WORK=$(mktemp -d)
trap 'rm -rf "$WORK"' EXIT
OUT="$WORK/out.json"
LOG_FILE=${LOG_FILE:-}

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

# 三个平台的模拟器：只做脚本里用到的几种运算（签名 / 加密），与适配器实现相互独立
cat > "$WORK/platform.js" <<'EOF'
const crypto = require('crypto');
const [cmd, ...a] = process.argv.slice(2);
const sha1HexSorted = (...parts) => crypto.createHash('sha1').update(parts.slice().sort().join(''), 'utf8').digest('hex');
switch (cmd) {
  case 'gen-aes-key':
    console.log(crypto.randomBytes(32).toString('base64').replace(/=+$/, ''));
    break;
  case 'dingtalk-sign':
    // 钉钉：Base64(HMAC-SHA256(appSecret, timestamp + "\n" + appSecret))
    console.log(crypto.createHmac('sha256', a[0]).update(a[1] + '\n' + a[0], 'utf8').digest('base64'));
    break;
  case 'wecom-sign':
    console.log(sha1HexSorted(a[0], a[1], a[2], a[3]));
    break;
  case 'wecom-encrypt': {
    // 企业微信：random(16) + len(4, 网络序) + msg + receiveid，32 字节分组 PKCS#7，AES-256-CBC(NoPadding)
    const key = Buffer.from(a[0] + '=', 'base64');
    const msg = Buffer.from(a[1], 'utf8');
    const len = Buffer.alloc(4); len.writeUInt32BE(msg.length, 0);
    let data = Buffer.concat([crypto.randomBytes(16), len, msg, Buffer.from(a[2], 'utf8')]);
    const pad = 32 - (data.length % 32);
    data = Buffer.concat([data, Buffer.alloc(pad, pad)]);
    const cipher = crypto.createCipheriv('aes-256-cbc', key, key.subarray(0, 16));
    cipher.setAutoPadding(false);
    console.log(Buffer.concat([cipher.update(data), cipher.final()]).toString('base64'));
    break;
  }
  case 'feishu-encrypt': {
    // 飞书：key = SHA-256(encryptKey)，IV = key 前 16 字节，AES-256-CBC + PKCS#7
    const key = crypto.createHash('sha256').update(a[0], 'utf8').digest();
    const cipher = crypto.createCipheriv('aes-256-cbc', key, key.subarray(0, 16));
    console.log(Buffer.concat([cipher.update(a[1], 'utf8'), cipher.final()]).toString('base64'));
    break;
  }
  case 'feishu-sign':
    // X-Lark-Signature = sha256(timestamp + nonce + encryptKey + body)
    console.log(crypto.createHash('sha256').update(a[0] + a[1] + a[2] + a[3], 'utf8').digest('hex'));
    break;
  default:
    console.error('unknown command: ' + cmd);
    process.exit(1);
}
EOF
py() { node "$WORK/platform.js" "$@"; }

pass=0; fail=0
ok()  { echo "  PASS  $1"; pass=$((pass+1)); }
bad() { echo "  FAIL  $1"; fail=$((fail+1)); }
check() { if [ "$2" = "$3" ]; then ok "$1 -> $3"; else bad "$1: expected [$2] got [$3]"; fi; }
contains() { if printf '%s' "$3" | grep -q -- "$2"; then ok "$1"; else bad "$1: [$3] lacks [$2]"; fi; }
lacks() { if printf '%s' "$3" | grep -q -- "$2"; then bad "$1: [$3] contains [$2]"; else ok "$1"; fi; }
sql() { "$MYSQL_BIN" -uroot -p"$MYSQL_PASSWORD" -h127.0.0.1 lumina_dev --default-character-set=utf8mb4 -N -B -e "$1" 2>/dev/null | tr -d '\r'; }
log_has() { [ -n "$LOG_FILE" ] && [ -f "$LOG_FILE" ] && grep -q -- "$1" "$LOG_FILE"; }

api() { # method path [curl args...]（管理员 JWT）；请求体经 stdin；输出 HTTP 状态码，响应体在 $OUT
  local method=$1 path=$2; shift 2
  curl -s -o "$OUT" -w "%{http_code}" -X "$method" "$BASE$path" -H "Content-Type: application/json" \
    -H "Authorization: Bearer $JWT" "$@"
}
pub() { # method path [curl args...]（匿名回调，不带 JWT）
  local method=$1 path=$2; shift 2
  curl -s -o "$OUT" -w "%{http_code}" -X "$method" "$BASE$path" "$@"
}
pub_post() { # path body [headers...]
  # 请求体落到文件再 @file 传给 curl：Windows 上 curl 是原生程序，命令行参数会被转码成 ANSI 代码页，
  # 中文正文（绑定 / 帮助 / 新对话 这些指令）会变成乱码，指令就识别不出来了
  local path=$1 body=$2; shift 2
  printf '%s' "$body" > "$WORK/req.body"
  pub POST "$path" -H "Content-Type: application/json" --data-binary "@$WORK/req.body" "$@"
}

# 钉钉回调：带 timestamp / sign 头的 POST
ding() { # token body [extra curl args...]
  local token=$1 body=$2; shift 2
  local ts; ts=$(date +%s%3N)
  pub_post "/api/v1/public/channels/DINGTALK/$token" "$body" \
    -H "timestamp: $ts" -H "sign: $(py dingtalk-sign "$DING_SECRET" "$ts")" "$@"
}
ding_ts() { # token body timestamp secret → 指定时间戳与密钥（过期 / 轮换用例）
  local token=$1 body=$2 ts=$3 secret=$4
  pub_post "/api/v1/public/channels/DINGTALK/$token" "$body" \
    -H "timestamp: $ts" -H "sign: $(py dingtalk-sign "$secret" "$ts")"
}
ding_body() { # msgId sender text [sessionWebhook] [msgtype] [group] [inAtList]
  local webhook=${4:-https://oapi.dingtalk.com/robot/sendBySession?session=fake}
  local msgtype=${5:-text} group=${6:-1} at=${7:-false}
  printf '{"msgId":"%s","senderStaffId":"%s","senderNick":"%s","conversationId":"cid-%s","conversationType":"%s",' \
    "$1" "$2" "$2" "$2" "$group"
  printf '"isInAtList":%s,"msgtype":"%s","text":{"content":"%s"},"sessionWebhook":"%s","createAt":"%s"}' \
    "$at" "$msgtype" "$3" "$webhook" "$(date +%s%3N)"
}

# 企业微信回调：GET 验证 / POST 加密消息（XML 或 JSON 载体）
wecom_sig() { py wecom-sign "$W_TOKEN" "$1" "$2" "$3"; }
wecom_get() { # echostr → 带正确签名与 URL 编码的 echostr 的 GET 验证请求
  local echostr=$1 ts=1700000001 nonce="g$RANDOM"
  local sig; sig=$(wecom_sig "$ts" "$nonce" "$echostr")
  local enc; enc=$(node -e 'console.log(encodeURIComponent(process.argv[1]))' "$echostr")
  pub GET "/api/v1/public/channels/WECOM/$W_PATH?msg_signature=$sig&timestamp=$ts&nonce=$nonce&echostr=$enc"
}
wecom_post() { # carrier(xml|json) plainXml [receiveId] [token_override]
  local carrier=$1 plain=$2 rid=${3:-$W_CORP} token=${4:-$W_TOKEN}
  local ts=1700000002 nonce="n$RANDOM"
  local cipher; cipher=$(py wecom-encrypt "$W_AES" "$plain" "$rid")
  local sig; sig=$(py wecom-sign "$token" "$ts" "$nonce" "$cipher")
  local body
  if [ "$carrier" = xml ]; then
    body="<xml><ToUserName><![CDATA[$W_CORP]]></ToUserName><Encrypt><![CDATA[$cipher]]></Encrypt></xml>"
    pub POST "/api/v1/public/channels/WECOM/$W_PATH?msg_signature=$sig&timestamp=$ts&nonce=$nonce" \
      -H "Content-Type: text/xml" --data-binary "$body"
  else
    body=$(printf '{"tousername":"%s","encrypt":"%s","agentid":"1000002"}' "$W_CORP" "$cipher")
    pub POST "/api/v1/public/channels/WECOM/$W_PATH?msg_signature=$sig&timestamp=$ts&nonce=$nonce" \
      -H "Content-Type: application/json" --data-binary "$body"
  fi
}
wecom_msg() { # fromUser content msgId
  printf '<xml><ToUserName><![CDATA[%s]]></ToUserName><FromUserName><![CDATA[%s]]></FromUserName>' "$W_CORP" "$1"
  printf '<CreateTime>1700000000</CreateTime><MsgType><![CDATA[text]]></MsgType><Content><![CDATA[%s]]></Content>' "$2"
  printf '<MsgId>%s</MsgId><AgentID>1000002</AgentID></xml>' "$3"
}

# 飞书回调：事件 v2，可加密，可带签名头
feishu_event() { # messageId openId text chatType senderType [mentionBot:true|false]
  local chatType=${4:-p2p} sender=${5:-user} mention=${6:-false}
  local text=$3
  local mentions=""
  if [ "$chatType" = group ]; then
    if [ "$mention" = true ]; then
      mentions='[{"key":"@_user_1","id":{"open_id":"ou_bot"},"mentioned_type":"bot","name":"助手"}]'
      text="@_user_1 $3"
    else
      mentions='[{"key":"@_user_1","id":{"open_id":"ou_b"},"mentioned_type":"user","name":"李四"}]'
    fi
  fi
  printf '{"schema":"2.0","header":{"event_id":"e-%s","event_type":"im.message.receive_v1","create_time":"%s","token":"%s","app_id":"%s","tenant_key":"tk"},' \
    "$1" "$(date +%s%3N)" "$F_TOKEN" "$F_APP_ID"
  printf '"event":{"sender":{"sender_id":{"open_id":"%s"},"sender_type":"%s"},"message":{"message_id":"%s","chat_id":"oc-%s","chat_type":"%s","message_type":"text","create_time":"%s","content":"{\\"text\\":\\"%s\\"}"%s}}}' \
    "$2" "$sender" "$1" "$2" "$chatType" "$(date +%s%3N)" "$text" \
    "$([ -n "$mentions" ] && printf ',"mentions":%s' "$mentions")"
}
feishu_post() { # rawBody [withSignature:true|false]
  local body=$1 withsig=${2:-false}
  if [ "$withsig" = true ]; then
    local ts=1700000003 nonce="fn$RANDOM"
    pub_post "/api/v1/public/channels/FEISHU/$F_PATH" "$body" \
      -H "X-Lark-Request-Timestamp: $ts" -H "X-Lark-Request-Nonce: $nonce" \
      -H "X-Lark-Signature: $(py feishu-sign "$ts" "$nonce" "$F_ENCRYPT" "$body")"
  else
    pub_post "/api/v1/public/channels/FEISHU/$F_PATH" "$body"
  fi
}

audit_count() { sql "SELECT COUNT(*) FROM lumina_audit_log WHERE audit_id > $BEFORE_AUDIT AND module = 'inbound_channel' AND request_method = 'IM' AND $1"; }
wait_audit() { # where → 轮询到至少 1 条（最长 300s：真实模型偶发 5 分钟超时），输出条数
  local i n=0
  for i in $(seq 1 150); do
    n=$(audit_count "$1")
    [ "${n:-0}" -ge 1 ] && { echo "$n"; return; }
    sleep 2
  done
  echo "${n:-0}"
}
wait_audit_n() { # where expected → 轮询到至少 expected 条
  local i n=0
  for i in $(seq 1 150); do
    n=$(audit_count "$1")
    [ "${n:-0}" -ge "$2" ] && { echo "$n"; return; }
    sleep 2
  done
  echo "${n:-0}"
}

BEFORE_CHANNEL=$(sql "SELECT COUNT(*) FROM lumina_inbound_channel")
BEFORE_AUDIT=$(sql "SELECT COALESCE(MAX(audit_id),0) FROM lumina_audit_log")
BEFORE_CONV=$(sql "SELECT COALESCE(MAX(conversation_id),0) FROM lumina_conversation")
BEFORE_TRACE=$(sql "SELECT COALESCE(MAX(trace_id),0) FROM lumina_agent_trace")
BEFORE_USAGE=$(sql "SELECT COALESCE(MAX(id),0) FROM lumina_tool_usage")
BEFORE_TASK=$(sql "SELECT COALESCE(MAX(id),0) FROM lumina_agent_task")
CHANNEL_IDS=""
JWT=""
EXPECT_AUDIT=0

cleanup() {
  [ "$CLEANUP" = "1" ] || { echo "  SKIP  CLEANUP=0，保留现场"; return; }
  for id in ${CHANNEL_IDS//,/ }; do
    [ -n "$JWT" ] && api DELETE "/api/v1/agents/channels/$id" >/dev/null
  done
  # 通道是逻辑删除（deleted=1）：冒烟结束把本次建的行物理清掉，库回到冒烟前
  [ -n "$CHANNEL_IDS" ] && sql "DELETE FROM lumina_inbound_channel WHERE id IN ($CHANNEL_IDS)"
  sql "DELETE m FROM lumina_message m JOIN lumina_conversation c ON c.conversation_id = m.conversation_id
         WHERE c.conversation_id > $BEFORE_CONV;
       DELETE FROM lumina_conversation WHERE conversation_id > $BEFORE_CONV;
       DELETE FROM lumina_agent_trace WHERE trace_id > $BEFORE_TRACE;
       DELETE FROM lumina_tool_usage WHERE id > $BEFORE_USAGE;
       DELETE FROM lumina_audit_log WHERE audit_id > $BEFORE_AUDIT;"
  if [ -x "$REDIS_CLI" ]; then
    "$REDIS_CLI" keys "lumina:channel:*" 2>/dev/null | tr -d '\r' | xargs -r "$REDIS_CLI" del >/dev/null 2>&1
  fi
}

finish() { echo; echo "passed: $pass, failed: $fail"; [ "$fail" = 0 ]; }
abort() {
  bad "$1"
  cleanup
  finish
  exit 1
}

echo "== 1. 登录 + 通道管理接口"
status=$(printf '{"username":"%s","password":"%s"}' "$ADMIN_USER" "$ADMIN_PASSWORD" | api POST /api/v1/base/auth/login --data-binary @-)
JWT=$(jp data.token)
check "login" 200 "$status"
[ -n "$JWT" ] || abort "login returned no token: $(raw | cut -c1-200)"

DING_SECRET="ding-secret-$(openssl rand -hex 12)"
DING_SECRET2="ding-secret2-$(openssl rand -hex 12)"
status=$(printf '{"name":"smoke-dingtalk","channelType":"DINGTALK","agentId":%s,"secrets":{"appSecret":"%s","appKey":"ding-smoke-key"},"welcomeMessage":"欢迎使用"}' "$AGENT_ID" "$DING_SECRET" \
  | api POST /api/v1/agents/channels --data-binary @-)
A_ID=$(jp data.id); D_PATH=$(jp data.callbackPath); D_TOKEN=$(jp data.callbackToken)
CHANNEL_IDS="${CHANNEL_IDS:+$CHANNEL_IDS,}$A_ID"
check "create DINGTALK channel" 200 "$status"
[ -n "$A_ID" ] && [ -n "$D_PATH" ] || abort "no usable channel: $(raw | cut -c1-300)"
check "channelType" DINGTALK "$(jp data.channelType)"
check "callbackPath" "/api/v1/public/channels/DINGTALK/$D_TOKEN" "$D_PATH"
[ "${#D_TOKEN}" = 43 ] && ok "callback token is 43 chars" || bad "token length ${#D_TOKEN}"
contains "secretKeys lists configured key names" "appSecret" "$(jp data.secretKeys)"
lacks "create response never echoes secrets" "$DING_SECRET" "$(raw)"
ENC=$(sql "SELECT secrets_enc FROM lumina_inbound_channel WHERE id = $A_ID")
lacks "db stores the encrypted secrets, not the plaintext" "$DING_SECRET" "$ENC"
[ -n "$ENC" ] && ok "encrypted secrets non-empty" || bad "encrypted secrets empty"
check "defaults: sessionMode PLAN" PLAN "$(jp data.sessionMode)"
check "defaults: sessionTimeoutMinutes 30" 30 "$(jp data.sessionTimeoutMinutes)"
check "defaults: allowUnbound 0" 0 "$(jp data.allowUnbound)"

status=$(printf '{"name":"x","channelType":"SLACK","agentId":%s,"secrets":{"appSecret":"%s"}}' "$AGENT_ID" "$DING_SECRET" | api POST /api/v1/agents/channels --data-binary @-)
check "unknown channelType rejected" 400 "$(jp code)"
check "  errCode 400 (DTO validation)" 400 "$(jp errCode)"
status=$(printf '{"name":"x","channelType":"DINGTALK","agentId":%s,"secrets":{"appKey":"only"}}' "$AGENT_ID" | api POST /api/v1/agents/channels --data-binary @-)
check "missing required secret rejected" 400 "$(jp code)"
check "  errCode CHANNEL_SECRETS_INVALID" 20091 "$(jp errCode)"
status=$(printf '{"name":"x","channelType":"DINGTALK","agentId":%s,"secrets":{"appSecret":"%s","appSecrett":"typo"}}' "$AGENT_ID" "$DING_SECRET" | api POST /api/v1/agents/channels --data-binary @-)
check "unknown secret key rejected (typo guard)" 400 "$(jp code)"
status=$(printf '{"name":"x","channelType":"DINGTALK","agentId":999999,"secrets":{"appSecret":"%s"}}' "$DING_SECRET" | api POST /api/v1/agents/channels --data-binary @-)
check "non-existent agent rejected" 404 "$(jp code)"
check "  errCode AGENT_NOT_FOUND" 20001 "$(jp errCode)"
status=$(api GET "/api/v1/agents/channels?pageNum=1&pageSize=20")
check "list channels" 200 "$status"
lacks "list response never echoes secrets" "$DING_SECRET" "$(raw)"
contains "list response carries callbackPath" "$D_PATH" "$(raw)"
status=$(api POST "/api/v1/agents/channels/$A_ID/verify")
check "verify credentials endpoint answers (fake creds → verified=false)" 200 "$status"
lacks "verify response never echoes secrets" "$DING_SECRET" "$(raw)"
[ -n "$(jp data.detail)" ] && ok "verify returns a detail" || bad "verify detail empty"

# 更新：不传 secrets 不改密文；传了整体替换
status=$(printf '{"name":"smoke-dingtalk","agentId":%s,"allowUnbound":false,"sessionMode":"PLAN","sessionTimeoutMinutes":30,"welcomeMessage":"欢迎使用","remark":"冒烟"}' "$AGENT_ID" \
  | api PUT "/api/v1/agents/channels/$A_ID" --data-binary @-)
check "update without secrets" 200 "$status"
check "  secrets ciphertext unchanged" "$ENC" "$(sql "SELECT secrets_enc FROM lumina_inbound_channel WHERE id = $A_ID")"

echo "== 2. 钉钉回调：拒绝路径（不触发调度器）"
D_URL="/api/v1/public/channels/DINGTALK/$D_TOKEN"
status=$(pub_post "/api/v1/public/channels/DINGTALK/tok_unknown_0123456789abcdefghijklmnopqrstu" "$(ding_body m1 s1 你好)")
check "unknown callback token" 404 "$status"
check "  plain-text body names the reason" "通道不存在或回调地址已失效" "$(raw)"
status=$(pub POST "/api/v1/public/channels/WECOM/$D_TOKEN" -H "Content-Type: application/json" --data-binary "$(ding_body m1 s1 你好)")
check "callback type mismatch in URL" 404 "$status"
status=$(pub PUT "$D_URL")
check "PUT on the callback URL" 405 "$status"
status=$(pub_post "$D_URL" "$(ding_body m1 s1 你好)")
check "missing signature headers" 401 "$status"
check "  body does not leak which check failed" "通道回调校验失败" "$(raw)"
TS_OLD=$(( $(date +%s%3N) - 7200000 ))
status=$(ding_ts "$D_TOKEN" "$(ding_body m2 s1 你好)" "$TS_OLD" "$DING_SECRET")
check "stale timestamp (2h ago)" 401 "$status"
status=$(ding_ts "$D_TOKEN" "$(ding_body m3 s1 你好)" "$(date +%s%3N)" "not-the-right-secret-0123456789")
check "wrong signature" 401 "$status"
BODY_TAMPER=$(ding_body m4 s1 你好)
TS_T=$(date +%s%3N); SIG_T=$(py dingtalk-sign "$DING_SECRET" "$((TS_T - 5))")
status=$(pub_post "$D_URL" "$BODY_TAMPER" -H "timestamp: $TS_T" -H "sign: $SIG_T")
check "signature computed over another timestamp" 401 "$status"
FAKE_HOOK="https://oapi.dingtalk.com/robot/sendBySession?session=fake"
status=$(ding "$D_TOKEN" "$(ding_body m5 s1 你好 "$FAKE_HOOK" text 2 false)")
check "group message without @bot acknowledged but ignored" 200 "$status"
sleep 2
check "  ignored callback produced no audit row" 0 "$(audit_count "1=1")"
status=$(ding "$D_TOKEN" "$(ding_body m6 s1 你好 "$FAKE_HOOK" picture 1 false)")
check "non-text message acknowledged but ignored" 200 "$status"

echo "== 3. 钉钉回调：未绑定 + 不允许匿名 → 拒绝"
status=$(ding "$D_TOKEN" "$(ding_body d-refuse s1 你好)")
check "signed callback accepted" 200 "$status"
N=$(wait_audit "username = 'channel#$A_ID:s1'")
check "dispatcher refused the unbound sender" 1 "$N"
contains "audit says rejected" "rejected" "$(sql "SELECT description FROM lumina_audit_log WHERE audit_id > $BEFORE_AUDIT AND module = 'inbound_channel' AND description LIKE '% rejected' ORDER BY audit_id DESC LIMIT 1")"
EXPECT_AUDIT=$((EXPECT_AUDIT+1))
check "no conversation created for the refused sender" 0 "$(sql "SELECT COUNT(*) FROM lumina_channel_conversation WHERE channel_id = $A_ID")"

echo "== 4. 允许匿名：真实模型执行（PLAN 模式）+ 会话复用 + 新对话"
status=$(printf '{"name":"smoke-dingtalk","agentId":%s,"allowUnbound":true,"sessionMode":"PLAN","sessionTimeoutMinutes":30,"welcomeMessage":"欢迎使用","remark":"冒烟"}' "$AGENT_ID" \
  | api PUT "/api/v1/agents/channels/$A_ID" --data-binary @-)
check "enable anonymous chat" 200 "$status"
status=$(ding "$D_TOKEN" "$(ding_body d-anon-1 s2 用一句话回答：1+1等于几？)")
check "anonymous message accepted" 200 "$status"
N=$(wait_audit "username = 'channel#$A_ID:s2' AND description LIKE '% replied'")
check "anonymous message answered" 1 "$N"
EXPECT_AUDIT=$((EXPECT_AUDIT+1))
CONV1=$(sql "SELECT conversation_uuid FROM lumina_channel_conversation WHERE channel_id = $A_ID AND platform_user_id = 's2'")
[ -n "$CONV1" ] && ok "conversation mapping created" || bad "no mapping for s2"
check "anonymous conversation has no owner" "" "$(sql "SELECT IFNULL(user_id,'') FROM lumina_conversation WHERE conversation_uuid = '$CONV1'")"
MSG_COUNT=$(sql "SELECT COUNT(*) FROM lumina_message m JOIN lumina_conversation c ON c.conversation_id = m.conversation_id WHERE c.conversation_uuid = '$CONV1'")
[ "$MSG_COUNT" -ge 2 ] && ok "user + assistant messages persisted ($MSG_COUNT)" || bad "message rows [$MSG_COUNT]"
[ -n "$(sql "SELECT content FROM lumina_message m JOIN lumina_conversation c ON c.conversation_id = m.conversation_id WHERE c.conversation_uuid = '$CONV1' AND m.role = 'assistant' LIMIT 1")" ] \
  && ok "assistant reply persisted" || bad "assistant reply empty"
AUD=$(sql "SELECT CONCAT(IFNULL(user_id,'null'),'|',description) FROM lumina_audit_log WHERE audit_id > $BEFORE_AUDIT AND module = 'inbound_channel' AND username = 'channel#$A_ID:s2' AND description LIKE '% replied' LIMIT 1")
contains "audit row: anonymous, replied" "null|IM 消息处理 DINGTALK replied" "$AUD"
contains "audit row carries requestMethod IM" "IM" "$(sql "SELECT request_method FROM lumina_audit_log WHERE audit_id > $BEFORE_AUDIT AND module = 'inbound_channel' AND username = 'channel#$A_ID:s2' LIMIT 1")"
status=$(ding "$D_TOKEN" "$(ding_body d-anon-2 s2 再用一句话说：2+2等于几？)")
check "second message accepted" 200 "$status"
N=$(wait_audit_n "username = 'channel#$A_ID:s2' AND description LIKE '% replied'" 2)
check "second message answered" 2 "$N"
EXPECT_AUDIT=$((EXPECT_AUDIT+1))
check "same conversation reused" "$CONV1" "$(sql "SELECT conversation_uuid FROM lumina_channel_conversation WHERE channel_id = $A_ID AND platform_user_id = 's2'")"
check "mapping message_count" 2 "$(sql "SELECT message_count FROM lumina_channel_conversation WHERE channel_id = $A_ID AND platform_user_id = 's2'")"
status=$(ding "$D_TOKEN" "$(ding_body d-anon-3 s2 新对话)")
check "new-conversation command accepted" 200 "$status"
N=$(wait_audit_n "username = 'channel#$A_ID:s2' AND description LIKE '% replied'" 3)
check "new-conversation command answered" 3 "$N"
EXPECT_AUDIT=$((EXPECT_AUDIT+1))
check "mapping dropped by 新对话" 0 "$(sql "SELECT COUNT(*) FROM lumina_channel_conversation WHERE channel_id = $A_ID AND platform_user_id = 's2'")"

echo "== 5. 指令 / 回复地址域名白名单 / 限频"
status=$(ding "$D_TOKEN" "$(ding_body d-help s3 帮助)")
check "help command accepted" 200 "$status"
N=$(wait_audit "username = 'channel#$A_ID:s3' AND description LIKE '% replied'")
check "help answered" 1 "$N"
EXPECT_AUDIT=$((EXPECT_AUDIT+1))
check "help created no conversation mapping" 0 "$(sql "SELECT COUNT(*) FROM lumina_channel_conversation WHERE channel_id = $A_ID AND platform_user_id = 's3'")"
status=$(ding "$D_TOKEN" "$(ding_body d-evil s4 帮助 https://evil.example.com/hook)")
check "message with foreign sessionWebhook accepted (ack only)" 200 "$status"
N=$(wait_audit "username = 'channel#$A_ID:s4' AND description LIKE '% replied'")
check "processed despite foreign reply address" 1 "$N"
EXPECT_AUDIT=$((EXPECT_AUDIT+1))
if [ -n "$LOG_FILE" ]; then
  log_has "回复地址不在平台域名内" && ok "foreign sessionWebhook blocked by the host allowlist" || bad "log lacks the host-allowlist rejection"
else
  echo "  SKIP  LOG_FILE 未设置：跳过回复地址白名单的日志核对"
fi
# 限频：同一发送者一分钟内第 RATE_LIMIT+1 条起被丢弃并记 rate_limited
for i in $(seq 1 $((RATE_LIMIT+1))); do
  status=$(ding "$D_TOKEN" "$(ding_body "d-rate-$i" s7 帮助)")
done
check "rate-limited message still acknowledged (dropped, not errored)" 200 "$status"
N=$(wait_audit_n "username = 'channel#$A_ID:s7' AND description LIKE '% replied'" "$RATE_LIMIT")
check "allowed messages processed up to the limit" "$RATE_LIMIT" "$N"
N=$(wait_audit_n "username = 'channel#$A_ID:s7' AND description LIKE '% rate_limited'" 1)
check "over-limit message recorded as rate_limited" 1 "$N"
check "  total rows for the sender = limit + 1" "$((RATE_LIMIT+1))" "$(audit_count "username = 'channel#$A_ID:s7'")"
EXPECT_AUDIT=$((EXPECT_AUDIT+RATE_LIMIT+1))
if [ -n "$LOG_FILE" ]; then
  log_has "IM 消息限频: channelId=$A_ID" && ok "rate-limit warning logged" || bad "log lacks the rate-limit warning"
else
  echo "  SKIP  LOG_FILE 未设置：跳过限频日志核对"
fi

echo "== 6. 身份绑定（绑定码 → 以 Lumina 账号执行 → 解绑）"
status=$(api POST "/api/v1/channels/bindings/$A_ID/bind-code")
CODE=$(jp data.code)
check "issue bind code" 200 "$status"
[[ "$CODE" =~ ^[A-Z2-9]{4}-[A-Z2-9]{4}$ ]] && ok "bind code format ($CODE)" || bad "bind code format [$CODE]"
check "bind code TTL" 600 "$(jp data.expiresInSeconds)"
status=$(api GET "/api/v1/channels/bindings/options")
check "binding options" 200 "$status"
contains "options list the channel" "smoke-dingtalk" "$(raw)"
status=$(ding "$D_TOKEN" "$(ding_body d-bind s5 "绑定 $CODE")")
check "bind command accepted" 200 "$status"
N=$(wait_audit "username = 'channel#$A_ID:s5' AND description LIKE '% replied'")
check "bind command answered" 1 "$N"
EXPECT_AUDIT=$((EXPECT_AUDIT+1))
check "identity bound to the issuer" "1" "$(sql "SELECT user_id FROM lumina_channel_identity WHERE channel_id = $A_ID AND platform_user_id = 's5'")"
if [ -x "$REDIS_CLI" ]; then
  LEFT=$("$REDIS_CLI" keys "lumina:channel:bind:code:$A_ID:*" 2>/dev/null | tr -d '\r' | grep -c "bind:code:$A_ID:" || true)
  check "bind code consumed (single use)" 0 "${LEFT:-0}"
fi
status=$(ding "$D_TOKEN" "$(ding_body d-reuse s6 "绑定 $CODE")")
check "reused bind code accepted (ack) then answered" 200 "$status"
N=$(wait_audit "username = 'channel#$A_ID:s6' AND description LIKE '% replied'")
check "reused bind code answered" 1 "$N"
EXPECT_AUDIT=$((EXPECT_AUDIT+1))
check "reused code bound nobody" 0 "$(sql "SELECT COUNT(*) FROM lumina_channel_identity WHERE channel_id = $A_ID AND platform_user_id = 's6'")"
status=$(ding "$D_TOKEN" "$(ding_body d-bound s5 用一句话回答：你是谁？)")
check "message from bound sender accepted" 200 "$status"
N=$(wait_audit "username = 'admin' AND description LIKE '% replied'")
check "bound sender answered under own identity" 1 "$N"
EXPECT_AUDIT=$((EXPECT_AUDIT+1))
CONV5=$(sql "SELECT conversation_uuid FROM lumina_channel_conversation WHERE channel_id = $A_ID AND platform_user_id = 's5'")
check "bound conversation owned by the bound account" "1" "$(sql "SELECT IFNULL(user_id,'') FROM lumina_conversation WHERE conversation_uuid = '$CONV5'")"
contains "bound audit row carries the user id" "1|IM 消息处理 DINGTALK replied" \
  "$(sql "SELECT CONCAT(IFNULL(user_id,'null'),'|',description) FROM lumina_audit_log WHERE audit_id > $BEFORE_AUDIT AND module = 'inbound_channel' AND username = 'admin' AND description LIKE '% replied' LIMIT 1")"
status=$(api GET "/api/v1/agents/channels/$A_ID/identities?pageNum=1&pageSize=10")
check "identities endpoint" 200 "$status"
contains "identity listed with username" "admin" "$(raw)"
status=$(api GET "/api/v1/agents/channels/$A_ID/conversations?pageNum=1&pageSize=10")
check "conversations endpoint" 200 "$status"
contains "conversation mapping listed" "$CONV5" "$(raw)"
status=$(ding "$D_TOKEN" "$(ding_body d-unbind s5 解绑)")
check "unbind command accepted" 200 "$status"
N=$(wait_audit_n "username = 'admin' AND description LIKE '% replied'" 2)
check "unbind answered" 2 "$N"
EXPECT_AUDIT=$((EXPECT_AUDIT+1))
check "identity removed by 解绑" 0 "$(sql "SELECT COUNT(*) FROM lumina_channel_identity WHERE channel_id = $A_ID AND platform_user_id = 's5'")"
check "conversation mapping dropped by 解绑" 0 "$(sql "SELECT COUNT(*) FROM lumina_channel_conversation WHERE channel_id = $A_ID AND platform_user_id = 's5'")"

echo "== 7. 停用 / 凭据轮换 / 回调地址轮换"
status=$(printf '{"name":"smoke-dingtalk","agentId":%s,"allowUnbound":true,"sessionMode":"PLAN","sessionTimeoutMinutes":30,"welcomeMessage":"欢迎使用","remark":"冒烟","enabled":false}' "$AGENT_ID" \
  | api PUT "/api/v1/agents/channels/$A_ID" --data-binary @-)
check "disable channel" 200 "$status"
status=$(ding "$D_TOKEN" "$(ding_body d-off s8 帮助)")
check "disabled channel (genuine signature)" 409 "$status"
check "  body says disabled" "通道已停用" "$(raw)"
status=$(ding_ts "$D_TOKEN" "$(ding_body d-off2 s8 帮助)" "$(date +%s%3N)" "not-the-right-secret-0123456789")
check "disabled channel is not disclosed to a forged caller" 401 "$status"
check "  body is still the generic rejection" "通道回调校验失败" "$(raw)"
status=$(printf '{"name":"smoke-dingtalk","agentId":%s,"allowUnbound":true,"sessionMode":"PLAN","sessionTimeoutMinutes":30,"welcomeMessage":"欢迎使用","remark":"冒烟","enabled":true}' "$AGENT_ID" \
  | api PUT "/api/v1/agents/channels/$A_ID" --data-binary @-)
check "re-enable channel" 200 "$status"
# 轮换凭据：旧密钥签名立即失效
ENC2=$(sql "SELECT secrets_enc FROM lumina_inbound_channel WHERE id = $A_ID")
status=$(printf '{"name":"smoke-dingtalk","agentId":%s,"secrets":{"appSecret":"%s"}}' "$AGENT_ID" "$DING_SECRET2" \
  | api PUT "/api/v1/agents/channels/$A_ID" --data-binary @-)
check "rotate appSecret (replace secrets)" 200 "$status"
[ "$ENC2" != "$(sql "SELECT secrets_enc FROM lumina_inbound_channel WHERE id = $A_ID")" ] && ok "ciphertext replaced" || bad "ciphertext unchanged"
status=$(ding "$D_TOKEN" "$(ding_body d-oldsecret s8 帮助)")
check "old secret rejected after replacement" 401 "$status"
DING_SECRET=$DING_SECRET2
status=$(ding "$D_TOKEN" "$(ding_body d-newsecret s8 帮助)")
check "new secret accepted" 200 "$status"
N=$(wait_audit "username = 'channel#$A_ID:s8' AND description LIKE '% replied'")
check "message under the new secret answered" 1 "$N"
EXPECT_AUDIT=$((EXPECT_AUDIT+1))
# 轮换回调地址：旧地址 404
status=$(api POST "/api/v1/agents/channels/$A_ID/callback-token/rotate")
NEW_PATH=$(jp data.callbackPath); NEW_TOKEN=$(jp data.callbackToken)
check "rotate callback token" 200 "$status"
[ -n "$NEW_PATH" ] && [ "$NEW_PATH" != "$D_PATH" ] && ok "new path differs from the old one" || bad "callback token not rotated"
status=$(ding "$D_TOKEN" "$(ding_body d-oldpath s8 帮助)")
check "old callback address is 404 after rotation" 404 "$status"
D_TOKEN=$NEW_TOKEN
status=$(ding "$D_TOKEN" "$(ding_body d-newpath s8 帮助)")
check "new callback address accepted" 200 "$status"
N=$(wait_audit_n "username = 'channel#$A_ID:s8' AND description LIKE '% replied'" 2)
check "message under the new address answered" 2 "$N"
EXPECT_AUDIT=$((EXPECT_AUDIT+1))

echo "== 8. 企业微信：地址验证 + 加密消息（XML / JSON 载体）"
W_TOKEN="wectoken$RANDOM"
W_AES=$(py gen-aes-key)
W_CORP="ww$(openssl rand -hex 6)"
status=$(printf '{"name":"smoke-wecom","channelType":"WECOM","agentId":%s,"allowUnbound":true,"secrets":{"corpId":"%s","token":"%s","aesKey":"%s","secret":"wecom-secret-%s","agentId":"1000002"}}' \
  "$AGENT_ID" "$W_CORP" "$W_TOKEN" "$W_AES" "$(openssl rand -hex 8)" | api POST /api/v1/agents/channels --data-binary @-)
B_ID=$(jp data.id); W_PATH=$(jp data.callbackToken)
CHANNEL_IDS="$CHANNEL_IDS,$B_ID"
check "create WECOM channel" 200 "$status"
[ -n "$B_ID" ] && [ -n "$W_PATH" ] || abort "no wecom channel: $(raw | cut -c1-300)"
status=$(printf '{"name":"x","channelType":"WECOM","agentId":%s,"secrets":{"corpId":"%s","token":"t","aesKey":"short","secret":"s","agentId":"abc"}}' "$AGENT_ID" "$W_CORP" | api POST /api/v1/agents/channels --data-binary @-)
check "bad aesKey / agentId rejected" 400 "$(jp code)"
status=$(pub GET "/api/v1/public/channels/WECOM/$W_PATH?msg_signature=deadbeef&timestamp=1&nonce=2&echostr=abc")
check "echostr with bad signature" 401 "$status"
ECHO_PLAIN="smoke-verify-$RANDOM"
ECHO_CIPHER=$(py wecom-encrypt "$W_AES" "$ECHO_PLAIN" "$W_CORP")
status=$(wecom_get "$ECHO_CIPHER")
check "URL verification (GET echostr)" 200 "$status"
check "  echoes the decrypted plaintext" "$ECHO_PLAIN" "$(raw)"
status=$(wecom_post xml "$(wecom_msg zhangsan 用一句话回答：你好，你是谁？ w-1)")
check "encrypted XML message accepted" 200 "$status"
check "  ack is plain text success" "success" "$(raw)"
N=$(wait_audit "username = 'channel#$B_ID:zhangsan' AND description LIKE '% replied'")
check "wecom message answered" 1 "$N"
EXPECT_AUDIT=$((EXPECT_AUDIT+1))
check "wecom mapping created (private chat)" "1" "$(sql "SELECT COUNT(*) FROM lumina_channel_conversation WHERE channel_id = $B_ID AND platform_user_id = 'zhangsan'")"
status=$(wecom_post json "$(wecom_msg zhangsan 帮助 w-2)")
check "encrypted JSON carrier accepted" 200 "$status"
N=$(wait_audit_n "username = 'channel#$B_ID:zhangsan' AND description LIKE '% replied'" 2)
check "JSON carrier message answered" 2 "$N"
EXPECT_AUDIT=$((EXPECT_AUDIT+1))
status=$(wecom_post xml "$(wecom_msg stranger 帮助 w-3)" "other-corp-0000")
check "ciphertext for another corpId rejected" 401 "$status"
status=$(wecom_post xml "$(wecom_msg zhangsan 帮助 w-4)" "$W_CORP" "wrong-token-0123456789")
check "wrong token signature rejected" 401 "$status"
IMG_XML=$(printf '<xml><ToUserName><![CDATA[%s]]></ToUserName><FromUserName><![CDATA[zhangsan]]></FromUserName><CreateTime>1700000000</CreateTime><MsgType><![CDATA[image]]></MsgType><MsgId>w-5</MsgId></xml>' "$W_CORP")
status=$(wecom_post xml "$IMG_XML")
check "non-text wecom message acknowledged but ignored" 200 "$status"
check "  ack success" "success" "$(raw)"
sleep 1
check "  no audit row for the ignored message" 2 "$(audit_count "username = 'channel#$B_ID:zhangsan'")"

echo "== 9. 飞书：URL 校验 + 加密事件 + 签名头"
F_APP_ID="cli_smoke$(openssl rand -hex 4)"
F_TOKEN="ftoken$RANDOM"
F_ENCRYPT="fencrypt-$RANDOM"
status=$(printf '{"name":"smoke-feishu","channelType":"FEISHU","agentId":%s,"allowUnbound":true,"secrets":{"appId":"%s","appSecret":"fs-secret-%s","verificationToken":"%s","encryptKey":"%s"}}' \
  "$AGENT_ID" "$F_APP_ID" "$(openssl rand -hex 8)" "$F_TOKEN" "$F_ENCRYPT" | api POST /api/v1/agents/channels --data-binary @-)
C_ID=$(jp data.id); F_PATH=$(jp data.callbackToken)
CHANNEL_IDS="$CHANNEL_IDS,$C_ID"
check "create FEISHU channel" 200 "$status"
[ -n "$C_ID" ] && [ -n "$F_PATH" ] || abort "no feishu channel: $(raw | cut -c1-300)"
status=$(pub_post "/api/v1/public/channels/FEISHU/$F_PATH" "{\"type\":\"url_verification\",\"challenge\":\"ch-abc-123\",\"token\":\"$F_TOKEN\"}")
check "URL verification (plain)" 200 "$status"
contains "  echoes the challenge" "ch-abc-123" "$(raw)"
status=$(pub_post "/api/v1/public/channels/FEISHU/$F_PATH" "{\"type\":\"url_verification\",\"challenge\":\"x\",\"token\":\"wrong-token\"}")
check "URL verification with wrong token" 401 "$status"
EVENT1=$(feishu_event fm-1 ou_smoke "用一句话回答：你好" p2p)
status=$(feishu_post "$EVENT1")
check "plain event (verificationToken only) accepted" 200 "$status"
contains "  ack is the feishu success json" '"code":0' "$(raw)"
N=$(wait_audit "username = 'channel#$C_ID:ou_smoke' AND description LIKE '% replied'")
check "feishu plain event answered" 1 "$N"
EXPECT_AUDIT=$((EXPECT_AUDIT+1))
check "feishu mapping created" "1" "$(sql "SELECT COUNT(*) FROM lumina_channel_conversation WHERE channel_id = $C_ID AND platform_user_id = 'ou_smoke'")"
# 加密事件 + 正确签名头
EVENT2_PLAIN=$(feishu_event fm-2 ou_smoke "帮助" p2p)
EVENT2=$(printf '{"encrypt":"%s"}' "$(py feishu-encrypt "$F_ENCRYPT" "$EVENT2_PLAIN")")
status=$(feishu_post "$EVENT2" true)
check "encrypted event with valid signature accepted" 200 "$status"
N=$(wait_audit_n "username = 'channel#$C_ID:ou_smoke' AND description LIKE '% replied'" 2)
check "feishu encrypted event answered" 2 "$N"
EXPECT_AUDIT=$((EXPECT_AUDIT+1))
status=$(pub_post "/api/v1/public/channels/FEISHU/$F_PATH" "$EVENT2" \
  -H "X-Lark-Request-Timestamp: 1700000003" -H "X-Lark-Request-Nonce: n1" -H "X-Lark-Signature: $(printf '0%.0s' $(seq 1 64))")
check "encrypted event with bad signature rejected" 401 "$status"
status=$(feishu_post "$(printf '{"encrypt":"%s"}' "$(py feishu-encrypt "wrong-key" "$EVENT2_PLAIN")")")
check "ciphertext under another encrypt key rejected" 401 "$status"
status=$(feishu_post "$(feishu_event fm-3 ou_smoke "群里的消息" group user false)")
check "group message without bot mention acknowledged but ignored" 200 "$status"
status=$(feishu_post "$(feishu_event fm-4 ou_bot "机器人消息" p2p bot)")
check "bot message acknowledged but ignored" 200 "$status"
sleep 1
check "  ignored feishu events produced no audit rows" 2 "$(audit_count "username = 'channel#$C_ID:ou_smoke'")"

echo "== 10. 落库与审计汇总"
check "one audit row per dispatched message" "$EXPECT_AUDIT" "$(audit_count "1=1")"
check "channels persisted" 3 "$(sql "SELECT COUNT(*) FROM lumina_inbound_channel WHERE id IN ($CHANNEL_IDS)")"
check "channel flow never creates agent_task rows" "$BEFORE_TASK" "$(sql "SELECT COALESCE(MAX(id),0) FROM lumina_agent_task")"
[ "$(sql "SELECT COALESCE(MAX(trace_id),0) FROM lumina_agent_trace")" -gt "$BEFORE_TRACE" ] && ok "agent traces recorded for IM conversations" || bad "no traces recorded"

echo "== 11. 清理"
CONV_IDS=$(sql "SELECT COUNT(*) FROM lumina_conversation WHERE conversation_id > $BEFORE_CONV")
[ "${CONV_IDS:-0}" -ge 4 ] && ok "conversations created during the smoke: $CONV_IDS" || bad "conversation count [$CONV_IDS]"
cleanup
check "channel rows back to the pre-smoke state" "$BEFORE_CHANNEL" "$(sql "SELECT COUNT(*) FROM lumina_inbound_channel")"
check "identity rows" 0 "$(sql "SELECT COUNT(*) FROM lumina_channel_identity")"
check "conversation mapping rows" 0 "$(sql "SELECT COUNT(*) FROM lumina_channel_conversation")"
check "conversation rows" "$BEFORE_CONV" "$(sql "SELECT COALESCE(MAX(conversation_id),0) FROM lumina_conversation")"
check "message rows" 0 "$(sql "SELECT COUNT(*) FROM lumina_message m JOIN lumina_conversation c ON c.conversation_id = m.conversation_id WHERE c.conversation_id > $BEFORE_CONV")"
check "trace rows" "$BEFORE_TRACE" "$(sql "SELECT COALESCE(MAX(trace_id),0) FROM lumina_agent_trace")"
check "tool usage rows" "$BEFORE_USAGE" "$(sql "SELECT COALESCE(MAX(id),0) FROM lumina_tool_usage")"
check "audit rows" "$BEFORE_AUDIT" "$(sql "SELECT COALESCE(MAX(audit_id),0) FROM lumina_audit_log")"
if [ -x "$REDIS_CLI" ]; then
  KEYS=$("$REDIS_CLI" keys "lumina:channel:*" 2>/dev/null | tr -d '\r' | grep -c "lumina:channel:" || true)
  check "redis channel keys cleaned" 0 "${KEYS:-0}"
fi

finish
