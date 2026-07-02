#!/usr/bin/env bash
# NOTIF-1: core in-app notifications and NAS mount alert smoke check.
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
NOTIFICATION_CODE="NOTIF1-NAS-MOUNT-$(date +%s)-$RANDOM"
NOTIFICATION_ID=""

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

api_patch() {
  local path="$1"
  curl -sS --connect-timeout 3 --max-time 30 -X PATCH "${BASE_URL}${path}" \
    -H "Authorization: Bearer ${TOKEN}"
}

cleanup() {
  if [[ -n "${NOTIFICATION_ID}" ]]; then
    mysql_exec "UPDATE core_notifications SET deleted=1 WHERE id=${NOTIFICATION_ID};" >/dev/null 2>&1 || true
  fi
}
trap cleanup EXIT

login

mysql_exec "
INSERT INTO core_notifications (
    notification_code, recipient_user_id, notification_type, severity, title, message,
    source_module, source_ref_type, source_ref_id, action_label, action_url,
    active, deleted, created_at, updated_at
) VALUES (
    '${NOTIFICATION_CODE}', ${ADMIN_ID}, 'NAS_MOUNT_UNAVAILABLE', 'CRITICAL',
    'NAS 共享盘不可达', '平台当前无法访问部分 NAS 映射目录，请检查共享盘挂载状态。',
    'data-steward', 'NAS_LEDGER', 'mount', '查看对象存储', '/data-steward/file-service',
    1, 0, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP
);
" >/dev/null
NOTIFICATION_ID="$(mysql_exec "SELECT id FROM core_notifications WHERE notification_code='${NOTIFICATION_CODE}' AND deleted=0 LIMIT 1;")"

if [[ -n "${NOTIFICATION_ID}" ]]; then
  pass "已准备一条 NAS 挂载提醒测试数据"
else
  fail "准备通知测试数据失败"
fi

count_response="$(api_get "/api/core/notifications/unread-count")"
if assert_ok "${count_response}" && assert_no_forbidden "unread count" "${count_response}"; then
  count_value="$(json_expr "${count_response}" "data['data']['unreadCount']")"
  if [[ "${count_value}" -ge 1 ]]; then
    pass "未读通知数量可查询"
  else
    fail "未读通知数量没有包含测试提醒"
  fi
else
  fail "未读通知数量接口失败"
fi

list_response="$(api_get "/api/core/notifications?limit=20")"
if assert_ok "${list_response}" && assert_no_forbidden "notification list" "${list_response}"; then
  if [[ "$(json_expr "${list_response}" "any(item['notificationCode'] == '${NOTIFICATION_CODE}' and item['type'] == 'NAS_MOUNT_UNAVAILABLE' for item in data['data']['items'])")" == "true" ]]; then
    pass "通知列表能返回 NAS 挂载提醒"
  else
    fail "通知列表没有返回测试提醒"
  fi
else
  fail "通知列表接口失败"
fi

read_response="$(api_patch "/api/core/notifications/${NOTIFICATION_ID}:read")"
if assert_ok "${read_response}" && assert_no_forbidden "mark read" "${read_response}"; then
  read_at="$(mysql_exec "SELECT COALESCE(read_at, '') FROM core_notifications WHERE id=${NOTIFICATION_ID};")"
  if [[ -n "${read_at}" ]]; then
    pass "单条通知可标记已读"
  else
    fail "单条通知标记已读未落库"
  fi
else
  fail "单条通知标记已读接口失败"
fi

mysql_exec "UPDATE core_notifications SET read_at=NULL WHERE id=${NOTIFICATION_ID};" >/dev/null
read_all_response="$(api_patch "/api/core/notifications:read-all")"
if assert_ok "${read_all_response}" && assert_no_forbidden "mark all read" "${read_all_response}"; then
  read_all_at="$(mysql_exec "SELECT COALESCE(read_at, '') FROM core_notifications WHERE id=${NOTIFICATION_ID};")"
  if [[ -n "${read_all_at}" ]]; then
    pass "全部通知可标记已读"
  else
    fail "全部通知标记已读未覆盖测试提醒"
  fi
else
  fail "全部通知标记已读接口失败"
fi

printf '\nNOTIF-1 RESULT: PASS=%s FAIL=%s\n' "${PASS}" "${FAIL}"
if [[ "${FAIL}" -ne 0 ]]; then
  exit 1
fi
