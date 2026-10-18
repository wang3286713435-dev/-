#!/usr/bin/env bash
# Reproduces the V102 platform-asset-code HTTP evidence with disposable data only.
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "$0")/../.." && pwd)"
APP_JAR="${APP_JAR:-${ROOT_DIR}/backend/delivery-app/target/delivery-app-1.0.0-SNAPSHOT.jar}"
EXPECTED_JAR_SHA="${EXPECTED_JAR_SHA:-e31c5203d4c97fbf05db6f43d4be8e090de691dfacc8be19fb4a3839d86ce700}"
EXPECTED_OPENAPI_SHA="${EXPECTED_OPENAPI_SHA:-657b21334855ad4564cef3b30d5a0d425323b70d2c92224a3ba0ad811226ac88}"
OPENAPI_HASH_MODE="${OPENAPI_HASH_MODE:-raw}"
EXPECTED_V102_ANCESTOR="${EXPECTED_V102_ANCESTOR:-2a0fad34dd1a6202ee705b945ed4260ef1353c08}"
RUN_V101_ASYNC_SHARE="${RUN_V101_ASYNC_SHARE:-false}"
CHECK_GENERATED_CONTRACTS="${CHECK_GENERATED_CONTRACTS:-false}"
FILE_DELIVERY_COS_CONFIG="${FILE_DELIVERY_COS_CONFIG:-${HOME}/.zhuoyu-delivery/file-delivery-cos.properties}"
MYSQL_IMAGE="${MYSQL_IMAGE:-mysql:8.4@sha256:8dbcf531a03aade657e181b9cf2f1d1803ce621a1d55610cb44cb531ab7d7db6}"
CANDIDATE_PORT="${CANDIDATE_PORT:-18184}"
BASE_URL="http://127.0.0.1:${CANDIDATE_PORT}"
RUN_ID="$(date +%Y%m%d%H%M%S)-$$"
SHORT_ID="$(printf '%s' "${RUN_ID}" | shasum -a 256 | cut -c1-12)"
SHORT_ID_UPPER="$(printf '%s' "${SHORT_ID}" | tr '[:lower:]' '[:upper:]')"
RUNTIME_DIR="${TMPDIR:-/tmp}/zhuoyu-v102-http-${RUN_ID}"
MYSQL_CONTAINER="zhuoyu-v102-http-${SHORT_ID}"
MYSQL_ROOT_PASSWORD="$(openssl rand -hex 24)"
DB_NAME="delivery_v102_http_${SHORT_ID}"
DB_USER="v102_${SHORT_ID}"
DB_PASSWORD="$(openssl rand -hex 24)"
TEST_USERNAME="v102.http.${SHORT_ID}"
TEST_PASSWORD="$(openssl rand -hex 24)"
TEST_PASSWORD_HASH=""
MOBILE_ACCESS_TOKEN="v101-mobile-${SHORT_ID}-$(openssl rand -hex 24)"
MOBILE_REFRESH_TOKEN="v101-refresh-${SHORT_ID}-$(openssl rand -hex 24)"
PLATFORM_CODE="DH-FILE-${SHORT_ID_UPPER}"
PROJECT_CODE="V102-A-${SHORT_ID_UPPER}"
CROSS_PROJECT_CODE="V102-B-${SHORT_ID_UPPER}"
CANDIDATE_PID=""
DB_PORT=""
FORMAL_BEFORE=""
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

die() {
  fail "$1"
  exit 1
}

require_command() {
  command -v "$1" >/dev/null 2>&1 || die "missing required command: $1"
}

listener_pid() {
  lsof -nP -tiTCP:"$1" -sTCP:LISTEN 2>/dev/null | head -n 1 || true
}

stop_candidate() {
  local pid="${CANDIDATE_PID:-}"
  if [[ ! "${pid}" =~ ^[1-9][0-9]*$ ]] || ! kill -0 "${pid}" >/dev/null 2>&1; then
    CANDIDATE_PID=""
    return 0
  fi
  kill "${pid}" >/dev/null 2>&1 || true
  for _ in {1..80}; do
    kill -0 "${pid}" >/dev/null 2>&1 || {
      CANDIDATE_PID=""
      return 0
    }
    sleep 0.25
  done
  kill -9 "${pid}" >/dev/null 2>&1 || true
  CANDIDATE_PID=""
}

formal_fingerprint() {
  local pid command jar sha
  pid="$(listener_pid 8080)"
  if [[ -z "${pid}" ]]; then
    printf 'NO_LISTENER\n'
    return 0
  fi
  command="$(ps -ww -p "${pid}" -o command= 2>/dev/null || true)"
  jar="$(COMMAND_VALUE="${command}" python3 - <<'PY'
import os
import shlex

parts = shlex.split(os.environ.get("COMMAND_VALUE", ""))
try:
    print(parts[parts.index("-jar") + 1])
except (ValueError, IndexError):
    print("")
PY
)"
  sha=""
  if [[ -n "${jar}" && -f "${jar}" ]]; then
    sha="$(shasum -a 256 "${jar}" | awk '{print $1}')"
  fi
  printf '%s|%s|%s\n' "${pid}" "${jar}" "${sha}"
}

sanitize_log() {
  [[ -f "${RUNTIME_DIR}/candidate.log" ]] || return 0
  tail -n 160 "${RUNTIME_DIR}/candidate.log" \
    | sed -E \
      -e "s/${MYSQL_ROOT_PASSWORD}/[REDACTED]/g" \
      -e "s/${DB_PASSWORD}/[REDACTED]/g" \
      -e "s/${TEST_PASSWORD}/[REDACTED]/g" \
      -e 's/(password|secret|token)([=:][^ ,}]*)?/\1=[REDACTED]/Ig' >&2
}

cleanup() {
  local exit_code=$?
  stop_candidate
  docker rm -f -v "${MYSQL_CONTAINER}" >/dev/null 2>&1 || true
  rm -rf "${RUNTIME_DIR}"
  if [[ -n "$(listener_pid "${CANDIDATE_PORT}")" ]]; then
    fail "candidate port ${CANDIDATE_PORT} was not released"
    exit_code=1
  fi
  if docker ps -a --format '{{.Names}}' | grep -Fxq "${MYSQL_CONTAINER}"; then
    fail "disposable MySQL container was not removed"
    exit_code=1
  fi
  if [[ -n "${FORMAL_BEFORE}" ]]; then
    if [[ "$(formal_fingerprint)" != "${FORMAL_BEFORE}" ]]; then
      fail "formal 8080 fingerprint changed"
      exit_code=1
    else
      pass "formal 8080 PID/JAR fingerprint remained unchanged"
    fi
  fi
  printf '\nV102 isolated HTTP evidence: PASS=%s FAIL=%s\n' "${PASS}" "${FAIL}"
  [[ "${FAIL}" -eq 0 ]] || exit_code=1
  exit "${exit_code}"
}

mysql_root() {
  docker exec -i -e MYSQL_PWD="${MYSQL_ROOT_PASSWORD}" "${MYSQL_CONTAINER}" \
    mysql --default-character-set=utf8mb4 -uroot -N -B "$@"
}

mysql_db() {
  mysql_root "${DB_NAME}" "$@"
}

wait_for_mysql() {
  for _ in {1..180}; do
    if mysql_root -e 'SELECT 1' >/dev/null 2>&1; then
      return 0
    fi
    sleep 0.5
  done
  return 1
}

wait_for_health() {
  for _ in {1..240}; do
    if curl -fsS --connect-timeout 2 --max-time 5 \
      "${BASE_URL}/actuator/health" | grep -q '"status":"UP"'; then
      return 0
    fi
    if [[ -n "${CANDIDATE_PID}" ]] && ! kill -0 "${CANDIDATE_PID}" >/dev/null 2>&1; then
      return 1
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
scope = {
    "__builtins__": {},
    "payload": payload,
    "data": payload.get("data"),
    "len": len,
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

token_digest() {
  RAW_TOKEN="$1" python3 - <<'PY'
import base64
import hashlib
import os

digest = hashlib.sha256(os.environ["RAW_TOKEN"].encode()).digest()
print(base64.urlsafe_b64encode(digest).rstrip(b"=").decode())
PY
}

assert_safe_response() {
  RESPONSE="$1" python3 - <<'PY'
import json
import os

serialized = json.dumps(json.loads(os.environ["RESPONSE"]), ensure_ascii=False).lower()
blocked = (
    "/volumes/", "smb://", "nas://", "minio://", "object_key",
    "storage_uri", "bucket", "secret", "password", "jdbc:mysql",
)
assert not any(value in serialized for value in blocked), serialized
PY
}

start_candidate() {
  : >"${RUNTIME_DIR}/candidate.log"
  java -Djava.io.tmpdir="${RUNTIME_DIR}/tmp" \
    -jar "${APP_JAR}" \
    --spring.config.additional-location="file:${RUNTIME_DIR}/candidate.properties" \
    >"${RUNTIME_DIR}/candidate.log" 2>&1 &
  CANDIDATE_PID=$!
}

trap cleanup EXIT

printf 'V102 platform asset code isolated HTTP evidence\n'
for command in awk curl cut docker git grep htpasswd java lsof openssl python3 rg sed shasum tr; do
  require_command "${command}"
done
if [[ "${CHECK_GENERATED_CONTRACTS}" == "true" ]]; then
  require_command pnpm
fi
TEST_PASSWORD_HASH="{bcrypt}$(
  printf '%s\n' "${TEST_PASSWORD}" \
    | htpasswd -inBC 10 '' \
    | cut -d: -f2 \
    | tr -d '\r\n'
)"
[[ -f "${APP_JAR}" ]] || die "candidate JAR is missing: ${APP_JAR}"
if [[ "${RUN_V101_ASYNC_SHARE}" == "true" ]]; then
  [[ -f "${FILE_DELIVERY_COS_CONFIG}" ]] \
    || die "file-delivery COS configuration is missing"
  [[ "$(stat -f '%Lp' "${FILE_DELIVERY_COS_CONFIG}")" == "600" ]] \
    || die "file-delivery COS configuration must use mode 0600"
fi
[[ "$(shasum -a 256 "${APP_JAR}" | awk '{print $1}')" == "${EXPECTED_JAR_SHA}" ]] \
  || die "candidate JAR SHA-256 does not match the frozen V102 evidence"
git -C "${ROOT_DIR}" merge-base --is-ancestor \
  "${EXPECTED_V102_ANCESTOR}" HEAD \
  || die "current worktree does not contain the frozen V102 candidate"
[[ -z "$(listener_pid "${CANDIDATE_PORT}")" ]] \
  || die "candidate port ${CANDIDATE_PORT} is already occupied"
FORMAL_BEFORE="$(formal_fingerprint)"
mkdir -p "${RUNTIME_DIR}/tmp"
chmod 700 "${RUNTIME_DIR}"

docker run -d --name "${MYSQL_CONTAINER}" \
  -p '127.0.0.1::3306' \
  -e "MYSQL_ROOT_PASSWORD=${MYSQL_ROOT_PASSWORD}" \
  -e "MYSQL_DATABASE=${DB_NAME}" \
  -e "MYSQL_USER=${DB_USER}" \
  -e "MYSQL_PASSWORD=${DB_PASSWORD}" \
  "${MYSQL_IMAGE}" \
  --character-set-server=utf8mb4 \
  --collation-server=utf8mb4_unicode_ci \
  --log-bin-trust-function-creators=1 >/dev/null
wait_for_mysql || die "disposable MySQL 8.4 did not become ready"
DB_PORT="$(docker port "${MYSQL_CONTAINER}" 3306/tcp \
  | sed -nE 's#.*:([0-9]+)$#\1#p' | head -n 1)"
[[ "${DB_PORT}" =~ ^[1-9][0-9]*$ ]] || die "could not determine MySQL port"
pass "disposable MySQL 8.4 is ready on a loopback-only random port"

cat >"${RUNTIME_DIR}/candidate.properties" <<EOF
server.address=127.0.0.1
server.port=${CANDIDATE_PORT}
spring.profiles.active=candidate
spring.datasource.url=jdbc:mysql://127.0.0.1:${DB_PORT}/${DB_NAME}?useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=UTC&characterEncoding=utf8
spring.datasource.username=${DB_USER}
spring.datasource.password=${DB_PASSWORD}
spring.flyway.enabled=true
spring.flyway.clean-disabled=true
spring.flyway.validate-on-migrate=true
spring.main.lazy-initialization=true
spring.task.scheduling.enabled=false
delivery.asset.worker.enabled=false
delivery.asset.job-worker.enabled=false
delivery.asset.nas-scan-patrol.enabled=false
delivery.storage.objectification.worker.enabled=false
delivery.storage.objectification.queue-worker.enabled=false
delivery.storage.objectification.autopilot.enabled=false
delivery.storage.objectification.integrity-worker.enabled=false
delivery.storage.objectification.integrity-sweep.enabled=false
delivery.file-delivery.enabled=false
delivery.file-delivery.worker-enabled=false
delivery.file-delivery.cos.enabled=false
delivery.storage.minio.enabled=false
delivery.storage.s3-compatible.enabled=false
delivery.mobile.enabled=false
delivery.collaboration.public-base-url=${BASE_URL}
delivery.collaboration.viewer-cookie-secure=false
delivery.collaboration.legacy-workspace-header-enabled=false
delivery.collaboration.viewer-enabled=false
delivery.collaboration.business-writes-enabled=false
delivery.collaboration.model-mutations-enabled=false
delivery.collaboration.model-upload.enabled=false
delivery.bim-lw.viewer.enabled=true
delivery.bim-lw.submission.enabled=false
delivery.bim-lw.remote-gateway.enabled=false
delivery.bim-lw.activation.worker=false
delivery.bim-lw.activation.retry=false
delivery.bim-lw.maintenance.stale-binding.enabled=false
delivery.notification.data-steward.enabled=false
delivery.visualization.blender.enabled=false
bim.blender.enabled=false
delivery.remote-download.enabled=false
delivery.feishu.bitable.enabled=false
EOF
if [[ "${RUN_V101_ASYNC_SHARE}" == "true" ]]; then
  grep '^delivery\.file-delivery\.' "${FILE_DELIVERY_COS_CONFIG}" \
    >>"${RUNTIME_DIR}/candidate.properties"
  cat >>"${RUNTIME_DIR}/candidate.properties" <<EOF
delivery.file-delivery.enabled=true
delivery.file-delivery.worker-enabled=false
delivery.file-delivery.cos.enabled=true
delivery.mobile.enabled=true
delivery.mobile.upload.enabled=false
EOF
fi
chmod 600 "${RUNTIME_DIR}/candidate.properties"

start_candidate
wait_for_health || {
  sanitize_log
  die "candidate did not become healthy"
}
[[ "$(listener_pid "${CANDIDATE_PORT}")" == "${CANDIDATE_PID}" ]] \
  || die "18184 listener is not owned by the candidate PID"
FLYWAY_STATE="$(mysql_db -e "
  SELECT CONCAT(MAX(CAST(version AS UNSIGNED)), ':', SUM(success=0))
  FROM flyway_schema_history WHERE version IS NOT NULL;
")"
[[ "${FLYWAY_STATE}" == "102:0" ]] || die "expected Flyway 102:0, got ${FLYWAY_STATE}"
pass "candidate is healthy on 18184 with fresh V1 to V102 migration"

# All fixture identities are random, isolated, and destroyed by the EXIT trap.
mysql_db <<SQL
UPDATE core_users
SET status='DISABLED', auth_version=auth_version+1
WHERE id IN (1, 2);

INSERT INTO core_users (
  username, password_hash, display_name, status, account_type, auth_version, deleted
) VALUES (
  '${TEST_USERNAME}', '${TEST_PASSWORD_HASH}', 'V102 isolated reader',
  'ACTIVE', 'COMPANY', 1, 0
);
SET @user_id=LAST_INSERT_ID();

INSERT INTO core_projects (code, name, industry_type, status)
VALUES
  ('${PROJECT_CODE}', 'V102 isolated project A', 'BIM', 'ACTIVE'),
  ('${CROSS_PROJECT_CODE}', 'V102 isolated project B', 'BIM', 'ACTIVE');
SET @project_a=(SELECT id FROM core_projects WHERE code='${PROJECT_CODE}');
SET @project_b=(SELECT id FROM core_projects WHERE code='${CROSS_PROJECT_CODE}');

INSERT INTO core_user_project_roles (
  user_id, project_id, role_id, grant_source, created_by, updated_by, deleted
)
SELECT @user_id, project.id, role.id, 'MANUAL', @user_id, @user_id, 0
FROM core_projects project
JOIN core_roles role ON role.code='PROJECT_ADMIN' AND role.deleted=0
WHERE project.id IN (@project_a, @project_b);

INSERT INTO collab_project_spaces (project_id, status, initialized_by)
VALUES (@project_a, 'ACTIVE', @user_id), (@project_b, 'ACTIVE', @user_id);

INSERT INTO collab_roles (
  project_id, code, name, description, role_type, status, created_by
) VALUES
  (@project_a, 'PROJECT_OWNER', 'Project owner', 'V102 fixture', 'SYSTEM', 'ACTIVE', @user_id),
  (@project_b, 'PROJECT_OWNER', 'Project owner', 'V102 fixture', 'SYSTEM', 'ACTIVE', @user_id);

INSERT INTO collab_role_permissions (
  project_id, role_id, module_code, action_code, data_scope, created_by
)
SELECT role.project_id, role.id, 'FILE', 'VIEW', 'PROJECT', @user_id
FROM collab_roles role
WHERE role.project_id IN (@project_a, @project_b)
  AND role.code='PROJECT_OWNER';

INSERT INTO collab_project_members (
  public_id, project_id, user_id, member_type, status, auth_version, invited_by
) VALUES
  (CONCAT('mbr_', LOWER(HEX(RANDOM_BYTES(16)))), @project_a, @user_id, 'INTERNAL', 'ACTIVE', 1, @user_id),
  (CONCAT('mbr_', LOWER(HEX(RANDOM_BYTES(16)))), @project_b, @user_id, 'INTERNAL', 'ACTIVE', 1, @user_id);

INSERT INTO collab_member_roles (project_id, member_id, role_id, assigned_by)
SELECT member.project_id, member.id, role.id, @user_id
FROM collab_project_members member
JOIN collab_roles role
  ON role.project_id=member.project_id AND role.code='PROJECT_OWNER'
WHERE member.user_id=@user_id AND member.status='ACTIVE';

INSERT INTO data_nas_directory_records (
  project_id, parent_id, relative_path, display_name, parent_relative_path,
  sort_order, directory_mode, legacy_identity_source, root_node, status
) VALUES
  (@project_a, NULL, '', 'Project A files', NULL, 0, 'OBJECT_PRIMARY', 'STORED_ID', 1, 'ACTIVE'),
  (@project_b, NULL, '', 'Project B files', NULL, 0, 'OBJECT_PRIMARY', 'STORED_ID', 1, 'ACTIVE');
SET @root_a=(SELECT id FROM data_nas_directory_records WHERE project_id=@project_a AND root_node=1);
SET @root_b=(SELECT id FROM data_nas_directory_records WHERE project_id=@project_b AND root_node=1);

INSERT INTO data_project_storage_workspaces (
  project_id, namespace_key, root_directory_id, storage_provider, storage_mode,
  workspace_status, directory_projection_state, directory_projection_generation,
  directory_projection_completed_at, created_by, updated_by
) VALUES
  (@project_a, REPLACE(UUID(), '-', ''), @root_a, 'MINIO', 'OBJECT_PRIMARY',
   'READY', 'READY', 1, UTC_TIMESTAMP(), @user_id, @user_id),
  (@project_b, REPLACE(UUID(), '-', ''), @root_b, 'MINIO', 'OBJECT_PRIMARY',
   'READY', 'READY', 1, UTC_TIMESTAMP(), @user_id, @user_id);

SET @namespace_a=(SELECT namespace_key FROM data_project_storage_workspaces WHERE project_id=@project_a);
SET @namespace_b=(SELECT namespace_key FROM data_project_storage_workspaces WHERE project_id=@project_b);
UPDATE data_nas_directory_records directory
SET directory.directory_identity_digest=SHA2(CONCAT(
  CASE directory.project_id
    WHEN @project_a THEN @namespace_a
    WHEN @project_b THEN @namespace_b
  END,
  ':D:', directory.id
), 256)
WHERE directory.id IN (@root_a, @root_b);

INSERT INTO data_nas_directory_records (
  project_id, parent_id, relative_path, display_name, parent_relative_path,
  sort_order, directory_mode, legacy_identity_source, root_node, status
) VALUES (
  @project_a, @root_a, 'design', 'Design', '', 10,
  'OBJECT_PRIMARY', 'STORED_ID', 0, 'ACTIVE'
);
SET @design_dir=LAST_INSERT_ID();
UPDATE data_nas_directory_records directory
SET directory.directory_identity_digest=SHA2(CONCAT(@namespace_a, ':D:', directory.id), 256)
WHERE directory.id=@design_dir;

INSERT INTO data_file_resources (
  asset_uuid, project_id, original_name, file_kind, mime_type, size_bytes,
  storage_uri, storage_provider, logical_path, logical_directory_id,
  checksum, source_type, source_state, version_no, process_status, review_status
) VALUES (
  UUID(), @project_a, 'coded-model.ifc', 'MODEL', 'application/ifc', 1024,
  CONCAT('object://v102/', UUID()), 'MINIO', 'design/coded-model.ifc', @design_dir,
  SHA2('v102-coded-model-${SHORT_ID}', 256), 'SYSTEM', 'SOURCE_ACTIVE',
  'V1', 'PROCESSED', 'APPROVED'
);
SET @file_id=LAST_INSERT_ID();
INSERT INTO data_file_platform_asset_codes (
  project_id, file_id, platform_asset_code, assigned_by
) VALUES (@project_a, @file_id, '${PLATFORM_CODE}', @user_id);
SQL
FIXTURE_USER_ID="$(mysql_db -e "
  SELECT id FROM core_users
  WHERE display_name='V102 isolated reader'
  ORDER BY id DESC LIMIT 1;
")"
[[ "${FIXTURE_USER_ID}" =~ ^[1-9][0-9]*$ ]] \
  || die "temporary account row was not retained by the fixture seed"
STORED_USERNAME="$(mysql_db -e "SELECT username FROM core_users WHERE id=${FIXTURE_USER_ID};")"
[[ "${STORED_USERNAME}" == "${TEST_USERNAME}" ]] \
  || die "temporary account username did not round-trip through the fixture database"
STORED_PASSWORD_HASH="$(mysql_db -e "SELECT password_hash FROM core_users WHERE id=${FIXTURE_USER_ID};")"
[[ "${STORED_PASSWORD_HASH}" == "${TEST_PASSWORD_HASH}" ]] \
  || die "temporary BCrypt hash did not round-trip through the fixture database (expected length ${#TEST_PASSWORD_HASH}, stored length ${#STORED_PASSWORD_HASH})"
pass "temporary account, two projects, directories, file and platform code were seeded"

COOKIE_JAR="${RUNTIME_DIR}/cookies"
CORE_LOGIN_STATUS="$(curl -sS --connect-timeout 3 --max-time 30 \
  -o "${RUNTIME_DIR}/core-login.json" -w '%{http_code}' \
  -X POST "${BASE_URL}/api/core/auth/login" \
  -H 'Content-Type: application/json' \
  -d "{\"username\":\"${TEST_USERNAME}\",\"password\":\"${TEST_PASSWORD}\"}")"
[[ "${CORE_LOGIN_STATUS}" == "200" ]] \
  || die "temporary BCrypt fixture failed the core authentication precheck"
pass "temporary BCrypt credential passed the shared account authentication precheck"

LOGIN_STATUS="$(curl -sS --connect-timeout 3 --max-time 30 \
  -o "${RUNTIME_DIR}/collaboration-login.json" -w '%{http_code}' \
  -c "${COOKIE_JAR}" -X POST "${BASE_URL}/api/collaboration/auth/password-login" \
  -H "Origin: ${BASE_URL}" -H 'Content-Type: application/json' \
  -d "{\"loginName\":\"${TEST_USERNAME}\",\"password\":\"${TEST_PASSWORD}\"}")"
LOGIN_RESPONSE="$(<"${RUNTIME_DIR}/collaboration-login.json")"
chmod 600 "${COOKIE_JAR}"
[[ "${LOGIN_STATUS}" == "200" ]] \
  || die "temporary collaboration login failed with HTTP ${LOGIN_STATUS}"
[[ "$(json_value "${LOGIN_RESPONSE}" "payload['code'] == 'OK' and bool(data['csrfToken'])")" == "true" ]] \
  || die "temporary collaboration login failed"
CSRF_TOKEN="$(json_value "${LOGIN_RESPONSE}" "data['csrfToken']")"
PROJECT_A="$(mysql_db -e "SELECT id FROM core_projects WHERE code='${PROJECT_CODE}';")"
PROJECT_B="$(mysql_db -e "SELECT id FROM core_projects WHERE code='${CROSS_PROJECT_CODE}';")"
if [[ "${RUN_V101_ASYNC_SHARE}" == "true" ]]; then
  FIXTURE_FILE_ID="$(mysql_db -e "
    SELECT codes.file_id
      FROM data_file_platform_asset_codes codes
     WHERE codes.project_id=${PROJECT_A}
       AND codes.platform_asset_code='${PLATFORM_CODE}';
  ")"
  MOBILE_ACCESS_DIGEST="$(token_digest "${MOBILE_ACCESS_TOKEN}")"
  MOBILE_REFRESH_DIGEST="$(token_digest "${MOBILE_REFRESH_TOKEN}")"
  mysql_db <<SQL
INSERT INTO data_storage_objects (
  provider, bucket, object_key, object_version, checksum,
  content_type, size_bytes, storage_state, migration_status
) VALUES (
  'MINIO', 'isolated', 'v101/${SHORT_ID}/coded-model.ifc',
  'v101-${SHORT_ID}', SHA2('v101-share-${SHORT_ID}', 256),
  'application/ifc', 1024, 'OBJECT_STORED', 'NOT_REQUIRED'
);
SET @storage_object=LAST_INSERT_ID();
INSERT INTO data_file_object_versions (
  file_id, storage_object_id, version_no, active, storage_state,
  migration_status, checksum, content_type, size_bytes
) VALUES (
  ${FIXTURE_FILE_ID}, @storage_object, 'V1', 1, 'OBJECT_STORED',
  'COMPLETED', SHA2('v101-share-${SHORT_ID}', 256), 'application/ifc', 1024
);
SET @object_version=LAST_INSERT_ID();
INSERT INTO data_file_revisions (
  project_id, file_id, revision_no, version_label,
  source_upload_session_id, original_name, mime_type, size_bytes,
  checksum, status, uploaded_by
) VALUES (
  ${PROJECT_A}, ${FIXTURE_FILE_ID}, 1, 'V1', 'v101-${SHORT_ID}',
  'coded-model.ifc', 'application/ifc', 1024,
  SHA2('v101-share-${SHORT_ID}', 256), 'READY', ${FIXTURE_USER_ID}
);
SET @revision=LAST_INSERT_ID();
UPDATE data_file_resources
   SET current_revision_id=@revision,
       checksum=SHA2('v101-share-${SHORT_ID}', 256),
       size_bytes=1024,
       storage_provider='MINIO',
       process_status='PROCESSED',
       source_state='SOURCE_ACTIVE'
 WHERE id=${FIXTURE_FILE_ID} AND project_id=${PROJECT_A};
INSERT INTO data_file_revision_objects (
  project_id, file_id, revision_id, object_version_id,
  binding_type, current_read, created_by
) VALUES (
  ${PROJECT_A}, ${FIXTURE_FILE_ID}, @revision, @object_version,
  'UPLOAD_SOURCE', 1, ${FIXTURE_USER_ID}
);
INSERT INTO mobile_device_sessions (
  user_id, user_auth_version, device_id, device_name, platform, system_info,
  access_token_hash, refresh_token_hash, access_expires_at, refresh_expires_at,
  current_project_id, status, rotation_counter, last_seen_at
) VALUES (
  ${FIXTURE_USER_ID}, 1, 'v101-${SHORT_ID}', 'V101 isolated',
  'WECHAT_MINIAPP', 'isolated', '${MOBILE_ACCESS_DIGEST}',
  '${MOBILE_REFRESH_DIGEST}', DATE_ADD(UTC_TIMESTAMP(), INTERVAL 2 HOUR),
  DATE_ADD(UTC_TIMESTAMP(), INTERVAL 1 DAY), ${PROJECT_A}, 'ACTIVE', 0,
  UTC_TIMESTAMP()
);
SQL
  pass "immutable V101 source revision and temporary mobile session were seeded"
fi
pass "temporary account authenticated and received a server-side lobby session"

enter_project() {
  curl -fsS --connect-timeout 3 --max-time 30 \
    -b "${COOKIE_JAR}" -X POST "${BASE_URL}/api/collaboration/projects/$1:enter" \
    -H "Origin: ${BASE_URL}" -H "X-CSRF-Token: ${CSRF_TOKEN}"
}

collab_search() {
  curl -fsS --connect-timeout 3 --max-time 30 -b "${COOKIE_JAR}" --get \
    "${BASE_URL}/api/collaboration/projects/$1/files-v2/search" "${@:2}"
}

ENTER_A="$(enter_project "${PROJECT_A}")"
[[ "$(json_value "${ENTER_A}" "payload['code'] == 'OK' and data['projectId'] == int('${PROJECT_A}')")" == "true" ]] \
  || die "project A workspace binding failed"
pass "project A workspace session was bound through cookie plus CSRF"

SEARCH_CODE="$(collab_search "${PROJECT_A}" \
  --data-urlencode "q=${PLATFORM_CODE}" --data-urlencode 'scope=PROJECT' \
  --data-urlencode 'limit=20')"
assert_safe_response "${SEARCH_CODE}"
[[ "$(json_value "${SEARCH_CODE}" "payload['code'] == 'OK' and data['total'] == 1 and len(data['items']) == 1 and data['items'][0]['platformAssetCode'] == '${PLATFORM_CODE}' and data['items'][0]['matchType'] == 'PLATFORM_ASSET_CODE' and data['items'][0]['matchedValue'] == '${PLATFORM_CODE}' and len(data['items'][0]['breadcrumbs']) == 2")" == "true" ]] \
  || die "exact platform asset code search did not return the expected bound file"
FILE_HANDLE="$(json_value "${SEARCH_CODE}" "data['items'][0]['access']['identity']['fileId']")"
[[ "${FILE_HANDLE}" == lfh_* || "${FILE_HANDLE}" == cfh_* ]] \
  || die "search response did not use a supported opaque file handle"
pass "exact platform code returned one opaque file with complete breadcrumbs"

ROOT_A="$(curl -fsS --connect-timeout 3 --max-time 30 -b "${COOKIE_JAR}" \
  "${BASE_URL}/api/collaboration/projects/${PROJECT_A}/files-v2/root?limit=20")"
ROOT_HANDLE="$(json_value "${ROOT_A}" "data['directoryId']")"
CURRENT_DIRECTORY="$(collab_search "${PROJECT_A}" \
  --data-urlencode "q=${PLATFORM_CODE}" --data-urlencode 'scope=CURRENT_DIRECTORY' \
  --data-urlencode "directoryId=${ROOT_HANDLE}" --data-urlencode 'limit=20')"
[[ "$(json_value "${CURRENT_DIRECTORY}" "payload['code'] == 'OK' and data['total'] == 0 and len(data['items']) == 0")" == "true" ]] \
  || die "platform code escaped the requested current directory"
pass "CURRENT_DIRECTORY root did not expose the nested coded file"

PARTIAL="$(collab_search "${PROJECT_A}" \
  --data-urlencode "q=${PLATFORM_CODE%-*}" --data-urlencode 'scope=PROJECT' \
  --data-urlencode 'limit=20')"
[[ "$(json_value "${PARTIAL}" "payload['code'] == 'OK' and data['total'] == 0")" == "true" ]] \
  || die "partial platform code was treated as a match"
pass "partial platform code did not match"

ENTER_B="$(enter_project "${PROJECT_B}")"
[[ "$(json_value "${ENTER_B}" "payload['code'] == 'OK' and data['projectId'] == int('${PROJECT_B}')")" == "true" ]] \
  || die "project B workspace binding failed"
CROSS_PROJECT="$(collab_search "${PROJECT_B}" \
  --data-urlencode "q=${PLATFORM_CODE}" --data-urlencode 'scope=PROJECT' \
  --data-urlencode 'limit=20')"
assert_safe_response "${CROSS_PROJECT}"
[[ "$(json_value "${CROSS_PROJECT}" "payload['code'] == 'OK' and data['total'] == 0 and len(data['items']) == 0")" == "true" ]] \
  || die "platform code was visible in another authorized project"
pass "same code remained invisible in the other authorized project"

if [[ "${RUN_V101_ASYNC_SHARE}" == "true" ]]; then
  MOBILE_HEADER="Authorization: Bearer ${MOBILE_ACCESS_TOKEN}"
  DETAIL_STATUS="$(curl -sS --connect-timeout 3 --max-time 30 \
    -o "${RUNTIME_DIR}/v101-detail.json" -w '%{http_code}' \
    -H "${MOBILE_HEADER}" \
    "${BASE_URL}/api/mobile/v1/projects/${PROJECT_A}/files-v2/files/${FILE_HANDLE}")"
  DETAIL_RESPONSE="$(<"${RUNTIME_DIR}/v101-detail.json")"
  [[ "${DETAIL_STATUS}" == "200" ]] \
    || die "V101 immutable source detail failed with HTTP ${DETAIL_STATUS}"
  OPAQUE_REVISION="$(json_value "${DETAIL_RESPONSE}" "data['access']['identity']['revisionId']")"
  SOURCE_CHECKSUM="$(mysql_db -e "
    SELECT revision.checksum
      FROM data_file_resources file
      JOIN data_file_revisions revision ON revision.id=file.current_revision_id
     WHERE file.id=${FIXTURE_FILE_ID} AND file.project_id=${PROJECT_A};
  ")"
  [[ -n "${OPAQUE_REVISION}" && "${SOURCE_CHECKSUM}" =~ ^[0-9a-f]{64}$ ]] \
    || die "V101 source did not expose an immutable revision and checksum"

  RESOLVE_BODY="{\"revisionId\":\"${OPAQUE_REVISION}\",\"checksum\":\"${SOURCE_CHECKSUM}\",\"expiresInDays\":1,\"maxDownloads\":1}"
  RESOLVE_STATUS="$(curl -sS --connect-timeout 3 --max-time 30 \
    -o "${RUNTIME_DIR}/v101-resolve.json" -w '%{http_code}' -X POST \
    -H "${MOBILE_HEADER}" -H 'Content-Type: application/json' \
    -H 'Idempotency-Key: v101-isolated-resolve' -d "${RESOLVE_BODY}" \
    "${BASE_URL}/api/mobile/v1/projects/${PROJECT_A}/files-v2/files/${FILE_HANDLE}/shares:resolve")"
  RESOLVE_RESPONSE="$(<"${RUNTIME_DIR}/v101-resolve.json")"
  [[ "${RESOLVE_STATUS}" == "200" ]] \
    || die "V101 pending share resolve failed with HTTP ${RESOLVE_STATUS}"
  SHARE_ID="$(json_value "${RESOLVE_RESPONSE}" "data['grant']['shareId']")"
  PUBLIC_URL="$(json_value "${RESOLVE_RESPONSE}" "data['publicUrl']")"
  EXTRACT_CODE="$(json_value "${RESOLVE_RESPONSE}" "data['extractCode']")"
  [[ "$(json_value "${RESOLVE_RESPONSE}" "payload['code'] == 'OK' and data['grant']['state'] == 'PENDING_CACHE' and data['grant']['cacheState'] == 'QUEUED' and data['reused'] is False")" == "true" ]] \
    || die "V101 first resolve did not return a new PENDING_CACHE share"

  REUSE_STATUS="$(curl -sS --connect-timeout 3 --max-time 30 \
    -o "${RUNTIME_DIR}/v101-reuse.json" -w '%{http_code}' -X POST \
    -H "${MOBILE_HEADER}" -H 'Content-Type: application/json' \
    -H 'Idempotency-Key: v101-isolated-resolve' -d "${RESOLVE_BODY}" \
    "${BASE_URL}/api/mobile/v1/projects/${PROJECT_A}/files-v2/files/${FILE_HANDLE}/shares:resolve")"
  REUSE_RESPONSE="$(<"${RUNTIME_DIR}/v101-reuse.json")"
  [[ "${REUSE_STATUS}" == "200" \
      && "$(json_value "${REUSE_RESPONSE}" "data['grant']['shareId'] == '${SHARE_ID}' and data['publicUrl'] == '${PUBLIC_URL}' and data['extractCode'] == '${EXTRACT_CODE}' and data['reused'] is True")" == "true" ]] \
    || die "V101 idempotent resolve did not reuse the same share"
  pass "V101 resolve returned one immediate pending link and reused it idempotently"

  PUBLIC_TOKEN="${PUBLIC_URL##*/}"
  SUMMARY_STATUS="$(curl -sS --connect-timeout 3 --max-time 30 \
    -D "${RUNTIME_DIR}/v101-summary.headers" \
    -o "${RUNTIME_DIR}/v101-summary.json" -w '%{http_code}' \
    "${BASE_URL}/api/public/file-shares/${PUBLIC_TOKEN}")"
  SUMMARY_RESPONSE="$(<"${RUNTIME_DIR}/v101-summary.json")"
  [[ "${SUMMARY_STATUS}" == "200" \
      && "$(json_value "${SUMMARY_RESPONSE}" "data['shareId'] == '${SHARE_ID}' and data['state'] == 'PENDING_CACHE' and data['cacheState'] == 'QUEUED' and data['progressPercent'] is None and data['activatedAt'] is None")" == "true" ]] \
    || die "V101 public summary did not expose truthful queued progress"
  grep -Eiq '^Cache-Control:.*no-store' "${RUNTIME_DIR}/v101-summary.headers" \
    || die "V101 public summary did not return no-store"

  ACCESS_STATUS="$(curl -sS --connect-timeout 3 --max-time 30 \
    -o "${RUNTIME_DIR}/v101-access-before-ready.json" -w '%{http_code}' -X POST \
    -H 'Content-Type: application/json' -H 'User-Agent: V101-Isolated' \
    -d "{\"extractCode\":\"${EXTRACT_CODE}\"}" \
    "${BASE_URL}/api/public/file-shares/${PUBLIC_TOKEN}/access-sessions")"
  ACCESS_RESPONSE="$(<"${RUNTIME_DIR}/v101-access-before-ready.json")"
  [[ "${ACCESS_STATUS}" == "409" \
      && "$(json_value "${ACCESS_RESPONSE}" "payload['code'] == 'FILE_DELIVERY_CACHE_NOT_READY'")" == "true" ]] \
    || die "V101 pre-READY access did not fail closed with CACHE_NOT_READY"
  [[ "$(mysql_db -e "SELECT CONCAT(used_downloads, ':', (SELECT COUNT(*) FROM data_file_share_download_sessions download WHERE download.share_grant_id=share.id)) FROM data_file_share_grants share WHERE share_uuid='${SHARE_ID}';")" == "0:0" ]] \
    || die "V101 pre-READY access consumed a download count or session"
  pass "V101 pre-READY access returned 409 without consuming downloads"

  CACHE_ID="$(mysql_db -e "SELECT cache_entry_id FROM data_file_share_grants WHERE share_uuid='${SHARE_ID}';")"
  mysql_db -e "
    UPDATE data_file_delivery_cache_attempts
       SET state='FAILED', failure_code='CACHE_UPLOAD_FAILED', completed_at=UTC_TIMESTAMP()
     WHERE cache_entry_id=${CACHE_ID} AND state='PENDING';
    UPDATE data_file_delivery_cache_entries
       SET state='FAILED', failure_code='CACHE_UPLOAD_FAILED', row_version=row_version+1
     WHERE id=${CACHE_ID};
    UPDATE data_file_share_grants
       SET state='PREPARATION_FAILED', row_version=row_version+1
     WHERE share_uuid='${SHARE_ID}' AND state='PENDING_CACHE';
  "
  RETRY_STATUS="$(curl -sS --connect-timeout 3 --max-time 30 \
    -o "${RUNTIME_DIR}/v101-retry.json" -w '%{http_code}' -X POST \
    -H "${MOBILE_HEADER}" \
    "${BASE_URL}/api/mobile/v1/projects/${PROJECT_A}/files-v2/shares/${SHARE_ID}:retry-preparation")"
  RETRY_RESPONSE="$(<"${RUNTIME_DIR}/v101-retry.json")"
  [[ "${RETRY_STATUS}" == "200" \
      && "$(json_value "${RETRY_RESPONSE}" "data['shareId'] == '${SHARE_ID}' and data['state'] == 'PENDING_CACHE' and data['cacheState'] == 'QUEUED'")" == "true" \
      && "$(mysql_db -e "SELECT CONCAT(state, ':', (SELECT COUNT(*) FROM data_file_delivery_cache_attempts WHERE cache_entry_id=${CACHE_ID})) FROM data_file_delivery_cache_entries WHERE id=${CACHE_ID};")" == "QUEUED:2" ]] \
    || die "V101 failed preparation retry did not preserve the share and cache identity"
  pass "V101 failed preparation retry reused the same share and cache entry"

  INTERNAL_REVISION_ID="$(mysql_db -e "SELECT current_revision_id FROM data_file_resources WHERE id=${FIXTURE_FILE_ID};")"
  mysql_db -e "UPDATE data_file_resources SET current_revision_id=NULL WHERE id=${FIXTURE_FILE_ID};"
  DRIFT_STATUS="$(curl -sS --connect-timeout 3 --max-time 30 \
    -o "${RUNTIME_DIR}/v101-drift.json" -w '%{http_code}' -X POST \
    -H "${MOBILE_HEADER}" -H 'Content-Type: application/json' \
    -H 'Idempotency-Key: v101-isolated-drift' -d "${RESOLVE_BODY}" \
    "${BASE_URL}/api/mobile/v1/projects/${PROJECT_A}/files-v2/files/${FILE_HANDLE}/shares:resolve")"
  mysql_db -e "UPDATE data_file_resources SET current_revision_id=${INTERNAL_REVISION_ID} WHERE id=${FIXTURE_FILE_ID};"
  [[ "${DRIFT_STATUS}" =~ ^(404|409)$ ]] \
    || die "V101 current revision drift did not fail closed"

  REVOKE_STATUS="$(curl -sS --connect-timeout 3 --max-time 30 \
    -o "${RUNTIME_DIR}/v101-revoke.json" -w '%{http_code}' -X POST \
    -H "${MOBILE_HEADER}" \
    "${BASE_URL}/api/mobile/v1/projects/${PROJECT_A}/files-v2/shares/${SHARE_ID}:revoke")"
  [[ "${REVOKE_STATUS}" == "200" ]] || die "V101 share revoke failed"
  AFTER_REVOKE_STATUS="$(curl -sS --connect-timeout 3 --max-time 30 \
    -o "${RUNTIME_DIR}/v101-after-revoke.json" -w '%{http_code}' \
    "${BASE_URL}/api/public/file-shares/${PUBLIC_TOKEN}")"
  [[ "${AFTER_REVOKE_STATUS}" =~ ^(404|410)$ ]] \
    || die "V101 revoked public share remained visible"
  pass "V101 revision drift and revocation both failed closed"

  for response in \
    "${RESOLVE_RESPONSE}" "${REUSE_RESPONSE}" "${SUMMARY_RESPONSE}" \
    "${ACCESS_RESPONSE}" "${RETRY_RESPONSE}"; do
    assert_safe_response "${response}"
  done
  pass "V101 HTTP responses exposed no storage coordinates"
fi

curl -fsS --connect-timeout 3 --max-time 30 "${BASE_URL}/v3/api-docs" \
  >"${RUNTIME_DIR}/openapi.json"
OPENAPI_HASH_FILE="${RUNTIME_DIR}/openapi.json"
if [[ "${OPENAPI_HASH_MODE}" == "canonical" ]]; then
  OPENAPI_FILE="${RUNTIME_DIR}/openapi.json" \
    CANONICAL_FILE="${RUNTIME_DIR}/openapi.canonical.json" python3 - <<'PY'
import json
import os

with open(os.environ["OPENAPI_FILE"], encoding="utf-8") as source:
    payload = json.load(source)
with open(os.environ["CANONICAL_FILE"], "w", encoding="utf-8") as target:
    json.dump(payload, target, ensure_ascii=False, sort_keys=True, separators=(",", ":"))
PY
  OPENAPI_HASH_FILE="${RUNTIME_DIR}/openapi.canonical.json"
elif [[ "${OPENAPI_HASH_MODE}" != "raw" ]]; then
  die "unsupported OpenAPI hash mode: ${OPENAPI_HASH_MODE}"
fi
OPENAPI_SHA="$(shasum -a 256 "${OPENAPI_HASH_FILE}" | awk '{print $1}')"
[[ "${OPENAPI_SHA}" == "${EXPECTED_OPENAPI_SHA}" ]] \
  || die "OpenAPI SHA differs: ${OPENAPI_SHA}"
OPENAPI_FILE="${RUNTIME_DIR}/openapi.json" python3 - <<'PY'
import json
import os

with open(os.environ["OPENAPI_FILE"], encoding="utf-8") as stream:
    api = json.load(stream)
schemas = api["components"]["schemas"]
preview = schemas["FileModelPreviewResult"]["properties"]
for name in (
    "phase", "progressBasisPoints", "completedUnits", "totalUnits",
    "loadedBytes", "totalBytes", "progressUpdatedAt",
):
    assert name in preview, name
match_type = schemas["FileSearchMatchType"]["enum"]
assert "PLATFORM_ASSET_CODE" in match_type
entry = schemas["UnifiedFileBrowserEntry"]["properties"]
for name in ("platformAssetCode", "matchType", "matchedValue", "breadcrumbs"):
    assert name in entry, name
PY
pass "OpenAPI SHA and progress/search schemas match the frozen candidate"

if [[ "${CHECK_GENERATED_CONTRACTS}" == "true" ]]; then
  PLATFORM_OPENAPI_URL="${BASE_URL}/v3/api-docs" \
    pnpm --dir "${ROOT_DIR}/packages/platform-contracts" check:generated \
    >/dev/null
  PLATFORM_OPENAPI_URL="${BASE_URL}/v3/api-docs" \
    pnpm --dir "${ROOT_DIR}/packages/platform-contracts" check:unified-file-generated \
    >/dev/null
  pass "runtime OpenAPI matches generated platform contracts"
fi

if rg -F -e "${MYSQL_ROOT_PASSWORD}" -e "${DB_PASSWORD}" -e "${TEST_PASSWORD}" \
  "${RUNTIME_DIR}/candidate.log" >/dev/null \
  || rg -n -i '(nas://|smb://|minio://|object_key|storage_uri)' \
    "${RUNTIME_DIR}/candidate.log" >/dev/null; then
  sanitize_log
  die "candidate log contains a forbidden credential or storage locator marker"
fi
pass "candidate log and HTTP responses contain no credentials or storage locators"

printf '\nEvidence summary (non-secret):\n'
printf '  candidate=%s\n' "$(git -C "${ROOT_DIR}" rev-parse HEAD)"
printf '  jarSha256=%s\n' "${EXPECTED_JAR_SHA}"
printf '  openApiSha256=%s\n' "${OPENAPI_SHA}"
printf '  flyway=%s\n' "${FLYWAY_STATE}"
printf '  fixture=temporary account + 2 projects + 3 directories + 1 file + 1 code\n'
printf '  runtime=127.0.0.1:%s + disposable MySQL 8.4\n' "${CANDIDATE_PORT}"
