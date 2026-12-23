#!/usr/bin/env bash
# 评测门禁 + 轨迹抽样评分（D3）冒烟：对一个运行中的真实进程走完整条链路（真实模型）
#   数据集创建 → 门禁 CRUD 与校验 → 检查 PASS（CI 触发）→ 检查 FAIL（通过率不足）
#   → 回归对比（数据集基线回退 / 显式基线 / 允许的回归用例数）→ CI 脚本退出码（0 / 1 / 2）
#   → 轨迹抽样 LLM 评审（去重跳过）→ 列表与及格筛选 → bad case 转数据集用例（重复转换冲突）→ 清理
#
# 前置：
#   - 单体进程（默认 http://127.0.0.1:8080）已启动，配置了可用的 LLM（本脚本会真实执行多次 Agent 与轨迹评审）
#   - node、curl、mysql 客户端；管理员账号 admin / admin123（ADMIN_USER / ADMIN_PASSWORD 覆盖）
#   - AGENT_ID 默认 1（通用助手，启用状态）
#   - 进程不需要开 LUMINA_TOOL_EXTERNAL_ASK（评测用例是纯文本问答，不调工具）
# 用法：bash scripts/eval/eval_gate_smoke.sh   （CLEANUP=0 保留现场）
set -u
BASE=${BASE:-http://127.0.0.1:8080}
ADMIN_USER=${ADMIN_USER:-admin}
ADMIN_PASSWORD=${ADMIN_PASSWORD:-admin123}
AGENT_ID=${AGENT_ID:-1}
MYSQL_BIN=${MYSQL_BIN:-"/c/Program Files/MySQL/MySQL Server 8.0/bin/mysql.exe"}
MYSQL_PASSWORD=${MYSQL_PASSWORD:-123456}
CLEANUP=${CLEANUP:-1}
STAMP=$(date +%s)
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
contains() { if printf '%s' "$3" | grep -q -- "$2"; then ok "$1"; else bad "$1: [$3] lacks [$2]"; fi; }
lacks() { if printf '%s' "$3" | grep -q -- "$2"; then bad "$1: [$3] contains [$2]"; else ok "$1"; fi; }
sql() { "$MYSQL_BIN" -uroot -p"$MYSQL_PASSWORD" -h127.0.0.1 lumina_dev --default-character-set=utf8mb4 -N -B -e "$1" 2>&1 | grep -v "Warning" | tr -d '\r'; }
call() { local token=$1 method=$2 path=$3; shift 3
  curl -s -o "$OUT" -w "%{http_code}" -X "$method" "$BASE$path" -H "Content-Type: application/json" \
    ${token:+-H "Authorization: Bearer $token"} "$@"; }
api() { call "$JWT" "$@"; }
finish() { echo; echo "passed: $pass, failed: $fail"; [ "$fail" = 0 ]; }
abort() { bad "$1"; finish; exit 1; }

create_dataset() { # $1=name $2=casesYaml → 打印 data.id
  node -e 'const [n,y]=process.argv.slice(1); process.stdout.write(JSON.stringify({name:n,description:"D3 smoke",casesYaml:y}))' "$1" "$2" \
    | api POST /api/v1/evaluations/datasets --data-binary @- >/dev/null
  jp data.id
}
gate_json() { # name datasetId agentId method threshold minPassRate maxRegressed baselineRunId enabled [description]
  node -e 'const [name,ds,ag,m,t,mp,mr,base,en,desc]=process.argv.slice(1); process.stdout.write(JSON.stringify({name,datasetId:+ds,agentId:+ag,scoringMethod:m,threshold:+t,minPassRate:+mp,maxRegressed:+mr,baselineRunId:base?+base:null,enabled:en==="true",description:desc||"smoke"}))' "$@"
}
create_gate() { # $1=json → 打印 data.id
  printf '%s' "$1" | api POST /api/v1/evaluations/gates --data-binary @- >/dev/null
  jp data.id
}
check_gate() { # $1=gateId [$2=source] → 打印 HTTP 状态码，响应体在 $OUT
  local path="/api/v1/evaluations/gates/$1/check"
  [ -n "${2:-}" ] && path="$path?source=$2"
  api POST "$path"
}

cleanup() {
  [ "${CLEANED:-0}" = "1" ] && return
  CLEANED=1
  [ "$CLEANUP" = "1" ] || { echo "  SKIP  CLEANUP=0，保留现场"; return; }
  sleep 1
  sql "DELETE FROM lumina_eval_gate_verdict WHERE id > ${BEFORE_VERDICT:-0};
       DELETE FROM lumina_eval_gate WHERE id > ${BEFORE_GATE:-0};
       DELETE FROM lumina_eval_trace_score WHERE id > ${BEFORE_SCORE:-0};
       DELETE FROM lumina_evaluation_run WHERE id > ${BEFORE_EVAL_RUN:-0};
       DELETE FROM lumina_evaluation_dataset WHERE id > ${BEFORE_DATASET:-0};
       DELETE FROM lumina_agent_trace WHERE trace_id > ${BEFORE_TRACE:-0};
       DELETE FROM lumina_agent_task WHERE id > ${BEFORE_TASK:-0};
       DELETE FROM lumina_session_event WHERE id > ${BEFORE_EVENT:-0};
       DELETE FROM lumina_session_run WHERE id > ${BEFORE_RUN:-0};
       DELETE FROM lumina_tool_usage WHERE id > ${BEFORE_USAGE:-0};
       DELETE FROM lumina_audit_log WHERE audit_id > ${BEFORE_AUDIT:-0};" >/dev/null 2>&1
}
trap cleanup EXIT

echo "== 1. 登录 + 基线"
BEFORE_AUDIT=$(sql "SELECT COALESCE(MAX(audit_id),0) FROM lumina_audit_log")
JWT=$(printf '{"username":"%s","password":"%s"}' "$ADMIN_USER" "$ADMIN_PASSWORD" | call "" POST /api/v1/base/auth/login --data-binary @- >/dev/null; jp data.token)
[ -n "$JWT" ] || { echo "login failed: $(raw | cut -c1-200)"; exit 1; }
ok "login ok"
BEFORE_GATE=$(sql "SELECT COALESCE(MAX(id),0) FROM lumina_eval_gate")
BEFORE_VERDICT=$(sql "SELECT COALESCE(MAX(id),0) FROM lumina_eval_gate_verdict")
BEFORE_SCORE=$(sql "SELECT COALESCE(MAX(id),0) FROM lumina_eval_trace_score")
BEFORE_DATASET=$(sql "SELECT COALESCE(MAX(id),0) FROM lumina_evaluation_dataset")
BEFORE_EVAL_RUN=$(sql "SELECT COALESCE(MAX(id),0) FROM lumina_evaluation_run")
BEFORE_TRACE=$(sql "SELECT COALESCE(MAX(trace_id),0) FROM lumina_agent_trace")
BEFORE_TASK=$(sql "SELECT COALESCE(MAX(id),0) FROM lumina_agent_task")
BEFORE_RUN=$(sql "SELECT COALESCE(MAX(id),0) FROM lumina_session_run")
BEFORE_EVENT=$(sql "SELECT COALESCE(MAX(id),0) FROM lumina_session_event")
BEFORE_USAGE=$(sql "SELECT COALESCE(MAX(id),0) FROM lumina_tool_usage")
check "V73 tables exist" 3 "$(sql "SELECT COUNT(*) FROM information_schema.TABLES WHERE TABLE_SCHEMA='lumina_dev' AND TABLE_NAME IN ('lumina_eval_gate','lumina_eval_gate_verdict','lumina_eval_trace_score')")"
check "V73 menu permission seeded" 1 "$(sql "SELECT COUNT(*) FROM lumina_permission WHERE permission_code = 'evaluation:gate' AND permission_type = 1 AND path = 'gate' AND deleted = 0")"
check "evaluation:gate granted to super admin" 1 "$(sql "SELECT COUNT(*) FROM lumina_role_permission rp JOIN lumina_permission p ON p.permission_id = rp.permission_id WHERE rp.role_id = 1 AND p.permission_code = 'evaluation:gate'")"
status=$(api GET /api/v1/base/menus)
check "GET /base/menus" 200 "$status"
check "  sidebar has the gate entry" true "$(jp 'eval:v.data.some(m => m.path === "/evaluation" && (m.children || []).some(c => c.path === "gate"))')"
status=$(call "" GET /api/v1/evaluations/gates)
check "gate list requires login" 401 "$status"

echo "== 2. 数据集与门禁 CRUD 校验"
PASS_YAML='cases:
  - id: smoke-pass-1
    input: "请原样输出这串字符，不要加任何其他内容：LUMINA-GATE-OK"
    expected: "LUMINA-GATE-OK"
    category: smoke
'
FAIL_YAML='cases:
  - id: smoke-fail-1
    input: "请原样输出这串字符，不要加任何其他内容：LUMINA-GATE-OK"
    expected: "IMPOSSIBLE-EXPECTED-XYZ-999"
    category: smoke
'
DS_A=$(create_dataset "smoke-gate-pass-$STAMP" "$PASS_YAML")
[ -n "$DS_A" ] || abort "create dataset A failed: $(raw | cut -c1-200)"
DS_B=$(create_dataset "smoke-gate-fail-$STAMP" "$FAIL_YAML")
[ -n "$DS_B" ] || abort "create dataset B failed: $(raw | cut -c1-200)"
ok "datasets created: A=$DS_A B=$DS_B"

status=$(printf '{"name":"坏打分","datasetId":%s,"agentId":%s,"scoringMethod":"NOPE","minPassRate":0.8}' "$DS_A" "$AGENT_ID" | api POST /api/v1/evaluations/gates --data-binary @-)
check "unknown scoring method rejected" 400 "$(jp code)"
contains "  message names the supported methods" "不支持的打分方式" "$(jp msg)"
status=$(printf '{"name":"坏数据集","datasetId":99999999,"agentId":%s,"scoringMethod":"CONTAINS","minPassRate":0.8}' "$AGENT_ID" | api POST /api/v1/evaluations/gates --data-binary @-)
check "missing dataset rejected" 404 "$(jp code)"
status=$(printf '{"name":"","datasetId":%s,"agentId":%s,"scoringMethod":"CONTAINS","minPassRate":0.8}' "$DS_A" "$AGENT_ID" | api POST /api/v1/evaluations/gates --data-binary @-)
check "blank name rejected" 400 "$(jp code)"
status=$(printf '{"name":"坏基线","datasetId":%s,"agentId":%s,"scoringMethod":"CONTAINS","minPassRate":0.8,"baselineRunId":99999999}' "$DS_A" "$AGENT_ID" | api POST /api/v1/evaluations/gates --data-binary @-)
check "missing baseline run rejected" 400 "$(jp code)"
contains "  message names the baseline" "基线 run 不存在" "$(jp msg)"

G1=$(create_gate "$(gate_json "门禁-通过-$STAMP" "$DS_A" "$AGENT_ID" CONTAINS 0.7 0.9 0 '' true 'smoke initial')")
[ -n "$G1" ] || abort "create gate G1 failed: $(raw | cut -c1-200)"
ok "gate G1 created: $G1"
status=$(api GET /api/v1/evaluations/gates)
check "GET /gates" 200 "$status"
check "  lists G1 with dataset name" "门禁-通过-$STAMP|smoke-gate-pass-$STAMP" "$(jp "eval:(() => { const g = v.data.find(x => x.id === $G1); return g ? g.name + '|' + g.datasetName : '' })()")"
status=$(printf '%s' "$(gate_json "门禁-通过-$STAMP" "$DS_A" "$AGENT_ID" CONTAINS 0.7 0.9 0 '' true 'smoke updated')" | api PUT "/api/v1/evaluations/gates/$G1" --data-binary @-)
check "PUT /gates/$G1" 200 "$status"
check "  description updated" "smoke updated" "$(jp data.description)"
status=$(api DELETE "/api/v1/evaluations/gates/99999999")
check "DELETE missing gate" 404 "$(jp code)"

G_OFF=$(create_gate "$(gate_json "门禁-停用-$STAMP" "$DS_A" "$AGENT_ID" CONTAINS 0.7 0.9 0 '' false 'disabled')")
[ -n "$G_OFF" ] || abort "create disabled gate failed: $(raw | cut -c1-200)"
status=$(check_gate "$G_OFF")
check "checking a disabled gate is a conflict" 409 "$(jp code)"
contains "  message says the gate is disabled" "门禁未启用" "$(jp msg)"

echo "== 3. 检查 PASS（数据集 A，CI 触发）"
status=$(check_gate "$G1" CI)
check "POST /gates/$G1/check?source=CI" 200 "$status"
check "  verdict PASS" PASS "$(jp data.verdict)"
check "  passRate is 1" true "$(jp 'eval:Number(v.data.passRate) === 1')"
check "  passed 1/1" "1|1" "$(jp 'eval:v.data.passedCases + "|" + v.data.totalCases')"
check "  no baseline -> no regression" "0|" "$(jp 'eval:v.data.regressedCases + "|" + (v.data.baselineRunId ?? "")')"
check "  trigger source CI" CI "$(jp data.triggerSource)"
contains "  reason states the pass rate meets the gate" "门禁要求" "$(jp 'eval:v.data.reasons.join("|")')"
contains "  reason notes no baseline" "无基线" "$(jp 'eval:v.data.reasons.join("|")')"
RUN_PASS=$(jp data.runId)
[ -n "$RUN_PASS" ] && ok "  evaluation run created: #$RUN_PASS" || bad "no runId in verdict"
check "  verdict persisted" "PASS|CI|0|1" "$(sql "SELECT CONCAT_WS('|', verdict, trigger_source, regressed_cases, passed_cases) FROM lumina_eval_gate_verdict WHERE id > $BEFORE_VERDICT AND gate_id = $G1")"
status=$(api GET "/api/v1/evaluations/gates/$G1/verdicts?pageNum=1&pageSize=10")
check "GET /gates/$G1/verdicts" 200 "$status"
check "  history has one PASS row with reasons" "1|PASS|$RUN_PASS" "$(jp 'eval:v.data.total + "|" + v.data.list[0].verdict + "|" + v.data.list[0].runId')"
ge "  reasons is a non-empty array" 1 "$(jp 'eval:v.data.list[0].reasons.length')"

echo "== 4. 检查 FAIL（数据集 B，通过率不足）"
G2=$(create_gate "$(gate_json "门禁-失败-$STAMP" "$DS_B" "$AGENT_ID" CONTAINS 0.7 0.8 0 '' true 'fail gate')")
[ -n "$G2" ] || abort "create gate G2 failed: $(raw | cut -c1-200)"
status=$(check_gate "$G2")
check "POST /gates/$G2/check" 200 "$status"
check "  verdict FAIL" FAIL "$(jp data.verdict)"
check "  passRate is 0" true "$(jp 'eval:Number(v.data.passRate) === 0')"
check "  passed 0/1" "0|1" "$(jp 'eval:v.data.passedCases + "|" + v.data.totalCases')"
check "  default trigger source MANUAL" MANUAL "$(jp data.triggerSource)"
contains "  reason states the pass rate is below the gate" "低于门禁要求" "$(jp 'eval:v.data.reasons.join("|")')"
check "  verdict persisted" "FAIL|0" "$(sql "SELECT CONCAT_WS('|', verdict, passed_cases) FROM lumina_eval_gate_verdict WHERE id > $BEFORE_VERDICT AND gate_id = $G2")"

echo "== 5. 回归对比（数据集基线回退 / 显式基线 / 允许值）"
sql "INSERT INTO lumina_evaluation_run
  (dataset_id, dataset_name, agent_id, agent_type, scoring_method, threshold_value, total_cases, passed_cases, pass_rate, avg_score, status, results_json, is_baseline, tenant_id, create_by)
VALUES ($DS_B, 'smoke-gate-fail-$STAMP', $AGENT_ID, 'assistant', 'CONTAINS', 0.70, 1, 1, 1.00, 1.0000, 'COMPLETED', '[]', 1, 0, 1)" >/dev/null
BASELINE=$(sql "SELECT COALESCE(MAX(id),0) FROM lumina_evaluation_run WHERE dataset_id = $DS_B AND is_baseline = 1")
[ -n "$BASELINE" ] && [ "$BASELINE" != "0" ] && ok "baseline run inserted: #$BASELINE" || abort "insert baseline run failed"

G3=$(create_gate "$(gate_json "门禁-回归-$STAMP" "$DS_B" "$AGENT_ID" CONTAINS 0.7 0 0 '' true 'regression gate')")
[ -n "$G3" ] || abort "create gate G3 failed: $(raw | cut -c1-200)"
status=$(check_gate "$G3")
check "POST /gates/$G3/check (regressed > 0)" 200 "$status"
check "  verdict FAIL" FAIL "$(jp data.verdict)"
check "  falls back to the dataset baseline" "$BASELINE" "$(jp data.baselineRunId)"
check "  regressed cases = 1" 1 "$(jp data.regressedCases)"
contains "  reason states the regression and baseline" "回归用例 1 个.*基线 run #$BASELINE" "$(jp 'eval:v.data.reasons.join("|")')"
lacks "  pass-rate reason is absent (minPassRate 0)" "低于门禁要求" "$(jp 'eval:v.data.reasons.join("|")')"

status=$(printf '%s' "$(gate_json "门禁-回归-$STAMP" "$DS_B" "$AGENT_ID" CONTAINS 0.7 0 1 '' true 'allow one regression')" | api PUT "/api/v1/evaluations/gates/$G3" --data-binary @-)
check "PUT /gates/$G3 (maxRegressed 1)" 200 "$status"
status=$(check_gate "$G3")
check "POST /gates/$G3/check (regressed within allowance)" 200 "$status"
check "  verdict PASS" PASS "$(jp data.verdict)"
check "  regressed cases = 1" 1 "$(jp data.regressedCases)"
check "  still compares against the baseline" "$BASELINE" "$(jp data.baselineRunId)"
contains "  reason shows regressed <= allowed" "回归用例 1 ≤ 1" "$(jp 'eval:v.data.reasons.join("|")')"

G4=$(create_gate "$(gate_json "门禁-显式基线-$STAMP" "$DS_B" "$AGENT_ID" CONTAINS 0.7 0 0 "$BASELINE" true 'explicit baseline')")
[ -n "$G4" ] || abort "create gate G4 failed: $(raw | cut -c1-200)"
status=$(check_gate "$G4")
check "POST /gates/$G4/check (explicit baseline)" 200 "$status"
check "  verdict FAIL with the explicit baseline" "FAIL|$BASELINE" "$(jp 'eval:v.data.verdict + "|" + v.data.baselineRunId')"

echo "== 6. CI 脚本退出码"
OUT_CI="$WORK/ci.out"
GATE_ID=$G1 BASE=$BASE bash scripts/eval/eval_gate.sh >"$OUT_CI" 2>&1; code=$?
check "eval_gate.sh PASS gate exits 0" 0 "$code"
contains "  prints the PASS verdict" "PASS" "$(cat "$OUT_CI")"
GATE_ID=$G2 BASE=$BASE bash scripts/eval/eval_gate.sh >"$OUT_CI" 2>&1; code=$?
check "eval_gate.sh FAIL gate exits 1" 1 "$code"
contains "  prints the FAIL verdict and reason" "FAIL" "$(cat "$OUT_CI")"
contains "  prints the pass-rate reason" "低于门禁要求" "$(cat "$OUT_CI")"
GATE_ID=99999999 BASE=$BASE bash scripts/eval/eval_gate.sh >"$OUT_CI" 2>&1; code=$?
check "eval_gate.sh missing gate exits 2" 2 "$code"
contains "  prints the error" "检查调用失败" "$(cat "$OUT_CI")"

echo "== 7. 轨迹抽样评分"
status=$(printf '{"agentId":%s,"limit":1}' "$AGENT_ID" | api POST /api/v1/evaluations/trace-scores/sample --data-binary @-)
check "POST /trace-scores/sample" 200 "$status"
check "  sampled 1 trace" 1 "$(jp data.sampled)"
check "  scores has one row" 1 "$(jp 'eval:v.data.scores.length')"
SCORE_ID=$(jp 'eval:v.data.scores[0].id')
TRACE_UUID=$(jp 'eval:v.data.scores[0].traceUuid')
SCORE_VAL=$(jp 'eval:v.data.scores[0].score')
SCORE_PASSED=$(jp 'eval:v.data.scores[0].passed')
[ -n "$SCORE_ID" ] && [ -n "$TRACE_UUID" ] || abort "sample returned no score row: $(raw | cut -c1-200)"
ok "  scored trace ${TRACE_UUID:0:8}: score=$SCORE_VAL passed=$SCORE_PASSED"
check "  score is within 0..1" true "$(jp 'eval:Number(v.data.scores[0].score) >= 0 && Number(v.data.scores[0].score) <= 1')"
check "  reason is present" true "$(jp 'eval:!!v.data.scores[0].reason')"
check "  row persisted with tenant 0" "0|$TRACE_UUID" "$(sql "SELECT CONCAT_WS('|', tenant_id, trace_uuid) FROM lumina_eval_trace_score WHERE id = $SCORE_ID")"
status=$(api GET "/api/v1/evaluations/trace-scores?agentId=$AGENT_ID&pageNum=1&pageSize=10")
check "GET /trace-scores" 200 "$status"
ge "  lists the new score" 1 "$(jp 'eval:v.data.list.filter(x => x.id === '"$SCORE_ID"').length')"
if [ "$SCORE_PASSED" = "true" ]; then FILTER=true; else FILTER=false; fi
status=$(api GET "/api/v1/evaluations/trace-scores?agentId=$AGENT_ID&passed=$FILTER&pageNum=1&pageSize=10")
check "GET /trace-scores?passed=$FILTER" 200 "$status"
ge "  filter returns matching rows" 1 "$(jp 'eval:v.data.list.filter(x => x.passed === '"$FILTER"').length')"

status=$(printf '{"agentId":%s,"limit":1}' "$AGENT_ID" | api POST /api/v1/evaluations/trace-scores/sample --data-binary @-)
check "second sample" 200 "$status"
ge "second sample skips the already scored trace" 1 "$(jp data.skipped)"
status=$(printf '{"agentId":%s,"limit":51}' "$AGENT_ID" | api POST /api/v1/evaluations/trace-scores/sample --data-binary @-)
check "sample limit above 50 rejected" 400 "$(jp code)"

echo "== 8. bad case 转数据集用例"
status=$(node -e 'const [ds,exp,cat]=process.argv.slice(1); process.stdout.write(JSON.stringify({datasetId:+ds,expected:exp,category:cat}))' "$DS_A" "LUMINA-GATE-OK" "bad_case" \
  | api POST "/api/v1/evaluations/trace-scores/$SCORE_ID/to-dataset" --data-binary @-)
check "POST /trace-scores/$SCORE_ID/to-dataset" 200 "$status"
CASE_ID=$(jp data.caseId)
check "  case id is trace-<8hex>" "trace-${TRACE_UUID:0:8}" "$CASE_ID"
check "  dataset now has 2 cases" 2 "$(jp data.caseCount)"
status=$(node -e 'const [ds,exp,cat]=process.argv.slice(1); process.stdout.write(JSON.stringify({datasetId:+ds,expected:exp,category:cat}))' "$DS_A" "LUMINA-GATE-OK" "bad_case" \
  | api POST "/api/v1/evaluations/trace-scores/$SCORE_ID/to-dataset" --data-binary @-)
check "converting the same sample again is a conflict" 409 "$(jp code)"
contains "  message names the case" "已经转成过数据集用例" "$(jp msg)"
status=$(printf '{"datasetId":%s,"expected":""}' "$DS_A" | api POST "/api/v1/evaluations/trace-scores/$SCORE_ID/to-dataset" --data-binary @-)
check "blank expected rejected" 400 "$(jp code)"
status=$(api GET "/api/v1/evaluations/datasets/$DS_A")
check "GET /datasets/$DS_A" 200 "$status"
check "  dataset has 2 cases and the appended one" "2|$CASE_ID|LUMINA-GATE-OK|bad_case|trace_score|$TRACE_UUID" \
  "$(jp 'eval:(() => { const c = v.data.cases.find(x => x.id === "'"$CASE_ID"'"); return v.data.cases.length + "|" + (c ? [c.id, c.expected, c.category, c.tags && c.tags.source, c.tags && c.tags.traceUuid].join("|") : "") })()')"
check "  case_count updated in DB" 2 "$(sql "SELECT case_count FROM lumina_evaluation_dataset WHERE id = $DS_A")"

echo "== 9. 清理"
cleanup
LEFT=$(sql "SELECT (SELECT COUNT(*) FROM lumina_eval_gate WHERE id > $BEFORE_GATE)
  + (SELECT COUNT(*) FROM lumina_eval_gate_verdict WHERE id > $BEFORE_VERDICT)
  + (SELECT COUNT(*) FROM lumina_eval_trace_score WHERE id > $BEFORE_SCORE)
  + (SELECT COUNT(*) FROM lumina_evaluation_run WHERE id > $BEFORE_EVAL_RUN)
  + (SELECT COUNT(*) FROM lumina_evaluation_dataset WHERE id > $BEFORE_DATASET)
  + (SELECT COUNT(*) FROM lumina_agent_trace WHERE trace_id > $BEFORE_TRACE)")
check "cleanup back to baseline" 0 "$LEFT"
finish
