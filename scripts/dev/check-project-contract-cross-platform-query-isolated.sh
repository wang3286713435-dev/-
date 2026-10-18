#!/usr/bin/env bash
# PROJECT-CONTRACT-1A: DataHub, Collaboration and Mobile read one authoritative contract snapshot.
set -euo pipefail

umask 077

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
BACKEND_DIR="${ROOT_DIR}/backend"
CONTRACT_DIR="${ROOT_DIR}/packages/platform-contracts"
APP_JAR="${APP_JAR:-${BACKEND_DIR}/delivery-app/target/delivery-app-1.0.0-SNAPSHOT.jar}"
CANDIDATE_PORT="${CANDIDATE_PORT:-18184}"
BASE_URL="http://127.0.0.1:${CANDIDATE_PORT}"
FORMAL_DB_CONTAINER="${FORMAL_DB_CONTAINER:-delivery-mysql}"
FORMAL_DB="${FORMAL_DB:-delivery_platform}"
RUN_ID="$(date +%Y%m%d%H%M%S)_$$_${RANDOM}"
CONTAINER="delivery-project-contract-query-${RUN_ID}"
DB_NAME="project_contract_query_${RUN_ID}"
DB_USER="pcq_$$_${RANDOM}"
ROOT_PASSWORD="$(openssl rand -hex 24)"
DB_PASSWORD="$(openssl rand -hex 24)"
RUNTIME_DIR="$(mktemp -d /tmp/project-contract-query.XXXXXX)"
CANDIDATE_PID=""
FORMAL_PID=""
FORMAL_JAR=""
FORMAL_SHA=""
FORMAL_DB_PASSWORD=""
FORMAL_DB_SNAPSHOT=""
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

mysql_root() {
  docker exec -e MYSQL_PWD="${ROOT_PASSWORD}" "${CONTAINER}" \
    mysql --default-character-set=utf8mb4 -uroot -N -B -e "$1"
}

mysql_candidate() {
  docker exec -e MYSQL_PWD="${DB_PASSWORD}" "${CONTAINER}" \
    mysql --default-character-set=utf8mb4 -u"${DB_USER}" -N -B "${DB_NAME}" -e "$1"
}

formal_query() {
  docker exec -e MYSQL_PWD="${FORMAL_DB_PASSWORD}" "${FORMAL_DB_CONTAINER}" \
    mysql --default-character-set=utf8mb4 -uroot -N -B "${FORMAL_DB}" -e "$1"
}

formal_snapshot() {
  local stage_count="missing"
  if [[ "$(formal_query "SELECT COUNT(*) FROM information_schema.tables WHERE table_schema=DATABASE() AND table_name='core_project_payment_stages';")" == "1" ]]; then
    stage_count="$(formal_query "SELECT COUNT(*) FROM core_project_payment_stages;")"
  fi
  {
    formal_query "SELECT CONCAT(COALESCE(MAX(CAST(version AS UNSIGNED)),0), ':', SUM(success=0)) FROM flyway_schema_history WHERE version IS NOT NULL;"
    formal_query "SELECT CONCAT(COUNT(*), ':', COALESCE(SUM(deleted=0),0)) FROM core_project_business_profiles;"
    printf 'stages=%s\n' "${stage_count}"
    formal_query "SELECT COUNT(*) FROM core_audit_logs WHERE action_code LIKE 'project.contract.%';"
    formal_query "SELECT CONCAT(autopilot_status, ':', COALESCE(last_outcome_code,'')) FROM data_objectification_autopilot WHERE id=1;"
  } | shasum -a 256 | awk '{print $1}'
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
    "float": float,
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

token_digest() {
  RAW_TOKEN="$1" python3 - <<'PY'
import base64
import hashlib
import os

print(base64.urlsafe_b64encode(
    hashlib.sha256(os.environ["RAW_TOKEN"].encode()).digest()
).decode().rstrip("="))
PY
}

wait_for_url() {
  local url="$1"
  local pid="$2"
  for _ in {1..180}; do
    if curl -fsS --connect-timeout 1 --max-time 3 "${url}" >/dev/null 2>&1; then
      return 0
    fi
    if [[ ! "${pid}" =~ ^[1-9][0-9]*$ ]] || ! kill -0 "${pid}" >/dev/null 2>&1; then
      return 1
    fi
    sleep 1
  done
  return 1
}

request_bearer() {
  local token="$1"
  local path="$2"
  local body_file="$3"
  local header_file="$4"
  curl -sS --connect-timeout 2 --max-time 20 \
    -D "${header_file}" -o "${body_file}" -w '%{http_code}' \
    -H "Authorization: Bearer ${token}" \
    "${BASE_URL}${path}"
}

request_collab() {
  local token="$1"
  local path="$2"
  local body_file="$3"
  local header_file="$4"
  curl -sS --connect-timeout 2 --max-time 20 \
    -D "${header_file}" -o "${body_file}" -w '%{http_code}' \
    -H "X-Collaboration-Session: ${token}" \
    "${BASE_URL}${path}"
}

request_collab_cookie() {
  local cookie_file="$1"
  local path="$2"
  local body_file="$3"
  local header_file="$4"
  curl -sS --connect-timeout 2 --max-time 20 \
    -D "${header_file}" -o "${body_file}" -w '%{http_code}' \
    -b "${cookie_file}" \
    "${BASE_URL}${path}"
}

login_core() {
  local username="$1"
  local password="$2"
  local output="$3"
  local status
  status="$(curl -sS --connect-timeout 2 --max-time 20 \
    -o "${output}" -w '%{http_code}' \
    -H 'Content-Type: application/json' \
    -d "{\"username\":\"${username}\",\"password\":\"${password}\"}" \
    "${BASE_URL}/api/core/auth/login")"
  if [[ "${status}" != "200" ]] || [[ -z "$(json_value "${output}" "(data or {}).get('accessToken')")" ]]; then
    fail "${username} DataHub 登录失败"
    exit 1
  fi
}

login_collaboration() {
  local username="$1"
  local password="$2"
  local cookie_file="$3"
  local output="$4"
  local status
  status="$(curl -sS --connect-timeout 2 --max-time 20 \
    -c "${cookie_file}" -o "${output}" -w '%{http_code}' \
    -H 'Content-Type: application/json' \
    -H "Origin: ${BASE_URL}" \
    -d "{\"loginName\":\"${username}\",\"password\":\"${password}\"}" \
    "${BASE_URL}/api/collaboration/auth/password-login")"
  if [[ "${status}" != '200' ]] || [[ -z "$(json_value "${output}" "data.get('csrfToken')")" ]]; then
    fail "${username} Collaboration 登录失败"
    exit 1
  fi
}

enter_collaboration_project() {
  local project_id="$1"
  local cookie_file="$2"
  local csrf_token="$3"
  local output="$4"
  local status
  status="$(curl -sS --connect-timeout 2 --max-time 20 \
    -o "${output}" -w '%{http_code}' -X POST \
    -b "${cookie_file}" \
    -H "Origin: ${BASE_URL}" \
    -H "X-CSRF-Token: ${csrf_token}" \
    "${BASE_URL}/api/collaboration/projects/${project_id}:enter")"
  if [[ "${status}" != '200' ]]; then
    fail "Collaboration 项目 ${project_id} 进入失败"
    exit 1
  fi
}

assert_private_no_store() {
  local file="$1"
  grep -Eiq '^Cache-Control:.*private' "${file}" \
    && grep -Eiq '^Cache-Control:.*no-store' "${file}"
}

assert_same_contract() {
  FILE_A="$1" FILE_B="$2" FILE_C="$3" python3 - <<'PY'
import json
import os

def data(name):
    payload = json.load(open(os.environ[name], encoding="utf-8"))
    assert payload.get("code") == "OK", payload
    return payload["data"]

a, b, c = data("FILE_A"), data("FILE_B"), data("FILE_C")
assert a == b == c, (a, b, c)
assert a["contractVersion"] == "PROJECT_CONTRACT_QUERY_V1", a
assert len(a["stages"]) == 6, a
PY
}

assert_safe_responses() {
  FILES="$(printf '%s\n' "$@")" python3 - <<'PY'
import os
import re

patterns = [
    r'"bucket"\s*:', r'"objectKey"\s*:', r'"object_key"\s*:',
    r'"storageUri"\s*:', r'"storage_uri"\s*:',
    r'"nasPath"\s*:', r'"logicalPath"\s*:',
    r'"password"\s*:', r'"secret"\s*:', r'\bselect\b.+\bfrom\b',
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

cleanup() {
  local exit_code=$?
  trap - EXIT INT TERM
  stop_pid "${CANDIDATE_PID}"
  for _ in {1..40}; do
    [[ -z "$(listener_pid "${CANDIDATE_PORT}")" ]] && break
    sleep 0.25
  done
  docker rm -f "${CONTAINER}" >/dev/null 2>&1 || true

  if [[ -n "${FORMAL_PID}" ]]; then
    local current_pid current_jar current_sha current_snapshot
    current_pid="$(listener_pid 8080)"
    current_jar="$(process_jar "${current_pid}" 2>/dev/null || true)"
    current_sha=""
    [[ -n "${current_jar}" && -f "${current_jar}" ]] \
      && current_sha="$(shasum -a 256 "${current_jar}" | awk '{print $1}')"
    current_snapshot="$(formal_snapshot 2>/dev/null || true)"
    if [[ "${current_pid}" == "${FORMAL_PID}" \
      && "${current_jar}" == "${FORMAL_JAR}" \
      && "${current_sha}" == "${FORMAL_SHA}" \
      && "${current_snapshot}" == "${FORMAL_DB_SNAPSHOT}" ]] \
      && curl -fsS --connect-timeout 2 --max-time 10 \
        http://127.0.0.1:8080/actuator/health | grep -q '"status":"UP"'; then
      pass "正式 8080、Flyway、合同台账、合同审计与 Autopilot 指纹未变化"
    else
      fail "正式运行或正式数据库只读指纹发生变化"
      exit_code=1
    fi
  fi

  if [[ -z "$(listener_pid "${CANDIDATE_PORT}")" ]] \
    && ! docker ps -a --format '{{.Names}}' | grep -Fxq "${CONTAINER}"; then
    pass "18184、一次性 MySQL、隔离 schema、账号和临时凭据已清理"
  else
    fail "候选资源清理不完整"
    exit_code=1
  fi
  rm -rf "${RUNTIME_DIR}"

  if [[ "${exit_code}" -ne 0 && "${FAIL}" -eq 0 ]]; then
    fail "验收在完整证据链形成前中断"
  fi
  printf '\nPROJECT-CONTRACT-1A isolated result: PASS=%s FAIL=%s\n' "${PASS}" "${FAIL}"
  [[ "${FAIL}" -eq 0 ]] || exit_code=1
  exit "${exit_code}"
}
trap cleanup EXIT INT TERM

printf 'PROJECT-CONTRACT-1A cross-platform isolated query gate\n'

if [[ -n "$(listener_pid "${CANDIDATE_PORT}")" ]]; then
  fail "候选端口 ${CANDIDATE_PORT} 已被占用"
  exit 1
fi
pass "18184 候选端口可用"

FORMAL_PID="$(listener_pid 8080)"
FORMAL_JAR="$(process_jar "${FORMAL_PID}" 2>/dev/null || true)"
FORMAL_DB_PASSWORD="$(docker inspect --format '{{range .Config.Env}}{{println .}}{{end}}' \
  "${FORMAL_DB_CONTAINER}" 2>/dev/null \
  | awk -F= '$1 == "MYSQL_ROOT_PASSWORD" {sub(/^[^=]*=/, ""); print; exit}')"
if [[ -z "${FORMAL_PID}" || -z "${FORMAL_JAR}" || ! -f "${FORMAL_JAR}" \
  || -z "${FORMAL_DB_PASSWORD}" ]]; then
  fail "无法取得正式 8080 与正式数据库只读指纹"
  exit 1
fi
FORMAL_SHA="$(shasum -a 256 "${FORMAL_JAR}" | awk '{print $1}')"
FORMAL_DB_SNAPSHOT="$(formal_snapshot)"
if curl -fsS --connect-timeout 2 --max-time 10 \
  http://127.0.0.1:8080/actuator/health | grep -q '"status":"UP"'; then
  pass "正式 8080 健康，正式数据库和 Autopilot 只读指纹已记录"
else
  fail "正式 8080 不健康"
  exit 1
fi

if [[ ! -f "${APP_JAR}" ]]; then
  fail "统一候选 JAR 不存在，请先完成 clean package"
  exit 1
fi
unzip -Z1 "${APP_JAR}" >"${RUNTIME_DIR}/jar-entries.txt"
for entry in \
  'BOOT-INF/lib/delivery-data-steward-1.0.0-SNAPSHOT.jar' \
  'BOOT-INF/lib/delivery-collaboration-1.0.0-SNAPSHOT.jar' \
  'BOOT-INF/lib/delivery-mobile-1.0.0-SNAPSHOT.jar'; do
  grep -Fxq "${entry}" "${RUNTIME_DIR}/jar-entries.txt" || {
    fail "统一候选 JAR 缺少 ${entry}"
    exit 1
  }
done
pass "统一候选 JAR 同时包含 DataHub、Collaboration 与 Mobile 模块"

docker run -d --rm \
  --name "${CONTAINER}" \
  -p 127.0.0.1::3306 \
  -e MYSQL_ROOT_PASSWORD="${ROOT_PASSWORD}" \
  mysql:8.4 >"${RUNTIME_DIR}/container-id"

MYSQL_READY=false
for _ in {1..120}; do
  if mysql_root 'SELECT 1;' >/dev/null 2>&1; then
    MYSQL_READY=true
    break
  fi
  sleep 0.5
done
if [[ "${MYSQL_READY}" != "true" ]]; then
  docker logs "${CONTAINER}" >&2 || true
  fail "一次性 MySQL 8.4 未健康启动"
  exit 1
fi

mysql_root "
  SET GLOBAL log_bin_trust_function_creators = 1;
  CREATE DATABASE \`${DB_NAME}\`
    CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci;
  CREATE USER '${DB_USER}'@'%' IDENTIFIED BY '${DB_PASSWORD}';
  GRANT ALL PRIVILEGES ON \`${DB_NAME}\`.* TO '${DB_USER}'@'%';
"
DB_PORT="$(docker port "${CONTAINER}" 3306/tcp \
  | sed -nE 's#.*:([0-9]+)$#\1#p' | head -1)"
JDBC_SUFFIX='?useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=UTC&characterEncoding=utf8'
pass "一次性 MySQL、隔离 schema 与 schema-only 账号已创建"

cat >"${RUNTIME_DIR}/candidate.properties" <<EOF
server.port=${CANDIDATE_PORT}
spring.datasource.url=jdbc:mysql://127.0.0.1:${DB_PORT}/${DB_NAME}${JDBC_SUFFIX}
spring.datasource.username=${DB_USER}
spring.datasource.password=${DB_PASSWORD}
spring.flyway.enabled=true
spring.flyway.clean-disabled=true
spring.flyway.validate-on-migrate=true
spring.flyway.target=85
spring.task.scheduling.enabled=false
delivery.security.jwt.secret=$(openssl rand -hex 32)
delivery.asset.worker.enabled=false
delivery.asset.nas-scan-patrol.enabled=false
delivery.storage.objectification.worker.enabled=false
delivery.storage.objectification.autopilot.enabled=false
delivery.storage.minio.enabled=false
delivery.mobile.enabled=true
delivery.mobile.development-password-login.enabled=false
delivery.mobile.registration.enabled=false
delivery.mobile.upload.enabled=false
delivery.mobile.viewer.enabled=false
delivery.collaboration.messaging.enabled=false
delivery.notification.data-steward.enabled=false
delivery.visualization.blender.enabled=false
bim.blender.enabled=false
delivery.remote-download.enabled=false
delivery.feishu.bitable.enabled=false
delivery.collaboration.public-base-url=${BASE_URL}
delivery.collaboration.viewer-cookie-secure=false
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
if wait_for_url "${BASE_URL}/actuator/health" "${CANDIDATE_PID}" \
  && [[ "$(listener_pid "${CANDIDATE_PORT}")" == "${CANDIDATE_PID}" ]]; then
  pass "统一 JAR 在 18184 + 隔离库健康启动"
else
  tail -160 "${RUNTIME_DIR}/candidate.log" >&2 || true
  fail "18184 统一候选未健康启动"
  exit 1
fi

if [[ "$(mysql_candidate "
  SELECT CONCAT(MAX(CAST(version AS UNSIGNED)), ':', SUM(success=0))
  FROM flyway_schema_history WHERE version IS NOT NULL;
")" == '85:0' ]]; then
  pass "隔离 MySQL fresh V1→V85 完整且无失败迁移"
else
  fail "隔离库未完整迁移至 V85"
  exit 1
fi

OWNER_USER="contract.owner.${RUN_ID//[^0-9A-Za-z]/}"
ADMIN_USER="contract.admin.${RUN_ID//[^0-9A-Za-z]/}"
OBSERVER_USER="contract.observer.${RUN_ID//[^0-9A-Za-z]/}"
EXTERNAL_USER="contract.external.${RUN_ID//[^0-9A-Za-z]/}"
OWNER_PASSWORD='Owner@123'
ADMIN_PASSWORD='AdminFixture@123'
OBSERVER_PASSWORD='Observer@123'

mysql_candidate "
  INSERT INTO core_users (
    username, password_hash, display_name, status, auth_version,
    account_type, deleted
  ) VALUES
    ('${OWNER_USER}', '{noop}${OWNER_PASSWORD}', 'Contract Owner', 'ACTIVE', 1, 'COMPANY', 0),
    ('${ADMIN_USER}', '{noop}${ADMIN_PASSWORD}', 'Contract Admin', 'ACTIVE', 1, 'COMPANY', 0),
    ('${OBSERVER_USER}', '{noop}${OBSERVER_PASSWORD}', 'Contract Observer', 'ACTIVE', 1, 'COMPANY', 0),
    ('${EXTERNAL_USER}', '{noop}External@123', 'Contract External', 'ACTIVE', 1, 'COLLAB_EXTERNAL', 0);
  SET @owner=(SELECT id FROM core_users WHERE username='${OWNER_USER}');
  SET @manager=(SELECT id FROM core_users WHERE username='${ADMIN_USER}');
  SET @observer=(SELECT id FROM core_users WHERE username='${OBSERVER_USER}');
  SET @external=(SELECT id FROM core_users WHERE username='${EXTERNAL_USER}');
  -- Collaboration currently reconciles the DataHub PROJECT_ADMIN source alias
  -- into its canonical PROJECT_OWNER role.
  SET @owner_role=(SELECT id FROM core_roles WHERE code='PROJECT_ADMIN');
  SET @admin_role=(SELECT id FROM core_roles WHERE code='PROJECT_ADMIN');
  SET @viewer_role=(SELECT id FROM core_roles WHERE code='PROJECT_VIEWER');
  INSERT INTO core_user_project_roles (
    user_id, project_id, role_id, grant_source, deleted
  ) VALUES
    (@owner, 1, @owner_role, 'MANUAL', 0),
    (@owner, 2, @owner_role, 'MANUAL', 0),
    (@manager, 1, @admin_role, 'MANUAL', 0),
    (@observer, 1, @viewer_role, 'MANUAL', 0),
    (@external, 1, @admin_role, 'MANUAL', 0);
  INSERT INTO collab_project_spaces (project_id, status, initialized_by)
  VALUES (1, 'ACTIVE', @owner), (2, 'ACTIVE', @owner);
  INSERT INTO collab_roles (
    project_id, code, name, description, role_type, status, created_by
  ) VALUES
    (1, 'PROJECT_OWNER', '项目负责人', 'contract query fixture', 'SYSTEM', 'ACTIVE', @owner),
    (2, 'PROJECT_OWNER', '项目负责人', 'contract query fixture', 'SYSTEM', 'ACTIVE', @owner),
    (1, 'OBSERVER', '观察者', 'contract query fixture', 'SYSTEM', 'ACTIVE', @owner);
  INSERT INTO collab_project_members (
    public_id, project_id, user_id, member_type, status, auth_version, invited_by
  ) VALUES
    (CONCAT('mbr_', LOWER(HEX(RANDOM_BYTES(16)))), 1, @owner, 'INTERNAL', 'ACTIVE', 1, @owner),
    (CONCAT('mbr_', LOWER(HEX(RANDOM_BYTES(16)))), 2, @owner, 'INTERNAL', 'ACTIVE', 1, @owner),
    (CONCAT('mbr_', LOWER(HEX(RANDOM_BYTES(16)))), 1, @external, 'EXTERNAL', 'ACTIVE', 1, @owner);
  SET @owner_member_a=(SELECT id FROM collab_project_members WHERE project_id=1 AND user_id=@owner);
  SET @owner_member_b=(SELECT id FROM collab_project_members WHERE project_id=2 AND user_id=@owner);
  SET @external_member=(SELECT id FROM collab_project_members WHERE project_id=1 AND user_id=@external);
  SET @owner_collab_role_a=(SELECT id FROM collab_roles WHERE project_id=1 AND code='PROJECT_OWNER');
  SET @owner_collab_role_b=(SELECT id FROM collab_roles WHERE project_id=2 AND code='PROJECT_OWNER');
  SET @observer_collab_role=(SELECT id FROM collab_roles WHERE project_id=1 AND code='OBSERVER');
  INSERT INTO collab_member_roles (project_id, member_id, role_id, assigned_by) VALUES
    (1, @owner_member_a, @owner_collab_role_a, @owner),
    (2, @owner_member_b, @owner_collab_role_b, @owner),
    (1, @external_member, @observer_collab_role, @owner);
"

OWNER_ID="$(mysql_candidate "SELECT id FROM core_users WHERE username='${OWNER_USER}';")"
ADMIN_ID="$(mysql_candidate "SELECT id FROM core_users WHERE username='${ADMIN_USER}';")"
OBSERVER_ID="$(mysql_candidate "SELECT id FROM core_users WHERE username='${OBSERVER_USER}';")"
EXTERNAL_ID="$(mysql_candidate "SELECT id FROM core_users WHERE username='${EXTERNAL_USER}';")"
for id in "${OWNER_ID}" "${ADMIN_ID}" "${OBSERVER_ID}" "${EXTERNAL_ID}"; do
  [[ "${id}" =~ ^[1-9][0-9]*$ ]] || {
    fail "合同查询身份夹具创建失败"
    exit 1
  }
done
pass "项目负责人、项目管理员、观察者、普通成员、外部成员和超级管理员夹具已就绪"

OWNER_MOBILE_TOKEN="$(openssl rand -hex 24)"
ORDINARY_MOBILE_TOKEN="$(openssl rand -hex 24)"
OBSERVER_MOBILE_TOKEN="$(openssl rand -hex 24)"
OWNER_COLLAB_A="$(openssl rand -hex 24)"
OWNER_COLLAB_B="$(openssl rand -hex 24)"
OWNER_COLLAB_CROSS="$(openssl rand -hex 24)"
OWNER_COLLAB_REVOKE="$(openssl rand -hex 24)"
EXTERNAL_COLLAB_A="$(openssl rand -hex 24)"

OWNER_MOBILE_HASH="$(token_digest "${OWNER_MOBILE_TOKEN}")"
ORDINARY_MOBILE_HASH="$(token_digest "${ORDINARY_MOBILE_TOKEN}")"
OBSERVER_MOBILE_HASH="$(token_digest "${OBSERVER_MOBILE_TOKEN}")"
OWNER_COLLAB_A_HASH="$(token_digest "${OWNER_COLLAB_A}")"
OWNER_COLLAB_B_HASH="$(token_digest "${OWNER_COLLAB_B}")"
OWNER_COLLAB_CROSS_HASH="$(token_digest "${OWNER_COLLAB_CROSS}")"
OWNER_COLLAB_REVOKE_HASH="$(token_digest "${OWNER_COLLAB_REVOKE}")"
EXTERNAL_COLLAB_A_HASH="$(token_digest "${EXTERNAL_COLLAB_A}")"

mysql_candidate "
  SET @owner=(SELECT id FROM core_users WHERE username='${OWNER_USER}');
  SET @observer=(SELECT id FROM core_users WHERE username='${OBSERVER_USER}');
  SET @external=(SELECT id FROM core_users WHERE username='${EXTERNAL_USER}');
  SET @owner_member_a=(SELECT id FROM collab_project_members WHERE project_id=1 AND user_id=@owner);
  SET @owner_member_b=(SELECT id FROM collab_project_members WHERE project_id=2 AND user_id=@owner);
  SET @external_member=(SELECT id FROM collab_project_members WHERE project_id=1 AND user_id=@external);
  INSERT INTO mobile_device_sessions (
    user_id, user_auth_version, device_id, platform,
    access_token_hash, refresh_token_hash,
    access_expires_at, refresh_expires_at, current_project_id, status
  ) VALUES
    (@owner, 1, 'contract-owner', 'WECHAT', '${OWNER_MOBILE_HASH}',
      '$(openssl rand -base64 32 | tr '+/' '-_' | tr -d '=\n' | cut -c1-43)',
      DATE_ADD(NOW(), INTERVAL 30 MINUTE), DATE_ADD(NOW(), INTERVAL 1 DAY), 1, 'ACTIVE'),
    (2, (SELECT auth_version FROM core_users WHERE id=2), 'contract-ordinary', 'WECHAT',
      '${ORDINARY_MOBILE_HASH}', '$(openssl rand -base64 32 | tr '+/' '-_' | tr -d '=\n' | cut -c1-43)',
      DATE_ADD(NOW(), INTERVAL 30 MINUTE), DATE_ADD(NOW(), INTERVAL 1 DAY), 1, 'ACTIVE'),
    (@observer, 1, 'contract-observer', 'WECHAT', '${OBSERVER_MOBILE_HASH}',
      '$(openssl rand -base64 32 | tr '+/' '-_' | tr -d '=\n' | cut -c1-43)',
      DATE_ADD(NOW(), INTERVAL 30 MINUTE), DATE_ADD(NOW(), INTERVAL 1 DAY), 1, 'ACTIVE');
  INSERT INTO collab_workspace_sessions (
    token_hash, web_session_id, user_id, account_auth_version, audience,
    project_id, member_id, member_auth_version, status, expires_at
  ) VALUES
    ('${OWNER_COLLAB_A_HASH}', NULL, @owner, 1, 'COLLAB', 1, @owner_member_a, 1, 'ACTIVE', DATE_ADD(NOW(), INTERVAL 30 MINUTE)),
    ('${OWNER_COLLAB_B_HASH}', NULL, @owner, 1, 'COLLAB', 2, @owner_member_b, 1, 'ACTIVE', DATE_ADD(NOW(), INTERVAL 30 MINUTE)),
    ('${OWNER_COLLAB_CROSS_HASH}', NULL, @owner, 1, 'COLLAB', 1, @owner_member_a, 1, 'ACTIVE', DATE_ADD(NOW(), INTERVAL 30 MINUTE)),
    ('${OWNER_COLLAB_REVOKE_HASH}', NULL, @owner, 1, 'COLLAB', 1, @owner_member_a, 1, 'ACTIVE', DATE_ADD(NOW(), INTERVAL 30 MINUTE)),
    ('${EXTERNAL_COLLAB_A_HASH}', NULL, @external, 1, 'COLLAB', 1, @external_member, 1, 'ACTIVE', DATE_ADD(NOW(), INTERVAL 30 MINUTE));
"
pass "移动会话和项目锁定 Collaboration 工作区会话已创建"

login_core "${OWNER_USER}" "${OWNER_PASSWORD}" "${RUNTIME_DIR}/owner-login.json"
login_core "${ADMIN_USER}" "${ADMIN_PASSWORD}" "${RUNTIME_DIR}/admin-login.json"
login_core "${OBSERVER_USER}" "${OBSERVER_PASSWORD}" "${RUNTIME_DIR}/observer-login.json"
login_core 'delivery.engineer' 'Engineer@123' "${RUNTIME_DIR}/ordinary-login.json"
login_core 'admin' '123456' "${RUNTIME_DIR}/super-login.json"
OWNER_WEB_TOKEN="$(json_value "${RUNTIME_DIR}/owner-login.json" "data.get('accessToken')")"
ADMIN_WEB_TOKEN="$(json_value "${RUNTIME_DIR}/admin-login.json" "data.get('accessToken')")"
OBSERVER_WEB_TOKEN="$(json_value "${RUNTIME_DIR}/observer-login.json" "data.get('accessToken')")"
ORDINARY_WEB_TOKEN="$(json_value "${RUNTIME_DIR}/ordinary-login.json" "data.get('accessToken')")"
SUPER_WEB_TOKEN="$(json_value "${RUNTIME_DIR}/super-login.json" "data.get('accessToken')")"
pass "隔离 DataHub 五类身份登录成功"

login_collaboration "${OWNER_USER}" "${OWNER_PASSWORD}" \
  "${RUNTIME_DIR}/owner-collab.cookies" "${RUNTIME_DIR}/owner-collab-login.json"
OWNER_COLLAB_CSRF="$(json_value "${RUNTIME_DIR}/owner-collab-login.json" "data.get('csrfToken')")"
enter_collaboration_project 1 "${RUNTIME_DIR}/owner-collab.cookies" \
  "${OWNER_COLLAB_CSRF}" "${RUNTIME_DIR}/owner-enter-a.json"
enter_collaboration_project 2 "${RUNTIME_DIR}/owner-collab.cookies" \
  "${OWNER_COLLAB_CSRF}" "${RUNTIME_DIR}/owner-enter-b.json"
login_collaboration "${OWNER_USER}" "${OWNER_PASSWORD}" \
  "${RUNTIME_DIR}/cross-collab.cookies" "${RUNTIME_DIR}/cross-collab-login.json"
CROSS_COLLAB_CSRF="$(json_value "${RUNTIME_DIR}/cross-collab-login.json" "data.get('csrfToken')")"
enter_collaboration_project 1 "${RUNTIME_DIR}/cross-collab.cookies" \
  "${CROSS_COLLAB_CSRF}" "${RUNTIME_DIR}/cross-enter-a.json"
pass "Collaboration 真实登录、CSRF 与项目工作区锁定成功"

CONTRACT_REMARK="PROJECT-CONTRACT-1A-${RUN_ID}"
INITIAL_PAYLOAD="{\"expectedVersion\":0,\"projectName\":\"机电交付样板项目\",\"contractClientName\":\"隔离甲方\",\"contractAmount\":2000000,\"expectedPaymentDate\":\"2026-10-15\",\"paymentReminderLeadDays\":7,\"businessRemark\":\"${CONTRACT_REMARK}-V1\",\"stages\":[{\"stageNo\":1,\"stageName\":\"合同签订款\",\"plannedPercent\":20,\"receivedPercent\":20},{\"stageNo\":2,\"stageName\":\"项目启动款\",\"plannedPercent\":20,\"receivedPercent\":5},{\"stageNo\":3,\"stageName\":\"方案成果款\",\"plannedPercent\":20,\"receivedPercent\":0},{\"stageNo\":4,\"stageName\":\"阶段成果款\",\"plannedPercent\":20,\"receivedPercent\":0},{\"stageNo\":5,\"stageName\":\"交付验收款\",\"plannedPercent\":15,\"receivedPercent\":0},{\"stageNo\":6,\"stageName\":\"尾款\",\"plannedPercent\":5,\"receivedPercent\":0}]}"
SAVE_STATUS="$(curl -sS --connect-timeout 2 --max-time 20 \
  -o "${RUNTIME_DIR}/saved-v1.json" -w '%{http_code}' \
  -X PUT -H "Authorization: Bearer ${OWNER_WEB_TOKEN}" \
  -H 'Content-Type: application/json' -d "${INITIAL_PAYLOAD}" \
  "${BASE_URL}/api/data-steward/projects/1/contract-profile")"
if [[ "${SAVE_STATUS}" == '200' \
  && "$(json_value "${RUNTIME_DIR}/saved-v1.json" "data.get('rowVersion')")" == '1' ]]; then
  pass "DataHub 项目负责人保存项目 A 六阶段合同成功"
else
  fail "项目 A 合同夹具保存失败"
  exit 1
fi

for client in datahub collab mobile; do
  : >"${RUNTIME_DIR}/${client}-a.headers"
done
DATAHUB_A_STATUS="$(request_bearer "${OWNER_WEB_TOKEN}" \
  '/api/data-steward/projects/1/contract-profile' \
  "${RUNTIME_DIR}/datahub-a.json" "${RUNTIME_DIR}/datahub-a.headers")"
COLLAB_A_STATUS="$(request_collab_cookie "${RUNTIME_DIR}/owner-collab.cookies" \
  '/api/collaboration/projects/1/contract-profile' \
  "${RUNTIME_DIR}/collab-a.json" "${RUNTIME_DIR}/collab-a.headers")"
MOBILE_A_STATUS="$(request_bearer "${OWNER_MOBILE_TOKEN}" \
  '/api/mobile/v1/projects/1/contract-profile' \
  "${RUNTIME_DIR}/mobile-a.json" "${RUNTIME_DIR}/mobile-a.headers")"
if [[ "${DATAHUB_A_STATUS}:${COLLAB_A_STATUS}:${MOBILE_A_STATUS}" == '200:200:200' ]] \
  && assert_same_contract \
    "${RUNTIME_DIR}/datahub-a.json" "${RUNTIME_DIR}/collab-a.json" "${RUNTIME_DIR}/mobile-a.json"; then
  pass "三端读取项目 A 的金额、备注、六阶段、动作和 rowVersion 完全一致"
else
  printf '    datahub=%s/%s collab=%s/%s mobile=%s/%s\n' \
    "${DATAHUB_A_STATUS}" "$(json_value "${RUNTIME_DIR}/datahub-a.json" "payload.get('code')")" \
    "${COLLAB_A_STATUS}" "$(json_value "${RUNTIME_DIR}/collab-a.json" "payload.get('code')")" \
    "${MOBILE_A_STATUS}" "$(json_value "${RUNTIME_DIR}/mobile-a.json" "payload.get('code')")" >&2
  fail "项目 A 三端权威快照不一致"
  exit 1
fi
if assert_private_no_store "${RUNTIME_DIR}/datahub-a.headers" \
  && assert_private_no_store "${RUNTIME_DIR}/collab-a.headers" \
  && assert_private_no_store "${RUNTIME_DIR}/mobile-a.headers"; then
  pass "三端合同响应均为 private, no-store"
else
  fail "至少一端合同响应缺少 private/no-store"
fi

DATAHUB_B_STATUS="$(request_bearer "${OWNER_WEB_TOKEN}" \
  '/api/data-steward/projects/2/contract-profile' \
  "${RUNTIME_DIR}/datahub-b.json" "${RUNTIME_DIR}/datahub-b.headers")"
COLLAB_B_STATUS="$(request_collab_cookie "${RUNTIME_DIR}/owner-collab.cookies" \
  '/api/collaboration/projects/2/contract-profile' \
  "${RUNTIME_DIR}/collab-b.json" "${RUNTIME_DIR}/collab-b.headers")"
MOBILE_B_STATUS="$(request_bearer "${OWNER_MOBILE_TOKEN}" \
  '/api/mobile/v1/projects/2/contract-profile' \
  "${RUNTIME_DIR}/mobile-b.json" "${RUNTIME_DIR}/mobile-b.headers")"
if [[ "${DATAHUB_B_STATUS}:${COLLAB_B_STATUS}:${MOBILE_B_STATUS}" == '200:200:200' ]] \
  && assert_same_contract \
    "${RUNTIME_DIR}/datahub-b.json" "${RUNTIME_DIR}/collab-b.json" "${RUNTIME_DIR}/mobile-b.json" \
  && [[ "$(json_value "${RUNTIME_DIR}/datahub-b.json" \
    "data.get('rowVersion') == 0 and all(stage.get('plannedPercent') is None and stage.get('receivedPercent') is None for stage in data.get('stages', []))")" == 'true' ]]; then
  pass "三端读取项目 B 的六个空白默认阶段和 nullability 完全一致"
else
  fail "项目 B 默认合同视图不一致"
  exit 1
fi

UPDATED_PAYLOAD="{\"expectedVersion\":1,\"projectName\":\"机电交付样板项目\",\"contractClientName\":\"隔离甲方\",\"contractAmount\":2000000,\"expectedPaymentDate\":\"2026-10-15\",\"paymentReminderLeadDays\":3,\"businessRemark\":\"${CONTRACT_REMARK}-V2\",\"stages\":[{\"stageNo\":1,\"stageName\":\"合同签订款\",\"plannedPercent\":20,\"receivedPercent\":20},{\"stageNo\":2,\"stageName\":\"项目启动款\",\"plannedPercent\":20,\"receivedPercent\":20},{\"stageNo\":3,\"stageName\":\"方案成果款\",\"plannedPercent\":20,\"receivedPercent\":10},{\"stageNo\":4,\"stageName\":\"阶段成果款\",\"plannedPercent\":20,\"receivedPercent\":0},{\"stageNo\":5,\"stageName\":\"交付验收款\",\"plannedPercent\":15,\"receivedPercent\":0},{\"stageNo\":6,\"stageName\":\"尾款\",\"plannedPercent\":5,\"receivedPercent\":0}]}"
UPDATE_STATUS="$(curl -sS --connect-timeout 2 --max-time 20 \
  -o "${RUNTIME_DIR}/saved-v2.json" -w '%{http_code}' \
  -X PUT -H "Authorization: Bearer ${OWNER_WEB_TOKEN}" \
  -H 'Content-Type: application/json' -d "${UPDATED_PAYLOAD}" \
  "${BASE_URL}/api/data-steward/projects/1/contract-profile")"
[[ "${UPDATE_STATUS}" == '200' ]] || {
  fail "DataHub 合同更新失败"
  exit 1
}
request_bearer "${OWNER_WEB_TOKEN}" '/api/data-steward/projects/1/contract-profile' \
  "${RUNTIME_DIR}/datahub-a-v2.json" "${RUNTIME_DIR}/datahub-a-v2.headers" >/dev/null
request_collab_cookie "${RUNTIME_DIR}/owner-collab.cookies" '/api/collaboration/projects/1/contract-profile' \
  "${RUNTIME_DIR}/collab-a-v2.json" "${RUNTIME_DIR}/collab-a-v2.headers" >/dev/null
request_bearer "${OWNER_MOBILE_TOKEN}" '/api/mobile/v1/projects/1/contract-profile' \
  "${RUNTIME_DIR}/mobile-a-v2.json" "${RUNTIME_DIR}/mobile-a-v2.headers" >/dev/null
if assert_same_contract \
  "${RUNTIME_DIR}/datahub-a-v2.json" "${RUNTIME_DIR}/collab-a-v2.json" "${RUNTIME_DIR}/mobile-a-v2.json" \
  && [[ "$(json_value "${RUNTIME_DIR}/datahub-a-v2.json" \
    "data.get('rowVersion') == 2 and float(data.get('receivedAmount')) == 1000000 and float(data.get('outstandingAmount')) == 1000000")" == 'true' ]]; then
  pass "DataHub 更新后 Collaboration 与 Mobile 立即读取到 rowVersion=2 的同一结果"
else
  fail "更新后的跨端即时一致性异常"
  exit 1
fi

ADMIN_READ="$(request_bearer "${ADMIN_WEB_TOKEN}" \
  '/api/data-steward/projects/1/contract-profile' \
  "${RUNTIME_DIR}/admin-read.json" "${RUNTIME_DIR}/admin-read.headers")"
SUPER_READ="$(request_bearer "${SUPER_WEB_TOKEN}" \
  '/api/data-steward/projects/2/contract-profile' \
  "${RUNTIME_DIR}/super-read.json" "${RUNTIME_DIR}/super-read.headers")"
if [[ "${ADMIN_READ}:${SUPER_READ}" == '200:200' ]]; then
  pass "项目管理员与超级管理员正向权限生效"
else
  fail "项目管理员或超级管理员正向权限异常"
fi

ORDINARY_WEB_STATUS="$(request_bearer "${ORDINARY_WEB_TOKEN}" \
  '/api/data-steward/projects/1/contract-profile' \
  "${RUNTIME_DIR}/ordinary-web.json" "${RUNTIME_DIR}/ordinary-web.headers")"
ORDINARY_MOBILE_STATUS="$(request_bearer "${ORDINARY_MOBILE_TOKEN}" \
  '/api/mobile/v1/projects/1/contract-profile' \
  "${RUNTIME_DIR}/ordinary-mobile.json" "${RUNTIME_DIR}/ordinary-mobile.headers")"
OBSERVER_STATUS="$(request_bearer "${OBSERVER_WEB_TOKEN}" \
  '/api/data-steward/projects/1/contract-profile' \
  "${RUNTIME_DIR}/observer-web.json" "${RUNTIME_DIR}/observer-web.headers")"
EXTERNAL_STATUS="$(request_collab "${EXTERNAL_COLLAB_A}" \
  '/api/collaboration/projects/1/contract-profile' \
  "${RUNTIME_DIR}/external-collab.json" "${RUNTIME_DIR}/external-collab.headers")"
if [[ "${ORDINARY_WEB_STATUS}:${ORDINARY_MOBILE_STATUS}:${OBSERVER_STATUS}" == \
  '403:403:403' \
  && ( "${EXTERNAL_STATUS}" == '401' || "${EXTERNAL_STATUS}" == '403' ) ]]; then
  pass "普通成员、观察者与外部 Collaboration 账号均关闭失败"
else
  fail "普通成员、观察者或外部账号边界异常 (web=${ORDINARY_WEB_STATUS}, mobile=${ORDINARY_MOBILE_STATUS}, observer=${OBSERVER_STATUS}, external=${EXTERNAL_STATUS})"
fi

CROSS_STATUS="$(request_collab_cookie "${RUNTIME_DIR}/cross-collab.cookies" \
  '/api/collaboration/projects/2/contract-profile' \
  "${RUNTIME_DIR}/cross-collab.json" "${RUNTIME_DIR}/cross-collab.headers")"
MOBILE_UNAUTHORIZED_STATUS="$(request_bearer "${OBSERVER_MOBILE_TOKEN}" \
  '/api/mobile/v1/projects/2/contract-profile' \
  "${RUNTIME_DIR}/mobile-unauthorized.json" "${RUNTIME_DIR}/mobile-unauthorized.headers")"
if [[ ( "${CROSS_STATUS}" == '401' || "${CROSS_STATUS}" == '403' ) \
  && "${MOBILE_UNAUTHORIZED_STATUS}" == '403' ]]; then
  pass "Collaboration 工作区 A 查询 B、移动未授权项目均关闭失败"
else
  fail "跨项目边界异常 (collaboration=${CROSS_STATUS}, mobile=${MOBILE_UNAUTHORIZED_STATUS})"
fi

mysql_candidate "
  INSERT INTO core_user_permission_denials (
    user_id, permission_id, project_id, reason, created_by, updated_by, deleted
  ) SELECT ${OWNER_ID}, permission.id, 1, 'isolated contract deny', ${OWNER_ID}, ${OWNER_ID}, 0
    FROM core_permissions permission WHERE permission.code='PROJECT_CONTRACT:VIEW';
"
DENY_WEB_STATUS="$(request_bearer "${OWNER_WEB_TOKEN}" \
  '/api/data-steward/projects/1/contract-profile' \
  "${RUNTIME_DIR}/deny-web.json" "${RUNTIME_DIR}/deny-web.headers")"
DENY_COLLAB_STATUS="$(request_collab_cookie "${RUNTIME_DIR}/owner-collab.cookies" \
  '/api/collaboration/projects/1/contract-profile' \
  "${RUNTIME_DIR}/deny-collab.json" "${RUNTIME_DIR}/deny-collab.headers")"
DENY_MOBILE_STATUS="$(request_bearer "${OWNER_MOBILE_TOKEN}" \
  '/api/mobile/v1/projects/1/contract-profile' \
  "${RUNTIME_DIR}/deny-mobile.json" "${RUNTIME_DIR}/deny-mobile.headers")"
if [[ "${DENY_WEB_STATUS}:${DENY_COLLAB_STATUS}:${DENY_MOBILE_STATUS}" == '403:403:403' ]]; then
  pass "个人禁用 PROJECT_CONTRACT:VIEW 后三端旧会话立即拒绝"
else
  fail "个人禁用未在三端即时生效"
fi
mysql_candidate "DELETE FROM core_user_permission_denials WHERE user_id=${OWNER_ID} AND project_id=1;"

mysql_candidate "
  UPDATE collab_project_members
  SET status='DISABLED', auth_version=auth_version+1, disabled_at=NOW()
  WHERE project_id=1 AND user_id=${OWNER_ID};
"
REVOKED_MEMBER_STATUS="$(request_collab_cookie "${RUNTIME_DIR}/owner-collab.cookies" \
  '/api/collaboration/projects/1/contract-profile' \
  "${RUNTIME_DIR}/member-revoked.json" "${RUNTIME_DIR}/member-revoked.headers")"
if [[ "${REVOKED_MEMBER_STATUS}" == '401' ]]; then
  pass "Collaboration 成员撤权后旧工作区立即失效"
else
  fail "Collaboration 成员撤权后旧工作区仍可读取"
fi
mysql_candidate "
  UPDATE collab_project_members
  SET status='ACTIVE', disabled_at=NULL
  WHERE project_id=1 AND user_id=${OWNER_ID};
"

mysql_candidate "UPDATE core_projects SET status='DISABLED' WHERE id=2;"
INACTIVE_WEB_STATUS="$(request_bearer "${OWNER_WEB_TOKEN}" \
  '/api/data-steward/projects/2/contract-profile' \
  "${RUNTIME_DIR}/inactive-web.json" "${RUNTIME_DIR}/inactive-web.headers")"
INACTIVE_MOBILE_STATUS="$(request_bearer "${OWNER_MOBILE_TOKEN}" \
  '/api/mobile/v1/projects/2/contract-profile' \
  "${RUNTIME_DIR}/inactive-mobile.json" "${RUNTIME_DIR}/inactive-mobile.headers")"
INACTIVE_COLLAB_STATUS="$(request_collab_cookie "${RUNTIME_DIR}/owner-collab.cookies" \
  '/api/collaboration/projects/2/contract-profile' \
  "${RUNTIME_DIR}/inactive-collab.json" "${RUNTIME_DIR}/inactive-collab.headers")"
if [[ "${INACTIVE_WEB_STATUS}" != '200' \
  && "${INACTIVE_MOBILE_STATUS}" != '200' \
  && "${INACTIVE_COLLAB_STATUS}" != '200' ]]; then
  pass "项目停用后三端旧会话均关闭失败"
else
  fail "项目停用后仍有客户端可读取合同"
fi
mysql_candidate "UPDATE core_projects SET status='ACTIVE' WHERE id=2;"

OPENAPI_STATUS="$(curl -sS --connect-timeout 2 --max-time 20 \
  -o "${RUNTIME_DIR}/openapi.json" -w '%{http_code}' "${BASE_URL}/v3/api-docs")"
if [[ "${OPENAPI_STATUS}" == '200' ]] && FILE="${RUNTIME_DIR}/openapi.json" python3 - <<'PY'
import json
import os

document = json.load(open(os.environ["FILE"], encoding="utf-8"))
paths = document.get("paths", {})
expected = {
    "/api/data-steward/projects/{projectId}/contract-profile": "getDataHubProjectContractProfile",
    "/api/collaboration/projects/{projectId}/contract-profile": "getCollaborationProjectContractProfile",
    "/api/mobile/v1/projects/{projectId}/contract-profile": "getMobileProjectContractProfile",
}
for path, operation in expected.items():
    assert paths[path]["get"]["operationId"] == operation, (path, paths.get(path))
assert "ProjectContractProfile" in document.get("components", {}).get("schemas", {})
PY
then
  pass "统一 OpenAPI 冻结三条 GET 路由、operationId 与共享 schema"
else
  fail "统一 OpenAPI 合同查询契约异常"
  exit 1
fi

(
  cd "${CONTRACT_DIR}"
  PLATFORM_OPENAPI_URL="${BASE_URL}/v3/api-docs" corepack pnpm check:generated
)
pass "生成 TypeScript 合同与 18184 OpenAPI 逐字一致"

assert_safe_responses \
  "${RUNTIME_DIR}/datahub-a-v2.json" \
  "${RUNTIME_DIR}/collab-a-v2.json" \
  "${RUNTIME_DIR}/mobile-a-v2.json" \
  "${RUNTIME_DIR}/ordinary-web.json" \
  "${RUNTIME_DIR}/ordinary-mobile.json" \
  "${RUNTIME_DIR}/external-collab.json" \
  "${RUNTIME_DIR}/cross-collab.json"
if ! grep -Fq "${CONTRACT_REMARK}" "${RUNTIME_DIR}/candidate.log" \
  && ! grep -Fq "${OWNER_MOBILE_TOKEN}" "${RUNTIME_DIR}/candidate.log" \
  && ! grep -Fq "${OWNER_COLLAB_A}" "${RUNTIME_DIR}/candidate.log" \
  && ! grep -Fq "${OWNER_PASSWORD}" "${RUNTIME_DIR}/candidate.log"; then
  pass "响应与日志未泄露存储定位、SQL、凭据、令牌或合同备注正文"
else
  fail "候选日志泄露业务正文或凭据"
fi

if [[ "$(mysql_candidate "
  SELECT CONCAT(
    (SELECT COUNT(*) FROM core_project_business_profiles WHERE project_id=1 AND deleted=0), ':',
    (SELECT COUNT(*) FROM core_project_payment_stages WHERE project_id=1 AND deleted=0), ':',
    (SELECT COUNT(*) FROM core_project_business_profiles WHERE project_id=2 AND deleted=0), ':',
    (SELECT COUNT(*) FROM core_project_payment_stages WHERE project_id=2 AND deleted=0)
  );
")" == '1:6:0:0' ]]; then
  pass "项目 A 单一权威台账为 1+6，项目 B 默认读取保持零写入"
else
  fail "隔离合同台账出现镜像、重复或默认读取写入"
fi

if ! rg -n -i \
  'password|secret|access[_-]?token|phonecode|object[_-]?key|bucket|storage[_-]?uri' \
  "${ROOT_DIR}/backend/delivery-shared/src/main/java/com/zhuoyu/delivery/shared/contract/project" \
  "${ROOT_DIR}/packages/platform-contracts/src/generated/project-contracts.ts" \
  >/dev/null; then
  pass "共享 Java/TypeScript 合同不包含凭据或底层存储定位字段"
else
  fail "共享合同含有敏感或底层存储字段"
fi

pass "PROJECT-CONTRACT-1A 三端隔离查询门禁全部执行完成"
