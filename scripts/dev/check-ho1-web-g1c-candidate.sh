#!/usr/bin/env bash
# HO-1: WEB-G1C read-only black-box checks against the retained 18184 candidate.
set -euo pipefail

INT_BE1_BASE_URL_EXPLICIT="${BASE_URL+x}"
BASE_URL="${BASE_URL:-http://127.0.0.1:18184}"
ADMIN_USER="${ADMIN_USER:-admin}"
ADMIN_PASSWORD="${ADMIN_PASSWORD:-123456}"
PROJECT_ID="${PROJECT_ID:-503}"
CROSS_PROJECT_ID="${CROSS_PROJECT_ID:-504}"
DB_CONTAINER="${DB_CONTAINER:-delivery-mysql}"
DB_NAME="${DB_NAME:-delivery_platform}"
DB_USER="${DB_USER:-root}"
DB_PASSWORD="${DB_PASSWORD:-root123}"
SCRIPT_DIR="$(cd "$(dirname "$0")" && pwd)"
# shellcheck source=scripts/dev/lib/int-be1-candidate-db.sh
source "${SCRIPT_DIR}/lib/int-be1-candidate-db.sh"
int_be1_bind_candidate_db

PASS=0
FAIL=0
COOKIE_JAR="$(mktemp /tmp/delivery-ho1-collab-cookie.XXXXXX)"
BASE_LOBBY=0
BASE_WORKSPACE=0
BASE_VIEWER=0

pass() {
  PASS=$((PASS + 1))
  printf '  [PASS] %s\n' "$1"
}

fail() {
  FAIL=$((FAIL + 1))
  printf '  [FAIL] %s\n' "$1" >&2
}

mysql_exec() {
  docker exec -e MYSQL_PWD="${DB_PASSWORD}" "${DB_CONTAINER}" \
    mysql --default-character-set=utf8mb4 -u"${DB_USER}" -N -B "${DB_NAME}" -e "$1"
}

json_value() {
  RESPONSE="$1" EXPR="$2" python3 - <<'PY'
import json
import os

payload = json.loads(os.environ["RESPONSE"])
scope = {
    "__builtins__": {},
    "payload": payload,
    "data": payload.get("data"),
    "len": len,
    "any": any,
    "all": all,
    "bool": bool,
}
value = eval(os.environ["EXPR"], scope, scope)
if isinstance(value, bool):
    print("true" if value else "false")
elif value is not None:
    print(value)
PY
}

assert_ok() {
  local label="$1"
  local response="$2"
  if [[ "$(json_value "${response}" "payload.get('code') == 'OK' and bool(payload.get('traceId'))")" == "true" ]]; then
    pass "${label}"
  else
    fail "${label}"
  fi
}

assert_safe() {
  local label="$1"
  local response="$2"
  if RESPONSE="${response}" python3 - <<'PY'
import json
import os

text = json.dumps(json.loads(os.environ["RESPONSE"]), ensure_ascii=False).lower()
for forbidden in (
    "/volumes/", "smb://", "nas://", "storage_uri", "object_key",
    "access_key", "secret_key", "jdbc:mysql", "select * from",
):
    assert forbidden not in text, forbidden
PY
  then
    pass "${label}"
  else
    fail "${label}"
  fi
}

cleanup() {
  set +e
  if [[ -n "${DB_NAME:-}" && "${DB_NAME}" == delivery_int_be1_* ]]; then
    mysql_exec "
      DELETE FROM collab_viewer_sessions WHERE id>${BASE_VIEWER};
      DELETE FROM collab_workspace_sessions WHERE id>${BASE_WORKSPACE};
      DELETE FROM collab_lobby_sessions WHERE id>${BASE_LOBBY};
    " >/dev/null 2>&1 || true
  fi
  rm -f "${COOKIE_JAR}"
}
trap cleanup EXIT

printf 'HO-1 WEB-G1C retained candidate check\n'

FLYWAY_STATE="$(mysql_exec "SELECT CONCAT(COUNT(1), ':', MAX(CAST(version AS UNSIGNED)), ':', SUM(CASE WHEN success=0 THEN 1 ELSE 0 END)) FROM flyway_schema_history WHERE version IS NOT NULL;")"
if [[ "${FLYWAY_STATE}" == "49:49:0" ]]; then
  pass "隔离快照已由统一 JAR 升级到 V49"
else
  fail "隔离快照 Flyway 状态异常：${FLYWAY_STATE}"
fi

BASE_LOBBY="$(mysql_exec "SELECT COALESCE(MAX(id),0) FROM collab_lobby_sessions;")"
BASE_WORKSPACE="$(mysql_exec "SELECT COALESCE(MAX(id),0) FROM collab_workspace_sessions;")"
BASE_VIEWER="$(mysql_exec "SELECT COALESCE(MAX(id),0) FROM collab_viewer_sessions;")"

LOGIN_RESPONSE="$(curl -fsS --connect-timeout 3 --max-time 30 -c "${COOKIE_JAR}" -X POST \
  "${BASE_URL}/api/collaboration/auth/password-login" \
  -H 'Content-Type: application/json' \
  -d "{\"loginName\":\"${ADMIN_USER}\",\"password\":\"${ADMIN_PASSWORD}\"}")"
assert_ok "协同公司账号登录" "${LOGIN_RESPONSE}"

PROJECTS_RESPONSE="$(curl -fsS --connect-timeout 3 --max-time 30 -b "${COOKIE_JAR}" \
  "${BASE_URL}/api/collaboration/me/projects")"
assert_ok "协同项目大厅可读" "${PROJECTS_RESPONSE}"
if [[ "$(json_value "${PROJECTS_RESPONSE}" "any(item.get('projectId') == ${PROJECT_ID} for item in data)")" == "true" ]]; then
  pass "项目大厅包含授权项目 ${PROJECT_ID}"
else
  fail "项目大厅缺少授权项目 ${PROJECT_ID}"
fi

ENTER_RESPONSE="$(curl -fsS --connect-timeout 3 --max-time 30 -b "${COOKIE_JAR}" -X POST \
  "${BASE_URL}/api/collaboration/projects/${PROJECT_ID}:enter")"
assert_ok "进入项目并签发单标签页 workspace" "${ENTER_RESPONSE}"
WORKSPACE_TOKEN="$(json_value "${ENTER_RESPONSE}" "data.get('sessionToken')")"

for resource in members roles units web-invitations; do
  RESPONSE="$(curl -fsS --connect-timeout 3 --max-time 30 \
    "${BASE_URL}/api/collaboration/projects/${PROJECT_ID}/${resource}" \
    -H "X-Collaboration-Session: ${WORKSPACE_TOKEN}")"
  assert_ok "当前项目 ${resource} 列表可读" "${RESPONSE}"
  assert_safe "当前项目 ${resource} 响应禁出字段扫描" "${RESPONSE}"
done

CROSS_CODE="$(curl -sS --connect-timeout 3 --max-time 30 -o /dev/null -w '%{http_code}' \
  "${BASE_URL}/api/collaboration/projects/${CROSS_PROJECT_ID}/members" \
  -H "X-Collaboration-Session: ${WORKSPACE_TOKEN}")"
if [[ "${CROSS_CODE}" == "401" ]]; then
  pass "项目 ${PROJECT_ID} workspace 不能读取项目 ${CROSS_PROJECT_ID} 团队"
else
  fail "跨项目团队读取未被拒绝：HTTP ${CROSS_CODE}"
fi

LOGOUT_RESPONSE="$(curl -fsS --connect-timeout 3 --max-time 30 -b "${COOKIE_JAR}" -c "${COOKIE_JAR}" -X POST \
  "${BASE_URL}/api/collaboration/auth/logout")"
assert_ok "协同退出并撤销会话" "${LOGOUT_RESPONSE}"

if [[ "${FAIL}" -ne 0 ]]; then
  printf '\nHO-1 WEB-G1C result: PASS=%s FAIL=%s\n' "${PASS}" "${FAIL}"
  exit 1
fi
printf '\nHO-1 WEB-G1C result: PASS=%s FAIL=%s\n' "${PASS}" "${FAIL}"
