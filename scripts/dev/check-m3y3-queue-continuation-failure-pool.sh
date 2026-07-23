#!/usr/bin/env bash
# M3Y-3: queue continuation, failure pool, circuit breaker and 2 GiB streaming smoke.
set -euo pipefail

INT_BE1_BASE_URL_EXPLICIT="${BASE_URL+x}"
INT_BE1_DB_CONTAINER_EXPLICIT="${DB_CONTAINER+x}"
INT_BE1_DB_NAME_EXPLICIT="${DB_NAME+x}"
INT_BE1_DB_USER_EXPLICIT="${DB_USER+x}"
INT_BE1_DB_PASSWORD_EXPLICIT="${DB_PASSWORD+x}"
ROOT_DIR="$(cd "$(dirname "$0")/../.." && pwd)"
BASE_URL="${BASE_URL:-http://127.0.0.1:18185}"
STATE_DIR="${INT_BE1_STATE_DIR:-/tmp/delivery-m3y3-runtime}"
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
RUN_2GIB_STREAM_TEST="${RUN_2GIB_STREAM_TEST:-true}"
MINIO_IMAGE="${MINIO_IMAGE:-minio/minio:RELEASE.2025-04-22T22-12-26Z}"
SCRIPT_DIR="${ROOT_DIR}/scripts/dev"
# shellcheck source=scripts/dev/lib/int-be1-candidate-db.sh
source "${SCRIPT_DIR}/lib/int-be1-candidate-db.sh"

# This must remain before any cleanup trap or SQL in this script.
int_be1_bind_candidate_db

PASS=0
FAIL=0
TOKEN=""
REGULAR_TOKEN=""
ADMIN_ID=""
TMP_DIR="$(mktemp -d /tmp/delivery-m3y3.XXXXXX)"
SOURCE_DIR="$(mktemp -d /tmp/delivery-m3y3-source.XXXXXX)"
MINIO_CONTAINER="delivery-m3y3-minio-$$"
MINIO_STARTED=false
CANDIDATE_TEMP_MODE=false
WORKER_SCREEN="delivery-m3y3-worker-$$"
CANDIDATE_HOME="$(dirname "${STATE_FILE}")"
ORIGINAL_CANDIDATE_SCREEN="${CANDIDATE_SCREEN}"
ORIGINAL_LAUNCHER="${CANDIDATE_HOME}/start-candidate.sh"
ORIGINAL_PROPERTIES="${CANDIDATE_HOME}/candidate.properties"
FORMAL_RUNTIME_BEFORE="${FORMAL_PID}|${FORMAL_JAR}|${FORMAL_JAR_SHA}"
FORMAL_DB_BEFORE=""
FORMAL_FLYWAY_BEFORE="${FORMAL_FLYWAY_SUMMARY}"
RUN_ID="$(date +%Y%m%d%H%M%S)_$$"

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
  lsof -nP -tiTCP:"${CANDIDATE_PORT}" -sTCP:LISTEN 2>/dev/null | head -n 1 || true
}

stop_pid() {
  local pid="${1:-}"
  [[ -n "${pid}" ]] || return 0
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

restore_candidate() {
  [[ "${CANDIDATE_TEMP_MODE}" == "true" ]] || return 0
  screen -S "${WORKER_SCREEN}" -X quit >/dev/null 2>&1 || true
  stop_pid "${CANDIDATE_PID}"
  screen -S "${ORIGINAL_CANDIDATE_SCREEN}" -X quit >/dev/null 2>&1 || true
  screen -dmS "${ORIGINAL_CANDIDATE_SCREEN}" "${ORIGINAL_LAUNCHER}"
  wait_health || return 1
  local restored_pid
  restored_pid="$(listener_pid)"
  [[ -n "${restored_pid}" ]] || return 1
  replace_candidate_pid "${restored_pid}"
  CANDIDATE_TEMP_MODE=false
}

cleanup() {
  set +e
  restore_candidate >/dev/null 2>&1 || true
  if [[ "${MINIO_STARTED}" == "true" ]]; then
    docker rm -f "${MINIO_CONTAINER}" >/dev/null 2>&1 || true
  fi
  rm -rf "${SOURCE_DIR}" "${TMP_DIR}"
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
  local response="$1"
  RESPONSE="${response}" python3 - <<'PY'
import json
import os
payload = json.loads(os.environ["RESPONSE"])
assert payload.get("code") == "OK", payload
assert payload.get("traceId"), payload
PY
}

assert_forbidden() {
  local response="$1"
  RESPONSE="${response}" python3 - <<'PY'
import json
import os
payload = json.loads(os.environ["RESPONSE"])
assert payload.get("code") == "STORAGE_OBJECTIFICATION_QUEUE_FORBIDDEN", payload
assert payload.get("traceId"), payload
PY
}

assert_safe() {
  LABEL="$1" PAYLOAD="$2" python3 - <<'PY'
import os
import re
payload = os.environ["PAYLOAD"]
patterns = [
    r"/Volumes(?:/|$)", r"/Users(?:/|$)", r"/private(?:/|$)", r"smb://", r"nas://",
    r'"storage_path"\s*:', r'"storagePath"\s*:', r'"storage_uri"\s*:', r'"storageUri"\s*:',
    r'"object_key"\s*:', r'"objectKey"\s*:', r'"bucket"\s*:', r'"password"\s*:',
    r'"secret"\s*:', r"\bselect\s+.+\s+from\b", r"\binsert\s+into\b",
    r"\bupdate\s+.+\s+set\b", r"\bdelete\s+from\b", r"raw db row", r"raw row",
]
for pattern in patterns:
    if re.search(pattern, payload, re.IGNORECASE | re.DOTALL):
        raise AssertionError(f"{os.environ['LABEL']}: {pattern}")
PY
}

api_get() {
  curl -sS --connect-timeout 3 --max-time 120 "${BASE_URL}$1" -H "Authorization: Bearer ${TOKEN}"
}

api_get_as() {
  curl -sS --connect-timeout 3 --max-time 120 "${BASE_URL}$2" -H "Authorization: Bearer $1"
}

api_post() {
  curl -sS --connect-timeout 3 --max-time 300 -X POST "${BASE_URL}$1" \
    -H "Authorization: Bearer ${TOKEN}" -H 'Content-Type: application/json' -d "${2:-{}}"
}

api_post_as() {
  curl -sS --connect-timeout 3 --max-time 300 -X POST "${BASE_URL}$2" \
    -H "Authorization: Bearer $1" -H 'Content-Type: application/json' -d "${3:-{}}"
}

login() {
  local response
  response="$(curl -sS --connect-timeout 3 --max-time 30 -X POST "${BASE_URL}/api/core/auth/login" \
    -H 'Content-Type: application/json' -d "{\"username\":\"$1\",\"password\":\"$2\"}")"
  assert_ok "${response}"
  json_value "${response}" "data['accessToken']"
}

queue_body() {
  PROJECT_ID_VALUE="$1" CONTINUE_VALUE="$2" SCOPE_VALUE="$3" FILE_LIMIT_VALUE="$4" \
  TOTAL_BYTES_VALUE="${5:-4294967296}" FILE_BYTES_VALUE="${6:-2147483648}" python3 - <<'PY'
import json
import os
print(json.dumps({
    "jobName": "M3Y-3 isolated queue",
    "scopeType": os.environ["SCOPE_VALUE"],
    "projectIds": [int(os.environ["PROJECT_ID_VALUE"])],
    "maxTotalFiles": int(os.environ["FILE_LIMIT_VALUE"]),
    "maxTotalBytes": int(os.environ["TOTAL_BYTES_VALUE"]),
    "maxFilesPerTick": min(20, int(os.environ["FILE_LIMIT_VALUE"])),
    "maxBytesPerTick": 209715200,
    "maxFileSizeBytes": int(os.environ["FILE_BYTES_VALUE"]),
    "continueOnFailure": os.environ["CONTINUE_VALUE"] == "true",
    "confirmed": True,
    "targetProvider": "MINIO",
}, ensure_ascii=False))
PY
}

create_queue() {
  local response
  response="$(api_post '/api/data-steward/storage-objectification-queue/jobs' "$(queue_body "$@")")"
  assert_ok "${response}"
  assert_safe "queue create" "${response}"
  json_value "${response}" "int(data['job']['jobId'])"
}

job_detail() {
  api_get "/api/data-steward/storage-objectification-queue/jobs/$1"
}

wait_job_terminal() {
  local job_id="$1" attempts="${2:-180}" response status
  for _ in $(seq 1 "${attempts}"); do
    response="$(job_detail "${job_id}")"
    assert_ok "${response}"
    assert_safe "queue job" "${response}"
    status="$(json_value "${response}" "data['job']['jobStatus']")"
    if [[ "${status}" =~ ^(COMPLETED|COMPLETED_WITH_FAILURES|FAILED|CIRCUIT_OPEN|CANCELED)$ ]]; then
      printf '%s' "${response}"
      return 0
    fi
    sleep 1
  done
  return 1
}

wait_item_state() {
  local project_id="$1" expected="$2" attempts="${3:-120}" state
  for _ in $(seq 1 "${attempts}"); do
    state="$(candidate_exec "SELECT item_status FROM data_objectification_job_items WHERE project_id=${project_id} AND deleted=0 ORDER BY id DESC LIMIT 1;")"
    [[ "${state}" == "${expected}" ]] && return 0
    sleep 1
  done
  return 1
}

formal_runtime_now() {
  local pid jar sha
  pid="$(lsof -nP -tiTCP:8080 -sTCP:LISTEN 2>/dev/null | head -n 1 || true)"
  jar="$(int_be1_process_jar "${pid}" 2>/dev/null || true)"
  sha=""
  [[ -n "${jar}" && -f "${jar}" ]] && sha="$(shasum -a 256 "${jar}" | awk '{print $1}')"
  printf '%s|%s|%s' "${pid}" "${jar}" "${sha}"
}

formal_db_now() {
  root_exec "SELECT SHA2(CONCAT_WS('|',
    (SELECT COUNT(1) FROM ${FORMAL_DB}.core_projects),
    (SELECT COUNT(1) FROM ${FORMAL_DB}.core_users),
    (SELECT COUNT(1) FROM ${FORMAL_DB}.data_file_resources),
    (SELECT COUNT(1) FROM ${FORMAL_DB}.data_storage_objects),
    (SELECT COUNT(1) FROM ${FORMAL_DB}.data_objectification_jobs),
    (SELECT COUNT(1) FROM ${FORMAL_DB}.data_objectification_job_items),
    (SELECT COUNT(1) FROM ${FORMAL_DB}.data_storage_reconciliation_batches WHERE project_id=518)
  ), 256);"
}

FORMAL_DB_BEFORE="$(formal_db_now)"

printf 'M3Y-3 isolated queue continuation and failure pool smoke\n'
cd "${ROOT_DIR}"

if [[ "$(git branch --show-current)" == "main" ]]; then
  pass "current branch is main"
else
  fail "current branch is not main"
fi

JAR_ENTRY_LIST="$(unzip -Z1 "${APP_JAR}")"
if grep -Fxq 'BOOT-INF/classes/db/migration/V50__m3y3_queue_continuation_failure_pool.sql' <<<"${JAR_ENTRY_LIST}" \
  && [[ "$(candidate_exec "SELECT COUNT(1) FROM flyway_schema_history WHERE version='50' AND success=1;")" == "1" ]]; then
  pass "V50 is packaged and applied only to the isolated candidate schema"
else
  fail "V50 package or candidate migration validation failed"
fi

if [[ "$(candidate_exec "SELECT COUNT(1) FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='data_objectification_job_items' AND column_name IN ('failure_code','failure_category','retry_disposition','auto_retry_count','next_retry_at','last_failed_at','last_heartbeat_at');")" == "7" ]] \
  && [[ "$(candidate_exec "SELECT COUNT(1) FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='data_objectification_jobs' AND column_name IN ('parent_job_id','continuation_root_id','continuation_sequence','consecutive_failed_batches','circuit_state','terminal_reason','max_total_files','max_total_bytes','worker_lease_owner','worker_heartbeat_at');")" == "10" ]]; then
  pass "V50 structured failure, continuation, circuit and lease columns are complete"
else
  fail "V50 columns are incomplete"
fi

if ! rg -n 'readAllBytes\s*\(' \
  backend/delivery-data-steward/src/main/java/com/zhuoyu/delivery/datasteward/storage/StorageService.java \
  backend/delivery-data-steward/src/main/java/com/zhuoyu/delivery/datasteward/storage/StorageMigrationApplicationService.java >/dev/null; then
  pass "product objectification path contains no readAllBytes whole-file buffering"
else
  fail "product objectification path still contains readAllBytes"
fi

HOST_LAN_IP="${M3Y3_LAN_IP:-$(ipconfig getifaddr en0 2>/dev/null || true)}"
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
MINIO_ACCESS_KEY="m3y3smoke"
MINIO_SECRET_KEY="m3y3smoke-secret-${RUN_ID}"
MINIO_ENV_FILE="${TMP_DIR}/minio.env"
WORKER_PROPERTIES="${TMP_DIR}/candidate-worker.properties"
WORKER_LAUNCHER="${TMP_DIR}/start-worker-candidate.sh"
printf '%s\n' \
  'DELIVERY_MINIO_ENABLED=true' \
  "DELIVERY_MINIO_ENDPOINT=http://${HOST_LAN_IP}:${MINIO_PORT}" \
  "DELIVERY_MINIO_ACCESS_KEY=${MINIO_ACCESS_KEY}" \
  "DELIVERY_MINIO_SECRET_KEY=${MINIO_SECRET_KEY}" \
  'DELIVERY_MINIO_DEFAULT_BUCKET=m3y3-candidate-smoke' >"${MINIO_ENV_FILE}"
chmod 600 "${MINIO_ENV_FILE}"
docker run -d --name "${MINIO_CONTAINER}" -p "${MINIO_PORT}:9000" \
  -e MINIO_ROOT_USER="${MINIO_ACCESS_KEY}" -e MINIO_ROOT_PASSWORD="${MINIO_SECRET_KEY}" \
  "${MINIO_IMAGE}" server /data --address :9000 >/dev/null
MINIO_STARTED=true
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
wait_minio_ready
pass "one-time MinIO is ready"

cp "${ORIGINAL_PROPERTIES}" "${WORKER_PROPERTIES}"
if rg -q '^spring.main.lazy-initialization=' "${WORKER_PROPERTIES}"; then
  sed -i.bak 's/^spring.main.lazy-initialization=.*/spring.main.lazy-initialization=false/' "${WORKER_PROPERTIES}"
  rm -f "${WORKER_PROPERTIES}.bak"
else
  printf 'spring.main.lazy-initialization=false\n' >>"${WORKER_PROPERTIES}"
fi
printf '%s\n' \
  'delivery.storage.objectification.minimum-free-bytes=1073741824' \
  'delivery.storage.objectification.minimum-free-ratio=0.01' \
  >>"${WORKER_PROPERTIES}"
awk -v env_file="${MINIO_ENV_FILE}" -v old_properties="${ORIGINAL_PROPERTIES}" -v new_properties="${WORKER_PROPERTIES}" '
  NR == 1 { print; printf "export DELIVERY_LOCAL_MINIO_ENV_FILE=\"%s\"\n", env_file; next }
  { gsub(old_properties, new_properties); print }
' "${ORIGINAL_LAUNCHER}" >"${WORKER_LAUNCHER}"
chmod 700 "${WORKER_LAUNCHER}"
screen -S "${ORIGINAL_CANDIDATE_SCREEN}" -X quit >/dev/null 2>&1 || true
stop_pid "${CANDIDATE_PID}"
screen -dmS "${WORKER_SCREEN}" "${WORKER_LAUNCHER}"
CANDIDATE_TEMP_MODE=true
wait_health || { fail "worker candidate failed to start"; exit 1; }
replace_candidate_pid "$(listener_pid)"
pass "18185 candidate restarted with isolated MinIO and queue worker"

TOKEN="$(login "${ADMIN_USER}" "${ADMIN_PASSWORD}")"
ADMIN_ID="$(candidate_exec "SELECT id FROM core_users WHERE username='${ADMIN_USER}' AND status='ACTIVE' LIMIT 1;")"
if [[ "${ADMIN_ID}" =~ ^[1-9][0-9]*$ ]]; then
  pass "isolated admin identity is available for autopilot state assertions"
else
  fail "isolated admin identity is unavailable"
  exit 1
fi
OVERVIEW="$(api_get '/api/data-steward/storage-objectification-queue/overview')"
assert_ok "${OVERVIEW}"
assert_safe "queue overview" "${OVERVIEW}"
pass "admin queue overview is safe"

REGULAR_USER="m3y3.viewer.${RUN_ID}"
REGULAR_PASSWORD="M3Y3Viewer@123"
candidate_exec "INSERT INTO core_users (username,password_hash,display_name,status) VALUES ('${REGULAR_USER}','{noop}${REGULAR_PASSWORD}','M3Y3 viewer','ACTIVE');" >/dev/null
REGULAR_TOKEN="$(login "${REGULAR_USER}" "${REGULAR_PASSWORD}")"
for spec in \
  "GET|/api/data-steward/storage-objectification-queue/failures|" \
  "POST|/api/data-steward/storage-objectification-queue/failures:retry|{\"itemIds\":[1],\"confirmed\":true}" \
  "POST|/api/data-steward/storage-objectification-queue/jobs/1:reset-circuit|{\"confirmed\":true}"; do
  IFS='|' read -r method path body <<<"${spec}"
  if [[ "${method}" == "GET" ]]; then
    RESPONSE="$(api_get_as "${REGULAR_TOKEN}" "${path}" || true)"
  else
    RESPONSE="$(api_post_as "${REGULAR_TOKEN}" "${path}" "${body}" || true)"
  fi
  assert_forbidden "${RESPONSE}"
  assert_safe "regular permission denial" "${RESPONSE}"
done
pass "non-admin failure pool, retry and circuit APIs are all 403"

printf 'healthy mix\n' >"${SOURCE_DIR}/healthy-mix.txt"
printf 'healthy continuation\n' >"${SOURCE_DIR}/healthy-continuation.txt"
printf 'healthy stop\n' >"${SOURCE_DIR}/healthy-stop.txt"
printf 'healthy retry\n' >"${SOURCE_DIR}/healthy-retry.txt"
printf 'healthy exhaust\n' >"${SOURCE_DIR}/healthy-exhaust.txt"
printf 'healthy other\n' >"${SOURCE_DIR}/healthy-other.txt"
NAS_ROOT="/Volumes/../tmp/$(basename "${SOURCE_DIR}")"

create_project() {
  local code="$1"
  candidate_exec "INSERT INTO core_projects (code,name,industry_type,status,asset_status,asset_source,created_by,updated_by) VALUES ('${code}','M3Y3 isolated fixture','TEST','ACTIVE','ACTIVE','NAS_IMPORT',1,1); SELECT LAST_INSERT_ID();" | tail -n 1
}

grant_admin() {
  candidate_exec "
    INSERT INTO core_user_project_roles (user_id,project_id,role_id,created_by,updated_by)
    SELECT u.id,$1,r.id,u.id,u.id FROM core_users u JOIN core_roles r ON r.code='PROJECT_ADMIN'
    WHERE u.username='admin'
    ON DUPLICATE KEY UPDATE role_id=VALUES(role_id),deleted=0;
    INSERT INTO data_asset_project_path_mappings
      (project_id,provider_code,nas_path,match_strategy,enabled,sort_order,remark,created_by,updated_by)
    VALUES ($1,'NAS','${NAS_ROOT}','PREFIX',1,0,'M3Y-3 isolated fixture',1,1);
  " >/dev/null
}

insert_file() {
  local project_id="$1" file_name="$2" size="$3" checksum="$4"
  candidate_exec "INSERT INTO data_file_resources (project_id,original_name,file_kind,mime_type,size_bytes,storage_uri,logical_path,storage_provider,checksum,source_type,source_state,source_missing_count,version_no,process_status,review_status,confidence_level,created_by,updated_by) VALUES (${project_id},'${file_name}','DOCUMENT','application/octet-stream',${size},'nas://${NAS_ROOT}/${file_name}','${file_name}','NAS',${checksum},'NAS_SCAN','SOURCE_ACTIVE',0,'V1','PROCESSED','APPROVED','HIGH',1,1); SELECT LAST_INSERT_ID();" | tail -n 1
}

PROJECT_MIX="$(create_project "M3Y3-MIX-${RUN_ID}")"; grant_admin "${PROJECT_MIX}"
MIX_MISSING_ID="$(insert_file "${PROJECT_MIX}" 'missing-mix.bin' 8 NULL)"
MIX_SUM="'$(shasum -a 256 "${SOURCE_DIR}/healthy-mix.txt" | awk '{print $1}')'"
MIX_HEALTHY_ID="$(insert_file "${PROJECT_MIX}" 'healthy-mix.txt' "$(stat -f %z "${SOURCE_DIR}/healthy-mix.txt")" "${MIX_SUM}")"
MIX_JOB="$(create_queue "${PROJECT_MIX}" true SELECTED_PROJECTS 2 4294967296 2147483648)"
MIX_RESULT="$(wait_job_terminal "${MIX_JOB}")"
if [[ "$(json_value "${MIX_RESULT}" "data['job']['jobStatus']")" == "COMPLETED_WITH_FAILURES" ]] \
  && [[ "$(json_value "${MIX_RESULT}" "int(data['job']['successFiles'])")" == "1" ]] \
  && [[ "$(json_value "${MIX_RESULT}" "int(data['job']['failedFiles'])")" == "1" ]]; then
  pass "single item failure does not block a later healthy item in the same job"
else
  fail "mixed job did not finish as COMPLETED_WITH_FAILURES"
fi

PROJECT_CONT="$(create_project "M3Y3-CONT-${RUN_ID}")"; grant_admin "${PROJECT_CONT}"
CONT_MISSING_ID="$(insert_file "${PROJECT_CONT}" 'missing-cont.bin' 8 NULL)"
CONT_SUM="'$(shasum -a 256 "${SOURCE_DIR}/healthy-continuation.txt" | awk '{print $1}')'"
CONT_HEALTHY_ID="$(insert_file "${PROJECT_CONT}" 'healthy-continuation.txt' "$(stat -f %z "${SOURCE_DIR}/healthy-continuation.txt")" "${CONT_SUM}")"
CONT_ROOT="$(create_queue "${PROJECT_CONT}" true PROJECT_CONTINUOUS 1 4294967296 2147483648)"
CONT_ROOT_RESULT="$(wait_job_terminal "${CONT_ROOT}")"
CONT_CHILD=""
for _ in {1..60}; do
  CONT_CHILD="$(candidate_exec "SELECT id FROM data_objectification_jobs WHERE parent_job_id=${CONT_ROOT} AND deleted=0 ORDER BY id LIMIT 1;")"
  [[ -n "${CONT_CHILD}" ]] && break
  sleep 1
done
CONT_CHILD_RESULT="$(wait_job_terminal "${CONT_CHILD}")"
if [[ "$(json_value "${CONT_ROOT_RESULT}" "data['job']['jobStatus']")" == "COMPLETED_WITH_FAILURES" ]] \
  && [[ "$(json_value "${CONT_CHILD_RESULT}" "data['job']['jobStatus']")" == "COMPLETED" ]] \
  && [[ "$(candidate_exec "SELECT COUNT(1) FROM data_objectification_job_items WHERE job_id=${CONT_CHILD} AND file_id=${CONT_MISSING_ID};")" == "0" ]]; then
  pass "100 percent failed first batch still creates a healthy second batch and excludes failure-pool file"
else
  fail "all-failed continuation chain is incorrect"
fi

PROJECT_STOP="$(create_project "M3Y3-STOP-${RUN_ID}")"; grant_admin "${PROJECT_STOP}"
STOP_MISSING_ID="$(insert_file "${PROJECT_STOP}" 'missing-stop.bin' 8 NULL)"
STOP_SUM="'$(shasum -a 256 "${SOURCE_DIR}/healthy-stop.txt" | awk '{print $1}')'"
STOP_HEALTHY_ID="$(insert_file "${PROJECT_STOP}" 'healthy-stop.txt' "$(stat -f %z "${SOURCE_DIR}/healthy-stop.txt")" "${STOP_SUM}")"
STOP_JOB="$(create_queue "${PROJECT_STOP}" false PROJECT_CONTINUOUS 1 4294967296 2147483648)"
STOP_RESULT="$(wait_job_terminal "${STOP_JOB}")"
if [[ "$(json_value "${STOP_RESULT}" "data['job']['jobStatus']")" == "FAILED" ]] \
  && [[ "$(candidate_exec "SELECT COUNT(1) FROM data_objectification_jobs WHERE parent_job_id=${STOP_JOB} AND deleted=0;")" == "0" ]]; then
  pass "continueOnFailure false stops the chain"
else
  fail "continueOnFailure false unexpectedly continued"
fi

PROJECT_RETRY="$(create_project "M3Y3-RETRY-${RUN_ID}")"; grant_admin "${PROJECT_RETRY}"
RETRY_SUM="'$(shasum -a 256 "${SOURCE_DIR}/healthy-retry.txt" | awk '{print $1}')'"
RETRY_FILE="$(insert_file "${PROJECT_RETRY}" 'healthy-retry.txt' "$(stat -f %z "${SOURCE_DIR}/healthy-retry.txt")" "${RETRY_SUM}")"
docker stop --time 1 "${MINIO_CONTAINER}" >/dev/null
RETRY_JOB="$(create_queue "${PROJECT_RETRY}" true SELECTED_PROJECTS 1 4294967296 2147483648)"
if wait_item_state "${PROJECT_RETRY}" RETRY_WAIT 120 \
  && [[ "$(candidate_exec "SELECT CONCAT(failure_category,':',retry_disposition,':',auto_retry_count) FROM data_objectification_job_items WHERE project_id=${PROJECT_RETRY} ORDER BY id DESC LIMIT 1;")" == "OBJECT_STORE_TEMPORARY:AUTO_RETRY:1" ]]; then
  pass "temporary object-store outage enters RETRY_WAIT with finite retry metadata"
else
  fail "temporary object-store outage did not enter RETRY_WAIT"
fi
docker start "${MINIO_CONTAINER}" >/dev/null
wait_minio_ready
candidate_exec "UPDATE data_objectification_job_items SET next_retry_at=CURRENT_TIMESTAMP WHERE project_id=${PROJECT_RETRY} AND item_status='RETRY_WAIT';" >/dev/null
RETRY_RESULT="$(wait_job_terminal "${RETRY_JOB}")"
if [[ "$(json_value "${RETRY_RESULT}" "data['job']['jobStatus']")" == "COMPLETED" ]]; then
  pass "temporary outage succeeds after the due retry is promoted"
else
  fail "temporary outage did not recover"
fi

PROJECT_EXHAUST="$(create_project "M3Y3-EXHAUST-${RUN_ID}")"; grant_admin "${PROJECT_EXHAUST}"
EXHAUST_SUM="'$(shasum -a 256 "${SOURCE_DIR}/healthy-exhaust.txt" | awk '{print $1}')'"
EXHAUST_FILE="$(insert_file "${PROJECT_EXHAUST}" 'healthy-exhaust.txt' "$(stat -f %z "${SOURCE_DIR}/healthy-exhaust.txt")" "${EXHAUST_SUM}")"
docker stop --time 1 "${MINIO_CONTAINER}" >/dev/null
EXHAUST_JOB="$(create_queue "${PROJECT_EXHAUST}" true SELECTED_PROJECTS 1 4294967296 2147483648)"
for expected_retry in 1 2 3; do
  for _ in {1..90}; do
    current_retry="$(candidate_exec "SELECT auto_retry_count FROM data_objectification_job_items WHERE project_id=${PROJECT_EXHAUST} ORDER BY id DESC LIMIT 1;")"
    [[ "${current_retry:-0}" -ge "${expected_retry}" ]] && break
    sleep 1
  done
  candidate_exec "UPDATE data_objectification_job_items SET next_retry_at=CURRENT_TIMESTAMP WHERE project_id=${PROJECT_EXHAUST} AND item_status='RETRY_WAIT';" >/dev/null
done
EXHAUST_RESULT="$(wait_job_terminal "${EXHAUST_JOB}" 180)"
docker start "${MINIO_CONTAINER}" >/dev/null
wait_minio_ready
if [[ "$(candidate_exec "SELECT CONCAT(item_status,':',auto_retry_count,':',retry_disposition) FROM data_objectification_job_items WHERE project_id=${PROJECT_EXHAUST} ORDER BY id DESC LIMIT 1;")" == "FAILED:4:MANUAL_RETRY" ]]; then
  pass "automatic retry is bounded to three retries before terminal failure pool"
else
  fail "automatic retry exhaustion metadata is incorrect"
fi

FAILURE_POOL="$(api_get "/api/data-steward/storage-objectification-queue/failures?failureCategory=SOURCE_UNREADABLE&retryDisposition=GOVERNANCE_REQUIRED&pageNo=1&pageSize=100")"
assert_ok "${FAILURE_POOL}"
assert_safe "failure pool" "${FAILURE_POOL}"
if [[ "$(json_value "${FAILURE_POOL}" "data['totalCount'] >= 3 and all(item.get('failureCategory') == 'SOURCE_UNREADABLE' and item.get('retryDisposition') == 'GOVERNANCE_REQUIRED' for item in data['items'])")" == "true" ]]; then
  pass "paginated failure pool filters structured governance failures"
else
  fail "failure pool filtering is incorrect"
fi

OLD_RETRY="$(api_post "/api/data-steward/storage-objectification-queue/jobs/${STOP_JOB}:retry-failed" '{}' || true)"
if [[ "$(json_value "${OLD_RETRY}" "payload['code']")" == "STORAGE_OBJECTIFICATION_QUEUE_NO_RETRYABLE_FAILURES" ]]; then
  pass "legacy job retry cannot bypass GOVERNANCE_REQUIRED"
else
  fail "legacy job retry bypassed governance disposition"
fi
CONT_FAILURE_ITEM="$(candidate_exec "SELECT id FROM data_objectification_job_items WHERE job_id=${CONT_ROOT} AND file_id=${CONT_MISSING_ID} LIMIT 1;")"
SELECTED_GOVERNANCE_RETRY="$(api_post '/api/data-steward/storage-objectification-queue/failures:retry' "{\"itemIds\":[${CONT_FAILURE_ITEM}],\"confirmed\":true}")"
assert_ok "${SELECTED_GOVERNANCE_RETRY}"
if [[ "$(json_value "${SELECTED_GOVERNANCE_RETRY}" "int(data['retriedCount']) == 0 and int(data['skippedCount']) == 1")" == "true" ]]; then
  pass "selected retry also preserves governance gate"
else
  fail "selected retry bypassed governance gate"
fi

PROJECT_CIRCUIT="$(create_project "M3Y3-CIRCUIT-${RUN_ID}")"; grant_admin "${PROJECT_CIRCUIT}"
insert_file "${PROJECT_CIRCUIT}" 'missing-circuit-1.bin' 8 NULL >/dev/null
insert_file "${PROJECT_CIRCUIT}" 'missing-circuit-2.bin' 8 NULL >/dev/null
insert_file "${PROJECT_CIRCUIT}" 'missing-circuit-3.bin' 8 NULL >/dev/null
CIRCUIT_ROOT="$(create_queue "${PROJECT_CIRCUIT}" true PROJECT_CONTINUOUS 1 4294967296 2147483648)"
CIRCUIT_JOB=""
for _ in {1..240}; do
  CIRCUIT_JOB="$(candidate_exec "SELECT id FROM data_objectification_jobs WHERE continuation_root_id=${CIRCUIT_ROOT} AND job_status='CIRCUIT_OPEN' ORDER BY id DESC LIMIT 1;")"
  [[ -n "${CIRCUIT_JOB}" ]] && break
  sleep 1
done
if [[ -n "${CIRCUIT_JOB}" ]] \
  && [[ "$(candidate_exec "SELECT CONCAT(continuation_sequence,':',consecutive_failed_batches,':',circuit_state,':',terminal_reason) FROM data_objectification_jobs WHERE id=${CIRCUIT_JOB};")" == "2:3:OPEN:CONSECUTIVE_ALL_FAILED_BATCHES" ]]; then
  pass "same-category all-failed chain opens only after the third failed batch"
else
  fail "circuit threshold or first-batch exemption is incorrect"
fi

PROJECT_OTHER="$(create_project "M3Y3-OTHER-${RUN_ID}")"; grant_admin "${PROJECT_OTHER}"
OTHER_SUM="'$(shasum -a 256 "${SOURCE_DIR}/healthy-other.txt" | awk '{print $1}')'"
OTHER_FILE="$(insert_file "${PROJECT_OTHER}" 'healthy-other.txt' "$(stat -f %z "${SOURCE_DIR}/healthy-other.txt")" "${OTHER_SUM}")"
OTHER_JOB="$(create_queue "${PROJECT_OTHER}" true SELECTED_PROJECTS 1 4294967296 2147483648)"
OTHER_RESULT="$(wait_job_terminal "${OTHER_JOB}")"
if [[ "$(json_value "${OTHER_RESULT}" "data['job']['jobStatus']")" == "COMPLETED" ]]; then
  pass "one project circuit does not block another queue job"
else
  fail "circuit incorrectly blocked another project"
fi

candidate_exec "UPDATE data_objectification_autopilot
  SET autopilot_status='PAUSED', operator_user_id=${ADMIN_ID}
  WHERE id=1;" >/dev/null
candidate_exec "UPDATE data_objectification_jobs
  SET autopilot_managed=1
  WHERE id=${CIRCUIT_JOB};" >/dev/null
RESET_CHILDREN_BEFORE="$(candidate_exec "SELECT COUNT(1)
  FROM data_objectification_jobs
  WHERE parent_job_id=${CIRCUIT_JOB} AND deleted=0;")"
RESET_RESPONSE="$(api_post "/api/data-steward/storage-objectification-queue/jobs/${CIRCUIT_JOB}:reset-circuit" '{"confirmed":true}')"
assert_ok "${RESET_RESPONSE}"
assert_safe "circuit reset" "${RESET_RESPONSE}"
RESET_CHILDREN_AFTER="$(candidate_exec "SELECT COUNT(1)
  FROM data_objectification_jobs
  WHERE parent_job_id=${CIRCUIT_JOB} AND deleted=0;")"
if [[ "${RESET_CHILDREN_BEFORE}" == "${RESET_CHILDREN_AFTER}" ]]; then
  pass "global pause prevents circuit reset from creating an autopilot continuation"
else
  fail "circuit reset bypassed the global autopilot pause"
fi

if [[ "${RUN_2GIB_STREAM_TEST}" == "true" ]]; then
  LARGE_FILE="${SOURCE_DIR}/large-2gib.bin"
  truncate -s 2147483648 "${LARGE_FILE}"
  LARGE_STAT_BEFORE="$(stat -f '%z:%m' "${LARGE_FILE}")"
  LARGE_CHECKSUM="$(shasum -a 256 "${LARGE_FILE}" | awk '{print $1}')"
  PROJECT_LARGE="$(create_project "M3Y3-LARGE-${RUN_ID}")"; grant_admin "${PROJECT_LARGE}"
  LARGE_FILE_ID="$(insert_file "${PROJECT_LARGE}" 'large-2gib.bin' 2147483648 "'${LARGE_CHECKSUM}'")"
  RSS_BEFORE="$(ps -o rss= -p "${CANDIDATE_PID}" | tr -d ' ')"
  LARGE_JOB="$(create_queue "${PROJECT_LARGE}" true SELECTED_PROJECTS 1 4294967296 2147483648)"
  MAX_RSS="${RSS_BEFORE:-0}"
  LARGE_RESULT=""
  for _ in {1..1200}; do
    current_rss="$(ps -o rss= -p "${CANDIDATE_PID}" 2>/dev/null | tr -d ' ')"
    [[ "${current_rss:-0}" -gt "${MAX_RSS}" ]] && MAX_RSS="${current_rss}"
    LARGE_RESULT="$(job_detail "${LARGE_JOB}")"
    status="$(json_value "${LARGE_RESULT}" "data['job']['jobStatus']")"
    [[ "${status}" =~ ^(COMPLETED|COMPLETED_WITH_FAILURES|FAILED)$ ]] && break
    sleep 1
  done
  RSS_DELTA=$((MAX_RSS - RSS_BEFORE))
  LARGE_ACTIVE="$(candidate_exec "SELECT COUNT(1) FROM data_file_object_versions WHERE file_id=${LARGE_FILE_ID} AND active=1 AND deleted=0 AND storage_state='OBJECT_STORED' AND size_bytes=2147483648 AND checksum='${LARGE_CHECKSUM}';")"
  LARGE_STAT_AFTER="$(stat -f '%z:%m' "${LARGE_FILE}")"
  if [[ "$(json_value "${LARGE_RESULT}" "data['job']['jobStatus']")" == "COMPLETED" ]] \
    && [[ "${LARGE_ACTIVE}" == "1" ]] \
    && [[ "${LARGE_STAT_BEFORE}" == "${LARGE_STAT_AFTER}" ]] \
    && [[ "${RSS_DELTA}" -lt 786432 ]]; then
    pass "2 GiB sparse file streamed with size/checksum verification and bounded JVM RSS"
  else
    fail "2 GiB streaming, integrity, immutability or RSS evidence failed"
  fi
  TICKET="$(api_post "/api/data-steward/assets/files/${LARGE_FILE_ID}/access-tickets" '{"action":"DOWNLOAD"}')"
  assert_ok "${TICKET}"
  ACCESS_URL="$(json_value "${TICKET}" "data['accessUrl']")"
  RANGE_CODE="$(curl -sS --connect-timeout 3 --max-time 120 -H 'Range: bytes=0-31' -o "${TMP_DIR}/large-range.bin" -w '%{http_code}' "${BASE_URL}${ACCESS_URL}")"
  if [[ "${RANGE_CODE}" == "206" && "$(stat -f %z "${TMP_DIR}/large-range.bin")" == "32" ]]; then
    pass "2 GiB object remains readable through controlled file-access Range"
  else
    fail "2 GiB controlled file-access Range failed"
  fi
  IDEMPOTENT="$(api_post "/api/data-steward/projects/${PROJECT_LARGE}/storage-migration-tasks" "{\"fileIds\":[${LARGE_FILE_ID}],\"targetProvider\":\"MINIO\"}")"
  assert_ok "${IDEMPOTENT}"
  if [[ "$(candidate_exec "SELECT COUNT(1) FROM data_file_object_versions WHERE file_id=${LARGE_FILE_ID} AND active=1 AND deleted=0;")" == "1" ]]; then
    pass "repeat execution preserves one active object version"
  else
    fail "repeat execution created duplicate active object versions"
  fi
else
  pass "2 GiB runtime branch explicitly skipped by RUN_2GIB_STREAM_TEST=false"
fi

AUDIT_COUNT="$(candidate_exec "SELECT COUNT(1) FROM core_audit_logs WHERE action_code IN ('storage.objectification.queue.failure-pool.retry','storage.objectification.queue.circuit.reset');")"
if [[ "${AUDIT_COUNT}" -ge 2 ]]; then
  pass "failure retry and circuit reset have audit records"
else
  fail "failure-pool control audit records are incomplete"
fi

if restore_candidate; then
  pass "candidate runtime restored after isolated MinIO validation"
else
  fail "candidate runtime restore failed"
fi
docker rm -f "${MINIO_CONTAINER}" >/dev/null 2>&1 || true
MINIO_STARTED=false
rm -rf "${SOURCE_DIR}"
mkdir -p "${SOURCE_DIR}"

if [[ "$(formal_runtime_now)" == "${FORMAL_RUNTIME_BEFORE}" ]] \
  && [[ "$(formal_db_now)" == "${FORMAL_DB_BEFORE}" ]] \
  && [[ "$(root_exec "SELECT CONCAT(COUNT(1),':',MAX(CAST(version AS UNSIGNED)),':',SHA2(GROUP_CONCAT(CONCAT_WS('|',installed_rank,version,script,checksum,success) ORDER BY installed_rank SEPARATOR '||'),256)) FROM ${FORMAL_DB}.flyway_schema_history WHERE version IS NOT NULL;")" == "${FORMAL_FLYWAY_BEFORE}" ]]; then
  pass "formal 8080, database snapshot and Flyway summary are unchanged"
else
  fail "formal runtime or database changed during candidate validation"
fi

if git ls-files --error-unmatch scripts/dev/check-m3y3-queue-continuation-failure-pool.sh >/dev/null 2>&1; then
  pass "M3Y-3 script is tracked"
else
  fail "M3Y-3 script is not tracked"
fi

printf '\nM3Y-3 result: PASS=%s FAIL=%s\n' "${PASS}" "${FAIL}"
if [[ "${FAIL}" -ne 0 ]]; then
  exit 1
fi
