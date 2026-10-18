#!/usr/bin/env bash
# MOBILE-ACCESS: verify mobile opaque tickets and Range content on isolated resources.
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "$0")/../.." && pwd)"
APP_JAR="${APP_JAR:-${ROOT_DIR}/backend/delivery-app/target/delivery-app-1.0.0-SNAPSHOT.jar}"
CANDIDATE_PORT="${CANDIDATE_PORT:-18184}"
KEEP_CANDIDATE="${KEEP_CANDIDATE:-false}"
KEEP_ON_FAILURE="${MOBILE_ACCESS_KEEP_ON_FAILURE:-false}"
BASE_URL="http://127.0.0.1:${CANDIDATE_PORT}"
DB_CONTAINER="${DB_CONTAINER:-delivery-mysql}"
FORMAL_DB="${FORMAL_DB:-delivery_platform}"
DB_ROOT_USER="${DB_ROOT_USER:-root}"
DB_ROOT_PASSWORD="${DB_ROOT_PASSWORD:-root123}"
PROJECT_ID="${PROJECT_ID:-503}"
CROSS_PROJECT_ID="${CROSS_PROJECT_ID:-504}"
MINIO_IMAGE="${MINIO_IMAGE:-minio/minio:RELEASE.2025-04-22T22-12-26Z}"
MINIO_MC_IMAGE="${MINIO_MC_IMAGE:-minio/mc:RELEASE.2025-04-16T18-13-26Z}"
RUN_ID="$(date +%Y%m%d%H%M%S)_$$"
STATE_DIR="${MOBILE_ACCESS_STATE_DIR:-/tmp/delivery-mobile-access-${RUN_ID}}"
CANDIDATE_SCHEMA="delivery_mobile_access_${RUN_ID}"
CANDIDATE_USER="mobileaccess_$(date +%H%M%S)_$$"
CANDIDATE_PASSWORD="$(openssl rand -hex 24)"
ACCESS_TOKEN="mobile-access-${RUN_ID}-$(openssl rand -hex 12)"
REFRESH_TOKEN="mobile-refresh-${RUN_ID}-$(openssl rand -hex 12)"
SECOND_ACCESS_TOKEN="mobile-access-second-${RUN_ID}-$(openssl rand -hex 12)"
SECOND_REFRESH_TOKEN="mobile-refresh-second-${RUN_ID}-$(openssl rand -hex 12)"
MINIO_CONTAINER="delivery-mobile-access-minio-${RUN_ID}"
MINIO_PORT="${MOBILE_ACCESS_MINIO_PORT:-$((20000 + ($$ % 10000)))}"
MINIO_ACCESS_KEY="mobileaccess${RUN_ID//[^0-9]/}"
MINIO_SECRET_KEY="$(openssl rand -hex 24)"
MINIO_BUCKET="mobile-access-${RUN_ID//_/-}"
MINIO_OBJECT_KEY="fixtures/mobile-access.pdf"
CANDIDATE_PID=""
FORMAL_PID=""
FORMAL_JAR=""
FORMAL_JAR_SHA=""
FORMAL_FLYWAY=""
PROJECT_ROLE_IDS=""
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
  docker rm -f "${MINIO_CONTAINER}" >/dev/null 2>&1 || true
  mysql_server_exec "
    DROP DATABASE IF EXISTS \`${CANDIDATE_SCHEMA}\`;
    DROP USER IF EXISTS '${CANDIDATE_USER}'@'%';
  " >/dev/null 2>&1 || true
  rm -rf "${STATE_DIR}"
  for _ in {1..20}; do
    if [[ -z "$(listener_pid "${CANDIDATE_PORT}")" ]] \
      && [[ -z "$(listener_pid "${MINIO_PORT}")" ]] \
      && ! docker ps -a --format '{{.Names}}' | grep -qx "${MINIO_CONTAINER}"; then
      break
    fi
    sleep 0.25
  done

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
    && [[ -z "$(listener_pid "${MINIO_PORT}")" ]] \
    && ! docker ps -a --format '{{.Names}}' | grep -qx "${MINIO_CONTAINER}" \
    && [[ "$(mysql_server_exec "SELECT COUNT(1) FROM information_schema.schemata WHERE schema_name='${CANDIDATE_SCHEMA}';")" == "0" ]] \
    && [[ "$(mysql_server_exec "SELECT COUNT(1) FROM mysql.user WHERE user='${CANDIDATE_USER}';")" == "0" ]]; then
    pass "18184、隔离 schema、受限账号、一次性 MinIO 和临时凭据已清理"
  else
    fail "隔离候选资源清理不完整"
    exit_code=1
  fi
  printf '\nMOBILE-ACCESS result: PASS=%s FAIL=%s\n' "${PASS}" "${FAIL}"
  if [[ "${FAIL}" -ne 0 ]]; then
    exit_code=1
  fi
  exit "${exit_code}"
}

wait_for_health() {
  for _ in {1..120}; do
    if ! kill -0 "${CANDIDATE_PID}" >/dev/null 2>&1; then
      return 1
    fi
    local active_listener
    active_listener="$(listener_pid "${CANDIDATE_PORT}")"
    if [[ -n "${active_listener}" && "${active_listener}" != "${CANDIDATE_PID}" ]]; then
      return 1
    fi
    if [[ "${active_listener}" == "${CANDIDATE_PID}" ]] \
      && curl -fsS --connect-timeout 2 --max-time 5 "${BASE_URL}/actuator/health" \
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

printf 'MOBILE-ACCESS isolated mobile ticket verification\n'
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

if [[ -n "$(listener_pid "${MINIO_PORT}")" ]]; then
  fail "一次性 MinIO 端口 ${MINIO_PORT} 已被占用"
  exit 1
fi
trap cleanup EXIT
mkdir -p "${STATE_DIR}/tmp"
chmod 700 "${STATE_DIR}"
FIXTURE_CONTENT_FILE="${STATE_DIR}/mobile-access.pdf"
printf 'MOBILE-ACCESS isolated object %s\n' "${RUN_ID}" >"${FIXTURE_CONTENT_FILE}"
FIXTURE_SIZE="$(wc -c <"${FIXTURE_CONTENT_FILE}" | tr -d ' ')"
FIXTURE_CHECKSUM="$(shasum -a 256 "${FIXTURE_CONTENT_FILE}" | awk '{print $1}')"
docker run -d --name "${MINIO_CONTAINER}" \
  -p "127.0.0.1:${MINIO_PORT}:9000" \
  -e "MINIO_ROOT_USER=${MINIO_ACCESS_KEY}" \
  -e "MINIO_ROOT_PASSWORD=${MINIO_SECRET_KEY}" \
  -v "${STATE_DIR}/minio:/data" \
  "${MINIO_IMAGE}" server /data >/dev/null
for _ in {1..60}; do
  if curl -fsS --connect-timeout 2 --max-time 3 \
    "http://127.0.0.1:${MINIO_PORT}/minio/health/ready" >/dev/null 2>&1; then
    break
  fi
  sleep 0.5
done
if ! curl -fsS --connect-timeout 2 --max-time 3 \
  "http://127.0.0.1:${MINIO_PORT}/minio/health/ready" >/dev/null 2>&1; then
  fail "一次性 MinIO 启动失败"
  exit 1
fi
docker run --rm --network "container:${MINIO_CONTAINER}" \
  --entrypoint /bin/sh \
  -v "${STATE_DIR}:/fixtures:ro" \
  -e "MINIO_ACCESS_KEY=${MINIO_ACCESS_KEY}" \
  -e "MINIO_SECRET_KEY=${MINIO_SECRET_KEY}" \
  -e "MINIO_BUCKET=${MINIO_BUCKET}" \
  -e "MINIO_OBJECT_KEY=${MINIO_OBJECT_KEY}" \
  "${MINIO_MC_IMAGE}" -c '
    mc alias set isolated http://127.0.0.1:9000 "$MINIO_ACCESS_KEY" "$MINIO_SECRET_KEY" >/dev/null
    mc mb --ignore-existing "isolated/$MINIO_BUCKET" >/dev/null
    mc cp /fixtures/mobile-access.pdf \
      "isolated/$MINIO_BUCKET/$MINIO_OBJECT_KEY" >/dev/null
  '
pass "一次性 MinIO 已启动并写入隔离对象"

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
  fail "隔离库缺少可复核的项目角色来源账号"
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
MOBILE_FIXTURE_USERNAME="mobile-access-${RUN_ID}"
mysql_exec "${CANDIDATE_SCHEMA}" "
  INSERT INTO core_users (
    username, password_hash, display_name, status, auth_version, account_type, deleted, delete_token
  )
  SELECT '${MOBILE_FIXTURE_USERNAME}', password_hash, 'MOBILE-ACCESS 隔离成员',
         'ACTIVE', 1, 'COMPANY', 0, 0
  FROM core_users
  WHERE id=${ADMIN_ID};
  SET @mobile_fixture_user_id = LAST_INSERT_ID();
  INSERT INTO core_user_project_roles (user_id, project_id, role_id, grant_source)
  SELECT @mobile_fixture_user_id, source.project_id, source.role_id, 'MANUAL'
  FROM (
    SELECT DISTINCT project_id, role_id
    FROM core_user_project_roles
    WHERE user_id=${ADMIN_ID} AND project_id=${PROJECT_ID} AND deleted=0
  ) source;
" >/dev/null
MOBILE_USER_ID="$(mysql_exec "${CANDIDATE_SCHEMA}" "
  SELECT id
  FROM core_users
  WHERE username='${MOBILE_FIXTURE_USERNAME}' AND deleted=0 AND status='ACTIVE'
  LIMIT 1;
")"
if [[ ! "${MOBILE_USER_ID}" =~ ^[1-9][0-9]*$ ]]; then
  fail "隔离普通项目成员夹具建立失败"
  exit 1
fi
PROJECT_ROLE_IDS="$(mysql_exec "${CANDIDATE_SCHEMA}" "
  SELECT GROUP_CONCAT(id ORDER BY id)
  FROM core_user_project_roles
  WHERE user_id=${MOBILE_USER_ID} AND project_id=${PROJECT_ID} AND deleted=0;
")"
if [[ ! "${PROJECT_ROLE_IDS}" =~ ^[1-9][0-9]*(,[1-9][0-9]*)*$ ]]; then
  fail "隔离普通项目成员角色夹具无效"
  exit 1
fi
USER_AUTH_VERSION="$(mysql_exec "${CANDIDATE_SCHEMA}" "
  SELECT auth_version
  FROM core_users
  WHERE id=${MOBILE_USER_ID} AND deleted=0 AND status='ACTIVE' AND account_type='COMPANY';
")"
if [[ ! "${USER_AUTH_VERSION}" =~ ^[1-9][0-9]*$ ]]; then
  fail "隔离账号授权版本夹具无效"
  exit 1
fi

ACCESS_HASH="$(token_digest "${ACCESS_TOKEN}")"
REFRESH_HASH="$(token_digest "${REFRESH_TOKEN}")"
SECOND_ACCESS_HASH="$(token_digest "${SECOND_ACCESS_TOKEN}")"
SECOND_REFRESH_HASH="$(token_digest "${SECOND_REFRESH_TOKEN}")"
mysql_exec "${CANDIDATE_SCHEMA}" "
  DELETE FROM mobile_device_sessions
  WHERE user_id=${MOBILE_USER_ID}
    AND device_id IN ('mobile-access-isolated', 'mobile-access-second');
  INSERT INTO mobile_device_sessions (
    user_id, user_auth_version, device_id, device_name, platform, system_info,
    access_token_hash, refresh_token_hash,
    access_expires_at, refresh_expires_at, current_project_id,
    status, rotation_counter, last_seen_at
  ) VALUES (
    ${MOBILE_USER_ID}, ${USER_AUTH_VERSION}, 'mobile-access-isolated', 'MOBILE-ACCESS isolated', 'WECHAT_MINIAPP',
    'isolated-candidate', '${ACCESS_HASH}', '${REFRESH_HASH}',
    DATE_ADD(CURRENT_TIMESTAMP, INTERVAL 20 MINUTE),
    DATE_ADD(CURRENT_TIMESTAMP, INTERVAL 1 DAY),
    ${PROJECT_ID}, 'ACTIVE', 0, CURRENT_TIMESTAMP
  ), (
    ${MOBILE_USER_ID}, ${USER_AUTH_VERSION}, 'mobile-access-second', 'MOBILE-ACCESS second', 'WECHAT_MINIAPP',
    'isolated-candidate', '${SECOND_ACCESS_HASH}', '${SECOND_REFRESH_HASH}',
    DATE_ADD(CURRENT_TIMESTAMP, INTERVAL 20 MINUTE),
    DATE_ADD(CURRENT_TIMESTAMP, INTERVAL 1 DAY),
    ${PROJECT_ID}, 'ACTIVE', 0, CURRENT_TIMESTAMP
  );
" >/dev/null
if [[ "$(mysql_exec "${CANDIDATE_SCHEMA}" "
  SELECT COUNT(1)
  FROM mobile_device_sessions s
  JOIN core_users u ON u.id=s.user_id AND u.deleted=0
  WHERE s.status='ACTIVE'
    AND s.access_expires_at > UTC_TIMESTAMP()
    AND u.status='ACTIVE'
    AND u.account_type='COMPANY'
    AND s.current_project_id=${PROJECT_ID}
    AND s.user_auth_version = u.auth_version
    AND s.access_token_hash IN ('${ACCESS_HASH}', '${SECOND_ACCESS_HASH}');
")" == "2" ]]; then
  pass "两个隔离移动会话均绑定项目 ${PROJECT_ID}、账号授权版本与 token 哈希"
else
  fail "隔离移动会话 token 或账号授权版本夹具无效"
  exit 1
fi

ROOT_DIRECTORY_ID="$(mysql_exec "${CANDIDATE_SCHEMA}" "
  SELECT root_directory_id
  FROM data_project_storage_workspaces
  WHERE project_id=${PROJECT_ID}
    AND deleted=0
    AND delete_token=0
  LIMIT 1;
")"
if [[ ! "${ROOT_DIRECTORY_ID}" =~ ^[1-9][0-9]*$ ]]; then
  fail "隔离项目缺少逻辑根目录"
  exit 1
fi
OBJECT_ASSET_UUID="$(uuidgen | tr '[:upper:]' '[:lower:]')"
NAS_ASSET_UUID="$(uuidgen | tr '[:upper:]' '[:lower:]')"
OBJECT_FILE_NAME="mobile-access-${RUN_ID}.pdf"
NAS_FILE_NAME="mobile-nas-only-${RUN_ID}.pdf"
mysql_exec "${CANDIDATE_SCHEMA}" "
  INSERT INTO data_file_resources (
    asset_uuid, project_id, original_name, file_kind, mime_type, size_bytes,
    storage_uri, logical_path, logical_directory_id, storage_provider,
    checksum, source_type, source_state, version_no, process_status,
    review_status, last_verified_at
  ) VALUES
    (
      '${OBJECT_ASSET_UUID}', ${PROJECT_ID}, '${OBJECT_FILE_NAME}', 'DOCUMENT',
      'application/pdf', ${FIXTURE_SIZE},
      'minio://${MINIO_BUCKET}/${MINIO_OBJECT_KEY}', '${OBJECT_FILE_NAME}',
      ${ROOT_DIRECTORY_ID}, 'MINIO', '${FIXTURE_CHECKSUM}', 'SYSTEM',
      'SOURCE_ACTIVE', 'V1', 'PROCESSED', 'APPROVED', CURRENT_TIMESTAMP
    ),
    (
      '${NAS_ASSET_UUID}', ${PROJECT_ID}, '${NAS_FILE_NAME}', 'DOCUMENT',
      'application/pdf', ${FIXTURE_SIZE},
      'nas:///isolated/${NAS_FILE_NAME}', '${NAS_FILE_NAME}',
      ${ROOT_DIRECTORY_ID}, 'NAS', '${FIXTURE_CHECKSUM}', 'SYSTEM',
      'SOURCE_ACTIVE', 'V1', 'PROCESSED', 'APPROVED', CURRENT_TIMESTAMP
    );

  SET @object_file_id = (
    SELECT id FROM data_file_resources WHERE asset_uuid='${OBJECT_ASSET_UUID}'
  );
  INSERT INTO data_storage_objects (
    provider, bucket, object_key, checksum, content_type, size_bytes,
    source_provider, storage_state, migration_status, last_verified_at
  ) VALUES (
    'MINIO', '${MINIO_BUCKET}', '${MINIO_OBJECT_KEY}', '${FIXTURE_CHECKSUM}',
    'application/pdf', ${FIXTURE_SIZE}, 'ISOLATED',
    'OBJECT_STORED', 'COMPLETED', CURRENT_TIMESTAMP
  );
  SET @object_id = (
    SELECT id FROM data_storage_objects
    WHERE provider='MINIO' AND bucket='${MINIO_BUCKET}'
      AND object_key='${MINIO_OBJECT_KEY}' AND delete_token=0
  );
  INSERT INTO data_file_object_versions (
    file_id, storage_object_id, version_no, active, storage_state,
    migration_status, checksum, content_type, size_bytes, last_verified_at
  ) VALUES (
    @object_file_id, @object_id, 'V1', 1, 'OBJECT_STORED', 'COMPLETED',
    '${FIXTURE_CHECKSUM}', 'application/pdf', ${FIXTURE_SIZE}, CURRENT_TIMESTAMP
  );
  SET @object_version_id = LAST_INSERT_ID();
  INSERT INTO data_file_revisions (
    project_id, file_id, revision_no, version_label, supersedes_revision_id,
    source_upload_session_id, original_name, mime_type, size_bytes, checksum,
    remark, status, uploaded_by, uploaded_at, processed_at
  ) VALUES (
    ${PROJECT_ID}, @object_file_id, 1, 'V1', NULL,
    'MOBILE-ACCESS:${RUN_ID}', '${OBJECT_FILE_NAME}', 'application/pdf',
    ${FIXTURE_SIZE}, '${FIXTURE_CHECKSUM}', '隔离移动票据夹具', 'READY',
    ${MOBILE_USER_ID}, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP
  );
  SET @revision_id = LAST_INSERT_ID();
  INSERT INTO data_file_revision_objects (
    project_id, file_id, revision_id, object_version_id,
    binding_type, current_read, created_by
  ) VALUES (
    ${PROJECT_ID}, @object_file_id, @revision_id, @object_version_id,
    'UPLOAD_SOURCE', 1, ${MOBILE_USER_ID}
  );
  UPDATE data_file_resources
  SET current_revision_id=@revision_id
  WHERE id=@object_file_id AND project_id=${PROJECT_ID};
" >/dev/null
OBJECT_FILE_INTERNAL_ID="$(mysql_exec "${CANDIDATE_SCHEMA}" "
  SELECT id FROM data_file_resources WHERE asset_uuid='${OBJECT_ASSET_UUID}';
")"
OBJECT_REVISION_INTERNAL_ID="$(mysql_exec "${CANDIDATE_SCHEMA}" "
  SELECT current_revision_id FROM data_file_resources WHERE id=${OBJECT_FILE_INTERNAL_ID};
")"
if [[ "${OBJECT_FILE_INTERNAL_ID}" =~ ^[1-9][0-9]*$ ]] \
  && [[ "${OBJECT_REVISION_INTERNAL_ID}" =~ ^[1-9][0-9]*$ ]]; then
  pass "隔离 schema 已建立对象化版本文件与 NAS_ONLY 对照文件"
else
  fail "隔离移动票据文件夹具建立失败"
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
delivery.storage.minio.enabled=true
delivery.storage.minio.endpoint=http://127.0.0.1:${MINIO_PORT}
delivery.storage.minio.access-key=${MINIO_ACCESS_KEY}
delivery.storage.minio.secret-key=${MINIO_SECRET_KEY}
delivery.storage.minio.default-bucket=${MINIO_BUCKET}
delivery.storage.read-policy.object-first-enabled=true
delivery.storage.read-policy.nas-fallback-enabled=false
EOF
chmod 600 "${CONFIG_FILE}"
if [[ "${KEEP_CANDIDATE}" == "true" ]]; then
  nohup java -Djava.io.tmpdir="${STATE_DIR}/tmp" \
    -Ddelivery.local-minio-env-file="${STATE_DIR}/no-private-minio.env" \
    -jar "${APP_JAR}" \
    --spring.config.additional-location="file:${CONFIG_FILE}" \
    >"${LOG_FILE}" 2>&1 </dev/null &
else
  java -Djava.io.tmpdir="${STATE_DIR}/tmp" \
    -Ddelivery.local-minio-env-file="${STATE_DIR}/no-private-minio.env" \
    -jar "${APP_JAR}" \
    --spring.config.additional-location="file:${CONFIG_FILE}" \
    >"${LOG_FILE}" 2>&1 &
fi
CANDIDATE_PID=$!

if wait_for_health; then
  CANDIDATE_PID="$(listener_pid "${CANDIDATE_PORT}")"
  pass "${CANDIDATE_PORT} 隔离候选健康且监听 PID 与本次进程一致"
else
  tail -n 120 "${LOG_FILE}" >&2 || true
  fail "${CANDIDATE_PORT} 隔离候选启动失败或端口被并发候选抢占"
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
    "/api/mobile/v1/projects/{projectId}/files-v2/files/{fileId}/preview-tickets",
    "/api/mobile/v1/projects/{projectId}/files-v2/files/{fileId}/download-tickets",
    "/api/mobile/v1/projects/{projectId}/files-v2/files/{fileId}/revisions/{revisionId}/preview-tickets",
    "/api/mobile/v1/projects/{projectId}/files-v2/files/{fileId}/revisions/{revisionId}/download-tickets",
    "/api/mobile/v1/file-content/{ticket}",
)
assert all(path in paths for path in required), [path for path in required if path not in paths]
expected_operations = {
    required[4]: ("post", "createMobileCurrentFilePreviewTicket"),
    required[5]: ("post", "createMobileCurrentFileDownloadTicket"),
    required[6]: ("post", "createMobileRevisionFilePreviewTicket"),
    required[7]: ("post", "createMobileRevisionFileDownloadTicket"),
    required[8]: ("get", "readMobileFileAccessTicketContent"),
}
for path, (method, operation_id) in expected_operations.items():
    assert paths[path][method]["operationId"] == operation_id, (path, paths[path][method])
PY
then
  pass "OpenAPI 包含 MOBILE-READ、四条签票路由及唯一内容路由"
else
  fail "MOBILE-ACCESS OpenAPI 路由或 operationId 异常"
fi
if PLATFORM_OPENAPI_URL="${BASE_URL}/v3/api-docs" \
  corepack pnpm --dir "${ROOT_DIR}/packages/platform-contracts" check:generated >/dev/null; then
  pass "共享 TypeScript 契约与 ${CANDIDATE_PORT} OpenAPI 一致"
else
  fail "共享 TypeScript 契约未与 ${CANDIDATE_PORT} OpenAPI 同步"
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

OBJECT_SEARCH_RESPONSE="$(curl -fsS --connect-timeout 3 --max-time 30 --get \
  "${BASE_URL}/api/mobile/v1/projects/${PROJECT_ID}/files-v2/search" \
  -H "${AUTH_HEADER}" \
  --data-urlencode "q=${OBJECT_FILE_NAME}" --data-urlencode 'scope=PROJECT' \
  --data-urlencode 'limit=10')"
OBJECT_FILE_HANDLE="$(json_value "${OBJECT_SEARCH_RESPONSE}" "next((item['access']['identity']['fileId'] for item in data['items'] if item['name'] == '${OBJECT_FILE_NAME}'), '')")"
OBJECT_DETAIL_RESPONSE="$(curl -fsS --connect-timeout 3 --max-time 30 \
  "${BASE_URL}/api/mobile/v1/projects/${PROJECT_ID}/files-v2/files/${OBJECT_FILE_HANDLE}" \
  -H "${AUTH_HEADER}")"
OBJECT_REVISION_HANDLE="$(json_value "${OBJECT_DETAIL_RESPONSE}" "data['access']['identity']['revisionId']")"
NAS_SEARCH_RESPONSE="$(curl -fsS --connect-timeout 3 --max-time 30 --get \
  "${BASE_URL}/api/mobile/v1/projects/${PROJECT_ID}/files-v2/search" \
  -H "${AUTH_HEADER}" \
  --data-urlencode "q=${NAS_FILE_NAME}" --data-urlencode 'scope=PROJECT' \
  --data-urlencode 'limit=10')"
NAS_FILE_HANDLE="$(json_value "${NAS_SEARCH_RESPONSE}" "next((item['access']['identity']['fileId'] for item in data['items'] if item['name'] == '${NAS_FILE_NAME}'), '')")"
if [[ -n "${OBJECT_FILE_HANDLE}" && -n "${OBJECT_REVISION_HANDLE}" && -n "${NAS_FILE_HANDLE}" ]]; then
  pass "隔离对象和 NAS_ONLY 文件均取得 opaque fileId/revisionId"
else
  fail "隔离票据夹具未能通过统一查询定位"
  exit 1
fi

PREVIEW_TICKET_RESPONSE="$(curl -fsS --connect-timeout 3 --max-time 30 -X POST \
  "${BASE_URL}/api/mobile/v1/projects/${PROJECT_ID}/files-v2/files/${OBJECT_FILE_HANDLE}/preview-tickets" \
  -H "${AUTH_HEADER}")"
assert_ok "当前版本创建移动预览票据" "${PREVIEW_TICKET_RESPONSE}"
assert_safe "移动预览票据响应禁出字段扫描" "${PREVIEW_TICKET_RESPONSE}"
PREVIEW_CONTENT_PATH="$(json_value "${PREVIEW_TICKET_RESPONSE}" "data['contentPath']")"
if [[ "${PREVIEW_CONTENT_PATH}" == /api/mobile/v1/file-content/* ]] \
  && [[ "$(json_value "${PREVIEW_TICKET_RESPONSE}" "data['projectId'] == '${PROJECT_ID}' and data['fileId'] == '${OBJECT_FILE_HANDLE}' and data['revisionId'] == '${OBJECT_REVISION_HANDLE}' and data['action'] == 'PREVIEW' and data['rangeSupported'] is True")" == "true" ]]; then
  pass "当前版本签票冻结 opaque revisionId 和唯一同源内容前缀"
else
  fail "移动预览票据身份或 contentPath 异常"
fi
PREVIEW_HTTP_CODE="$(curl -sS --connect-timeout 3 --max-time 30 \
  -H "${AUTH_HEADER}" -D "${STATE_DIR}/preview.headers" \
  -o "${STATE_DIR}/preview.body" -w '%{http_code}' \
  "${BASE_URL}${PREVIEW_CONTENT_PATH}")"
if [[ "${PREVIEW_HTTP_CODE}" == "200" ]] \
  && cmp -s "${FIXTURE_CONTENT_FILE}" "${STATE_DIR}/preview.body" \
  && rg -qi '^Content-Disposition: inline' "${STATE_DIR}/preview.headers" \
  && rg -qi '^Cache-Control: .*no-store' "${STATE_DIR}/preview.headers"; then
  pass "移动预览从一次性 MinIO 读取且使用受控安全响应头"
else
  fail "移动预览内容或响应头异常"
fi

REPLAY_CODE="$(curl -sS --connect-timeout 3 --max-time 30 \
  -H "Authorization: Bearer ${SECOND_ACCESS_TOKEN}" \
  -o "${STATE_DIR}/replay.json" -w '%{http_code}' \
  "${BASE_URL}${PREVIEW_CONTENT_PATH}")"
if [[ "${REPLAY_CODE}" == "404" ]]; then
  pass "另一移动会话不能重放已签发票据"
else
  fail "移动票据可被另一会话重放"
fi

DOWNLOAD_TICKET_RESPONSE="$(curl -fsS --connect-timeout 3 --max-time 30 -X POST \
  "${BASE_URL}/api/mobile/v1/projects/${PROJECT_ID}/files-v2/files/${OBJECT_FILE_HANDLE}/download-tickets" \
  -H "${AUTH_HEADER}")"
assert_ok "当前版本创建移动下载票据" "${DOWNLOAD_TICKET_RESPONSE}"
assert_safe "移动下载票据响应禁出字段扫描" "${DOWNLOAD_TICKET_RESPONSE}"
DOWNLOAD_CONTENT_PATH="$(json_value "${DOWNLOAD_TICKET_RESPONSE}" "data['contentPath']")"
head -c 16 "${FIXTURE_CONTENT_FILE}" >"${STATE_DIR}/range.expected"
RANGE_HTTP_CODE="$(curl -sS --connect-timeout 3 --max-time 30 \
  -H "${AUTH_HEADER}" -H 'Range: bytes=0-15' \
  -D "${STATE_DIR}/range.headers" -o "${STATE_DIR}/range.body" \
  -w '%{http_code}' "${BASE_URL}${DOWNLOAD_CONTENT_PATH}")"
if [[ "${RANGE_HTTP_CODE}" == "206" ]] \
  && cmp -s "${STATE_DIR}/range.expected" "${STATE_DIR}/range.body" \
  && rg -q "^Content-Range: bytes 0-15/${FIXTURE_SIZE}" "${STATE_DIR}/range.headers" \
  && rg -qi '^Content-Disposition: attachment' "${STATE_DIR}/range.headers"; then
  pass "移动下载支持受控 Range 206 和附件语义"
else
  fail "移动下载 Range 内容或响应头异常"
fi

REVISION_TICKET_RESPONSE="$(curl -fsS --connect-timeout 3 --max-time 30 -X POST \
  "${BASE_URL}/api/mobile/v1/projects/${PROJECT_ID}/files-v2/files/${OBJECT_FILE_HANDLE}/revisions/${OBJECT_REVISION_HANDLE}/preview-tickets" \
  -H "${AUTH_HEADER}")"
assert_ok "指定版本创建移动预览票据" "${REVISION_TICKET_RESPONSE}"
if [[ "$(json_value "${REVISION_TICKET_RESPONSE}" "data['revisionId'] == '${OBJECT_REVISION_HANDLE}'")" == "true" ]]; then
  pass "指定版本签票保持 opaque revisionId"
else
  fail "指定版本票据发生版本漂移"
fi

CROSS_TICKET_CODE="$(curl -sS --connect-timeout 3 --max-time 30 \
  -o "${STATE_DIR}/cross-ticket.json" -w '%{http_code}' -X POST \
  "${BASE_URL}/api/mobile/v1/projects/${CROSS_PROJECT_ID}/files-v2/files/${OBJECT_FILE_HANDLE}/preview-tickets" \
  -H "${AUTH_HEADER}")"
if [[ "${CROSS_TICKET_CODE}" == "403" || "${CROSS_TICKET_CODE}" == "404" ]]; then
  pass "移动会话跨项目签票被拒绝"
else
  fail "移动会话可跨项目创建文件票据"
fi
assert_safe "跨项目签票拒绝响应禁出字段扫描" "$(cat "${STATE_DIR}/cross-ticket.json")"

NAS_TICKET_CODE="$(curl -sS --connect-timeout 3 --max-time 30 \
  -o "${STATE_DIR}/nas-ticket.json" -w '%{http_code}' -X POST \
  "${BASE_URL}/api/mobile/v1/projects/${PROJECT_ID}/files-v2/files/${NAS_FILE_HANDLE}/preview-tickets" \
  -H "${AUTH_HEADER}")"
if [[ "${NAS_TICKET_CODE}" == "412" ]] \
  && [[ "$(json_value "$(cat "${STATE_DIR}/nas-ticket.json")" "payload['code']")" == "FILE_NOT_OBJECTIFIED" ]]; then
  pass "NAS_ONLY 文件拒绝签票且不静默读取 NAS"
else
  fail "NAS_ONLY 文件未按契约拒绝"
fi
assert_safe "NAS_ONLY 拒绝响应禁出字段扫描" "$(cat "${STATE_DIR}/nas-ticket.json")"

EXPIRED_TICKET_RESPONSE="$(curl -fsS --connect-timeout 3 --max-time 30 -X POST \
  "${BASE_URL}/api/mobile/v1/projects/${PROJECT_ID}/files-v2/files/${OBJECT_FILE_HANDLE}/download-tickets" \
  -H "${AUTH_HEADER}")"
EXPIRED_CONTENT_PATH="$(json_value "${EXPIRED_TICKET_RESPONSE}" "data['contentPath']")"
EXPIRED_RAW_TICKET="${EXPIRED_CONTENT_PATH##*/}"
EXPIRED_DIGEST="$(token_digest "${EXPIRED_RAW_TICKET}")"
mysql_exec "${CANDIDATE_SCHEMA}" "
  UPDATE data_file_access_tickets
  SET expires_at=DATE_SUB(UTC_TIMESTAMP(), INTERVAL 1 SECOND)
  WHERE ticket='${EXPIRED_DIGEST}' AND read_policy='MOBILE_MINIO_ONLY';
" >/dev/null
EXPIRED_CODE="$(curl -sS --connect-timeout 3 --max-time 30 \
  -H "${AUTH_HEADER}" -o "${STATE_DIR}/expired.json" -w '%{http_code}' \
  "${BASE_URL}${EXPIRED_CONTENT_PATH}")"
if [[ "${EXPIRED_CODE}" == "404" ]] \
  && [[ "$(json_value "$(cat "${STATE_DIR}/expired.json")" "payload['code']")" == "MOBILE_FILE_ACCESS_INVALID" ]]; then
  pass "过期移动票据立即失效"
else
  fail "过期移动票据仍可读取"
fi

AUTH_VERSION_TICKET_RESPONSE="$(curl -fsS --connect-timeout 3 --max-time 30 -X POST \
  "${BASE_URL}/api/mobile/v1/projects/${PROJECT_ID}/files-v2/files/${OBJECT_FILE_HANDLE}/preview-tickets" \
  -H "${AUTH_HEADER}")"
AUTH_VERSION_CONTENT_PATH="$(json_value "${AUTH_VERSION_TICKET_RESPONSE}" "data['contentPath']")"
MOBILE_USER_AUTH_VERSION="$(mysql_exec "${CANDIDATE_SCHEMA}" "
  SELECT auth_version FROM core_users WHERE id=${MOBILE_USER_ID};
")"
mysql_exec "${CANDIDATE_SCHEMA}" "
  UPDATE core_users
  SET auth_version=auth_version+1
  WHERE id=${MOBILE_USER_ID};
" >/dev/null
AUTH_VERSION_CODE="$(curl -sS --connect-timeout 3 --max-time 30 \
  -H "${AUTH_HEADER}" -o "${STATE_DIR}/auth-version.json" -w '%{http_code}' \
  "${BASE_URL}${AUTH_VERSION_CONTENT_PATH}")"
if [[ "${AUTH_VERSION_CODE}" == "401" ]] \
  && [[ "$(json_value "$(cat "${STATE_DIR}/auth-version.json")" "payload['code']")" == "MOBILE_AUTH_SESSION_EXPIRED" ]]; then
  pass "账号 authVersion 变化后旧移动票据立即失效"
else
  fail "账号 authVersion 变化后旧移动票据仍可读取"
fi
mysql_exec "${CANDIDATE_SCHEMA}" "
  UPDATE core_users
  SET auth_version=${MOBILE_USER_AUTH_VERSION}
  WHERE id=${MOBILE_USER_ID};
" >/dev/null

TRASH_TICKET_RESPONSE="$(curl -fsS --connect-timeout 3 --max-time 30 -X POST \
  "${BASE_URL}/api/mobile/v1/projects/${PROJECT_ID}/files-v2/files/${OBJECT_FILE_HANDLE}/preview-tickets" \
  -H "${AUTH_HEADER}")"
TRASH_CONTENT_PATH="$(json_value "${TRASH_TICKET_RESPONSE}" "data['contentPath']")"
mysql_exec "${CANDIDATE_SCHEMA}" "
  UPDATE data_file_resources SET deleted=1
  WHERE id=${OBJECT_FILE_INTERNAL_ID} AND project_id=${PROJECT_ID};
" >/dev/null
TRASH_CODE="$(curl -sS --connect-timeout 3 --max-time 30 \
  -H "${AUTH_HEADER}" -o "${STATE_DIR}/trash.json" -w '%{http_code}' \
  "${BASE_URL}${TRASH_CONTENT_PATH}")"
if [[ "${TRASH_CODE}" == "404" || "${TRASH_CODE}" == "409" ]]; then
  pass "文件回收后旧移动票据立即失效"
else
  fail "文件回收后旧移动票据仍可读取"
fi
assert_safe "回收失效响应禁出字段扫描" "$(cat "${STATE_DIR}/trash.json")"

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
  WHERE user_id=${MOBILE_USER_ID} AND project_id=${PROJECT_ID} AND deleted=0;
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
  "${ROOT_DIR}/backend/delivery-mobile/src/main/java/com/zhuoyu/delivery/mobile/file" >/dev/null; then
  pass "MOBILE-ACCESS 未复制 DataHub 文件 SQL 或新增移动文件 Repository"
else
  fail "MOBILE-ACCESS 出现直接文件 SQL/底层定位依赖"
fi

if [[ "${KEEP_CANDIDATE}" == "true" \
  && ( "${FAIL}" -eq 0 || "${KEEP_ON_FAILURE}" == "true" ) ]]; then
  mysql_exec "${CANDIDATE_SCHEMA}" "
    UPDATE data_file_resources
    SET deleted=0
    WHERE id=${OBJECT_FILE_INTERNAL_ID} AND project_id=${PROJECT_ID};
    UPDATE core_user_project_roles
    SET deleted=0
    WHERE id IN (${PROJECT_ROLE_IDS})
      AND user_id=${MOBILE_USER_ID}
      AND project_id=${PROJECT_ID};
    UPDATE mobile_device_sessions
    SET access_expires_at=DATE_ADD(UTC_TIMESTAMP(), INTERVAL 8 HOUR),
        refresh_expires_at=DATE_ADD(UTC_TIMESTAMP(), INTERVAL 1 DAY),
        status='ACTIVE',
        last_seen_at=UTC_TIMESTAMP()
    WHERE access_token_hash='${ACCESS_HASH}'
      AND user_id=${MOBILE_USER_ID}
      AND current_project_id=${PROJECT_ID};
  " >/dev/null
  STATE_FILE="${STATE_DIR}/state.env"
  CLEANUP_FILE="${STATE_DIR}/cleanup.sh"
  CANDIDATE_JAR_SHA="$(shasum -a 256 "${APP_JAR}" | awk '{print $1}')"
  {
    printf 'BASE_URL=%q\n' "${BASE_URL}"
    printf 'PROJECT_ID=%q\n' "${PROJECT_ID}"
    printf 'ACCESS_TOKEN=%q\n' "${ACCESS_TOKEN}"
    printf 'OBJECT_FILE_ID=%q\n' "${OBJECT_FILE_HANDLE}"
    printf 'OBJECT_REVISION_ID=%q\n' "${OBJECT_REVISION_HANDLE}"
    printf 'CANDIDATE_PID=%q\n' "${CANDIDATE_PID}"
    printf 'CANDIDATE_JAR_SHA=%q\n' "${CANDIDATE_JAR_SHA}"
    printf 'STATE_DIR=%q\n' "${STATE_DIR}"
    printf 'CLEANUP_FILE=%q\n' "${CLEANUP_FILE}"
  } >"${STATE_FILE}"
  chmod 600 "${STATE_FILE}"

  {
    printf '%s\n' '#!/usr/bin/env bash' 'set -euo pipefail'
    printf 'CANDIDATE_PID=%q\n' "${CANDIDATE_PID}"
    printf 'CANDIDATE_PORT=%q\n' "${CANDIDATE_PORT}"
    printf 'APP_JAR=%q\n' "${APP_JAR}"
    printf 'CONFIG_FILE=%q\n' "${CONFIG_FILE}"
    printf 'MINIO_CONTAINER=%q\n' "${MINIO_CONTAINER}"
    printf 'MINIO_PORT=%q\n' "${MINIO_PORT}"
    printf 'DB_CONTAINER=%q\n' "${DB_CONTAINER}"
    printf 'DB_ROOT_USER=%q\n' "${DB_ROOT_USER}"
    printf 'DB_ROOT_PASSWORD=%q\n' "${DB_ROOT_PASSWORD}"
    printf 'CANDIDATE_SCHEMA=%q\n' "${CANDIDATE_SCHEMA}"
    printf 'CANDIDATE_USER=%q\n' "${CANDIDATE_USER}"
    printf 'STATE_DIR=%q\n' "${STATE_DIR}"
    cat <<'EOF'

listener_pid() {
  local port="$1"
  lsof -nP -tiTCP:"${port}" -sTCP:LISTEN 2>/dev/null | head -n 1 || true
}

if [[ "${STATE_DIR}" != /tmp/delivery-mobile-access-* \
  && "${STATE_DIR}" != "${HOME}"/.zhuoyu-delivery/mobile-access-* ]]; then
  printf 'Refusing to clean unexpected state directory: %s\n' "${STATE_DIR}" >&2
  exit 1
fi

if [[ "${CANDIDATE_PID}" =~ ^[1-9][0-9]*$ ]] \
  && kill -0 "${CANDIDATE_PID}" >/dev/null 2>&1; then
  candidate_command="$(ps -p "${CANDIDATE_PID}" -o command= 2>/dev/null || true)"
  if [[ "${candidate_command}" != *"-jar ${APP_JAR}"* \
    || "${candidate_command}" != *"--spring.config.additional-location=file:${CONFIG_FILE}"* ]]; then
    printf 'Refusing to stop PID %s because its command no longer matches this candidate.\n' \
      "${CANDIDATE_PID}" >&2
    exit 1
  fi
  kill "${CANDIDATE_PID}" >/dev/null 2>&1 || true
  for _ in {1..40}; do
    kill -0 "${CANDIDATE_PID}" >/dev/null 2>&1 || break
    sleep 0.25
  done
  if kill -0 "${CANDIDATE_PID}" >/dev/null 2>&1; then
    kill -9 "${CANDIDATE_PID}" >/dev/null 2>&1 || true
  fi
fi

docker rm -f "${MINIO_CONTAINER}" >/dev/null 2>&1 || true
docker exec -e MYSQL_PWD="${DB_ROOT_PASSWORD}" "${DB_CONTAINER}" \
  mysql --default-character-set=utf8mb4 -u"${DB_ROOT_USER}" -N -B -e "
    DROP DATABASE IF EXISTS \`${CANDIDATE_SCHEMA}\`;
    DROP USER IF EXISTS '${CANDIDATE_USER}'@'%';
  " >/dev/null

if [[ -n "$(listener_pid "${CANDIDATE_PORT}")" ]] \
  || [[ -n "$(listener_pid "${MINIO_PORT}")" ]] \
  || docker ps -a --format '{{.Names}}' | grep -qx "${MINIO_CONTAINER}"; then
  printf 'Candidate cleanup is incomplete; state directory retained at %s\n' "${STATE_DIR}" >&2
  exit 1
fi

rm -rf "${STATE_DIR}"
printf 'MOBILE-ACCESS isolated candidate cleaned.\n'
EOF
  } >"${CLEANUP_FILE}"
  chmod 700 "${CLEANUP_FILE}"

  CURRENT_FORMAL_PID="$(listener_pid 8080)"
  CURRENT_FORMAL_JAR="$(process_jar "${CURRENT_FORMAL_PID}" 2>/dev/null || true)"
  CURRENT_FORMAL_SHA=""
  if [[ -n "${CURRENT_FORMAL_JAR}" && -f "${CURRENT_FORMAL_JAR}" ]]; then
    CURRENT_FORMAL_SHA="$(shasum -a 256 "${CURRENT_FORMAL_JAR}" | awk '{print $1}')"
  fi
  CURRENT_FORMAL_FLYWAY="$(formal_flyway)"
  if [[ "${CURRENT_FORMAL_PID}" != "${FORMAL_PID}" \
    || "${CURRENT_FORMAL_JAR}" != "${FORMAL_JAR}" \
    || "${CURRENT_FORMAL_SHA}" != "${FORMAL_JAR_SHA}" \
    || "${CURRENT_FORMAL_FLYWAY}" != "${FORMAL_FLYWAY}" ]]; then
    fail "正式 8080 或 Flyway 指纹在候选保留前发生变化"
    exit 1
  fi
  if [[ "$(listener_pid "${CANDIDATE_PORT}")" != "${CANDIDATE_PID}" ]] \
    || ! docker ps --format '{{.Names}}' | grep -qx "${MINIO_CONTAINER}" \
    || [[ "$(mysql_server_exec "SELECT COUNT(1) FROM information_schema.schemata WHERE schema_name='${CANDIDATE_SCHEMA}';")" != "1" ]] \
    || [[ "$(mysql_server_exec "SELECT COUNT(1) FROM mysql.user WHERE user='${CANDIDATE_USER}';")" != "1" ]]; then
    fail "隔离候选资源在脱离终端前不完整"
    exit 1
  fi

  pass "隔离候选已恢复为可联调状态并写入 0600 本地状态文件"
  pass "候选清理脚本仅绑定本次进程与隔离资源"
  printf '\nMOBILE-ACCESS candidate retained on %s\n' "${BASE_URL}"
  printf 'Secure state file: %s\n' "${STATE_FILE}"
  printf 'Cleanup script: %s\n' "${CLEANUP_FILE}"
  printf 'MOBILE-ACCESS result: PASS=%s FAIL=%s (candidate retained)\n' "${PASS}" "${FAIL}"
  trap - EXIT
  exit $(( FAIL == 0 ? 0 : 1 ))
fi
