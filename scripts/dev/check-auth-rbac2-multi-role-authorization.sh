#!/usr/bin/env bash
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
BACKEND_DIR="${ROOT_DIR}/backend"
DB_CONTAINER="${DB_CONTAINER:-delivery-mysql-collab-g1c-20260717}"
CANDIDATE_PORT="${CANDIDATE_PORT:-18185}"
BASE_URL="http://127.0.0.1:${CANDIDATE_PORT}"
RUNTIME_DIR="$(mktemp -d /tmp/auth-rbac2.XXXXXX)"
RUN_ID="$(date +%Y%m%d%H%M%S)_$$_${RANDOM}"
FRESH_DB="auth_rbac2_${RUN_ID}"
DB_USER="rbac2_$$_${RANDOM}"
DB_PASSWORD="$(openssl rand -hex 24)"
CANDIDATE_PID=""
FORMAL_PID=""
FORMAL_JAR=""
FORMAL_SHA=""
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

listener_pid() {
  lsof -nP -tiTCP:"$1" -sTCP:LISTEN 2>/dev/null | head -1 || true
}

process_jar() {
  PID_VALUE="$1" python3 - <<'PY'
import os
import shlex
import subprocess

command = subprocess.check_output(
    ["ps", "-p", os.environ["PID_VALUE"], "-o", "command="],
    text=True,
).strip()
parts = shlex.split(command)
try:
    print(parts[parts.index("-jar") + 1])
except (ValueError, IndexError):
    pass
PY
}

stop_pid() {
  local pid="${1:-}"
  if [[ ! "${pid}" =~ ^[1-9][0-9]*$ ]] || ! kill -0 "${pid}" >/dev/null 2>&1; then
    return 0
  fi
  kill "${pid}" >/dev/null 2>&1 || true
  for _ in {1..40}; do
    kill -0 "${pid}" >/dev/null 2>&1 || return 0
    sleep 0.25
  done
  kill -9 "${pid}" >/dev/null 2>&1 || true
}

container_password() {
  docker inspect -f '{{range .Config.Env}}{{println .}}{{end}}' "$1" \
    | sed -n 's/^MYSQL_ROOT_PASSWORD=//p' | head -1
}

DB_ROOT_PASSWORD="$(container_password "${DB_CONTAINER}")"

mysql_root() {
  docker exec -e MYSQL_PWD="${DB_ROOT_PASSWORD}" "${DB_CONTAINER}" \
    mysql --default-character-set=utf8mb4 -uroot -N -B -e "$1"
}

cleanup() {
  local exit_code=$?
  trap - EXIT INT TERM
  stop_pid "${CANDIDATE_PID}"
  mysql_root "
    DROP DATABASE IF EXISTS \`${FRESH_DB}\`;
    DROP USER IF EXISTS '${DB_USER}'@'%';
  " >/dev/null 2>&1 || true
  rm -rf "${RUNTIME_DIR}"

  if [[ -n "${FORMAL_PID}" ]]; then
    local current_pid current_jar current_sha
    current_pid="$(listener_pid 8080)"
    current_jar="$(process_jar "${current_pid}" 2>/dev/null || true)"
    current_sha=""
    if [[ -n "${current_jar}" && -f "${current_jar}" ]]; then
      current_sha="$(shasum -a 256 "${current_jar}" | awk '{print $1}')"
    fi
    if [[ "${current_pid}" == "${FORMAL_PID}" \
      && "${current_jar}" == "${FORMAL_JAR}" \
      && "${current_sha}" == "${FORMAL_SHA}" ]]; then
      pass "正式 8080 PID、JAR 与 SHA-256 未变化"
    else
      fail "正式 8080 运行指纹发生变化"
      exit_code=1
    fi
  fi
  if [[ -z "$(listener_pid "${CANDIDATE_PORT}")" ]]; then
    pass "候选端口已清理"
  else
    fail "候选端口仍被占用"
    exit_code=1
  fi

  printf '\nAUTH-RBAC-2 isolated result: PASS=%s FAIL=%s\n' "${PASS}" "${FAIL}"
  exit "${exit_code}"
}
trap cleanup EXIT INT TERM

json_value() {
  local file="$1"
  local expression="$2"
  FILE="${file}" EXPR="${expression}" python3 - <<'PY'
import json
import os

payload = json.load(open(os.environ["FILE"], encoding="utf-8"))
scope = {
    "__builtins__": {},
    "payload": payload,
    "data": payload.get("data"),
    "len": len,
    "set": set,
    "sorted": sorted,
    "str": str,
    "int": int,
    "next": next,
}
value = eval(os.environ["EXPR"], scope, scope)
if isinstance(value, bool):
    print("true" if value else "false")
elif value is not None:
    print(value)
PY
}

wait_for_health() {
  for _ in {1..180}; do
    if curl -fsS --connect-timeout 1 --max-time 3 \
      "${BASE_URL}/actuator/health" >"${RUNTIME_DIR}/health.json" 2>/dev/null; then
      return 0
    fi
    if [[ -n "${CANDIDATE_PID}" ]] && ! kill -0 "${CANDIDATE_PID}" >/dev/null 2>&1; then
      return 1
    fi
    sleep 1
  done
  return 1
}

login() {
  local username="$1"
  local password="$2"
  local output="$3"
  curl -sS --connect-timeout 2 --max-time 10 \
    -H 'Content-Type: application/json' \
    -d "{\"username\":\"${username}\",\"password\":\"${password}\"}" \
    "${BASE_URL}/api/core/auth/login" >"${output}"
}

request() {
  local method="$1"
  local token="$2"
  local path="$3"
  local output="$4"
  local payload="${5:-}"
  local args=(
    -sS --connect-timeout 2 --max-time 10
    -o "${output}" -w '%{http_code}'
    -X "${method}"
    -H "Authorization: Bearer ${token}"
  )
  if [[ -n "${payload}" ]]; then
    args+=(-H 'Content-Type: application/json' -d "${payload}")
  fi
  curl "${args[@]}" "${BASE_URL}${path}"
}

assert_safe_payloads() {
  FILES="$(printf '%s\n' "$@")" python3 - <<'PY'
import os
import re

patterns = [
    r"/Volumes(?:/|$)", r"/Users(?:/|$)", r"smb://", r"nas://",
    r'"bucket"\s*:', r'"objectKey"\s*:', r'"object_key"\s*:',
    r'"storageUri"\s*:', r'"storage_uri"\s*:',
    r'"password"\s*:', r'"secret"\s*:', r"\bselect\b.+\bfrom\b",
]
for path in os.environ["FILES"].splitlines():
    if not path:
        continue
    body = open(path, encoding="utf-8").read()
    for pattern in patterns:
        if re.search(pattern, body, re.IGNORECASE | re.DOTALL):
            raise SystemExit(f"sensitive response pattern: {pattern}")
PY
}

printf 'AUTH-RBAC-2 multi-role authorization isolated gate\n'
cd "${ROOT_DIR}"

if [[ -z "${DB_ROOT_PASSWORD}" \
  || "$(docker inspect -f '{{.State.Running}}' "${DB_CONTAINER}")" != "true" ]]; then
  fail "隔离 MySQL 容器或凭据不可用"
  exit 1
fi
pass "隔离 MySQL 容器可用"

if [[ -n "$(listener_pid "${CANDIDATE_PORT}")" ]]; then
  fail "候选端口 ${CANDIDATE_PORT} 已被占用"
  exit 1
fi
pass "候选端口可用"

FORMAL_PID="$(listener_pid 8080)"
FORMAL_JAR="$(process_jar "${FORMAL_PID}" 2>/dev/null || true)"
if [[ -z "${FORMAL_PID}" || -z "${FORMAL_JAR}" || ! -f "${FORMAL_JAR}" ]]; then
  fail "无法取得正式 8080 只读指纹"
  exit 1
fi
FORMAL_SHA="$(shasum -a 256 "${FORMAL_JAR}" | awk '{print $1}')"
if curl -fsS --connect-timeout 2 --max-time 10 \
  http://127.0.0.1:8080/actuator/health | grep -q '"status":"UP"'; then
  pass "正式 8080 健康且只读指纹已记录"
else
  fail "正式 8080 不健康"
  exit 1
fi

mysql_root "
  CREATE DATABASE \`${FRESH_DB}\` CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci;
  CREATE USER '${DB_USER}'@'%' IDENTIFIED BY '${DB_PASSWORD}';
  GRANT ALL PRIVILEGES ON \`${FRESH_DB}\`.* TO '${DB_USER}'@'%';
"
pass "fresh 隔离库和受限账号已创建"

DB_PORT="$(docker port "${DB_CONTAINER}" 3306/tcp | sed -nE 's#.*:([0-9]+)$#\1#p' | head -1)"
JDBC_URL="jdbc:mysql://127.0.0.1:${DB_PORT}/${FRESH_DB}?useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=UTC&characterEncoding=utf8"

if "${BACKEND_DIR}/mvnw" -f "${BACKEND_DIR}/pom.xml" \
  -pl delivery-core -am \
  -Dtest=EmployeeManagementMultiRoleApplicationServiceTest,ProjectAuthorizationApplicationServiceTest \
  -Dsurefire.failIfNoSpecifiedTests=false test; then
  pass "多角色写入与权限并集单元测试通过"
else
  fail "AUTH-RBAC-2 单元测试失败"
  exit 1
fi

if "${BACKEND_DIR}/mvnw" -f "${BACKEND_DIR}/pom.xml" \
  -pl delivery-app -am -DskipTests package; then
  pass "统一候选 JAR 构建通过"
else
  fail "统一候选 JAR 构建失败"
  exit 1
fi

APP_JAR="${BACKEND_DIR}/delivery-app/target/delivery-app-1.0.0-SNAPSHOT.jar"
cat >"${RUNTIME_DIR}/candidate.properties" <<EOF
server.port=${CANDIDATE_PORT}
spring.datasource.url=${JDBC_URL}
spring.datasource.username=${DB_USER}
spring.datasource.password=${DB_PASSWORD}
spring.flyway.enabled=true
spring.flyway.clean-disabled=true
spring.task.scheduling.enabled=false
delivery.asset.nas-scan-patrol.enabled=false
delivery.storage.minio.enabled=false
delivery.mobile.enabled=false
delivery.mobile.development-password-login.enabled=false
delivery.collaboration.public-base-url=http://127.0.0.1:${CANDIDATE_PORT}
delivery.collaboration.viewer-cookie-secure=false
delivery.security.jwt.secret=$(openssl rand -hex 32)
EOF
chmod 600 "${RUNTIME_DIR}/candidate.properties"

(
  cd "${ROOT_DIR}"
  BIM_ENGINE_PROVIDER=MOCK nohup java -jar "${APP_JAR}" \
    --spring.config.additional-location="file:${RUNTIME_DIR}/candidate.properties" \
    >"${RUNTIME_DIR}/candidate.log" 2>&1 &
  echo $! >"${RUNTIME_DIR}/candidate.pid"
)
CANDIDATE_PID="$(cat "${RUNTIME_DIR}/candidate.pid")"
if wait_for_health; then
  pass "隔离统一候选健康"
else
  tail -120 "${RUNTIME_DIR}/candidate.log" >&2 || true
  fail "隔离统一候选未健康启动"
  exit 1
fi

login 'admin' '123456' "${RUNTIME_DIR}/admin-login.json"
ADMIN_TOKEN="$(json_value "${RUNTIME_DIR}/admin-login.json" "(data or {}).get('accessToken')")"
login 'delivery.engineer' 'Engineer@123' "${RUNTIME_DIR}/employee-login-before.json"
OLD_EMPLOYEE_TOKEN="$(json_value "${RUNTIME_DIR}/employee-login-before.json" "(data or {}).get('accessToken')")"
if [[ -n "${ADMIN_TOKEN}" && -n "${OLD_EMPLOYEE_TOKEN}" ]]; then
  pass "超级管理员和员工隔离登录成功"
else
  fail "隔离登录失败"
  exit 1
fi

request GET "${ADMIN_TOKEN}" '/api/core/projects/assignable' \
  "${RUNTIME_DIR}/projects.json" >/dev/null
PROJECT_ID="$(json_value "${RUNTIME_DIR}/projects.json" "data[0].get('id') if data else None")"
if [[ -n "${PROJECT_ID}" ]]; then
  pass "已选取隔离项目进行角色验证"
else
  fail "没有可用隔离项目"
  exit 1
fi

request GET "${ADMIN_TOKEN}" '/api/core/roles/project-assignable' \
  "${RUNTIME_DIR}/role-options.json" >/dev/null
if FILE="${RUNTIME_DIR}/role-options.json" python3 - <<'PY'
import json
import os

payload = json.load(open(os.environ["FILE"], encoding="utf-8"))
assert payload["code"] == "OK", payload
assert [row["code"] for row in payload["data"]] == [
    "PROJECT_OWNER", "BIM_LEAD", "DELIVERY_MEMBER", "PARTICIPANT", "OBSERVER"
], payload
PY
then
  pass "员工管理读取数据库中的五个启用角色包"
else
  fail "员工管理角色选项异常"
fi

UNCONFIRMED_PAYLOAD="{\"assignments\":[{\"projectId\":${PROJECT_ID},\"roleCodes\":[\"BIM_LEAD\",\"DELIVERY_MEMBER\"]}],\"confirmed\":false}"
UNCONFIRMED_STATUS="$(request PUT "${ADMIN_TOKEN}" '/api/core/users/2/project-roles' \
  "${RUNTIME_DIR}/unconfirmed.json" "${UNCONFIRMED_PAYLOAD}")"
if [[ "${UNCONFIRMED_STATUS}" == "400" \
  && "$(json_value "${RUNTIME_DIR}/unconfirmed.json" "payload.get('code')")" == 'CORE_PROJECT_ROLE_CONFIRMATION_REQUIRED' ]]; then
  pass "未明确确认的角色替换被拒绝"
else
  fail "角色替换确认门禁异常"
fi

SYSTEM_GRANTS_BEFORE="$(mysql_root "
  SELECT COUNT(*) FROM \`${FRESH_DB}\`.core_user_project_roles
  WHERE grant_source = 'SYSTEM_SUPER_ADMIN' AND deleted = 0;
")"
MULTI_ROLE_PAYLOAD="{\"assignments\":[{\"projectId\":${PROJECT_ID},\"roleCodes\":[\"BIM_LEAD\",\"DELIVERY_MEMBER\"]}],\"confirmed\":true}"
UPDATE_STATUS="$(request PUT "${ADMIN_TOKEN}" '/api/core/users/2/project-roles' \
  "${RUNTIME_DIR}/updated.json" "${MULTI_ROLE_PAYLOAD}")"
if [[ "${UPDATE_STATUS}" == "200" ]] && FILE="${RUNTIME_DIR}/updated.json" PROJECT_ID="${PROJECT_ID}" python3 - <<'PY'
import json
import os

payload = json.load(open(os.environ["FILE"], encoding="utf-8"))
assert payload["code"] == "OK", payload
project_id = int(os.environ["PROJECT_ID"])
roles = sorted(
    row["roleCode"] for row in payload["data"]["projectRoles"]
    if row["projectId"] == project_id
)
assert roles == ["BIM_LEAD", "DELIVERY_MEMBER"], roles
PY
then
  pass "同一项目两个角色已原子写入"
else
  fail "同一项目多角色写入失败"
fi

MANUAL_COUNT="$(mysql_root "
  SELECT COUNT(*) FROM \`${FRESH_DB}\`.core_user_project_roles
  WHERE user_id = 2 AND project_id = ${PROJECT_ID}
    AND grant_source = 'MANUAL' AND deleted = 0;
")"
SYSTEM_GRANTS_AFTER="$(mysql_root "
  SELECT COUNT(*) FROM \`${FRESH_DB}\`.core_user_project_roles
  WHERE grant_source = 'SYSTEM_SUPER_ADMIN' AND deleted = 0;
")"
if [[ "${MANUAL_COUNT}" == "2" && "${SYSTEM_GRANTS_AFTER}" == "${SYSTEM_GRANTS_BEFORE}" ]]; then
  pass "多角色台账为两行且系统来源授权未被覆盖"
else
  fail "角色台账或系统来源授权发生异常"
fi

OLD_STATUS="$(request GET "${OLD_EMPLOYEE_TOKEN}" '/api/core/users/me' \
  "${RUNTIME_DIR}/old-token.json")"
if [[ "${OLD_STATUS}" == "401" ]]; then
  pass "角色变化后旧员工会话立即失效"
else
  fail "角色变化后旧员工会话仍可使用"
fi

login 'delivery.engineer' 'Engineer@123' "${RUNTIME_DIR}/employee-login-after.json"
EMPLOYEE_TOKEN="$(json_value "${RUNTIME_DIR}/employee-login-after.json" "(data or {}).get('accessToken')")"
request GET "${EMPLOYEE_TOKEN}" '/api/core/users/me' \
  "${RUNTIME_DIR}/employee-me.json" >/dev/null
if FILE="${RUNTIME_DIR}/employee-me.json" python3 - <<'PY'
import json
import os

payload = json.load(open(os.environ["FILE"], encoding="utf-8"))
assert payload["code"] == "OK", payload
permissions = set(payload["data"]["permissions"])
assert "VISUALIZATION_LIGHTWEIGHT_REQUEST" in permissions, permissions
assert "WORKCENTER_DELIVERY_MANAGE" in permissions, permissions
assert len(permissions) == len(payload["data"]["permissions"]), payload
PY
then
  pass "BIM 与交付角色权限按并集合并且不重复"
else
  fail "多角色权限并集异常"
fi

FORBIDDEN_STATUS="$(request PUT "${EMPLOYEE_TOKEN}" '/api/core/users/2/project-roles' \
  "${RUNTIME_DIR}/employee-update.json" "${MULTI_ROLE_PAYLOAD}")"
if [[ "${FORBIDDEN_STATUS}" == "403" \
  && "$(json_value "${RUNTIME_DIR}/employee-update.json" "payload.get('code')")" == 'CORE_SYSTEM_ROLE_MANAGE_FORBIDDEN' ]]; then
  pass "普通员工不能管理项目角色"
else
  fail "普通员工角色管理边界异常"
fi

if BASE_URL="${BASE_URL}" bash "${ROOT_DIR}/scripts/dev/check-auth2-project-permission-matrix.sh" \
  >"${RUNTIME_DIR}/permission-matrix.log" 2>&1; then
  pass "既有项目经营权限矩阵已适配角色包并通过"
else
  tail -120 "${RUNTIME_DIR}/permission-matrix.log" >&2 || true
  fail "既有项目经营权限矩阵回归失败"
fi

if assert_safe_payloads \
  "${RUNTIME_DIR}/role-options.json" \
  "${RUNTIME_DIR}/updated.json" \
  "${RUNTIME_DIR}/employee-me.json" \
  "${RUNTIME_DIR}/employee-update.json"; then
  pass "角色与权限响应未泄露底层存储或密钥"
else
  fail "角色与权限响应敏感字段扫描失败"
fi

if git -C "${ROOT_DIR}" diff --check; then
  pass "git diff --check 通过"
else
  fail "git diff --check 失败"
fi

[[ "${FAIL}" -eq 0 ]]
