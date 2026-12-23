#!/usr/bin/env bash
# 评测门禁 CI 脚本（D3）：调用运行中的 Lumina 检查一个门禁，按结论决定退出码
#   0 = PASS（通过率达标，且回归用例数未超过允许值）
#   1 = FAIL（通过率低于门禁要求，或回归用例超过允许值）
#   2 = 调用失败（缺少参数 / 登录失败 / HTTP 错误 / 响应不符合预期）
#
# 用法：
#   GATE_ID=3 bash scripts/eval/eval_gate.sh
#   bash scripts/eval/eval_gate.sh 3
#
# 环境变量：
#   BASE            单体 / 网关地址（默认 http://127.0.0.1:8080）
#   GATE_ID         门禁 ID（或作为第一个参数传入）
#   ADMIN_USER      CI 账号（默认 admin）
#   ADMIN_PASSWORD  CI 密码（默认 admin123）
#   TOKEN           已登录的 JWT；提供后跳过登录
#   SOURCE          落库的触发方式（默认 CI）
#
# CI 用法（GitLab CI / GitHub Actions 示例）：
#   before_script / step: bash scripts/eval/eval_gate.sh "$LUMINA_GATE_ID"
#   退出码非 0 即阻断发布；结论与原因同时落在「评测门禁 → 历史结论」里可回看
set -u
BASE=${BASE:-http://127.0.0.1:8080}
GATE_ID=${GATE_ID:-${1:-}}
ADMIN_USER=${ADMIN_USER:-admin}
ADMIN_PASSWORD=${ADMIN_PASSWORD:-admin123}
SOURCE=${SOURCE:-CI}

if [ -z "$GATE_ID" ]; then
  echo "用法: GATE_ID=<门禁ID> bash scripts/eval/eval_gate.sh（或 bash scripts/eval/eval_gate.sh <门禁ID>）" >&2
  exit 2
fi
command -v curl >/dev/null 2>&1 || { echo "需要 curl" >&2; exit 2; }
command -v node >/dev/null 2>&1 || { echo "需要 node（解析 JSON）" >&2; exit 2; }

WORK=$(mktemp -d)
trap 'rm -rf "$WORK"' EXIT
OUT="$WORK/out.json"

cat > "$WORK/jp.js" <<'EOF'
let d = '';
process.stdin.on('data', c => d += c).on('end', () => {
  let v;
  try { v = JSON.parse(d); } catch (e) { console.log(''); return; }
  for (const k of process.argv[2].split('.')) {
    if (k === '') continue;
    if (v == null) break;
    v = v[k];
  }
  console.log(v === undefined || v === null ? '' : (typeof v === 'object' ? JSON.stringify(v) : v));
});
EOF
jp() { node "$WORK/jp.js" "$1" < "$OUT"; }

if [ -z "${TOKEN:-}" ]; then
  code=$(printf '{"username":"%s","password":"%s"}' "$ADMIN_USER" "$ADMIN_PASSWORD" \
    | curl -s -o "$OUT" -w "%{http_code}" -X POST "$BASE/api/v1/base/auth/login" \
      -H "Content-Type: application/json" --data-binary @-)
  if [ "$code" != "200" ]; then
    echo "登录失败（HTTP $code）：$(head -c 200 "$OUT")" >&2
    exit 2
  fi
  TOKEN=$(jp data.token)
  if [ -z "$TOKEN" ]; then
    echo "登录响应里没有 token：$(head -c 200 "$OUT")" >&2
    exit 2
  fi
fi

code=$(curl -s -o "$OUT" -w "%{http_code}" -X POST \
  "$BASE/api/v1/evaluations/gates/$GATE_ID/check?source=$SOURCE" \
  -H "Authorization: Bearer $TOKEN" -H "Content-Type: application/json")
body_code=$(jp code)
# 业务错误（门禁不存在 / 未启用 / 校验失败）按统一响应体回 HTTP 200 + code != 200
if [ "$code" != "200" ] || [ "$body_code" != "200" ]; then
  msg=$(jp msg)
  echo "门禁 #$GATE_ID 检查调用失败（HTTP $code / code ${body_code:-?}）：${msg:-$(head -c 200 "$OUT")}" >&2
  exit 2
fi

verdict=$(jp data.verdict)
if [ "$verdict" != "PASS" ] && [ "$verdict" != "FAIL" ]; then
  echo "门禁 #$GATE_ID 响应里没有 PASS / FAIL 结论：$(head -c 200 "$OUT")" >&2
  exit 2
fi

node - "$OUT" <<'EOF'
const v = JSON.parse(require('fs').readFileSync(process.argv[2], 'utf8')).data;
const pct = x => (Number(x || 0) * 100).toFixed(1) + '%';
console.log(`门禁 #${v.gateId} ${v.gateName || ''} 检查结果：${v.verdict}`);
console.log(`  通过率：${pct(v.passRate)}（${v.passedCases}/${v.totalCases}）  平均分：${Number(v.avgScore || 0).toFixed(4)}`);
console.log(`  回归用例：${v.regressedCases}  评测 Run：#${v.runId ?? '-'}  基线 Run：${v.baselineRunId ? '#' + v.baselineRunId : '无'}`);
for (const r of v.reasons || []) console.log(`  - ${r}`);
EOF

[ "$verdict" = "PASS" ] && exit 0
exit 1
