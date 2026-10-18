#!/usr/bin/env bash
# NOTIF-2: role-targeted system notifications.
set -euo pipefail

BASE_URL="${BASE_URL:-http://127.0.0.1:8080}"
ADMIN_USER="${ADMIN_USER:-admin}"
ADMIN_PASSWORD="${ADMIN_PASSWORD:-123456}"
DB_CONTAINER="${DB_CONTAINER:-delivery-mysql}"
DB_NAME="${DB_NAME:-delivery_platform}"
DB_USER="${DB_USER:-root}"
DB_PASSWORD="${DB_PASSWORD:-root123}"

PASS=0
FAIL=0
TOKEN=""
ADMIN_ID=""
TEMP_PROJECT_ID=""
TEMP_PROJECT_CODE="NOTIF2-$(date +%s)-$RANDOM"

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
    "int": int,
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
    r"\bselect\s+.+\s+from\b",
    r"\binsert\s+into\b",
    r"\bupdate\s+.+\s+set\b",
    r"\bdelete\s+from\b",
    r"raw row",
    r"token",
    r"secret",
    r"password",
]
hits = [pattern for pattern in patterns if re.search(pattern, payload, re.IGNORECASE | re.DOTALL)]
assert not hits, f"{label} leaked forbidden fields: {hits}\n{payload}"
PY
}

login() {
  local response
  response="$(curl -sS --connect-timeout 3 --max-time 30 -X POST "${BASE_URL}/api/core/auth/login" \
    -H 'Content-Type: application/json' \
    -d "{\"username\":\"${ADMIN_USER}\",\"password\":\"${ADMIN_PASSWORD}\"}")"
  assert_ok "${response}"
  TOKEN="$(json_expr "${response}" "data['data']['accessToken']")"
  ADMIN_ID="$(mysql_exec "SELECT id FROM core_users WHERE username='${ADMIN_USER}' AND deleted=0 LIMIT 1;")"
  pass "超级管理员登录成功"
}

api_get() {
  local path="$1"
  curl -sS --connect-timeout 3 --max-time 30 "${BASE_URL}${path}" \
    -H "Authorization: Bearer ${TOKEN}"
}

api_post() {
  local path="$1"
  curl -sS --connect-timeout 3 --max-time 30 -X POST "${BASE_URL}${path}" \
    -H "Authorization: Bearer ${TOKEN}" \
    -H 'Content-Type: application/json' \
    -d '{}'
}

cleanup() {
  if [[ -n "${TEMP_PROJECT_ID}" ]]; then
    mysql_exec "UPDATE core_notifications SET deleted=1 WHERE notification_code LIKE 'PAYMENT_RISK:PROJECT:${TEMP_PROJECT_ID}:%' OR notification_code LIKE 'OBJECTIFICATION_FAILURE:%';" >/dev/null 2>&1 || true
    mysql_exec "UPDATE data_objectification_job_items SET deleted=1 WHERE project_id=${TEMP_PROJECT_ID};" >/dev/null 2>&1 || true
    mysql_exec "UPDATE data_objectification_jobs SET deleted=1 WHERE job_code LIKE 'NOTIF2-%';" >/dev/null 2>&1 || true
    mysql_exec "UPDATE core_project_business_profiles SET deleted=1 WHERE project_id=${TEMP_PROJECT_ID};" >/dev/null 2>&1 || true
    mysql_exec "UPDATE core_user_project_roles SET deleted=1 WHERE project_id=${TEMP_PROJECT_ID};" >/dev/null 2>&1 || true
    mysql_exec "UPDATE core_projects SET deleted=1 WHERE id=${TEMP_PROJECT_ID};" >/dev/null 2>&1 || true
  fi
}
trap cleanup EXIT

login

PROJECT_ADMIN_ROLE_ID="$(mysql_exec "SELECT id FROM core_roles WHERE code='PROJECT_ADMIN' AND deleted=0 LIMIT 1;")"
mysql_exec "
INSERT INTO core_projects (
  code, name, industry_type, project_stage, status, asset_status, asset_source,
  created_by, updated_by, deleted
)
VALUES (
  '${TEMP_PROJECT_CODE}', 'NOTIF2 催款提醒测试项目', 'BUILDING_MEP', 'COLLECTION_TEST',
  'ACTIVE', 'ACTIVE', 'TEST_ONLY', ${ADMIN_ID}, ${ADMIN_ID}, 0
);
" >/dev/null
TEMP_PROJECT_ID="$(mysql_exec "SELECT id FROM core_projects WHERE code='${TEMP_PROJECT_CODE}' AND deleted=0 LIMIT 1;")"
mysql_exec "
INSERT INTO core_user_project_roles (user_id, project_id, role_id, created_by, updated_by, deleted)
VALUES (${ADMIN_ID}, ${TEMP_PROJECT_ID}, ${PROJECT_ADMIN_ROLE_ID}, ${ADMIN_ID}, ${ADMIN_ID}, 0);
INSERT INTO core_project_business_profiles (
  project_id, contract_amount, received_amount, payment_status, expected_payment_date,
  currency_code, created_by, updated_by, deleted
) VALUES (
  ${TEMP_PROJECT_ID}, 100000.00, 20000.00, 'PARTIAL', DATE_ADD(CURRENT_DATE, INTERVAL 3 DAY),
  'CNY', ${ADMIN_ID}, ${ADMIN_ID}, 0
);
" >/dev/null

if [[ -n "${TEMP_PROJECT_ID}" ]]; then
  pass "已准备项目管理员催款提醒测试项目"
else
  fail "准备催款测试项目失败"
fi

refresh_response="$(api_post "/api/data-steward/notifications/system:refresh")"
if assert_ok "${refresh_response}" && assert_no_forbidden "system refresh" "${refresh_response}"; then
  payment_count="$(json_expr "${refresh_response}" "data['data']['paymentNotificationCount']")"
  if [[ "${payment_count}" -ge 1 ]]; then
    pass "系统提醒刷新能生成项目管理员催款通知"
  else
    fail "系统提醒刷新未生成催款通知"
  fi
else
  fail "系统提醒刷新接口失败"
fi

list_response="$(api_get "/api/core/notifications?limit=50")"
if assert_ok "${list_response}" && assert_no_forbidden "notification list" "${list_response}"; then
  if [[ "$(json_expr "${list_response}" "any(item['type'] == 'PAYMENT_DUE_SOON' and item['sourceModule'] == 'project-business-profile' for item in data['data']['items'])")" == "true" ]]; then
    pass "通知中心能看到项目回款催办"
  else
    fail "通知中心没有项目回款催办"
  fi
else
  fail "通知列表接口失败"
fi

mysql_exec "
INSERT INTO data_objectification_jobs (
  job_code, job_name, scope_type, project_ids_json, job_status, target_provider,
  total_files, processed_files, failed_files, created_by, updated_by, deleted
) VALUES (
  'NOTIF2-OBJECTIFICATION-${TEMP_PROJECT_ID}', 'NOTIF2 对象化失败提醒测试',
  'PROJECTS', '[${TEMP_PROJECT_ID}]', 'FAILED', 'MINIO',
  1, 1, 1, ${ADMIN_ID}, ${ADMIN_ID}, 0
);
SET @notif2_job_id = LAST_INSERT_ID();
INSERT INTO data_objectification_job_items (
  job_id, project_id, file_id, item_status, failure_reason, retry_count, deleted
)
SELECT @notif2_job_id, ${TEMP_PROJECT_ID}, id, 'FAILED', 'NOTIF2_TEST_FAILURE:对象化失败提醒测试。', 0, 0
FROM data_file_resources
WHERE deleted = 0
LIMIT 1;
" >/dev/null

failure_refresh_response="$(api_post "/api/data-steward/notifications/system:refresh")"
if assert_ok "${failure_refresh_response}" && assert_no_forbidden "failure refresh" "${failure_refresh_response}"; then
  object_count="$(json_expr "${failure_refresh_response}" "data['data']['objectificationNotificationCount']")"
  if [[ "${object_count}" -ge 1 ]]; then
    pass "系统提醒刷新能生成对象化失败通知"
  else
    fail "系统提醒刷新未生成对象化失败通知"
  fi
else
  fail "对象化失败提醒刷新接口失败"
fi

failure_list_response="$(api_get "/api/core/notifications?limit=50")"
if assert_ok "${failure_list_response}" && assert_no_forbidden "failure notification list" "${failure_list_response}"; then
  if [[ "$(json_expr "${failure_list_response}" "any(item['type'] == 'OBJECTIFICATION_FAILED' and item['sourceModule'] == 'storage-objectification' for item in data['data']['items'])")" == "true" ]]; then
    pass "通知中心能看到对象化失败提醒"
  else
    fail "通知中心没有对象化失败提醒"
  fi
else
  fail "通知列表未返回对象化失败提醒"
fi

mysql_exec "UPDATE core_project_business_profiles SET payment_status='COMPLETED', received_amount=100000.00 WHERE project_id=${TEMP_PROJECT_ID};" >/dev/null
resolve_response="$(api_post "/api/data-steward/notifications/system:refresh")"
if assert_ok "${resolve_response}" && assert_no_forbidden "resolve refresh" "${resolve_response}"; then
  active_payment="$(mysql_exec "SELECT COUNT(1) FROM core_notifications WHERE notification_code LIKE 'PAYMENT_RISK:PROJECT:${TEMP_PROJECT_ID}:%' AND active=1 AND deleted=0;")"
  if [[ "${active_payment}" -eq 0 ]]; then
    pass "回款完成后催款通知会自动收起"
  else
    fail "回款完成后催款通知仍处于活跃状态"
  fi
else
  fail "收起催款通知刷新接口失败"
fi

printf '\nNOTIF-2 RESULT: PASS=%s FAIL=%s\n' "${PASS}" "${FAIL}"
if [[ "${FAIL}" -ne 0 ]]; then
  exit 1
fi
