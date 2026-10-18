#!/usr/bin/env bash
# M3Y-5A: object-primary invariant and logical directory isolated candidate smoke.
set -euo pipefail

INT_BE1_BASE_URL_EXPLICIT="${BASE_URL+x}"
INT_BE1_DB_CONTAINER_EXPLICIT="${DB_CONTAINER+x}"
INT_BE1_DB_NAME_EXPLICIT="${DB_NAME+x}"
INT_BE1_DB_USER_EXPLICIT="${DB_USER+x}"
INT_BE1_DB_PASSWORD_EXPLICIT="${DB_PASSWORD+x}"
ROOT_DIR="$(cd "$(dirname "$0")/../.." && pwd)"
SCRIPT_DIR="${ROOT_DIR}/scripts/dev"
BASE_URL="${BASE_URL:-http://127.0.0.1:18184}"
STATE_DIR="${INT_BE1_STATE_DIR:-/tmp/delivery-m3y5a-runtime}"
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
# shellcheck source=scripts/dev/lib/int-be1-candidate-db.sh
source "${SCRIPT_DIR}/lib/int-be1-candidate-db.sh"

# Fail closed before traps, fixtures or SQL: the requested candidate must own the isolated schema.
int_be1_bind_candidate_db

PASS=0
FAIL=0
RUN_ID="$(date +%Y%m%d%H%M%S)_$$"
TMP_DIR="$(mktemp -d /tmp/delivery-m3y5a.XXXXXX)"
MINIO_CONTAINER="delivery-m3y5a-minio-$$"
MINIO_STARTED=false
CLEANED=false
TOKEN=""
PROJECT_ID=""
SECOND_PROJECT_ID=""
ORIGINAL_CANDIDATE_SCREEN="${CANDIDATE_SCREEN}"
CANDIDATE_HOME="$(dirname "${STATE_FILE}")"
ORIGINAL_LAUNCHER="${CANDIDATE_HOME}/start-candidate.sh"
MINIO_ENV_FILE="${TMP_DIR}/minio.env"
CANDIDATE_LAUNCHER="${TMP_DIR}/start-m3y5a-candidate.sh"
FORMAL_RUNTIME_BEFORE=""
FORMAL_FLYWAY_BEFORE=""
FORMAL_518_BEFORE=""
FORMAL_AUTOPILOT_BEFORE=""
FORMAL_AUDIT_BEFORE=""
STATIC_BEFORE=""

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

process_jar() {
  local pid="$1"
  PID_VALUE="${pid}" python3 - <<'PY'
import os
import shlex
import subprocess

pid = os.environ["PID_VALUE"]
command = subprocess.check_output(["ps", "-p", pid, "-o", "command="], text=True).strip()
parts = shlex.split(command)
print(parts[parts.index("-jar") + 1])
PY
}

formal_runtime() {
  local pid jar sha
  pid="$(listener_pid 8080)"
  jar=""
  sha=""
  [[ -n "${pid}" ]] && jar="$(process_jar "${pid}" 2>/dev/null || true)"
  [[ -n "${jar}" && -f "${jar}" ]] && sha="$(shasum -a 256 "${jar}" | awk '{print $1}')"
  printf '%s|%s|%s' "${pid}" "${jar}" "${sha}"
}

formal_flyway() {
  root_exec "SELECT CONCAT(COUNT(1), ':', MAX(CAST(version AS UNSIGNED)), ':',
    SHA2(GROUP_CONCAT(CONCAT_WS('|',installed_rank,version,script,checksum,success)
      ORDER BY installed_rank SEPARATOR '||'),256))
    FROM ${FORMAL_DB}.flyway_schema_history WHERE version IS NOT NULL;"
}

formal_518_snapshot() {
  root_exec "SELECT SHA2(CONCAT_WS('|',
    (SELECT COUNT(1) FROM ${FORMAL_DB}.data_file_resources WHERE project_id=518),
    (SELECT COUNT(1) FROM ${FORMAL_DB}.data_storage_reconciliation_batches WHERE project_id=518),
    (SELECT COUNT(1) FROM ${FORMAL_DB}.data_storage_reconciliation_executions WHERE project_id=518),
    (SELECT COUNT(1) FROM ${FORMAL_DB}.core_projects WHERE id=518)
  ),256);"
}

formal_audit_snapshot() {
  root_exec "SELECT CONCAT_WS(':',
    (SELECT COUNT(1) FROM ${FORMAL_DB}.core_audit_logs
      WHERE action_code='core.auth.login'),
    (SELECT COALESCE(MAX(id),0) FROM ${FORMAL_DB}.core_audit_logs
      WHERE action_code='core.auth.login'),
    (SELECT SHA2(COALESCE(GROUP_CONCAT(CONCAT_WS('|',
        id,project_id,module_code,action_code,target_type,target_id,
        operator_id,trace_id,details_hash,created_stamp)
      ORDER BY id SEPARATOR '||'),''),256)
      FROM (SELECT id,COALESCE(project_id,'') AS project_id,module_code,action_code,
          target_type,COALESCE(target_id,'') AS target_id,
          COALESCE(operator_id,'') AS operator_id,COALESCE(trace_id,'') AS trace_id,
          SHA2(COALESCE(CAST(details_json AS CHAR),''),256) AS details_hash,
          DATE_FORMAT(created_at,'%Y-%m-%d %H:%i:%s') AS created_stamp
        FROM ${FORMAL_DB}.core_audit_logs
        WHERE action_code='core.auth.login'
        ORDER BY id DESC LIMIT 20) recent)
  );"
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

wait_minio() {
  for _ in {1..60}; do
    if curl -fsS --connect-timeout 1 --max-time 2 \
      "http://127.0.0.1:${MINIO_PORT}/minio/health/live" >/dev/null 2>&1; then
      return 0
    fi
    sleep 1
  done
  return 1
}

cleanup() {
  set +e
  if [[ "${MINIO_STARTED}" == "true" ]]; then
    docker rm -f "${MINIO_CONTAINER}" >/dev/null 2>&1 || true
    MINIO_STARTED=false
  fi
  if [[ "${CLEANED}" == "false" && -f "${STATE_FILE}" ]]; then
    BASE_URL="${BASE_URL}" CANDIDATE_PORT="${CANDIDATE_PORT}" \
      INT_BE1_STATE_DIR="${STATE_DIR}" INT_BE1_STATE_FILE="${STATE_FILE}" \
      bash "${SCRIPT_DIR}/check-int-be1-unified-backend.sh" cleanup >/dev/null 2>&1 || true
    CLEANED=true
  fi
  rm -rf "${TMP_DIR}"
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
    "all": all,
    "any": any,
    "bool": bool,
    "int": int,
    "str": str,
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

assert_not_ok() {
  RESPONSE="$1" python3 - <<'PY'
import json
import os
payload = json.loads(os.environ["RESPONSE"])
assert payload.get("code") != "OK", payload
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
    r'"secret"\s*:', r"\bselect\s+.+\s+from\b", r"\binsert\s+into\b",
    r"\bupdate\s+.+\s+set\b", r"\bdelete\s+from\b", r"raw db row", r"raw row",
]
for pattern in patterns:
    if re.search(pattern, payload, re.IGNORECASE | re.DOTALL):
        raise AssertionError(f"{os.environ['LABEL']}: {pattern}")
PY
}

api_get_as() {
  curl -sS --connect-timeout 3 --max-time 60 "${BASE_URL}$2" \
    -H "Authorization: Bearer $1"
}

api_post_as() {
  curl -sS --connect-timeout 3 --max-time 90 -X POST "${BASE_URL}$2" \
    -H "Authorization: Bearer $1" -H 'Content-Type: application/json' -d "${3:-{}}"
}

api_patch_as() {
  curl -sS --connect-timeout 3 --max-time 90 -X PATCH "${BASE_URL}$2" \
    -H "Authorization: Bearer $1" -H 'Content-Type: application/json' -d "${3:-{}}"
}

api_upload_as() {
  local token="$1" project_id="$2" parent_path="$3" source_file="$4" upload_name="$5"
  curl -sS --connect-timeout 3 --max-time 120 -X POST \
    "${BASE_URL}/api/data-steward/projects/${project_id}/nas/files:upload" \
    -H "Authorization: Bearer ${token}" \
    -F "parentPath=${parent_path}" -F 'fileKind=DOCUMENT' -F 'versionNo=V1' \
    -F "file=@${source_file};filename=${upload_name};type=text/plain"
}

api_get() {
  api_get_as "${TOKEN}" "$1"
}

api_post() {
  api_post_as "${TOKEN}" "$1" "${2:-{}}"
}

api_patch() {
  api_patch_as "${TOKEN}" "$1" "${2:-{}}"
}

login() {
  local username="$1" password="$2" response
  response="$(curl -sS --connect-timeout 3 --max-time 30 -X POST \
    "${BASE_URL}/api/core/auth/login" -H 'Content-Type: application/json' \
    -d "{\"username\":\"${username}\",\"password\":\"${password}\"}")"
  assert_ok "${response}"
  json_value "${response}" "data['accessToken']"
}

formal_autopilot_status() {
  root_exec "SELECT COALESCE(
    (SELECT autopilot_status FROM ${FORMAL_DB}.data_objectification_autopilot WHERE id=1 LIMIT 1),
    '__MISSING__');"
}

create_project() {
  local code="$1" name="$2" payload response
  payload="$(PROJECT_CODE="${code}" PROJECT_NAME="${name}" python3 - <<'PY'
import json
import os
print(json.dumps({
    "code": os.environ["PROJECT_CODE"],
    "name": os.environ["PROJECT_NAME"],
    "industryType": "BUILDING_MEP",
    "projectStage": "PREPARATION",
    "projectManagerName": "M3Y-5A Candidate",
    "ownerOrgName": "Isolated Candidate",
    "assetSource": "MANUAL",
}, ensure_ascii=False))
PY
)"
  response="$(api_post '/api/data-steward/assets/projects:lifecycle-create' "${payload}")"
  assert_ok "${response}"
  assert_safe "project lifecycle response" "${response}"
  json_value "${response}" "data['projectId']"
}

object_count() {
  docker exec "${MINIO_CONTAINER}" sh -c \
    "set -- /data/${MINIO_BUCKET}/objects/*/*/xl.meta; if [ -e \"\$1\" ]; then printf '%s' \"\$#\"; else printf 0; fi"
}

object_invariant() {
  local project_id="$1" file_id="$2"
  candidate_exec "SELECT CONCAT_WS('|',version.id,object.id,object.bucket,object.object_key,
      version.checksum,version.size_bytes,version.active,version.storage_state)
    FROM data_file_object_versions version
    JOIN data_storage_objects object ON object.id=version.storage_object_id AND object.deleted=0
    JOIN data_file_resources file ON file.id=version.file_id AND file.deleted=0
    WHERE file.project_id=${project_id} AND file.id=${file_id}
      AND version.active=1 AND version.deleted=0 LIMIT 1;"
}

printf 'M3Y-5A isolated object-primary and logical-directory smoke\n'
cd "${ROOT_DIR}"

FORMAL_LOGIN_PATTERN='127\.0\.0\.1:8080/api/core/auth/'"login"
if rg -n -- "${FORMAL_LOGIN_PATTERN}" "$0" >/dev/null; then
  fail "M3Y-5A script contains a formal login request"
  exit 1
fi

FORMAL_RUNTIME_BEFORE="$(formal_runtime)"
FORMAL_FLYWAY_BEFORE="$(formal_flyway)"
FORMAL_518_BEFORE="$(formal_518_snapshot)"
FORMAL_AUTOPILOT_BEFORE="$(formal_autopilot_status)"
FORMAL_AUDIT_BEFORE="$(formal_audit_snapshot)"
STATIC_BEFORE="$(static_snapshot)"
if [[ -z "${FORMAL_AUTOPILOT_BEFORE}" || "${FORMAL_AUTOPILOT_BEFORE}" == "__MISSING__" \
  || -z "${FORMAL_AUDIT_BEFORE}" ]]; then
  fail "formal read-only snapshot is incomplete"
  exit 1
fi

if [[ "$(candidate_exec "SELECT COUNT(1) FROM flyway_schema_history WHERE version='55' AND success=1;")" == "1" ]] \
  && [[ "$(candidate_exec "SELECT COUNT(1) FROM information_schema.tables WHERE table_schema=DATABASE() AND table_name='data_project_storage_workspaces';")" == "1" ]] \
  && [[ "$(candidate_exec "SELECT COUNT(1) FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='data_file_resources' AND column_name IN ('logical_directory_id','logical_quarantine_record_id');")" == "2" ]]; then
  pass "V55 is applied only to the isolated candidate schema"
else
  fail "V55 isolated migration is incomplete"
  exit 1
fi

MINIO_PORT="$(python3 - <<'PY'
import socket
with socket.socket() as sock:
    sock.bind(("127.0.0.1", 0))
    print(sock.getsockname()[1])
PY
)"
MINIO_ACCESS_KEY="m3y5acandidate"
MINIO_SECRET_KEY="m3y5a-candidate-${RUN_ID}"
MINIO_BUCKET="m3y5a-candidate-smoke"
printf '%s\n' \
  'DELIVERY_MINIO_ENABLED=true' \
  "DELIVERY_MINIO_ENDPOINT=http://127.0.0.1:${MINIO_PORT}" \
  "DELIVERY_MINIO_ACCESS_KEY=${MINIO_ACCESS_KEY}" \
  "DELIVERY_MINIO_SECRET_KEY=${MINIO_SECRET_KEY}" \
  "DELIVERY_MINIO_DEFAULT_BUCKET=${MINIO_BUCKET}" >"${MINIO_ENV_FILE}"
chmod 600 "${MINIO_ENV_FILE}"
docker run -d --name "${MINIO_CONTAINER}" -p "127.0.0.1:${MINIO_PORT}:9000" \
  -e MINIO_ROOT_USER="${MINIO_ACCESS_KEY}" -e MINIO_ROOT_PASSWORD="${MINIO_SECRET_KEY}" \
  "${MINIO_IMAGE}" server /data --address :9000 >/dev/null
MINIO_STARTED=true
wait_minio || { fail "one-time MinIO failed to start"; exit 1; }

awk -v env_file="${MINIO_ENV_FILE}" '
  NR == 1 { print; printf "export DELIVERY_LOCAL_MINIO_ENV_FILE=\"%s\"\n", env_file; next }
  { print }
' "${ORIGINAL_LAUNCHER}" >"${CANDIDATE_LAUNCHER}"
chmod 700 "${CANDIDATE_LAUNCHER}"
screen -S "${ORIGINAL_CANDIDATE_SCREEN}" -X quit >/dev/null 2>&1 || true
stop_pid "${CANDIDATE_PID}"
screen -dmS "${ORIGINAL_CANDIDATE_SCREEN}" "${CANDIDATE_LAUNCHER}"
wait_health || { fail "candidate ${CANDIDATE_PORT} failed to restart with one-time MinIO"; exit 1; }
replace_candidate_pid "$(listener_pid "${CANDIDATE_PORT}")"
pass "candidate ${CANDIDATE_PORT} uses the isolated schema, restricted account and one-time MinIO"

TOKEN="$(login "${ADMIN_USER}" "${ADMIN_PASSWORD}")"
PROJECT_CODE="M3Y5A-${RUN_ID//_/-}"
PROJECT_NAME="M3Y-5A 对象主存候选项目"
PROJECT_ID="$(create_project "${PROJECT_CODE}" "${PROJECT_NAME}")"
ROOT_DIRECTORY_ID="$(candidate_exec "SELECT root_directory_id FROM data_project_storage_workspaces WHERE project_id=${PROJECT_ID} AND deleted=0;")"
ROOT_COUNTS="$(candidate_exec "SELECT CONCAT(
    (SELECT COUNT(1) FROM masterdata_section_nodes WHERE project_id=${PROJECT_ID} AND parent_id IS NULL AND deleted=0),':',
    (SELECT COUNT(1) FROM data_nas_directory_records WHERE project_id=${PROJECT_ID} AND parent_id IS NULL AND root_node=1 AND directory_mode='LOGICAL_OBJECT' AND status='ACTIVE' AND deleted=0),':',
    (SELECT COUNT(1) FROM data_project_storage_workspaces WHERE project_id=${PROJECT_ID} AND storage_mode='OBJECT_PRIMARY' AND workspace_status='READY' AND deleted=0),':',
    (SELECT IF(COUNT(1)>0,1,0) FROM core_user_project_roles roles JOIN core_roles role ON role.id=roles.role_id WHERE roles.project_id=${PROJECT_ID} AND role.code='PROJECT_ADMIN' AND roles.deleted=0),':',
    (SELECT COUNT(1) FROM data_asset_project_path_mappings WHERE project_id=${PROJECT_ID} AND deleted=0));")"
if [[ "${ROOT_COUNTS}" == "1:1:1:1:0" && -n "${ROOT_DIRECTORY_ID}" ]]; then
  pass "new project atomically has admin role, section root, logical root and object workspace without NAS mapping"
else
  fail "new project initialization invariant failed"
  exit 1
fi

PROJECT_OBJECTS_AFTER_CREATE="$(object_count)"
if [[ "${PROJECT_OBJECTS_AFTER_CREATE}" == "1" ]] \
  && [[ "$(candidate_exec "SELECT COUNT(1) FROM data_project_storage_workspaces workspace JOIN data_storage_objects object ON object.id=workspace.marker_storage_object_id WHERE workspace.project_id=${PROJECT_ID} AND object.object_key REGEXP '^objects/[0-9a-f]{2}/[0-9a-f]{32}$' AND object.storage_state='OBJECT_STORED';")" == "1" ]]; then
  pass "project workspace marker is a verified opaque object"
else
  fail "project workspace marker is missing or non-opaque"
fi

UNCONFIRMED_DIR="$(api_post "/api/data-steward/projects/${PROJECT_ID}/logical-directories" \
  "{\"parentDirectoryId\":${ROOT_DIRECTORY_ID},\"name\":\"未确认目录\",\"confirmed\":false}" || true)"
if assert_not_ok "${UNCONFIRMED_DIR}" \
  && [[ "$(json_value "${UNCONFIRMED_DIR}" "payload.get('code')")" == "LOGICAL_DIRECTORY_CONFIRM_REQUIRED" ]]; then
  pass "logical directory writes require confirmed=true"
else
  fail "unconfirmed logical directory write was not rejected"
fi

DESIGN_DIR_RESPONSE="$(api_post "/api/data-steward/projects/${PROJECT_ID}/logical-directories" \
  "{\"parentDirectoryId\":${ROOT_DIRECTORY_ID},\"name\":\"设计资料\",\"sortOrder\":10,\"confirmed\":true}")"
ARCHIVE_DIR_RESPONSE="$(api_post "/api/data-steward/projects/${PROJECT_ID}/logical-directories" \
  "{\"parentDirectoryId\":${ROOT_DIRECTORY_ID},\"name\":\"归档区\",\"sortOrder\":20,\"confirmed\":true}")"
assert_ok "${DESIGN_DIR_RESPONSE}"
assert_ok "${ARCHIVE_DIR_RESPONSE}"
assert_safe "logical directory create" "${DESIGN_DIR_RESPONSE}${ARCHIVE_DIR_RESPONSE}"
DESIGN_DIR_ID="$(json_value "${DESIGN_DIR_RESPONSE}" "data['directoryId']")"
ARCHIVE_DIR_ID="$(json_value "${ARCHIVE_DIR_RESPONSE}" "data['directoryId']")"
COMPAT_DIR_RESPONSE="$(api_post "/api/data-steward/projects/${PROJECT_ID}/nas/directories" \
  '{"parentPath":"","name":"兼容入口目录","confirmed":true}')"
assert_ok "${COMPAT_DIR_RESPONSE}"
assert_safe "compatible logical directory create" "${COMPAT_DIR_RESPONSE}"
if [[ "$(object_count)" == "${PROJECT_OBJECTS_AFTER_CREATE}" ]] \
  && [[ "$(candidate_exec "SELECT COUNT(1) FROM data_nas_directory_records WHERE project_id=${PROJECT_ID} AND directory_mode='LOGICAL_OBJECT' AND status='ACTIVE' AND deleted=0;")" == "4" ]]; then
  pass "logical folder creation writes MySQL only and creates no NAS mapping or MinIO empty object"
else
  fail "logical folder creation changed object count or directory count"
fi

DIR_LIST="$(api_get "/api/data-steward/projects/${PROJECT_ID}/logical-directories")"
assert_ok "${DIR_LIST}"
assert_safe "logical directory list" "${DIR_LIST}"
if [[ "$(json_value "${DIR_LIST}" "sum(1 for row in data if row['root']) == 1 and any(row['name'] == '设计资料' for row in data)")" == "true" ]]; then
  pass "logical directory API returns one stable root and project-relative display paths"
else
  fail "logical directory list is incomplete"
fi

WRITE_STATUS="$(api_get "/api/data-steward/projects/${PROJECT_ID}/nas/write-trial?directoryPath=%E8%AE%BE%E8%AE%A1%E8%B5%84%E6%96%99")"
assert_ok "${WRITE_STATUS}"
assert_safe "object-primary write status" "${WRITE_STATUS}"
if [[ "$(json_value "${WRITE_STATUS}" "data['writeMode'] == 'OBJECT_PRIMARY_LOGICAL' and data['objectPrimaryReady'] is True and data['canUploadObject'] is True")" == "true" ]]; then
  pass "file manager contract distinguishes object-primary logical writes from NAS trial writes"
else
  fail "file manager object-primary write status is incorrect"
fi

SOURCE_FILE="${TMP_DIR}/source.txt"
printf 'M3Y-5A isolated object-primary payload %s\n' "${RUN_ID}" >"${SOURCE_FILE}"
SOURCE_SNAPSHOT_BEFORE="$(stat -f '%z:%m' "${SOURCE_FILE}")"
UPLOAD_NAME="object-primary-${RUN_ID}.txt"
UPLOAD_RESPONSE="$(api_upload_as "${TOKEN}" "${PROJECT_ID}" "设计资料" "${SOURCE_FILE}" "${UPLOAD_NAME}")"
assert_ok "${UPLOAD_RESPONSE}"
assert_safe "object-primary upload" "${UPLOAD_RESPONSE}"
FILE_ID="$(json_value "${UPLOAD_RESPONSE}" "data['fileId']")"
if [[ "$(json_value "${UPLOAD_RESPONSE}" "data['storageStatus'] == 'OBJECT_STORED' and bool(data['assetUuid']) and bool(data['checksum'])")" == "true" ]] \
  && [[ "$(candidate_exec "SELECT COUNT(1) FROM data_file_resources file JOIN data_file_object_versions version ON version.file_id=file.id AND version.active=1 AND version.deleted=0 JOIN data_storage_objects object ON object.id=version.storage_object_id AND object.deleted=0 WHERE file.id=${FILE_ID} AND file.project_id=${PROJECT_ID} AND file.logical_directory_id=${DESIGN_DIR_ID} AND file.asset_uuid IS NOT NULL AND version.storage_state='OBJECT_STORED' AND version.checksum=file.checksum AND version.size_bytes=file.size_bytes;")" == "1" ]]; then
  pass "upload creates asset UUID, logical relation, storage object and one active verified object version"
else
  fail "object-primary upload relation is incomplete"
  exit 1
fi

OBJECT_KEY_SAFE="$(candidate_exec "SELECT COUNT(1) FROM data_file_object_versions version JOIN data_storage_objects object ON object.id=version.storage_object_id JOIN data_file_resources file ON file.id=version.file_id WHERE file.id=${FILE_ID} AND object.object_key REGEXP '^objects/[0-9a-f]{2}/[0-9a-f]{32}$' AND object.object_key NOT LIKE CONCAT('%',file.original_name,'%') AND object.object_key NOT LIKE CONCAT('%',file.project_id,'%');")"
if [[ "${OBJECT_KEY_SAFE}" == "1" && "$(object_count)" == "$((PROJECT_OBJECTS_AFTER_CREATE + 1))" ]]; then
  pass "new file object key is opaque and contains no project or file business identifier"
else
  fail "new file object key is not opaque"
fi

INVARIANT_BASE="$(object_invariant "${PROJECT_ID}" "${FILE_ID}")"
VERSION_COUNT_BASE="$(candidate_exec "SELECT COUNT(1) FROM data_file_object_versions WHERE file_id=${FILE_ID} AND deleted=0;")"
RETRY_RESPONSE="$(api_upload_as "${TOKEN}" "${PROJECT_ID}" "设计资料" "${SOURCE_FILE}" "${UPLOAD_NAME}")"
assert_ok "${RETRY_RESPONSE}"
assert_safe "idempotent upload" "${RETRY_RESPONSE}"
if [[ "$(json_value "${RETRY_RESPONSE}" "data['fileId']")" == "${FILE_ID}" ]] \
  && [[ "$(candidate_exec "SELECT COUNT(1) FROM data_file_object_versions WHERE file_id=${FILE_ID} AND deleted=0;")" == "${VERSION_COUNT_BASE}" ]] \
  && [[ "$(object_count)" == "$((PROJECT_OBJECTS_AFTER_CREATE + 1))" ]]; then
  pass "repeated upload is idempotent and creates no duplicate file, version or object"
else
  fail "repeated upload produced duplicate state"
fi

UNCONFIRMED_RENAME="$(api_patch "/api/data-steward/projects/${PROJECT_ID}/nas/files/${FILE_ID}:rename" \
  '{"newName":"not-allowed.txt","confirmed":false}' || true)"
if assert_not_ok "${UNCONFIRMED_RENAME}"; then
  pass "object file logical rename requires explicit confirmation"
else
  fail "unconfirmed object rename was accepted"
fi

RENAMED_FILE="renamed-object-${RUN_ID}.txt"
RENAME_RESPONSE="$(api_patch "/api/data-steward/projects/${PROJECT_ID}/nas/files/${FILE_ID}:rename" \
  "{\"newName\":\"${RENAMED_FILE}\",\"confirmed\":true}")"
assert_ok "${RENAME_RESPONSE}"
assert_safe "object file rename" "${RENAME_RESPONSE}"
if [[ "$(object_invariant "${PROJECT_ID}" "${FILE_ID}")" == "${INVARIANT_BASE}" ]] \
  && [[ "$(candidate_exec "SELECT COUNT(1) FROM data_file_resources WHERE id=${FILE_ID} AND original_name='${RENAMED_FILE}' AND logical_path=CONCAT('设计资料/','${RENAMED_FILE}');")" == "1" ]]; then
  pass "object file rename changes only business name and keeps version, object, key and checksum unchanged"
else
  fail "object invariant changed during logical rename"
fi

MOVE_RESPONSE="$(api_post "/api/data-steward/projects/${PROJECT_ID}/nas/files/${FILE_ID}:move" \
  '{"targetDirectory":"归档区","confirmed":true}')"
assert_ok "${MOVE_RESPONSE}"
assert_safe "object file move" "${MOVE_RESPONSE}"
if [[ "$(object_invariant "${PROJECT_ID}" "${FILE_ID}")" == "${INVARIANT_BASE}" ]] \
  && [[ "$(candidate_exec "SELECT COUNT(1) FROM data_file_resources WHERE id=${FILE_ID} AND logical_directory_id=${ARCHIVE_DIR_ID} AND logical_path=CONCAT('归档区/','${RENAMED_FILE}');")" == "1" ]]; then
  pass "object file move changes only logical directory and keeps object identity unchanged"
else
  fail "object invariant changed during logical move"
fi

OBJECT_COUNT_BEFORE_COPY="$(object_count)"
STORAGE_ROWS_BEFORE_COPY="$(candidate_exec "SELECT COUNT(1) FROM data_storage_objects WHERE deleted=0;")"
COPY_NAME="copied-object-${RUN_ID}.txt"
COPY_KEY="m3y5c-copy-${RUN_ID}"
COPY_PAYLOAD="{\"targetDirectory\":\"设计资料\",\"targetName\":\"${COPY_NAME}\",\"idempotencyKey\":\"${COPY_KEY}\",\"confirmed\":true}"
COPY_RESPONSE="$(api_post "/api/data-steward/projects/${PROJECT_ID}/nas/files/${FILE_ID}:copy" "${COPY_PAYLOAD}")"
assert_ok "${COPY_RESPONSE}"
assert_safe "object file copy" "${COPY_RESPONSE}"
COPIED_FILE_ID="$(json_value "${COPY_RESPONSE}" "data['fileId']")"
COPY_RETRY="$(api_post "/api/data-steward/projects/${PROJECT_ID}/nas/files/${FILE_ID}:copy" "${COPY_PAYLOAD}")"
assert_ok "${COPY_RETRY}"
assert_safe "idempotent object file copy" "${COPY_RETRY}"
COPY_RELATION="$(candidate_exec "SELECT CONCAT_WS('|',
    source_version.storage_object_id,target_version.storage_object_id,
    source_version.id<>target_version.id,source.id<>target.id,
    target.logical_directory_id,target.original_name,origin.target_file_id
  )
  FROM data_file_resources source
  JOIN data_file_object_versions source_version
    ON source_version.file_id=source.id AND source_version.active=1 AND source_version.deleted=0
  JOIN data_file_copy_origins origin
    ON origin.project_id=source.project_id AND origin.source_file_id=source.id
   AND origin.idempotency_key='${COPY_KEY}'
  JOIN data_file_resources target ON target.id=origin.target_file_id
  JOIN data_file_object_versions target_version
    ON target_version.id=origin.target_object_version_id AND target_version.file_id=target.id
  WHERE source.id=${FILE_ID};")"
if [[ "${COPIED_FILE_ID}" == "$(json_value "${COPY_RETRY}" "data['fileId']")" ]] \
  && [[ "${COPY_RELATION}" == *"|1|1|${DESIGN_DIR_ID}|${COPY_NAME}|${COPIED_FILE_ID}" ]] \
  && [[ "$(object_count)" == "${OBJECT_COUNT_BEFORE_COPY}" ]] \
  && [[ "$(candidate_exec "SELECT COUNT(1) FROM data_storage_objects WHERE deleted=0;")" == "${STORAGE_ROWS_BEFORE_COPY}" ]] \
  && [[ "$(candidate_exec "SELECT COUNT(1) FROM data_file_copy_origins WHERE project_id=${PROJECT_ID} AND idempotency_key='${COPY_KEY}';")" == "1" ]]; then
  pass "object copy creates an independent ledger and revision while reusing one immutable object"
  pass "object copy is idempotent and writes no duplicate MinIO bytes or storage-object rows"
else
  fail "object copy identity, idempotency or zero-byte-copy invariant failed"
fi

COPIED_TICKET="$(api_post "/api/data-steward/assets/files/${COPIED_FILE_ID}/access-tickets" '{"action":"DOWNLOAD"}')"
assert_ok "${COPIED_TICKET}"
assert_safe "copied object access ticket" "${COPIED_TICKET}"
COPIED_ACCESS_URL="$(json_value "${COPIED_TICKET}" "data['accessUrl']")"
COPIED_DOWNLOAD_FILE="${TMP_DIR}/copied-downloaded.txt"
COPIED_DOWNLOAD_CODE="$(curl -sS --connect-timeout 3 --max-time 60 \
  -o "${COPIED_DOWNLOAD_FILE}" -w '%{http_code}' "${BASE_URL}${COPIED_ACCESS_URL}")"
if [[ "${COPIED_DOWNLOAD_CODE}" == "200" ]] && cmp -s "${SOURCE_FILE}" "${COPIED_DOWNLOAD_FILE}"; then
  pass "copied ledger resolves the shared immutable object through controlled access"
else
  fail "copied ledger could not read its shared immutable object"
fi

TICKET_RESPONSE="$(api_post "/api/data-steward/assets/files/${FILE_ID}/access-tickets" '{"action":"DOWNLOAD"}')"
assert_ok "${TICKET_RESPONSE}"
assert_safe "object access ticket" "${TICKET_RESPONSE}"
ACCESS_URL="$(json_value "${TICKET_RESPONSE}" "data['accessUrl']")"
DOWNLOAD_FILE="${TMP_DIR}/downloaded.txt"
DOWNLOAD_CODE="$(curl -sS --connect-timeout 3 --max-time 60 -o "${DOWNLOAD_FILE}" -w '%{http_code}' "${BASE_URL}${ACCESS_URL}")"
if [[ "${DOWNLOAD_CODE}" == "200" ]] && cmp -s "${SOURCE_FILE}" "${DOWNLOAD_FILE}"; then
  pass "renamed and moved object file remains readable through controlled file-access"
else
  fail "controlled object read failed after logical operations"
fi

QUARANTINE_RESPONSE="$(api_post "/api/data-steward/projects/${PROJECT_ID}/nas/files/${FILE_ID}:quarantine" \
  '{"reason":"M3Y-5A isolated soft delete","confirmed":true}')"
assert_ok "${QUARANTINE_RESPONSE}"
assert_safe "object file quarantine" "${QUARANTINE_RESPONSE}"
QUARANTINE_ID="$(json_value "${QUARANTINE_RESPONSE}" "data['quarantineRecordId']")"
if [[ "$(object_invariant "${PROJECT_ID}" "${FILE_ID}")" == "${INVARIANT_BASE}" ]] \
  && [[ "$(candidate_exec "SELECT COUNT(1) FROM data_file_resources WHERE id=${FILE_ID} AND process_status='QUARANTINED' AND logical_quarantine_record_id=${QUARANTINE_ID};")" == "1" ]]; then
  pass "soft delete records a scoped tombstone and does not delete the MinIO object"
else
  fail "object file soft delete changed object identity or lost tombstone scope"
fi

RESTORE_RESPONSE="$(api_post "/api/data-steward/projects/${PROJECT_ID}/nas/quarantine/${QUARANTINE_ID}:restore?confirmed=true" '{}')"
assert_ok "${RESTORE_RESPONSE}"
assert_safe "object file restore" "${RESTORE_RESPONSE}"
if [[ "$(object_invariant "${PROJECT_ID}" "${FILE_ID}")" == "${INVARIANT_BASE}" ]] \
  && [[ "$(candidate_exec "SELECT COUNT(1) FROM data_file_resources WHERE id=${FILE_ID} AND process_status='PROCESSED' AND logical_quarantine_record_id IS NULL;")" == "1" ]]; then
  pass "restore clears only its logical tombstone and leaves the object unchanged"
else
  fail "object file restore changed object identity"
fi

TREE_DIR_RESPONSE="$(api_post "/api/data-steward/projects/${PROJECT_ID}/logical-directories" \
  "{\"parentDirectoryId\":${ROOT_DIRECTORY_ID},\"name\":\"待回收目录\",\"confirmed\":true}")"
assert_ok "${TREE_DIR_RESPONSE}"
TREE_FILE="${TMP_DIR}/tree-file.txt"
printf 'M3Y-5A directory tombstone fixture\n' >"${TREE_FILE}"
TREE_UPLOAD="$(api_upload_as "${TOKEN}" "${PROJECT_ID}" "待回收目录" "${TREE_FILE}" "tree-${RUN_ID}.txt")"
assert_ok "${TREE_UPLOAD}"
TREE_FILE_ID="$(json_value "${TREE_UPLOAD}" "data['fileId']")"
TREE_INVARIANT="$(object_invariant "${PROJECT_ID}" "${TREE_FILE_ID}")"
TREE_QUARANTINE="$(api_post "/api/data-steward/projects/${PROJECT_ID}/nas/directories:quarantine" \
  '{"sourcePath":"待回收目录","reason":"M3Y-5A directory tombstone","confirmed":true}')"
assert_ok "${TREE_QUARANTINE}"
TREE_QUARANTINE_ID="$(json_value "${TREE_QUARANTINE}" "data['quarantineRecordId']")"
TREE_RESTORE="$(api_post "/api/data-steward/projects/${PROJECT_ID}/nas/quarantine/${TREE_QUARANTINE_ID}:restore?confirmed=true" '{}')"
assert_ok "${TREE_RESTORE}"
if [[ "$(object_invariant "${PROJECT_ID}" "${TREE_FILE_ID}")" == "${TREE_INVARIANT}" ]] \
  && [[ "$(candidate_exec "SELECT CONCAT(directory.status,':',file.process_status,':',directory.quarantine_record_id IS NULL,':',file.logical_quarantine_record_id IS NULL) FROM data_file_resources file JOIN data_nas_directory_records directory ON directory.id=file.logical_directory_id WHERE file.id=${TREE_FILE_ID};")" == "ACTIVE:PROCESSED:1:1" ]]; then
  pass "directory quarantine and restore are scoped logical changes with no object rewrite"
else
  fail "directory tombstone restore did not preserve object state"
fi

SECOND_PROJECT_CODE="M3Y5B-${RUN_ID//_/-}"
SECOND_PROJECT_ID="$(create_project "${SECOND_PROJECT_CODE}" "M3Y-5A 跨项目隔离候选")"
SECOND_ROOT_ID="$(candidate_exec "SELECT root_directory_id FROM data_project_storage_workspaces WHERE project_id=${SECOND_PROJECT_ID} AND deleted=0;")"
CROSS_FILE="$(api_post "/api/data-steward/projects/${SECOND_PROJECT_ID}/nas/files/${FILE_ID}:move" \
  '{"targetDirectory":"","confirmed":true}' || true)"
CROSS_DIR="$(api_patch "/api/data-steward/projects/${PROJECT_ID}/logical-directories/${DESIGN_DIR_ID}" \
  "{\"parentDirectoryId\":${SECOND_ROOT_ID},\"confirmed\":true}" || true)"
if assert_not_ok "${CROSS_FILE}" && assert_not_ok "${CROSS_DIR}"; then
  pass "cross-project file and directory identifiers are rejected server-side"
else
  fail "cross-project logical operation was accepted"
fi
assert_safe "cross-project denials" "${CROSS_FILE}${CROSS_DIR}"

VIEWER_USER="m3y5a.viewer.${RUN_ID}"
VIEWER_PASSWORD="M3Y5AViewer@123"
ENGINEER_USER="m3y5a.engineer.${RUN_ID}"
ENGINEER_PASSWORD="M3Y5AEngineer@123"
ADMIN_ID="$(candidate_exec "SELECT id FROM core_users WHERE username='${ADMIN_USER}' AND deleted=0 LIMIT 1;")"
candidate_exec "INSERT INTO core_users (username,password_hash,display_name,status,created_by,updated_by)
  VALUES ('${VIEWER_USER}','{noop}${VIEWER_PASSWORD}','M3Y5A viewer','ACTIVE',${ADMIN_ID},${ADMIN_ID});
  SET @viewer_id=LAST_INSERT_ID();
  INSERT INTO core_user_project_roles (user_id,project_id,role_id,created_by,updated_by)
  SELECT @viewer_id,${PROJECT_ID},id,${ADMIN_ID},${ADMIN_ID} FROM core_roles WHERE code='PROJECT_VIEWER' AND deleted=0;
  INSERT INTO core_users (username,password_hash,display_name,status,created_by,updated_by)
  VALUES ('${ENGINEER_USER}','{noop}${ENGINEER_PASSWORD}','M3Y5A engineer','ACTIVE',${ADMIN_ID},${ADMIN_ID});
  SET @engineer_id=LAST_INSERT_ID();
  INSERT INTO core_user_project_roles (user_id,project_id,role_id,created_by,updated_by)
  SELECT @engineer_id,${PROJECT_ID},id,${ADMIN_ID},${ADMIN_ID} FROM core_roles WHERE code='DELIVERY_ENGINEER' AND deleted=0;" >/dev/null
VIEWER_TOKEN="$(login "${VIEWER_USER}" "${VIEWER_PASSWORD}")"
ENGINEER_TOKEN="$(login "${ENGINEER_USER}" "${ENGINEER_PASSWORD}")"
VIEWER_DENIED="$(api_post_as "${VIEWER_TOKEN}" "/api/data-steward/projects/${PROJECT_ID}/logical-directories" \
  "{\"parentDirectoryId\":${ROOT_DIRECTORY_ID},\"name\":\"查看者禁止\",\"confirmed\":true}" || true)"
VIEWER_UPLOAD="$(api_upload_as "${VIEWER_TOKEN}" "${PROJECT_ID}" "归档区" "${SOURCE_FILE}" "viewer-denied-${RUN_ID}.txt" || true)"
ENGINEER_CREATE="$(api_post_as "${ENGINEER_TOKEN}" "/api/data-steward/projects/${PROJECT_ID}/logical-directories" \
  "{\"parentDirectoryId\":${ROOT_DIRECTORY_ID},\"name\":\"工程师目录\",\"confirmed\":true}")"
assert_ok "${ENGINEER_CREATE}"
if assert_not_ok "${VIEWER_DENIED}" && assert_not_ok "${VIEWER_UPLOAD}"; then
  pass "PROJECT_VIEWER is read-only while DELIVERY_ENGINEER can create logical project content"
else
  fail "project role write matrix is incorrect"
fi
assert_safe "role permission responses" "${VIEWER_DENIED}${VIEWER_UPLOAD}${ENGINEER_CREATE}"

LEGACY_SOURCE="${TMP_DIR}/legacy-nas-only.txt"
printf 'M3Y-5A isolated legacy NAS-only fixture\n' >"${LEGACY_SOURCE}"
touch -t 202607270101.01 "${LEGACY_SOURCE}"
LEGACY_SIZE="$(stat -f %z "${LEGACY_SOURCE}")"
LEGACY_MTIME_MILLIS="$(( $(stat -f %m "${LEGACY_SOURCE}") * 1000 ))"
LEGACY_MAPPING_ID="$(candidate_exec "INSERT INTO data_asset_project_path_mappings (
    project_id,provider_code,nas_path,match_strategy,enabled,sort_order,remark,created_by,updated_by
  ) VALUES (
    ${PROJECT_ID},'NAS','${TMP_DIR}','PREFIX',1,-100,
    'M3Y-5C isolated readonly fixture',${ADMIN_ID},${ADMIN_ID}
  ); SELECT LAST_INSERT_ID();" | tail -n 1)"
LEGACY_FILE_ID="$(candidate_exec "INSERT INTO data_file_resources (
    asset_uuid,project_id,original_name,file_kind,mime_type,size_bytes,storage_uri,
    storage_provider,logical_path,source_type,source_state,version_no,process_status,
    review_status,confidence_level,created_by,updated_by
  ) VALUES (UUID(),${PROJECT_ID},'legacy-${RUN_ID}.txt','DOCUMENT','text/plain',${LEGACY_SIZE},
    '${LEGACY_SOURCE}','NAS','legacy-${RUN_ID}.txt','USER_UPLOAD','SOURCE_ACTIVE','V1',
    'PROCESSED','APPROVED','HIGH',${ADMIN_ID},${ADMIN_ID}); SELECT LAST_INSERT_ID();" | tail -n 1)"
LEGACY_ASSET_UUID="$(candidate_exec "SELECT asset_uuid FROM data_file_resources WHERE id=${LEGACY_FILE_ID};")"
candidate_exec "INSERT INTO data_file_source_bindings (
    file_id,asset_uuid,project_id,mapping_id,source_provider,source_locator,
    source_path_digest,size_bytes,source_mtime_millis,source_state,authority_mode,
    content_state,stable_observation_count,row_version,created_by,updated_by
  ) VALUES (
    ${LEGACY_FILE_ID},'${LEGACY_ASSET_UUID}',${PROJECT_ID},${LEGACY_MAPPING_ID},'NAS',
    '${LEGACY_SOURCE}',SHA2('${LEGACY_SOURCE}',256),${LEGACY_SIZE},${LEGACY_MTIME_MILLIS},
    'SOURCE_ACTIVE','NAS_SOURCE','AWAITING_STABILITY',0,1,${ADMIN_ID},${ADMIN_ID}
  );" >/dev/null
LEGACY_TICKET="$(api_post "/api/data-steward/assets/files/${LEGACY_FILE_ID}/access-tickets" '{"action":"DOWNLOAD"}')"
assert_ok "${LEGACY_TICKET}"
assert_safe "legacy NAS-only ticket" "${LEGACY_TICKET}"
LEGACY_ACCESS_URL="$(json_value "${LEGACY_TICKET}" "data['accessUrl']")"
LEGACY_DOWNLOAD_FILE="${TMP_DIR}/legacy-downloaded.txt"
LEGACY_DOWNLOAD_CODE="$(curl -sS --connect-timeout 3 --max-time 60 \
  -o "${LEGACY_DOWNLOAD_FILE}" -w '%{http_code}' "${BASE_URL}${LEGACY_ACCESS_URL}")"
LEGACY_PREVIEW="$(api_post "/api/data-steward/assets/files/${LEGACY_FILE_ID}/access-tickets" \
  '{"action":"PREVIEW"}' || true)"
LEGACY_COPY="$(api_post "/api/data-steward/projects/${PROJECT_ID}/nas/files/${LEGACY_FILE_ID}:copy" \
  "{\"targetDirectory\":\"设计资料\",\"targetName\":\"legacy-copy-${RUN_ID}.txt\",\"idempotencyKey\":\"legacy-copy-${RUN_ID}\",\"confirmed\":true}" || true)"
if [[ "$(json_value "${LEGACY_TICKET}" "data['storageStatus'] == 'NAS_ONLY' and data['readSource'] == 'LEGACY_NAS_READONLY' and data['fallbackUsed'] is False")" == "true" ]] \
  && [[ "${LEGACY_DOWNLOAD_CODE}" == "200" ]] \
  && cmp -s "${LEGACY_SOURCE}" "${LEGACY_DOWNLOAD_FILE}" \
  && assert_not_ok "${LEGACY_PREVIEW}" \
  && assert_not_ok "${LEGACY_COPY}" \
  && [[ "$(json_value "${LEGACY_COPY}" "payload['code']")" == "NAS_SOURCE_MUTATION_FORBIDDEN" ]]; then
  pass "historical NAS_ONLY is gray-path download-only through a pinned readonly source snapshot"
else
  fail "legacy NAS-only pinned download or preview boundary is incorrect"
fi
assert_safe "legacy NAS-only mutation denials" "${LEGACY_PREVIEW}${LEGACY_COPY}"

FAILED_NAME="minio-unavailable-${RUN_ID}.txt"
FAILED_PROJECT_CODE="M3Y5F-${RUN_ID//_/-}"
FAILED_FILE_COUNT_BEFORE="$(candidate_exec "SELECT COUNT(1) FROM data_file_resources WHERE project_id=${PROJECT_ID} AND original_name='${FAILED_NAME}' AND deleted=0;")"
docker stop --time 1 "${MINIO_CONTAINER}" >/dev/null
OBJECT_OUTAGE_TICKET="$(api_post "/api/data-steward/assets/files/${FILE_ID}/access-tickets" '{"action":"DOWNLOAD"}' || true)"
FAILED_UPLOAD="$(api_upload_as "${TOKEN}" "${PROJECT_ID}" "归档区" "${SOURCE_FILE}" "${FAILED_NAME}" || true)"
FAILED_PROJECT_PAYLOAD="$(PROJECT_CODE="${FAILED_PROJECT_CODE}" python3 - <<'PY'
import json
import os
print(json.dumps({"code": os.environ["PROJECT_CODE"], "name": "MinIO outage project",
                  "industryType": "BUILDING_MEP", "assetSource": "MANUAL"}))
PY
)"
FAILED_PROJECT="$(api_post '/api/data-steward/assets/projects:lifecycle-create' "${FAILED_PROJECT_PAYLOAD}" || true)"
if assert_not_ok "${OBJECT_OUTAGE_TICKET}" && assert_not_ok "${FAILED_UPLOAD}" && assert_not_ok "${FAILED_PROJECT}" \
  && [[ "$(candidate_exec "SELECT COUNT(1) FROM data_file_resources WHERE project_id=${PROJECT_ID} AND original_name='${FAILED_NAME}' AND deleted=0;")" == "${FAILED_FILE_COUNT_BEFORE}" ]] \
  && [[ "$(candidate_exec "SELECT COUNT(1) FROM core_projects WHERE code='${FAILED_PROJECT_CODE}';")" == "0" ]]; then
  pass "MinIO outage fails closed: no NAS fallback, no visible file and no false-ready project"
else
  fail "MinIO outage left visible database state or false success"
fi
assert_safe "MinIO outage responses" "${OBJECT_OUTAGE_TICKET}${FAILED_UPLOAD}${FAILED_PROJECT}"
docker start "${MINIO_CONTAINER}" >/dev/null
wait_minio || { fail "one-time MinIO failed to recover"; exit 1; }
if [[ "$(object_count)" == "$((PROJECT_OBJECTS_AFTER_CREATE + 3))" ]]; then
  pass "logical operations and failed writes neither copy nor remove committed objects"
else
  fail "one-time MinIO object count changed unexpectedly"
fi

AUDIT_COUNT="$(candidate_exec "SELECT COUNT(1) FROM core_audit_logs WHERE project_id=${PROJECT_ID} AND action_code IN (
  'asset.project.create','logical.directory.create','nas.directory.create','nas.file.upload',
  'nas.file.upload.idempotent','nas.file.rename','nas.file.move','nas.file.quarantine','nas.quarantine.restore');")"
if [[ "${AUDIT_COUNT}" -ge 9 ]]; then
  pass "project, directory, upload, rename, move, quarantine and restore actions are audited"
else
  fail "object-primary audit trail is incomplete"
fi

SOURCE_SNAPSHOT_AFTER="$(stat -f '%z:%m' "${SOURCE_FILE}")"
if [[ "${SOURCE_SNAPSHOT_BEFORE}" == "${SOURCE_SNAPSHOT_AFTER}" ]] \
  && [[ "$(candidate_exec "SELECT COUNT(1) FROM data_asset_project_path_mappings WHERE project_id IN (${PROJECT_ID},${SECOND_PROJECT_ID}) AND deleted=0;")" == "1" ]] \
  && [[ "$(candidate_exec "SELECT COUNT(1) FROM data_asset_project_path_mappings WHERE id=${LEGACY_MAPPING_ID} AND nas_path='${TMP_DIR}' AND remark='M3Y-5C isolated readonly fixture';")" == "1" ]]; then
  pass "candidate used only an isolated readonly source mapping and never touched a real NAS mapping"
else
  fail "candidate source changed or an unexpected NAS mapping was created"
fi

if PLM_OUTPUT="$(BASE_URL="${BASE_URL}" INT_BE1_STATE_DIR="${STATE_DIR}" \
  INT_BE1_STATE_FILE="${STATE_FILE}" bash "${SCRIPT_DIR}/check-plm1-project-lifecycle.sh" 2>&1)"; then
  printf '%s\n' "${PLM_OUTPUT}"
  if grep -q '^PLM-1 project lifecycle check: PASS=11 FAIL=0$' <<<"${PLM_OUTPUT}"; then
    pass "PLM-1 project lifecycle is 11/0 on the isolated object-primary workspace"
  else
    fail "PLM-1 output did not match 11/0"
  fi
else
  printf '%s\n' "${PLM_OUTPUT}" >&2
  fail "PLM-1 project lifecycle regression failed"
fi

FILE_ACCESS_PROJECT_ID="${PROJECT_ID}"
FILE_ACCESS_OTHER_PROJECT_ID="${SECOND_PROJECT_ID}"
FILE_ACCESS_OUTPUT=""
if [[ -n "${FILE_ACCESS_PROJECT_ID}" && -n "${FILE_ACCESS_OTHER_PROJECT_ID}" ]] \
  && FILE_ACCESS_OUTPUT="$(BASE_URL="${BASE_URL}" INT_BE1_STATE_DIR="${STATE_DIR}" \
    INT_BE1_STATE_FILE="${STATE_FILE}" \
    REGULAR_USER="${ENGINEER_USER}" REGULAR_PASSWORD="${ENGINEER_PASSWORD}" \
    bash "${SCRIPT_DIR}/check-phase2-batch4-file-access.sh" \
    "${BASE_URL}" "${ADMIN_USER}" "${ADMIN_PASSWORD}" \
    "${FILE_ACCESS_PROJECT_ID}" "${FILE_ACCESS_OTHER_PROJECT_ID}" 2>&1)"; then
  printf '%s\n' "${FILE_ACCESS_OUTPUT}"
  if grep -q '^PASS=18 FAIL=0$' <<<"${FILE_ACCESS_OUTPUT}"; then
    pass "phase2 file-access regression is 18/0 on the isolated candidate"
  else
    fail "phase2 file-access output did not match 18/0"
  fi
else
  printf '%s\n' "${FILE_ACCESS_OUTPUT}" >&2
  fail "phase2 file-access regression failed"
fi

if [[ "$(formal_runtime)" == "${FORMAL_RUNTIME_BEFORE}" ]] \
  && [[ "$(formal_flyway)" == "${FORMAL_FLYWAY_BEFORE}" ]] \
  && [[ "$(formal_518_snapshot)" == "${FORMAL_518_BEFORE}" ]] \
  && [[ "$(formal_autopilot_status)" == "${FORMAL_AUTOPILOT_BEFORE}" ]] \
  && [[ "$(formal_audit_snapshot)" == "${FORMAL_AUDIT_BEFORE}" ]] \
  && [[ "$(static_snapshot)" == "${STATIC_BEFORE}" ]]; then
  pass "formal audit, 8080, Flyway, project 518, Autopilot and static output are unchanged"
else
  fail "formal runtime or protected formal state changed"
fi

docker rm -f "${MINIO_CONTAINER}" >/dev/null
MINIO_STARTED=false
set +e
CLEANUP_OUTPUT="$(BASE_URL="${BASE_URL}" CANDIDATE_PORT="${CANDIDATE_PORT}" \
  INT_BE1_STATE_DIR="${STATE_DIR}" INT_BE1_STATE_FILE="${STATE_FILE}" \
  bash "${SCRIPT_DIR}/check-int-be1-unified-backend.sh" cleanup 2>&1)"
CLEANUP_STATUS=$?
set -e
CLEANED=true
if [[ -z "$(listener_pid "${CANDIDATE_PORT}")" ]] \
  && [[ "$(root_exec "SELECT COUNT(1) FROM information_schema.schemata WHERE schema_name='${DB_NAME}';")" == "0" ]] \
  && [[ ! -e "${STATE_FILE}" ]] \
  && [[ "$(formal_runtime)" == "${FORMAL_RUNTIME_BEFORE}" ]] \
  && [[ "$(formal_flyway)" == "${FORMAL_FLYWAY_BEFORE}" ]] \
  && [[ "$(formal_audit_snapshot)" == "${FORMAL_AUDIT_BEFORE}" ]]; then
  pass "candidate resources are cleaned and formal login audit remains unchanged"
elif [[ "${CLEANUP_STATUS}" -ne 0 ]]; then
  printf '%s\n' "${CLEANUP_OUTPUT}" >&2
  fail "isolated candidate cleanup failed"
else
  fail "candidate cleanup is incomplete"
fi
rm -rf "${TMP_DIR}"

printf 'M3Y-5A smoke finished: PASS=%s FAIL=%s\n' "${PASS}" "${FAIL}"
if [[ "${FAIL}" -ne 0 ]]; then
  exit 1
fi
