#!/usr/bin/env bash
# M3Y-4: patrol-triggered autopilot enqueue and cross-project closure smoke.
set -euo pipefail

INT_BE1_BASE_URL_EXPLICIT="${BASE_URL+x}"
INT_BE1_DB_CONTAINER_EXPLICIT="${DB_CONTAINER+x}"
INT_BE1_DB_NAME_EXPLICIT="${DB_NAME+x}"
INT_BE1_DB_USER_EXPLICIT="${DB_USER+x}"
INT_BE1_DB_PASSWORD_EXPLICIT="${DB_PASSWORD+x}"
ROOT_DIR="$(cd "$(dirname "$0")/../.." && pwd)"
BASE_URL="${BASE_URL:-http://127.0.0.1:18184}"
STATE_DIR="${INT_BE1_STATE_DIR:-/tmp/delivery-int-be1-runtime}"
STATE_FILE="${INT_BE1_STATE_FILE:-${STATE_DIR}/state.env}"
DB_CONTAINER="${DB_CONTAINER:-delivery-mysql}"
DB_NAME="${DB_NAME:-delivery_platform}"
DB_USER="${DB_USER:-root}"
DB_PASSWORD="${DB_PASSWORD:-root123}"
ROOT_DB_USER="${DB_ROOT_USER:-root}"
ROOT_DB_PASSWORD="${DB_ROOT_PASSWORD:-root123}"
FORMAL_DB="${FORMAL_DB:-delivery_platform}"
ADMIN_USER="${ADMIN_USER:-admin}"
ADMIN_PASSWORD="${ADMIN_PASSWORD:-123456}"
MINIO_IMAGE="${MINIO_IMAGE:-minio/minio:RELEASE.2025-04-22T22-12-26Z}"
EXPECTED_AUTOPILOT_MAX_FILE_SIZE_BYTES=$((16 * 1024 * 1024 * 1024))
SCRIPT_DIR="${ROOT_DIR}/scripts/dev"
# shellcheck source=scripts/dev/lib/int-be1-candidate-db.sh
source "${SCRIPT_DIR}/lib/int-be1-candidate-db.sh"

# Fail closed before traps or SQL: candidate port must bind to the retained isolated schema.
int_be1_bind_candidate_db

PASS=0
FAIL=0
TOKEN=""
REGULAR_TOKEN=""
RUN_ID="$(date +%Y%m%d%H%M%S)_$$"
TMP_DIR="$(mktemp -d /tmp/delivery-m3y4.XXXXXX)"
SOURCE_DIR="$(mktemp -d /tmp/delivery-m3y4-source.XXXXXX)"
MINIO_CONTAINER="delivery-m3y4-minio-$$"
MINIO_STARTED=false
CANDIDATE_TEMP_MODE=false
CANDIDATE_CLEANED=false
WORKER_SCREEN="delivery-m3y4-worker-$$"
CANDIDATE_HOME="$(dirname "${STATE_FILE}")"
ORIGINAL_CANDIDATE_SCREEN="${CANDIDATE_SCREEN}"
ORIGINAL_LAUNCHER="${CANDIDATE_HOME}/start-candidate.sh"
ORIGINAL_PROPERTIES="${CANDIDATE_HOME}/candidate.properties"
FORMAL_RUNTIME_BEFORE=""
FORMAL_DB_BEFORE=""
STATIC_SNAPSHOT_BEFORE=""

pass() {
  PASS=$((PASS + 1))
  printf '  [PASS] %s\n' "$1"
}

fail() {
  FAIL=$((FAIL + 1))
  printf '  [FAIL] %s\n' "$1" >&2
}

candidate_exec() {
  docker exec -e MYSQL_PWD="${DB_PASSWORD}" "${DB_CONTAINER}" \
    mysql --default-character-set=utf8mb4 -u"${DB_USER}" -N -B "${DB_NAME}" -e "$1"
}

root_exec() {
  docker exec -e MYSQL_PWD="${ROOT_DB_PASSWORD}" "${DB_CONTAINER}" \
    mysql --default-character-set=utf8mb4 -u"${ROOT_DB_USER}" -N -B -e "$1"
}

listener_pid() {
  lsof -nP -tiTCP:"$1" -sTCP:LISTEN 2>/dev/null | head -n 1 || true
}

stop_pid() {
  local pid="${1:-}"
  [[ "${pid}" =~ ^[1-9][0-9]*$ ]] || return 0
  kill "${pid}" >/dev/null 2>&1 || true
  for _ in {1..40}; do
    kill -0 "${pid}" >/dev/null 2>&1 || return 0
    sleep 0.25
  done
  kill -9 "${pid}" >/dev/null 2>&1 || true
}

replace_candidate_pid() {
  local new_pid="$1"
  NEW_PID="${new_pid}" perl -0pi -e 's/^CANDIDATE_PID=.*/CANDIDATE_PID=$ENV{NEW_PID}/m' "${STATE_FILE}"
  chmod 600 "${STATE_FILE}"
  CANDIDATE_PID="${new_pid}"
}

wait_health() {
  for _ in {1..120}; do
    if curl -fsS --connect-timeout 2 --max-time 5 "${BASE_URL}/actuator/health" >/dev/null 2>&1; then
      return 0
    fi
    sleep 1
  done
  return 1
}

wait_minio_ready() {
  for _ in {1..60}; do
    if curl -fsS --connect-timeout 1 --max-time 2 \
      "http://127.0.0.1:${MINIO_PORT}/minio/health/live" >/dev/null 2>&1; then
      return 0
    fi
    sleep 1
  done
  return 1
}

restore_candidate() {
  [[ "${CANDIDATE_TEMP_MODE}" == "true" ]] || return 0
  screen -S "${WORKER_SCREEN}" -X quit >/dev/null 2>&1 || true
  stop_pid "${CANDIDATE_PID}"
  screen -S "${ORIGINAL_CANDIDATE_SCREEN}" -X quit >/dev/null 2>&1 || true
  screen -dmS "${ORIGINAL_CANDIDATE_SCREEN}" "${ORIGINAL_LAUNCHER}"
  wait_health || return 1
  local restored_pid
  restored_pid="$(listener_pid "${CANDIDATE_PORT}")"
  [[ -n "${restored_pid}" ]] || return 1
  replace_candidate_pid "${restored_pid}"
  CANDIDATE_TEMP_MODE=false
}

cleanup_candidate() {
  [[ "${CANDIDATE_CLEANED}" == "false" && -f "${STATE_FILE}" ]] || return 0
  set +e
  INT_BE1_STATE_DIR="${STATE_DIR}" INT_BE1_STATE_FILE="${STATE_FILE}" \
    BASE_URL="${BASE_URL}" CANDIDATE_PORT="${CANDIDATE_PORT}" \
    bash "${SCRIPT_DIR}/check-int-be1-unified-backend.sh" cleanup >/dev/null
  local cleanup_status=$?
  set -e
  if [[ -z "$(listener_pid "${CANDIDATE_PORT}")" ]] \
    && [[ "$(root_exec "SELECT COUNT(1) FROM information_schema.schemata WHERE schema_name='${CANDIDATE_SCHEMA}';")" == "0" ]] \
    && [[ "$(root_exec "SELECT COUNT(1) FROM mysql.user WHERE user='${CANDIDATE_USER}';")" == "0" ]] \
    && [[ ! -e "${STATE_FILE}" ]]; then
    CANDIDATE_CLEANED=true
    return 0
  fi
  CANDIDATE_CLEANED=true
  return "${cleanup_status}"
}

cleanup() {
  local exit_status=$?
  set +e
  if [[ "${exit_status}" -ne 0 && -f "${STATE_DIR}/candidate.log" ]]; then
    cp "${STATE_DIR}/candidate.log" /tmp/delivery-m3y4-last-candidate.log
  fi
  restore_candidate >/dev/null 2>&1 || true
  if [[ "${MINIO_STARTED}" == "true" ]]; then
    docker rm -f "${MINIO_CONTAINER}" >/dev/null 2>&1 || true
  fi
  rm -rf "${SOURCE_DIR}" "${TMP_DIR}"
  cleanup_candidate >/dev/null 2>&1 || true
}
trap cleanup EXIT
trap 'exit 130' INT
trap 'exit 143' TERM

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
    "int": int,
    "str": str,
    "bool": bool,
    "sum": sum,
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
  RESPONSE="$1" python3 - <<'PY'
import json
import os
payload = json.loads(os.environ["RESPONSE"])
assert payload.get("code") == "OK", payload
assert payload.get("traceId"), payload
PY
}

assert_safe() {
  LABEL="$1" PAYLOAD="$2" python3 - <<'PY'
import os
import re
payload = os.environ["PAYLOAD"]
patterns = [
    r"/Volumes(?:/|$)", r"/Users(?:/|$)", r"/private(?:/|$)", r"/tmp(?:/|$)",
    r"smb://", r"nas://", r'"storage_path"\s*:', r'"storagePath"\s*:',
    r'"storage_uri"\s*:', r'"storageUri"\s*:', r'"object_key"\s*:',
    r'"objectKey"\s*:', r'"bucket"\s*:', r'"password"\s*:',
    r'"secret"\s*:', r'"token"\s*:', r"\bselect\s+.+\s+from\b",
    r"\binsert\s+into\b", r"\bupdate\s+.+\s+set\b", r"\bdelete\s+from\b",
    r"raw db row", r"raw row",
]
for pattern in patterns:
    if re.search(pattern, payload, re.IGNORECASE | re.DOTALL):
        raise AssertionError(f"{os.environ['LABEL']}: {pattern}")
PY
}

api_get_as() {
  curl -sS --connect-timeout 3 --max-time 120 "${BASE_URL}$2" \
    -H "Authorization: Bearer $1"
}

api_post_as() {
  curl -sS --connect-timeout 3 --max-time 300 -X POST "${BASE_URL}$2" \
    -H "Authorization: Bearer $1" -H 'Content-Type: application/json' -d "${3:-{}}"
}

api_get() {
  api_get_as "${TOKEN}" "$1"
}

api_post() {
  api_post_as "${TOKEN}" "$1" "${2:-{}}"
}

login() {
  local response
  response="$(curl -sS --connect-timeout 3 --max-time 30 -X POST "${BASE_URL}/api/core/auth/login" \
    -H 'Content-Type: application/json' -d "{\"username\":\"$1\",\"password\":\"$2\"}")"
  assert_ok "${response}"
  json_value "${response}" "data['accessToken']"
}

formal_runtime_now() {
  local pid jar sha
  pid="$(listener_pid 8080)"
  jar="$(int_be1_process_jar "${pid}" 2>/dev/null || true)"
  sha=""
  [[ -n "${jar}" && -f "${jar}" ]] && sha="$(shasum -a 256 "${jar}" | awk '{print $1}')"
  printf '%s|%s|%s' "${pid}" "${jar}" "${sha}"
}

formal_db_now() {
  root_exec "SELECT SHA2(CONCAT_WS('|',
    (SELECT COUNT(1) FROM ${FORMAL_DB}.core_projects),
    (SELECT COUNT(1) FROM ${FORMAL_DB}.core_users),
    (SELECT COUNT(1) FROM ${FORMAL_DB}.data_file_resources WHERE project_id=518),
    (SELECT COUNT(1) FROM ${FORMAL_DB}.data_storage_reconciliation_batches WHERE project_id=518),
    (SELECT COUNT(1) FROM ${FORMAL_DB}.data_storage_reconciliation_executions WHERE project_id=518),
    (SELECT COUNT(1) FROM ${FORMAL_DB}.core_audit_logs WHERE action_code='core.auth.login'),
    (SELECT COALESCE(MAX(id),0) FROM ${FORMAL_DB}.core_audit_logs WHERE action_code='core.auth.login')
  ), 256);"
}

static_snapshot() {
  if [[ ! -d "${ROOT_DIR}/frontend/dist" ]]; then
    printf 'ABSENT'
    return
  fi
  find "${ROOT_DIR}/frontend/dist" -type f -print0 \
    | sort -z \
    | xargs -0 shasum -a 256 \
    | shasum -a 256 \
    | awk '{print $1}'
}

create_project() {
  local code="$1" name="$2" root_path="$3"
  local project_id
  project_id="$(candidate_exec "INSERT INTO core_projects
    (code,name,industry_type,status,asset_status,asset_source,created_by,updated_by)
    VALUES ('${code}','${name}','BUILDING','ACTIVE','ACTIVE','NAS_IMPORT',${ADMIN_ID},${ADMIN_ID});
    SELECT LAST_INSERT_ID();" | tail -n 1)"
  candidate_exec "
    INSERT INTO core_user_project_roles (user_id,project_id,role_id,created_by,updated_by)
    SELECT ${ADMIN_ID},${project_id},r.id,${ADMIN_ID},${ADMIN_ID}
    FROM core_roles r WHERE r.code='PROJECT_ADMIN'
    ON DUPLICATE KEY UPDATE role_id=VALUES(role_id),deleted=0;
    INSERT INTO data_asset_project_path_mappings
      (project_id,provider_code,nas_path,match_strategy,enabled,sort_order,remark,created_by,updated_by)
    VALUES (${project_id},'NAS','${root_path}','PREFIX',1,0,'M3Y-4 candidate fixture',${ADMIN_ID},${ADMIN_ID});
  " >/dev/null
  printf '%s' "${project_id}"
}

insert_file() {
  local project_id="$1" file_path="$2" file_name="$3" source_state="$4" size="$5" checksum_sql="$6"
  local file_id mapping_id path_digest source_mtime_millis stable_count content_state
  file_id="$(candidate_exec "INSERT INTO data_file_resources (
      asset_uuid,project_id,original_name,file_kind,mime_type,size_bytes,storage_uri,
      storage_provider,storage_key,logical_path,checksum,source_type,source_state,
      source_missing_count,last_verified_at,version_no,process_status,review_status,
      confidence_level,created_by,updated_by
    ) VALUES (
      UUID(),${project_id},'${file_name}','DOCUMENT','text/plain',${size},'nas://${file_path}',
      'NAS','${file_path}','${file_name}',${checksum_sql},'NAS_SCAN','${source_state}',
      0,CURRENT_TIMESTAMP,'V1','PROCESSED','APPROVED','HIGH',${ADMIN_ID},${ADMIN_ID}
    ); SELECT LAST_INSERT_ID();" | tail -n 1)"
  mapping_id="$(candidate_exec "SELECT id
    FROM data_asset_project_path_mappings
    WHERE project_id=${project_id} AND enabled=1 AND deleted=0
    ORDER BY CHAR_LENGTH(nas_path) DESC,id LIMIT 1;")"
  path_digest="$(printf '%s' "${file_path}" | shasum -a 256 | awk '{print $1}')"
  source_mtime_millis="0"
  if [[ -f "${file_path}" ]]; then
    source_mtime_millis="$(PATH_VALUE="${file_path}" python3 - <<'PY'
import os

print(int(os.stat(os.environ["PATH_VALUE"]).st_mtime * 1000))
PY
)"
  fi
  stable_count="1"
  content_state="AWAITING_STABILITY"
  if [[ "${source_state}" != "SOURCE_ACTIVE" ]]; then
    stable_count="0"
    content_state="SOURCE_BLOCKED"
  fi
  candidate_exec "INSERT INTO data_file_source_bindings (
      file_id,asset_uuid,project_id,mapping_id,source_provider,source_locator,
      source_path_digest,size_bytes,source_mtime_millis,checksum,source_state,
      authority_mode,content_state,stable_observation_count,first_seen_at,last_seen_at,
      missing_count,created_by,updated_by
    )
    SELECT f.id,f.asset_uuid,f.project_id,${mapping_id},'NAS','${file_path}',
      '${path_digest}',${size},${source_mtime_millis},${checksum_sql},'${source_state}',
      'NAS_SOURCE','${content_state}',${stable_count},CURRENT_TIMESTAMP,CURRENT_TIMESTAMP,
      0,${ADMIN_ID},${ADMIN_ID}
    FROM data_file_resources f WHERE f.id=${file_id};" >/dev/null
  printf '%s' "${file_id}"
}

run_scan() {
  run_scan_with_recursive "$1" "$2" "$3" "$4" true
}

run_scan_with_recursive() {
  local project_id="$1" project_code="$2" root_path="$3" root_code="$4"
  local recursive="${5:-true}"
  local create_response scan_id run_response
  create_response="$(api_post '/api/data-steward/assets/nas-scans' \
    "{\"rootCode\":\"${root_code}\",\"rootPath\":\"${root_path}\",\"projectId\":${project_id},\"projectCode\":\"${project_code}\",\"recursive\":${recursive},\"extensions\":[\".txt\"],\"skipLowValueDirectories\":false}")"
  assert_ok "${create_response}"
  scan_id="$(json_value "${create_response}" "data['id']")"
  run_response="$(api_post "/api/data-steward/assets/nas-scans/${scan_id}:run" '{}')"
  assert_ok "${run_response}"
  [[ "$(json_value "${run_response}" "data['status']")" == "SUCCEEDED" ]]
  printf '%s' "${scan_id}"
}

insert_observation() {
  local file_id="$1" project_id="$2" scan_id="$3" size="$4" stable="$5"
  candidate_exec "INSERT INTO data_objectification_scan_observations (
      file_id,project_id,scan_task_id,observed_size_bytes,observed_mtime_millis,
      readable,stable,complete_mapping_scan,source_state_gate_applied,observed_at
    ) VALUES (${file_id},${project_id},${scan_id},${size},0,1,${stable},1,1,CURRENT_TIMESTAMP)
    ON DUPLICATE KEY UPDATE scan_task_id=VALUES(scan_task_id),observed_size_bytes=VALUES(observed_size_bytes),
      readable=VALUES(readable),stable=VALUES(stable),complete_mapping_scan=1,
      source_state_gate_applied=1,observed_at=CURRENT_TIMESTAMP;" >/dev/null
}

wait_project_objectified() {
  local project_id="$1" expected="$2"
  for _ in {1..240}; do
    local count
    count="$(candidate_exec "SELECT COUNT(1) FROM data_file_object_versions v
      JOIN data_file_resources f ON f.id=v.file_id
      WHERE f.project_id=${project_id} AND f.deleted=0 AND v.deleted=0 AND v.active=1
        AND v.storage_state='OBJECT_STORED';")"
    [[ "${count}" -ge "${expected}" ]] && return 0
    sleep 1
  done
  return 1
}

FORMAL_RUNTIME_BEFORE="$(formal_runtime_now)"
FORMAL_DB_BEFORE="$(formal_db_now)"
STATIC_SNAPSHOT_BEFORE="$(static_snapshot)"

printf 'M3Y-4 isolated autopilot enqueue and coverage closure smoke\n'
cd "${ROOT_DIR}"

[[ "$(git branch --show-current)" == "main" ]] && pass "current branch is main" || fail "current branch is not main"

JAR_ENTRY_LIST="$(unzip -Z1 "${APP_JAR}")"
if grep -Fxq 'BOOT-INF/classes/db/migration/V51__m3y4_auto_enqueue_autopilot.sql' <<<"${JAR_ENTRY_LIST}" \
  && [[ "$(candidate_exec "SELECT COUNT(1) FROM flyway_schema_history WHERE version='51' AND success=1;")" == "1" ]] \
  && [[ "$(candidate_exec "SELECT COUNT(1) FROM information_schema.tables WHERE table_schema=DATABASE() AND table_name IN ('data_objectification_autopilot','data_objectification_scan_observations');")" == "2" ]] \
  && [[ "$(candidate_exec "SELECT COUNT(1) FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='data_objectification_jobs' AND column_name='autopilot_managed';")" == "1" ]] \
  && [[ "$(candidate_exec "SELECT COUNT(1) FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='data_asset_project_path_mappings' AND column_name IN ('last_patrol_attempt_at','last_patrol_completed_at');")" == "2" ]] \
  && [[ "$(candidate_exec "SELECT COUNT(1) FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='data_objectification_scan_observations' AND column_name IN ('complete_mapping_scan','source_state_gate_applied');")" == "2" ]]; then
  pass "V51 is packaged and applied only to the isolated candidate schema"
else
  fail "V51 package or isolated migration validation failed"
fi

if ! rg -n 'readAllBytes\s*\(' \
  backend/delivery-data-steward/src/main/java/com/zhuoyu/delivery/datasteward/storage/StorageService.java \
  backend/delivery-data-steward/src/main/java/com/zhuoyu/delivery/datasteward/storage/StorageMigrationApplicationService.java >/dev/null \
  && rg -n 'MAX_FILE_SIZE_BYTES\s*=\s*16L\s*\*\s*1024L\s*\*\s*1024L\s*\*\s*1024L' \
    backend/delivery-data-steward/src/main/java/com/zhuoyu/delivery/datasteward/storage/StorageObjectificationQueueCapacityPolicy.java >/dev/null \
  && rg -n 'StorageObjectificationQueueCapacityPolicy\.MAX_FILE_SIZE_BYTES' \
    backend/delivery-data-steward/src/main/java/com/zhuoyu/delivery/datasteward/storage/StorageMigrationApplicationService.java >/dev/null \
  && rg -n '\.stream\(inputStream,\s*objectSize,\s*partSizeFor\(objectSize\)\)' \
    backend/delivery-data-steward/src/main/java/com/zhuoyu/delivery/datasteward/storage/StorageMultipartUploadPolicy.java >/dev/null; then
  pass "M3Y queue streaming multipart path and bounded 16 GiB object-size limit remain intact"
else
  fail "streaming multipart path or bounded object-size limit regressed"
fi

HOST_LAN_IP="${M3Y4_LAN_IP:-$(ipconfig getifaddr en0 2>/dev/null || true)}"
if [[ -z "${HOST_LAN_IP}" ]]; then
  DEFAULT_IFACE="$(route -n get default 2>/dev/null | awk '/interface:/{print $2; exit}')"
  HOST_LAN_IP="$(ipconfig getifaddr "${DEFAULT_IFACE}" 2>/dev/null || true)"
fi
[[ -n "${HOST_LAN_IP}" ]] || { fail "cannot determine LAN address for isolated NAS_SIDE_MINIO"; exit 1; }
MINIO_PORT="$(python3 - <<'PY'
import socket
with socket.socket() as sock:
    sock.bind(("", 0))
    print(sock.getsockname()[1])
PY
)"
MINIO_ACCESS_KEY="m3y4candidate"
MINIO_SECRET_KEY="m3y4-candidate-${RUN_ID}"
MINIO_ENV_FILE="${TMP_DIR}/minio.env"
WORKER_PROPERTIES="${TMP_DIR}/candidate-worker.properties"
WORKER_LAUNCHER="${TMP_DIR}/start-worker-candidate.sh"
printf '%s\n' \
  'DELIVERY_MINIO_ENABLED=true' \
  "DELIVERY_MINIO_ENDPOINT=http://${HOST_LAN_IP}:${MINIO_PORT}" \
  "DELIVERY_MINIO_ACCESS_KEY=${MINIO_ACCESS_KEY}" \
  "DELIVERY_MINIO_SECRET_KEY=${MINIO_SECRET_KEY}" \
  'DELIVERY_MINIO_DEFAULT_BUCKET=m3y4-candidate-smoke' >"${MINIO_ENV_FILE}"
chmod 600 "${MINIO_ENV_FILE}"
docker run -d --name "${MINIO_CONTAINER}" -p "${MINIO_PORT}:9000" \
  -e MINIO_ROOT_USER="${MINIO_ACCESS_KEY}" -e MINIO_ROOT_PASSWORD="${MINIO_SECRET_KEY}" \
  "${MINIO_IMAGE}" server /data --address :9000 >/dev/null
MINIO_STARTED=true
wait_minio_ready

# The formal snapshot may have Autopilot running. Pause only the isolated copy so
# patrol fixtures cannot enqueue a large job ahead of the focused queue smoke.
candidate_exec "UPDATE data_objectification_autopilot
  SET autopilot_status='PAUSED', scheduler_lease_owner=NULL, scheduler_lease_until=NULL
  WHERE id=1;
  UPDATE data_objectification_jobs
  SET job_status='PAUSED', worker_lease_owner=NULL, worker_lease_until=NULL
  WHERE autopilot_managed=1 AND job_status IN ('QUEUED','RUNNING');" >/dev/null

ADMIN_ID="$(candidate_exec "SELECT id FROM core_users WHERE username='${ADMIN_USER}' AND deleted=0 LIMIT 1;")"
candidate_exec "UPDATE data_asset_project_path_mappings SET enabled=0 WHERE deleted=0;" >/dev/null
mkdir -p "${SOURCE_DIR}/fair-one" "${SOURCE_DIR}/fair-two" "${SOURCE_DIR}/fair-three"
FAIR_PROJECT_ONE="$(create_project "71$(date +%H%M%S)01" '巡检公平轮转甲' "${SOURCE_DIR}/fair-one")"
FAIR_PROJECT_TWO="$(create_project "71$(date +%H%M%S)02" '巡检公平轮转乙' "${SOURCE_DIR}/fair-two")"
FAIR_PROJECT_THREE="$(create_project "71$(date +%H%M%S)03" '巡检公平轮转丙' "${SOURCE_DIR}/fair-three")"
FAIR_PROJECT_IDS="${FAIR_PROJECT_ONE},${FAIR_PROJECT_TWO},${FAIR_PROJECT_THREE}"

cp "${ORIGINAL_PROPERTIES}" "${WORKER_PROPERTIES}"
if rg -q '^spring.main.lazy-initialization=' "${WORKER_PROPERTIES}"; then
  sed -i.bak 's/^spring.main.lazy-initialization=.*/spring.main.lazy-initialization=false/' "${WORKER_PROPERTIES}"
  rm -f "${WORKER_PROPERTIES}.bak"
else
  printf 'spring.main.lazy-initialization=false\n' >>"${WORKER_PROPERTIES}"
fi
printf '%s\n' \
  'delivery.asset.nas-scan-patrol.enabled=true' \
  'delivery.asset.nas-scan-patrol.initial-delay-ms=1000' \
  'delivery.asset.nas-scan-patrol.interval-ms=1000' \
  'delivery.asset.nas-scan-patrol.max-mappings-per-run=1' \
  'delivery.storage.objectification.minimum-free-bytes=1048576' \
  'delivery.storage.objectification.minimum-free-ratio=0.001' >>"${WORKER_PROPERTIES}"
awk -v env_file="${MINIO_ENV_FILE}" -v old_properties="${ORIGINAL_PROPERTIES}" -v new_properties="${WORKER_PROPERTIES}" '
  NR == 1 { print; printf "export DELIVERY_LOCAL_MINIO_ENV_FILE=\"%s\"\n", env_file; next }
  { gsub(old_properties, new_properties); print }
' "${ORIGINAL_LAUNCHER}" >"${WORKER_LAUNCHER}"
chmod 700 "${WORKER_LAUNCHER}"
screen -S "${ORIGINAL_CANDIDATE_SCREEN}" -X quit >/dev/null 2>&1 || true
stop_pid "${CANDIDATE_PID}"
screen -dmS "${WORKER_SCREEN}" "${WORKER_LAUNCHER}"
CANDIDATE_TEMP_MODE=true
wait_health || { fail "candidate failed to restart with isolated MinIO"; exit 1; }
replace_candidate_pid "$(listener_pid "${CANDIDATE_PORT}")"
pass "candidate ${CANDIDATE_PORT} uses the isolated schema, restricted account and one-time MinIO"

TOKEN="$(login "${ADMIN_USER}" "${ADMIN_PASSWORD}")"
FAIR_EXPECTED_SET="$(tr ',' '\n' <<<"${FAIR_PROJECT_IDS}" | sort -n | paste -sd, -)"
FAIR_SCAN_COUNT="0"
FAIR_SCAN_SEQUENCE=""
FAIR_ACTUAL_SET=""
FAIR_MAPPING_MARKS="0:0"
for _ in {1..60}; do
  FAIR_SCAN_COUNT="$(candidate_exec "SELECT COUNT(DISTINCT project_id)
    FROM data_asset_scan_tasks
    WHERE deleted=0 AND project_id IN (${FAIR_PROJECT_IDS})
      AND root_code LIKE 'HOURLY_PATROL_%' AND status='SUCCEEDED';")"
  FAIR_SCAN_SEQUENCE="$(candidate_exec "SELECT GROUP_CONCAT(project_id ORDER BY id SEPARATOR ',')
    FROM (SELECT id,project_id FROM data_asset_scan_tasks
      WHERE deleted=0 AND project_id IN (${FAIR_PROJECT_IDS})
        AND root_code LIKE 'HOURLY_PATROL_%'
      ORDER BY id LIMIT 3) patrol_sequence;")"
  FAIR_ACTUAL_SET="$(tr ',' '\n' <<<"${FAIR_SCAN_SEQUENCE}" | sed '/^$/d' | sort -n | paste -sd, -)"
  FAIR_MAPPING_MARKS="$(candidate_exec "SELECT CONCAT(
      SUM(last_patrol_attempt_at IS NOT NULL),':',SUM(last_patrol_completed_at IS NOT NULL))
    FROM data_asset_project_path_mappings WHERE project_id IN (${FAIR_PROJECT_IDS}) AND deleted=0;")"
  if [[ "${FAIR_SCAN_COUNT}" == "3" \
    && "${FAIR_ACTUAL_SET}" == "${FAIR_EXPECTED_SET}" \
    && "${FAIR_MAPPING_MARKS}" == "3:3" ]]; then
    break
  fi
  sleep 1
done
if [[ "${FAIR_SCAN_COUNT:-0}" == "3" \
  && "${FAIR_ACTUAL_SET}" == "${FAIR_EXPECTED_SET}" \
  && "${FAIR_MAPPING_MARKS}" == "3:3" ]]; then
  pass "max-mappings-per-run=1 rotates three enabled mappings without starvation"
else
  printf '  fairness diagnostics: expected_set=%s actual_first_three_set=%s succeeded_projects=%s mapping_marks=%s\n' \
    "${FAIR_EXPECTED_SET}" "${FAIR_ACTUAL_SET}" "${FAIR_SCAN_COUNT:-0}" "${FAIR_MAPPING_MARKS}"
  fail "hourly patrol did not rotate fairly across three mappings"
  exit 1
fi
printf 'delivery.asset.nas-scan-patrol.enabled=false\n' >>"${WORKER_PROPERTIES}"
screen -S "${WORKER_SCREEN}" -X quit >/dev/null 2>&1 || true
stop_pid "${CANDIDATE_PID}"
screen -dmS "${WORKER_SCREEN}" "${WORKER_LAUNCHER}"
wait_health || { fail "candidate failed to restart after patrol fairness verification"; exit 1; }
replace_candidate_pid "$(listener_pid "${CANDIDATE_PORT}")"
TOKEN="$(login "${ADMIN_USER}" "${ADMIN_PASSWORD}")"
pass "patrol scheduler is disabled after the isolated fairness scenario"
candidate_exec "UPDATE data_asset_project_path_mappings SET enabled=0
  WHERE project_id IN (${FAIR_PROJECT_IDS});
  UPDATE core_projects SET status='ARCHIVED',asset_status='ARCHIVED'
  WHERE id IN (${FAIR_PROJECT_IDS});" >/dev/null

mkdir -p "${SOURCE_DIR}/queue-regression"
QUEUE_NAS_ROOT="${SOURCE_DIR}/queue-regression"
QUEUE_PROJECT_CODE="72$(date +%H%M%S)00"
QUEUE_PROJECT="$(create_project "${QUEUE_PROJECT_CODE}" '队列隔离回归项目' "${QUEUE_NAS_ROOT}")"
QUEUE_FILE_IDS=()
for index in {1..3}; do
  queue_name="queue-${index}.txt"
  printf 'M3Y-4 isolated queue regression %s\n' "${index}" >"${SOURCE_DIR}/queue-regression/${queue_name}"
  queue_checksum="$(shasum -a 256 "${SOURCE_DIR}/queue-regression/${queue_name}" | awk '{print $1}')"
  queue_file_id="$(insert_file "${QUEUE_PROJECT}" "${QUEUE_NAS_ROOT}/${queue_name}" "${queue_name}" SOURCE_ACTIVE \
    "$(stat -f %z "${SOURCE_DIR}/queue-regression/${queue_name}")" "'${queue_checksum}'")"
  QUEUE_FILE_IDS+=("${queue_file_id}")
done
run_scan "${QUEUE_PROJECT}" "${QUEUE_PROJECT_CODE}" "${QUEUE_NAS_ROOT}" \
  "M3Y4_QUEUE_STABLE_${RUN_ID}" >/dev/null
if [[ "$(candidate_exec "SELECT COUNT(1)
  FROM data_file_source_bindings
  WHERE file_id IN ($(IFS=,; printf '%s' "${QUEUE_FILE_IDS[*]}"))
    AND deleted=0
    AND source_state='SOURCE_ACTIVE'
    AND content_state='NEW_CONTENT_READY'
    AND stable_observation_count>=2
    AND checksum REGEXP '^[0-9a-fA-F]{64}$';")" != "3" ]]; then
  fail "queue regression fixtures did not reach the V60 stable source gate"
  exit 1
fi
QUEUE_FILE_IDS_CSV="$(IFS=,; printf '%s' "${QUEUE_FILE_IDS[*]}")"

if M3XQ_OUTPUT="$(BASE_URL="${BASE_URL}" INT_BE1_STATE_DIR="${STATE_DIR}" \
  M3XQ_CANDIDATE_SAMPLE_FILE_IDS="${QUEUE_FILE_IDS_CSV}" \
  bash "${SCRIPT_DIR}/check-m3xq-objectification-background-queue.sh" 2>&1)"; then
  printf '%s\n' "${M3XQ_OUTPUT}"
  if grep -q '^PASS=43 FAIL=0$' <<<"${M3XQ_OUTPUT}"; then
    pass "M3X-Q background queue regression is 43/0 on the one-time MinIO"
  else
    fail "M3X-Q output did not match 43/0"
  fi
else
  printf '%s\n' "${M3XQ_OUTPUT}" >&2
  fail "M3X-Q background queue regression failed"
  exit 1
fi

if M3G8_OUTPUT="$(BASE_URL="${BASE_URL}" INT_BE1_STATE_DIR="${STATE_DIR}" \
  PROJECT_ID="${QUEUE_PROJECT}" \
  M3G8_CANDIDATE_OBJECT_FILE_ID="${QUEUE_FILE_IDS[0]}" \
  bash "${SCRIPT_DIR}/check-m3g8-object-first-read-fallback.sh" 2>&1)"; then
  printf '%s\n' "${M3G8_OUTPUT}"
  if grep -q 'M3G-8 smoke finished: PASS=7 FAIL=0' <<<"${M3G8_OUTPUT}"; then
    pass "M3G-8 object-first read regression is 7/0 on the one-time MinIO"
  else
    fail "M3G-8 output did not match 7/0"
  fi
else
  printf '%s\n' "${M3G8_OUTPUT}" >&2
  fail "M3G-8 object-first read regression failed"
  exit 1
fi

REGULAR_USER="m3y4.viewer.${RUN_ID}"
REGULAR_PASSWORD="M3Y4Viewer@123"
candidate_exec "INSERT INTO core_users (username,password_hash,display_name,status)
  VALUES ('${REGULAR_USER}','{noop}${REGULAR_PASSWORD}','M3Y4 viewer','ACTIVE');" >/dev/null
REGULAR_TOKEN="$(login "${REGULAR_USER}" "${REGULAR_PASSWORD}")"
for spec in \
  "GET|/api/data-steward/storage-objectification-autopilot/status|" \
  "POST|/api/data-steward/storage-objectification-autopilot:start|{\"confirmed\":true}" \
  "POST|/api/data-steward/storage-objectification-autopilot:pause|{\"confirmed\":true}" \
  "POST|/api/data-steward/storage-objectification-autopilot:resume|{\"confirmed\":true}"; do
  IFS='|' read -r method path body <<<"${spec}"
  if [[ "${method}" == "GET" ]]; then
    RESPONSE="$(api_get_as "${REGULAR_TOKEN}" "${path}" || true)"
  else
    RESPONSE="$(api_post_as "${REGULAR_TOKEN}" "${path}" "${body}" || true)"
  fi
  [[ "$(json_value "${RESPONSE}" "payload.get('code')")" == "STORAGE_OBJECTIFICATION_QUEUE_FORBIDDEN" ]] \
    || { fail "ordinary user was not rejected by ${path}"; exit 1; }
  assert_safe "ordinary permission denial" "${RESPONSE}"
done
pass "ordinary user status/start/pause/resume are all fail-closed 403"

UNCONFIRMED="$(api_post '/api/data-steward/storage-objectification-autopilot:start' '{}' || true)"
if [[ "$(json_value "${UNCONFIRMED}" "payload.get('code')")" == "STORAGE_OBJECTIFICATION_AUTOPILOT_CONFIRM_REQUIRED" ]]; then
  pass "autopilot write APIs require confirmed=true"
else
  fail "autopilot accepted an unconfirmed write"
fi

# The retained formal snapshot can contain unrelated NAS_ONLY candidates while
# the real Autopilot is running. Exclude only those pre-existing candidate rows
# inside this disposable schema before the focused M3Y-4 scenarios are created.
candidate_exec "UPDATE data_objectification_job_items item
  JOIN data_objectification_jobs job ON job.id=item.job_id
  SET item.item_status='SKIPPED',
      item.failure_reason='ISOLATED_FIXTURE_RESET',
      item.completed_at=COALESCE(item.completed_at,CURRENT_TIMESTAMP),
      item.updated_at=CURRENT_TIMESTAMP
  WHERE job.autopilot_managed=1 AND item.item_status IN ('PENDING','RUNNING');
  UPDATE data_objectification_jobs
  SET job_status='CANCELED',
      terminal_reason='ISOLATED_FIXTURE_RESET',
      worker_lease_owner=NULL,
      worker_lease_until=NULL,
      finished_at=COALESCE(finished_at,CURRENT_TIMESTAMP),
      updated_at=CURRENT_TIMESTAMP
  WHERE autopilot_managed=1 AND job_status IN ('QUEUED','RUNNING','PAUSED');
  UPDATE data_objectification_autopilot
  SET scheduler_lease_owner=NULL,
      scheduler_lease_until=NULL,
      last_created_job_id=NULL,
      last_project_id=NULL
  WHERE id=1;" >/dev/null
candidate_exec "UPDATE data_file_resources f
  LEFT JOIN data_file_object_versions v
    ON v.file_id=f.id AND v.active=1 AND v.deleted=0 AND v.storage_state='OBJECT_STORED'
  SET f.source_state='SOURCE_RETIRED'
  WHERE f.deleted=0 AND v.id IS NULL AND f.source_state='SOURCE_ACTIVE';" >/dev/null

mkdir -p "${SOURCE_DIR}/a" "${SOURCE_DIR}/b" "${SOURCE_DIR}/c" \
  "${SOURCE_DIR}/blocked" "${SOURCE_DIR}/evidence-recovery"
PROJECT_CODE_A="73$(date +%H%M%S)01"
PROJECT_CODE_B="73$(date +%H%M%S)02"
PROJECT_CODE_C="73$(date +%H%M%S)03"
PROJECT_CODE_D="73$(date +%H%M%S)04"
PROJECT_CODE_E="73$(date +%H%M%S)05"
PROJECT_A="$(create_project "${PROJECT_CODE_A}" '自动对象化甲项目' "${SOURCE_DIR}/a")"
PROJECT_B="$(create_project "${PROJECT_CODE_B}" '自动对象化乙项目' "${SOURCE_DIR}/b")"
PROJECT_C="$(create_project "${PROJECT_CODE_C}" '自动对象化熔断项目' "${SOURCE_DIR}/c")"
PROJECT_D="$(create_project "${PROJECT_CODE_D}" '自动对象化治理项目' "${SOURCE_DIR}/blocked")"
PROJECT_E="$(create_project "${PROJECT_CODE_E}" '扫描证据恢复项目' "${SOURCE_DIR}/evidence-recovery")"

A_FILE_IDS=()
for index in {1..8}; do
  file_name="a-${index}.txt"
  printf 'M3Y-4 project A file %s\n' "${index}" >"${SOURCE_DIR}/a/${file_name}"
  checksum="$(shasum -a 256 "${SOURCE_DIR}/a/${file_name}" | awk '{print $1}')"
  A_FILE_IDS+=("$(insert_file "${PROJECT_A}" "${SOURCE_DIR}/a/${file_name}" "${file_name}" SOURCE_ACTIVE \
    "$(stat -f %z "${SOURCE_DIR}/a/${file_name}")" "'${checksum}'")")
done
printf 'M3Y-4 project B file\n' >"${SOURCE_DIR}/b/b-1.txt"
B_CHECKSUM="$(shasum -a 256 "${SOURCE_DIR}/b/b-1.txt" | awk '{print $1}')"
B_FILE_ID="$(insert_file "${PROJECT_B}" "${SOURCE_DIR}/b/b-1.txt" 'b-1.txt' SOURCE_ACTIVE \
  "$(stat -f %z "${SOURCE_DIR}/b/b-1.txt")" "'${B_CHECKSUM}'")"
printf 'M3Y-4 circuit file\n' >"${SOURCE_DIR}/c/c-1.txt"
C_CHECKSUM="$(shasum -a 256 "${SOURCE_DIR}/c/c-1.txt" | awk '{print $1}')"
C_FILE_ID="$(insert_file "${PROJECT_C}" "${SOURCE_DIR}/c/c-1.txt" 'c-1.txt' SOURCE_ACTIVE \
  "$(stat -f %z "${SOURCE_DIR}/c/c-1.txt")" "'${C_CHECKSUM}'")"

printf 'M3Y-4 evidence recovery file\n' >"${SOURCE_DIR}/evidence-recovery/recovery.txt"
E_CHECKSUM="$(shasum -a 256 "${SOURCE_DIR}/evidence-recovery/recovery.txt" | awk '{print $1}')"
E_FILE_ID="$(insert_file "${PROJECT_E}" "${SOURCE_DIR}/evidence-recovery/recovery.txt" \
  'recovery.txt' SOURCE_ACTIVE "$(stat -f %z "${SOURCE_DIR}/evidence-recovery/recovery.txt")" \
  "'${E_CHECKSUM}'")"

INCOMPLETE_SCAN_E="$(run_scan_with_recursive "${PROJECT_E}" "${PROJECT_CODE_E}" \
  "${SOURCE_DIR}/evidence-recovery" "M3Y4_E_INCOMPLETE_${RUN_ID}" false)"
INCOMPLETE_STATUS="$(api_get '/api/data-steward/storage-objectification-autopilot/status')"
assert_ok "${INCOMPLETE_STATUS}"
assert_safe "incomplete scan evidence status" "${INCOMPLETE_STATUS}"
INCOMPLETE_ELIGIBLE="$(json_value "${INCOMPLETE_STATUS}" \
  "sum(int(p['eligibleCandidateFiles']) for p in data['projects'] if p['projectId'] == ${PROJECT_E})")"
INCOMPLETE_FLAGS="$(candidate_exec "SELECT CONCAT(complete_mapping_scan,':',source_state_gate_applied)
  FROM data_objectification_scan_observations WHERE file_id=${E_FILE_ID};")"
INCOMPLETE_JOB_BASE="$(candidate_exec "SELECT COUNT(1) FROM data_objectification_jobs WHERE autopilot_managed=1;")"
INCOMPLETE_START="$(api_post '/api/data-steward/storage-objectification-autopilot:start' '{"confirmed":true}')"
assert_ok "${INCOMPLETE_START}"
INCOMPLETE_TICK="$(api_post '/api/data-steward/storage-objectification-autopilot:tick' '{"confirmed":true}')"
assert_ok "${INCOMPLETE_TICK}"
if [[ "${INCOMPLETE_ELIGIBLE}" == "0" && "${INCOMPLETE_FLAGS}" == "0:0" \
  && "$(candidate_exec "SELECT COUNT(1) FROM data_objectification_jobs WHERE autopilot_managed=1;")" == "${INCOMPLETE_JOB_BASE}" ]]; then
  pass "non-recursive scan observations stay blocked even after admin start and tick"
else
  fail "incomplete scan evidence bypassed the autopilot candidate gate"
  exit 1
fi

api_post '/api/data-steward/storage-objectification-autopilot:pause' '{"confirmed":true}' >/dev/null
COMPLETE_SCAN_E="$(run_scan "${PROJECT_E}" "${PROJECT_CODE_E}" \
  "${SOURCE_DIR}/evidence-recovery" "M3Y4_E_COMPLETE_${RUN_ID}")"
RECOVERED_STATUS="$(api_get '/api/data-steward/storage-objectification-autopilot/status')"
assert_ok "${RECOVERED_STATUS}"
assert_safe "complete scan evidence status" "${RECOVERED_STATUS}"
RECOVERED_ELIGIBLE="$(json_value "${RECOVERED_STATUS}" \
  "sum(int(p['eligibleCandidateFiles']) for p in data['projects'] if p['projectId'] == ${PROJECT_E})")"
RECOVERED_FLAGS="$(candidate_exec "SELECT CONCAT(complete_mapping_scan,':',source_state_gate_applied)
  FROM data_objectification_scan_observations WHERE file_id=${E_FILE_ID} AND scan_task_id=${COMPLETE_SCAN_E};")"
if [[ "${RECOVERED_ELIGIBLE}" == "1" && "${RECOVERED_FLAGS}" == "1:1" \
  && "$(candidate_exec "SELECT COUNT(1) FROM data_objectification_jobs WHERE autopilot_managed=1;")" == "${INCOMPLETE_JOB_BASE}" ]]; then
  pass "complete successful rescan restores the candidate while paused without creating a job"
else
  fail "complete successful rescan did not restore guarded evidence"
  exit 1
fi

RECOVERY_RESUME="$(api_post '/api/data-steward/storage-objectification-autopilot:resume' '{"confirmed":true}')"
assert_ok "${RECOVERY_RESUME}"
RECOVERY_TICK="$(api_post '/api/data-steward/storage-objectification-autopilot:tick' '{"confirmed":true}')"
assert_ok "${RECOVERY_TICK}"
if wait_project_objectified "${PROJECT_E}" 1; then
  pass "restored evidence becomes eligible and is enqueued under normal autopilot controls"
else
  fail "restored evidence was not processed by autopilot"
  exit 1
fi
api_post '/api/data-steward/storage-objectification-autopilot:pause' '{"confirmed":true}' >/dev/null

TOKEN="$(login "${ADMIN_USER}" "${ADMIN_PASSWORD}")"
STATUS_BEFORE_SCAN="$(api_get '/api/data-steward/storage-objectification-autopilot/status')"
assert_ok "${STATUS_BEFORE_SCAN}"
assert_safe "autopilot before scan" "${STATUS_BEFORE_SCAN}"
BEFORE_CANDIDATES="$(json_value "${STATUS_BEFORE_SCAN}" "int(data['eligibleCandidateCount'])")"

NAS_STAT_BEFORE="$(find "${SOURCE_DIR}" -type f -exec stat -f '%N|%z|%m' {} \; | sort | shasum -a 256 | awk '{print $1}')"
SCAN_A="$(run_scan "${PROJECT_A}" "${PROJECT_CODE_A}" "${SOURCE_DIR}/a" "M3Y4_A_${RUN_ID}")"
SCAN_B="$(run_scan "${PROJECT_B}" "${PROJECT_CODE_B}" "${SOURCE_DIR}/b" "M3Y4_B_${RUN_ID}")"
SCAN_C="$(run_scan "${PROJECT_C}" "${PROJECT_CODE_C}" "${SOURCE_DIR}/c" "M3Y4_C_${RUN_ID}")"
candidate_exec "INSERT INTO data_asset_project_path_mappings
    (project_id,provider_code,nas_path,match_strategy,enabled,sort_order,remark,created_by,updated_by)
  VALUES (${PROJECT_A},'NAS','${SOURCE_DIR}/unreachable-sibling','PREFIX',1,99,
    'M3Y 24h regression stale sibling mapping',${ADMIN_ID},${ADMIN_ID});" >/dev/null
STATUS_AFTER_SCAN="$(api_get '/api/data-steward/storage-objectification-autopilot/status')"
assert_ok "${STATUS_AFTER_SCAN}"
assert_safe "autopilot after scan" "${STATUS_AFTER_SCAN}"
AFTER_CANDIDATES="$(json_value "${STATUS_AFTER_SCAN}" "int(data['eligibleCandidateCount'])")"
PROJECT_A_RUNTIME_STATUS="$(json_value "${STATUS_AFTER_SCAN}" \
  "[p['status'] for p in data['projects'] if p['projectId'] == ${PROJECT_A}][0]")"
if [[ "${AFTER_CANDIDATES}" -gt "${BEFORE_CANDIDATES}" ]] \
  && [[ "${PROJECT_A_RUNTIME_STATUS}" == "READY" ]] \
  && [[ "$(candidate_exec "SELECT COUNT(1) FROM data_objectification_scan_observations WHERE project_id IN (${PROJECT_A},${PROJECT_B},${PROJECT_C}) AND readable=1 AND stable=1;")" == "10" ]]; then
  pass "stable readable files stay executable even when a sibling mapping is stale"
else
  fail "a stale sibling mapping incorrectly blocked healthy file-level candidates"
fi

# A terminal failure-pool file must remain blocked while healthy files continue.
A_FAILED_ID="$(insert_file "${PROJECT_A}" "${SOURCE_DIR}/a/missing-governance.txt" 'missing-governance.txt' SOURCE_ACTIVE 16 NULL)"
FAILURE_JOB="$(candidate_exec "INSERT INTO data_objectification_jobs (
    job_code,job_name,scope_type,project_ids_json,job_status,target_provider,total_files,
    processed_files,failed_files,total_bytes,max_files_per_tick,max_bytes_per_tick,
    max_file_size_bytes,continue_on_failure,autopilot_managed,circuit_state,max_total_files,
    max_total_bytes,created_by,updated_by,finished_at
  ) VALUES ('M3Y4-FAIL-${RUN_ID}','M3Y4 failure pool','PROJECT_CONTINUOUS','[${PROJECT_A}]',
    'COMPLETED_WITH_FAILURES','MINIO',1,1,1,16,5,209715200,2147483648,1,1,'CLOSED',200,4294967296,
    ${ADMIN_ID},${ADMIN_ID},CURRENT_TIMESTAMP); SELECT LAST_INSERT_ID();" | tail -n 1)"
candidate_exec "INSERT INTO data_objectification_job_items (
    job_id,project_id,file_id,item_status,failure_reason,failure_code,failure_category,
    retry_disposition,size_bytes,created_at,updated_at
  ) VALUES (${FAILURE_JOB},${PROJECT_A},${A_FAILED_ID},'FAILED','source unavailable',
    'ASSET_FILE_NOT_READABLE','SOURCE_UNREADABLE','GOVERNANCE_REQUIRED',16,CURRENT_TIMESTAMP,CURRENT_TIMESTAMP);" >/dev/null

# A circuit-open project remains blocked without preventing later projects.
CIRCUIT_JOB="$(candidate_exec "INSERT INTO data_objectification_jobs (
    job_code,job_name,scope_type,project_ids_json,job_status,target_provider,total_files,
    total_bytes,max_files_per_tick,max_bytes_per_tick,max_file_size_bytes,continue_on_failure,
    autopilot_managed,circuit_state,terminal_reason,max_total_files,max_total_bytes,
    created_by,updated_by,finished_at
  ) VALUES ('M3Y4-CIRCUIT-${RUN_ID}','M3Y4 circuit','PROJECT_CONTINUOUS','[${PROJECT_C}]',
    'CIRCUIT_OPEN','MINIO',1,$(stat -f %z "${SOURCE_DIR}/c/c-1.txt"),5,209715200,2147483648,1,
    1,'OPEN','M3Y4_CANDIDATE_CIRCUIT',200,4294967296,${ADMIN_ID},${ADMIN_ID},CURRENT_TIMESTAMP);
  SELECT LAST_INSERT_ID();" | tail -n 1)"

# Source-state, ambiguity and unstable evidence must not enqueue.
SCAN_D="$(candidate_exec "INSERT INTO data_asset_scan_tasks (
    root_code,root_path,project_id,project_code,\`recursive\`,status,cancel_requested,
    failed_count,scan_report_json,started_at,completed_at,created_by,updated_by
  ) VALUES ('M3Y4_D_${RUN_ID}','${SOURCE_DIR}/blocked',${PROJECT_D},'${PROJECT_CODE_D}',1,'SUCCEEDED',
    0,0,JSON_OBJECT('sourceStateGateApplied',true),CURRENT_TIMESTAMP,CURRENT_TIMESTAMP,
    ${ADMIN_ID},${ADMIN_ID}); SELECT LAST_INSERT_ID();" | tail -n 1)"
BLOCKED_IDS=()
for state in SOURCE_UNREADABLE SOURCE_MISSING_CONFIRMED SOURCE_RETIRED; do
  file_name="blocked-${state}.txt"
  file_id="$(insert_file "${PROJECT_D}" "${SOURCE_DIR}/blocked/${file_name}" "${file_name}" "${state}" 32 NULL)"
  BLOCKED_IDS+=("${file_id}")
  insert_observation "${file_id}" "${PROJECT_D}" "${SCAN_D}" 32 1
done
AMBIGUOUS_ID="$(insert_file "${PROJECT_D}" "${SOURCE_DIR}/blocked/ambiguous.txt" 'ambiguous.txt' SOURCE_ACTIVE 32 NULL)"
UNSTABLE_ID="$(insert_file "${PROJECT_D}" "${SOURCE_DIR}/blocked/unstable.txt" 'unstable.txt' SOURCE_ACTIVE 32 NULL)"
BLOCKED_IDS+=("${AMBIGUOUS_ID}" "${UNSTABLE_ID}")
insert_observation "${AMBIGUOUS_ID}" "${PROJECT_D}" "${SCAN_D}" 32 1
insert_observation "${UNSTABLE_ID}" "${PROJECT_D}" "${SCAN_D}" 32 0
AMBIGUITY_BATCH="$(candidate_exec "INSERT INTO data_storage_reconciliation_batches (
    project_id,scan_gate_version,evidence_hash,status,total_count,ambiguous_count,created_by,updated_by
  ) VALUES (${PROJECT_D},'M3Y4',REPEAT('a',64),'DRAFT',1,1,${ADMIN_ID},${ADMIN_ID});
  SELECT LAST_INSERT_ID();" | tail -n 1)"
AMBIGUOUS_UUID="$(candidate_exec "SELECT asset_uuid FROM data_file_resources WHERE id=${AMBIGUOUS_ID};")"
candidate_exec "INSERT INTO data_storage_reconciliation_items (
    batch_id,project_id,source_file_id,candidate_count,source_asset_uuid,source_file_name,
    source_size_bytes,source_path_hint,source_path_digest,match_status,review_status,
    source_state_before,evidence_hash,created_by,updated_by
  ) VALUES (${AMBIGUITY_BATCH},${PROJECT_D},${AMBIGUOUS_ID},2,'${AMBIGUOUS_UUID}','ambiguous.txt',
    32,'path_not_exposable',REPEAT('b',64),'AMBIGUOUS','PENDING','SOURCE_ACTIVE',REPEAT('c',64),
    ${ADMIN_ID},${ADMIN_ID});" >/dev/null

docker stop --time 1 "${MINIO_CONTAINER}" >/dev/null
JOB_BASE="$(candidate_exec "SELECT COUNT(1) FROM data_objectification_jobs WHERE autopilot_managed=1;")"
START_RESPONSE="$(api_post '/api/data-steward/storage-objectification-autopilot:start' '{"confirmed":true}')"
assert_ok "${START_RESPONSE}"
assert_safe "autopilot start unavailable" "${START_RESPONSE}"
if [[ "$(json_value "${START_RESPONSE}" "data['objectStoreReady'] is False and data['lastOutcomeCode'] == 'OBJECT_STORE_NOT_READY'")" == "true" ]] \
  && [[ "$(candidate_exec "SELECT COUNT(1) FROM data_objectification_jobs WHERE autopilot_managed=1;")" == "${JOB_BASE}" ]]; then
  pass "object-store outage reports blocked and creates no job"
else
  fail "object-store outage created or reported a false-success job"
fi

PAUSE_RESPONSE="$(api_post '/api/data-steward/storage-objectification-autopilot:pause' '{"confirmed":true}')"
assert_ok "${PAUSE_RESPONSE}"
docker start "${MINIO_CONTAINER}" >/dev/null
wait_minio_ready
PAUSED_TICK="$(api_post '/api/data-steward/storage-objectification-autopilot:tick' '{"confirmed":true}')"
assert_ok "${PAUSED_TICK}"
if [[ "$(json_value "${PAUSED_TICK}" "data['autopilotStatus'] == 'PAUSED' and data['lastOutcomeCode'] == 'AUTOPILOT_NOT_RUNNING'")" == "true" ]] \
  && [[ "$(candidate_exec "SELECT COUNT(1) FROM data_objectification_jobs WHERE autopilot_managed=1;")" == "${JOB_BASE}" ]]; then
  pass "paused autopilot updates status without creating a job"
else
  fail "paused autopilot unexpectedly created a job"
fi

RESUME_RESPONSE="$(api_post '/api/data-steward/storage-objectification-autopilot:resume' '{"confirmed":true}')"
assert_ok "${RESUME_RESPONSE}"
assert_safe "autopilot resume" "${RESUME_RESPONSE}"
PROJECT_A_AUTO_JOB="$(candidate_exec "SELECT id FROM data_objectification_jobs
  WHERE autopilot_managed=1 AND project_ids_json='[${PROJECT_A}]' AND id>${FAILURE_JOB}
  ORDER BY id LIMIT 1;")"
for _ in {1..30}; do
  [[ -n "${PROJECT_A_AUTO_JOB}" ]] && break
  sleep 1
  PROJECT_A_AUTO_JOB="$(candidate_exec "SELECT id FROM data_objectification_jobs
    WHERE autopilot_managed=1 AND project_ids_json='[${PROJECT_A}]' AND id>${FAILURE_JOB}
    ORDER BY id LIMIT 1;")"
done
PROJECT_A_AUTO_CONFIG=""
if [[ -n "${PROJECT_A_AUTO_JOB}" ]]; then
  PROJECT_A_AUTO_CONFIG="$(candidate_exec "SELECT CONCAT(scope_type,':',max_file_size_bytes,':',continue_on_failure)
    FROM data_objectification_jobs WHERE id=${PROJECT_A_AUTO_JOB};")"
fi
if [[ -n "${PROJECT_A_AUTO_JOB}" ]] \
  && [[ "${PROJECT_A_AUTO_CONFIG}" == "PROJECT_CONTINUOUS:${EXPECTED_AUTOPILOT_MAX_FILE_SIZE_BYTES}:1" ]]; then
  pass "first executable project receives a bounded continuous autopilot job"
else
  fail "autopilot first project chain mismatch (config=${PROJECT_A_AUTO_CONFIG:-missing})"
fi

DUPLICATE_TICK="$(api_post '/api/data-steward/storage-objectification-autopilot:tick' '{"confirmed":true}')"
assert_ok "${DUPLICATE_TICK}"
sleep 1
if [[ "$(candidate_exec "SELECT COUNT(1) FROM data_objectification_jobs
  WHERE autopilot_managed=1 AND project_ids_json='[${PROJECT_A}]' AND id>${FAILURE_JOB};")" == "1" ]]; then
  pass "duplicate tick is idempotent and creates no duplicate active project job"
else
  fail "duplicate tick created a duplicate project job"
fi

if wait_project_objectified "${PROJECT_A}" 8 && wait_project_objectified "${PROJECT_B}" 1; then
  pass "project A completion automatically advances to project B"
else
  fail "autopilot did not advance across projects"
fi

PROJECT_B_AUTO_JOBS="$(candidate_exec "SELECT COUNT(1) FROM data_objectification_jobs
  WHERE autopilot_managed=1 AND project_ids_json='[${PROJECT_B}]';")"
PROJECT_C_AUTO_ITEMS="$(candidate_exec "SELECT COUNT(1) FROM data_objectification_job_items WHERE project_id=${PROJECT_C};")"
if [[ "${PROJECT_B_AUTO_JOBS}" -ge 1 && "${PROJECT_C_AUTO_ITEMS}" == "0" ]] \
  && [[ "$(candidate_exec "SELECT COUNT(1) FROM data_objectification_job_items
    WHERE project_id=${PROJECT_A} AND file_id=${A_FAILED_ID} AND job_id<>${FAILURE_JOB};")" == "0" ]]; then
  pass "failure pool and circuit-open project do not block another project, and blocked files stay excluded"
else
  fail "failure pool/circuit sequencing or exclusion is incorrect"
fi

BLOCKED_ID_LIST="$(IFS=,; printf '%s' "${BLOCKED_IDS[*]}")"
if [[ "$(candidate_exec "SELECT COUNT(1) FROM data_objectification_job_items WHERE file_id IN (${BLOCKED_ID_LIST});")" == "0" ]]; then
  pass "unreadable, missing, retired, ambiguous and unstable files never auto-enqueue"
else
  fail "a blocked governance or unstable file entered the queue"
fi

FIRST_A_FILE="${A_FILE_IDS[0]}"
TICK_AFTER_COMPLETE="$(api_post '/api/data-steward/storage-objectification-autopilot:tick' '{"confirmed":true}')"
assert_ok "${TICK_AFTER_COMPLETE}"
sleep 2
if [[ "$(candidate_exec "SELECT COUNT(1) FROM data_file_object_versions
  WHERE file_id=${FIRST_A_FILE} AND active=1 AND deleted=0 AND storage_state='OBJECT_STORED';")" == "1" ]]; then
  pass "active object version remains singular after repeated scheduling"
else
  fail "repeat scheduling created a duplicate active object version"
fi

FINAL_STATUS="$(api_get '/api/data-steward/storage-objectification-autopilot/status')"
assert_ok "${FINAL_STATUS}"
assert_safe "autopilot final status" "${FINAL_STATUS}"
if [[ "$(json_value "${FINAL_STATUS}" "any(p['projectId'] == ${PROJECT_A} and int(p['failurePoolFiles']) >= 1 for p in data['projects']) and any(p['projectId'] == ${PROJECT_C} and p['status'] == 'CIRCUIT_OPEN' for p in data['projects']) and any(p['projectId'] == ${PROJECT_D} and int(p['sourceUnavailableFiles']) >= 3 and int(p['ambiguousGovernanceFiles']) >= 1 for p in data['projects']) and int(data['objectStoredFiles']) >= 9 and int(data['failurePoolFiles']) >= 1 and int(data['governanceItemCount']) >= 4")" == "true" ]]; then
  pass "coverage report separates objectified, NAS_ONLY, failure pool, source-unavailable and ambiguity states"
else
  fail "coverage report categories are incomplete"
fi

TICKET="$(api_post "/api/data-steward/assets/files/${FIRST_A_FILE}/access-tickets" '{"action":"DOWNLOAD"}')"
assert_ok "${TICKET}"
assert_safe "controlled file ticket" "${TICKET}"
ACCESS_URL="$(json_value "${TICKET}" "data['accessUrl']")"
RANGE_CODE="$(curl -sS --connect-timeout 3 --max-time 60 -H 'Range: bytes=0-7' \
  -o "${TMP_DIR}/range.bin" -w '%{http_code}' "${BASE_URL}${ACCESS_URL}")"
if [[ "${RANGE_CODE}" == "206" && "$(stat -f %z "${TMP_DIR}/range.bin")" == "8" ]]; then
  pass "auto-objectified file is readable through controlled Range file-access"
else
  fail "controlled object-first file-access failed"
fi

AUDIT_COUNT="$(candidate_exec "SELECT COUNT(1) FROM core_audit_logs WHERE action_code IN (
  'storage.objectification.autopilot.start','storage.objectification.autopilot.pause',
  'storage.objectification.autopilot.resume','storage.objectification.autopilot.tick',
  'storage.objectification.autopilot.job.create');")"
[[ "${AUDIT_COUNT}" -ge 5 ]] && pass "autopilot controls and generated jobs are audited" || fail "autopilot audit trail is incomplete"

NAS_STAT_AFTER="$(find "${SOURCE_DIR}" -type f -exec stat -f '%N|%z|%m' {} \; | sort | shasum -a 256 | awk '{print $1}')"
[[ "${NAS_STAT_BEFORE}" == "${NAS_STAT_AFTER}" ]] \
  && pass "candidate NAS fixtures keep original size and mtime" \
  || fail "candidate source fixture changed during objectification"

if [[ "$(formal_runtime_now)" == "${FORMAL_RUNTIME_BEFORE}" ]] \
  && [[ "$(formal_db_now)" == "${FORMAL_DB_BEFORE}" ]] \
  && [[ "$(root_exec "SELECT CONCAT(COUNT(1),':',MAX(CAST(version AS UNSIGNED)),':',SHA2(GROUP_CONCAT(CONCAT_WS('|',installed_rank,version,script,checksum,success) ORDER BY installed_rank SEPARATOR '||'),256)) FROM ${FORMAL_DB}.flyway_schema_history WHERE version IS NOT NULL;")" == "${FORMAL_FLYWAY_SUMMARY}" ]] \
  && [[ "$(static_snapshot)" == "${STATIC_SNAPSHOT_BEFORE}" ]]; then
  pass "formal 8080, formal DB/Flyway/auto-increment/518 and static output are unchanged"
else
  fail "formal runtime, database or static output changed"
fi

if restore_candidate; then
  pass "candidate runtime restored before isolated resource cleanup"
else
  fail "candidate runtime restore failed"
fi
docker rm -f "${MINIO_CONTAINER}" >/dev/null 2>&1 || true
MINIO_STARTED=false
rm -rf "${SOURCE_DIR}" "${TMP_DIR}"

CLEAN_SCHEMA="${CANDIDATE_SCHEMA}"
CLEAN_USER="${CANDIDATE_USER}"
CLEAN_PORT="${CANDIDATE_PORT}"
if cleanup_candidate \
  && [[ -z "$(listener_pid "${CLEAN_PORT}")" ]] \
  && [[ "$(root_exec "SELECT COUNT(1) FROM information_schema.schemata WHERE schema_name='${CLEAN_SCHEMA}';")" == "0" ]] \
  && [[ "$(root_exec "SELECT COUNT(1) FROM mysql.user WHERE user='${CLEAN_USER}';")" == "0" ]] \
  && [[ ! -e "${STATE_FILE}" ]] \
  && [[ -z "$(docker ps -a --filter "name=^/${MINIO_CONTAINER}$" --format '{{.Names}}')" ]] \
  && [[ ! -e "${SOURCE_DIR}" && ! -e "${TMP_DIR}" ]]; then
  pass "candidate ${CANDIDATE_PORT}, isolated schema/account, one-time MinIO, state and fixtures are cleaned"
else
  fail "isolated candidate resources were not fully cleaned"
fi

if [[ "$(formal_runtime_now)" == "${FORMAL_RUNTIME_BEFORE}" ]] \
  && [[ "$(formal_db_now)" == "${FORMAL_DB_BEFORE}" ]]; then
  pass "formal runtime and database remain unchanged after candidate cleanup"
else
  fail "formal runtime or database changed during cleanup"
fi

printf '\nM3Y-4 result: PASS=%s FAIL=%s\n' "${PASS}" "${FAIL}"
if [[ "${FAIL}" -ne 0 ]]; then
  exit 1
fi
