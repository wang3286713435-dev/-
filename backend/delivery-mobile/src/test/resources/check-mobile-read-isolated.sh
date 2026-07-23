#!/usr/bin/env bash
# MOBILE-READ: verify mobile unified file queries on port 18184 and an isolated schema.
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "$0")/../../../.." && pwd)"
APP_JAR="${APP_JAR:-${ROOT_DIR}/delivery-app/target/delivery-app-1.0.0-SNAPSHOT.jar}"
CANDIDATE_PORT="${CANDIDATE_PORT:-18184}"
BASE_URL="http://127.0.0.1:${CANDIDATE_PORT}"
DB_CONTAINER="${DB_CONTAINER:-delivery-mysql}"
FORMAL_DB="${FORMAL_DB:-delivery_platform}"
DB_ROOT_USER="${DB_ROOT_USER:-root}"
DB_ROOT_PASSWORD="${DB_ROOT_PASSWORD:-root123}"
PROJECT_ID="${PROJECT_ID:-503}"
CROSS_PROJECT_ID="${CROSS_PROJECT_ID:-504}"
RUN_ID="$(date +%Y%m%d%H%M%S)_$$"
STATE_DIR="${MOBILE_READ_STATE_DIR:-/tmp/delivery-mobile-read-${RUN_ID}}"
CANDIDATE_SCHEMA="delivery_mobile_read_${RUN_ID}"
CANDIDATE_USER="mobileread_$(date +%H%M%S)_$$"
CANDIDATE_PASSWORD="$(openssl rand -hex 24)"
ACCESS_TOKEN="mobile-read-access-${RUN_ID}-$(openssl rand -hex 12)"
REFRESH_TOKEN="mobile-read-refresh-${RUN_ID}-$(openssl rand -hex 12)"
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
    SELECT CONCAT(
      COUNT(1), ':', MAX(CAST(version AS UNSIGNED)), ':',
      SHA2(
        GROUP_CONCAT(
          CONCAT_WS('|', installed_rank, version, script, checksum, success)
          ORDER BY installed_rank SEPARATOR '||'
        ),
        256
      )
    )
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
    fail "脚本在完成验收断言前异常退出（exit=${exit_code}）"
  fi
  stop_pid "${CANDIDATE_PID}"
  mysql_server_exec "
    DROP DATABASE IF EXISTS \`${CANDIDATE_SCHEMA}\`;
    DROP USER IF EXISTS '${CANDIDATE_USER}'@'%';
  " >/dev/null 2>&1 || true
  rm -rf "${STATE_DIR}"

  local current_pid current_jar current_sha current_flyway
  current_pid="$(listener_pid 8080)"
  current_jar=""
  current_sha=""
  if [[ -n "${current_pid}" ]]; then
    current_jar="$(process_jar "${current_pid}" 2>/dev/null || true)"
    if [[ -n "${current_jar}" && -f "${current_jar}" ]]; then
      current_sha="$(shasum -a 256 "${current_jar}" | awk '{print $1}')"
    fi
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
  printf '\nMOBILE-READ result: PASS=%s FAIL=%s\n' "${PASS}" "${FAIL}"
  if [[ "${FAIL}" -ne 0 ]]; then
    exit_code=1
  fi
  exit "${exit_code}"
}
trap cleanup EXIT

wait_for_health() {
  for _ in {1..120}; do
    if curl -fsS --connect-timeout 2 --max-time 5 "${BASE_URL}/actuator/health" \
      | grep -q '"status":"UP"'; then
      return 0
    fi
    sleep 0.5
  done
  return 1
}

assert_ok() {
  local label="$1"
  local response="$2"
  if RESPONSE="${response}" python3 - <<'PY'
import json
import os

payload = json.loads(os.environ["RESPONSE"])
assert payload.get("code") == "OK", payload.get("code")
assert payload.get("traceId"), "traceId missing"
PY
  then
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

serialized = json.dumps(json.loads(os.environ["RESPONSE"]), ensure_ascii=False).lower()
blocked = (
    "/volumes/",
    "smb://",
    "nas://",
    "storage_uri",
    "object_key",
    "\"bucket\"",
    "access_key",
    "secret_key",
    "\"sql\"",
)
assert not any(value in serialized for value in blocked), serialized
PY
  then
    pass "${label}"
  else
    fail "${label}"
  fi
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
    "next": next,
    "iter": iter,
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

printf 'MOBILE-READ isolated unified file query verification\n'
cd "${ROOT_DIR}"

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
mysql_server_exec "CREATE DATABASE \`${CANDIDATE_SCHEMA}\` CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci;" >/dev/null
docker exec -e MYSQL_PWD="${DB_ROOT_PASSWORD}" "${DB_CONTAINER}" \
  mysqldump -u"${DB_ROOT_USER}" --single-transaction --quick --no-tablespaces \
  --set-gtid-purged=OFF --routines=false --events=false --triggers --no-data "${FORMAL_DB}" \
  | docker exec -i -e MYSQL_PWD="${DB_ROOT_PASSWORD}" "${DB_CONTAINER}" \
      mysql -u"${DB_ROOT_USER}" "${CANDIDATE_SCHEMA}"
docker exec -e MYSQL_PWD="${DB_ROOT_PASSWORD}" "${DB_CONTAINER}" \
  mysqldump -u"${DB_ROOT_USER}" --single-transaction --quick --no-tablespaces \
  --set-gtid-purged=OFF --skip-triggers --no-create-info --hex-blob \
  --ignore-table="${FORMAL_DB}.data_asset_scan_candidates" \
  --ignore-table="${FORMAL_DB}.core_audit_logs" \
  --ignore-table="${FORMAL_DB}.data_asset_events" \
  "${FORMAL_DB}" \
  | docker exec -i -e MYSQL_PWD="${DB_ROOT_PASSWORD}" "${DB_CONTAINER}" \
      mysql -u"${DB_ROOT_USER}" "${CANDIDATE_SCHEMA}"
mysql_exec "${CANDIDATE_SCHEMA}" "
  UPDATE data_objectification_jobs
  SET job_status='PAUSED', worker_lease_until=NULL
  WHERE job_status IN ('QUEUED','RUNNING');
  UPDATE data_asset_jobs
  SET status='CANCELED', completed_at=COALESCE(completed_at, CURRENT_TIMESTAMP)
  WHERE status='PENDING';
" >/dev/null
mysql_server_exec "
  CREATE USER '${CANDIDATE_USER}'@'%' IDENTIFIED BY '${CANDIDATE_PASSWORD}';
  GRANT ALL PRIVILEGES ON \`${CANDIDATE_SCHEMA}\`.* TO '${CANDIDATE_USER}'@'%';
" >/dev/null
if [[ "$(mysql_server_exec "SHOW GRANTS FOR '${CANDIDATE_USER}'@'%';")" == *"\`${CANDIDATE_SCHEMA}\`.*"* ]]; then
  pass "隔离 schema 已克隆且候选账号仅绑定隔离库"
else
  fail "候选数据库账号授权失败"
  exit 1
fi

ADMIN_ID="$(mysql_exec "${CANDIDATE_SCHEMA}" "
  SELECT id FROM core_users
  WHERE username='admin' AND deleted=0 AND status='ACTIVE' AND account_type='COMPANY'
  LIMIT 1;
")"
if [[ ! "${ADMIN_ID}" =~ ^[1-9][0-9]*$ ]]; then
  fail "隔离库缺少可复核的公司账号"
  exit 1
fi
if [[ "$(mysql_exec "${CANDIDATE_SCHEMA}" "
  SELECT COUNT(1)
  FROM core_user_project_roles
  WHERE user_id=${ADMIN_ID} AND project_id=${PROJECT_ID} AND deleted=0;
")" == "0" ]]; then
  fail "隔离账号缺少项目访问关系"
  exit 1
fi

ACCESS_HASH="$(token_digest "${ACCESS_TOKEN}")"
REFRESH_HASH="$(token_digest "${REFRESH_TOKEN}")"
mysql_exec "${CANDIDATE_SCHEMA}" "
  DELETE FROM mobile_device_sessions
  WHERE user_id=${ADMIN_ID} AND device_id='mobile-read-isolated';
  INSERT INTO mobile_device_sessions (
    user_id, device_id, device_name, platform, system_info,
    access_token_hash, refresh_token_hash,
    access_expires_at, refresh_expires_at, current_project_id,
    status, rotation_counter, last_seen_at
  ) VALUES (
    ${ADMIN_ID}, 'mobile-read-isolated', 'MOBILE-READ isolated', 'WECHAT_MINIAPP',
    'isolated-candidate', '${ACCESS_HASH}', '${REFRESH_HASH}',
    DATE_ADD(CURRENT_TIMESTAMP, INTERVAL 20 MINUTE),
    DATE_ADD(CURRENT_TIMESTAMP, INTERVAL 1 DAY),
    ${PROJECT_ID}, 'ACTIVE', 0, CURRENT_TIMESTAMP
  );
" >/dev/null
if [[ "$(mysql_exec "${CANDIDATE_SCHEMA}" "
  SELECT COUNT(1)
  FROM mobile_device_sessions s
  JOIN core_users u ON u.id=s.user_id AND u.deleted=0
  WHERE s.access_token_hash='${ACCESS_HASH}'
    AND s.status='ACTIVE'
    AND s.access_expires_at > UTC_TIMESTAMP()
    AND u.status='ACTIVE'
    AND u.account_type='COMPANY'
    AND s.current_project_id=${PROJECT_ID};
")" == "1" ]]; then
  pass "隔离移动会话已绑定项目 ${PROJECT_ID} 且 token 哈希可用"
else
  fail "隔离移动会话 token 夹具无效"
  exit 1
fi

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
  pass "18184 隔离候选健康"
else
  tail -n 120 "${LOG_FILE}" >&2 || true
  fail "18184 隔离候选启动失败"
  exit 1
fi

OPENAPI="$(curl -fsS --connect-timeout 3 --max-time 30 "${BASE_URL}/v3/api-docs")"
if OPENAPI="${OPENAPI}" python3 - <<'PY'
import json
import os

paths = json.loads(os.environ["OPENAPI"]).get("paths", {})
required = (
    "/api/mobile/v1/projects/{projectId}/files-v2/root",
    "/api/mobile/v1/projects/{projectId}/files-v2/directories/{directoryId}/entries",
    "/api/mobile/v1/projects/{projectId}/files-v2/search",
    "/api/mobile/v1/projects/{projectId}/files-v2/files/{fileId}",
)
assert all(path in paths for path in required), [path for path in required if path not in paths]
ticket_paths = [path for path in paths if path.startswith(
    "/api/mobile/v1/projects/{projectId}/files-v2/files/"
) and path.endswith("-tickets")]
assert not ticket_paths, ticket_paths
PY
then
  pass "OpenAPI 包含四条 MOBILE-READ 路由，未伪造移动票据端点"
else
  fail "MOBILE-READ OpenAPI 路由异常"
fi

UNAUTH_CODE="$(curl -sS --connect-timeout 3 --max-time 30 -o "${STATE_DIR}/unauth.json" \
  -w '%{http_code}' "${BASE_URL}/api/mobile/v1/projects/${PROJECT_ID}/files-v2/root")"
if [[ "${UNAUTH_CODE}" == "401" || "${UNAUTH_CODE}" == "403" ]]; then
  pass "未登录移动查询被拒绝"
else
  fail "未登录移动查询未 fail-closed"
fi

AUTH_HEADER="Authorization: Bearer ${ACCESS_TOKEN}"
ROOT_HTTP_CODE="$(curl -sS --connect-timeout 3 --max-time 30 \
  -o "${STATE_DIR}/root.json" -w '%{http_code}' \
  "${BASE_URL}/api/mobile/v1/projects/${PROJECT_ID}/files-v2/root?limit=1" \
  -H "${AUTH_HEADER}")"
ROOT_RESPONSE="$(cat "${STATE_DIR}/root.json")"
if [[ "${ROOT_HTTP_CODE}" != "200" ]]; then
  RESPONSE="${ROOT_RESPONSE}" python3 - <<'PY' >&2
import json
import os

payload = json.loads(os.environ["RESPONSE"])
print("mobile root rejected:", payload.get("code"), payload.get("message"))
PY
  sleep 0.5
  rg -n "SecurityFilterChain|Securing GET|AnonymousAuthenticationFilter|MobileAccessTokenFilter" \
    "${LOG_FILE}" | tail -n 80 >&2 || true
  tail -n 160 "${LOG_FILE}" >&2 || true
  fail "有效移动 token 未通过查询认证（HTTP ${ROOT_HTTP_CODE}）"
  exit 1
fi
assert_ok "移动根目录服务端分页查询" "${ROOT_RESPONSE}"
if [[ "$(json_value "${ROOT_RESPONSE}" "data['projectId']")" == "${PROJECT_ID}" ]] \
  && [[ "$(json_value "${ROOT_RESPONSE}" "len(data['items']) <= 1")" == "true" ]] \
  && [[ "$(json_value "${ROOT_RESPONSE}" "data['identityMode'] in ('CANONICAL', 'LEGACY_HYBRID')")" == "true" ]]; then
  pass "移动根目录保持项目、identityMode 与分页语义"
else
  fail "移动根目录上下文异常"
fi
assert_safe "移动根目录响应禁出字段扫描" "${ROOT_RESPONSE}"

ROOT_ALL="$(curl -fsS --connect-timeout 3 --max-time 30 \
  "${BASE_URL}/api/mobile/v1/projects/${PROJECT_ID}/files-v2/root?limit=50" \
  -H "${AUTH_HEADER}")"
DIRECTORY_ID="$(json_value "${ROOT_ALL}" "next((item['access']['identity']['directoryId'] for item in data['items'] if item['access']['resourceType'] == 'DIRECTORY'), '')")"
if [[ -n "${DIRECTORY_ID}" ]]; then
  ENTRIES_RESPONSE="$(curl -fsS --connect-timeout 3 --max-time 30 \
    "${BASE_URL}/api/mobile/v1/projects/${PROJECT_ID}/files-v2/directories/${DIRECTORY_ID}/entries?limit=10" \
    -H "${AUTH_HEADER}")"
  assert_ok "移动目录按层读取" "${ENTRIES_RESPONSE}"
  if [[ "$(json_value "${ENTRIES_RESPONSE}" "data['directoryId'] == '${DIRECTORY_ID}' and len(data['breadcrumbs']) >= 2")" == "true" ]]; then
    pass "目录读取保留 opaque directoryId 与 breadcrumbs"
  else
    fail "移动目录读取上下文异常"
  fi
else
  fail "隔离项目根目录没有可验证目录"
fi

SEARCH_TERM="$(mysql_exec "${CANDIDATE_SCHEMA}" "
  SELECT LEFT(original_name, LEAST(12, CHAR_LENGTH(original_name)))
  FROM data_file_resources
  WHERE project_id=${PROJECT_ID}
    AND deleted=0
    AND delete_token=0
    AND UPPER(COALESCE(process_status, 'ACTIVE')) NOT IN (
      'QUARANTINED', 'DELETED', 'DELETE_REQUESTED', 'PENDING_DELETE'
    )
    AND logical_quarantine_record_id IS NULL
    AND original_name IS NOT NULL
    AND TRIM(original_name)<>''
  ORDER BY id
  LIMIT 1;
")"
SEARCH_RESPONSE="$(curl -fsS --connect-timeout 3 --max-time 30 --get \
  "${BASE_URL}/api/mobile/v1/projects/${PROJECT_ID}/files-v2/search" \
  -H "${AUTH_HEADER}" \
  --data-urlencode "q=${SEARCH_TERM}" --data-urlencode 'scope=PROJECT' --data-urlencode 'limit=2')"
assert_ok "移动项目级服务端搜索" "${SEARCH_RESPONSE}"
FILE_ID="$(json_value "${SEARCH_RESPONSE}" "next((item['access']['identity']['fileId'] for item in data['items'] if item['access']['resourceType'] == 'FILE'), '')")"
if [[ -n "${FILE_ID}" ]] \
  && [[ "$(json_value "${SEARCH_RESPONSE}" "len(data['items']) <= 2 and data['total'] >= len(data['items'])")" == "true" ]]; then
  pass "搜索返回 opaque fileId、total 与服务端分页"
else
  fail "移动搜索未返回可验证文件"
fi
assert_safe "移动搜索响应禁出字段扫描" "${SEARCH_RESPONSE}"

DETAIL_RESPONSE="$(curl -fsS --connect-timeout 3 --max-time 30 \
  "${BASE_URL}/api/mobile/v1/projects/${PROJECT_ID}/files-v2/files/${FILE_ID}" \
  -H "${AUTH_HEADER}")"
assert_ok "移动文件详情查询" "${DETAIL_RESPONSE}"
if [[ "$(json_value "${DETAIL_RESPONSE}" "data['access']['identity']['fileId'] == '${FILE_ID}'")" == "true" ]] \
  && [[ "$(json_value "${DETAIL_RESPONSE}" "data['access']['storageState'] in ('NAS_ONLY', 'OBJECT_STORED', 'OBJECT_REPAIR_REQUIRED')")" == "true" ]]; then
  pass "详情保持 opaque 身份与权威存储状态"
else
  fail "移动文件详情身份或状态异常"
fi
assert_safe "移动详情响应禁出字段扫描" "${DETAIL_RESPONSE}"

CROSS_CODE="$(curl -sS --connect-timeout 3 --max-time 30 -o "${STATE_DIR}/cross.json" \
  -w '%{http_code}' "${BASE_URL}/api/mobile/v1/projects/${CROSS_PROJECT_ID}/files-v2/root" \
  -H "${AUTH_HEADER}")"
if [[ "${CROSS_CODE}" == "403" || "${CROSS_CODE}" == "404" ]]; then
  pass "移动会话跨项目读取被拒绝"
else
  fail "移动会话可跨项目读取"
fi

mysql_exec "${CANDIDATE_SCHEMA}" "
  UPDATE core_user_project_roles
  SET deleted=1
  WHERE user_id=${ADMIN_ID} AND project_id=${PROJECT_ID} AND deleted=0;
" >/dev/null
REVOKED_CODE="$(curl -sS --connect-timeout 3 --max-time 30 -o "${STATE_DIR}/revoked.json" \
  -w '%{http_code}' "${BASE_URL}/api/mobile/v1/projects/${PROJECT_ID}/files-v2/root" \
  -H "${AUTH_HEADER}")"
if [[ "${REVOKED_CODE}" == "403" || "${REVOKED_CODE}" == "404" ]]; then
  pass "项目成员撤权后同一移动 token 立即失效"
else
  fail "撤权后旧移动 token 仍可读取文件"
fi

if ! rg -n "NamedParameterJdbcTemplate|JdbcTemplate|data_file_resources|storage_uri|object_key" \
  "${ROOT_DIR}/delivery-mobile/src/main/java/com/zhuoyu/delivery/mobile/file" >/dev/null; then
  pass "MOBILE-READ 未复制 DataHub SQL 或新增移动 Repository"
else
  fail "MOBILE-READ 出现直接 SQL/底层定位依赖"
fi
