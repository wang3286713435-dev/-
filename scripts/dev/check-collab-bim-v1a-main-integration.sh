#!/usr/bin/env bash
# COLLAB-BIM-V1A main integration gate. Requires a retained INT-BE-1 candidate.
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "$0")/../.." && pwd)"
INT_BE1_BASE_URL_EXPLICIT="${BASE_URL+x}"
INT_BE1_DB_NAME_EXPLICIT="${DB_NAME+x}"
INT_BE1_DB_USER_EXPLICIT="${DB_USER+x}"
INT_BE1_DB_PASSWORD_EXPLICIT="${DB_PASSWORD+x}"
INT_BE1_DB_CONTAINER_EXPLICIT="${DB_CONTAINER+x}"
BASE_URL="${BASE_URL:-http://127.0.0.1:18184}"
PROJECT_ID="${PROJECT_ID:-503}"
ADMIN_USER="${ADMIN_USER:-admin}"
ADMIN_PASSWORD="${ADMIN_PASSWORD:-123456}"
DB_CONTAINER="${DB_CONTAINER:-delivery-mysql}"
DB_NAME="${DB_NAME:-}"
DB_USER="${DB_USER:-}"
DB_PASSWORD="${DB_PASSWORD:-}"

# shellcheck source=scripts/dev/lib/int-be1-candidate-db.sh
source "${ROOT_DIR}/scripts/dev/lib/int-be1-candidate-db.sh"

PASS=0
FAIL=0
PERMISSION_DISABLED=0
TMP_DIR="$(mktemp -d /tmp/collab-bim-v1a-main.XXXXXX)"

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

json_value() {
  local file="$1"
  local expression="$2"
  python3 - "${file}" "${expression}" <<'PY'
import json
import sys

with open(sys.argv[1], encoding="utf-8") as stream:
    payload = json.load(stream)
data = payload.get("data")
value = eval(sys.argv[2], {"__builtins__": {}}, {"payload": payload, "data": data})
if value is None:
    print("")
elif isinstance(value, bool):
    print(str(value).lower())
else:
    print(value)
PY
}

assert_ok() {
  local label="$1"
  local file="$2"
  if [[ "$(json_value "${file}" "payload.get('code')")" == "OK" ]]; then
    pass "${label}"
  else
    fail "${label}: $(json_value "${file}" "payload.get('code')")"
  fi
}

assert_safe_file() {
  local label="$1"
  local file="$2"
  if ! grep -Eiq '(/Volumes/|smb://|nas://|storage_uri|object_key|access[_-]?key|secret[_-]?key|authorization[^a-z]|x-collaboration-(session|upload-ticket))' "${file}"; then
    pass "${label}"
  else
    fail "${label}"
  fi
}

restore_permission() {
  if [[ "${PERMISSION_DISABLED}" == "1" && -n "${DB_NAME:-}" ]]; then
    candidate_exec "
      UPDATE collab_role_permissions rp
      JOIN collab_member_roles mr
        ON mr.project_id=rp.project_id AND mr.role_id=rp.role_id
      JOIN collab_project_members member
        ON member.project_id=mr.project_id AND member.id=mr.member_id
      JOIN core_users user ON user.id=member.user_id
      SET rp.action_code='DOWNLOAD'
      WHERE rp.project_id=${PROJECT_ID}
        AND user.username='${ADMIN_USER}'
        AND rp.module_code='BIM'
        AND rp.action_code='DOWNLOAD_INT_DISABLED';
    " >/dev/null 2>&1 || true
    PERMISSION_DISABLED=0
  fi
}

cleanup() {
  restore_permission
  find "${TMP_DIR}" -type f -delete 2>/dev/null || true
  rmdir "${TMP_DIR}" 2>/dev/null || true
}
trap cleanup EXIT INT TERM

printf 'COLLAB-BIM-V1A main isolated integration gate\n'

if ! int_be1_bind_candidate_db; then
  exit 1
fi

if curl -fsS --connect-timeout 2 --max-time 10 "${BASE_URL}/actuator/health" \
  | grep -q '"status":"UP"'; then
  pass "18184 candidate is healthy and bound to its isolated schema"
else
  fail "18184 candidate is unavailable"
  exit 1
fi

OPENAPI="${TMP_DIR}/openapi.json"
curl -fsS --connect-timeout 3 --max-time 30 "${BASE_URL}/v3/api-docs" >"${OPENAPI}"
if OPENAPI="${OPENAPI}" python3 - <<'PY'
import json
import os

with open(os.environ["OPENAPI"], encoding="utf-8") as stream:
    paths = json.load(stream).get("paths", {})
required = {
    "/api/collaboration/projects/{projectId}/models",
    "/api/collaboration/projects/{projectId}/models:prepare-upload",
    "/api/collaboration/projects/{projectId}/model-uploads/{uploadSessionId}/content",
    "/api/collaboration/projects/{projectId}/model-uploads/{uploadSessionId}:finalize",
    "/api/collaboration/projects/{projectId}/models/{modelId}/versions/{revisionId}/download-tickets",
    "/api/collaboration/asset-content/{handle}",
}
assert required.issubset(paths), sorted(required - set(paths))
PY
then
  pass "exact model, upload and asset routes are exposed by the unified JAR"
else
  fail "unified JAR OpenAPI is missing collaboration model routes"
fi

COOKIE_JAR="${TMP_DIR}/cookies"
LOGIN_JSON="${TMP_DIR}/login.json"
ENTER_JSON="${TMP_DIR}/enter.json"
curl -fsS --connect-timeout 3 --max-time 30 -c "${COOKIE_JAR}" -X POST \
  "${BASE_URL}/api/collaboration/auth/password-login" \
  -H 'Content-Type: application/json' \
  -d "{\"loginName\":\"${ADMIN_USER}\",\"password\":\"${ADMIN_PASSWORD}\"}" >"${LOGIN_JSON}"
assert_ok "company account can log in to collaboration" "${LOGIN_JSON}"
curl -fsS --connect-timeout 3 --max-time 30 -b "${COOKIE_JAR}" -X POST \
  "${BASE_URL}/api/collaboration/projects/${PROJECT_ID}:enter" >"${ENTER_JSON}"
assert_ok "authorized user can enter the project workspace" "${ENTER_JSON}"
WORKSPACE_TOKEN="$(json_value "${ENTER_JSON}" "data.get('sessionToken')")"
if [[ -n "${WORKSPACE_TOKEN}" ]]; then
  pass "project-scoped workspace token is issued"
else
  fail "project-scoped workspace token is missing"
  exit 1
fi

SAMPLE_FILE="${TMP_DIR}/isolated.ifc"
cat >"${SAMPLE_FILE}" <<'EOF'
ISO-10303-21;
HEADER;
FILE_DESCRIPTION(('ViewDefinition [CoordinationView]'),'2;1');
ENDSEC;
DATA;
ENDSEC;
END-ISO-10303-21;
EOF
SIZE_BYTES="$(wc -c <"${SAMPLE_FILE}" | tr -d ' ')"
CHECKSUM="$(shasum -a 256 "${SAMPLE_FILE}" | awk '{print $1}')"
IDEMPOTENCY_KEY="main-gate-$(date +%s)-$$"
MODEL_NAME="INT model ${IDEMPOTENCY_KEY}"
FILE_NAME="${IDEMPOTENCY_KEY}.ifc"
PREPARE_BODY="${TMP_DIR}/prepare-body.json"
python3 - "${IDEMPOTENCY_KEY}" "${MODEL_NAME}" "${FILE_NAME}" "${SIZE_BYTES}" "${CHECKSUM}" \
  >"${PREPARE_BODY}" <<'PY'
import json
import sys

idem, model_name, file_name, size_bytes, checksum = sys.argv[1:]
print(json.dumps({
    "idempotencyKey": idem,
    "modelName": model_name,
    "sectionNodeId": None,
    "remark": "isolated 18184 integration gate",
    "originalName": file_name,
    "contentType": "application/x-ifc",
    "sizeBytes": int(size_bytes),
    "checksum": checksum,
}))
PY

PREPARE_JSON="${TMP_DIR}/prepare.json"
curl -fsS --connect-timeout 3 --max-time 30 -b "${COOKIE_JAR}" \
  -H "X-Collaboration-Session: ${WORKSPACE_TOKEN}" \
  -H 'Content-Type: application/json' --data-binary @"${PREPARE_BODY}" \
  "${BASE_URL}/api/collaboration/projects/${PROJECT_ID}/models:prepare-upload" >"${PREPARE_JSON}"
assert_ok "new model upload can be prepared" "${PREPARE_JSON}"
UPLOAD_SESSION_ID="$(json_value "${PREPARE_JSON}" "data.get('uploadSessionId')")"
UPLOAD_TICKET="$(json_value "${PREPARE_JSON}" "data.get('uploadTicket')")"

CONTENT_JSON="${TMP_DIR}/content.json"
curl -fsS --connect-timeout 3 --max-time 60 -b "${COOKIE_JAR}" -X PUT \
  -H "X-Collaboration-Session: ${WORKSPACE_TOKEN}" \
  -H "X-Collaboration-Upload-Ticket: ${UPLOAD_TICKET}" \
  -H 'Content-Type: application/x-ifc' -H "Content-Length: ${SIZE_BYTES}" \
  --data-binary @"${SAMPLE_FILE}" \
  "${BASE_URL}/api/collaboration/projects/${PROJECT_ID}/model-uploads/${UPLOAD_SESSION_ID}/content" \
  >"${CONTENT_JSON}"
if [[ "$(json_value "${CONTENT_JSON}" "data.get('status')")" == "UPLOADED" ]]; then
  pass "model bytes are staged through the controlled object upload"
else
  fail "model content was not staged"
fi

FINALIZE_JSON="${TMP_DIR}/finalize.json"
FINALIZE_AGAIN_JSON="${TMP_DIR}/finalize-again.json"
curl -fsS --connect-timeout 3 --max-time 60 -b "${COOKIE_JAR}" -X POST \
  -H "X-Collaboration-Session: ${WORKSPACE_TOKEN}" \
  "${BASE_URL}/api/collaboration/projects/${PROJECT_ID}/model-uploads/${UPLOAD_SESSION_ID}:finalize" \
  >"${FINALIZE_JSON}"
assert_ok "upload finalization commits file, model and immutable revision" "${FINALIZE_JSON}"
MODEL_ID="$(json_value "${FINALIZE_JSON}" "data.get('modelId')")"
REVISION_ID="$(json_value "${FINALIZE_JSON}" "data.get('revisionId')")"
curl -fsS --connect-timeout 3 --max-time 60 -b "${COOKIE_JAR}" -X POST \
  -H "X-Collaboration-Session: ${WORKSPACE_TOKEN}" \
  "${BASE_URL}/api/collaboration/projects/${PROJECT_ID}/model-uploads/${UPLOAD_SESSION_ID}:finalize" \
  >"${FINALIZE_AGAIN_JSON}"
if [[ "$(json_value "${FINALIZE_AGAIN_JSON}" "data.get('modelId')")" == "${MODEL_ID}" \
   && "$(json_value "${FINALIZE_AGAIN_JSON}" "data.get('revisionId')")" == "${REVISION_ID}" ]]; then
  pass "repeated finalization is idempotent"
else
  fail "repeated finalization created a different result"
fi

FILE_ID="$(candidate_exec "SELECT file_id FROM data_file_revisions WHERE project_id=${PROJECT_ID} AND id=${REVISION_ID};")"
CARDINALITY="$(candidate_exec "
  SELECT CONCAT(
    (SELECT COUNT(*) FROM collab_model_upload_sessions WHERE project_id=${PROJECT_ID} AND id='${UPLOAD_SESSION_ID}' AND status='FINALIZED'),':',
    (SELECT COUNT(*) FROM data_file_resources WHERE project_id=${PROJECT_ID} AND id=${FILE_ID} AND deleted=0),':',
    (SELECT COUNT(*) FROM data_model_integrations WHERE project_id=${PROJECT_ID} AND id=${MODEL_ID} AND model_file_id=${FILE_ID} AND deleted=0),':',
    (SELECT COUNT(*) FROM data_file_revisions WHERE project_id=${PROJECT_ID} AND id=${REVISION_ID} AND file_id=${FILE_ID} AND status='PROCESSING'),':',
    (SELECT COUNT(*) FROM data_file_revision_objects ro JOIN data_file_object_versions ov ON ov.id=ro.object_version_id AND ov.file_id=ro.file_id AND ov.active=1 AND ov.deleted=0 AND ov.storage_state='OBJECT_STORED' WHERE ro.project_id=${PROJECT_ID} AND ro.file_id=${FILE_ID} AND ro.revision_id=${REVISION_ID} AND ro.current_read=1)
  );
")"
if [[ "${CARDINALITY}" == "1:1:1:1:1" ]]; then
  pass "one upload maps to exactly one file, model, revision and active object version"
else
  fail "upload transaction cardinality mismatch: ${CARDINALITY}"
fi

VERSIONS_JSON="${TMP_DIR}/versions.json"
MODEL_JSON="${TMP_DIR}/model.json"
curl -fsS --connect-timeout 3 --max-time 30 \
  -H "X-Collaboration-Session: ${WORKSPACE_TOKEN}" \
  "${BASE_URL}/api/collaboration/projects/${PROJECT_ID}/models/${MODEL_ID}/versions" >"${VERSIONS_JSON}"
curl -fsS --connect-timeout 3 --max-time 30 \
  -H "X-Collaboration-Session: ${WORKSPACE_TOKEN}" \
  "${BASE_URL}/api/collaboration/projects/${PROJECT_ID}/models/${MODEL_ID}" >"${MODEL_JSON}"
EXPECTED_UPLOADER="$(candidate_exec "SELECT display_name FROM core_users WHERE username='${ADMIN_USER}' AND deleted=0;")"
ACTUAL_UPLOADER="$(json_value "${VERSIONS_JSON}" "[item.get('uploadedByName') for item in data if item.get('revisionId') == ${REVISION_ID}][0]")"
if [[ "${ACTUAL_UPLOADER}" == "${EXPECTED_UPLOADER}" && -n "${ACTUAL_UPLOADER}" ]]; then
  pass "revision exposes the authoritative uploader display name"
else
  fail "uploader display name is missing or stale"
fi
if [[ "$(json_value "${MODEL_JSON}" "data.get('latestUploadedRevisionId')")" == "${REVISION_ID}" \
   && "$(json_value "${MODEL_JSON}" "data.get('currentReadyRevisionId')")" == "" ]]; then
  pass "latest uploaded and current READY revisions remain separate"
else
  fail "model READY/latest revision semantics were collapsed"
fi

DOWNLOAD_JSON="${TMP_DIR}/download.json"
curl -fsS --connect-timeout 3 --max-time 30 -X POST \
  -H "X-Collaboration-Session: ${WORKSPACE_TOKEN}" \
  "${BASE_URL}/api/collaboration/projects/${PROJECT_ID}/models/${MODEL_ID}/versions/${REVISION_ID}/download-tickets" \
  >"${DOWNLOAD_JSON}"
assert_ok "model download ticket requires and accepts both permissions" "${DOWNLOAD_JSON}"
DOWNLOAD_HANDLE="$(json_value "${DOWNLOAD_JSON}" "data.get('handle')")"

DISABLED_COUNT="$(candidate_exec "
  UPDATE collab_role_permissions rp
  JOIN collab_member_roles mr ON mr.project_id=rp.project_id AND mr.role_id=rp.role_id
  JOIN collab_project_members member ON member.project_id=mr.project_id AND member.id=mr.member_id
  JOIN core_users user ON user.id=member.user_id
  SET rp.action_code='DOWNLOAD_INT_DISABLED'
  WHERE rp.project_id=${PROJECT_ID}
    AND user.username='${ADMIN_USER}'
    AND rp.module_code='BIM'
    AND rp.action_code='DOWNLOAD';
  SELECT ROW_COUNT();
")"
if [[ "${DISABLED_COUNT}" -gt 0 ]]; then
  PERMISSION_DISABLED=1
  pass "isolated candidate temporarily removes only BIM download permission"
else
  fail "isolated permission fixture could not be applied"
fi

OLD_TICKET_CODE="$(curl -sS --connect-timeout 3 --max-time 30 -o "${TMP_DIR}/old-ticket.json" -w '%{http_code}' \
  -H 'Range: bytes=0-15' "${BASE_URL}/api/collaboration/asset-content/${DOWNLOAD_HANDLE}")"
NEW_TICKET_CODE="$(curl -sS --connect-timeout 3 --max-time 30 -o "${TMP_DIR}/new-ticket.json" -w '%{http_code}' -X POST \
  -H "X-Collaboration-Session: ${WORKSPACE_TOKEN}" \
  "${BASE_URL}/api/collaboration/projects/${PROJECT_ID}/models/${MODEL_ID}/versions/${REVISION_ID}/download-tickets")"
if [[ "${OLD_TICKET_CODE}" == "403" && "${NEW_TICKET_CODE}" == "403" ]]; then
  pass "permission loss blocks both existing content handles and new model tickets"
else
  fail "model download dual-permission recheck failed: old=${OLD_TICKET_CODE} new=${NEW_TICKET_CODE}"
fi

restore_permission
RESTORED_DOWNLOAD_JSON="${TMP_DIR}/restored-download.json"
RANGE_FILE="${TMP_DIR}/range.bin"
curl -fsS --connect-timeout 3 --max-time 30 -X POST \
  -H "X-Collaboration-Session: ${WORKSPACE_TOKEN}" \
  "${BASE_URL}/api/collaboration/projects/${PROJECT_ID}/models/${MODEL_ID}/versions/${REVISION_ID}/download-tickets" \
  >"${RESTORED_DOWNLOAD_JSON}"
RESTORED_HANDLE="$(json_value "${RESTORED_DOWNLOAD_JSON}" "data.get('handle')")"
RANGE_CODE="$(curl -sS --connect-timeout 3 --max-time 60 -o "${RANGE_FILE}" -w '%{http_code}' \
  -H 'Range: bytes=0-15' "${BASE_URL}/api/collaboration/asset-content/${RESTORED_HANDLE}")"
if [[ "${RANGE_CODE}" == "206" && "$(wc -c <"${RANGE_FILE}" | tr -d ' ')" == "16" ]]; then
  pass "restored authorization reads the fixed object revision with Range 206"
else
  fail "fixed revision Range download failed"
fi

assert_safe_file "prepare response is free of storage internals and credentials" "${PREPARE_JSON}"
assert_safe_file "model response is free of storage internals and credentials" "${MODEL_JSON}"
assert_safe_file "download response is free of storage internals and credentials" "${RESTORED_DOWNLOAD_JSON}"

printf '\nCOLLAB-BIM-V1A main integration result: PASS=%s FAIL=%s\n' "${PASS}" "${FAIL}"
if [[ "${FAIL}" -ne 0 ]]; then
  exit 1
fi
