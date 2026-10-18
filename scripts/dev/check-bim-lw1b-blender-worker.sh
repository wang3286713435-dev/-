#!/usr/bin/env bash
# BIM-LW1B fixtures are project-authored and released as CC0-1.0.
set -euo pipefail

BASE_URL="${BASE_URL:-http://127.0.0.1:8080}"
APP_URL="${APP_URL:-http://127.0.0.1:5173}"
ADMIN_USER="${ADMIN_USER:-admin}"
ADMIN_PASSWORD="${ADMIN_PASSWORD:-123456}"
DB_CONTAINER="${DB_CONTAINER:-delivery-mysql}"
DB_NAME="${DB_NAME:-delivery_platform}"
DB_USER="${DB_USER:-root}"
DB_PASSWORD="${DB_PASSWORD:-root123}"
BLENDER_EXECUTABLE="${BIM_BLENDER_EXECUTABLE:-}"
RUN_ID="${RUN_ID:-$(date +%Y%m%d%H%M%S)-$$}"
PROJECT_CODE="BIM-LW1B-${RUN_ID}"
PROJECT_NAME="BIM-LW1B隔离转换测试${RUN_ID}"
NAS_ROOT="/tmp/delivery-bim-lw1b-${RUN_ID}"
UPLOAD_DIR="blender-worker-fixtures"
TMP_DIR="$(mktemp -d /tmp/delivery-bim-lw1b.XXXXXX)"
WORK_ROOT="${BIM_BLENDER_WORK_ROOT:-/tmp/zhuoyu-blender-worker}"
SECONDARY_PORT="${BIM_LW1B_SECONDARY_PORT:-18089}"
SECONDARY_DB="delivery_bim_lw1b_${RUN_ID//[^0-9A-Za-z]/_}"
SECONDARY_USER="lw1b.test.admin"
SECONDARY_PASSWORD="LW1B-Test-Only"
PROJECT_ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
APP_JAR="${BIM_LW1B_APP_JAR:-${PROJECT_ROOT}/backend/delivery-app/target/delivery-app-1.0.0-SNAPSHOT.jar}"
PLAYWRIGHT_NODE_MODULES="${PLAYWRIGHT_NODE_MODULES:-${HOME}/.cache/codex-runtimes/codex-primary-runtime/dependencies/node/node_modules}"

PASS=0
FAIL=0
PROJECT_ID=""
ADMIN_ID=""
ADMIN_TOKEN=""
SECONDARY_PID=""
SECONDARY_LOG=""
SECONDARY_SEQUENCE=0

pass() { PASS=$((PASS + 1)); printf '  [PASS] %s\n' "$1"; }
fail() { FAIL=$((FAIL + 1)); printf '  [FAIL] %s\n' "$1" >&2; }

mysql_exec() {
  docker exec "${DB_CONTAINER}" mysql --default-character-set=utf8mb4 \
    -u"${DB_USER}" -p"${DB_PASSWORD}" "${DB_NAME}" -N -B -e "$1"
}

mysql_root() {
  docker exec "${DB_CONTAINER}" mysql --default-character-set=utf8mb4 \
    -u"${DB_USER}" -p"${DB_PASSWORD}" -N -B -e "$1"
}

mysql_secondary() {
  docker exec "${DB_CONTAINER}" mysql --default-character-set=utf8mb4 \
    -u"${DB_USER}" -p"${DB_PASSWORD}" "${SECONDARY_DB}" -N -B -e "$1"
}

json_expr() {
  RESPONSE="$1" EXPR="$2" python3 - <<'PY'
import json, os
data = json.loads(os.environ["RESPONSE"])
scope = {"__builtins__": {}, "data": data, "len": len, "all": all, "any": any, "bool": bool, "int": int, "str": str, "next": next}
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
    r"\bexecutable\b", r"\bworkRoot\b", r"\bcommand line\b", r'"secret"', r'"password"',
    r"\braw row\b", r'"sql"'
]
for pattern in patterns:
    assert not re.search(pattern, payload, re.IGNORECASE), (os.environ["LABEL"], pattern, payload[:1200])
PY
}

login_at() {
  local base="$1" username="$2" password="$3" response
  response="$(curl -sS -X POST "${base}/api/core/auth/login" \
    -H 'Content-Type: application/json' \
    -d "{\"username\":\"${username}\",\"password\":\"${password}\"}")"
  assert_ok "${response}"
  json_expr "${response}" "data['data']['accessToken']"
}

post_json_at() {
  local base="$1" token="$2" path="$3" body="${4:-{}}"
  curl -sS -X POST "${base}${path}" \
    -H "Authorization: Bearer ${token}" -H 'Content-Type: application/json' -d "${body}"
}

put_json_at() {
  local base="$1" token="$2" path="$3" body="$4"
  curl -sS -X PUT "${base}${path}" \
    -H "Authorization: Bearer ${token}" -H 'Content-Type: application/json' -d "${body}"
}

switch_project_at() {
  local base="$1" token="$2" project_id="$3" response
  response="$(post_json_at "${base}" "${token}" "/api/core/projects/${project_id}:switch" '{}')"
  assert_ok "${response}"
  json_expr "${response}" "data['data']['accessToken']"
}

upload_model_at() {
  local base="$1" token="$2" project_id="$3" path="$4" content_type="$5"
  curl -sS --max-time 90 -X POST "${base}/api/data-steward/projects/${project_id}/nas/files:upload" \
    -H "Authorization: Bearer ${token}" \
    -F "parentPath=${UPLOAD_DIR}" -F 'fileKind=MODEL' -F 'discipline=SMOKE' -F 'versionNo=V1' \
    -F "file=@${path};type=${content_type}"
}

create_job_at() {
  local base="$1" token="$2" project_id="$3" file_id="$4"
  post_json_at "${base}" "${token}" "/api/visualization-adapter/projects/${project_id}/files/${file_id}/conversion-jobs" \
    '{"confirmed":true,"previewProfile":"QUICK_3D","provider":"BLENDER"}'
}

fetch_job() {
  local token="$1" job_id="$2"
  curl -sS "${BASE_URL}/api/visualization-adapter/projects/${PROJECT_ID}/conversion-jobs/${job_id}" \
    -H "Authorization: Bearer ${token}"
}

wait_terminal_job() {
  local token="$1" job_id="$2" response status
  for _ in {1..240}; do
    response="$(fetch_job "${token}" "${job_id}")"
    assert_ok "${response}"
    status="$(json_expr "${response}" "data['data']['status']")"
    if [[ "${status}" == "READY" || "${status}" == "FAILED" ]]; then
      printf '%s' "${response}"
      return 0
    fi
    sleep 1
  done
  return 1
}

stop_secondary() {
  if [[ -n "${SECONDARY_PID}" ]] && kill -0 "${SECONDARY_PID}" >/dev/null 2>&1; then
    kill "${SECONDARY_PID}" >/dev/null 2>&1 || true
    wait "${SECONDARY_PID}" >/dev/null 2>&1 || true
  fi
  SECONDARY_PID=""
}

process_effectively_gone() {
  local pid="$1" state
  if ! kill -0 "${pid}" >/dev/null 2>&1; then
    return 0
  fi
  state="$(ps -p "${pid}" -o state= 2>/dev/null | tr -d '[:space:]')"
  [[ -z "${state}" || "${state}" == Z* ]]
}

terminate_lifecycle_fixture_processes() {
  local pid_file="${TMP_DIR}/lifecycle-processes.pid" pid found=false
  [[ -f "${pid_file}" ]] || return 0
  while IFS= read -r pid; do
    if [[ "${pid}" =~ ^[0-9]+$ ]] && kill -0 "${pid}" >/dev/null 2>&1; then
      found=true
      kill -CONT "${pid}" >/dev/null 2>&1 || true
      kill -TERM "${pid}" >/dev/null 2>&1 || true
    fi
  done < <(awk -F= '$1=="wrapper" || $1=="blender" {print $2}' "${pid_file}")
  if [[ "${found}" == "true" ]]; then
    sleep 1
    while IFS= read -r pid; do
      if [[ "${pid}" =~ ^[0-9]+$ ]] && kill -0 "${pid}" >/dev/null 2>&1; then
        kill -KILL "${pid}" >/dev/null 2>&1 || true
      fi
    done < <(awk -F= '$1=="wrapper" || $1=="blender" {print $2}' "${pid_file}")
  fi
}

start_secondary() {
  local enabled="$1" timeout="$2"
  local secondary_executable="${3:-${BLENDER_EXECUTABLE}}"
  SECONDARY_SEQUENCE=$((SECONDARY_SEQUENCE + 1))
  local log_file="${TMP_DIR}/secondary-${SECONDARY_SEQUENCE}-${enabled}-${timeout}.log"
  SECONDARY_LOG="${log_file}"
  stop_secondary
  if lsof -t -iTCP:"${SECONDARY_PORT}" -sTCP:LISTEN >/dev/null 2>&1; then
    echo "Secondary test port ${SECONDARY_PORT} is already in use" >&2
    return 1
  fi
  env SERVER_PORT="${SECONDARY_PORT}" \
    DELIVERY_DB_URL="jdbc:mysql://127.0.0.1:3306/${SECONDARY_DB}?useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=UTC&characterEncoding=utf8" \
    DELIVERY_DB_USERNAME="${DB_USER}" DELIVERY_DB_PASSWORD="${DB_PASSWORD}" \
    BIM_BLENDER_ENABLED="${enabled}" BIM_BLENDER_EXECUTABLE="${secondary_executable}" \
    BIM_BLENDER_TIMEOUT_SECONDS="${timeout}" BIM_BLENDER_MAX_CONCURRENCY=1 \
    java -jar "${APP_JAR}" \
    --spring.config.additional-location=file:/Users/vc/.zhuoyu-delivery/application-nas-minio.properties \
    '--spring.flyway.ignore-migration-patterns=*:missing' >"${log_file}" 2>&1 &
  SECONDARY_PID=$!
  for _ in {1..120}; do
    if curl -fsS "http://127.0.0.1:${SECONDARY_PORT}/actuator/health" >/dev/null 2>&1; then
      return 0
    fi
    if ! kill -0 "${SECONDARY_PID}" >/dev/null 2>&1; then
      tail -100 "${log_file}" >&2
      return 1
    fi
    sleep 1
  done
  tail -100 "${log_file}" >&2
  return 1
}

cleanup() {
  set +e
  stop_secondary
  terminate_lifecycle_fixture_processes
  if [[ -n "${PROJECT_ID}" ]]; then
    mysql_exec "DELETE FROM visualization_artifact_tickets WHERE project_id=${PROJECT_ID};" >/dev/null 2>&1
    mysql_exec "UPDATE data_preview_artifacts SET deleted=1, delete_token=id WHERE file_id IN (SELECT id FROM data_file_resources WHERE project_id=${PROJECT_ID});" >/dev/null 2>&1
    mysql_exec "UPDATE data_file_derivatives SET deleted=1, delete_token=id WHERE file_id IN (SELECT id FROM data_file_resources WHERE project_id=${PROJECT_ID});" >/dev/null 2>&1
    mysql_exec "UPDATE data_storage_objects SET deleted=1, delete_token=id WHERE source_provider='DERIVATIVE' AND id IN (SELECT output_glb_object_id FROM visualization_conversion_attempts a JOIN visualization_conversion_jobs j ON j.id=a.conversion_job_id WHERE j.project_id=${PROJECT_ID} UNION SELECT thumbnail_object_id FROM visualization_conversion_attempts a JOIN visualization_conversion_jobs j ON j.id=a.conversion_job_id WHERE j.project_id=${PROJECT_ID});" >/dev/null 2>&1
    mysql_exec "UPDATE visualization_conversion_attempts SET deleted=1, delete_token=id WHERE conversion_job_id IN (SELECT id FROM visualization_conversion_jobs WHERE project_id=${PROJECT_ID});" >/dev/null 2>&1
    mysql_exec "UPDATE visualization_conversion_jobs SET deleted=1, delete_token=id WHERE project_id=${PROJECT_ID};" >/dev/null 2>&1
    mysql_exec "UPDATE data_storage_objects SET deleted=1, delete_token=id WHERE id IN (SELECT storage_object_id FROM data_file_object_versions WHERE file_id IN (SELECT id FROM data_file_resources WHERE project_id=${PROJECT_ID}));" >/dev/null 2>&1
    mysql_exec "UPDATE data_file_object_versions SET deleted=1, delete_token=id, active=0 WHERE file_id IN (SELECT id FROM data_file_resources WHERE project_id=${PROJECT_ID});" >/dev/null 2>&1
    mysql_exec "UPDATE data_nas_write_trial_configs SET deleted=1, delete_token=id WHERE project_id=${PROJECT_ID};" >/dev/null 2>&1
    mysql_exec "UPDATE data_file_resources SET deleted=1, delete_token=id WHERE project_id=${PROJECT_ID};" >/dev/null 2>&1
    mysql_exec "UPDATE data_nas_directory_records SET deleted=1, delete_token=id WHERE project_id=${PROJECT_ID};" >/dev/null 2>&1
    mysql_exec "UPDATE data_asset_project_path_mappings SET deleted=1, delete_token=id WHERE project_id=${PROJECT_ID};" >/dev/null 2>&1
    mysql_exec "UPDATE core_user_project_roles SET deleted=1 WHERE project_id=${PROJECT_ID};" >/dev/null 2>&1
    mysql_exec "UPDATE core_projects SET deleted=1, status='INACTIVE', asset_status='ARCHIVED' WHERE id=${PROJECT_ID};" >/dev/null 2>&1
  fi
  mysql_root "DROP DATABASE IF EXISTS ${SECONDARY_DB};" >/dev/null 2>&1
  rm -rf "${NAS_ROOT}" "${TMP_DIR}" "${EXTERNAL_MARKER:-}" >/dev/null 2>&1
}
trap cleanup EXIT

echo "=== BIM-LW1B Blender isolated conversion worker ==="
if [[ ! -x "${BLENDER_EXECUTABLE}" ]]; then
  echo "BIM_BLENDER_EXECUTABLE must point to an executable Blender binary" >&2
  exit 2
fi
if [[ ! -f "${APP_JAR}" ]]; then
  echo "Runtime jar not found: build and stage tmp/run-logs/delivery-app-bim-lw1b.jar first" >&2
  exit 2
fi

echo "-- generate CC0 OBJ / STL / FBX fixtures --"
cat >"${TMP_DIR}/triangle.obj" <<'OBJ'
o triangle
v -1.0 -0.8 0.0
v 1.0 -0.8 0.0
v 0.0 1.0 0.0
f 1 2 3
OBJ
cat >"${TMP_DIR}/solid.stl" <<'STL'
solid tetra
facet normal 0 0 -1
 outer loop
  vertex 0 0 0
  vertex 1 0 0
  vertex 0 1 0
 endloop
endfacet
facet normal 0 -1 1
 outer loop
  vertex 0 0 0
  vertex 0 0 1
  vertex 1 0 0
 endloop
endfacet
facet normal 1 1 1
 outer loop
  vertex 1 0 0
  vertex 0 0 1
  vertex 0 1 0
 endloop
endfacet
facet normal -1 0 1
 outer loop
  vertex 0 1 0
  vertex 0 0 1
  vertex 0 0 0
 endloop
endfacet
endsolid tetra
STL
cat >"${TMP_DIR}/make_fbx.py" <<'PY'
import bpy
bpy.ops.wm.read_factory_settings(use_empty=True)
bpy.ops.mesh.primitive_cube_add(size=2)
bpy.context.object.name = "CC0_Cube"
bpy.ops.export_scene.fbx(filepath=__import__('sys').argv[-1], use_selection=False)
PY
"${BLENDER_EXECUTABLE}" --background --factory-startup --python "${TMP_DIR}/make_fbx.py" -- "${TMP_DIR}/cube.fbx" >/dev/null 2>&1
cp "${TMP_DIR}/triangle.obj" "${TMP_DIR}/concurrent.obj"
cp "${TMP_DIR}/triangle.obj" "${TMP_DIR}/retry.obj"
cp "${TMP_DIR}/triangle.obj" "${TMP_DIR}/lease.obj"
cp "${TMP_DIR}/triangle.obj" "${TMP_DIR}/lifecycle.obj"
printf 'this is not a model\n' >"${TMP_DIR}/invalid.obj"
EXTERNAL_MARKER="${TMP_DIR}/../lw1b-external-marker-${RUN_ID}.mtl"
printf 'external marker must remain untouched\n' >"${EXTERNAL_MARKER}"
EXTERNAL_MARKER_HASH_BEFORE="$(shasum -a 256 "${EXTERNAL_MARKER}" | awk '{print $1}')"
cat >"${TMP_DIR}/external-reference.obj" <<OBJ
mtllib ${EXTERNAL_MARKER}
o external-reference
v 0 0 0
v 1 0 0
v 0 1 0
f 1 2 3
OBJ
pass "OBJ / STL / FBX 固定样本已生成"

echo "-- clean database migration and fail-closed provider --"
mysql_root "DROP DATABASE IF EXISTS ${SECONDARY_DB}; CREATE DATABASE ${SECONDARY_DB} CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci;"
start_secondary false 180
secondary_base="http://127.0.0.1:${SECONDARY_PORT}"
secondary_admin_id="$(mysql_secondary "SELECT id FROM core_users WHERE deleted=0 ORDER BY id LIMIT 1;")"
mysql_secondary "UPDATE core_users SET username='${SECONDARY_USER}', password_hash='{noop}${SECONDARY_PASSWORD}', status='ACTIVE' WHERE id=${secondary_admin_id};"
secondary_token="$(login_at "${secondary_base}" "${SECONDARY_USER}" "${SECONDARY_PASSWORD}")"
disabled_capabilities="$(curl -sS "${secondary_base}/api/visualization-adapter/providers/capabilities" -H "Authorization: Bearer ${secondary_token}")"
assert_ok "${disabled_capabilities}"; assert_safe "disabled capability" "${disabled_capabilities}"
disabled_state="$(json_expr "${disabled_capabilities}" "next(item for item in data['data'] if item['providerId']=='BLENDER')['implementationState']")"
if [[ "${disabled_state}" == "NOT_CONFIGURED" && "$(mysql_secondary "SELECT COUNT(1) FROM visualization_conversion_jobs;")" == "0" ]]; then
  pass "干净数据库 V44 成功，Blender 默认关闭且不会创建假 READY"
else
  fail "默认关闭状态异常: ${disabled_state}"
fi
stop_secondary

echo "-- provider capability and isolated project --"
ADMIN_ID="$(mysql_exec "SELECT id FROM core_users WHERE username='${ADMIN_USER}' AND deleted=0 LIMIT 1;")"
mysql_exec "INSERT INTO core_projects (code,name,industry_type,project_stage,project_manager_name,asset_status,asset_source,status,created_by,updated_by)
VALUES ('${PROJECT_CODE}','${PROJECT_NAME}','BIM','SMOKE','LW1B','ACTIVE','BIM_LW1B_SMOKE','ACTIVE',${ADMIN_ID},${ADMIN_ID});"
PROJECT_ID="$(mysql_exec "SELECT id FROM core_projects WHERE code='${PROJECT_CODE}' AND deleted=0 ORDER BY id DESC LIMIT 1;")"
mkdir -p "${NAS_ROOT}/${UPLOAD_DIR}"
mysql_exec "INSERT INTO data_asset_project_path_mappings (project_id,provider_code,nas_path,match_strategy,enabled,sort_order,remark,created_by,updated_by)
VALUES (${PROJECT_ID},'NAS','${NAS_ROOT}','PREFIX',1,-100,'BIM-LW1B isolated root',${ADMIN_ID},${ADMIN_ID});"
mysql_exec "INSERT INTO core_user_project_roles (user_id,project_id,role_id)
SELECT ${ADMIN_ID},${PROJECT_ID},id FROM core_roles WHERE code='PROJECT_ADMIN' AND deleted=0
ON DUPLICATE KEY UPDATE deleted=0,role_id=VALUES(role_id);"
ADMIN_TOKEN="$(login_at "${BASE_URL}" "${ADMIN_USER}" "${ADMIN_PASSWORD}")"
ADMIN_TOKEN="$(switch_project_at "${BASE_URL}" "${ADMIN_TOKEN}" "${PROJECT_ID}")"
trial="$(put_json_at "${BASE_URL}" "${ADMIN_TOKEN}" "/api/data-steward/projects/${PROJECT_ID}/nas/write-trial" \
  "{\"enabled\":true,\"allowedRelativeRoots\":[\"${UPLOAD_DIR}\"],\"allowedRoleCodes\":[\"PROJECT_ADMIN\"],\"allowedUserIds\":[${ADMIN_ID}],\"trialModeNotice\":\"BIM-LW1B isolated fixture only.\"}")"
assert_ok "${trial}"
capabilities="$(curl -sS "${BASE_URL}/api/visualization-adapter/providers/capabilities" -H "Authorization: Bearer ${ADMIN_TOKEN}")"
assert_ok "${capabilities}"; assert_safe "available capability" "${capabilities}"
available="$(json_expr "${capabilities}" "next(item for item in data['data'] if item['providerId']=='BLENDER')['implementationState']=='AVAILABLE'")"
[[ "${available}" == "true" ]] && pass "BLENDER capability 为 AVAILABLE，响应未暴露本机配置" || fail "BLENDER capability 不可用"

for spec in "OBJ:triangle.obj:model/obj" "STL:solid.stl:model/stl" "FBX:cube.fbx:application/octet-stream"; do
  format="${spec%%:*}"; rest="${spec#*:}"; name="${rest%%:*}"; mime="${rest#*:}"
  upload="$(upload_model_at "${BASE_URL}" "${ADMIN_TOKEN}" "${PROJECT_ID}" "${TMP_DIR}/${name}" "${mime}")"
  assert_ok "${upload}"; assert_safe "${format} upload" "${upload}"
  file_id="$(json_expr "${upload}" "data['data']['fileId']")"
  printf -v "${format}_FILE_ID" '%s' "${file_id}"
  if [[ "${format}" == "OBJ" ]]; then
    SOURCE_BEFORE="$(mysql_exec "SELECT CONCAT(fov.id,'|',COALESCE(fov.size_bytes,0),'|',COALESCE(fov.checksum,''),'|',COALESCE(so.size_bytes,0),'|',COALESCE(so.checksum,'')) FROM data_file_object_versions fov JOIN data_storage_objects so ON so.id=fov.storage_object_id WHERE fov.file_id=${file_id} AND fov.active=1 AND fov.deleted=0 AND so.deleted=0 LIMIT 1;")"
  fi
  response_file="${TMP_DIR}/${format}.job.json"
  elapsed="$(curl -sS -o "${response_file}" -w '%{time_total}' -X POST \
    "${BASE_URL}/api/visualization-adapter/projects/${PROJECT_ID}/files/${file_id}/conversion-jobs" \
    -H "Authorization: Bearer ${ADMIN_TOKEN}" -H 'Content-Type: application/json' \
    -d '{"confirmed":true,"previewProfile":"QUICK_3D","provider":"BLENDER"}')"
  create_response="$(cat "${response_file}")"
  assert_ok "${create_response}"; assert_safe "${format} queued job" "${create_response}"
  queued="$(json_expr "${create_response}" "data['data']['status']=='QUEUED' and data['data']['selectedProvider']=='BLENDER'")"
  fast="$(python3 -c "print('true' if float('${elapsed}') < 2.0 else 'false')")"
  [[ "${queued}" == "true" && "${fast}" == "true" ]] && pass "${format} HTTP 在转换前快速返回 QUEUED (${elapsed}s)" || fail "${format} 入队响应异常"
  job_id="$(json_expr "${create_response}" "data['data']['jobId']")"
  printf -v "${format}_JOB_ID" '%s' "${job_id}"
done

for format in OBJ STL FBX; do
  job_var="${format}_JOB_ID"
  terminal="$(wait_terminal_job "${ADMIN_TOKEN}" "${!job_var}")"
  assert_safe "${format} terminal job" "${terminal}"
  ready="$(json_expr "${terminal}" "data['data']['status']=='READY' and data['data']['artifact']['artifactType']=='QUICK_3D' and data['data']['thumbnailArtifact']['artifactType']=='THUMBNAIL' and len(data['data']['artifacts'])==2")"
  [[ "${ready}" == "true" ]] && pass "${format} 真实生成 READY GLB + PNG" || fail "${format} 未生成完整产物: ${terminal}"
  printf -v "${format}_RESPONSE" '%s' "${terminal}"
done

echo "-- idempotency, controlled artifacts, Viewer and source immutability --"
OBJ_ARTIFACT_ID="$(json_expr "${OBJ_RESPONSE}" "data['data']['artifact']['artifactId']")"
OBJ_THUMBNAIL_ID="$(json_expr "${OBJ_RESPONSE}" "data['data']['thumbnailArtifact']['artifactId']")"
reuse="$(create_job_at "${BASE_URL}" "${ADMIN_TOKEN}" "${PROJECT_ID}" "${OBJ_FILE_ID}")"
assert_ok "${reuse}"
reuse_ok="$(json_expr "${reuse}" "data['data']['jobId']==int('${OBJ_JOB_ID}') and data['data']['reused']==True")"
counts="$(mysql_exec "SELECT CONCAT((SELECT COUNT(1) FROM visualization_conversion_jobs WHERE file_id=${OBJ_FILE_ID} AND deleted=0),'|',(SELECT COUNT(1) FROM data_preview_artifacts WHERE file_id=${OBJ_FILE_ID} AND artifact_type='QUICK_3D' AND deleted=0),'|',(SELECT COUNT(1) FROM data_preview_artifacts WHERE file_id=${OBJ_FILE_ID} AND artifact_type='THUMBNAIL' AND deleted=0));")"
[[ "${reuse_ok}" == "true" && "${counts}" == "1|1|1" ]] && pass "重复提交幂等复用同一 job，GLB/thumbnail 各一个 active 产物" || fail "幂等计数异常: ${counts}"

for artifact_spec in "GLB:${OBJ_ARTIFACT_ID}" "PNG:${OBJ_THUMBNAIL_ID}"; do
  kind="${artifact_spec%%:*}"; artifact_id="${artifact_spec##*:}"
  ticket_response="$(post_json_at "${BASE_URL}" "${ADMIN_TOKEN}" "/api/visualization-adapter/projects/${PROJECT_ID}/artifacts/${artifact_id}:viewer-ticket" '{}')"
  assert_ok "${ticket_response}"; assert_safe "${kind} ticket" "${ticket_response}"
  ticket="$(json_expr "${ticket_response}" "data['data']['ticket']")"
  artifact_extension="$(printf '%s' "${kind}" | tr '[:upper:]' '[:lower:]')"
  curl -fsS "${BASE_URL}/api/visualization-adapter/artifact-access/${ticket}" -o "${TMP_DIR}/artifact.${artifact_extension}"
  if [[ "${kind}" == "GLB" ]]; then
    [[ "$(head -c 4 "${TMP_DIR}/artifact.glb")" == "glTF" ]] && pass "受控 ticket 返回有效 GLB 2.0" || fail "GLB ticket 内容无效"
    LAUNCH_URL="$(json_expr "${ticket_response}" "data['data']['launchUrl']")"
  else
    PNG_PATH="${TMP_DIR}/artifact.png" python3 - <<'PY'
import os, struct
with open(os.environ['PNG_PATH'], 'rb') as stream:
    data = stream.read(24)
assert data[:8] == b'\x89PNG\r\n\x1a\n', data[:8]
width, height = struct.unpack('>II', data[16:24])
assert width > 0 and height > 0, (width, height)
PY
    pass "受控 ticket 返回可解码且非空的 PNG 缩略图"
  fi
done

if NODE_PATH="${PLAYWRIGHT_NODE_MODULES}" node -e "require.resolve('playwright')" >/dev/null 2>&1; then
  APP_URL="${APP_URL}" LAUNCH_URL="${LAUNCH_URL}" ADMIN_USER="${ADMIN_USER}" ADMIN_PASSWORD="${ADMIN_PASSWORD}" \
  NODE_PATH="${PLAYWRIGHT_NODE_MODULES}" node <<'NODE'
const assert = require('node:assert/strict');
const { chromium } = require('playwright');
(async () => {
  const browser = await chromium.launch({ channel: 'chrome', headless: true });
  try {
    const page = await browser.newPage({ viewport: { width: 1365, height: 820 } });
    await page.goto(`${process.env.APP_URL}/login`);
    await page.getByPlaceholder('请输入手机号或用户名').fill(process.env.ADMIN_USER);
    await page.getByPlaceholder('请输入密码').fill(process.env.ADMIN_PASSWORD);
    await page.getByRole('button', { name: '登录', exact: true }).click();
    await page.waitForURL(/data-steward|bim-collaboration/);
    await page.goto(`${process.env.APP_URL}${process.env.LAUNCH_URL}`);
    const viewer = page.locator('[data-testid="native-gltf-viewer"]');
    await page.waitForSelector('[data-testid="native-gltf-viewer"][data-viewer-ready="true"]', { timeout: 30000 });
    await assert.doesNotReject(page.getByText('QUICK_3D · BLENDER').first().waitFor());
    const canvas = viewer.locator('canvas');
    const pixels = await canvas.evaluate((element) => {
      const gl = element.getContext('webgl2') || element.getContext('webgl');
      const data = new Uint8Array(element.width * element.height * 4);
      gl.readPixels(0, 0, element.width, element.height, gl.RGBA, gl.UNSIGNED_BYTE, data);
      const colors = new Set();
      for (let index = 0; index < data.length; index += 32) colors.add(`${data[index]},${data[index + 1]},${data[index + 2]}`);
      return colors.size;
    });
    assert.ok(pixels >= 4, `blank viewer colors=${pixels}`);
  } finally {
    await browser.close();
  }
})().catch((error) => { console.error(error); process.exit(1); });
NODE
  pass "LW1A Three.js Viewer 非空白加载 BLENDER QUICK_3D"
else
  fail "未找到 Playwright，无法验证 Viewer"
fi

SOURCE_AFTER="$(mysql_exec "SELECT CONCAT(fov.id,'|',COALESCE(fov.size_bytes,0),'|',COALESCE(fov.checksum,''),'|',COALESCE(so.size_bytes,0),'|',COALESCE(so.checksum,'')) FROM data_file_object_versions fov JOIN data_storage_objects so ON so.id=fov.storage_object_id WHERE fov.file_id=${OBJ_FILE_ID} AND fov.active=1 AND fov.deleted=0 AND so.deleted=0 LIMIT 1;")"
[[ "${SOURCE_BEFORE}" == "${SOURCE_AFTER}" ]] && pass "源对象版本、size、checksum 未被转换改写" || fail "源对象元数据发生变化"

echo "-- failure isolation, oversize, retry and expired lease recovery --"
invalid_upload="$(upload_model_at "${BASE_URL}" "${ADMIN_TOKEN}" "${PROJECT_ID}" "${TMP_DIR}/invalid.obj" 'model/obj')"
lease_upload="$(upload_model_at "${BASE_URL}" "${ADMIN_TOKEN}" "${PROJECT_ID}" "${TMP_DIR}/lease.obj" 'model/obj')"
retry_upload="$(upload_model_at "${BASE_URL}" "${ADMIN_TOKEN}" "${PROJECT_ID}" "${TMP_DIR}/retry.obj" 'model/obj')"
external_upload="$(upload_model_at "${BASE_URL}" "${ADMIN_TOKEN}" "${PROJECT_ID}" "${TMP_DIR}/external-reference.obj" 'model/obj')"
assert_ok "${invalid_upload}"; assert_ok "${lease_upload}"; assert_ok "${retry_upload}"; assert_ok "${external_upload}"
INVALID_FILE_ID="$(json_expr "${invalid_upload}" "data['data']['fileId']")"
LEASE_FILE_ID="$(json_expr "${lease_upload}" "data['data']['fileId']")"
RETRY_FILE_ID="$(json_expr "${retry_upload}" "data['data']['fileId']")"
EXTERNAL_FILE_ID="$(json_expr "${external_upload}" "data['data']['fileId']")"
invalid_create="$(create_job_at "${BASE_URL}" "${ADMIN_TOKEN}" "${PROJECT_ID}" "${INVALID_FILE_ID}")"
external_create="$(create_job_at "${BASE_URL}" "${ADMIN_TOKEN}" "${PROJECT_ID}" "${EXTERNAL_FILE_ID}")"
assert_ok "${invalid_create}"; assert_ok "${external_create}"
INVALID_JOB_ID="$(json_expr "${invalid_create}" "data['data']['jobId']")"
EXTERNAL_JOB_ID="$(json_expr "${external_create}" "data['data']['jobId']")"
LEASE_SOURCE="$(mysql_exec "SELECT CONCAT(asset_uuid,'|',(SELECT id FROM data_file_object_versions WHERE file_id=${LEASE_FILE_ID} AND active=1 AND deleted=0 LIMIT 1)) FROM data_file_resources WHERE id=${LEASE_FILE_ID};")"
IFS='|' read -r LEASE_ASSET_UUID LEASE_SOURCE_VERSION_ID <<<"${LEASE_SOURCE}"
LEASE_IDEMPOTENCY="$(printf '%s' "${PROJECT_ID}:${LEASE_FILE_ID}:${LEASE_SOURCE_VERSION_ID}:QUICK_3D:BLENDER" | shasum -a 256 | awk '{print $1}')"
mysql_exec "START TRANSACTION;
INSERT INTO visualization_conversion_jobs (project_id,file_id,asset_uuid,source_object_version_id,source_extension,preview_profile,selected_provider,status,progress_percent,attempt_count,max_attempts,available_at,lease_owner,lease_until,last_heartbeat_at,idempotency_key,requested_by,started_at,created_by,updated_by)
VALUES (${PROJECT_ID},${LEASE_FILE_ID},'${LEASE_ASSET_UUID}',${LEASE_SOURCE_VERSION_ID},'OBJ','QUICK_3D','BLENDER','RUNNING',10,1,3,CURRENT_TIMESTAMP,'expired-test',DATE_SUB(CURRENT_TIMESTAMP,INTERVAL 1 SECOND),DATE_SUB(CURRENT_TIMESTAMP,INTERVAL 1 SECOND),'${LEASE_IDEMPOTENCY}',${ADMIN_ID},DATE_SUB(CURRENT_TIMESTAMP,INTERVAL 5 SECOND),${ADMIN_ID},${ADMIN_ID});
SET @lease_job_id=LAST_INSERT_ID();
INSERT INTO visualization_conversion_attempts (conversion_job_id,provider,attempt_no,status,started_at,created_by,updated_by) VALUES (@lease_job_id,'BLENDER',1,'RUNNING',DATE_SUB(CURRENT_TIMESTAMP,INTERVAL 5 SECOND),${ADMIN_ID},${ADMIN_ID});
COMMIT;"
LEASE_JOB_ID="$(mysql_exec "SELECT id FROM visualization_conversion_jobs WHERE idempotency_key='${LEASE_IDEMPOTENCY}' AND deleted=0 LIMIT 1;")"
invalid_terminal="$(wait_terminal_job "${ADMIN_TOKEN}" "${INVALID_JOB_ID}")"
external_terminal="$(wait_terminal_job "${ADMIN_TOKEN}" "${EXTERNAL_JOB_ID}")"
lease_terminal="$(wait_terminal_job "${ADMIN_TOKEN}" "${LEASE_JOB_ID}")"
invalid_failed="$(json_expr "${invalid_terminal}" "data['data']['status']=='FAILED' and data['data']['lastErrorCode']=='BLENDER_FORMAT_INVALID'")"
external_failed="$(json_expr "${external_terminal}" "data['data']['status']=='FAILED' and data['data']['lastErrorCode']=='BLENDER_EXTERNAL_DEPENDENCY_UNSUPPORTED'")"
external_marker_hash_after="$(shasum -a 256 "${EXTERNAL_MARKER}" | awk '{print $1}')"
assert_safe "external dependency failure" "${external_terminal}"
if [[ "${external_failed}" == "true" && "${EXTERNAL_MARKER_HASH_BEFORE}" == "${external_marker_hash_after}" && "${external_terminal}" != *"${EXTERNAL_MARKER}"* ]]; then
  pass "OBJ 外部依赖在 Blender 启动前被拒绝，隔离目录外标记文件未改变且路径未泄露"
else
  fail "OBJ 外部依赖防线异常"
fi
lease_ready="$(json_expr "${lease_terminal}" "data['data']['status']=='READY' and data['data']['attemptCount']==2 and len(data['data']['attempts'])==2")"
lease_attempts="$(mysql_exec "SELECT CONCAT(SUM(status='FAILED' AND failure_code='BLENDER_WORKER_LEASE_EXPIRED'),'|',SUM(status='READY'),'|',SUM(status='RUNNING')) FROM visualization_conversion_attempts WHERE conversion_job_id=${LEASE_JOB_ID} AND deleted=0;")"
[[ "${invalid_failed}" == "true" && "${lease_ready}" == "true" && "${lease_attempts}" == "1|1|0" ]] && pass "无效内容不阻塞队列；过期 lease 关闭旧 attempt 后以新 attempt READY" || fail "失败隔离或 lease attempt 收束异常: ${lease_attempts}"

RETRY_SOURCE="$(mysql_exec "SELECT CONCAT(fov.id,'|',fov.storage_object_id,'|',fov.size_bytes,'|',so.size_bytes) FROM data_file_object_versions fov JOIN data_storage_objects so ON so.id=fov.storage_object_id WHERE fov.file_id=${RETRY_FILE_ID} AND fov.active=1 AND fov.deleted=0 AND so.deleted=0 LIMIT 1;")"
IFS='|' read -r RETRY_VERSION_ID RETRY_OBJECT_ID RETRY_FOV_SIZE RETRY_OBJECT_SIZE <<<"${RETRY_SOURCE}"
mysql_exec "UPDATE data_file_object_versions SET size_bytes=999999999999 WHERE id=${RETRY_VERSION_ID}; UPDATE data_storage_objects SET size_bytes=999999999999 WHERE id=${RETRY_OBJECT_ID};"
retry_create="$(create_job_at "${BASE_URL}" "${ADMIN_TOKEN}" "${PROJECT_ID}" "${RETRY_FILE_ID}")"
assert_ok "${retry_create}"; RETRY_JOB_ID="$(json_expr "${retry_create}" "data['data']['jobId']")"
retry_failed="$(wait_terminal_job "${ADMIN_TOKEN}" "${RETRY_JOB_ID}")"
assert_error="$(json_expr "${retry_failed}" "data['data']['status']=='FAILED' and data['data']['lastErrorCode']=='BLENDER_INPUT_TOO_LARGE'")"
mysql_exec "UPDATE data_file_object_versions SET size_bytes=${RETRY_FOV_SIZE} WHERE id=${RETRY_VERSION_ID}; UPDATE data_storage_objects SET size_bytes=${RETRY_OBJECT_SIZE} WHERE id=${RETRY_OBJECT_ID};"
retry_response="$(post_json_at "${BASE_URL}" "${ADMIN_TOKEN}" "/api/visualization-adapter/projects/${PROJECT_ID}/conversion-jobs/${RETRY_JOB_ID}:retry" '{"confirmed":true}')"
assert_ok "${retry_response}"
retry_ready_response="$(wait_terminal_job "${ADMIN_TOKEN}" "${RETRY_JOB_ID}")"
retry_ok="$(json_expr "${retry_ready_response}" "data['data']['status']=='READY' and data['data']['attemptCount']==2 and len(data['data']['attempts'])==2 and len(data['data']['artifacts'])==2")"
retry_counts="$(mysql_exec "SELECT CONCAT((SELECT COUNT(1) FROM data_preview_artifacts WHERE file_id=${RETRY_FILE_ID} AND artifact_type='QUICK_3D' AND deleted=0),'|',(SELECT COUNT(1) FROM data_preview_artifacts WHERE file_id=${RETRY_FILE_ID} AND artifact_type='THUMBNAIL' AND deleted=0));")"
[[ "${assert_error}" == "true" && "${retry_ok}" == "true" && "${retry_counts}" == "1|1" ]] && pass "超大输入明确失败，恢复后重试新增 attempt 且产物保持唯一" || fail "超大/重试语义异常"

echo "-- real timeout on isolated clean database --"
start_secondary true 1
secondary_base="http://127.0.0.1:${SECONDARY_PORT}"
secondary_admin_id="$(mysql_secondary "SELECT id FROM core_users WHERE username='${SECONDARY_USER}' AND deleted=0 LIMIT 1;")"
secondary_project_code="BIM-LW1B-TIMEOUT-${RUN_ID}"
secondary_nas="/tmp/delivery-bim-lw1b-timeout-${RUN_ID}"
mkdir -p "${secondary_nas}/${UPLOAD_DIR}"
mysql_secondary "INSERT INTO core_projects (code,name,industry_type,project_stage,project_manager_name,asset_status,asset_source,status,created_by,updated_by) VALUES ('${secondary_project_code}','LW1B timeout','BIM','SMOKE','LW1B','ACTIVE','BIM_LW1B_SMOKE','ACTIVE',${secondary_admin_id},${secondary_admin_id});"
secondary_project_id="$(mysql_secondary "SELECT id FROM core_projects WHERE code='${secondary_project_code}' AND deleted=0 LIMIT 1;")"
mysql_secondary "INSERT INTO data_asset_project_path_mappings (project_id,provider_code,nas_path,match_strategy,enabled,sort_order,remark,created_by,updated_by) VALUES (${secondary_project_id},'NAS','${secondary_nas}','PREFIX',1,-100,'timeout fixture',${secondary_admin_id},${secondary_admin_id}); INSERT INTO core_user_project_roles (user_id,project_id,role_id) SELECT ${secondary_admin_id},${secondary_project_id},id FROM core_roles WHERE code='PROJECT_ADMIN' AND deleted=0 ON DUPLICATE KEY UPDATE deleted=0,role_id=VALUES(role_id);"
secondary_token="$(login_at "${secondary_base}" "${SECONDARY_USER}" "${SECONDARY_PASSWORD}")"
secondary_token="$(switch_project_at "${secondary_base}" "${secondary_token}" "${secondary_project_id}")"
secondary_trial="$(put_json_at "${secondary_base}" "${secondary_token}" "/api/data-steward/projects/${secondary_project_id}/nas/write-trial" "{\"enabled\":true,\"allowedRelativeRoots\":[\"${UPLOAD_DIR}\"],\"allowedRoleCodes\":[\"PROJECT_ADMIN\"],\"allowedUserIds\":[${secondary_admin_id}],\"trialModeNotice\":\"timeout fixture\"}")"
assert_ok "${secondary_trial}"
timeout_upload="$(upload_model_at "${secondary_base}" "${secondary_token}" "${secondary_project_id}" "${TMP_DIR}/triangle.obj" 'model/obj')"
assert_ok "${timeout_upload}"; timeout_file_id="$(json_expr "${timeout_upload}" "data['data']['fileId']")"
timeout_create="$(create_job_at "${secondary_base}" "${secondary_token}" "${secondary_project_id}" "${timeout_file_id}")"
assert_ok "${timeout_create}"; timeout_job_id="$(json_expr "${timeout_create}" "data['data']['jobId']")"
for _ in {1..90}; do
  timeout_terminal="$(curl -sS "${secondary_base}/api/visualization-adapter/projects/${secondary_project_id}/conversion-jobs/${timeout_job_id}" -H "Authorization: Bearer ${secondary_token}")"
  timeout_status="$(json_expr "${timeout_terminal}" "data['data']['status']")"
  [[ "${timeout_status}" == "FAILED" ]] && break
  sleep 1
done
timeout_ok="$(json_expr "${timeout_terminal}" "data['data']['status']=='FAILED' and data['data']['lastErrorCode']=='BLENDER_TIMEOUT'")"
assert_safe "timeout failure" "${timeout_terminal}"
[[ "${timeout_ok}" == "true" ]] && pass "真实 1 秒超时会终止 Blender 子进程并记录脱敏 FAILED" || fail "超时语义异常"
stop_secondary

echo "-- backend shutdown terminates Blender process tree and remains recoverable --"
ln -s "${BLENDER_EXECUTABLE}" "${TMP_DIR}/real-blender"
cat >"${TMP_DIR}/blender-lifecycle-wrapper.sh" <<'WRAPPER'
#!/usr/bin/env bash
set -euo pipefail
wrapper_root="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
if [[ "${1:-}" == "--version" ]]; then
  exec "${wrapper_root}/real-blender" --version
fi
"${wrapper_root}/real-blender" "$@" &
blender_pid=$!
record_tmp="${wrapper_root}/lifecycle-processes.$$.tmp"
{
  printf 'wrapper=%s\n' "$$"
  printf 'blender=%s\n' "${blender_pid}"
  printf 'home=%s\n' "${HOME:-}"
  printf 'tmpdir=%s\n' "${TMPDIR:-}"
  printf 'pwd=%s\n' "${PWD}"
  printf 'args=%s\n' "$*"
} >"${record_tmp}"
mv "${record_tmp}" "${wrapper_root}/lifecycle-processes.pid"
kill -STOP "${blender_pid}"
wait "${blender_pid}"
WRAPPER
chmod +x "${TMP_DIR}/blender-lifecycle-wrapper.sh"
rm -f "${TMP_DIR}/lifecycle-processes.pid"
start_secondary true 180 "${TMP_DIR}/blender-lifecycle-wrapper.sh"
secondary_token="$(login_at "${secondary_base}" "${SECONDARY_USER}" "${SECONDARY_PASSWORD}")"
secondary_token="$(switch_project_at "${secondary_base}" "${secondary_token}" "${secondary_project_id}")"
lifecycle_upload="$(upload_model_at "${secondary_base}" "${secondary_token}" "${secondary_project_id}" "${TMP_DIR}/lifecycle.obj" 'model/obj')"
assert_ok "${lifecycle_upload}"; lifecycle_file_id="$(json_expr "${lifecycle_upload}" "data['data']['fileId']")"
lifecycle_create="$(create_job_at "${secondary_base}" "${secondary_token}" "${secondary_project_id}" "${lifecycle_file_id}")"
assert_ok "${lifecycle_create}"; lifecycle_job_id="$(json_expr "${lifecycle_create}" "data['data']['jobId']")"
for _ in {1..120}; do
  lifecycle_status="$(mysql_secondary "SELECT status FROM visualization_conversion_jobs WHERE id=${lifecycle_job_id};")"
  if [[ -f "${TMP_DIR}/lifecycle-processes.pid" \
      && "${lifecycle_status}" == "RUNNING" \
      && -n "$(awk -F= '$1=="wrapper" {print $2}' "${TMP_DIR}/lifecycle-processes.pid")" \
      && -n "$(awk -F= '$1=="blender" {print $2}' "${TMP_DIR}/lifecycle-processes.pid")" \
      && -n "$(awk -F= '$1=="args" {print substr($0,6)}' "${TMP_DIR}/lifecycle-processes.pid")" ]]; then
    break
  fi
  sleep 0.1
done
wrapper_pid="$(awk -F= '$1=="wrapper" {print $2}' "${TMP_DIR}/lifecycle-processes.pid")"
blender_pid="$(awk -F= '$1=="blender" {print $2}' "${TMP_DIR}/lifecycle-processes.pid")"
blender_command="$(ps -p "${blender_pid}" -o command= 2>/dev/null || true)"
context_ok=true
home_ok=true
tmpdir_ok=true
pwd_ok=true
for key in home tmpdir pwd; do
  value="$(awk -F= -v key="${key}" '$1==key {sub($1"=",""); print}' "${TMP_DIR}/lifecycle-processes.pid")"
  if [[ "${value}" != *"/job-${lifecycle_job_id}-"* ]]; then
    context_ok=false
    case "${key}" in
      home) home_ok=false ;;
      tmpdir) tmpdir_ok=false ;;
      pwd) pwd_ok=false ;;
    esac
  fi
done
args_ok=true
command_ok=true
grep -q -- '--disable-autoexec' "${TMP_DIR}/lifecycle-processes.pid" || { context_ok=false; args_ok=false; }
[[ "${blender_command}" == *"real-blender"* || "${blender_command}" == *"Blender"* ]] || { context_ok=false; command_ok=false; }
stop_secondary
for _ in {1..100}; do
  if process_effectively_gone "${wrapper_pid}" && process_effectively_gone "${blender_pid}"; then break; fi
  sleep 0.1
done
process_tree_gone=true
process_effectively_gone "${wrapper_pid}" || process_tree_gone=false
process_effectively_gone "${blender_pid}" || process_tree_gone=false
job_temp_gone=true
find "${WORK_ROOT}" -mindepth 1 -maxdepth 1 -type d -name "job-${lifecycle_job_id}-*" -print -quit 2>/dev/null | grep -q . && job_temp_gone=false
lifecycle_shutdown_state="$(mysql_secondary "SELECT CONCAT(status,'|',COALESCE(last_error_code,'')) FROM visualization_conversion_jobs WHERE id=${lifecycle_job_id};")"
if [[ "${context_ok}" == "true" && "${process_tree_gone}" == "true" && "${job_temp_gone}" == "true" && "${lifecycle_shutdown_state}" == "FAILED|BLENDER_WORKER_INTERRUPTED" ]]; then
  pass "后端关闭会终止 Blender 进程树，隔离 HOME/TMP/工作目录且清理任务目录"
else
  fail "后端关闭收束异常: state=${lifecycle_shutdown_state} context=${context_ok} home=${home_ok} tmp=${tmpdir_ok} pwd=${pwd_ok} args=${args_ok} command=${command_ok} processTree=${process_tree_gone} temp=${job_temp_gone}"
fi

start_secondary true 180
secondary_token="$(login_at "${secondary_base}" "${SECONDARY_USER}" "${SECONDARY_PASSWORD}")"
secondary_token="$(switch_project_at "${secondary_base}" "${secondary_token}" "${secondary_project_id}")"
if [[ "${lifecycle_shutdown_state}" == FAILED* ]]; then
  lifecycle_resume="$(post_json_at "${secondary_base}" "${secondary_token}" "/api/visualization-adapter/projects/${secondary_project_id}/conversion-jobs/${lifecycle_job_id}:retry" '{"confirmed":true}')"
  assert_ok "${lifecycle_resume}"
else
  mysql_secondary "UPDATE visualization_conversion_jobs SET lease_until=DATE_SUB(CURRENT_TIMESTAMP,INTERVAL 1 SECOND) WHERE id=${lifecycle_job_id} AND status='RUNNING';"
fi
for _ in {1..120}; do
  lifecycle_terminal="$(curl -sS "${secondary_base}/api/visualization-adapter/projects/${secondary_project_id}/conversion-jobs/${lifecycle_job_id}" -H "Authorization: Bearer ${secondary_token}")"
  lifecycle_terminal_status="$(json_expr "${lifecycle_terminal}" "data['data']['status']")"
  [[ "${lifecycle_terminal_status}" == "READY" || "${lifecycle_terminal_status}" == "FAILED" ]] && break
  sleep 1
done
lifecycle_resume_ok="$(json_expr "${lifecycle_terminal}" "data['data']['status']=='READY' and all(item['status']!='RUNNING' for item in data['data']['attempts'])")"
assert_safe "lifecycle resumed job" "${lifecycle_terminal}"
[[ "${lifecycle_resume_ok}" == "true" ]] && pass "后端重启后中断任务可受控恢复为 READY，未遗留 RUNNING attempt" || fail "后端重启恢复异常"
stop_secondary
rm -rf "${secondary_nas}"

echo "-- traceability, cleanup and boundaries --"
trace_count="$(mysql_exec "SELECT COUNT(1) FROM data_preview_artifacts pa JOIN data_file_derivatives d ON d.id=pa.derivative_id JOIN visualization_conversion_jobs j ON j.id=pa.conversion_job_id JOIN visualization_conversion_attempts a ON a.id=pa.conversion_attempt_id WHERE j.project_id=${PROJECT_ID} AND pa.source_object_version_id=j.source_object_version_id AND d.source_object_version_id=j.source_object_version_id AND d.conversion_attempt_id=a.id AND pa.deleted=0 AND d.deleted=0 AND j.deleted=0 AND a.deleted=0;")"
[[ "${trace_count}" -ge 10 ]] && pass "job / attempt / derivative / artifact 均可追溯到源对象版本" || fail "产物追溯数量不足: ${trace_count}"
if [[ ! -d "${WORK_ROOT}" || -z "$(find "${WORK_ROOT}" -mindepth 1 -maxdepth 1 -type d -name 'job-*' -print -quit 2>/dev/null)" ]]; then
  pass "成功、失败和超时任务的隔离临时目录均已清理"
else
  fail "发现未清理的 Blender job 临时目录"
fi
if [[ -z "$(find "${NAS_ROOT}" -type f -print -quit 2>/dev/null)" ]]; then
  pass "隔离 NAS 根目录没有被写入、移动、删除或覆盖模型文件"
else
  fail "隔离 NAS 根目录出现模型文件"
fi
openapi="$(curl -sS "${BASE_URL}/v3/api-docs")"
OPENAPI="${openapi}" python3 - <<'PY'
import json, os
paths = json.loads(os.environ['OPENAPI'])['paths']
assert '/api/visualization-adapter/projects/{projectId}/conversion-jobs/{jobId}:retry' in paths
PY
pass "OpenAPI 包含人工确认重试接口，未新增 Blender 专用 Viewer"

echo "=== BIM-LW1B RESULT: PASS=${PASS} FAIL=${FAIL} ==="
[[ "${FAIL}" -eq 0 ]]
