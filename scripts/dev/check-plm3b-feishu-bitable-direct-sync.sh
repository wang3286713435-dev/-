#!/usr/bin/env bash
# PLM-3B Feishu Bitable direct sync boundary check.
set -euo pipefail

BASE_URL="${BASE_URL:-http://127.0.0.1:8080}"
ADMIN_USER="${ADMIN_USER:-admin}"
ADMIN_PASSWORD="${ADMIN_PASSWORD:-123456}"
DB_CONTAINER="${DB_CONTAINER:-delivery-mysql}"
DB_NAME="${DB_NAME:-delivery_platform}"
DB_USER="${DB_USER:-root}"
DB_PASSWORD="${DB_PASSWORD:-root123}"
FEISHU_LIVE_SYNC_CHECK="${FEISHU_LIVE_SYNC_CHECK:-false}"
RUN_ID="$(date +%s)-$RANDOM"
ORDINARY_USER="feishu.api.viewer.${RUN_ID}"
TEST_PASSWORD="FeishuApi@123"

PASS=0
FAIL=0
ADMIN_TOKEN=""
ORDINARY_TOKEN=""

pass() {
  PASS=$((PASS + 1))
  printf '  [PASS] %s\n' "$1"
}

fail() {
  FAIL=$((FAIL + 1))
  printf '  [FAIL] %s\n' "$1" >&2
}

mysql_exec() {
  docker exec "${DB_CONTAINER}" mysql --default-character-set=utf8mb4 -u"${DB_USER}" -p"${DB_PASSWORD}" "${DB_NAME}" -N -B -e "$1"
}

get_json() {
  local token="$1"
  local path="$2"
  curl -sS "${BASE_URL}${path}" \
    ${token:+-H "Authorization: Bearer ${token}"}
}

post_json() {
  local token="$1"
  local path="$2"
  local payload="$3"
  curl -sS -X POST "${BASE_URL}${path}" \
    -H "Content-Type: application/json" \
    ${token:+-H "Authorization: Bearer ${token}"} \
    -d "${payload}"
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
    "next": next,
    "str": str,
    "int": int,
    "float": float,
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

assert_not_ok() {
  local response="$1"
  RESPONSE="${response}" python3 - <<'PY'
import json
import os
data = json.loads(os.environ["RESPONSE"])
assert data.get("code") != "OK", data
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
    r"smb://",
    r"nas://",
    r"storage_path",
    r"storage_uri",
    r"storagePath",
    r"storageUri",
    r"object_key",
    r"objectKey",
    r'"bucket"\s*:',
    r"\bSQL\b",
    r"raw row",
    r"tenant_access_token",
    r"app_secret",
    r"access_token",
    r"Authorization",
    r"Bearer ",
    r"token",
    r"secret",
    r"password",
]
hits = [pattern for pattern in patterns if re.search(pattern, payload, re.IGNORECASE)]
assert not hits, f"{label} leaked forbidden fields: {hits}\n{payload}"
PY
}

cleanup() {
  mysql_exec "UPDATE core_users SET deleted=1, status='DISABLED' WHERE username='${ORDINARY_USER}';" >/dev/null 2>&1 || true
}
trap cleanup EXIT

echo "--- 1. Login super administrator ---"
login_response="$(post_json "" "/api/core/auth/login" "{\"username\":\"${ADMIN_USER}\",\"password\":\"${ADMIN_PASSWORD}\"}")"
if assert_ok "${login_response}"; then
  ADMIN_TOKEN="$(json_expr "${login_response}" "data['data']['accessToken']")"
  pass "超级管理员登录成功"
else
  fail "超级管理员登录失败"
fi

echo ""
echo "--- 2. Health is sanitized and does not expose secrets ---"
health_response="$(get_json "${ADMIN_TOKEN}" "/api/data-steward/projects/business-profiles/feishu-sync/health")"
if assert_ok "${health_response}" && assert_no_forbidden "feishu sync health" "${health_response}"; then
  configured="$(json_expr "${health_response}" "data['data']['configured']")"
  status="$(json_expr "${health_response}" "data['data']['status']")"
  [[ -n "${status}" ]] && pass "飞书直读健康状态可查询且已脱敏：${status}" || fail "飞书健康状态缺失"
else
  configured="false"
  fail "飞书直读健康检查失败"
fi

echo ""
echo "--- 3. Not-confirmed apply is rejected before reading Feishu ---"
not_confirmed_response="$(post_json "${ADMIN_TOKEN}" "/api/data-steward/projects/business-profiles/feishu-sync/apply" '{"maxRecords":1,"confirmed":false}')"
if assert_not_ok "${not_confirmed_response}" && assert_no_forbidden "feishu not confirmed" "${not_confirmed_response}"; then
  pass "未确认时不会读取或写入飞书同步"
else
  fail "未确认写入没有被拒绝"
fi

echo ""
echo "--- 4. Preview behavior is safe in non-live checks ---"
if [[ "${configured}" == "true" ]]; then
  if [[ "${FEISHU_LIVE_SYNC_CHECK}" == "true" ]]; then
    preview_response="$(post_json "${ADMIN_TOKEN}" "/api/data-steward/projects/business-profiles/feishu-sync/preview" '{"maxRecords":1}')"
    if assert_ok "${preview_response}" && assert_no_forbidden "feishu live preview" "${preview_response}"; then
      pass "飞书已配置时可执行 live 预览"
    else
      fail "飞书 live 预览失败"
    fi
  else
    pass "飞书已配置；默认跳过 live 读取，避免测试误打真实外部 API"
  fi
else
  preview_response="$(post_json "${ADMIN_TOKEN}" "/api/data-steward/projects/business-profiles/feishu-sync/preview" '{"maxRecords":1}')"
  if assert_not_ok "${preview_response}" && assert_no_forbidden "feishu not configured preview" "${preview_response}"; then
    code="$(json_expr "${preview_response}" "data.get('code')")"
    [[ "${code}" == "FEISHU_BITABLE_NOT_CONFIGURED" ]] && pass "未配置飞书时返回业务化不可用，不 500" || fail "未配置飞书错误码不符合预期：${code}"
  else
    fail "未配置飞书时预览没有安全失败"
  fi
fi

echo ""
echo "--- 5. Ordinary user cannot inspect or trigger Feishu sync ---"
mysql_exec "INSERT INTO core_users (username, password_hash, display_name, status)
VALUES ('${ORDINARY_USER}', '{noop}${TEST_PASSWORD}', '飞书直读普通用户', 'ACTIVE')
ON DUPLICATE KEY UPDATE password_hash=VALUES(password_hash), status='ACTIVE', deleted=0;" >/dev/null
ordinary_login="$(post_json "" "/api/core/auth/login" "{\"username\":\"${ORDINARY_USER}\",\"password\":\"${TEST_PASSWORD}\"}")"
if assert_ok "${ordinary_login}"; then
  ORDINARY_TOKEN="$(json_expr "${ordinary_login}" "data['data']['accessToken']")"
  pass "普通用户登录成功"
else
  fail "普通用户登录失败"
fi

ordinary_health="$(get_json "${ORDINARY_TOKEN}" "/api/data-steward/projects/business-profiles/feishu-sync/health")"
ordinary_preview="$(post_json "${ORDINARY_TOKEN}" "/api/data-steward/projects/business-profiles/feishu-sync/preview" '{"maxRecords":1}')"
ordinary_apply="$(post_json "${ORDINARY_TOKEN}" "/api/data-steward/projects/business-profiles/feishu-sync/apply" '{"maxRecords":1,"confirmed":true}')"
if assert_not_ok "${ordinary_health}" && assert_not_ok "${ordinary_preview}" && assert_not_ok "${ordinary_apply}"; then
  pass "普通用户不能查看或触发飞书直读同步"
else
  fail "普通用户飞书直读权限未收紧"
fi

for payload in "${health_response}" "${not_confirmed_response}" "${ordinary_health}" "${ordinary_preview}" "${ordinary_apply}"; do
  assert_no_forbidden "feishu sync payload" "${payload}"
done
pass "飞书直读响应未包含 token、secret、真实路径、对象 key 或 SQL"

echo ""
echo "PLM-3B Feishu Bitable direct sync check: PASS=${PASS} FAIL=${FAIL}"
if [[ "${FAIL}" -ne 0 ]]; then
  exit 1
fi
