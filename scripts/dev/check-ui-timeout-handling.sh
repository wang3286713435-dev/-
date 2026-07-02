#!/usr/bin/env bash
# UI timeout contract: slow governance requests should not surface raw Axios timeout text.
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
HTTP_FILE="${ROOT_DIR}/frontend/src/app/http.ts"
DATA_STEWARD_API="${ROOT_DIR}/frontend/src/modules/data-steward/api/dataSteward.ts"

PASS=0
FAIL=0

pass() {
  PASS=$((PASS + 1))
  printf '  [PASS] %s\n' "$1"
}

fail() {
  FAIL=$((FAIL + 1))
  printf '  [FAIL] %s\n' "$1" >&2
}

assert_contains() {
  local file="$1"
  local pattern="$2"
  local label="$3"
  if rg -q "${pattern}" "${file}"; then
    pass "${label}"
  else
    fail "${label}"
  fi
}

echo "[UI-TIMEOUT] Checking timeout handling contract"

assert_contains "${HTTP_FILE}" "REQUEST_TIMEOUT_MESSAGE" "全局请求层定义业务化超时提示"
assert_contains "${HTTP_FILE}" "ECONNABORTED" "全局请求层识别 Axios timeout code"
assert_contains "${HTTP_FILE}" "timeout\\|exceeded" "全局请求层识别原始 timeout 文案"

if rg -q "data\\?\\.message \\?\\? error\\.message" "${HTTP_FILE}"; then
  fail "全局请求层仍可能直接透传原始 error.message"
else
  pass "全局请求层不再直接透传原始 timeout error.message"
fi

assert_contains "${DATA_STEWARD_API}" "OBJECTIFICATION_READ_TIMEOUT_MS = 45_000" "对象化只读接口使用专用等待时间"
assert_contains "${DATA_STEWARD_API}" "OBJECTIFICATION_WRITE_TIMEOUT_MS = 120_000" "对象化控制接口使用专用等待时间"

read_timeout_uses="$(rg -o "objectificationReadRequest" "${DATA_STEWARD_API}" | wc -l | tr -d ' ')"
write_timeout_uses="$(rg -o "objectificationWriteRequest" "${DATA_STEWARD_API}" | wc -l | tr -d ' ')"

if (( read_timeout_uses >= 10 )); then
  pass "对象化只读接口已覆盖 ${read_timeout_uses} 处"
else
  fail "对象化只读接口覆盖不足：${read_timeout_uses} 处"
fi

if (( write_timeout_uses >= 15 )); then
  pass "对象化控制接口已覆盖 ${write_timeout_uses} 处"
else
  fail "对象化控制接口覆盖不足：${write_timeout_uses} 处"
fi

printf '[UI-TIMEOUT] PASS=%s FAIL=%s\n' "${PASS}" "${FAIL}"
if (( FAIL > 0 )); then
  exit 1
fi
