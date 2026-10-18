#!/usr/bin/env bash
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
BACKEND_DIR="${ROOT_DIR}/backend"
DB_CONTAINER="${DB_CONTAINER:-delivery-mysql-collab-g1c-20260717}"
CANDIDATE_PORT="${CANDIDATE_PORT:-18184}"
BASE_URL="http://127.0.0.1:${CANDIDATE_PORT}"
RUNTIME_DIR="$(mktemp -d /tmp/auth-rbac1.XXXXXX)"
RUN_ID="$(date +%Y%m%d%H%M%S)_$$_${RANDOM}"
FRESH_DB="auth_rbac1_fresh_${RUN_ID}"
UPGRADE_DB="auth_rbac1_upgrade_${RUN_ID}"
DB_USER="rbac1_$$_${RANDOM}"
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
    DROP DATABASE IF EXISTS \`${UPGRADE_DB}\`;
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

  printf '\nAUTH-RBAC-1 isolated result: PASS=%s FAIL=%s\n' "${PASS}" "${FAIL}"
  exit "${exit_code}"
}
trap cleanup EXIT INT TERM

json_value() {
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
    "all": all,
    "any": any,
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
  local token="$1"
  local path="$2"
  local output="$3"
  curl -sS --connect-timeout 2 --max-time 10 \
    -H "Authorization: Bearer ${token}" \
    "${BASE_URL}${path}" >"${output}"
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

printf 'AUTH-RBAC-1 global role template isolated gate\n'
cd "${ROOT_DIR}"

if [[ -z "${DB_ROOT_PASSWORD}" ]]; then
  fail "无法取得隔离 MySQL 凭据"
  exit 1
fi
if [[ "$(docker inspect -f '{{.State.Running}}' "${DB_CONTAINER}")" != "true" ]]; then
  fail "隔离 MySQL 容器未运行"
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
  CREATE DATABASE \`${UPGRADE_DB}\` CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci;
  CREATE USER '${DB_USER}'@'%' IDENTIFIED BY '${DB_PASSWORD}';
  GRANT ALL PRIVILEGES ON \`${FRESH_DB}\`.* TO '${DB_USER}'@'%';
  GRANT ALL PRIVILEGES ON \`${UPGRADE_DB}\`.* TO '${DB_USER}'@'%';
"
pass "fresh、upgrade 隔离库和受限账号已创建"

DB_PORT="$(docker port "${DB_CONTAINER}" 3306/tcp | sed -nE 's#.*:([0-9]+)$#\1#p' | head -1)"
JDBC_SUFFIX='?useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=UTC&characterEncoding=utf8'
export AUTH_RBAC1_FRESH_URL="jdbc:mysql://127.0.0.1:${DB_PORT}/${FRESH_DB}${JDBC_SUFFIX}"
export AUTH_RBAC1_UPGRADE_URL="jdbc:mysql://127.0.0.1:${DB_PORT}/${UPGRADE_DB}${JDBC_SUFFIX}"
export AUTH_RBAC1_TEST_USERNAME="${DB_USER}"
export AUTH_RBAC1_TEST_PASSWORD="${DB_PASSWORD}"

if "${BACKEND_DIR}/mvnw" -f "${BACKEND_DIR}/pom.xml" \
  -pl delivery-app -am \
  -Dtest=DataHubProjectRoleTemplateMigrationContractTest,DataHubProjectRoleTemplateMigrationMysqlIntegrationTest,ProjectRoleTemplateApplicationServiceTest \
  -Dsurefire.failIfNoSpecifiedTests=false test; then
  pass "V66 契约、fresh/upgrade MySQL 和应用服务测试通过"
else
  fail "AUTH-RBAC-1 指定测试失败"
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
unzip -Z1 "${APP_JAR}" >"${RUNTIME_DIR}/jar-entries.txt"
if grep -Fxq \
  'BOOT-INF/classes/db/migration/V66__datahub_global_project_role_templates.sql' \
  "${RUNTIME_DIR}/jar-entries.txt"; then
  pass "统一候选 JAR 包含 V66"
else
  fail "统一候选 JAR 缺少 V66"
  exit 1
fi

cat >"${RUNTIME_DIR}/candidate.properties" <<EOF
server.port=${CANDIDATE_PORT}
spring.datasource.url=${AUTH_RBAC1_FRESH_URL}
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
  pass "18184 统一候选健康"
else
  tail -120 "${RUNTIME_DIR}/candidate.log" >&2 || true
  fail "18184 统一候选未健康启动"
  exit 1
fi

login 'admin' '123456' "${RUNTIME_DIR}/admin-login.json"
ADMIN_TOKEN="$(json_value "${RUNTIME_DIR}/admin-login.json" "(data or {}).get('accessToken')")"
if [[ -n "${ADMIN_TOKEN}" ]]; then
  pass "持久化 SUPER_ADMIN 隔离登录成功"
else
  fail "隔离超级管理员登录失败"
  exit 1
fi

request "${ADMIN_TOKEN}" '/api/core/project-role-templates' "${RUNTIME_DIR}/templates.json"
request "${ADMIN_TOKEN}" '/api/core/project-role-templates/BIM_LEAD' "${RUNTIME_DIR}/bim-lead.json"
request "${ADMIN_TOKEN}" '/api/core/project-permissions' "${RUNTIME_DIR}/permissions.json"
if FILE="${RUNTIME_DIR}/templates.json" python3 - <<'PY'
import json
import os

payload = json.load(open(os.environ["FILE"], encoding="utf-8"))
assert payload["code"] == "OK", payload
rows = payload["data"]
assert [row["code"] for row in rows] == [
    "PROJECT_OWNER", "BIM_LEAD", "DELIVERY_MEMBER", "PARTICIPANT", "OBSERVER"
], rows
assert all(row["type"] == "SYSTEM_DEFAULT" for row in rows), rows
assert all(row["status"] == "ACTIVE" for row in rows), rows
assert all(row["protected"] is True for row in rows), rows
assert next(row for row in rows if row["code"] == "PROJECT_OWNER")["assignmentCount"] > 0
PY
then
  pass "五个模板按固定顺序返回且兼容旧授权计数"
else
  fail "角色模板目录响应不符合契约"
fi
if [[ "$(json_value "${RUNTIME_DIR}/bim-lead.json" "data.get('code')")" == 'BIM_LEAD' \
  && "$(json_value "${RUNTIME_DIR}/permissions.json" "len(data)")" -gt 0 ]]; then
  pass "模板详情与权限目录可读"
else
  fail "模板详情或权限目录异常"
fi

login 'delivery.engineer' 'Engineer@123' "${RUNTIME_DIR}/employee-login.json"
EMPLOYEE_TOKEN="$(json_value "${RUNTIME_DIR}/employee-login.json" "(data or {}).get('accessToken')")"
request "${EMPLOYEE_TOKEN}" '/api/core/project-role-templates' "${RUNTIME_DIR}/employee-templates.json"
if [[ "$(json_value "${RUNTIME_DIR}/employee-templates.json" "payload.get('code')")" == 'CORE_SYSTEM_ROLE_MANAGE_FORBIDDEN' ]]; then
  pass "普通员工读取全局模板被后端 403 边界拒绝"
else
  fail "普通员工越权读取了全局模板"
fi

if assert_safe_payloads \
  "${RUNTIME_DIR}/templates.json" \
  "${RUNTIME_DIR}/bim-lead.json" \
  "${RUNTIME_DIR}/permissions.json" \
  "${RUNTIME_DIR}/employee-templates.json"; then
  pass "角色接口响应未泄露敏感定位或底层实现"
else
  fail "角色接口响应敏感字段扫描失败"
fi

if git -C "${ROOT_DIR}" diff --check; then
  pass "git diff --check 通过"
else
  fail "git diff --check 失败"
fi

[[ "${FAIL}" -eq 0 ]]
