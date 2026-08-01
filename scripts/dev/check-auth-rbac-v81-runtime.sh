#!/usr/bin/env bash
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
BACKEND_DIR="${ROOT_DIR}/backend"
FRONTEND_DIR="${ROOT_DIR}/frontend"
RUN_ID="$(date +%Y%m%d%H%M%S)_$$_${RANDOM}"
MYSQL_CONTAINER="delivery-auth-rbac-v81-${RUN_ID}"
DB_NAME="auth_rbac_v81_runtime_${RUN_ID}"
DB_USER="auth_v81_$$_${RANDOM}"
ROOT_PASSWORD="$(openssl rand -hex 24)"
DB_PASSWORD="$(openssl rand -hex 24)"
CANDIDATE_PORT="${CANDIDATE_PORT:-18184}"
FRONTEND_PORT="${FRONTEND_PORT:-5174}"
BASE_URL="http://127.0.0.1:${CANDIDATE_PORT}"
FRONTEND_URL="http://127.0.0.1:${FRONTEND_PORT}"
RUNTIME_DIR="$(mktemp -d /tmp/auth-rbac-v81.XXXXXX)"
SCREENSHOT_DIR="${ROOT_DIR}/tmp/auth-rbac-v81"
CANDIDATE_PID=""
FRONTEND_PID=""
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

cleanup() {
  local exit_code=$?
  trap - EXIT INT TERM
  stop_pid "${FRONTEND_PID}"
  stop_pid "${CANDIDATE_PID}"
  docker rm -f "${MYSQL_CONTAINER}" >/dev/null 2>&1 || true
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

  if [[ -z "$(listener_pid "${CANDIDATE_PORT}")" \
    && -z "$(listener_pid "${FRONTEND_PORT}")" ]] \
    && ! docker ps -a --format '{{.Names}}' | grep -Fxq "${MYSQL_CONTAINER}"; then
    pass "候选端口和一次性 MySQL 已清理"
  else
    fail "候选资源清理不完整"
    exit_code=1
  fi

  printf '\nAUTH-RBAC V81 runtime result: PASS=%s FAIL=%s\n' "${PASS}" "${FAIL}"
  exit "${exit_code}"
}
trap cleanup EXIT INT TERM

mysql_root() {
  docker exec -e MYSQL_PWD="${ROOT_PASSWORD}" "${MYSQL_CONTAINER}" \
    mysql --default-character-set=utf8mb4 -uroot -N -B -e "$1"
}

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
    "any": any,
    "all": all,
}
value = eval(os.environ["EXPR"], scope, scope)
if isinstance(value, bool):
    print("true" if value else "false")
elif value is not None:
    print(value)
PY
}

request() {
  local method="$1"
  local token="$2"
  local path="$3"
  local output="$4"
  local payload="${5:-}"
  local args=(
    -sS --connect-timeout 2 --max-time 15
    -o "${output}" -w '%{http_code}'
    -X "${method}"
  )
  if [[ -n "${token}" ]]; then
    args+=(-H "Authorization: Bearer ${token}")
  fi
  if [[ -n "${payload}" ]]; then
    args+=(-H 'Content-Type: application/json' -d "${payload}")
  fi
  curl "${args[@]}" "${BASE_URL}${path}"
}

login() {
  local username="$1"
  local password="$2"
  local output="$3"
  request POST "" '/api/core/auth/login' "${output}" \
    "{\"username\":\"${username}\",\"password\":\"${password}\"}" >/dev/null
}

preview_change() {
  local token="$1"
  local change="$2"
  local prefix="$3"
  local status
  status="$(request POST "${token}" '/api/core/authorization-changes:preview' \
    "${RUNTIME_DIR}/${prefix}-preview.json" "${change}")"
  [[ "${status}" == "200" ]] || return 1
  json_value "${RUNTIME_DIR}/${prefix}-preview.json" "data.get('changeToken')"
}

commit_change() {
  local token="$1"
  local change_token="$2"
  local change="$3"
  local prefix="$4"
  local commit_payload
  commit_payload="$(CHANGE="${change}" CHANGE_TOKEN="${change_token}" python3 - <<'PY'
import json
import os

print(json.dumps({
    "changeToken": os.environ["CHANGE_TOKEN"],
    "change": json.loads(os.environ["CHANGE"]),
}, ensure_ascii=False))
PY
)"
  request POST "${token}" '/api/core/authorization-changes:commit' \
    "${RUNTIME_DIR}/${prefix}-commit.json" "${commit_payload}"
}

preview_and_commit() {
  local token="$1"
  local change="$2"
  local prefix="$3"
  local change_token status
  change_token="$(preview_change "${token}" "${change}" "${prefix}")"
  [[ -n "${change_token}" ]] || return 1
  status="$(commit_change "${token}" "${change_token}" "${change}" "${prefix}")"
  [[ "${status}" == "200" ]]
}

wait_for_url() {
  local url="$1"
  local pid="$2"
  for _ in {1..180}; do
    if curl -fsS --connect-timeout 1 --max-time 3 "${url}" >/dev/null 2>&1; then
      return 0
    fi
    if [[ -n "${pid}" ]] && ! kill -0 "${pid}" >/dev/null 2>&1; then
      return 1
    fi
    sleep 1
  done
  return 1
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

printf 'AUTH-RBAC V81 unified authorization runtime gate\n'

for port in "${CANDIDATE_PORT}" "${FRONTEND_PORT}"; do
  if [[ -n "$(listener_pid "${port}")" ]]; then
    fail "候选端口 ${port} 已被占用"
    exit 1
  fi
done
pass "18184 与前端候选端口可用"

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

docker run -d --rm \
  --name "${MYSQL_CONTAINER}" \
  -p 127.0.0.1::3306 \
  -e MYSQL_ROOT_PASSWORD="${ROOT_PASSWORD}" \
  mysql:8.4 >"${RUNTIME_DIR}/mysql-container-id"

for _ in {1..120}; do
  mysql_root 'SELECT 1;' >/dev/null 2>&1 && break
  sleep 0.5
done
if ! mysql_root 'SELECT 1;' >/dev/null 2>&1; then
  fail "一次性 MySQL 8.4 未健康启动"
  exit 1
fi

mysql_root "
  CREATE DATABASE \`${DB_NAME}\`
    CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci;
  CREATE USER '${DB_USER}'@'%' IDENTIFIED BY '${DB_PASSWORD}';
  GRANT ALL PRIVILEGES ON \`${DB_NAME}\`.* TO '${DB_USER}'@'%';
"
DB_PORT="$(docker port "${MYSQL_CONTAINER}" 3306/tcp \
  | sed -nE 's#.*:([0-9]+)$#\1#p' | head -1)"
JDBC_URL="jdbc:mysql://127.0.0.1:${DB_PORT}/${DB_NAME}?useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=UTC&characterEncoding=utf8"
pass "一次性 MySQL 与受限候选账号已创建"

APP_JAR="${BACKEND_DIR}/delivery-app/target/delivery-app-1.0.0-SNAPSHOT.jar"
if [[ ! -f "${APP_JAR}" ]]; then
  fail "统一候选 JAR 不存在，请先完成后端构建"
  exit 1
fi
unzip -Z1 "${APP_JAR}" >"${RUNTIME_DIR}/jar-entries.txt"
for migration in \
  V79__unified_authorization_inheritance_and_denials.sql \
  V80__organization_management_role_concurrency.sql \
  V81__project_role_template_concurrency.sql; do
  if ! grep -Fq "BOOT-INF/classes/db/migration/${migration}" "${RUNTIME_DIR}/jar-entries.txt"; then
    fail "统一候选 JAR 缺少 ${migration}"
    exit 1
  fi
done
pass "统一候选 JAR 包含 V79-V81"

cat >"${RUNTIME_DIR}/candidate.properties" <<EOF
server.port=${CANDIDATE_PORT}
spring.datasource.url=${JDBC_URL}
spring.datasource.username=${DB_USER}
spring.datasource.password=${DB_PASSWORD}
spring.flyway.enabled=true
spring.flyway.clean-disabled=true
spring.task.scheduling.enabled=false
delivery.asset.nas-scan-patrol.enabled=false
delivery.storage.objectification.worker.enabled=false
delivery.storage.objectification.autopilot.enabled=false
delivery.storage.minio.enabled=false
delivery.mobile.enabled=false
delivery.mobile.development-password-login.enabled=false
delivery.collaboration.messaging.enabled=false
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
if wait_for_url "${BASE_URL}/actuator/health" "${CANDIDATE_PID}"; then
  pass "18184 统一候选健康"
else
  tail -160 "${RUNTIME_DIR}/candidate.log" >&2 || true
  fail "18184 统一候选未健康启动"
  exit 1
fi

if [[ "$(mysql_root "
  SELECT CONCAT(MAX(CAST(version AS UNSIGNED)), ':', SUM(success = 0))
  FROM \`${DB_NAME}\`.flyway_schema_history WHERE version IS NOT NULL;
")" == '81:0' ]]; then
  pass "运行态隔离库 fresh V1→V81 成功"
else
  fail "运行态隔离库没有停在 V81"
  exit 1
fi

login admin 123456 "${RUNTIME_DIR}/admin-login.json"
ADMIN_TOKEN="$(json_value "${RUNTIME_DIR}/admin-login.json" "(data or {}).get('accessToken')")"
if [[ -n "${ADMIN_TOKEN}" ]]; then
  pass "持久化超级管理员登录成功"
else
  fail "超级管理员登录失败"
  exit 1
fi

MANAGER_PASSWORD="$(openssl rand -base64 24 | tr -d '=+/')Aa1!"
WORKER_PASSWORD="$(openssl rand -base64 24 | tr -d '=+/')Aa1!"
MANAGER_CREATE="{\"username\":\"auth.manager\",\"phoneNumber\":\"13900000001\",\"displayName\":\"权限经理\",\"departmentName\":\"经营管理部\",\"password\":\"${MANAGER_PASSWORD}\"}"
WORKER_CREATE="{\"username\":\"auth.worker\",\"phoneNumber\":\"13900000002\",\"displayName\":\"项目员工\",\"departmentName\":\"项目执行部\",\"password\":\"${WORKER_PASSWORD}\"}"
if [[ "$(request POST "${ADMIN_TOKEN}" '/api/core/users' "${RUNTIME_DIR}/manager-create.json" "${MANAGER_CREATE}")" == "200" \
  && "$(request POST "${ADMIN_TOKEN}" '/api/core/users' "${RUNTIME_DIR}/worker-create.json" "${WORKER_CREATE}")" == "200" ]]; then
  MANAGER_ID="$(json_value "${RUNTIME_DIR}/manager-create.json" "data.get('userId')")"
  WORKER_ID="$(json_value "${RUNTIME_DIR}/worker-create.json" "data.get('userId')")"
  pass "隔离管理层与普通员工夹具已通过正式接口创建"
else
  fail "隔离员工创建失败"
  exit 1
fi

request GET "${ADMIN_TOKEN}" '/api/core/organization-units/authorization' \
  "${RUNTIME_DIR}/organizations.json" >/dev/null
MANAGEMENT_ORG_ID="$(json_value "${RUNTIME_DIR}/organizations.json" \
  "next(row['organizationUnitId'] for row in data if row['name'] == '经营管理部')")"
ORG_CHANGE="{\"changeType\":\"ORGANIZATION_MANAGEMENT\",\"targetUserId\":null,\"assignments\":[],\"projectDenials\":[],\"permissionDenials\":[],\"targetOrganizationUnitId\":${MANAGEMENT_ORG_ID},\"managementEnabled\":true,\"systemRoleCodes\":[],\"roleTemplate\":null}"
if preview_and_commit "${ADMIN_TOKEN}" "${ORG_CHANGE}" organization-management; then
  pass "部门管理身份经预览与确认后生效"
else
  fail "部门管理身份变更失败"
  exit 1
fi

login auth.manager "${MANAGER_PASSWORD}" "${RUNTIME_DIR}/manager-login.json"
MANAGER_TOKEN="$(json_value "${RUNTIME_DIR}/manager-login.json" "(data or {}).get('accessToken')")"
request GET "${MANAGER_TOKEN}" '/api/core/users/me' "${RUNTIME_DIR}/manager-me.json" >/dev/null
if FILE="${RUNTIME_DIR}/manager-me.json" python3 - <<'PY'
import json
import os

payload = json.load(open(os.environ["FILE"], encoding="utf-8"))
assert payload["code"] == "OK", payload
data = payload["data"]
assert "COMPANY_MANAGEMENT" in data["systemRoleCodes"], data
assert {row["id"] for row in data["projects"]} == {1, 2}, data
PY
then
  pass "直属管理部门员工动态拥有全部有效项目"
else
  fail "公司管理层全项目授权异常"
fi

MULTI_ROLE_CHANGE="{\"changeType\":\"EMPLOYEE_PROJECT_ROLES\",\"targetUserId\":${WORKER_ID},\"assignments\":[{\"projectId\":1,\"roleCodes\":[\"BIM_LEAD\",\"DELIVERY_MEMBER\"]}],\"projectDenials\":[],\"permissionDenials\":[],\"targetOrganizationUnitId\":null,\"managementEnabled\":null,\"systemRoleCodes\":[],\"roleTemplate\":null}"
if preview_and_commit "${MANAGER_TOKEN}" "${MULTI_ROLE_CHANGE}" manager-multi-role; then
  pass "管理层可为普通员工配置同项目多个角色"
else
  fail "管理层项目角色管理失败"
  exit 1
fi

SYSTEM_ROLE_CHANGE="{\"changeType\":\"EMPLOYEE_SYSTEM_ROLES\",\"targetUserId\":${WORKER_ID},\"assignments\":[],\"projectDenials\":[],\"permissionDenials\":[],\"targetOrganizationUnitId\":null,\"managementEnabled\":null,\"systemRoleCodes\":[\"COMPANY_MANAGEMENT\"],\"roleTemplate\":null}"
SYSTEM_ROLE_STATUS="$(request POST "${MANAGER_TOKEN}" '/api/core/authorization-changes:preview' \
  "${RUNTIME_DIR}/manager-system-role-forbidden.json" "${SYSTEM_ROLE_CHANGE}")"
if [[ "${SYSTEM_ROLE_STATUS}" == "403" ]]; then
  pass "公司管理层不能越权修改系统角色"
else
  fail "系统角色管理边界异常"
fi

login auth.worker "${WORKER_PASSWORD}" "${RUNTIME_DIR}/worker-login.json"
WORKER_TOKEN="$(json_value "${RUNTIME_DIR}/worker-login.json" "(data or {}).get('accessToken')")"
request GET "${WORKER_TOKEN}" '/api/core/users/me' "${RUNTIME_DIR}/worker-me.json" >/dev/null
if FILE="${RUNTIME_DIR}/worker-me.json" python3 - <<'PY'
import json
import os

payload = json.load(open(os.environ["FILE"], encoding="utf-8"))
permissions = set(payload["data"]["permissions"])
assert "VISUALIZATION_LIGHTWEIGHT_REQUEST" in permissions, permissions
assert "WORKCENTER_DELIVERY_MANAGE" in permissions, permissions
assert len(permissions) == len(payload["data"]["permissions"]), payload
PY
then
  pass "多个项目角色权限取并集且不重复"
else
  fail "项目角色权限并集异常"
fi

DENIAL_CHANGE="{\"changeType\":\"EMPLOYEE_DENIALS\",\"targetUserId\":${MANAGER_ID},\"assignments\":[],\"projectDenials\":[{\"projectId\":2,\"reason\":\"隔离验证个人项目禁用\"}],\"permissionDenials\":[{\"permissionCode\":\"VISUALIZATION_LIGHTWEIGHT_SHARE\",\"projectId\":1,\"reason\":\"隔离验证个人功能禁用\"}],\"targetOrganizationUnitId\":null,\"managementEnabled\":null,\"systemRoleCodes\":[],\"roleTemplate\":null}"
if preview_and_commit "${ADMIN_TOKEN}" "${DENIAL_CHANGE}" manager-denials; then
  pass "管理层个人禁用项经预览与确认后生效"
else
  fail "管理层个人禁用项变更失败"
  exit 1
fi

if [[ "$(request GET "${MANAGER_TOKEN}" '/api/core/users/me' "${RUNTIME_DIR}/manager-old-token.json")" == "401" ]]; then
  pass "个人禁用变更后旧会话立即失效"
else
  fail "个人禁用变更后旧会话仍有效"
fi

login auth.manager "${MANAGER_PASSWORD}" "${RUNTIME_DIR}/manager-relogin.json"
MANAGER_TOKEN="$(json_value "${RUNTIME_DIR}/manager-relogin.json" "(data or {}).get('accessToken')")"
request GET "${MANAGER_TOKEN}" '/api/core/users/me' "${RUNTIME_DIR}/manager-me-denied.json" >/dev/null
if FILE="${RUNTIME_DIR}/manager-me-denied.json" python3 - <<'PY'
import json
import os

payload = json.load(open(os.environ["FILE"], encoding="utf-8"))
data = payload["data"]
assert {row["id"] for row in data["projects"]} == {1}, data
assert "VISUALIZATION_LIGHTWEIGHT_SHARE" not in set(data["permissions"]), data
PY
then
  pass "管理层全项目授权可被个人项目/功能禁用项精确扣减"
else
  fail "个人禁用项没有按最终决策扣减"
fi

ADMIN_DENIAL_CHANGE="{\"changeType\":\"EMPLOYEE_DENIALS\",\"targetUserId\":1,\"assignments\":[],\"projectDenials\":[{\"projectId\":2,\"reason\":\"隔离验证超级管理员不受禁用影响\"}],\"permissionDenials\":[],\"targetOrganizationUnitId\":null,\"managementEnabled\":null,\"systemRoleCodes\":[],\"roleTemplate\":null}"
ADMIN_DENIAL_STATUS="$(request POST "${ADMIN_TOKEN}" '/api/core/authorization-changes:preview' \
  "${RUNTIME_DIR}/admin-denial-preview.json" "${ADMIN_DENIAL_CHANGE}")"
if [[ "${ADMIN_DENIAL_STATUS}" == "400" \
  && "$(json_value "${RUNTIME_DIR}/admin-denial-preview.json" "payload.get('code')")" == 'CORE_SUPER_ADMIN_DENIAL_FORBIDDEN' ]]; then
  pass "超级管理员无意义的个人禁用配置关闭失败"
else
  fail "超级管理员禁用项边界异常"
fi
request GET "${ADMIN_TOKEN}" '/api/core/users/me' "${RUNTIME_DIR}/admin-me.json" >/dev/null
if [[ "$(json_value "${RUNTIME_DIR}/admin-me.json" "set(row['id'] for row in data['projects']) == {1, 2} and 'SUPER_ADMIN' in data['systemRoleCodes']")" == "true" ]]; then
  pass "超级管理员保持平台最高权限且不受个人禁用项影响"
else
  fail "超级管理员最高权限语义异常"
fi

ROLE_TEMPLATE_CHANGE="{\"changeType\":\"PROJECT_ROLE_TEMPLATE\",\"targetUserId\":null,\"assignments\":[],\"projectDenials\":[],\"permissionDenials\":[],\"targetOrganizationUnitId\":null,\"managementEnabled\":null,\"systemRoleCodes\":[],\"roleTemplate\":{\"code\":\"AUTH_FIELD_VIEWER\",\"name\":\"现场查看\",\"description\":\"隔离运行态角色\",\"status\":\"ACTIVE\",\"permissions\":[{\"permissionCode\":\"DATA_STEWARD_FILE_READ\",\"dataScope\":\"PROJECT\"}]}}"
if preview_and_commit "${MANAGER_TOKEN}" "${ROLE_TEMPLATE_CHANGE}" custom-role-template; then
  request GET "${MANAGER_TOKEN}" '/api/core/project-role-templates' \
    "${RUNTIME_DIR}/templates.json" >/dev/null
  if [[ "$(json_value "${RUNTIME_DIR}/templates.json" "any(row['code'] == 'AUTH_FIELD_VIEWER' and not row['protected'] for row in data)")" == "true" ]]; then
    pass "公司管理层可创建受控自定义项目角色模板"
  else
    fail "自定义项目角色模板未出现在权威目录"
  fi
else
  fail "自定义项目角色模板变更失败"
fi

CHANGE_A="{\"changeType\":\"EMPLOYEE_PROJECT_ROLES\",\"targetUserId\":${WORKER_ID},\"assignments\":[{\"projectId\":1,\"roleCodes\":[\"OBSERVER\"]}],\"projectDenials\":[],\"permissionDenials\":[],\"targetOrganizationUnitId\":null,\"managementEnabled\":null,\"systemRoleCodes\":[],\"roleTemplate\":null}"
CHANGE_B="{\"changeType\":\"EMPLOYEE_PROJECT_ROLES\",\"targetUserId\":${WORKER_ID},\"assignments\":[{\"projectId\":1,\"roleCodes\":[\"PARTICIPANT\"]}],\"projectDenials\":[],\"permissionDenials\":[],\"targetOrganizationUnitId\":null,\"managementEnabled\":null,\"systemRoleCodes\":[],\"roleTemplate\":null}"
TOKEN_A="$(preview_change "${ADMIN_TOKEN}" "${CHANGE_A}" conflict-a)"
TOKEN_B="$(preview_change "${ADMIN_TOKEN}" "${CHANGE_B}" conflict-b)"
if [[ "$(commit_change "${ADMIN_TOKEN}" "${TOKEN_A}" "${CHANGE_A}" conflict-a)" == "200" \
  && "$(commit_change "${ADMIN_TOKEN}" "${TOKEN_B}" "${CHANGE_B}" conflict-b)" == "409" \
  && "$(json_value "${RUNTIME_DIR}/conflict-b-commit.json" "payload.get('code')")" == 'CORE_AUTHORIZATION_VERSION_CONFLICT' ]]; then
  pass "并发授权冲突返回稳定 409，不覆盖先完成的变更"
else
  fail "授权并发冲突门禁异常"
fi

BOGUS_COMMIT="$(CHANGE="${CHANGE_A}" python3 - <<'PY'
import json
import os
print(json.dumps({"changeToken": "invalid", "change": json.loads(os.environ["CHANGE"])}))
PY
)"
if [[ "$(request POST "${ADMIN_TOKEN}" '/api/core/authorization-changes:commit' \
  "${RUNTIME_DIR}/bogus-commit.json" "${BOGUS_COMMIT}")" == "400" ]]; then
  pass "没有有效预览令牌的直接提交关闭失败"
else
  fail "授权确认令牌门禁异常"
fi

if assert_safe_payloads \
  "${RUNTIME_DIR}/manager-me.json" \
  "${RUNTIME_DIR}/worker-me.json" \
  "${RUNTIME_DIR}/manager-me-denied.json" \
  "${RUNTIME_DIR}/templates.json"; then
  pass "授权接口响应未泄露底层存储、密钥或 SQL"
else
  fail "授权接口敏感字段扫描失败"
fi

mkdir -p "${SCREENSHOT_DIR}"
(
  cd "${FRONTEND_DIR}"
  VITE_API_PROXY_TARGET="${BASE_URL}" VITE_FRONTEND_PORT="${FRONTEND_PORT}" \
    nohup pnpm dev --host 127.0.0.1 \
    >"${RUNTIME_DIR}/frontend.log" 2>&1 &
  echo $! >"${RUNTIME_DIR}/frontend.pid"
)
FRONTEND_PID="$(cat "${RUNTIME_DIR}/frontend.pid")"
if wait_for_url "${FRONTEND_URL}/login" "${FRONTEND_PID}"; then
  pass "5174 DataHub 候选前端健康"
else
  tail -120 "${RUNTIME_DIR}/frontend.log" >&2 || true
  fail "DataHub 候选前端未启动"
  exit 1
fi

if NODE_PATH="/Users/vc/.cache/codex-runtimes/codex-primary-runtime/dependencies/node/node_modules" \
  FRONTEND_URL="${FRONTEND_URL}" SCREENSHOT_DIR="${SCREENSHOT_DIR}" \
  ADMIN_USERNAME=admin ADMIN_PASSWORD=123456 \
  /Users/vc/.cache/codex-runtimes/codex-primary-runtime/dependencies/node/bin/node <<'JS'
const { chromium } = require('playwright');
const fs = require('fs');

(async () => {
  const browser = await chromium.launch({ headless: true });
  const sizes = [
    { name: 'mobile-375', width: 375, height: 812 },
    { name: 'tablet-820', width: 820, height: 1180 },
    { name: 'desktop-1440', width: 1440, height: 900 }
  ];

  for (const size of sizes) {
    const context = await browser.newContext({ viewport: size });
    const page = await context.newPage();
    await page.goto(`${process.env.FRONTEND_URL}/login?fresh=1`, { waitUntil: 'networkidle' });
    await page.getByPlaceholder('请输入手机号或用户名').fill(process.env.ADMIN_USERNAME);
    await page.getByPlaceholder('请输入密码').fill(process.env.ADMIN_PASSWORD);
    await page.getByRole('button', { name: '登录', exact: true }).click();
    await page.waitForURL(/data-steward|access-pending/, { timeout: 20000 });
    await page.goto(`${process.env.FRONTEND_URL}/admin/employees`, { waitUntil: 'networkidle' });
    await page.getByRole('heading', { name: '角色与权限' }).waitFor({ state: 'visible' });
    await page.getByText('员工授权', { exact: true }).first().waitFor({ state: 'visible' });

    const overflow = await page.evaluate(() => ({
      viewport: window.innerWidth,
      document: document.documentElement.scrollWidth,
      body: document.body.scrollWidth
    }));
    if (overflow.document > overflow.viewport || overflow.body > overflow.viewport) {
      throw new Error(`${size.name} horizontal overflow: ${JSON.stringify(overflow)}`);
    }

    await page.getByText('角色模板', { exact: true }).first().click();
    await page.locator('.authorization-panel:visible strong:visible')
      .filter({ hasText: /^项目负责人$/ }).first().waitFor({ state: 'visible' });
    await page.getByText('部门与管理层', { exact: true }).first().click();
    await page.locator('.authorization-panel:visible strong:visible')
      .filter({ hasText: /^经营管理部$/ }).first().waitFor({ state: 'visible' });
    await page.getByText('员工授权', { exact: true }).first().click();

    if (size.width <= 760) {
      await page.getByRole('button', { name: '配置权限' }).first().click();
      const drawer = page.locator(
        '.authorization-drawer.el-drawer:visible, .authorization-drawer:visible .el-drawer'
      ).first();
      await drawer.waitFor({ state: 'visible' });
      await page.waitForTimeout(450);
      const box = await drawer.boundingBox();
      if (!box || box.width > size.width + 1 || box.x < -1 || box.x + box.width > size.width + 1) {
        throw new Error(`${size.name} drawer exceeds viewport: ${JSON.stringify(box)}`);
      }
    }

    const screenshot = `${process.env.SCREENSHOT_DIR}/${size.name}.png`;
    await page.screenshot({ path: screenshot, fullPage: true });
    if (!fs.existsSync(screenshot) || fs.statSync(screenshot).size < 20000) {
      throw new Error(`${size.name} screenshot is blank or incomplete`);
    }
    await context.close();
  }
  await browser.close();
})().catch((error) => {
  console.error(error);
  process.exit(1);
});
JS
then
  pass "375/820/1440 三档页面、抽屉与横向溢出验收通过"
else
  fail "响应式浏览器验收失败"
fi

if git -C "${ROOT_DIR}" diff --check; then
  pass "git diff --check 通过"
else
  fail "git diff --check 失败"
fi

[[ "${FAIL}" -eq 0 ]]
