#!/usr/bin/env bash
# Shared SUPER_ADMIN authorization gate. Candidate-only: 18184 + isolated MySQL.
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "$0")/../.." && pwd)"
BACKEND_DIR="${ROOT_DIR}/backend"
PORT="${PORT:-18184}"
BASE_URL="http://127.0.0.1:${PORT}"
DB_CONTAINER="${DB_CONTAINER:-delivery-mysql-collab-g1c-20260717}"
FORMAL_DB_CONTAINER="${FORMAL_DB_CONTAINER:-delivery-mysql}"
FORMAL_DB="${FORMAL_DB:-delivery_platform}"
RUNTIME_DIR="$(mktemp -d /tmp/zhuoyu-super-admin.XXXXXX)"
DB_NAME="super_admin_$$_${RANDOM}"
DB_USER="sa_$$_${RANDOM}"
DB_PASSWORD="$(openssl rand -hex 20)"
CANDIDATE_PID=""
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

container_root_password() {
  local container="$1"
  docker inspect --format '{{range .Config.Env}}{{println .}}{{end}}' "${container}" \
    | awk -F= '$1 == "MYSQL_ROOT_PASSWORD" {sub(/^[^=]*=/, ""); print; exit}'
}

DB_ROOT_PASSWORD="$(container_root_password "${DB_CONTAINER}")"
FORMAL_DB_ROOT_PASSWORD="$(container_root_password "${FORMAL_DB_CONTAINER}")"

if [[ -z "${DB_ROOT_PASSWORD}" || -z "${FORMAL_DB_ROOT_PASSWORD}" ]]; then
  printf 'Unable to resolve isolated MySQL credentials from container metadata.\n' >&2
  exit 1
fi

mysql_root() {
  local sql="$1"
  docker exec -e MYSQL_PWD="${DB_ROOT_PASSWORD}" "${DB_CONTAINER}" \
    mysql --default-character-set=utf8mb4 -uroot -N -B -e "${sql}"
}

mysql_candidate() {
  local sql="$1"
  docker exec -e MYSQL_PWD="${DB_PASSWORD}" "${DB_CONTAINER}" \
    mysql --default-character-set=utf8mb4 -u"${DB_USER}" -N -B "${DB_NAME}" -e "${sql}"
}

mysql_formal() {
  local sql="$1"
  docker exec -e MYSQL_PWD="${FORMAL_DB_ROOT_PASSWORD}" "${FORMAL_DB_CONTAINER}" \
    mysql --default-character-set=utf8mb4 -uroot -N -B "${FORMAL_DB}" -e "${sql}"
}

listener_pid() {
  lsof -nP -tiTCP:"$1" -sTCP:LISTEN 2>/dev/null | head -n 1 || true
}

process_jar() {
  local pid="$1"
  PID_VALUE="${pid}" python3 - <<'PY'
import os
import shlex
import subprocess

command = subprocess.check_output(
    ["ps", "-p", os.environ["PID_VALUE"], "-o", "command="],
    text=True,
).strip()
parts = shlex.split(command)
print(parts[parts.index("-jar") + 1])
PY
}

stop_pid() {
  local pid="${1:-}"
  if [[ ! "${pid}" =~ ^[1-9][0-9]*$ ]] || ! kill -0 "${pid}" >/dev/null 2>&1; then
    return
  fi
  kill "${pid}" >/dev/null 2>&1 || true
  for _ in {1..40}; do
    kill -0 "${pid}" >/dev/null 2>&1 || return 0
    sleep 0.25
  done
  kill -9 "${pid}" >/dev/null 2>&1 || true
  return 0
}

cleanup() {
  stop_pid "${CANDIDATE_PID}"
  mysql_root "DROP DATABASE IF EXISTS \`${DB_NAME}\`; DROP USER IF EXISTS '${DB_USER}'@'%';" \
    >/dev/null 2>&1 || true
  rm -rf "${RUNTIME_DIR}"
}
trap cleanup EXIT

formal_snapshot() {
  {
    mysql_formal "SELECT CONCAT('flyway=', COUNT(*), ':', MAX(CAST(version AS UNSIGNED))) FROM flyway_schema_history WHERE success=1;"
    mysql_formal "SELECT CONCAT('users=', COUNT(*)) FROM core_users;"
    mysql_formal "SELECT CONCAT('projects=', COUNT(*)) FROM core_projects;"
  } | shasum -a 256 | awk '{print $1}'
}

json_expr() {
  local file="$1"
  local expression="$2"
  FILE="${file}" EXPR="${expression}" python3 - <<'PY'
import json
import os

with open(os.environ["FILE"], encoding="utf-8") as handle:
    payload = json.load(handle)
scope = {
    "__builtins__": {},
    "payload": payload,
    "data": payload.get("data"),
    "len": len,
    "set": set,
    "sorted": sorted,
    "str": str,
    "int": int,
    "bool": bool,
}
value = eval(os.environ["EXPR"], scope, scope)
if isinstance(value, bool):
    print("true" if value else "false")
elif value is None:
    print("")
else:
    print(value)
PY
}

assert_code() {
  local label="$1"
  local file="$2"
  local expected="$3"
  if [[ "$(json_expr "${file}" "payload.get('code')")" == "${expected}" ]]; then
    pass "${label}"
  else
    fail "${label}"
  fi
}

assert_safe_json() {
  local label="$1"
  shift
  if FILE_LIST="$(printf '%s\n' "$@")" python3 - <<'PY'
import os
import re

patterns = [
    r"/Volumes(?:/|$)", r"/Users(?:/|$)", r"/private(?:/|$)",
    r"smb://", r"nas://", r'"bucket"\s*:', r'"objectKey"\s*:',
    r'"object_key"\s*:', r'"storageUri"\s*:', r'"storage_uri"\s*:',
    r'"password"\s*:', r'"secret"\s*:', r"\bselect\b.+\bfrom\b",
]
for path in os.environ["FILE_LIST"].splitlines():
    if not path:
        continue
    payload = open(path, encoding="utf-8").read()
    for pattern in patterns:
        if re.search(pattern, payload, re.IGNORECASE | re.DOTALL):
            raise SystemExit(f"sensitive pattern: {pattern}")
PY
  then
    pass "${label}"
  else
    fail "${label}"
  fi
}

wait_for_health() {
  for _ in {1..180}; do
    if curl -fsS --connect-timeout 1 --max-time 3 "${BASE_URL}/actuator/health" \
      >"${RUNTIME_DIR}/health.json" 2>/dev/null; then
      return 0
    fi
    if [[ -n "${CANDIDATE_PID}" ]] && ! kill -0 "${CANDIDATE_PID}" >/dev/null 2>&1; then
      return 1
    fi
    sleep 1
  done
  return 1
}

login_core() {
  local username="$1"
  local password="$2"
  local output="$3"
  curl -sS --connect-timeout 2 --max-time 10 \
    -H 'Content-Type: application/json' \
    -d "{\"username\":\"${username}\",\"password\":\"${password}\"}" \
    "${BASE_URL}/api/core/auth/login" >"${output}"
}

printf 'Shared SUPER_ADMIN isolated acceptance\n'
cd "${ROOT_DIR}"

if [[ -n "$(listener_pid "${PORT}")" ]]; then
  printf 'Port %s is already occupied; refusing to disturb it.\n' "${PORT}" >&2
  exit 1
fi
pass "18184 candidate port is free"

FORMAL_PID_BEFORE="$(listener_pid 8080)"
FORMAL_JAR_BEFORE="$(process_jar "${FORMAL_PID_BEFORE}")"
FORMAL_SHA_BEFORE="$(shasum -a 256 "${FORMAL_JAR_BEFORE}" | awk '{print $1}')"
FORMAL_DB_BEFORE="$(formal_snapshot)"
FORMAL_AUTOPILOT_BEFORE="$(mysql_formal "SELECT autopilot_status FROM data_objectification_autopilot WHERE id=1;")"
if curl -fsS --connect-timeout 2 --max-time 10 http://127.0.0.1:8080/actuator/health \
  | grep -q '"status":"UP"'; then
  pass "formal 8080 is healthy before isolated validation"
else
  fail "formal 8080 is not healthy before isolated validation"
  exit 1
fi

mysql_root "
  CREATE DATABASE \`${DB_NAME}\` CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci;
  CREATE USER '${DB_USER}'@'%' IDENTIFIED BY '${DB_PASSWORD}';
  GRANT ALL PRIVILEGES ON \`${DB_NAME}\`.* TO '${DB_USER}'@'%';
  FLUSH PRIVILEGES;
"
if [[ "$(mysql_root "SELECT COUNT(*) FROM information_schema.schemata WHERE schema_name='${DB_NAME}';")" == "1" ]] \
  && [[ "$(mysql_root "SELECT COUNT(*) FROM information_schema.schema_privileges WHERE grantee=CONCAT(QUOTE('${DB_USER}'),'@',QUOTE('%')) AND table_schema='${DB_NAME}';")" -gt 0 ]]; then
  pass "isolated schema and restricted account created"
else
  fail "isolated schema/account setup failed"
  exit 1
fi

printf '  running real MySQL authorization integration test\n'
if (
  cd "${BACKEND_DIR}"
  SUPER_ADMIN_TEST_URL="jdbc:mysql://127.0.0.1:13316/${DB_NAME}?useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=UTC" \
  SUPER_ADMIN_TEST_USERNAME="${DB_USER}" \
  SUPER_ADMIN_TEST_PASSWORD="${DB_PASSWORD}" \
  ./mvnw -q -pl delivery-app -am \
    -Dtest=SuperAdminSharedAuthorizationMysqlIntegrationTest \
    -Dsurefire.failIfNoSpecifiedTests=false test
); then
  pass "fresh MySQL validates persisted role, future grants, manual preservation and session revocation"
else
  fail "real MySQL SUPER_ADMIN integration test failed"
  exit 1
fi

mysql_root "DROP DATABASE \`${DB_NAME}\`; CREATE DATABASE \`${DB_NAME}\` CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci;"

printf '  building unified candidate JAR\n'
if (cd "${BACKEND_DIR}" && ./mvnw -q -pl delivery-app -am -DskipTests package); then
  pass "unified candidate JAR built"
else
  fail "unified candidate JAR build failed"
  exit 1
fi
APP_JAR="${BACKEND_DIR}/delivery-app/target/delivery-app-1.0.0-SNAPSHOT.jar"
if unzip -Z1 "${APP_JAR}" | grep -F 'V65__shared_super_admin_authorization.sql' >/dev/null; then
  pass "candidate JAR contains V65"
else
  fail "candidate JAR does not contain V65"
  exit 1
fi

cat >"${RUNTIME_DIR}/candidate.properties" <<EOF
server.port=${PORT}
spring.datasource.url=jdbc:mysql://127.0.0.1:13316/${DB_NAME}?useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=UTC&characterEncoding=utf8
spring.datasource.username=${DB_USER}
spring.datasource.password=${DB_PASSWORD}
spring.flyway.enabled=true
delivery.security.jwt.secret=$(openssl rand -hex 32)
delivery.storage.minio.enabled=false
delivery.asset.nas-scan-patrol.enabled=false
delivery.mobile.enabled=true
delivery.mobile.development-password-login.enabled=false
delivery.mobile.registration.enabled=false
delivery.mobile.upload.enabled=false
delivery.mobile.viewer.enabled=false
delivery.collaboration.public-base-url=http://127.0.0.1:${PORT}
delivery.collaboration.viewer-cookie-secure=false
EOF
chmod 600 "${RUNTIME_DIR}/candidate.properties"

(
  cd "${ROOT_DIR}"
  BIM_ENGINE_PROVIDER=MOCK \
  nohup java -jar "${APP_JAR}" \
    --spring.config.additional-location="file:${RUNTIME_DIR}/candidate.properties" \
    >"${RUNTIME_DIR}/candidate.log" 2>&1 &
  echo $! >"${RUNTIME_DIR}/candidate.pid"
)
CANDIDATE_PID="$(cat "${RUNTIME_DIR}/candidate.pid")"
if wait_for_health && grep -q '"status":"UP"' "${RUNTIME_DIR}/health.json"; then
  pass "unified candidate is healthy on 18184"
else
  fail "candidate failed to become healthy"
  tail -n 80 "${RUNTIME_DIR}/candidate.log" >&2
  exit 1
fi

if [[ "$(mysql_candidate "SELECT MAX(CAST(version AS UNSIGNED)) FROM flyway_schema_history WHERE success=1;")" == "65" ]]; then
  pass "candidate migrated isolated schema through V65"
else
  fail "candidate did not migrate through V65"
fi

login_core "admin" "123456" "${RUNTIME_DIR}/admin-login.json"
ADMIN_TOKEN="$(json_expr "${RUNTIME_DIR}/admin-login.json" "data.get('accessToken')")"
curl -sS -H "Authorization: Bearer ${ADMIN_TOKEN}" \
  "${BASE_URL}/api/core/users/me" >"${RUNTIME_DIR}/admin-me.json"
if [[ "$(json_expr "${RUNTIME_DIR}/admin-me.json" "'SUPER_ADMIN' in data.get('systemRoleCodes', []) and len(data.get('projects', [])) == 2")" == "true" ]]; then
  pass "DataHub profile exposes persisted SUPER_ADMIN and all active projects"
else
  fail "DataHub SUPER_ADMIN profile/project aggregation is incorrect"
fi

login_core "delivery.engineer" "Engineer@123" "${RUNTIME_DIR}/employee-login-before.json"
EMPLOYEE_TOKEN_OLD="$(json_expr "${RUNTIME_DIR}/employee-login-before.json" "data.get('accessToken')")"
EMPLOYEE_MANAGE_STATUS="$(curl -sS -o "${RUNTIME_DIR}/employee-forbidden.json" -w '%{http_code}' \
  -H "Authorization: Bearer ${EMPLOYEE_TOKEN_OLD}" "${BASE_URL}/api/core/users")"
if [[ "${EMPLOYEE_MANAGE_STATUS}" == "403" ]]; then
  pass "ordinary employee cannot manage employees or system roles"
else
  fail "ordinary employee management request was not forbidden"
fi

curl -sS -X PUT \
  -H "Authorization: Bearer ${ADMIN_TOKEN}" \
  -H 'Content-Type: application/json' \
  -d '{"superAdmin":true,"confirmed":true}' \
  "${BASE_URL}/api/core/users/2/system-roles" >"${RUNTIME_DIR}/grant.json"
assert_code "admin grants persisted SUPER_ADMIN through server-side gate" \
  "${RUNTIME_DIR}/grant.json" "OK"

STALE_WEB_STATUS="$(curl -sS -o "${RUNTIME_DIR}/stale-web.json" -w '%{http_code}' \
  -H "Authorization: Bearer ${EMPLOYEE_TOKEN_OLD}" "${BASE_URL}/api/core/users/me")"
if [[ "${STALE_WEB_STATUS}" == "401" ]]; then
  pass "old DataHub session expires immediately after role change"
else
  fail "old DataHub session remained usable after role change"
fi

login_core "delivery.engineer" "Engineer@123" "${RUNTIME_DIR}/employee-login-after.json"
EMPLOYEE_TOKEN="$(json_expr "${RUNTIME_DIR}/employee-login-after.json" "data.get('accessToken')")"
curl -sS -H "Authorization: Bearer ${EMPLOYEE_TOKEN}" \
  "${BASE_URL}/api/core/users/me" >"${RUNTIME_DIR}/employee-me.json"
if [[ "$(json_expr "${RUNTIME_DIR}/employee-me.json" "'SUPER_ADMIN' in data.get('systemRoleCodes', []) and len(data.get('projects', [])) == 2")" == "true" ]]; then
  pass "new DataHub session sees system role and all projects"
else
  fail "new DataHub session does not reflect SUPER_ADMIN authorization"
fi

MOBILE_TOKEN="$(openssl rand -hex 24)"
MOBILE_ACCESS_HASH="$(RAW_TOKEN="${MOBILE_TOKEN}" python3 - <<'PY'
import base64
import hashlib
import os
print(base64.urlsafe_b64encode(hashlib.sha256(os.environ["RAW_TOKEN"].encode()).digest()).decode().rstrip("="))
PY
)"
MOBILE_REFRESH_HASH="$(openssl rand -base64 32 | tr '+/' '-_' | tr -d '=\\n' | cut -c1-43)"
EMPLOYEE_AUTH_VERSION="$(mysql_candidate "SELECT auth_version FROM core_users WHERE id=2;")"
mysql_candidate "
  INSERT INTO mobile_device_sessions (
    user_id, user_auth_version, device_id, platform,
    access_token_hash, refresh_token_hash,
    access_expires_at, refresh_expires_at, status
  ) VALUES (
    2, ${EMPLOYEE_AUTH_VERSION}, 'isolated-device', 'WECHAT',
    '${MOBILE_ACCESS_HASH}', '${MOBILE_REFRESH_HASH}',
    DATE_ADD(NOW(), INTERVAL 30 MINUTE), DATE_ADD(NOW(), INTERVAL 1 DAY), 'ACTIVE'
  );
"
curl -sS -H "Authorization: Bearer ${MOBILE_TOKEN}" \
  "${BASE_URL}/api/mobile/v1/me" >"${RUNTIME_DIR}/mobile-me.json"
curl -sS -H "Authorization: Bearer ${MOBILE_TOKEN}" \
  "${BASE_URL}/api/mobile/v1/projects" >"${RUNTIME_DIR}/mobile-projects.json"
if [[ "$(json_expr "${RUNTIME_DIR}/mobile-me.json" "'SUPER_ADMIN' in data.get('systemRoleCodes', [])")" == "true" ]] \
  && [[ "$(json_expr "${RUNTIME_DIR}/mobile-projects.json" "len(data)")" == "2" ]]; then
  pass "mobile profile and project list reuse the persisted DataHub authorization"
else
  fail "mobile authorization does not match DataHub"
fi

curl -sS -c "${RUNTIME_DIR}/collab.cookies" \
  -H 'Content-Type: application/json' \
  -d '{"loginName":"delivery.engineer","password":"Engineer@123"}' \
  "${BASE_URL}/api/collaboration/auth/password-login" >"${RUNTIME_DIR}/collab-login.json"
curl -sS -X POST -b "${RUNTIME_DIR}/collab.cookies" \
  "${BASE_URL}/api/collaboration/projects/1:enter" >"${RUNTIME_DIR}/collab-enter-1.json"
curl -sS -X POST -b "${RUNTIME_DIR}/collab.cookies" \
  "${BASE_URL}/api/collaboration/projects/2:enter" >"${RUNTIME_DIR}/collab-enter-2.json"
curl -sS -b "${RUNTIME_DIR}/collab.cookies" \
  "${BASE_URL}/api/collaboration/me/projects" >"${RUNTIME_DIR}/collab-projects.json"
if [[ "$(json_expr "${RUNTIME_DIR}/collab-projects.json" "len(data)")" == "2" ]]; then
  pass "Collab reconciles the same two authorized projects"
else
  fail "Collab project visibility diverges from DataHub/mobile"
fi

curl -sS -X PUT \
  -H "Authorization: Bearer ${ADMIN_TOKEN}" \
  -H 'Content-Type: application/json' \
  -d '{"superAdmin":false,"confirmed":true}' \
  "${BASE_URL}/api/core/users/2/system-roles" >"${RUNTIME_DIR}/revoke.json"
assert_code "admin revokes only persisted SUPER_ADMIN system authorization" \
  "${RUNTIME_DIR}/revoke.json" "OK"

WEB_REVOKED_STATUS="$(curl -sS -o "${RUNTIME_DIR}/web-revoked.json" -w '%{http_code}' \
  -H "Authorization: Bearer ${EMPLOYEE_TOKEN}" "${BASE_URL}/api/core/users/me")"
MOBILE_REVOKED_STATUS="$(curl -sS -o "${RUNTIME_DIR}/mobile-revoked.json" -w '%{http_code}' \
  -H "Authorization: Bearer ${MOBILE_TOKEN}" "${BASE_URL}/api/mobile/v1/me")"
COLLAB_REVOKED_STATUS="$(curl -sS -o "${RUNTIME_DIR}/collab-revoked.json" -w '%{http_code}' \
  -b "${RUNTIME_DIR}/collab.cookies" "${BASE_URL}/api/collaboration/me/projects")"
if [[ "${WEB_REVOKED_STATUS}" == "401" && "${MOBILE_REVOKED_STATUS}" == "401" \
  && "${COLLAB_REVOKED_STATUS}" == "401" ]]; then
  pass "role revocation invalidates DataHub, mobile and Collab sessions"
else
  fail "one or more old sessions survived role revocation"
fi

MANUAL_GRANTS="$(mysql_candidate "SELECT COUNT(*) FROM core_user_project_roles WHERE user_id=2 AND grant_source='MANUAL' AND deleted=0;")"
SYSTEM_GRANTS="$(mysql_candidate "SELECT COUNT(*) FROM core_user_project_roles WHERE user_id=2 AND grant_source='SYSTEM_SUPER_ADMIN' AND deleted=0;")"
if [[ "${MANUAL_GRANTS}" == "1" && "${SYSTEM_GRANTS}" == "0" ]]; then
  pass "revocation preserves manual project grant and removes only system-source grants"
else
  fail "manual/system project grant separation failed"
fi

curl -sS "${BASE_URL}/v3/api-docs" >"${RUNTIME_DIR}/openapi.json"
if grep -q '"systemRoleCodes"' "${RUNTIME_DIR}/openapi.json" \
  && grep -q 'EmployeeSystemRoleUpdateRequest' "${RUNTIME_DIR}/openapi.json"; then
  pass "OpenAPI freezes systemRoleCodes and system-role update contract"
else
  fail "OpenAPI is missing shared SUPER_ADMIN contracts"
fi
assert_safe_json "candidate API responses expose no storage or credential internals" \
  "${RUNTIME_DIR}/admin-me.json" \
  "${RUNTIME_DIR}/employee-me.json" \
  "${RUNTIME_DIR}/mobile-me.json" \
  "${RUNTIME_DIR}/mobile-projects.json" \
  "${RUNTIME_DIR}/collab-projects.json"

stop_pid "${CANDIDATE_PID}"
CANDIDATE_PID=""
if mysql_root "DROP DATABASE IF EXISTS \`${DB_NAME}\`; DROP USER IF EXISTS '${DB_USER}'@'%'; FLUSH PRIVILEGES;"; then
  pass "candidate database and restricted account cleanup command completed"
else
  fail "candidate database/account cleanup command failed"
fi

if [[ -z "$(listener_pid "${PORT}")" ]] \
  && [[ "$(mysql_root "SELECT COUNT(*) FROM information_schema.schemata WHERE schema_name='${DB_NAME}';")" == "0" ]] \
  && [[ "$(mysql_root "SELECT COUNT(*) FROM mysql.user WHERE user='${DB_USER}';")" == "0" ]]; then
  pass "18184 process, isolated schema and restricted account are fully cleaned"
else
  fail "candidate resources were not fully cleaned"
fi

FORMAL_PID_AFTER="$(listener_pid 8080)"
FORMAL_JAR_AFTER="$(process_jar "${FORMAL_PID_AFTER}")"
FORMAL_SHA_AFTER="$(shasum -a 256 "${FORMAL_JAR_AFTER}" | awk '{print $1}')"
FORMAL_DB_AFTER="$(formal_snapshot)"
FORMAL_AUTOPILOT_AFTER="$(mysql_formal "SELECT autopilot_status FROM data_objectification_autopilot WHERE id=1;")"
if [[ "${FORMAL_PID_AFTER}" == "${FORMAL_PID_BEFORE}" \
  && "${FORMAL_JAR_AFTER}" == "${FORMAL_JAR_BEFORE}" \
  && "${FORMAL_SHA_AFTER}" == "${FORMAL_SHA_BEFORE}" \
  && "${FORMAL_DB_AFTER}" == "${FORMAL_DB_BEFORE}" ]]; then
  pass "formal 8080 JAR and formal core/Flyway snapshot are unchanged"
else
  fail "formal service or formal core/Flyway snapshot changed"
fi
if [[ "${FORMAL_AUTOPILOT_BEFORE}" == "RUNNING" \
  && "${FORMAL_AUTOPILOT_AFTER}" == "RUNNING" ]] \
  && curl -fsS --connect-timeout 2 --max-time 10 http://127.0.0.1:8080/actuator/health \
    | grep -q '"status":"UP"'; then
  pass "formal objectification Worker remains RUNNING and 8080 remains healthy"
else
  fail "formal objectification Worker or 8080 health changed"
fi

printf '\nShared SUPER_ADMIN isolated result: PASS=%s FAIL=%s\n' "${PASS}" "${FAIL}"
if [[ "${FAIL}" -ne 0 ]]; then
  exit 1
fi
