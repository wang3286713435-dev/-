#!/usr/bin/env bash
# MAIN-QUERY-1: unified file read API candidate verification on an isolated port.
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "$0")/../.." && pwd)"
APP_JAR="${APP_JAR:-${ROOT_DIR}/backend/delivery-app/target/delivery-app-1.0.0-SNAPSHOT.jar}"
CANDIDATE_PORT="${CANDIDATE_PORT:-18184}"
BASE_URL="http://127.0.0.1:${CANDIDATE_PORT}"
DB_CONTAINER="${DB_CONTAINER:-delivery-mysql}"
FORMAL_DB="${FORMAL_DB:-delivery_platform}"
DB_ROOT_USER="${DB_ROOT_USER:-root}"
DB_ROOT_PASSWORD="${DB_ROOT_PASSWORD:-root123}"
PROJECT_ID="${PROJECT_ID:-503}"
CROSS_PROJECT_ID="${CROSS_PROJECT_ID:-504}"
COLLABORATION_CONFIG="${COLLABORATION_CONFIG:-/Users/vc/.zhuoyu-delivery/collaboration-poc.properties}"
MINIO_IMAGE="${MINIO_IMAGE:-minio/minio:RELEASE.2025-04-22T22-12-26Z}"
MINIO_MC_IMAGE="${MINIO_MC_IMAGE:-minio/mc:RELEASE.2025-04-16T18-13-26Z}"
RUN_ID="$(date +%Y%m%d%H%M%S)_$$"
STATE_DIR="${MAIN_QUERY1_STATE_DIR:-/tmp/delivery-main-query1-${RUN_ID}}"
CANDIDATE_SCHEMA="delivery_main_query1_${RUN_ID}"
CANDIDATE_USER="mainquery1_$(date +%H%M%S)_$$"
CANDIDATE_PASSWORD="$(openssl rand -hex 24)"
CANDIDATE_LOGIN_USER="mainquery1.login.${RUN_ID//_/.}"
CANDIDATE_LOGIN_PASSWORD="$(openssl rand -hex 24)"
CANDIDATE_LOGIN_USER_ID=""
MINIO_CONTAINER="delivery-main-query1-minio-${RUN_ID}"
MINIO_PORT="${MAIN_QUERY1_MINIO_PORT:-$((20000 + ($$ % 10000)))}"
MINIO_ACCESS_KEY="mainquery1${RUN_ID//[^0-9]/}"
MINIO_SECRET_KEY="$(openssl rand -hex 24)"
MINIO_BUCKET="main-query1-${RUN_ID//_/-}"
MINIO_OBJECT_KEY="fixtures/opaque-file-access.bin"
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
  docker rm -f "${MINIO_CONTAINER}" >/dev/null 2>&1 || true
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
    && [[ -z "$(listener_pid "${MINIO_PORT}")" ]] \
    && ! docker ps -a --format '{{.Names}}' | grep -qx "${MINIO_CONTAINER}" \
    && [[ "$(mysql_server_exec "SELECT COUNT(1) FROM information_schema.schemata WHERE schema_name='${CANDIDATE_SCHEMA}';")" == "0" ]] \
    && [[ "$(mysql_server_exec "SELECT COUNT(1) FROM mysql.user WHERE user='${CANDIDATE_USER}';")" == "0" ]]; then
    pass "候选端口 ${CANDIDATE_PORT}、隔离 schema、受限账号、一次性 MinIO 和临时文件已清理"
  else
    fail "隔离候选资源清理不完整"
    exit_code=1
  fi
  printf '\nMAIN-QUERY-1 result: PASS=%s FAIL=%s\n' "${PASS}" "${FAIL}"
  if [[ "${FAIL}" -ne 0 ]]; then
    exit_code=1
  fi
  exit "${exit_code}"
}
trap cleanup EXIT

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
    "next": next,
    "iter": iter,
    "str": str,
    "int": int,
    "bool": bool,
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

payload = json.loads(os.environ["RESPONSE"])
serialized = json.dumps(payload, ensure_ascii=False).lower()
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

printf 'MAIN-QUERY-1 isolated unified file read verification\n'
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
if [[ -n "$(listener_pid "${MINIO_PORT}")" ]]; then
  fail "一次性 MinIO 端口 ${MINIO_PORT} 已被占用"
  exit 1
fi
FIXTURE_CONTENT_FILE="${STATE_DIR}/opaque-file-access.bin"
printf 'MAIN-QUERY-1 opaque ticket isolated object %s\n' "${RUN_ID}" \
  >"${FIXTURE_CONTENT_FILE}"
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
    mc cp /fixtures/opaque-file-access.bin \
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
CANDIDATE_LOGIN_USER_ID="$(mysql_exec "${CANDIDATE_SCHEMA}" "
  SELECT employee.id
  FROM core_users employee
  JOIN core_user_system_roles assignment
    ON assignment.user_id=employee.id AND assignment.deleted=0
  JOIN core_system_roles system_role
    ON system_role.id=assignment.system_role_id
   AND system_role.code='SUPER_ADMIN'
   AND system_role.deleted=0
  JOIN collab_project_members member
    ON member.user_id=employee.id
   AND member.project_id=${PROJECT_ID}
   AND member.status='ACTIVE'
  WHERE employee.status='ACTIVE'
    AND employee.account_type='COMPANY'
    AND employee.deleted=0
  ORDER BY employee.id
  LIMIT 1;
")"
if [[ ! "${CANDIDATE_LOGIN_USER_ID}" =~ ^[1-9][0-9]*$ ]]; then
  fail "隔离副本缺少可验证的项目超级管理员"
  exit 1
fi
mysql_exec "${CANDIDATE_SCHEMA}" "
  UPDATE core_users
  SET username='${CANDIDATE_LOGIN_USER}',
      password_hash='{noop}${CANDIDATE_LOGIN_PASSWORD}',
      auth_version=auth_version+1,
      last_login_at=NULL
  WHERE id=${CANDIDATE_LOGIN_USER_ID};
" >/dev/null
if [[ "$(mysql_exec "${CANDIDATE_SCHEMA}" "
  SELECT COUNT(1)
  FROM core_users employee
  JOIN collab_project_members member
    ON member.user_id=employee.id
   AND member.project_id=${PROJECT_ID}
   AND member.status='ACTIVE'
  WHERE employee.id=${CANDIDATE_LOGIN_USER_ID}
    AND employee.username='${CANDIDATE_LOGIN_USER}'
    AND employee.password_hash='{noop}${CANDIDATE_LOGIN_PASSWORD}'
    AND employee.status='ACTIVE'
    AND employee.account_type='COMPANY'
    AND employee.deleted=0;
")" == "1" ]]; then
  pass "克隆库内已建立本轮随机协同登录身份"
else
  fail "克隆库随机协同登录身份建立失败"
  exit 1
fi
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
REPAIR_ASSET_UUID="$(uuidgen | tr '[:upper:]' '[:lower:]')"
OBJECT_FILE_NAME="ticket-object-${RUN_ID}.pdf"
NAS_FILE_NAME="ticket-nas-only-${RUN_ID}.pdf"
REPAIR_FILE_NAME="ticket-repair-${RUN_ID}.pdf"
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
    ),
    (
      '${REPAIR_ASSET_UUID}', ${PROJECT_ID}, '${REPAIR_FILE_NAME}', 'DOCUMENT',
      'application/pdf', ${FIXTURE_SIZE},
      'minio://${MINIO_BUCKET}/missing/${REPAIR_FILE_NAME}', '${REPAIR_FILE_NAME}',
      ${ROOT_DIRECTORY_ID}, 'MINIO', '${FIXTURE_CHECKSUM}', 'SYSTEM',
      'SOURCE_ACTIVE', 'V1', 'PROCESSED', 'APPROVED', CURRENT_TIMESTAMP
    );

  SET @object_file_id = (
    SELECT id FROM data_file_resources WHERE asset_uuid='${OBJECT_ASSET_UUID}'
  );
  SET @repair_file_id = (
    SELECT id FROM data_file_resources WHERE asset_uuid='${REPAIR_ASSET_UUID}'
  );
  INSERT INTO data_storage_objects (
    provider, bucket, object_key, checksum, content_type, size_bytes,
    source_provider, storage_state, migration_status, last_verified_at
  ) VALUES
    (
      'MINIO', '${MINIO_BUCKET}', '${MINIO_OBJECT_KEY}', '${FIXTURE_CHECKSUM}',
      'application/pdf', ${FIXTURE_SIZE}, 'ISOLATED',
      'OBJECT_STORED', 'COMPLETED', CURRENT_TIMESTAMP
    ),
    (
      'MINIO', '${MINIO_BUCKET}', 'missing/${REPAIR_FILE_NAME}',
      '${FIXTURE_CHECKSUM}', 'application/pdf', ${FIXTURE_SIZE}, 'ISOLATED',
      'MIGRATION_FAILED', 'FAILED', CURRENT_TIMESTAMP
    );
  SET @object_id = (
    SELECT id FROM data_storage_objects
    WHERE provider='MINIO' AND bucket='${MINIO_BUCKET}'
      AND object_key='${MINIO_OBJECT_KEY}' AND delete_token=0
  );
  SET @repair_object_id = (
    SELECT id FROM data_storage_objects
    WHERE provider='MINIO' AND bucket='${MINIO_BUCKET}'
      AND object_key='missing/${REPAIR_FILE_NAME}' AND delete_token=0
  );
  INSERT INTO data_file_object_versions (
    file_id, storage_object_id, version_no, active, storage_state,
    migration_status, checksum, content_type, size_bytes, last_verified_at
  ) VALUES
    (
      @object_file_id, @object_id, 'V1', 1, 'OBJECT_STORED', 'COMPLETED',
      '${FIXTURE_CHECKSUM}', 'application/pdf', ${FIXTURE_SIZE}, CURRENT_TIMESTAMP
    ),
    (
      @repair_file_id, @repair_object_id, 'V1', 1, 'OBJECT_STORED', 'FAILED',
      '${FIXTURE_CHECKSUM}', 'application/pdf', ${FIXTURE_SIZE}, CURRENT_TIMESTAMP
    );
  SET @object_version_id = (
    SELECT id FROM data_file_object_versions
    WHERE file_id=@object_file_id AND storage_object_id=@object_id
      AND active=1 AND deleted=0 AND delete_token=0
  );
  INSERT INTO data_file_revisions (
    project_id, file_id, revision_no, version_label,
    source_upload_session_id, original_name, mime_type, size_bytes, checksum,
    remark, status, uploaded_by, processed_at
  ) VALUES (
    ${PROJECT_ID}, @object_file_id, 1, 'V1',
    'MAIN-QUERY1:${RUN_ID}', '${OBJECT_FILE_NAME}', 'application/pdf',
    ${FIXTURE_SIZE}, '${FIXTURE_CHECKSUM}', '隔离票据验收固定版本',
    'READY', ${CANDIDATE_LOGIN_USER_ID}, CURRENT_TIMESTAMP
  );
  SET @object_revision_id = LAST_INSERT_ID();
  INSERT INTO data_file_revision_objects (
    project_id, file_id, revision_id, object_version_id,
    binding_type, current_read, created_by
  ) VALUES (
    ${PROJECT_ID}, @object_file_id, @object_revision_id, @object_version_id,
    'OBJECTIFICATION_PROVEN', 1, ${CANDIDATE_LOGIN_USER_ID}
  );
  UPDATE data_file_resources
  SET current_revision_id=@object_revision_id
  WHERE id=@object_file_id AND project_id=${PROJECT_ID};
" >/dev/null
OBJECT_FILE_INTERNAL_ID="$(mysql_exec "${CANDIDATE_SCHEMA}" "
  SELECT id FROM data_file_resources WHERE asset_uuid='${OBJECT_ASSET_UUID}';
")"
pass "隔离 schema 已建立 OBJECT_STORED、NAS_ONLY 与修复态文件夹具"

CONFIG_FILE="${STATE_DIR}/candidate.properties"
LOG_FILE="${STATE_DIR}/candidate.log"
cat >"${CONFIG_FILE}" <<EOF
server.port=${CANDIDATE_PORT}
spring.profiles.active=candidate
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
delivery.collaboration.public-base-url=${BASE_URL}
delivery.collaboration.viewer-cookie-secure=false
delivery.collaboration.asset-share-enabled=true
delivery.storage.minio.enabled=true
delivery.storage.minio.endpoint=http://127.0.0.1:${MINIO_PORT}
delivery.storage.minio.access-key=${MINIO_ACCESS_KEY}
delivery.storage.minio.secret-key=${MINIO_SECRET_KEY}
delivery.storage.minio.default-bucket=${MINIO_BUCKET}
delivery.storage.read-policy.object-first-enabled=true
delivery.storage.read-policy.nas-fallback-enabled=false
EOF
chmod 600 "${CONFIG_FILE}"
ADDITIONAL_CONFIG="file:${CONFIG_FILE}"
if [[ -f "${COLLABORATION_CONFIG}" ]]; then
  ADDITIONAL_CONFIG="optional:file:${COLLABORATION_CONFIG},file:${CONFIG_FILE}"
fi
java -Djava.io.tmpdir="${STATE_DIR}/tmp" \
  -Ddelivery.local-minio-env-file="${STATE_DIR}/no-private-minio.env" \
  -jar "${APP_JAR}" \
  --spring.config.additional-location="${ADDITIONAL_CONFIG}" \
  >"${LOG_FILE}" 2>&1 &
CANDIDATE_PID=$!

if wait_for_health; then
  CANDIDATE_PID="$(listener_pid "${CANDIDATE_PORT}")"
  pass "候选端口 ${CANDIDATE_PORT} 隔离服务健康"
else
  tail -n 120 "${LOG_FILE}" >&2 || true
  fail "候选端口 ${CANDIDATE_PORT} 隔离服务启动失败"
  exit 1
fi

OPENAPI="$(curl -fsS --connect-timeout 3 --max-time 30 "${BASE_URL}/v3/api-docs")"
if OPENAPI="${OPENAPI}" python3 - <<'PY'
import json
import os

paths = json.loads(os.environ["OPENAPI"]).get("paths", {})
required = (
    "/api/collaboration/projects/{projectId}/files-v2/root",
    "/api/collaboration/projects/{projectId}/files-v2/directories/{directoryId}/entries",
    "/api/collaboration/projects/{projectId}/files-v2/search",
    "/api/collaboration/projects/{projectId}/files-v2/files/{fileId}",
    "/api/collaboration/projects/{projectId}/files-v2/files/{fileId}/preview-tickets",
    "/api/collaboration/projects/{projectId}/files-v2/files/{fileId}/download-tickets",
    "/api/collaboration/projects/{projectId}/files-v2/files/{fileId}/revisions/{revisionId}/preview-tickets",
    "/api/collaboration/projects/{projectId}/files-v2/files/{fileId}/revisions/{revisionId}/download-tickets",
)
assert all(path in paths for path in required), [path for path in required if path not in paths]
PY
then
  pass "OpenAPI 包含 files-v2 查询与 opaque 票据路由"
else
  fail "files-v2 OpenAPI 路由不完整"
fi
if corepack pnpm --dir "${ROOT_DIR}/packages/platform-contracts" check:unified-file-generated \
  >/dev/null; then
  pass "共享 TypeScript 契约与候选端口 ${CANDIDATE_PORT} OpenAPI 一致"
else
  fail "共享 TypeScript 契约未与候选端口 ${CANDIDATE_PORT} OpenAPI 同步"
fi

UNAUTH_CODE="$(curl -sS --connect-timeout 3 --max-time 30 -o "${STATE_DIR}/unauth.json" \
  -w '%{http_code}' "${BASE_URL}/api/collaboration/projects/${PROJECT_ID}/files-v2/root")"
if [[ "${UNAUTH_CODE}" == "401" ]]; then
  pass "未登录读取 files-v2 返回 401"
else
  fail "未登录读取 files-v2 未 fail-closed"
fi

COOKIE_JAR="${STATE_DIR}/collaboration.cookies"
LOGIN_RESPONSE="$(curl -fsS --connect-timeout 3 --max-time 30 -c "${COOKIE_JAR}" -X POST \
  "${BASE_URL}/api/collaboration/auth/password-login" \
  -H "Origin: ${BASE_URL}" -H 'Content-Type: application/json' \
  -d "{\"loginName\":\"${CANDIDATE_LOGIN_USER}\",\"password\":\"${CANDIDATE_LOGIN_PASSWORD}\"}")"
assert_ok "协同账号登录隔离候选" "${LOGIN_RESPONSE}"
CSRF_TOKEN="$(json_value "${LOGIN_RESPONSE}" "data['csrfToken']")"
enter_project() {
  curl -fsS --connect-timeout 3 --max-time 30 -b "${COOKIE_JAR}" -X POST \
    "${BASE_URL}/api/collaboration/projects/${PROJECT_ID}:enter" \
    -H "Origin: ${BASE_URL}" \
    -H "X-CSRF-Token: ${CSRF_TOKEN}"
}
collab_get() {
  curl -fsS --connect-timeout 3 --max-time 30 -b "${COOKIE_JAR}" "$@"
}
collab_get_status() {
  curl -sS --connect-timeout 3 --max-time 30 -b "${COOKIE_JAR}" "$@"
}
collab_post() {
  curl -fsS --connect-timeout 3 --max-time 30 -b "${COOKIE_JAR}" -X POST \
    -H "Origin: ${BASE_URL}" \
    -H "X-CSRF-Token: ${CSRF_TOKEN}" \
    "$@"
}
collab_post_status() {
  curl -sS --connect-timeout 3 --max-time 30 -b "${COOKIE_JAR}" -X POST \
    -H "Origin: ${BASE_URL}" \
    -H "X-CSRF-Token: ${CSRF_TOKEN}" \
    "$@"
}
ENTER_RESPONSE="$(enter_project)"
assert_ok "协同 workspace 会话锁定项目 ${PROJECT_ID}" "${ENTER_RESPONSE}"

ROOT_RESPONSE="$(collab_get \
  "${BASE_URL}/api/collaboration/projects/${PROJECT_ID}/files-v2/root?limit=1")"
assert_ok "根目录服务端分页查询" "${ROOT_RESPONSE}"
if [[ "$(json_value "${ROOT_RESPONSE}" "data['projectId']")" == "${PROJECT_ID}" ]] \
  && [[ "$(json_value "${ROOT_RESPONSE}" "len(data['items']) <= 1")" == "true" ]] \
  && [[ "$(json_value "${ROOT_RESPONSE}" "data['identityMode'] in ('CANONICAL', 'LEGACY_HYBRID')")" == "true" ]]; then
  pass "根目录返回项目锁定、identityMode 和 limit 语义"
else
  fail "根目录分页或项目上下文异常"
fi
assert_safe "根目录响应禁出字段扫描" "${ROOT_RESPONSE}"

NEXT_CURSOR="$(json_value "${ROOT_RESPONSE}" "data.get('nextCursor')")"
if [[ -n "${NEXT_CURSOR}" ]]; then
  NEXT_RESPONSE="$(collab_get --get \
    "${BASE_URL}/api/collaboration/projects/${PROJECT_ID}/files-v2/root" \
    --data-urlencode 'limit=1' --data-urlencode "cursor=${NEXT_CURSOR}")"
  assert_ok "opaque cursor 下一页查询" "${NEXT_RESPONSE}"
  if [[ "$(json_value "${NEXT_RESPONSE}" "len(data['items']) <= 1")" == "true" ]]; then
    pass "opaque cursor 保持服务端分页"
  else
    fail "opaque cursor 页大小异常"
  fi
else
  pass "根目录单页完成，无需下一页"
fi

ROOT_DIRECTORY_RESPONSE="$(collab_get \
  "${BASE_URL}/api/collaboration/projects/${PROJECT_ID}/files-v2/root?limit=50")"
DIRECTORY_ID="$(json_value "${ROOT_DIRECTORY_RESPONSE}" "next((item['access']['identity']['directoryId'] for item in data['items'] if item['access']['resourceType'] == 'DIRECTORY'), '')")"
if [[ -n "${DIRECTORY_ID}" ]]; then
  ENTRIES_RESPONSE="$(collab_get \
    "${BASE_URL}/api/collaboration/projects/${PROJECT_ID}/files-v2/directories/${DIRECTORY_ID}/entries?limit=10")"
  assert_ok "目录按层读取" "${ENTRIES_RESPONSE}"
  if [[ "$(json_value "${ENTRIES_RESPONSE}" "data['directoryId'] == '${DIRECTORY_ID}' and len(data['breadcrumbs']) >= 2")" == "true" ]]; then
    pass "目录按层读取返回 opaque directoryId 与 breadcrumbs"
  else
    fail "目录按层读取上下文异常"
  fi
else
  fail "真实项目根目录没有可验证的目录项"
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
SEARCH_RESPONSE="$(collab_get --get \
  "${BASE_URL}/api/collaboration/projects/${PROJECT_ID}/files-v2/search" \
  --data-urlencode "q=${SEARCH_TERM}" --data-urlencode 'scope=PROJECT' --data-urlencode 'limit=2')"
assert_ok "项目级服务端搜索" "${SEARCH_RESPONSE}"
FILE_ID="$(json_value "${SEARCH_RESPONSE}" "next((item['access']['identity']['fileId'] for item in data['items'] if item['access']['resourceType'] == 'FILE'), '')")"
if [[ -n "${FILE_ID}" ]] \
  && [[ "$(json_value "${SEARCH_RESPONSE}" "len(data['items']) <= 2 and data['total'] >= len(data['items'])")" == "true" ]]; then
  pass "项目级搜索返回受控文件句柄和服务端 total"
else
  fail "项目级搜索未返回可验证文件"
fi
assert_safe "项目级搜索响应禁出字段扫描" "${SEARCH_RESPONSE}"

DETAIL_RESPONSE="$(collab_get \
  "${BASE_URL}/api/collaboration/projects/${PROJECT_ID}/files-v2/files/${FILE_ID}")"
assert_ok "文件详情查询" "${DETAIL_RESPONSE}"
if [[ "$(json_value "${DETAIL_RESPONSE}" "data['access']['identity']['fileId'] == '${FILE_ID}'")" == "true" ]] \
  && [[ "$(json_value "${DETAIL_RESPONSE}" "data['access']['storageState'] in ('NAS_ONLY', 'OBJECT_STORED', 'OBJECT_REPAIR_REQUIRED')")" == "true" ]]; then
  pass "详情保持 opaque fileId、生命周期和存储状态"
else
  fail "文件详情身份或状态异常"
fi
assert_safe "文件详情响应禁出字段扫描" "${DETAIL_RESPONSE}"

CROSS_CODE="$(collab_get_status -o "${STATE_DIR}/cross.json" \
  -w '%{http_code}' "${BASE_URL}/api/collaboration/projects/${CROSS_PROJECT_ID}/files-v2/root")"
if [[ "${CROSS_CODE}" == "401" || "${CROSS_CODE}" == "403" ]]; then
  pass "同一项目锁定会话跨项目读取被拒绝"
else
  fail "项目锁定会话可跨项目读取"
fi
ENTER_RESPONSE="$(enter_project)"
assert_ok "跨项目拒绝后重新锁定项目 ${PROJECT_ID}" "${ENTER_RESPONSE}"

OBJECT_SEARCH_RESPONSE="$(collab_get --get \
  "${BASE_URL}/api/collaboration/projects/${PROJECT_ID}/files-v2/search" \
  --data-urlencode "q=${OBJECT_FILE_NAME}" --data-urlencode 'scope=PROJECT' \
  --data-urlencode 'limit=10')"
OBJECT_FILE_HANDLE="$(json_value "${OBJECT_SEARCH_RESPONSE}" "next((item['access']['identity']['fileId'] for item in data['items'] if item['name'] == '${OBJECT_FILE_NAME}'), '')")"
NAS_SEARCH_RESPONSE="$(collab_get --get \
  "${BASE_URL}/api/collaboration/projects/${PROJECT_ID}/files-v2/search" \
  --data-urlencode "q=${NAS_FILE_NAME}" --data-urlencode 'scope=PROJECT' \
  --data-urlencode 'limit=10')"
NAS_FILE_HANDLE="$(json_value "${NAS_SEARCH_RESPONSE}" "next((item['access']['identity']['fileId'] for item in data['items'] if item['name'] == '${NAS_FILE_NAME}'), '')")"
REPAIR_SEARCH_RESPONSE="$(collab_get --get \
  "${BASE_URL}/api/collaboration/projects/${PROJECT_ID}/files-v2/search" \
  --data-urlencode "q=${REPAIR_FILE_NAME}" --data-urlencode 'scope=PROJECT' \
  --data-urlencode 'limit=10')"
REPAIR_FILE_HANDLE="$(json_value "${REPAIR_SEARCH_RESPONSE}" "next((item['access']['identity']['fileId'] for item in data['items'] if item['name'] == '${REPAIR_FILE_NAME}'), '')")"
if [[ -n "${OBJECT_FILE_HANDLE}" && -n "${NAS_FILE_HANDLE}" && -n "${REPAIR_FILE_HANDLE}" ]]; then
  pass "隔离对象、NAS_ONLY 与修复态文件均取得 opaque fileId"
else
  fail "隔离票据夹具未能通过统一查询定位"
  exit 1
fi

PREVIEW_TICKET_RESPONSE="$(collab_post \
  "${BASE_URL}/api/collaboration/projects/${PROJECT_ID}/files-v2/files/${OBJECT_FILE_HANDLE}/preview-tickets")"
assert_ok "OBJECT_STORED 文件创建 opaque 预览票据" "${PREVIEW_TICKET_RESPONSE}"
assert_safe "预览票据响应禁出字段扫描" "${PREVIEW_TICKET_RESPONSE}"
PREVIEW_CONTENT_PATH="$(json_value "${PREVIEW_TICKET_RESPONSE}" "data['contentPath']")"
if [[ "${PREVIEW_CONTENT_PATH}" == /api/collaboration/asset-content/* ]] \
  && [[ "$(json_value "${PREVIEW_TICKET_RESPONSE}" "data['projectId'] == '${PROJECT_ID}' and data['fileId'] == '${OBJECT_FILE_HANDLE}' and data['action'] == 'PREVIEW' and data['rangeSupported'] is True")" == "true" ]]; then
  pass "预览票据只返回项目绑定的同源 opaque contentPath"
else
  fail "预览票据身份或 contentPath 异常"
fi
PREVIEW_HTTP_CODE="$(curl -sS --connect-timeout 3 --max-time 30 \
  -D "${STATE_DIR}/preview.headers" -o "${STATE_DIR}/preview.body" \
  -w '%{http_code}' "${BASE_URL}${PREVIEW_CONTENT_PATH}")"
if [[ "${PREVIEW_HTTP_CODE}" == "200" ]] \
  && cmp -s "${FIXTURE_CONTENT_FILE}" "${STATE_DIR}/preview.body" \
  && rg -qi '^Cache-Control: .*no-store' "${STATE_DIR}/preview.headers" \
  && rg -qi '^X-Content-Type-Options: nosniff' "${STATE_DIR}/preview.headers"; then
  pass "预览内容从一次性 MinIO 受控读取且禁止缓存"
else
  fail "预览内容读取或安全响应头异常"
fi

DOWNLOAD_TICKET_RESPONSE="$(collab_post \
  "${BASE_URL}/api/collaboration/projects/${PROJECT_ID}/files-v2/files/${OBJECT_FILE_HANDLE}/download-tickets")"
assert_ok "OBJECT_STORED 文件创建 opaque 下载票据" "${DOWNLOAD_TICKET_RESPONSE}"
assert_safe "下载票据响应禁出字段扫描" "${DOWNLOAD_TICKET_RESPONSE}"
DOWNLOAD_CONTENT_PATH="$(json_value "${DOWNLOAD_TICKET_RESPONSE}" "data['contentPath']")"
head -c 16 "${FIXTURE_CONTENT_FILE}" >"${STATE_DIR}/range.expected"
RANGE_HTTP_CODE="$(curl -sS --connect-timeout 3 --max-time 30 \
  -H 'Range: bytes=0-15' -D "${STATE_DIR}/range.headers" \
  -o "${STATE_DIR}/range.body" -w '%{http_code}' \
  "${BASE_URL}${DOWNLOAD_CONTENT_PATH}")"
if [[ "${RANGE_HTTP_CODE}" == "206" ]] \
  && cmp -s "${STATE_DIR}/range.expected" "${STATE_DIR}/range.body" \
  && rg -q "^Content-Range: bytes 0-15/${FIXTURE_SIZE}" "${STATE_DIR}/range.headers"; then
  pass "下载票据支持真实对象 Range 206 分段读取"
else
  fail "下载 Range 内容或响应头异常"
fi

CROSS_TICKET_CODE="$(collab_post_status \
  -o "${STATE_DIR}/cross-ticket.json" -w '%{http_code}' \
  "${BASE_URL}/api/collaboration/projects/${CROSS_PROJECT_ID}/files-v2/files/${OBJECT_FILE_HANDLE}/preview-tickets")"
if [[ "${CROSS_TICKET_CODE}" == "401" || "${CROSS_TICKET_CODE}" == "403" ]]; then
  pass "同一项目锁定会话跨项目签票被拒绝"
else
  fail "项目锁定会话可跨项目创建文件票据"
fi
assert_safe "跨项目拒绝响应禁出字段扫描" "$(cat "${STATE_DIR}/cross-ticket.json")"
ENTER_RESPONSE="$(enter_project)"
assert_ok "跨项目签票拒绝后重新锁定项目 ${PROJECT_ID}" "${ENTER_RESPONSE}"

NAS_TICKET_CODE="$(collab_post_status \
  -o "${STATE_DIR}/nas-ticket.json" -w '%{http_code}' \
  "${BASE_URL}/api/collaboration/projects/${PROJECT_ID}/files-v2/files/${NAS_FILE_HANDLE}/preview-tickets")"
if [[ "${NAS_TICKET_CODE}" == "412" ]] \
  && [[ "$(json_value "$(cat "${STATE_DIR}/nas-ticket.json")" "payload['code']")" == "FILE_NOT_OBJECTIFIED" ]]; then
  pass "NAS_ONLY 文件 fail-closed 且不静默读取 NAS"
else
  fail "NAS_ONLY 文件未按契约拒绝"
fi
assert_safe "NAS_ONLY 拒绝响应禁出字段扫描" "$(cat "${STATE_DIR}/nas-ticket.json")"

REPAIR_TICKET_CODE="$(collab_post_status \
  -o "${STATE_DIR}/repair-ticket.json" -w '%{http_code}' \
  "${BASE_URL}/api/collaboration/projects/${PROJECT_ID}/files-v2/files/${REPAIR_FILE_HANDLE}/download-tickets")"
if [[ "${REPAIR_TICKET_CODE}" == "412" ]] \
  && [[ "$(json_value "$(cat "${STATE_DIR}/repair-ticket.json")" "payload['code']")" == "FILE_OBJECT_REPAIR_REQUIRED" ]]; then
  pass "OBJECT_REPAIR_REQUIRED 文件 fail-closed"
else
  fail "对象修复态文件未按契约拒绝"
fi
assert_safe "对象修复态拒绝响应禁出字段扫描" "$(cat "${STATE_DIR}/repair-ticket.json")"

TRASH_TICKET_RESPONSE="$(collab_post \
  "${BASE_URL}/api/collaboration/projects/${PROJECT_ID}/files-v2/files/${OBJECT_FILE_HANDLE}/preview-tickets")"
TRASH_CONTENT_PATH="$(json_value "${TRASH_TICKET_RESPONSE}" "data['contentPath']")"
mysql_exec "${CANDIDATE_SCHEMA}" "
  UPDATE data_file_resources
  SET deleted=1
  WHERE id=${OBJECT_FILE_INTERNAL_ID} AND project_id=${PROJECT_ID};
" >/dev/null
TRASH_OPEN_CODE="$(curl -sS --connect-timeout 3 --max-time 30 \
  -o "${STATE_DIR}/trash-open.json" -w '%{http_code}' \
  "${BASE_URL}${TRASH_CONTENT_PATH}")"
mysql_exec "${CANDIDATE_SCHEMA}" "
  UPDATE data_file_resources
  SET deleted=0
  WHERE id=${OBJECT_FILE_INTERNAL_ID} AND project_id=${PROJECT_ID};
" >/dev/null
if [[ "${TRASH_OPEN_CODE}" == "404" ]]; then
  pass "文件回收后旧票据立即失效"
else
  fail "文件回收后旧票据仍可读取"
fi
assert_safe "回收后旧票据响应禁出字段扫描" "$(cat "${STATE_DIR}/trash-open.json")"

REVOKE_TICKET_RESPONSE="$(collab_post \
  "${BASE_URL}/api/collaboration/projects/${PROJECT_ID}/files-v2/files/${OBJECT_FILE_HANDLE}/preview-tickets")"
REVOKE_CONTENT_PATH="$(json_value "${REVOKE_TICKET_RESPONSE}" "data['contentPath']")"
mysql_exec "${CANDIDATE_SCHEMA}" "
  UPDATE collab_project_members member
  JOIN core_users user ON user.id=member.user_id
  SET member.auth_version=member.auth_version+1
  WHERE member.project_id=${PROJECT_ID}
    AND user.username='${CANDIDATE_LOGIN_USER}'
    AND member.status='ACTIVE';
" >/dev/null
REVOKE_OPEN_CODE="$(curl -sS --connect-timeout 3 --max-time 30 \
  -o "${STATE_DIR}/revoke-open.json" -w '%{http_code}' \
  "${BASE_URL}${REVOKE_CONTENT_PATH}")"
if [[ "${REVOKE_OPEN_CODE}" == "401" || "${REVOKE_OPEN_CODE}" == "403" \
  || "${REVOKE_OPEN_CODE}" == "404" ]]; then
  pass "成员权限版本变化后旧票据立即失效"
else
  fail "成员撤权后旧票据仍可读取"
fi
assert_safe "撤权后旧票据响应禁出字段扫描" "$(cat "${STATE_DIR}/revoke-open.json")"
