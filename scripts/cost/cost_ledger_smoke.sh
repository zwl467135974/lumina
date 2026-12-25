#!/usr/bin/env bash
# 成本账本（路线图 Q4：D7 span 级成本归因）冒烟：真实进程 + 真实模型
#
#   bash scripts/cost/cost_ledger_smoke.sh
#     1) 接口鉴权与入参校验
#     2) 执行前基线：汇总 / 趋势 / 归因与账本 SQL 对得上（升级前的回填行计入、单独成一类、带 Agent 名）
#     3) ReAct + 只读工具：账本按步骤落 MODEL / TOOL 行，与推理链步骤同源同序；步骤级归因（发起者 / 模型 / 协议）进了 Trace
#     4) 异步任务（PlanAndExecute 同步路径）：行带任务 UUID
#     5) MultiAgent（流式路径）：子 Agent 的模型调用标 SUB_AGENT + 专家名
#     6) 定价链：没配定价 → 兜底价；配上（协议 + 模型）定价（含缓存价）→ 按模型定价；每一行的费用 = 单价快照 × 用量
#     7) 汇总 / 趋势 / 归因 / 明细 / 预算：都读账本，与 SQL 一致
#     8) 清理回基线
#
# 前置：
#   - 单体进程已启动，并且配置了可用的模型（LLM_TYPE / LLM_API_KEY / LLM_BASE_URL / LLM_MODEL；LLM_MODEL 传给脚本用来核对
#     模型名与定价键）
#   - node、curl、mysql 客户端（MYSQL_BIN 覆盖）；管理员账号 admin / admin123（ADMIN_USER / ADMIN_PASSWORD 覆盖）
#   - APP_LOG 指向单体进程的输出日志时，额外核对整场没有账本同步失败（不给则跳过）
#   - CLEANUP=0 保留现场（默认清理）：脚本自己建的 Agent、任务、账本行、定价、预算规则等按开工前记下的最大 id 清掉
set -u
BASE=${BASE:-http://127.0.0.1:8080}
ADMIN_USER=${ADMIN_USER:-admin}
ADMIN_PASSWORD=${ADMIN_PASSWORD:-admin123}
MYSQL_BIN=${MYSQL_BIN:-"/c/Program Files/MySQL/MySQL Server 8.0/bin/mysql.exe"}
MYSQL_PASSWORD=${MYSQL_PASSWORD:-123456}
LLM_MODEL=${LLM_MODEL:-}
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
# 不经过 $OUT：stdin 给文件，参数是表达式（核对一份已另存的响应）
jpf() { node "$WORK/jp.js" "$1" < "$2"; }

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

cat > "$WORK/cost_check.js" <<'EOF'
// stdin: 账本行（TSV：span_type input cached output input_price cached_price output_price cost；工具行没有单价，三个单价列是空串）
// 输出：行数 对不上的行数，对不上的行另起一行列出（最多 3 行）
// 每一行都应等于 单价快照 × 用量（每一段四舍五入到 6 位再相加，与运行时同一算法）；工具行为 0。
// 用整数算（单价按 1e-6、费用按 1e-8 取整）：小数金额卡在舍入中点上时，浮点数会落到中点的另一侧
let d = '';
process.stdin.on('data', c => d += c).on('end', () => {
  // 十进制字符串 → 整数（小数部分补 / 截到 scale 位）
  const units = (s, scale) => {
    const m = /^(-?)(\d+)(?:\.(\d*))?$/.exec(String(s).trim());
    if (!m) return null;
    const frac = ((m[3] || '') + '0'.repeat(scale)).slice(0, scale);
    const v = BigInt(m[2]) * 10n ** BigInt(scale) + BigInt(frac);
    return m[1] ? -v : v;
  };
  // 单价（1e-6）× token 数 / 1000，HALF_UP 到 1e-6：非负数即 (x + 500) / 1000 向下取整
  const seg = (price6, n) => (price6 * BigInt(n) + 500n) / 1000n;
  let n = 0, bad = 0;
  const listed = [];
  for (const line of d.split('\n')) {
    if (!line.trim()) continue;
    const cells = line.split('\t');
    const type = cells[0];
    n++;
    let mismatch;
    if (cells.length !== 8) {
      mismatch = 'columns=' + cells.length;
    } else if (type === 'TOOL') {
      mismatch = cells[7] === '0.00000000' && !cells[4] && !cells[5] && !cells[6] ? null : 'tool row priced';
    } else {
      const i = Number(cells[1]), c = Number(cells[2]), o = Number(cells[3]);
      const ip = units(cells[4], 6), cp = units(cells[5], 6), op = units(cells[6], 6), cost = units(cells[7], 8);
      // 列拆不开（不是真正的制表符）或有非数字：那种情况比较永远是假，算对不上，不能蒙混过去
      if (type !== 'MODEL' || [i, c, o].some(Number.isNaN) || [ip, cp, op, cost].some(v => v === null)) {
        mismatch = 'unparsable';
      } else {
        const expect8 = (seg(ip, Math.max(0, i - c)) + seg(cp, c) + seg(op, o)) * 100n;
        mismatch = expect8 === cost ? null : 'expect ' + (expect8 / 100000000n) + '.' + (expect8 % 100000000n).toString().padStart(8, '0') + ' stored ' + cells[7];
      }
    }
    if (mismatch) {
      bad++;
      if (listed.length < 3) listed.push(line.replace(/\t/g, ' ') + ' -> ' + mismatch);
    }
  }
  console.log(n + ' ' + bad);
  // 对不上的行列在第二行起（没有对不上的行时只有一行：下面的调用按第一行取数）
  for (const row of listed) console.log('MISMATCH ' + row);
});
EOF

cat > "$WORK/spans_check.js" <<'EOF'
// stdin: 第 1 行 = 明细接口返回的账本明细（JSON 数组），第 2 行 = 推理链详情的步骤（JSON 数组）
// 输出：spans steps unmatched typeMismatch billableSteps
//   账本与推理链步骤同源：REASONING 步骤 ↔ MODEL 明细、TOOL_CALL 步骤 ↔ TOOL 明细，seq 相同；
//   有用量的推理步骤数 = MODEL 明细数，工具步骤数 = TOOL 明细数（检索 / 记忆注入这类没有计费单元的步骤不进账本）
let d = '';
process.stdin.on('data', c => d += c).on('end', () => {
  const [spansRaw, stepsRaw] = d.split('\n');
  const spans = JSON.parse(spansRaw), steps = JSON.parse(stepsRaw);
  const bySeq = new Map(steps.map(s => [s.seq, s]));
  let unmatched = 0, typeMismatch = 0, billable = 0, toolSteps = 0;
  for (const s of steps) {
    if (s.type === 'REASONING' && ((s.promptTokens || 0) > 0 || (s.completionTokens || 0) > 0)) billable++;
    if (s.type === 'TOOL_CALL') toolSteps++;
  }
  for (const span of spans) {
    const step = bySeq.get(span.seq);
    if (!step) { unmatched++; continue; }
    if (step.type !== (span.spanType === 'MODEL' ? 'REASONING' : 'TOOL_CALL')) typeMismatch++;
  }
  const models = spans.filter(s => s.spanType === 'MODEL').length, tools = spans.filter(s => s.spanType === 'TOOL').length;
  console.log([spans.length, steps.length, unmatched, typeMismatch, billable === models && toolSteps === tools ? 1 : 0].join(' '));
});
EOF

pass=0; fail=0
ok()  { echo "  PASS  $1"; pass=$((pass+1)); }
bad() { echo "  FAIL  $1"; fail=$((fail+1)); }
check() { if [ "$2" = "$3" ]; then ok "$1 -> $3"; else bad "$1: expected [$2] got [$3]"; fi; }
contains() { if printf '%s' "$3" | grep -q -- "$2"; then ok "$1"; else bad "$1: [$3] lacks [$2]"; fi; }
ge() { if [ "${3:-0}" -ge "$2" ] 2>/dev/null; then ok "$1 -> $3 (>= $2)"; else bad "$1: expected >= $2 got [$3]"; fi; }
nonempty() { if [ -n "$2" ]; then ok "$1 -> $(printf '%s' "$2" | cut -c1-60)…"; else bad "$1: empty"; fi; }
near() { # $1=说明 $2=期望 $3=实际 $4=容差（默认：对外保留 4 位小数，差不超过末位的半个单位）
  local r
  r=$(node -e 'const [a,b,t]=process.argv.slice(1).map(Number); console.log(Math.abs(a-b) <= (t||0.000051) ? 1 : 0)' "$2" "$3" "${4:-0.000051}")
  if [ "$r" = "1" ]; then ok "$1 -> $3 (≈ $2)"; else bad "$1: expected ≈ [$2] got [$3]"; fi
}
# --raw：批量模式默认会把值里的反斜杠再转义一层（步骤 JSON 里的 \" 变成 \\"，解析不了）、把制表符写成两个字符——
# 这里读的值都不含换行，原样输出
sql() { "$MYSQL_BIN" -uroot -p"$MYSQL_PASSWORD" -h127.0.0.1 lumina_dev --default-character-set=utf8mb4 -N -B --raw -e "$1" 2>&1 | grep -v "Warning" | tr -d '\r'; }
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
  TENANT=$(jp data.tenantId)
}

BASELINES_READY=""
purge() { # 清理用的批量 DELETE：出错不能被吞掉（否则"清回基线"的检查只看到结果、看不到原因）
  local out
  out=$(sql "DELETE FROM lumina_cost_span WHERE id > $BEFORE_SPAN;
       DELETE FROM lumina_budget_rule WHERE id > $BEFORE_RULE;
       DELETE FROM lumina_model_pricing WHERE id > $BEFORE_PRICING;
       DELETE FROM lumina_agent_credential WHERE agent_id > $BEFORE_AGENT;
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
  # 这一场发起的执行若还在跑（脚本已经不等它了，服务端还在跑），清掉的行会在它收尾时被重新写回
  # （Trace 行按 trace_uuid 更新、没命中再插入）——先等它们结束，最多一分钟
  local running=""
  for i in $(seq 1 30); do
    running=$(sql "SELECT (SELECT COUNT(*) FROM lumina_agent_trace WHERE trace_id > $BEFORE_TRACE AND status = 'RUNNING') + (SELECT COUNT(*) FROM lumina_agent_task WHERE id > $BEFORE_TASK AND status IN ('RUNNING', 'PENDING'))")
    [ "${running:-0}" = "0" ] && break
    sleep 2
  done
  [ "${running:-0}" = "0" ] || echo "  NOTE  $running execution(s) still running at cleanup — their rows will come back after the purge"
  purge
  # 审计 / 通知都是异步落库的：隔几秒再清一遍，兜住第一遍时还在路上的
  sleep 3
  purge
}
trap 'cleanup; rm -rf "$WORK"' EXIT

create_agent() { # $1=名称 $2=类型 $3=subAgents JSON（可空）；打印 agentId
  # 工具白名单只放只读的 util.calculate：这场冒烟考的是账本，不是审批。全部工具放开时，没人值守的执行里
  # 模型会去调要审批的 util.httpRequest，卡在审批等待里 240 秒（真实进程里各见到过一次），任务超时、账单里多出一堆无关的行
  node -e '
    const [name, type, sub] = process.argv.slice(1);
    const body = { agentName: name, agentType: type, description: "D7 成本账本冒烟临时 Agent", tools: ["util.calculate"] };
    if (sub) body.subAgents = sub;
    process.stdout.write(JSON.stringify(body));' "$1" "$2" "${3:-}" | api POST /api/v1/agents --data-binary @- >/dev/null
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

latest_trace() { # $1=agentId；这个 Agent 最近一次主执行的 Trace UUID（内部 LLM 调用各有自己的 Trace 行，不算）
  sql "SELECT trace_uuid FROM lumina_agent_trace WHERE agent_id = $1 AND agent_type <> 'INTERNAL_LLM' AND trace_id > $BEFORE_TRACE ORDER BY trace_id DESC LIMIT 1"
}
wait_spans() { # $1=traceUuid；等账本行落盘（与 Trace 行同一条写链，执行收尾后很快就有），打印行数
  local n=""
  for i in $(seq 1 20); do
    n=$(sql "SELECT COUNT(*) FROM lumina_cost_span WHERE trace_uuid = '$1'")
    [ "${n:-0}" -ge 1 ] && break
    sleep 1
  done
  echo "${n:-0}"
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
# 一次流式执行之后的通用断言：有终态回答、没有错误分片、主执行的 Trace 行与账本行都在。
# 断言自己也往 stdout 打印，所以 Trace UUID 不能靠函数输出传——放进 RUN_TRACE
run_stream() { # $1=agentId $2=task $3=说明；结果进 RUN_TRACE
  stream_run "$1" "$2"
  contains "$3: stream ends with a FINAL answer" "FINAL" "$STREAM_TYPES"
  nonempty "  answer" "$STREAM_FINAL"
  check "  no error chunk" "" "$STREAM_ERROR"
  RUN_TRACE=$(latest_trace "$1")
  nonempty "  main trace row" "$RUN_TRACE"
  ge "  ledger rows for this execution (written on the same chain as the trace row)" 1 "$(wait_spans "$RUN_TRACE")"
}

code=$(curl -s -o /dev/null -w "%{http_code}" "$BASE/actuator/health" 2>/dev/null)
for i in 1 2 3 4 5; do [ "$code" = "200" ] && break; sleep 2; code=$(curl -s -o /dev/null -w "%{http_code}" "$BASE/actuator/health" 2>/dev/null); done
check "app is up" 200 "$code"
SMOKE_START=$(sql "SELECT NOW()")
TODAY=$(sql "SELECT CURDATE()")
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
BEFORE_SPAN=$(sql "SELECT COALESCE(MAX(id),0) FROM lumina_cost_span")
BEFORE_PRICING=$(sql "SELECT COALESCE(MAX(id),0) FROM lumina_model_pricing")
BEFORE_RULE=$(sql "SELECT COALESCE(MAX(id),0) FROM lumina_budget_rule")
BASELINES_READY=1
login
ok "admin logged in (tenant $TENANT)"
# 登录审计由异步线程落库：等它落下来再继续（清理时才不会漏掉一条还在路上的）
audit_waited=0
for i in $(seq 1 40); do
  [ "$(sql "SELECT COUNT(*) FROM lumina_audit_log WHERE audit_id > $BEFORE_AUDIT")" -ge 1 ] && break
  sleep 0.5; audit_waited=$((audit_waited + 1))
done
check "login audit row landed (async, within 20s)" 1 "$(sql "SELECT ($audit_waited < 40)")"
[ -n "$LLM_MODEL" ] || bad "LLM_MODEL is required (the smoke checks the model name and the pricing key against it)"

T="tenant_id = $TENANT"
new_spans() { sql "SELECT $1 FROM lumina_cost_span WHERE id > $BEFORE_SPAN $2"; }
span_of() { sql "SELECT $1 FROM lumina_cost_span WHERE trace_uuid = '$2' AND span_type = 'MODEL'"; }
today_model_sql() { sql "SELECT $1 FROM lumina_cost_span WHERE $T AND span_type = 'MODEL' AND cost_date = '$TODAY'"; }

echo "== 1. 接口鉴权与入参校验"
check "GET /cost/summary without token" 401 "$(call "" GET /api/v1/cost/summary)"
check "GET /cost/attribution without token" 401 "$(call "" GET /api/v1/cost/attribution)"
check "GET /cost/trend without token" 401 "$(call "" GET /api/v1/cost/trend)"
check "GET /cost/spans without token" 401 "$(call "" GET "/api/v1/cost/spans?traceUuid=x")"
check "GET /cost/summary with token" 200 "$(api GET /api/v1/cost/summary)"
check "  business code" 0 "$(jp errCode)"
check "GET /cost/attribution with token" 200 "$(api GET "/api/v1/cost/attribution?days=30&limit=10")"
check "GET /cost/trend with token" 200 "$(api GET "/api/v1/cost/trend?days=30")"
api GET "/api/v1/cost/spans" >/dev/null
check "GET /cost/spans without traceUuid: rejected with a business code" 400 "$(jp code)"
api GET "/api/v1/cost/spans?traceUuid=no-such-trace" >/dev/null
check "GET /cost/spans for an unknown trace: business code" 0 "$(jp errCode)"
check "  empty list, not an error" "[]" "$(jp data)"

echo "== 2. 执行前基线：接口与账本 SQL 对得上（账本是唯一的口径）"
BACKFILL=$(sql "SELECT COUNT(*) FROM lumina_cost_span WHERE $T AND caller_type = 'TASK_BACKFILL'")
if [ "$BACKFILL" -ge 1 ]; then
  ge "ledger has the backfilled pre-upgrade tasks" 1 "$BACKFILL"
  check "  every backfill row carries its agent's name" 0 "$(sql "SELECT COUNT(*) FROM lumina_cost_span WHERE caller_type = 'TASK_BACKFILL' AND agent_id IS NOT NULL AND agent_name IS NULL")"
  check "  and a complete price snapshot" 0 "$(sql "SELECT COUNT(*) FROM lumina_cost_span WHERE caller_type = 'TASK_BACKFILL' AND (input_price IS NULL OR cached_price IS NULL OR output_price IS NULL)")"
else
  ok "no pre-upgrade tasks to backfill in this database"
fi
api GET /api/v1/cost/summary >/dev/null
check "summary (all time): business code" 0 "$(jp errCode)"
check "  all time: no date range" "null|null" "$(jp 'eval:[String(v.data.fromDate), String(v.data.toDate)].join("|")')"
near "  total cost = SUM(cost) of model-side rows" "$(sql "SELECT ROUND(SUM(cost),4) FROM lumina_cost_span WHERE $T AND span_type = 'MODEL'")" "$(jp data.totalCost)"
check "  model calls = COUNT of model-side rows (a backfilled task counts as one call)" "$(sql "SELECT COUNT(*) FROM lumina_cost_span WHERE $T AND span_type = 'MODEL'")" "$(jp data.modelCalls)"
check "  tool calls = COUNT of tool rows" "$(sql "SELECT COUNT(*) FROM lumina_cost_span WHERE $T AND span_type = 'TOOL'")" "$(jp data.toolCalls)"
check "  executions = distinct traces in the ledger" "$(sql "SELECT COUNT(DISTINCT trace_uuid) FROM lumina_cost_span WHERE $T")" "$(jp data.traceCount)"
check "  currency" "CNY" "$(jp data.currency)"
api GET "/api/v1/cost/summary?days=1" >/dev/null
check "summary (last day): date range is today only" "$TODAY|$TODAY" "$(jp 'eval:[v.data.fromDate, v.data.toDate].join("|")')"
near "  total cost = SUM(cost) of today's model-side rows" "$(today_model_sql "COALESCE(ROUND(SUM(cost),4),0)")" "$(jp data.totalCost)"
check "  model calls = COUNT of today's model-side rows" "$(today_model_sql "COUNT(*)")" "$(jp data.modelCalls)"
DAY1_BEFORE=$(jp data.totalCost)
DAY1_DEFAULT_BEFORE=$(jp data.defaultPricedCalls)
DAY1_FALLBACK_BEFORE=$(jp data.fallbackPricedCalls)
api GET "/api/v1/cost/trend?days=7" >/dev/null
check "trend (7 days): one point per day, no gaps" 7 "$(jp 'eval:v.data.length')"
check "  last point is today" "$TODAY" "$(jp 'eval:v.data[6].date')"
near "  today's cost matches the summary" "$(today_model_sql "COALESCE(ROUND(SUM(cost),4),0)")" "$(jp 'eval:v.data[6].cost')"
check "  today's model calls" "$(today_model_sql "COUNT(*)")" "$(jp 'eval:v.data[6].modelCalls')"
api GET "/api/v1/cost/attribution?days=3650" >/dev/null
check "attribution: more than one year is rejected by validation" 400 "$(jp code)"
api GET "/api/v1/cost/attribution?days=365" >/dev/null
check "  one year is accepted: range ends today" "$TODAY" "$(jp data.toDate)"
if [ "$BACKFILL" -ge 1 ]; then
  FROM=$(jp data.fromDate)
  contains "  the pre-upgrade share is its own bucket" '"key":"TASK_BACKFILL"' "$(jp 'eval:v.data.byActorType')"
  near "  its cost = SUM(cost) of backfill rows within the range" \
    "$(sql "SELECT COALESCE(ROUND(SUM(cost),4),0) FROM lumina_cost_span WHERE $T AND caller_type = 'TASK_BACKFILL' AND cost_date >= '$FROM' AND cost_date <= '$TODAY'")" \
    "$(jp 'eval:(v.data.byActorType.filter(b => b.key === "TASK_BACKFILL")[0] || {cost: 0}).cost')"
fi
check "ledger since: backfill rows do not count as per-call detail" \
  "$(sql "SELECT COALESCE(CAST(MIN(cost_date) AS CHAR), 'null') FROM lumina_cost_span WHERE $T AND caller_type <> 'TASK_BACKFILL'")" \
  "$(jp 'eval:v.data.ledgerSince === null ? "null" : v.data.ledgerSince')"

echo "== 3. ReAct + 只读工具：账本按步骤落行，与推理链步骤同源"
A=$(create_agent "d7-smoke-react" "ReAct")
nonempty "agent A created (ReAct, default LLM)" "$A"
TOOL_ROWS_A=0; TRACE_A=""
for attempt in 1 2; do
  run_stream "$A" "请先调用 util.calculate 工具计算 (123456 + 789) * 42，然后只用一句话告诉我结果。必须调用工具，不要自己算。" "agent A"
  TRACE_A=$RUN_TRACE
  TOOL_ROWS_A=$(sql "SELECT COUNT(*) FROM lumina_cost_span WHERE trace_uuid = '$TRACE_A' AND span_type = 'TOOL'")
  [ "$TOOL_ROWS_A" -ge 1 ] && break
  # 模型偶尔不调工具自己算：换一条 Trace 再来一次
  [ "$attempt" -lt 2 ] && echo "  RETRY the model answered without calling the tool, running once more"
done
check "one TOOL row for the tool call" 1 "$TOOL_ROWS_A"
check "  tool name" "util.calculate" "$(sql "SELECT tool_name FROM lumina_cost_span WHERE trace_uuid = '$TRACE_A' AND span_type = 'TOOL'")"
check "  tool calls carry no direct cost" "0.00000000|NOT_APPLICABLE" "$(sql "SELECT CONCAT_WS('|', cost, pricing_source) FROM lumina_cost_span WHERE trace_uuid = '$TRACE_A' AND span_type = 'TOOL'")"
ge "  result size recorded (chars before truncation)" 1 "$(sql "SELECT result_chars FROM lumina_cost_span WHERE trace_uuid = '$TRACE_A' AND span_type = 'TOOL'")"
ge "  estimated context tokens recorded" 1 "$(sql "SELECT est_tokens FROM lumina_cost_span WHERE trace_uuid = '$TRACE_A' AND span_type = 'TOOL'")"
check "  the tool call succeeded" 1 "$(sql "SELECT success FROM lumina_cost_span WHERE trace_uuid = '$TRACE_A' AND span_type = 'TOOL'")"
MODEL_A=$(sql "SELECT COUNT(*) FROM lumina_cost_span WHERE trace_uuid = '$TRACE_A' AND span_type = 'MODEL'")
ge "MODEL rows: at least the call before and the call after the tool" 2 "$MODEL_A"
check "  all attributed to the main agent" "MAIN" "$(span_of "GROUP_CONCAT(DISTINCT caller_type)" "$TRACE_A")"
check "  main-agent rows do not repeat a caller name" 0 "$(sql "SELECT COUNT(*) FROM lumina_cost_span WHERE trace_uuid = '$TRACE_A' AND caller_type = 'MAIN' AND caller_name IS NOT NULL")"
check "  agent attribution (id + name)" "$A|d7-smoke-react" "$(sql "SELECT CONCAT_WS('|', agent_id, agent_name) FROM lumina_cost_span WHERE trace_uuid = '$TRACE_A' LIMIT 1")"
check "  every row of the execution names the same agent" 0 "$(sql "SELECT COUNT(*) FROM lumina_cost_span WHERE trace_uuid = '$TRACE_A' AND (agent_id <> $A OR agent_name <> 'd7-smoke-react')")"
check "  provider / model on every model row" "openai|$LLM_MODEL" "$(span_of "GROUP_CONCAT(DISTINCT CONCAT_WS('|', provider, model_name))" "$TRACE_A")"
check "  usage on the trace row = usage summed over its MODEL rows (multi-round total, not the last response)" \
  "$(span_of "CONCAT_WS('|', SUM(input_tokens), SUM(output_tokens))" "$TRACE_A")" \
  "$(sql "SELECT CONCAT_WS('|', prompt_tokens, completion_tokens) FROM lumina_agent_trace WHERE trace_uuid = '$TRACE_A'")"
check "  cached tokens never exceed input tokens" 0 "$(sql "SELECT COUNT(*) FROM lumina_cost_span WHERE trace_uuid = '$TRACE_A' AND cached_tokens > input_tokens")"
# 步骤是 JSON 列（库里带空格的 JSON 文本）：按 JSON 解析核对，不按字符串匹配
sql "SELECT steps FROM lumina_agent_trace WHERE trace_uuid = '$TRACE_A'" | tr -d '\r' > "$WORK/steps.json"
check "every reasoning step in the trace carries the model" "$MODEL_A" "$(jpf "eval:v.filter(s => s.type === 'REASONING' && s.model === '$LLM_MODEL').length" "$WORK/steps.json")"
check "  and the provider" "$MODEL_A" "$(jpf "eval:v.filter(s => s.type === 'REASONING' && s.provider === 'openai').length" "$WORK/steps.json")"
check "  and who issued the call (main agent on every step)" "$((MODEL_A + TOOL_ROWS_A))" "$(jpf "eval:v.filter(s => s.actorType === 'MAIN').length" "$WORK/steps.json")"
check "  internal bookkeeping (step start timestamp) stays out of the steps JSON" 0 "$(grep -c "startTimestamp" "$WORK/steps.json")"
api GET "/api/v1/agent-traces/$TRACE_A" >/dev/null
check "trace detail API: business code" 0 "$(jp errCode)"
check "  returns the steps (raw JSON string, the page parses it)" "$((MODEL_A + TOOL_ROWS_A))" "$(jp 'eval:JSON.parse(v.data.steps).length')"
api GET "/api/v1/cost/spans?traceUuid=$TRACE_A" >/dev/null
check "GET /cost/spans for this trace: business code" 0 "$(jp errCode)"
check "  every span maps to the step with the same seq and type; counts match the steps (spans steps unmatched typeMismatch counts)" \
  "$((MODEL_A + TOOL_ROWS_A)) $((MODEL_A + TOOL_ROWS_A)) 0 0 1" "$( { jp 'eval:v.data'; cat "$WORK/steps.json"; } | node "$WORK/spans_check.js")"
check "  the tool entry exposes its size estimates" 1 "$(jp 'eval:v.data.filter(s => s.spanType === "TOOL" && s.toolName === "util.calculate" && s.resultChars > 0 && s.estTokens > 0).length')"
# 定价链第一段：这个模型此刻有没有按（协议 + 模型）配定价——定价顺序 精确匹配 → default 兜底行 → 内置价
EXACT=$(sql "SELECT COUNT(*) FROM lumina_model_pricing WHERE provider = 'openai' AND model_name = '$LLM_MODEL' AND is_active = 1")
DEFAULT_ROW=$(sql "SELECT COUNT(*) FROM lumina_model_pricing WHERE provider = 'default' AND model_name = 'default' AND is_active = 1")
if [ "$EXACT" -ge 1 ]; then EXPECT_SOURCE_A=MATCHED
elif [ "$DEFAULT_ROW" -ge 1 ]; then EXPECT_SOURCE_A=DEFAULT
else EXPECT_SOURCE_A=FALLBACK; fi
check "pricing source for a call before this smoke touches pricing: exact → default row → built-in ($EXPECT_SOURCE_A)" "$EXPECT_SOURCE_A" "$(span_of "GROUP_CONCAT(DISTINCT pricing_source)" "$TRACE_A")"
INTERNAL_A=$(sql "SELECT COUNT(*) FROM lumina_cost_span WHERE id > $BEFORE_SPAN AND caller_type = 'INTERNAL_LLM' AND task_uuid = '$TRACE_A'")
if [ "$INTERNAL_A" -ge 1 ]; then
  ge "complexity routing: the internal LLM call is booked under this execution" 1 "$INTERNAL_A"
  check "  under its own trace (the main execution's ledger rows stay MAIN)" 0 "$(sql "SELECT COUNT(*) FROM lumina_cost_span WHERE trace_uuid = '$TRACE_A' AND caller_type = 'INTERNAL_LLM'")"
  ge "  priced like any other model call" 1 "$(sql "SELECT COUNT(*) FROM lumina_cost_span WHERE id > $BEFORE_SPAN AND caller_type = 'INTERNAL_LLM' AND pricing_source <> 'NOT_APPLICABLE' AND cost > 0")"
else
  ok "complexity routing produced no internal call for this execution (routing disabled, or not needed)"
fi

echo "== 4. PlanAndExecute：异步任务（同步路径）与流式入口，编排里的调用都记得到"
B=$(create_agent "d7-smoke-plan" "PlanAndExecute")
nonempty "agent B created (PlanAndExecute)" "$B"
printf '{"task":"%s"}' "用一句话回答：中国的首都是哪里？" | api POST "/api/v1/agents/$B/execute/async" --data-binary @- >/dev/null
TASK_B=$(jp data.taskUuid)
nonempty "task submitted" "$TASK_B"
check "task completes" COMPLETED "$(wait_task "$TASK_B")"
TRACE_B=$(latest_trace "$B")
SPANS_B=$(wait_spans "$TRACE_B")
ge "ledger rows for the task's execution" 1 "$SPANS_B"
check "  every row carries the task UUID" "$SPANS_B" "$(sql "SELECT COUNT(*) FROM lumina_cost_span WHERE trace_uuid = '$TRACE_B' AND task_uuid = '$TASK_B'")"
check "  trace row carries the agent type" "PlanAndExecute" "$(sql "SELECT agent_type FROM lumina_agent_trace WHERE trace_uuid = '$TRACE_B'")"
check "  no model call is issued by the main agent itself: planner / executors / summarizer are orchestrated agents (SUB_AGENT, named)" 0 \
  "$(sql "SELECT COUNT(*) FROM lumina_cost_span WHERE trace_uuid = '$TRACE_B' AND span_type = 'MODEL' AND (caller_type <> 'SUB_AGENT' OR caller_name IS NULL)")"
# 流式入口：规划是 agent.call().block() 另起的 Reactor 链、执行器 / 汇总在组合流里——真实进程冒烟抓到过这三处一条都记不到
run_stream "$B" "分两步完成并给出最终答案：先列出 3 个质数，再求它们的和。" "agent B via the stream entry"
TRACE_B2=$RUN_TRACE
SPANS_B2=$(wait_spans "$TRACE_B2")
ge "ledger rows for the run started from the stream entry" 1 "$SPANS_B2"
check "  the planning call is booked (it runs on a chain of its own)" 1 "$(sql "SELECT COUNT(*) FROM lumina_cost_span WHERE trace_uuid = '$TRACE_B2' AND caller_name = 'Planner' AND span_type = 'MODEL'")"
check "  the final summary is booked" 1 "$(sql "SELECT COUNT(*) FROM lumina_cost_span WHERE trace_uuid = '$TRACE_B2' AND caller_name = 'Summarizer' AND span_type = 'MODEL'")"
ge "  at least one executor call is booked (executors are part of the combined stream)" 1 "$(sql "SELECT COUNT(*) FROM lumina_cost_span WHERE trace_uuid = '$TRACE_B2' AND caller_name LIKE 'Executor-%'")"
check "  every model call names the part of the orchestration that issued it" 0 "$(sql "SELECT COUNT(*) FROM lumina_cost_span WHERE trace_uuid = '$TRACE_B2' AND span_type = 'MODEL' AND (caller_type <> 'SUB_AGENT' OR caller_name IS NULL)")"
check "  caller names are the orchestration's roles" 0 "$(sql "SELECT GROUP_CONCAT(DISTINCT caller_name) FROM lumina_cost_span WHERE trace_uuid = '$TRACE_B2' AND caller_type = 'SUB_AGENT'" | tr ',' '\n' | grep -c -v -E '^(Planner|Executor-[0-9]+|Summarizer)$')"
check "  interactive run has no task UUID" 0 "$(sql "SELECT COUNT(*) FROM lumina_cost_span WHERE trace_uuid = '$TRACE_B2' AND task_uuid IS NOT NULL")"

echo "== 5. MultiAgent（流式路径）：主管 / 专家 / 汇总的调用都标出来"
C=$(create_agent "d7-smoke-multi" "MultiAgent" '[{"name":"analyst","description":"擅长分析问题并给出要点","sysPrompt":"你是分析专家，用中文简洁回答。"},{"name":"writer","description":"擅长把要点写成通顺的短文","sysPrompt":"你是写作专家，用中文简洁回答。"}]')
nonempty "agent C created (MultiAgent with 2 experts)" "$C"
run_stream "$C" "请交给最合适的专家回答：远程办公有哪些好处？用两句话。" "agent C"
TRACE_C=$RUN_TRACE
SUB_C=$(sql "SELECT COUNT(*) FROM lumina_cost_span WHERE trace_uuid = '$TRACE_C' AND caller_type = 'SUB_AGENT'")
ge "orchestrated calls are booked under the agent that issued them (SUB_AGENT, named)" 1 "$SUB_C"
ge "  the expert's model calls are booked under the expert's name from the agent's configuration" 1 "$(sql "SELECT COUNT(*) FROM lumina_cost_span WHERE trace_uuid = '$TRACE_C' AND caller_type = 'SUB_AGENT' AND caller_name IN ('analyst','writer')")"
ge "  the supervisor's routing calls are booked too" 1 "$(sql "SELECT COUNT(*) FROM lumina_cost_span WHERE trace_uuid = '$TRACE_C' AND caller_type = 'SUB_AGENT' AND caller_name = 'Supervisor' AND span_type = 'MODEL'")"
ge "  and the final summary" 1 "$(sql "SELECT COUNT(*) FROM lumina_cost_span WHERE trace_uuid = '$TRACE_C' AND caller_type = 'SUB_AGENT' AND caller_name = 'Summarizer' AND span_type = 'MODEL'")"
check "  caller names are the experts or the orchestration's roles" 0 "$(sql "SELECT COUNT(*) FROM lumina_cost_span WHERE trace_uuid = '$TRACE_C' AND caller_type = 'SUB_AGENT' AND caller_name NOT IN ('analyst','writer','Supervisor','Summarizer')")"
check "  no model call is issued by the main agent itself (everything goes through the orchestrated agents)" 0 "$(sql "SELECT COUNT(*) FROM lumina_cost_span WHERE trace_uuid = '$TRACE_C' AND caller_type = 'MAIN'")"
check "  all of it belongs to the one execution and its agent" "$C|d7-smoke-multi" "$(sql "SELECT CONCAT_WS('|', agent_id, agent_name) FROM lumina_cost_span WHERE trace_uuid = '$TRACE_C' LIMIT 1")"
sql "SELECT steps FROM lumina_agent_trace WHERE trace_uuid = '$TRACE_C'" | tr -d '\r' > "$WORK/steps_c.json"
check "trace steps name the agent that issued each call" "$SUB_C" "$(jpf "eval:v.filter(s => s.actorType === 'SUB_AGENT').length" "$WORK/steps_c.json")"

echo "== 6. 定价链：配上（协议 + 模型）定价后按模型定价，每一行的费用 = 单价快照 × 用量"
UNPRICED_BEFORE=$(new_spans "COUNT(*)" "AND $T AND span_type = 'MODEL' AND pricing_source <> 'MATCHED'")
if [ "$EXACT" -ge 1 ]; then
  ok "model pricing for $LLM_MODEL exists outside this smoke: every call above was already priced by it (MATCHED)"
else
  printf '{"provider":"openai","modelName":"%s","inputPrice":0.001,"outputPrice":0.002,"cachedPrice":0.0001,"currency":"CNY"}' "$LLM_MODEL" | api POST /api/v1/model-pricing --data-binary @- > "$WORK/pricing.code"
  check "POST /model-pricing for the smoke model, including the cache price" 200 "$(cat "$WORK/pricing.code")"
  check "  business code" 0 "$(jp errCode)"
  check "  the cache price round-trips through the API" "0.000100" "$(sql "SELECT CAST(cached_price AS CHAR) FROM lumina_model_pricing WHERE id = $(jp data.id)")"
  # 报价缓存 1 分钟：等它过期，后面的执行才会按新配的价格计价
  echo "  waiting 62s for the price cache (1 min) to expire"
  sleep 62
fi
PRICED="openai|$LLM_MODEL|0.001000|0.000100|0.002000"
[ "$EXACT" -ge 1 ] && PRICED=$(sql "SELECT CONCAT_WS('|', provider, model_name, input_price, cached_price, output_price) FROM lumina_model_pricing WHERE provider = 'openai' AND model_name = '$LLM_MODEL' AND is_active = 1 LIMIT 1")
D=$(create_agent "d7-smoke-priced" "ReAct")
run_stream "$D" "不要调用任何工具，用一句话直接回答：2 加 3 等于几？" "agent D"
TRACE_D=$RUN_TRACE
check "every model row is now priced by the model pricing (MATCHED)" "MATCHED" "$(span_of "GROUP_CONCAT(DISTINCT pricing_source)" "$TRACE_D")"
check "  price snapshot = provider, model and the configured prices" "$PRICED" "$(span_of "GROUP_CONCAT(DISTINCT CONCAT_WS('|', provider, model_name, input_price, cached_price, output_price))" "$TRACE_D")"
INTERNAL_D=$(sql "SELECT COUNT(*) FROM lumina_cost_span WHERE id > $BEFORE_SPAN AND caller_type = 'INTERNAL_LLM' AND task_uuid = '$TRACE_D' AND pricing_source = 'MATCHED'")
if [ "$INTERNAL_A" -ge 1 ]; then
  ge "  the internal LLM call switched to the configured price as well" 1 "$INTERNAL_D"
fi
COST_CHECK=$(new_spans "CONCAT_WS('\t', span_type, input_tokens, cached_tokens, output_tokens, COALESCE(input_price, ''), COALESCE(cached_price, ''), COALESCE(output_price, ''), cost)" "ORDER BY id" | node "$WORK/cost_check.js")
# CONCAT_WS 会跳过 NULL：工具行没有单价，三个列补成空串才拆得出 8 列
check "cost of every new row = snapshot prices × usage (rows mismatching)" 0 "$(echo "$COST_CHECK" | head -n 1 | cut -d' ' -f2)"
[ "$(echo "$COST_CHECK" | head -n 1 | cut -d' ' -f2)" = "0" ] || echo "$COST_CHECK" | grep "^MISMATCH" | sed 's/^/      /'
ge "  rows checked" "$((MODEL_A + TOOL_ROWS_A + SPANS_B + SPANS_B2 + SUB_C))" "$(echo "$COST_CHECK" | head -n 1 | cut -d' ' -f1)"
INTERNAL_TOTAL=$(new_spans "COUNT(*)" "AND $T AND caller_type = 'INTERNAL_LLM'")

echo "== 7. 汇总 / 趋势 / 归因 / 明细 / 预算：都读账本"
api GET /api/v1/cost/summary >/dev/null
near "summary (all time): total cost = ledger sum" "$(sql "SELECT ROUND(SUM(cost),4) FROM lumina_cost_span WHERE $T AND span_type = 'MODEL'")" "$(jp data.totalCost)"
check "  model calls" "$(sql "SELECT COUNT(*) FROM lumina_cost_span WHERE $T AND span_type = 'MODEL'")" "$(jp data.modelCalls)"
check "  tool calls" "$(sql "SELECT COUNT(*) FROM lumina_cost_span WHERE $T AND span_type = 'TOOL'")" "$(jp data.toolCalls)"
api GET "/api/v1/cost/summary?days=1" >/dev/null
near "summary (last day): grew by exactly today's new model rows" \
  "$(node -e 'console.log((Number(process.argv[1]) + Number(process.argv[2])).toFixed(4))' "$DAY1_BEFORE" "$(new_spans "COALESCE(ROUND(SUM(cost),4),0)" "AND $T AND span_type = 'MODEL' AND cost_date = '$TODAY'")")" "$(jp data.totalCost)" 0.00011
case "$EXPECT_SOURCE_A" in
  DEFAULT) check "  calls priced by the default row: today's before + the calls made before the pricing existed" "$((DAY1_DEFAULT_BEFORE + UNPRICED_BEFORE))" "$(jp data.defaultPricedCalls)";;
  FALLBACK) check "  calls priced by the built-in price: today's before + the calls made before the pricing existed" "$((DAY1_FALLBACK_BEFORE + UNPRICED_BEFORE))" "$(jp data.fallbackPricedCalls)";;
  *) check "  no call needed the default price" "$DAY1_DEFAULT_BEFORE" "$(jp data.defaultPricedCalls)";;
esac
api GET "/api/v1/cost/trend?days=7" >/dev/null
near "trend: today's point = today's ledger sum" "$(today_model_sql "COALESCE(ROUND(SUM(cost),4),0)")" "$(jp 'eval:v.data[6].cost')"
check "  today's model calls" "$(today_model_sql "COUNT(*)")" "$(jp 'eval:v.data[6].modelCalls')"
api GET "/api/v1/cost/attribution?days=1&limit=10" >/dev/null
check "attribution: business code" 0 "$(jp errCode)"
check "  executions = distinct traces with ledger rows today" "$(sql "SELECT COUNT(DISTINCT trace_uuid) FROM lumina_cost_span WHERE $T AND cost_date = '$TODAY'")" "$(jp data.traces)"
near "  total cost = today's model-side rows" "$(today_model_sql "COALESCE(ROUND(SUM(cost),4),0)")" "$(jp data.totalCost)"
check "ledger since = earliest per-call detail" "$(sql "SELECT COALESCE(CAST(MIN(cost_date) AS CHAR), 'null') FROM lumina_cost_span WHERE $T AND caller_type <> 'TASK_BACKFILL'")" "$(jp 'eval:v.data.ledgerSince === null ? "null" : v.data.ledgerSince')"
# 这一天里账本上出现过的执行者类型（内部 LLM 调用只在复杂度路由需要时才有；升级前的回填行落在各自任务的那天）
check "by actor type (sorted keys)" "$(sql "SELECT GROUP_CONCAT(DISTINCT caller_type ORDER BY caller_type) FROM lumina_cost_span WHERE $T AND span_type = 'MODEL' AND cost_date = '$TODAY'")" "$(jp 'eval:v.data.byActorType.map(b => b.key).sort().join(",")')"
near "  their costs add up to the total" "$(jp data.totalCost)" "$(jp 'eval:v.data.byActorType.reduce((s, b) => s + b.cost, 0).toFixed(4)')" 0.00011
check "by agent: the four smoke agents are all there" "$(printf '%s\n' "$A" "$B" "$C" "$D" | sort -n | tr '\n' ',' | sed 's/,$//')" "$(jp "eval:v.data.byAgent.map(b => b.key).filter(k => ['$A','$B','$C','$D'].includes(k)).sort((a,b) => a-b).join(',')")"
contains "  with their names" '"name":"d7-smoke-multi"' "$(jp 'eval:v.data.byAgent')"
near "  agent A's cost = its ledger rows of today" "$(sql "SELECT COALESCE(ROUND(SUM(cost),4),0) FROM lumina_cost_span WHERE $T AND agent_id = $A AND cost_date = '$TODAY'")" "$(jp "eval:(v.data.byAgent.filter(b => b.key === '$A')[0] || {cost: -1}).cost")"
check "by sub-agent: the experts and the orchestrations' roles, each with its parent agent" 1 "$(jp 'eval:(v.data.bySubAgent.filter(b => (b.detail || "").startsWith("d7-smoke")).length >= 1 && v.data.bySubAgent.filter(b => (b.detail || "").startsWith("d7-smoke")).every(b => /^[0-9]+\/(Supervisor|Summarizer|Planner|Executor-[0-9]+|analyst|writer)$/.test(b.key) && ["d7-smoke-multi","d7-smoke-plan"].includes(b.detail)) ? 1 : 0)')"
check "by model: protocol + model name as the key" "openai/$LLM_MODEL" "$(jp 'eval:v.data.byModel.map(b => b.key).join(",")')"
check "  model name shown, protocol as the detail" "$LLM_MODEL|openai" "$(jp 'eval:[v.data.byModel[0].name, v.data.byModel[0].detail].join("|")')"
check "by tool: the calculator — no direct cost, no share" "util.calculate,null,null" "$(jp 'eval:v.data.byTool.filter(x => x.key === "util.calculate").map(b => [b.key, String(b.cost), String(b.percent)].join(",")).join(";")')"
ge "  context it added to the model" 1 "$(jp 'eval:v.data.byTool.filter(x => x.key === "util.calculate")[0].estTokens')"
printf '{"ruleName":"d7-smoke-agent-budget","scopeType":"AGENT","scopeId":%s,"periodType":"DAILY","limitAmount":100000}' "$A" | api POST /api/v1/budget/rules --data-binary @- >/dev/null
check "budget rule for agent A created" 0 "$(jp errCode)"
RULE_ID=$(jp data.id)
api GET /api/v1/budget/usage >/dev/null
near "budget usage = ledger sum for the agent since the period start (used to be: async tasks only, last model call only)" \
  "$(sql "SELECT COALESCE(ROUND(SUM(cost),4),0) FROM lumina_cost_span WHERE $T AND agent_id = $A AND cost_date >= '$TODAY'")" \
  "$(jp "eval:(v.data.filter(r => r.ruleId === $RULE_ID)[0] || {currentUsage: -1}).currentUsage")"
api GET "/api/v1/cost/spans?traceUuid=$TRACE_C" >/dev/null
check "spans of the multi-agent run: one per ledger row" "$(sql "SELECT COUNT(*) FROM lumina_cost_span WHERE trace_uuid = '$TRACE_C'")" "$(jp 'eval:v.data.length')"
check "  sub-agent rows carry the expert's name" "$SUB_C" "$(jp 'eval:v.data.filter(s => s.callerType === "SUB_AGENT" && s.callerName).length')"
check "  model rows carry the price snapshot and its source" 0 "$(jp 'eval:v.data.filter(s => s.spanType === "MODEL" && (s.inputPrice === null || s.outputPrice === null || !s.pricingSource)).length')"

cleanup
BASELINES_READY=""
echo "== 8. 清理回基线"
check "ledger rows" "$BEFORE_SPAN" "$(sql "SELECT COALESCE(MAX(id),0) FROM lumina_cost_span")"
check "model pricing rows" "$BEFORE_PRICING" "$(sql "SELECT COALESCE(MAX(id),0) FROM lumina_model_pricing")"
check "budget rules" "$BEFORE_RULE" "$(sql "SELECT COALESCE(MAX(id),0) FROM lumina_budget_rule")"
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
if [ -n "$APP_LOG" ]; then
  ge "ledger sync never failed during the run" 1 "$(grep -a -c "成本账本同步失败" "$APP_LOG" | awk '{ print ($1 == 0) ? 1 : 0 }')"
fi

finish
