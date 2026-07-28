#!/usr/bin/env bash
# MOBILE-CHANGES: verify the project change feed on 18184 and an isolated database.
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "$0")/../.." && pwd)"
APP_JAR="${APP_JAR:-${ROOT_DIR}/backend/delivery-app/target/delivery-app-1.0.0-SNAPSHOT.jar}"
CANDIDATE_PORT="${CANDIDATE_PORT:-18184}"
BASE_URL="http://127.0.0.1:${CANDIDATE_PORT}"
DB_CONTAINER="${DB_CONTAINER:-delivery-mysql}"
FORMAL_DB="${FORMAL_DB:-delivery_platform}"
DB_ROOT_USER="${DB_ROOT_USER:-root}"
DB_ROOT_PASSWORD="${DB_ROOT_PASSWORD:-}"
RUN_ID="$(date +%Y%m%d%H%M%S)_$$"
STATE_DIR="${MOBILE_CHANGES_STATE_DIR:-/tmp/delivery-mobile-changes-${RUN_ID}}"
CANDIDATE_SCHEMA="delivery_mobile_changes_${RUN_ID}"
CANDIDATE_USER="mobilechanges_$(date +%H%M%S)_$$"
CANDIDATE_PASSWORD="$(openssl rand -hex 24)"
CURSOR_SECRET="$(openssl rand -hex 32)"
ACCESS_TOKEN="mobile-changes-access-${RUN_ID}-$(openssl rand -hex 12)"
REFRESH_TOKEN="mobile-changes-refresh-${RUN_ID}-$(openssl rand -hex 12)"
PROJECT_ID=503
CROSS_PROJECT_ID=504
USER_ID=7001
CANDIDATE_PID=""
FORMAL_PID=""
FORMAL_JAR=""
FORMAL_JAR_SHA=""
FORMAL_FLYWAY=""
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

mysql_server_exec() {
  docker exec -e MYSQL_PWD="${DB_ROOT_PASSWORD}" "${DB_CONTAINER}" \
    mysql --default-character-set=utf8mb4 -u"${DB_ROOT_USER}" -N -B -e "$1"
}

mysql_exec() {
  local database="$1"
  local sql="$2"
  docker exec -e MYSQL_PWD="${DB_ROOT_PASSWORD}" "${DB_CONTAINER}" \
    mysql --default-character-set=utf8mb4 -u"${DB_ROOT_USER}" -N -B "${database}" -e "${sql}"
}

listener_pid() {
  local port="$1"
  lsof -nP -tiTCP:"${port}" -sTCP:LISTEN 2>/dev/null | head -n 1 || true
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

formal_flyway() {
  mysql_exec "${FORMAL_DB}" "
    SELECT CONCAT(COUNT(1), ':', MAX(CAST(version AS UNSIGNED)), ':',
      SHA2(GROUP_CONCAT(CONCAT_WS('|', installed_rank, version, script, checksum, success)
        ORDER BY installed_rank SEPARATOR '||'), 256))
    FROM flyway_schema_history
    WHERE version IS NOT NULL;
  "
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
  if [[ "${exit_code}" -ne 0 && "${FAIL}" -eq 0 ]]; then
    fail "脚本在完成断言前异常退出（exit=${exit_code}）"
  fi
  stop_pid "${CANDIDATE_PID}"
  mysql_server_exec "
    DROP DATABASE IF EXISTS \`${CANDIDATE_SCHEMA}\`;
    DROP USER IF EXISTS '${CANDIDATE_USER}'@'%';
  " >/dev/null 2>&1 || true
  rm -rf "${STATE_DIR}"

  local current_pid current_jar current_sha current_flyway
  current_pid="$(listener_pid 8080)"
  current_jar="$(process_jar "${current_pid}" 2>/dev/null || true)"
  current_sha=""
  if [[ -n "${current_jar}" && -f "${current_jar}" ]]; then
    current_sha="$(shasum -a 256 "${current_jar}" | awk '{print $1}')"
  fi
  current_flyway="$(formal_flyway 2>/dev/null || true)"
  if [[ "${current_pid}" == "${FORMAL_PID}" \
    && "${current_jar}" == "${FORMAL_JAR}" \
    && "${current_sha}" == "${FORMAL_JAR_SHA}" \
    && "${current_flyway}" == "${FORMAL_FLYWAY}" ]]; then
    pass "正式 8080 PID/JAR/SHA 与 Flyway 未变化"
  else
    fail "正式 8080 或 Flyway 指纹发生变化"
    exit_code=1
  fi
  if [[ -z "$(listener_pid "${CANDIDATE_PORT}")" ]] \
    && [[ "$(mysql_server_exec "SELECT COUNT(1) FROM information_schema.schemata WHERE schema_name='${CANDIDATE_SCHEMA}';")" == "0" ]] \
    && [[ "$(mysql_server_exec "SELECT COUNT(1) FROM mysql.user WHERE user='${CANDIDATE_USER}';")" == "0" ]]; then
    pass "18184、隔离 schema、受限账号和临时凭据已清理"
  else
    fail "隔离候选资源清理不完整"
    exit_code=1
  fi
  printf '\nMOBILE-CHANGES result: PASS=%s FAIL=%s\n' "${PASS}" "${FAIL}"
  [[ "${FAIL}" -eq 0 ]] || exit_code=1
  exit "${exit_code}"
}
trap cleanup EXIT

token_digest() {
  RAW_TOKEN="$1" python3 - <<'PY'
import base64
import hashlib
import os

print(base64.urlsafe_b64encode(
    hashlib.sha256(os.environ["RAW_TOKEN"].encode()).digest()
).rstrip(b"=").decode())
PY
}

wait_for_health() {
  for _ in {1..180}; do
    if curl -fsS --connect-timeout 2 --max-time 5 "${BASE_URL}/actuator/health" \
      2>/dev/null | grep -q '"status":"UP"'; then
      return 0
    fi
    sleep 0.5
  done
  return 1
}

json_value() {
  RESPONSE="$1" EXPR="$2" python3 - <<'PY'
import json
import os

payload = json.loads(os.environ["RESPONSE"])
scope = {"__builtins__": {}, "payload": payload, "data": payload.get("data"), "len": len}
value = eval(os.environ["EXPR"], scope, scope)
if value is None:
    print("")
elif isinstance(value, bool):
    print("true" if value else "false")
else:
    print(value)
PY
}

printf 'MOBILE-CHANGES isolated verification\n'
cd "${ROOT_DIR}"

if [[ -z "${DB_ROOT_PASSWORD}" ]]; then
  fail "必须通过 DB_ROOT_PASSWORD 提供隔离测试库凭据"
  exit 1
fi
if [[ ! -f "${APP_JAR}" ]]; then
  fail "统一后端 JAR 不存在"
  exit 1
fi
if [[ -n "$(listener_pid "${CANDIDATE_PORT}")" ]]; then
  fail "候选端口 ${CANDIDATE_PORT} 已被占用"
  exit 1
fi

FORMAL_PID="$(listener_pid 8080)"
FORMAL_JAR="$(process_jar "${FORMAL_PID}" 2>/dev/null || true)"
if [[ -z "${FORMAL_PID}" || -z "${FORMAL_JAR}" || ! -f "${FORMAL_JAR}" ]]; then
  fail "无法取得正式 8080 指纹"
  exit 1
fi
FORMAL_JAR_SHA="$(shasum -a 256 "${FORMAL_JAR}" | awk '{print $1}')"
FORMAL_FLYWAY="$(formal_flyway)"
pass "正式 8080 与 Flyway 只读指纹已记录"

mkdir -p "${STATE_DIR}/tmp"
chmod 700 "${STATE_DIR}"
mysql_server_exec "
  CREATE DATABASE \`${CANDIDATE_SCHEMA}\` CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci;
  CREATE USER '${CANDIDATE_USER}'@'%' IDENTIFIED BY '${CANDIDATE_PASSWORD}';
  GRANT ALL PRIVILEGES ON \`${CANDIDATE_SCHEMA}\`.* TO '${CANDIDATE_USER}'@'%';
" >/dev/null
pass "空白隔离 schema 与受限账号已创建"

CONFIG_FILE="${STATE_DIR}/candidate.properties"
LOG_FILE="${STATE_DIR}/candidate.log"
cat >"${CONFIG_FILE}" <<EOF
server.port=${CANDIDATE_PORT}
spring.datasource.url=jdbc:mysql://127.0.0.1:3306/${CANDIDATE_SCHEMA}?useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=UTC&characterEncoding=utf8
spring.datasource.username=${CANDIDATE_USER}
spring.datasource.password=${CANDIDATE_PASSWORD}
spring.flyway.clean-disabled=true
spring.flyway.validate-on-migrate=true
spring.main.lazy-initialization=true
spring.task.scheduling.enabled=false
delivery.asset.nas-scan-patrol.enabled=false
delivery.notification.data-steward.enabled=false
delivery.visualization.blender.enabled=false
bim.blender.enabled=false
delivery.remote-download.enabled=false
delivery.feishu.bitable.enabled=false
delivery.mobile.enabled=true
delivery.mobile.development-password-login.enabled=false
delivery.mobile.registration.enabled=false
delivery.mobile.upload.enabled=false
delivery.mobile.viewer.enabled=false
delivery.storage.minio.enabled=false
delivery.storage.read-policy.object-first-enabled=true
delivery.storage.read-policy.nas-fallback-enabled=false
delivery.project-changes.cursor-secret=${CURSOR_SECRET}
EOF
chmod 600 "${CONFIG_FILE}"

java -Djava.io.tmpdir="${STATE_DIR}/tmp" \
  -Ddelivery.local-minio-env-file="${STATE_DIR}/no-private-minio.env" \
  -jar "${APP_JAR}" \
  --spring.config.additional-location="file:${CONFIG_FILE}" \
  >"${LOG_FILE}" 2>&1 &
CANDIDATE_PID=$!

if wait_for_health; then
  CANDIDATE_PID="$(listener_pid "${CANDIDATE_PORT}")"
  pass "18184 隔离候选和 fresh Flyway 健康"
else
  tail -n 160 "${LOG_FILE}" >&2 || true
  fail "18184 隔离候选启动失败"
  exit 1
fi

ROLE_ID="$(mysql_exec "${CANDIDATE_SCHEMA}" "SELECT id FROM core_roles WHERE code='PROJECT_ADMIN' AND deleted=0 LIMIT 1;")"
if [[ ! "${ROLE_ID}" =~ ^[1-9][0-9]*$ ]]; then
  fail "fresh 迁移缺少项目管理员角色"
  exit 1
fi

ACCESS_HASH="$(token_digest "${ACCESS_TOKEN}")"
REFRESH_HASH="$(token_digest "${REFRESH_TOKEN}")"
mysql_exec "${CANDIDATE_SCHEMA}" "
  INSERT INTO core_users (id, username, password_hash, display_name, status, account_type, deleted)
  VALUES (${USER_ID}, 'mobile_changes_user', '{noop}disabled', '移动变更验收', 'ACTIVE', 'COMPANY', 0);
  INSERT INTO core_projects (id, code, name, industry_type, asset_status, status, deleted)
  VALUES
    (${PROJECT_ID}, 'MC-${PROJECT_ID}', '移动变更项目', 'BUILDING_MEP', 'ACTIVE', 'ACTIVE', 0),
    (${CROSS_PROJECT_ID}, 'MC-${CROSS_PROJECT_ID}', '跨项目拒绝夹具', 'BUILDING_MEP', 'ACTIVE', 'ACTIVE', 0);
  INSERT INTO core_user_project_roles (user_id, project_id, role_id, deleted)
  VALUES (${USER_ID}, ${PROJECT_ID}, ${ROLE_ID}, 0);
  INSERT INTO mobile_device_sessions (
    user_id, device_id, device_name, platform, system_info,
    access_token_hash, refresh_token_hash, access_expires_at, refresh_expires_at,
    current_project_id, status, rotation_counter, last_seen_at
  ) VALUES (
    ${USER_ID}, 'mobile-changes-isolated', 'MOBILE-CHANGES isolated', 'WECHAT_MINIAPP',
    'isolated-candidate', '${ACCESS_HASH}', '${REFRESH_HASH}',
    DATE_ADD(UTC_TIMESTAMP(), INTERVAL 20 MINUTE),
    DATE_ADD(UTC_TIMESTAMP(), INTERVAL 1 DAY),
    ${PROJECT_ID}, 'ACTIVE', 0, UTC_TIMESTAMP()
  );
  INSERT INTO data_asset_events (
    event_type, project_id, aggregate_type, aggregate_id, action_code,
    operator_id, source_type, summary
  ) VALUES
    ('FILE', ${PROJECT_ID}, 'FILE_RESOURCE', '9000', 'field_upload.available', ${USER_ID}, 'MOBILE', '基线事件'),
    ('FILE', ${CROSS_PROJECT_ID}, 'FILE_RESOURCE', '9900', 'field_upload.available', ${USER_ID}, 'MOBILE', '跨项目事件');
" >/dev/null
pass "隔离移动会话、项目权限与事件夹具已建立"

OPENAPI="$(curl -fsS --connect-timeout 3 --max-time 30 "${BASE_URL}/v3/api-docs")"
if OPENAPI="${OPENAPI}" python3 - <<'PY'
import json
import os

paths = json.loads(os.environ["OPENAPI"]).get("paths", {})
assert "/api/mobile/v1/projects/{projectId}/changes" in paths
PY
then
  pass "OpenAPI 已注册移动项目变更路由"
else
  fail "OpenAPI 缺少移动项目变更路由"
fi

UNAUTH_CODE="$(curl -sS --connect-timeout 3 --max-time 30 -o "${STATE_DIR}/unauth.json" \
  -w '%{http_code}' "${BASE_URL}/api/mobile/v1/projects/${PROJECT_ID}/changes")"
if [[ "${UNAUTH_CODE}" == "401" || "${UNAUTH_CODE}" == "403" ]]; then
  pass "未登录轮询被拒绝"
else
  fail "未登录轮询未 fail-closed"
fi

AUTH_HEADER="Authorization: Bearer ${ACCESS_TOKEN}"
BASELINE="$(curl -fsS --connect-timeout 3 --max-time 30 \
  "${BASE_URL}/api/mobile/v1/projects/${PROJECT_ID}/changes" -H "${AUTH_HEADER}")"
BASELINE_CURSOR="$(json_value "${BASELINE}" "data['nextCursor']")"
if [[ "$(json_value "${BASELINE}" "payload['code'] == 'OK' and len(data['items']) == 0 and data['requiresFullRefresh'] is False")" == "true" ]] \
  && [[ -n "${BASELINE_CURSOR}" ]]; then
  pass "首轮轮询返回空基线与 opaque cursor"
else
  fail "首轮基线语义异常"
fi

mysql_exec "${CANDIDATE_SCHEMA}" "
  INSERT INTO data_asset_events (
    event_type, project_id, aggregate_type, aggregate_id, action_code,
    operator_id, source_type, summary
  ) VALUES
    ('FILE', ${PROJECT_ID}, 'FILE_RESOURCE', '9001', 'field_upload.available', ${USER_ID}, 'MOBILE', '增量事件'),
    ('JOB', ${PROJECT_ID}, 'INTERNAL_JOB', 'hidden', 'job.heartbeat', NULL, 'SYSTEM', '内部事件');
" >/dev/null
DELTA="$(curl -fsS --connect-timeout 3 --max-time 30 --get \
  "${BASE_URL}/api/mobile/v1/projects/${PROJECT_ID}/changes" \
  -H "${AUTH_HEADER}" --data-urlencode "afterCursor=${BASELINE_CURSOR}" --data-urlencode 'limit=50')"
if [[ "$(json_value "${DELTA}" "payload['code'] == 'OK' and len(data['items']) == 1 and data['items'][0]['eventType'] == 'FILE_AVAILABLE' and data['items'][0]['resourceId'] == '9001'")" == "true" ]] \
  && [[ "$(json_value "${DELTA}" "data['nextCursor'] != '${BASELINE_CURSOR}'")" == "true" ]]; then
  pass "真实 MySQL 增量事件可读且内部事件被安全过滤"
else
  fail "增量事件查询或游标推进异常"
fi

if RESPONSE="${DELTA}" python3 - <<'PY'
import json
import os

serialized = json.dumps(json.loads(os.environ["RESPONSE"]), ensure_ascii=False).lower()
blocked = ("/volumes/", "smb://", "nas://", "storage_uri", "object_key", '"bucket"', "secret", '"sql"')
assert not any(value in serialized for value in blocked), serialized
PY
then
  pass "变更响应未泄露存储定位或敏感字段"
else
  fail "变更响应包含禁出字段"
fi

CROSS_CODE="$(curl -sS --connect-timeout 3 --max-time 30 -o "${STATE_DIR}/cross.json" \
  -w '%{http_code}' "${BASE_URL}/api/mobile/v1/projects/${CROSS_PROJECT_ID}/changes" \
  -H "${AUTH_HEADER}")"
if [[ "${CROSS_CODE}" == "403" || "${CROSS_CODE}" == "404" ]]; then
  pass "跨项目变更轮询被拒绝"
else
  fail "移动会话可跨项目轮询"
fi

mysql_exec "${CANDIDATE_SCHEMA}" "
  UPDATE core_user_project_roles
  SET deleted=1
  WHERE user_id=${USER_ID} AND project_id=${PROJECT_ID} AND deleted=0;
" >/dev/null
REVOKED_CODE="$(curl -sS --connect-timeout 3 --max-time 30 -o "${STATE_DIR}/revoked.json" \
  -w '%{http_code}' "${BASE_URL}/api/mobile/v1/projects/${PROJECT_ID}/changes" \
  -H "${AUTH_HEADER}")"
if [[ "${REVOKED_CODE}" == "403" || "${REVOKED_CODE}" == "404" ]]; then
  pass "项目撤权后旧移动 token 立即不能轮询"
else
  fail "撤权后旧移动 token 仍可轮询"
fi

if ! rg -n 'NamedParameterJdbcTemplate|JdbcTemplate|data_asset_events' \
  "${ROOT_DIR}/backend/delivery-mobile/src/main/java/com/zhuoyu/delivery/mobile/change" >/dev/null; then
  pass "移动 Controller 未复制 DataHub SQL"
else
  fail "移动 Controller 出现直接 SQL 依赖"
fi

if [[ "${FAIL}" -ne 0 ]]; then
  exit 1
fi
