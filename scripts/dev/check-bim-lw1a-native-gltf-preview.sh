#!/usr/bin/env bash
# BIM-LW1A fixture: project-authored minimal triangle, released as CC0-1.0.
set -euo pipefail

BASE_URL="${BASE_URL:-http://127.0.0.1:8080}"
APP_URL="${APP_URL:-http://127.0.0.1:5173}"
ADMIN_USER="${ADMIN_USER:-admin}"
ADMIN_PASSWORD="${ADMIN_PASSWORD:-123456}"
VIEWER_USER="${VIEWER_USER:-phase2.viewer}"
VIEWER_PASSWORD="${VIEWER_PASSWORD:-Viewer@123}"
DB_CONTAINER="${DB_CONTAINER:-delivery-mysql}"
DB_NAME="${DB_NAME:-delivery_platform}"
DB_USER="${DB_USER:-root}"
DB_PASSWORD="${DB_PASSWORD:-root123}"
RUN_ID="${RUN_ID:-$(date +%Y%m%d%H%M%S)-$$}"
PROJECT_CODE="BIM-LW1A-${RUN_ID}"
PROJECT_NAME="BIM-LW1A原生预览隔离测试${RUN_ID}"
NAS_ROOT="/tmp/delivery-bim-lw1a-${RUN_ID}"
UPLOAD_DIR="native-preview-fixtures"
TMP_DIR="$(mktemp -d /tmp/delivery-bim-lw1a.XXXXXX)"
PLAYWRIGHT_NODE_MODULES="${PLAYWRIGHT_NODE_MODULES:-${HOME}/.cache/codex-runtimes/codex-primary-runtime/dependencies/node/node_modules}"

PASS=0
FAIL=0
PROJECT_ID=""
ADMIN_ID=""
VIEWER_ID=""
ADMIN_TOKEN=""
VIEWER_TOKEN=""
GLB_FILE_ID=""
V2_FILE_ID=""
CONCURRENT_FILE_ID=""
GLTF_FILE_ID=""
UNREADABLE_FILE_ID=""
INVALID_MAGIC_FILE_ID=""
INVALID_VERSION_FILE_ID=""
INVALID_LENGTH_FILE_ID=""
NAS_ONLY_FILE_ID=""
JOB_ID=""
ARTIFACT_ID=""
TICKET=""
LAUNCH_URL=""

pass() { PASS=$((PASS + 1)); printf '  [PASS] %s\n' "$1"; }
fail() { FAIL=$((FAIL + 1)); printf '  [FAIL] %s\n' "$1" >&2; }

mysql_exec() {
  docker exec "${DB_CONTAINER}" mysql --default-character-set=utf8mb4 \
    -u"${DB_USER}" -p"${DB_PASSWORD}" "${DB_NAME}" -N -B -e "$1"
}

json_expr() {
  local response="$1" expr="$2"
  RESPONSE="${response}" EXPR="${expr}" python3 - <<'PY'
import json, os
data = json.loads(os.environ["RESPONSE"])
scope = {"__builtins__": {}, "data": data, "len": len, "all": all, "any": any, "bool": bool, "int": int, "str": str}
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
import json, os
payload = json.loads(os.environ["RESPONSE"])
assert payload.get("code") == "OK", payload
assert payload.get("traceId"), payload
PY
}

assert_error_code() {
  RESPONSE="$1" EXPECTED="$2" python3 - <<'PY'
import json, os
payload = json.loads(os.environ["RESPONSE"])
assert payload.get("code") == os.environ["EXPECTED"], payload
assert payload.get("traceId"), payload
PY
}

assert_safe() {
  LABEL="$1" PAYLOAD="$2" python3 - <<'PY'
import os, re
payload = os.environ["PAYLOAD"]
patterns = [
    r"/Volumes(?:/|$)", r"\bsmb://", r"\bnas://", r"\bstorage_path\b", r"\bstorage_uri\b",
    r"\bstoragePath\b", r"\bstorageUri\b", r"\bobject_key\b", r"\bobjectKey\b", r'"bucket"',
    r"\bMinIO endpoint\b", r'"secret"', r'"password"', r"\braw row\b", r'"sql"'
]
for pattern in patterns:
    assert not re.search(pattern, payload, re.IGNORECASE), (os.environ["LABEL"], pattern, payload[:1200])
PY
}

login() {
  local username="$1" password="$2" response
  response="$(curl -sS -X POST "${BASE_URL}/api/core/auth/login" \
    -H 'Content-Type: application/json' \
    -d "{\"username\":\"${username}\",\"password\":\"${password}\"}")"
  assert_ok "${response}"
  json_expr "${response}" "data['data']['accessToken']"
}

post_json() {
  local token="$1" path="$2" body="${3:-{}}"
  curl -sS -X POST "${BASE_URL}${path}" \
    -H "Authorization: Bearer ${token}" -H 'Content-Type: application/json' -d "${body}"
}

put_json() {
  local token="$1" path="$2" body="$3"
  curl -sS -X PUT "${BASE_URL}${path}" \
    -H "Authorization: Bearer ${token}" -H 'Content-Type: application/json' -d "${body}"
}

switch_project() {
  local token="$1" project_id="$2" response
  response="$(post_json "${token}" "/api/core/projects/${project_id}:switch" '{}')"
  assert_ok "${response}"
  json_expr "${response}" "data['data']['accessToken']"
}

upload_model() {
  local token="$1" path="$2" content_type="$3"
  curl -sS --max-time 60 -X POST "${BASE_URL}/api/data-steward/projects/${PROJECT_ID}/nas/files:upload" \
    -H "Authorization: Bearer ${token}" \
    -F "parentPath=${UPLOAD_DIR}" -F 'fileKind=MODEL' -F 'discipline=SMOKE' -F 'versionNo=V1' \
    -F "file=@${path};type=${content_type}"
}

create_job() {
  local token="$1" file_id="$2"
  post_json "${token}" "/api/visualization-adapter/projects/${PROJECT_ID}/files/${file_id}/conversion-jobs" \
    '{"confirmed":true,"previewProfile":"QUICK_3D","provider":"NATIVE_GLTF"}'
}

cleanup() {
  set +e
  if [[ -n "${PROJECT_ID}" ]]; then
    mysql_exec "DELETE FROM visualization_artifact_tickets WHERE project_id=${PROJECT_ID};" >/dev/null 2>&1
    mysql_exec "UPDATE data_preview_artifacts SET deleted=1, delete_token=id WHERE file_id IN (SELECT id FROM data_file_resources WHERE project_id=${PROJECT_ID});" >/dev/null 2>&1
    mysql_exec "UPDATE data_file_derivatives SET deleted=1, delete_token=id WHERE file_id IN (SELECT id FROM data_file_resources WHERE project_id=${PROJECT_ID});" >/dev/null 2>&1
    mysql_exec "UPDATE visualization_conversion_attempts SET deleted=1, delete_token=id WHERE conversion_job_id IN (SELECT id FROM visualization_conversion_jobs WHERE project_id=${PROJECT_ID});" >/dev/null 2>&1
    mysql_exec "UPDATE visualization_conversion_jobs SET deleted=1, delete_token=id WHERE project_id=${PROJECT_ID};" >/dev/null 2>&1
    mysql_exec "UPDATE data_file_object_versions SET deleted=1, delete_token=id, active=0 WHERE file_id IN (SELECT id FROM data_file_resources WHERE project_id=${PROJECT_ID});" >/dev/null 2>&1
    mysql_exec "UPDATE data_storage_objects SET deleted=1, delete_token=id WHERE id IN (SELECT storage_object_id FROM data_file_object_versions WHERE file_id IN (SELECT id FROM data_file_resources WHERE project_id=${PROJECT_ID}));" >/dev/null 2>&1
    mysql_exec "UPDATE data_nas_write_trial_configs SET deleted=1, delete_token=id WHERE project_id=${PROJECT_ID};" >/dev/null 2>&1
    mysql_exec "UPDATE data_file_resources SET deleted=1, delete_token=id WHERE project_id=${PROJECT_ID};" >/dev/null 2>&1
    mysql_exec "UPDATE data_nas_directory_records SET deleted=1, delete_token=id WHERE project_id=${PROJECT_ID};" >/dev/null 2>&1
    mysql_exec "UPDATE data_asset_project_path_mappings SET deleted=1, delete_token=id WHERE project_id=${PROJECT_ID};" >/dev/null 2>&1
    mysql_exec "UPDATE core_user_project_roles SET deleted=1 WHERE project_id=${PROJECT_ID};" >/dev/null 2>&1
    mysql_exec "UPDATE core_projects SET deleted=1, status='INACTIVE', asset_status='ARCHIVED' WHERE id=${PROJECT_ID};" >/dev/null 2>&1
  fi
  rm -rf "${NAS_ROOT}" "${TMP_DIR}" >/dev/null 2>&1
  return 0
}
trap cleanup EXIT

echo "=== BIM-LW1A native GLB / self-contained GLTF preview ==="

echo "-- generate CC0 fixtures and malformed GLB headers --"
python3 - \
  "${TMP_DIR}/triangle.glb" \
  "${TMP_DIR}/triangle-v2.glb" \
  "${TMP_DIR}/external.gltf" \
  "${TMP_DIR}/invalid-magic.glb" \
  "${TMP_DIR}/invalid-version.glb" \
  "${TMP_DIR}/invalid-length.glb" <<'PY'
import json, struct, sys
glb_path, glb_v2_path, external_path, invalid_magic_path, invalid_version_path, invalid_length_path = sys.argv[1:]
positions = struct.pack('<9f', -1.0, -0.7, 0.0, 1.0, -0.7, 0.0, 0.0, 1.0, 0.0)
indices = struct.pack('<3H', 0, 1, 2)
binary = positions + indices
binary += b'\0' * ((4 - len(binary) % 4) % 4)

def write_glb(path, color):
    document = {
      "asset": {"version": "2.0", "generator": "Zhuoyu BIM-LW1A CC0 fixture"},
      "scene": 0,
      "scenes": [{"nodes": [0]}],
      "nodes": [{"mesh": 0}],
      "meshes": [{"primitives": [{"attributes": {"POSITION": 0}, "indices": 1, "material": 0}]}],
      "materials": [{"pbrMetallicRoughness": {"baseColorFactor": color, "metallicFactor": 0.05, "roughnessFactor": 0.55}}],
      "buffers": [{"byteLength": len(binary)}],
      "bufferViews": [
        {"buffer": 0, "byteOffset": 0, "byteLength": len(positions), "target": 34962},
        {"buffer": 0, "byteOffset": len(positions), "byteLength": len(indices), "target": 34963}
      ],
      "accessors": [
        {"bufferView": 0, "componentType": 5126, "count": 3, "type": "VEC3", "min": [-1.0, -0.7, 0.0], "max": [1.0, 1.0, 0.0]},
        {"bufferView": 1, "componentType": 5123, "count": 3, "type": "SCALAR"}
      ]
    }
    encoded = json.dumps(document, separators=(',', ':')).encode()
    encoded += b' ' * ((4 - len(encoded) % 4) % 4)
    total = 12 + 8 + len(encoded) + 8 + len(binary)
    with open(path, 'wb') as output:
        output.write(struct.pack('<III', 0x46546C67, 2, total))
        output.write(struct.pack('<II', len(encoded), 0x4E4F534A))
        output.write(encoded)
        output.write(struct.pack('<II', len(binary), 0x004E4942))
        output.write(binary)

write_glb(glb_path, [0.04, 0.42, 0.94, 1.0])
write_glb(glb_v2_path, [0.0, 0.72, 0.42, 1.0])
with open(external_path, 'w', encoding='utf-8') as output:
    json.dump({"asset":{"version":"2.0"},"buffers":[{"uri":"external.bin","byteLength":12}]}, output)
with open(invalid_magic_path, 'wb') as output:
    output.write(b'BAD!' + struct.pack('<II', 2, 12))
with open(invalid_version_path, 'wb') as output:
    output.write(b'glTF' + struct.pack('<II', 1, 12))
with open(invalid_length_path, 'wb') as output:
    output.write(b'glTF' + struct.pack('<II', 2, 64))
PY
cp "${TMP_DIR}/triangle.glb" "${TMP_DIR}/unreadable.glb"
cp "${TMP_DIR}/triangle.glb" "${TMP_DIR}/concurrent.glb"
GLB_SHA="$(shasum -a 256 "${TMP_DIR}/triangle.glb" | awk '{print $1}')"
GLB_SIZE="$(wc -c < "${TMP_DIR}/triangle.glb" | tr -d '[:space:]')"
pass "项目自制 CC0 最小三角 GLB 已生成 (${GLB_SIZE} bytes)"

echo "-- prepare isolated project and object-first uploads --"
mkdir -p "${NAS_ROOT}/${UPLOAD_DIR}"
ADMIN_ID="$(mysql_exec "SELECT id FROM core_users WHERE username='${ADMIN_USER}' AND deleted=0 LIMIT 1;")"
VIEWER_ID="$(mysql_exec "SELECT id FROM core_users WHERE username='${VIEWER_USER}' AND deleted=0 LIMIT 1;")"
mysql_exec "INSERT INTO core_projects (code,name,industry_type,project_stage,project_manager_name,asset_status,asset_source,status,created_by,updated_by)
VALUES ('${PROJECT_CODE}','${PROJECT_NAME}','BIM','SMOKE','LW1A','ACTIVE','BIM_LW1A_SMOKE','ACTIVE',${ADMIN_ID},${ADMIN_ID});"
PROJECT_ID="$(mysql_exec "SELECT id FROM core_projects WHERE code='${PROJECT_CODE}' AND deleted=0 ORDER BY id DESC LIMIT 1;")"
mysql_exec "INSERT INTO data_asset_project_path_mappings (project_id,provider_code,nas_path,match_strategy,enabled,sort_order,remark,created_by,updated_by)
VALUES (${PROJECT_ID},'NAS','${NAS_ROOT}','PREFIX',1,-100,'BIM-LW1A isolated root',${ADMIN_ID},${ADMIN_ID});"
mysql_exec "INSERT INTO core_user_project_roles (user_id,project_id,role_id)
SELECT ${ADMIN_ID},${PROJECT_ID},id FROM core_roles WHERE code='PROJECT_ADMIN' AND deleted=0
ON DUPLICATE KEY UPDATE deleted=0,role_id=VALUES(role_id);"
mysql_exec "INSERT INTO core_user_project_roles (user_id,project_id,role_id)
SELECT ${VIEWER_ID},${PROJECT_ID},id FROM core_roles WHERE code='PROJECT_VIEWER' AND deleted=0
ON DUPLICATE KEY UPDATE deleted=0,role_id=VALUES(role_id);"

ADMIN_TOKEN="$(login "${ADMIN_USER}" "${ADMIN_PASSWORD}")"
ADMIN_TOKEN="$(switch_project "${ADMIN_TOKEN}" "${PROJECT_ID}")"
VIEWER_TOKEN="$(login "${VIEWER_USER}" "${VIEWER_PASSWORD}")"
VIEWER_TOKEN="$(switch_project "${VIEWER_TOKEN}" "${PROJECT_ID}")"
trial="$(put_json "${ADMIN_TOKEN}" "/api/data-steward/projects/${PROJECT_ID}/nas/write-trial" \
  "{\"enabled\":true,\"allowedRelativeRoots\":[\"${UPLOAD_DIR}\"],\"allowedRoleCodes\":[\"PROJECT_ADMIN\"],\"allowedUserIds\":[${ADMIN_ID}],\"trialModeNotice\":\"BIM-LW1A isolated fixture only.\"}")"
assert_ok "${trial}"

glb_upload="$(upload_model "${ADMIN_TOKEN}" "${TMP_DIR}/triangle.glb" 'model/gltf-binary')"
v2_upload="$(upload_model "${ADMIN_TOKEN}" "${TMP_DIR}/triangle-v2.glb" 'model/gltf-binary')"
concurrent_upload="$(upload_model "${ADMIN_TOKEN}" "${TMP_DIR}/concurrent.glb" 'model/gltf-binary')"
external_upload="$(upload_model "${ADMIN_TOKEN}" "${TMP_DIR}/external.gltf" 'model/gltf+json')"
unreadable_upload="$(upload_model "${ADMIN_TOKEN}" "${TMP_DIR}/unreadable.glb" 'model/gltf-binary')"
invalid_magic_upload="$(upload_model "${ADMIN_TOKEN}" "${TMP_DIR}/invalid-magic.glb" 'model/gltf-binary')"
invalid_version_upload="$(upload_model "${ADMIN_TOKEN}" "${TMP_DIR}/invalid-version.glb" 'model/gltf-binary')"
invalid_length_upload="$(upload_model "${ADMIN_TOKEN}" "${TMP_DIR}/invalid-length.glb" 'model/gltf-binary')"
assert_ok "${glb_upload}"; assert_ok "${v2_upload}"; assert_ok "${concurrent_upload}"
assert_ok "${external_upload}"; assert_ok "${unreadable_upload}"
assert_ok "${invalid_magic_upload}"; assert_ok "${invalid_version_upload}"; assert_ok "${invalid_length_upload}"
assert_safe "GLB upload" "${glb_upload}"
GLB_FILE_ID="$(json_expr "${glb_upload}" "data['data']['fileId']")"
V2_FILE_ID="$(json_expr "${v2_upload}" "data['data']['fileId']")"
CONCURRENT_FILE_ID="$(json_expr "${concurrent_upload}" "data['data']['fileId']")"
GLTF_FILE_ID="$(json_expr "${external_upload}" "data['data']['fileId']")"
UNREADABLE_FILE_ID="$(json_expr "${unreadable_upload}" "data['data']['fileId']")"
INVALID_MAGIC_FILE_ID="$(json_expr "${invalid_magic_upload}" "data['data']['fileId']")"
INVALID_VERSION_FILE_ID="$(json_expr "${invalid_version_upload}" "data['data']['fileId']")"
INVALID_LENGTH_FILE_ID="$(json_expr "${invalid_length_upload}" "data['data']['fileId']")"
if [[ ! -e "${NAS_ROOT}/${UPLOAD_DIR}/triangle.glb" ]]; then
  pass "fixture 仅写对象存储，隔离 NAS 根目录未生成模型本体"
else
  fail "fixture 意外写入隔离 NAS 根目录"
fi

nas_only_response="$(post_json "${ADMIN_TOKEN}" "/api/data-steward/projects/${PROJECT_ID}/file-resources" \
  "{\"originalName\":\"nas-only-${RUN_ID}.glb\",\"fileKind\":\"MODEL\",\"mimeType\":\"model/gltf-binary\",\"sizeBytes\":${GLB_SIZE},\"storageUri\":\"nas:///isolated/${RUN_ID}.glb\",\"checksum\":\"${GLB_SHA}\",\"versionNo\":\"V1\",\"processStatus\":\"PROCESSED\"}")"
assert_ok "${nas_only_response}"
NAS_ONLY_FILE_ID="$(json_expr "${nas_only_response}" "data['data']['id']")"
pass "隔离项目、管理员/查看者角色和可靠性测试文件已准备"

SOURCE_BEFORE="$(mysql_exec "SELECT CONCAT(COALESCE(so.size_bytes,0),'|',COALESCE(so.checksum,'')) FROM data_storage_objects so JOIN data_file_object_versions fov ON fov.storage_object_id=so.id WHERE fov.file_id=${GLB_FILE_ID} AND fov.active=1 AND fov.deleted=0 AND so.deleted=0 LIMIT 1;")"
STORAGE_OBJECT_COUNT_BEFORE="$(mysql_exec "SELECT COUNT(1) FROM data_storage_objects so JOIN data_file_object_versions fov ON fov.storage_object_id=so.id WHERE fov.file_id=${GLB_FILE_ID} AND so.deleted=0 AND fov.deleted=0;")"
GLANDAR_COUNT_BEFORE="$(mysql_exec "SELECT COUNT(1) FROM visualization_lightweight_jobs;")"

echo "-- authentication, permission and native job --"
unauth_status="$(curl -sS -o /dev/null -w '%{http_code}' -X POST \
  "${BASE_URL}/api/visualization-adapter/projects/${PROJECT_ID}/files/${GLB_FILE_ID}/conversion-jobs" \
  -H 'Content-Type: application/json' -d '{"confirmed":true}')"
[[ "${unauth_status}" == "401" ]] && pass "未登录创建任务被 401 拒绝" || fail "未登录状态异常: ${unauth_status}"

viewer_create="$(create_job "${VIEWER_TOKEN}" "${GLB_FILE_ID}")"
assert_error_code "${viewer_create}" "NATIVE_PREVIEW_CREATE_FORBIDDEN"
pass "项目查看者不能创建 conversion job"

unconfirmed_create="$(post_json "${ADMIN_TOKEN}" "/api/visualization-adapter/projects/${PROJECT_ID}/files/${GLB_FILE_ID}/conversion-jobs" \
  '{"confirmed":false,"previewProfile":"QUICK_3D","provider":"NATIVE_GLTF"}')"
assert_error_code "${unconfirmed_create}" "NATIVE_PREVIEW_CONFIRMATION_REQUIRED"
pass "未人工确认的 conversion job 被拒绝"

cross_file_id="$(mysql_exec "SELECT id FROM data_file_resources WHERE project_id=503 AND deleted=0 ORDER BY id LIMIT 1;")"
cross_response="$(create_job "${ADMIN_TOKEN}" "${cross_file_id}")"
if [[ "$(json_expr "${cross_response}" "data['code']!='OK'")" == "true" ]]; then
  pass "跨项目 fileId 被拒绝"
else
  fail "跨项目 fileId 意外通过"
fi

echo "-- concurrent idempotency arbitration --"
concurrent_path="/api/visualization-adapter/projects/${PROJECT_ID}/files/${CONCURRENT_FILE_ID}/conversion-jobs"
curl -sS --max-time 30 -o "${TMP_DIR}/concurrent-a.json" -w '%{http_code}' \
  -X POST "${BASE_URL}${concurrent_path}" \
  -H "Authorization: Bearer ${ADMIN_TOKEN}" -H 'Content-Type: application/json' \
  -d '{"confirmed":true,"previewProfile":"QUICK_3D","provider":"NATIVE_GLTF"}' \
  >"${TMP_DIR}/concurrent-a.status" &
concurrent_pid_a=$!
curl -sS --max-time 30 -o "${TMP_DIR}/concurrent-b.json" -w '%{http_code}' \
  -X POST "${BASE_URL}${concurrent_path}" \
  -H "Authorization: Bearer ${ADMIN_TOKEN}" -H 'Content-Type: application/json' \
  -d '{"confirmed":true,"previewProfile":"QUICK_3D","provider":"NATIVE_GLTF"}' \
  >"${TMP_DIR}/concurrent-b.status" &
concurrent_pid_b=$!
wait "${concurrent_pid_a}"
wait "${concurrent_pid_b}"
concurrent_status_a="$(cat "${TMP_DIR}/concurrent-a.status")"
concurrent_status_b="$(cat "${TMP_DIR}/concurrent-b.status")"
concurrent_response_a="$(cat "${TMP_DIR}/concurrent-a.json")"
concurrent_response_b="$(cat "${TMP_DIR}/concurrent-b.json")"
assert_ok "${concurrent_response_a}"
assert_ok "${concurrent_response_b}"
concurrent_job_a="$(json_expr "${concurrent_response_a}" "data['data']['jobId']")"
concurrent_job_b="$(json_expr "${concurrent_response_b}" "data['data']['jobId']")"
concurrent_artifact_a="$(json_expr "${concurrent_response_a}" "data['data']['artifact']['artifactId']")"
concurrent_artifact_b="$(json_expr "${concurrent_response_b}" "data['data']['artifact']['artifactId']")"
concurrent_reused_a="$(json_expr "${concurrent_response_a}" "data['data']['reused']==True")"
concurrent_reused_b="$(json_expr "${concurrent_response_b}" "data['data']['reused']==True")"
concurrent_counts="$(mysql_exec "SELECT CONCAT((SELECT COUNT(1) FROM visualization_conversion_jobs WHERE file_id=${CONCURRENT_FILE_ID} AND deleted=0),'|',(SELECT COUNT(1) FROM visualization_conversion_attempts a JOIN visualization_conversion_jobs j ON j.id=a.conversion_job_id WHERE j.file_id=${CONCURRENT_FILE_ID} AND a.deleted=0 AND j.deleted=0),'|',(SELECT COUNT(1) FROM data_preview_artifacts WHERE file_id=${CONCURRENT_FILE_ID} AND artifact_type='QUICK_3D' AND deleted=0));")"
if [[ "${concurrent_status_a}" == "200" && "${concurrent_status_b}" == "200" \
  && "${concurrent_job_a}" == "${concurrent_job_b}" \
  && "${concurrent_artifact_a}" == "${concurrent_artifact_b}" \
  && ( "${concurrent_reused_a}" == "true" || "${concurrent_reused_b}" == "true" ) \
  && "${concurrent_counts}" == "1|1|1" ]]; then
  pass "两个并发 POST 由数据库唯一键仲裁为同一 job / attempt / artifact"
else
  fail "并发幂等异常: http=${concurrent_status_a}/${concurrent_status_b} jobs=${concurrent_job_a}/${concurrent_job_b} artifacts=${concurrent_artifact_a}/${concurrent_artifact_b} counts=${concurrent_counts}"
fi

create_response="$(create_job "${ADMIN_TOKEN}" "${GLB_FILE_ID}")"
assert_ok "${create_response}"; assert_safe "native job" "${create_response}"
ready="$(json_expr "${create_response}" "data['data']['status']=='READY' and data['data']['selectedProvider']=='NATIVE_GLTF' and data['data']['previewProfile']=='QUICK_3D' and data['data']['artifact']['status']=='AVAILABLE'")"
[[ "${ready}" == "true" ]] && pass "有效 GLB 创建 READY job / attempt / QUICK_3D artifact" || fail "GLB job 未 READY: ${create_response}"
JOB_ID="$(json_expr "${create_response}" "data['data']['jobId']")"
ARTIFACT_ID="$(json_expr "${create_response}" "data['data']['artifact']['artifactId']")"

ADMIN_503_TOKEN="$(login "${ADMIN_USER}" "${ADMIN_PASSWORD}")"
ADMIN_503_TOKEN="$(switch_project "${ADMIN_503_TOKEN}" 503)"
cross_artifact_ticket="$(post_json "${ADMIN_503_TOKEN}" "/api/visualization-adapter/projects/503/artifacts/${ARTIFACT_ID}:viewer-ticket" '{}')"
if [[ "$(json_expr "${cross_artifact_ticket}" "data['code']!='OK'")" == "true" ]]; then
  pass "跨项目 artifact 票据申请被拒绝"
else
  fail "跨项目 artifact 票据申请意外通过"
fi

reuse_response="$(create_job "${ADMIN_TOKEN}" "${GLB_FILE_ID}")"
assert_ok "${reuse_response}"
reuse_ok="$(json_expr "${reuse_response}" "data['data']['jobId']==int('${JOB_ID}') and data['data']['artifact']['artifactId']==int('${ARTIFACT_ID}') and data['data']['reused']==True")"
attempt_count="$(mysql_exec "SELECT COUNT(1) FROM visualization_conversion_attempts WHERE conversion_job_id=${JOB_ID} AND deleted=0;")"
artifact_count="$(mysql_exec "SELECT COUNT(1) FROM data_preview_artifacts WHERE file_id=${GLB_FILE_ID} AND artifact_type='QUICK_3D' AND deleted=0;")"
if [[ "${reuse_ok}" == "true" && "${attempt_count}" == "1" && "${artifact_count}" == "1" ]]; then
  pass "重复提交复用同一 job/artifact，未增加 attempt"
else
  fail "幂等异常: attempts=${attempt_count} artifacts=${artifact_count}"
fi

job_response="$(curl -sS "${BASE_URL}/api/visualization-adapter/projects/${PROJECT_ID}/conversion-jobs/${JOB_ID}" -H "Authorization: Bearer ${ADMIN_TOKEN}")"
assert_ok "${job_response}"; assert_safe "job detail" "${job_response}"
pass "conversion job 可查询且响应已脱敏"

echo "-- failure boundaries --"
nas_only_job="$(create_job "${ADMIN_TOKEN}" "${NAS_ONLY_FILE_ID}")"
assert_error_code "${nas_only_job}" "OBJECT_STORAGE_REQUIRED"
external_job="$(create_job "${ADMIN_TOKEN}" "${GLTF_FILE_ID}")"
assert_error_code "${external_job}" "GLTF_EXTERNAL_DEPENDENCY_UNSUPPORTED"
mysql_exec "UPDATE data_storage_objects so JOIN data_file_object_versions fov ON fov.storage_object_id=so.id SET so.object_key=CONCAT('missing/',UUID(),'.glb') WHERE fov.file_id=${UNREADABLE_FILE_ID} AND fov.active=1 AND fov.deleted=0 AND so.deleted=0;"
unreadable_job="$(create_job "${ADMIN_TOKEN}" "${UNREADABLE_FILE_ID}")"
assert_error_code "${unreadable_job}" "ASSET_OBJECT_NOT_READABLE"
assert_safe "NAS_ONLY error" "${nas_only_job}"; assert_safe "external GLTF error" "${external_job}"; assert_safe "unreadable error" "${unreadable_job}"
pass "NAS_ONLY、对象不可读和外部依赖 GLTF 均明确失败"

for invalid_case in \
  "${INVALID_MAGIC_FILE_ID}:magic" \
  "${INVALID_VERSION_FILE_ID}:version" \
  "${INVALID_LENGTH_FILE_ID}:length"; do
  invalid_file_id="${invalid_case%%:*}"
  invalid_label="${invalid_case##*:}"
  invalid_response="$(create_job "${ADMIN_TOKEN}" "${invalid_file_id}")"
  assert_error_code "${invalid_response}" "GLB_INVALID"
  assert_safe "invalid GLB ${invalid_label}" "${invalid_response}"
done
invalid_ids="${INVALID_MAGIC_FILE_ID},${INVALID_VERSION_FILE_ID},${INVALID_LENGTH_FILE_ID}"
invalid_state="$(mysql_exec "SELECT CONCAT((SELECT COUNT(1) FROM visualization_conversion_jobs WHERE file_id IN (${invalid_ids}) AND status='FAILED' AND last_error_code='GLB_INVALID' AND deleted=0),'|',(SELECT COUNT(1) FROM visualization_conversion_attempts a JOIN visualization_conversion_jobs j ON j.id=a.conversion_job_id WHERE j.file_id IN (${invalid_ids}) AND a.status='FAILED' AND a.failure_code='GLB_INVALID' AND a.deleted=0 AND j.deleted=0),'|',(SELECT COUNT(1) FROM data_preview_artifacts WHERE file_id IN (${invalid_ids}) AND preview_status='AVAILABLE' AND deleted=0));")"
invalid_failure_messages="$(mysql_exec "SELECT CONCAT_WS(' ',COALESCE(GROUP_CONCAT(last_error_message SEPARATOR ' '),''),(SELECT COALESCE(GROUP_CONCAT(a.failure_message SEPARATOR ' '),'') FROM visualization_conversion_attempts a JOIN visualization_conversion_jobs j2 ON j2.id=a.conversion_job_id WHERE j2.file_id IN (${invalid_ids}) AND a.deleted=0 AND j2.deleted=0)) FROM visualization_conversion_jobs WHERE file_id IN (${invalid_ids}) AND deleted=0;")"
assert_safe "invalid GLB database failures" "${invalid_failure_messages}"
if [[ "${invalid_state}" == "3|3|0" ]]; then
  pass "错误 magic / version / length 的 GLB 均记录 FAILED，且未登记 AVAILABLE artifact"
else
  fail "无效 GLB 状态异常: ${invalid_state}"
fi

echo "-- viewer ticket and controlled artifact bytes --"
ticket_response="$(post_json "${VIEWER_TOKEN}" "/api/visualization-adapter/projects/${PROJECT_ID}/artifacts/${ARTIFACT_ID}:viewer-ticket" '{}')"
assert_ok "${ticket_response}"; assert_safe "artifact ticket" "${ticket_response}"
ticket_ok="$(json_expr "${ticket_response}" "data['data']['projectId']==int('${PROJECT_ID}') and data['data']['fileId']==int('${GLB_FILE_ID}') and data['data']['artifactId']==int('${ARTIFACT_ID}') and data['data']['action']=='VIEW' and bool(data['data']['traceId']) and bool(data['data']['expiresAt'])")"
[[ "${ticket_ok}" == "true" ]] && pass "查看者获得绑定 user/project/file/artifact/action/expiry 的短时票据" || fail "票据绑定异常"
TICKET="$(json_expr "${ticket_response}" "data['data']['ticket']")"
LAUNCH_URL="$(json_expr "${ticket_response}" "data['data']['launchUrl']")"
ticket_db="$(mysql_exec "SELECT CONCAT(user_id,'|',project_id,'|',file_id,'|',artifact_id,'|',action,'|',IF(expires_at>created_at,1,0)) FROM visualization_artifact_tickets WHERE ticket='${TICKET}';")"
[[ "${ticket_db}" == "${VIEWER_ID}|${PROJECT_ID}|${GLB_FILE_ID}|${ARTIFACT_ID}|VIEW|1" ]] && pass "数据库票据绑定与响应一致" || fail "票据数据库绑定异常: ${ticket_db}"

curl -fsS -D "${TMP_DIR}/artifact.headers" "${BASE_URL}/api/visualization-adapter/artifact-access/${TICKET}" -o "${TMP_DIR}/artifact.glb"
if cmp -s "${TMP_DIR}/triangle.glb" "${TMP_DIR}/artifact.glb" && [[ "$(head -c 4 "${TMP_DIR}/artifact.glb")" == "glTF" ]]; then
  pass "opaque ticket 返回有效 GLB 内容且与源对象一致"
else
  fail "artifact 内容与 fixture 不一致"
fi
assert_safe "artifact headers" "$(cat "${TMP_DIR}/artifact.headers")"

action_ticket_response="$(post_json "${VIEWER_TOKEN}" "/api/visualization-adapter/projects/${PROJECT_ID}/artifacts/${ARTIFACT_ID}:viewer-ticket" '{}')"
assert_ok "${action_ticket_response}"
action_ticket="$(json_expr "${action_ticket_response}" "data['data']['ticket']")"
mysql_exec "UPDATE visualization_artifact_tickets SET action='DOWNLOAD' WHERE ticket='${action_ticket}';"
action_ticket_status="$(curl -sS -o "${TMP_DIR}/invalid-action-ticket.json" -w '%{http_code}' "${BASE_URL}/api/visualization-adapter/artifact-access/${action_ticket}")"
action_ticket_body="$(cat "${TMP_DIR}/invalid-action-ticket.json")"
assert_error_code "${action_ticket_body}" "NATIVE_PREVIEW_TICKET_INVALID"
[[ "${action_ticket_status}" == "403" ]] && pass "非 VIEW 动作的 artifact ticket 被拒绝" || fail "非 VIEW ticket HTTP 状态异常: ${action_ticket_status}"

echo "-- real Three.js Viewer --"
if ! NODE_PATH="${PLAYWRIGHT_NODE_MODULES}" node -e "require.resolve('playwright')" >/dev/null 2>&1; then
  fail "未找到 Playwright，无法验证真实 Viewer"
else
  APP_URL="${APP_URL}" LAUNCH_URL="${LAUNCH_URL}" VIEWER_USER="${VIEWER_USER}" VIEWER_PASSWORD="${VIEWER_PASSWORD}" \
  SCREENSHOT_PATH="/Users/vc/Documents/数字化交付平台/tmp/bim-lw1a-native-viewer.png" \
  NODE_PATH="${PLAYWRIGHT_NODE_MODULES}" node <<'NODE'
const assert = require('node:assert/strict');
const { chromium } = require('playwright');

async function login(page) {
  await page.goto(`${process.env.APP_URL}/login`);
  await page.getByPlaceholder('请输入手机号或用户名').fill(process.env.VIEWER_USER);
  await page.getByPlaceholder('请输入密码').fill(process.env.VIEWER_PASSWORD);
  await page.getByRole('button', { name: '登录', exact: true }).click();
  await page.waitForURL(/data-steward|bim-collaboration/);
}

async function pixelStats(canvas) {
  return canvas.evaluate((element) => {
    const canvasElement = element;
    const gl = canvasElement.getContext('webgl2') || canvasElement.getContext('webgl');
    if (!gl) return { colored: 0, unique: 0 };
    const width = canvasElement.width;
    const height = canvasElement.height;
    const pixels = new Uint8Array(width * height * 4);
    gl.readPixels(0, 0, width, height, gl.RGBA, gl.UNSIGNED_BYTE, pixels);
    const colors = new Set();
    let colored = 0;
    for (let index = 0; index < pixels.length; index += 16) {
      const key = `${pixels[index]},${pixels[index + 1]},${pixels[index + 2]}`;
      colors.add(key);
      if (pixels[index + 2] > pixels[index] + 20 || pixels[index] > 230) colored += 1;
    }
    return { colored, unique: colors.size };
  });
}

(async () => {
  const browser = await chromium.launch({ channel: 'chrome', headless: true });
  try {
    const desktop = await browser.newPage({ viewport: { width: 1440, height: 900 } });
    await login(desktop);
    await desktop.goto(`${process.env.APP_URL}${process.env.LAUNCH_URL}`);
    const viewer = desktop.locator('[data-testid="native-gltf-viewer"]');
    await viewer.waitFor({ state: 'visible' });
    await desktop.waitForSelector('[data-testid="native-gltf-viewer"][data-viewer-ready="true"]', { timeout: 20_000 });
    const canvas = viewer.locator('canvas');
    const stats = await pixelStats(canvas);
    assert.ok(stats.unique >= 4 && stats.colored > 80, `blank canvas: ${JSON.stringify(stats)}`);
    const beforeRotate = await viewer.getAttribute('data-camera-position');
    const box = await canvas.boundingBox();
    assert.ok(box && box.width > 500 && box.height > 350, 'canvas size is unstable');
    await desktop.mouse.move(box.x + box.width * 0.5, box.y + box.height * 0.5);
    await desktop.mouse.down();
    await desktop.mouse.move(box.x + box.width * 0.68, box.y + box.height * 0.58, { steps: 8 });
    await desktop.mouse.up();
    await desktop.waitForTimeout(250);
    const afterRotate = await viewer.getAttribute('data-camera-position');
    assert.notEqual(afterRotate, beforeRotate, 'desktop rotate did not change camera');
    await desktop.mouse.wheel(0, -500);
    await desktop.waitForTimeout(250);
    const afterZoom = await viewer.getAttribute('data-camera-position');
    assert.notEqual(afterZoom, afterRotate, 'desktop zoom did not change camera');
    await desktop.getByRole('button', { name: '重置主视角' }).click();
    await desktop.getByRole('button', { name: '进入全屏' }).click();
    await desktop.waitForFunction(() => Boolean(document.fullscreenElement));
    await desktop.keyboard.press('Escape');
    await desktop.screenshot({ path: process.env.SCREENSHOT_PATH, fullPage: true });

    const mobile = await browser.newPage({ viewport: { width: 390, height: 844 }, isMobile: true, hasTouch: true });
    await login(mobile);
    await mobile.goto(`${process.env.APP_URL}${process.env.LAUNCH_URL}`);
    const mobileViewer = mobile.locator('[data-testid="native-gltf-viewer"]');
    await mobile.waitForSelector('[data-testid="native-gltf-viewer"][data-viewer-ready="true"]', { timeout: 20_000 });
    const mobileCanvas = mobileViewer.locator('canvas');
    const mobileBox = await mobileCanvas.boundingBox();
    const beforeTouch = await mobileViewer.getAttribute('data-camera-position');
    assert.ok(mobileBox && mobileBox.height > 300, 'mobile canvas collapsed');
    const cdp = await mobile.context().newCDPSession(mobile);
    const startX = mobileBox.x + mobileBox.width * 0.45;
    const startY = mobileBox.y + mobileBox.height * 0.45;
    await cdp.send('Input.dispatchTouchEvent', {
      type: 'touchStart',
      touchPoints: [{ x: startX, y: startY, id: 7, radiusX: 4, radiusY: 4, force: 1 }]
    });
    await cdp.send('Input.dispatchTouchEvent', {
      type: 'touchMove',
      touchPoints: [{ x: startX + 70, y: startY + 38, id: 7, radiusX: 4, radiusY: 4, force: 1 }]
    });
    await cdp.send('Input.dispatchTouchEvent', { type: 'touchEnd', touchPoints: [] });
    await mobile.waitForTimeout(250);
    assert.notEqual(await mobileViewer.getAttribute('data-camera-position'), beforeTouch, 'mobile touch rotate did not change camera');
    const overflow = await mobile.evaluate(() => document.documentElement.scrollWidth - document.documentElement.clientWidth);
    assert.ok(overflow <= 1, `mobile horizontal overflow=${overflow}`);
  } finally {
    await browser.close();
  }
})().catch((error) => { console.error(error); process.exit(1); });
NODE
  pass "Three.js Viewer 非空白，桌面旋转/缩放/重置/全屏和移动触控通过"
fi

echo "-- source immutability and version-bound tickets --"
SOURCE_AFTER="$(mysql_exec "SELECT CONCAT(COALESCE(so.size_bytes,0),'|',COALESCE(so.checksum,'')) FROM data_storage_objects so JOIN data_file_object_versions fov ON fov.storage_object_id=so.id WHERE fov.file_id=${GLB_FILE_ID} AND fov.active=1 AND fov.deleted=0 AND so.deleted=0 LIMIT 1;")"
STORAGE_OBJECT_COUNT_AFTER="$(mysql_exec "SELECT COUNT(1) FROM data_storage_objects so JOIN data_file_object_versions fov ON fov.storage_object_id=so.id WHERE fov.file_id=${GLB_FILE_ID} AND so.deleted=0 AND fov.deleted=0;")"
GLANDAR_COUNT_AFTER="$(mysql_exec "SELECT COUNT(1) FROM visualization_lightweight_jobs;")"
if [[ "${SOURCE_BEFORE}" == "${SOURCE_AFTER}" && "${STORAGE_OBJECT_COUNT_BEFORE}" == "${STORAGE_OBJECT_COUNT_AFTER}" && "${GLANDAR_COUNT_BEFORE}" == "${GLANDAR_COUNT_AFTER}" ]]; then
  pass "任务未复制/改写源对象，也未创建葛兰岱尔任务"
else
  fail "源对象或 legacy job 发生变化"
fi

old_version_id="$(mysql_exec "SELECT id FROM data_file_object_versions WHERE file_id=${GLB_FILE_ID} AND active=1 AND deleted=0 LIMIT 1;")"
v2_source_version_id="$(mysql_exec "SELECT id FROM data_file_object_versions WHERE file_id=${V2_FILE_ID} AND active=1 AND deleted=0 LIMIT 1;")"
mysql_exec "UPDATE data_file_object_versions SET active=0 WHERE id=${old_version_id}; INSERT INTO data_file_object_versions (file_id,storage_object_id,version_no,active,storage_state,migration_status,checksum,content_type,size_bytes,last_verified_at,created_by,updated_by) SELECT ${GLB_FILE_ID},storage_object_id,'V2',1,storage_state,migration_status,checksum,content_type,size_bytes,last_verified_at,${ADMIN_ID},${ADMIN_ID} FROM data_file_object_versions WHERE id=${v2_source_version_id};"
v2_create_response="$(create_job "${ADMIN_TOKEN}" "${GLB_FILE_ID}")"
assert_ok "${v2_create_response}"
V2_JOB_ID="$(json_expr "${v2_create_response}" "data['data']['jobId']")"
V2_ARTIFACT_ID="$(json_expr "${v2_create_response}" "data['data']['artifact']['artifactId']")"
if [[ "${V2_JOB_ID}" != "${JOB_ID}" && "${V2_ARTIFACT_ID}" == "${ARTIFACT_ID}" ]]; then
  pass "v2 重新准备产生新 job，并安全更新同一 artifact 台账"
else
  fail "v2 job/artifact 更新异常: job=${JOB_ID}->${V2_JOB_ID} artifact=${ARTIFACT_ID}->${V2_ARTIFACT_ID}"
fi

old_ticket_status="$(curl -sS -o "${TMP_DIR}/old-ticket.json" -w '%{http_code}' "${BASE_URL}/api/visualization-adapter/artifact-access/${TICKET}")"
old_ticket_body="$(cat "${TMP_DIR}/old-ticket.json")"
assert_error_code "${old_ticket_body}" "NATIVE_PREVIEW_TICKET_INVALID"
assert_safe "old v1 ticket failure" "${old_ticket_body}"
[[ "${old_ticket_status}" == "403" ]] && pass "artifact 更新为 v2 后，v1 旧 ticket 被拒绝" || fail "v1 旧 ticket HTTP 状态异常: ${old_ticket_status}"

v2_ticket_response="$(post_json "${VIEWER_TOKEN}" "/api/visualization-adapter/projects/${PROJECT_ID}/artifacts/${ARTIFACT_ID}:viewer-ticket" '{}')"
assert_ok "${v2_ticket_response}"
v2_ticket="$(json_expr "${v2_ticket_response}" "data['data']['ticket']")"
curl -fsS "${BASE_URL}/api/visualization-adapter/artifact-access/${v2_ticket}" -o "${TMP_DIR}/artifact-v2.glb"
if cmp -s "${TMP_DIR}/triangle-v2.glb" "${TMP_DIR}/artifact-v2.glb"; then
  pass "v2 新 ticket 只读取 v2 对象内容"
else
  fail "v2 新 ticket 返回内容不一致"
fi

echo "-- OpenAPI and database traceability --"
openapi="$(curl -sS "${BASE_URL}/v3/api-docs")"
OPENAPI="${openapi}" python3 - <<'PY'
import json, os
paths = json.loads(os.environ["OPENAPI"])["paths"]
required = {
    "/api/visualization-adapter/projects/{projectId}/files/{fileId}/conversion-jobs",
    "/api/visualization-adapter/projects/{projectId}/conversion-jobs/{jobId}",
    "/api/visualization-adapter/projects/{projectId}/artifacts/{artifactId}:viewer-ticket",
    "/api/visualization-adapter/artifact-access/{ticket}",
}
assert required <= set(paths), sorted(required - set(paths))
PY
trace_count="$(mysql_exec "SELECT COUNT(1) FROM data_preview_artifacts pa JOIN data_file_derivatives d ON d.id=pa.derivative_id JOIN visualization_conversion_jobs j ON j.id=pa.conversion_job_id WHERE pa.id=${ARTIFACT_ID} AND pa.source_object_version_id=j.source_object_version_id AND d.source_object_version_id=j.source_object_version_id AND pa.deleted=0 AND d.deleted=0 AND j.deleted=0;")"
[[ "${trace_count}" == "1" ]] && pass "job/attempt/derivative/artifact 可追踪到同一源对象版本" || fail "产物追踪关系异常"
pass "OpenAPI 包含 LW1A 四个接口"

echo "=== BIM-LW1A RESULT: PASS=${PASS} FAIL=${FAIL} ==="
[[ "${FAIL}" -eq 0 ]]
