#!/usr/bin/env bash
# M3X-SCAN: NAS ledger health and patrol guard smoke.
set -euo pipefail

BASE_URL="${BASE_URL:-http://127.0.0.1:8080}"
ADMIN_USER="${ADMIN_USER:-admin}"
ADMIN_PASSWORD="${ADMIN_PASSWORD:-123456}"

PASS=0
FAIL=0
TOKEN=""

pass() {
  PASS=$((PASS + 1))
  printf '  [PASS] %s\n' "$1"
}

fail() {
  FAIL=$((FAIL + 1))
  printf '  [FAIL] %s\n' "$1" >&2
}

json_expr() {
  local response="$1"
  local expr="$2"
  RESPONSE="${response}" EXPR="${expr}" python3 - <<'PY'
import json
import os

data = json.loads(os.environ["RESPONSE"])
scope = {
    "__builtins__": {},
    "data": data,
    "len": len,
    "all": all,
    "any": any,
    "bool": bool,
    "float": float,
    "int": int,
    "isinstance": isinstance,
    "str": str,
}
value = eval(os.environ["EXPR"], scope, scope)
if value is None:
    print("")
elif isinstance(value, bool):
    print("true" if value else "false")
else:
    print(value)
PY
}

assert_ok() {
  local response="$1"
  RESPONSE="${response}" python3 - <<'PY'
import json
import os

data = json.loads(os.environ["RESPONSE"])
assert data.get("code") == "OK", data
assert data.get("traceId"), data
PY
}

assert_no_forbidden() {
  local label="$1"
  local payload="$2"
  LABEL="${label}" PAYLOAD="${payload}" python3 - <<'PY'
import os
import re

label = os.environ["LABEL"]
payload = os.environ["PAYLOAD"]
patterns = [
    r"/Volumes(?:/|$)",
    r"/Users(?:/|$)",
    r"/private(?:/|$)",
    r"smb://",
    r"nas://",
    r"storage_path",
    r"storage_uri",
    r"storagePath",
    r"storageUri",
    r"object_key",
    r"objectKey",
    r'"bucket"\s*:',
    r"\bbucket\b",
    r"raw db row",
    r"raw row",
    r"\bselect\s+.+\s+from\b",
    r"\binsert\s+into\b",
    r"\bupdate\s+.+\s+set\b",
    r"\bdelete\s+from\b",
    r"secret",
    r"password",
    r"access[_-]?key",
]
for pattern in patterns:
    if re.search(pattern, payload, re.IGNORECASE | re.DOTALL):
        raise SystemExit(f"{label} leaked forbidden pattern: {pattern}")
PY
}

login() {
  local response
  response="$(curl -sS --connect-timeout 3 --max-time 30 -X POST "${BASE_URL}/api/core/auth/login" \
    -H 'Content-Type: application/json' \
    -d "{\"username\":\"${ADMIN_USER}\",\"password\":\"${ADMIN_PASSWORD}\"}")"
  assert_ok "${response}"
  TOKEN="$(json_expr "${response}" "data['data']['accessToken']")"
  pass "超级管理员登录成功"
}

api_get() {
  local url="$1"
  curl -sS --connect-timeout 3 --max-time 60 -X GET "${BASE_URL}${url}" \
    -H "Authorization: Bearer ${TOKEN}"
}

login

health_response="$(api_get "/api/data-steward/nas-ledger/health")"
if assert_ok "${health_response}"; then
  pass "NAS 台账健康接口返回统一响应"
else
  fail "NAS 台账健康接口不可用"
fi

if [[ "$(json_expr "${health_response}" "data['data']['status'] in ['OK', 'DEGRADED', 'MOUNT_UNAVAILABLE']")" == "true" ]]; then
  pass "NAS 台账健康状态为业务枚举"
else
  fail "NAS 台账健康状态不是预期枚举"
fi

if [[ "$(json_expr "${health_response}" "isinstance(data['data']['enabledMappingCount'], int) and isinstance(data['data']['reachableMappingCount'], int) and isinstance(data['data']['unreachableMappingCount'], int)")" == "true" ]]; then
  pass "NAS 映射可达/不可达计数完整"
else
  fail "NAS 映射可达/不可达计数缺失"
fi

if [[ "$(json_expr "${health_response}" "len(data['data'].get('projects') or []) > 0")" == "true" ]]; then
  pass "NAS 台账健康返回项目级摘要"
else
  fail "NAS 台账健康缺少项目级摘要"
fi

if assert_no_forbidden "nas ledger health" "${health_response}"; then
  pass "NAS 台账健康响应未泄露底层路径或密钥"
else
  fail "NAS 台账健康响应泄露禁出字段"
fi

queue_response="$(api_get "/api/data-steward/storage-objectification-queue/overview")"
assert_ok "${queue_response}"
if assert_no_forbidden "objectification queue overview" "${queue_response}"; then
  pass "对象化队列响应未泄露底层路径或密钥"
else
  fail "对象化队列响应泄露禁出字段"
fi

printf '\nM3X-SCAN RESULT: PASS=%s FAIL=%s\n' "${PASS}" "${FAIL}"
if [[ "${FAIL}" -ne 0 ]]; then
  exit 1
fi
