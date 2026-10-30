#!/usr/bin/env bash
# Shared BIM-LW Viewer and public IFC preview isolated gate.
set -euo pipefail

umask 077

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
APP_JAR="${APP_JAR:-${ROOT_DIR}/backend/delivery-app/target/delivery-app-1.0.0-SNAPSHOT.jar}"
READY_PACKAGE="${BIM_LW_READY_PACKAGE:-}"
CANDIDATE_PORT="${CANDIDATE_PORT:-18184}"
MYSQL_PORT="${MYSQL_PORT:-13328}"
MINIO_PORT="${MINIO_PORT:-19097}"
KEEP_ENV="${KEEP_ENV:-false}"
VIEWER_ORIGIN="${BIM_LW_VIEWER_ORIGIN:-https://collab.zhuoyusmart.top}"
PUBLIC_VIEWER_BASE_URL="${BIM_LW_PUBLIC_VIEWER_BASE_URL:-https://collab.zhuoyusmart.top}"
RUN_ID="$(date +%Y%m%d%H%M%S)-$$"
MYSQL_CONTAINER="zhuoyu-v105-preview-mysql-${RUN_ID}"
MINIO_CONTAINER="zhuoyu-v105-preview-minio-${RUN_ID}"
DB_NAME="preview_v105_${RUN_ID//-/_}"
DB_USER="preview_${RANDOM}"
ROOT_PASSWORD="$(openssl rand -hex 24)"
DB_PASSWORD="$(openssl rand -hex 24)"
MINIO_ACCESS_KEY="$(openssl rand -hex 12)"
MINIO_SECRET_KEY="$(openssl rand -hex 24)"
TOKEN_KEY="$(openssl rand -base64 32 | tr -d '\n')"
MINIO_BUCKET="preview-v105-${RANDOM}"
OBJECT_PREFIX="isolated/${RUN_ID}/ready"
ACCEPTANCE_DIR="${BIM_LW_ACCEPTANCE_DIR:-}"
if [[ -n "${ACCEPTANCE_DIR}" ]]; then
  RUNTIME_DIR="${ACCEPTANCE_DIR}/runtime"
  mkdir -p "${RUNTIME_DIR}" "${ACCEPTANCE_DIR}/private" "${ACCEPTANCE_DIR}/evidence"
  chmod 700 "${ACCEPTANCE_DIR}" "${ACCEPTANCE_DIR}/private" "${RUNTIME_DIR}"
else
  RUNTIME_DIR="$(mktemp -d /private/tmp/zhuoyu-v105-preview.XXXXXX)"
fi
BASE_URL="http://127.0.0.1:${CANDIDATE_PORT}"
APP_PID=""
LAUNCH_LABEL=""
LAUNCH_PLIST=""
FORMAL_BEFORE=""
COMPLETED=0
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

listener_pid() {
  lsof -nP -tiTCP:"$1" -sTCP:LISTEN 2>/dev/null | head -1 || true
}

stop_pid() {
  local pid="${1:-}"
  if [[ ! "${pid}" =~ ^[1-9][0-9]*$ ]] || ! kill -0 "${pid}" 2>/dev/null; then
    return
  fi
  kill "${pid}" 2>/dev/null || true
  for _ in $(seq 1 40); do
    kill -0 "${pid}" 2>/dev/null || return 0
    sleep 0.25
  done
  kill -9 "${pid}" 2>/dev/null || true
}

formal_fingerprint() {
  local pid health command_hash
  pid="$(listener_pid 8080)"
  health="$(curl -fsS --max-time 5 http://127.0.0.1:8080/actuator/health \
    | jq -r '.status')"
  command_hash="$(ps -ww -p "${pid}" -o command= | shasum -a 256 | awk '{print $1}')"
  printf '%s:%s:%s' "${pid}" "${health}" "${command_hash}"
}

cleanup() {
  if [[ "${KEEP_ENV}" == "true" && "${COMPLETED}" == "1" ]]; then
    local formal_after
    formal_after="$(formal_fingerprint 2>/dev/null || true)"
    if [[ "${formal_after}" != "${FORMAL_BEFORE}" ]]; then
      printf '  [FAIL] 正式 8080 指纹在隔离门禁期间变化\n' >&2
      return 1
    fi
    return 0
  fi
  if [[ -n "${LAUNCH_LABEL}" ]]; then
    launchctl bootout "gui/$(id -u)/${LAUNCH_LABEL}" >/dev/null 2>&1 || true
  fi
  stop_pid "${APP_PID}"
  docker rm -f "${MYSQL_CONTAINER}" "${MINIO_CONTAINER}" >/dev/null 2>&1 || true
  if [[ -n "${FORMAL_BEFORE}" ]]; then
    local formal_after
    formal_after="$(formal_fingerprint 2>/dev/null || true)"
    if [[ "${formal_after}" != "${FORMAL_BEFORE}" ]]; then
      printf '  [FAIL] 正式 8080 指纹在隔离门禁期间变化\n' >&2
    fi
  fi
  find "${RUNTIME_DIR}" -type f -delete 2>/dev/null || true
  find "${RUNTIME_DIR}" -depth -type d -empty -delete 2>/dev/null || true
}
trap cleanup EXIT

mysql_root() {
  docker exec -e MYSQL_PWD="${ROOT_PASSWORD}" "${MYSQL_CONTAINER}" \
    mysql --default-character-set=utf8mb4 -uroot -N -B -e "$1"
}

mysql_db() {
  docker exec -e MYSQL_PWD="${DB_PASSWORD}" "${MYSQL_CONTAINER}" \
    mysql --default-character-set=utf8mb4 -u"${DB_USER}" -N -B "${DB_NAME}" -e "$1"
}

mc_run() {
  docker run --rm --add-host=host.docker.internal:host-gateway \
    --entrypoint /bin/sh minio/mc:RELEASE.2025-04-16T18-13-26Z -c \
    "mc alias set isolated http://host.docker.internal:${MINIO_PORT} '${MINIO_ACCESS_KEY}' '${MINIO_SECRET_KEY}' >/dev/null && $*"
}

token_digest() {
  RAW_TOKEN="$1" python3 - <<'PY'
import base64
import hashlib
import os
print(base64.urlsafe_b64encode(hashlib.sha256(os.environ["RAW_TOKEN"].encode()).digest()).decode().rstrip("="))
PY
}

hex_digest() {
  printf '%s' "$1" | shasum -a 256 | awk '{print $1}'
}

sql_escape() {
  printf '%s' "$1" | sed "s/'/''/g"
}

request() {
  local method="$1" path="$2" output="$3"
  shift 3
  curl -sS --connect-timeout 2 --max-time 60 -o "${output}" -w '%{http_code}' \
    -X "${method}" "$@" "${BASE_URL}${path}"
}

for command in awk curl docker find htpasswd java jq launchctl lsof openssl python3 rg \
  sed seq shasum stat tr; do
  command -v "${command}" >/dev/null || { fail "缺少命令 ${command}"; exit 1; }
done
[[ "${KEEP_ENV}" == "true" || "${KEEP_ENV}" == "false" ]] \
  || { fail "KEEP_ENV 只能为 true 或 false"; exit 1; }
if [[ "${KEEP_ENV}" == "true" && -z "${ACCEPTANCE_DIR}" ]]; then
  fail "保留环境必须显式设置 BIM_LW_ACCEPTANCE_DIR"
  exit 1
fi
[[ -f "${APP_JAR}" ]] || { fail "统一候选 JAR 不存在"; exit 1; }
[[ -n "${READY_PACKAGE}" && -d "${READY_PACKAGE}" ]] \
  || { fail "必须设置 BIM_LW_READY_PACKAGE"; exit 1; }
for name in model.frag properties.json relations.json component-index.json \
  model-metadata.json quality-report.json thumbnail.png preview.png manifest.json; do
  [[ -f "${READY_PACKAGE}/${name}" ]] || { fail "READY 包缺少 ${name}"; exit 1; }
done
for port in "${CANDIDATE_PORT}" "${MYSQL_PORT}" "${MINIO_PORT}"; do
  [[ -z "$(listener_pid "${port}")" ]] || { fail "端口 ${port} 已占用"; exit 1; }
done
FORMAL_BEFORE="$(formal_fingerprint)"
pass "候选端口、真实 IFC 8+1 包和正式只读指纹已核对"

docker run -d --name "${MYSQL_CONTAINER}" -p "127.0.0.1:${MYSQL_PORT}:3306" \
  -e "MYSQL_ROOT_PASSWORD=${ROOT_PASSWORD}" mysql:8.4 \
  --character-set-server=utf8mb4 --collation-server=utf8mb4_unicode_ci \
  --log-bin-trust-function-creators=1 >/dev/null
docker run -d --name "${MINIO_CONTAINER}" -p "127.0.0.1:${MINIO_PORT}:9000" \
  -e "MINIO_ROOT_USER=${MINIO_ACCESS_KEY}" \
  -e "MINIO_ROOT_PASSWORD=${MINIO_SECRET_KEY}" \
  minio/minio:RELEASE.2025-04-22T22-12-26Z server /data >/dev/null
for _ in $(seq 1 90); do
  docker exec -e MYSQL_PWD="${ROOT_PASSWORD}" "${MYSQL_CONTAINER}" \
    mysqladmin ping -h127.0.0.1 -uroot --silent >/dev/null 2>&1 && break
  sleep 1
done
for _ in $(seq 1 90); do
  mc_run 'mc ready isolated >/dev/null' >/dev/null 2>&1 && break
  sleep 1
done
mc_run "mc mb isolated/${MINIO_BUCKET} >/dev/null"
mc_run "mc version enable isolated/${MINIO_BUCKET} >/dev/null"
mysql_root "CREATE DATABASE \`${DB_NAME}\` CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci; CREATE USER '${DB_USER}'@'%' IDENTIFIED BY '${DB_PASSWORD}'; GRANT ALL PRIVILEGES ON \`${DB_NAME}\`.* TO '${DB_USER}'@'%';"
pass "一次性 MySQL 8.4 与 MinIO 已就绪"

if [[ -n "${ACCEPTANCE_DIR}" ]]; then
  CONFIG_FILE="${ACCEPTANCE_DIR}/private/candidate.properties"
else
  CONFIG_FILE="${RUNTIME_DIR}/candidate.properties"
fi
cat >"${CONFIG_FILE}" <<EOF
server.port=${CANDIDATE_PORT}
spring.datasource.url=jdbc:mysql://127.0.0.1:${MYSQL_PORT}/${DB_NAME}?useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=UTC&characterEncoding=utf8
spring.datasource.username=${DB_USER}
spring.datasource.password=${DB_PASSWORD}
spring.flyway.enabled=true
spring.flyway.clean-disabled=true
spring.flyway.validate-on-migrate=true
spring.task.scheduling.enabled=false
delivery.security.jwt.secret=$(openssl rand -hex 32)
delivery.asset.worker.enabled=false
delivery.asset.nas-scan-patrol.enabled=false
delivery.storage.objectification.queue-worker.enabled=false
delivery.storage.objectification.autopilot.enabled=false
delivery.storage.objectification.integrity-sweep.enabled=false
delivery.storage.minio.enabled=true
delivery.storage.minio.endpoint=http://127.0.0.1:${MINIO_PORT}
delivery.storage.minio.access-key=${MINIO_ACCESS_KEY}
delivery.storage.minio.secret-key=${MINIO_SECRET_KEY}
delivery.storage.minio.default-bucket=${MINIO_BUCKET}
delivery.bim-lw.viewer.enabled=true
delivery.bim-lw.viewer.origin=${VIEWER_ORIGIN}
delivery.bim-lw.viewer.resource-allowed-origins=${BIM_LW_VIEWER_RESOURCE_ALLOWED_ORIGINS:-}
delivery.bim-lw.public-viewer.origin=${BIM_LW_PUBLIC_VIEWER_ORIGIN:-}
delivery.bim-lw.public-viewer.enabled=true
delivery.bim-lw.public-viewer.base-url=${PUBLIC_VIEWER_BASE_URL}
delivery.bim-lw.public-viewer.token-key=${TOKEN_KEY}
delivery.bim-lw.activation.worker.enabled=false
delivery.bim-lw.activation.retry.enabled=false
delivery.bim-lw.remote-gateway.enabled=false
delivery.bim-lw.submission.enabled=false
delivery.bim-lw.maintenance.stale-binding.enabled=false
delivery.mobile.enabled=true
delivery.mobile.registration.enabled=false
delivery.mobile.upload.enabled=false
delivery.collaboration.messaging.enabled=false
delivery.collaboration.public-base-url=${BASE_URL}
delivery.collaboration.viewer-cookie-secure=false
delivery.notification.data-steward.enabled=false
delivery.visualization.blender.enabled=false
bim.blender.enabled=false
delivery.remote-download.enabled=false
delivery.feishu.bitable.enabled=false
delivery.cors.allowed-origins=http://127.0.0.1:15173
EOF
chmod 600 "${CONFIG_FILE}"

if [[ "${KEEP_ENV}" == "true" ]]; then
  LAUNCH_LABEL="com.zhuoyu.datahub.v105.preview.${RUN_ID//-/\.}"
  LAUNCH_PLIST="${RUNTIME_DIR}/${LAUNCH_LABEL}.plist"
  cat >"${LAUNCH_PLIST}" <<EOF
<?xml version="1.0" encoding="UTF-8"?>
<!DOCTYPE plist PUBLIC "-//Apple//DTD PLIST 1.0//EN" "http://www.apple.com/DTDs/PropertyList-1.0.dtd">
<plist version="1.0">
<dict>
  <key>Label</key><string>${LAUNCH_LABEL}</string>
  <key>ProgramArguments</key>
  <array>
    <string>$(command -v java)</string>
    <string>-jar</string>
    <string>${APP_JAR}</string>
    <string>--spring.config.additional-location=file:${CONFIG_FILE}</string>
  </array>
  <key>WorkingDirectory</key><string>${ROOT_DIR}</string>
  <key>RunAtLoad</key><true/>
  <key>KeepAlive</key><true/>
  <key>StandardOutPath</key><string>${RUNTIME_DIR}/candidate.log</string>
  <key>StandardErrorPath</key><string>${RUNTIME_DIR}/candidate.log</string>
</dict>
</plist>
EOF
  chmod 600 "${LAUNCH_PLIST}"
  launchctl bootstrap "gui/$(id -u)" "${LAUNCH_PLIST}"
  for _ in $(seq 1 80); do
    APP_PID="$(launchctl print "gui/$(id -u)/${LAUNCH_LABEL}" 2>/dev/null | awk '/^[[:space:]]*pid = / {print $3; exit}')"
    [[ -n "${APP_PID}" ]] && break
    sleep 0.25
  done
  [[ -n "${APP_PID}" ]] || { fail "隔离 LaunchAgent 未返回托管 PID"; exit 1; }
else
  java -jar "${APP_JAR}" \
    --spring.config.additional-location="file:${CONFIG_FILE}" \
    >"${RUNTIME_DIR}/candidate.log" 2>&1 &
  APP_PID=$!
fi
for _ in $(seq 1 "${CANDIDATE_STARTUP_ATTEMPTS:-240}"); do
  curl -fsS --max-time 3 "${BASE_URL}/actuator/health" \
    >"${RUNTIME_DIR}/health.json" 2>/dev/null && break
  kill -0 "${APP_PID}" 2>/dev/null || {
    tail -100 "${RUNTIME_DIR}/candidate.log" >&2
    fail "18184 候选提前退出"
    exit 1
  }
  sleep 1
done
[[ "$(jq -r '.status' "${RUNTIME_DIR}/health.json")" == "UP" ]]
[[ "$(listener_pid "${CANDIDATE_PORT}")" == "${APP_PID}" ]]
[[ "$(mysql_db "SELECT CONCAT(MAX(CAST(version AS UNSIGNED)),':',SUM(success=0)) FROM flyway_schema_history WHERE version IS NOT NULL;")" == "105:0" ]]
curl -fsS --max-time 10 "${BASE_URL}/v3/api-docs" >"${RUNTIME_DIR}/openapi.evidence"
OPENAPI_SHA256="$(shasum -a 256 "${RUNTIME_DIR}/openapi.evidence" | awk '{print $1}')"
pass "统一 JAR 在 18184 健康，fresh V1 到 V105 无跳号"

if [[ "${BIM_LW_CONTRACT_GENERATE:-false}" == "true" ]]; then
  (
    cd "${ROOT_DIR}/packages/platform-contracts"
    PLATFORM_OPENAPI_URL="${BASE_URL}/v3/api-docs" pnpm generate
    PLATFORM_OPENAPI_URL="${BASE_URL}/v3/api-docs" pnpm check:generated
  ) >"${RUNTIME_DIR}/contract-gate.log" 2>&1 || {
    cat "${RUNTIME_DIR}/contract-gate.log" >&2
    fail "运行时 OpenAPI 与生成契约未同步"
    exit 1
  }
  pass "运行时 OpenAPI 已生成并通过共享 TypeScript 漂移门禁"
fi

for name in model.frag properties.json relations.json component-index.json \
  model-metadata.json quality-report.json thumbnail.png preview.png manifest.json; do
  docker run --rm --add-host=host.docker.internal:host-gateway \
    -v "${READY_PACKAGE}:/ready:ro" --entrypoint /bin/sh \
    minio/mc:RELEASE.2025-04-16T18-13-26Z -c \
    "mc alias set isolated http://host.docker.internal:${MINIO_PORT} '${MINIO_ACCESS_KEY}' '${MINIO_SECRET_KEY}' >/dev/null && mc cp '/ready/${name}' 'isolated/${MINIO_BUCKET}/${OBJECT_PREFIX}/${name}' >/dev/null"
  stat_json="$(mc_run "mc stat --json isolated/${MINIO_BUCKET}/${OBJECT_PREFIX}/${name}")"
  printf '%s' "${stat_json}" | jq -er '.versionID // .versionId' \
    >"${RUNTIME_DIR}/${name}.version"
  printf '%s' "${stat_json}" | jq -er '.etag' >"${RUNTIME_DIR}/${name}.etag"
done
pass "真实转换产物已写入一次性版本化 MinIO"

file_size() { stat -f '%z' "${READY_PACKAGE}/$1"; }
file_sha() { shasum -a 256 "${READY_PACKAGE}/$1" | awk '{print $1}'; }
MOBILE_ACCESS_TOKEN="mobile_${RUN_ID}_$(openssl rand -hex 18)"
MOBILE_REFRESH_TOKEN="refresh_${RUN_ID}_$(openssl rand -hex 18)"
MOBILE_ACCESS_HASH="$(token_digest "${MOBILE_ACCESS_TOKEN}")"
MOBILE_REFRESH_HASH="$(token_digest "${MOBILE_REFRESH_TOKEN}")"
EMPLOYEE_LOGIN="preview.employee.${RUN_ID}"
EMPLOYEE_PASSWORD="$(openssl rand -base64 24 | tr -d '\n')"
EMPLOYEE_BCRYPT="$(printf '%s' "${EMPLOYEE_PASSWORD}" | htpasswd -inBC 10 '' | sed 's/^:/{bcrypt}/')"
SOURCE_CHECKSUM="$(jq -r '.source.checksum' "${READY_PACKAGE}/manifest.json")"
SOURCE_SIZE="$(jq -r '.source.sizeBytes' "${READY_PACKAGE}/manifest.json")"
SOURCE_PHYSICAL="isolated-source-${RUN_ID}"
MANIFEST_SHA="$(file_sha manifest.json)"
MANIFEST_SIZE="$(file_size manifest.json)"
MANIFEST_VERSION="$(cat "${RUNTIME_DIR}/manifest.json.version")"
MANIFEST_ETAG="$(cat "${RUNTIME_DIR}/manifest.json.etag")"
ARTIFACT_SET_DIGEST="$(jq -r '.artifactSetDigest // empty' "${READY_PACKAGE}/manifest.json")"
if [[ -z "${ARTIFACT_SET_DIGEST}" ]]; then
  ARTIFACT_SET_DIGEST="${MANIFEST_SHA}"
fi
FIXTURE_COMPONENT_LOCAL_ID="$(jq -er '.records[-1].localId | tostring' "${READY_PACKAGE}/properties.json")"
FIXTURE_COMPONENT_SOURCE_STABLE_ID="$(jq -er --arg localId "${FIXTURE_COMPONENT_LOCAL_ID}" 'first(.components[] | select((.localId | tostring) == $localId) | .sourceStableId)' "${READY_PACKAGE}/component-index.json")"
FIXTURE_COMPONENT_CATEGORY="$(jq -er --arg localId "${FIXTURE_COMPONENT_LOCAL_ID}" 'first(.components[] | select((.localId | tostring) == $localId) | .ifcClass)' "${READY_PACKAGE}/component-index.json")"
EXPECTED_PROPERTY_NAME="$(jq -er '.records[-1].attributes.Name' "${READY_PACKAGE}/properties.json")"
FIXTURE_COMPONENT_LOCAL_ID_SQL="$(sql_escape "${FIXTURE_COMPONENT_LOCAL_ID}")"
FIXTURE_COMPONENT_SOURCE_STABLE_ID_SQL="$(sql_escape "${FIXTURE_COMPONENT_SOURCE_STABLE_ID}")"
FIXTURE_COMPONENT_CATEGORY_SQL="$(sql_escape "${FIXTURE_COMPONENT_CATEGORY}")"

mysql_db "
INSERT INTO core_users (id,username,password_hash,display_name,status,account_type,auth_version,created_by,updated_by,deleted)
 VALUES (700,'${EMPLOYEE_LOGIN}','${EMPLOYEE_BCRYPT}','Preview Employee','ACTIVE','COMPANY',1,1,1,0);
INSERT INTO core_projects (id,code,name,industry_type,status,asset_status,deleted) VALUES
 (505,'ISOLATED-505','Shared Viewer Project','BIM','ACTIVE','ACTIVE',0),
 (506,'ISOLATED-506','Cross Project','BIM','ACTIVE','ACTIVE',0);
INSERT INTO core_user_project_roles (user_id,project_id,role_id,grant_source,created_by,updated_by,deleted)
 SELECT 700,505,id,'MANUAL',1,1,0 FROM core_roles WHERE code='PROJECT_ADMIN';
INSERT INTO core_role_permissions (role_id,permission_id,data_scope,created_by,updated_by,deleted)
 SELECT role.id,permission.id,'PROJECT',1,1,0 FROM core_roles role JOIN core_permissions permission ON permission.code='BIM:VIEW_LIGHTWEIGHT:PROJECT' WHERE role.code='PROJECT_ADMIN'
 ON DUPLICATE KEY UPDATE data_scope='PROJECT',deleted=0;
INSERT INTO data_file_resources (id,asset_uuid,project_id,original_name,file_kind,mime_type,size_bytes,storage_uri,logical_path,storage_provider,storage_key,checksum,business_tag,source_type,last_verified_at,source_state,version_no,current_revision_id,process_status,review_status,confidence_level,processed_at,created_by,updated_by,deleted,delete_token)
 VALUES (18497,'738c38b2-58b2-11f1-aae9-1e851063bccc',505,'fixture.ifc','MODEL','application/ifc',${SOURCE_SIZE},'isolated://source','fixture.ifc','MINIO','isolated-source','${SOURCE_CHECKSUM}','BIM','USER_UPLOAD',UTC_TIMESTAMP(),'SOURCE_ACTIVE','V1',NULL,'PROCESSED','APPROVED','HIGH',UTC_TIMESTAMP(),1,1,0,0);
INSERT INTO data_file_revisions (id,project_id,file_id,revision_no,version_label,source_upload_session_id,original_name,mime_type,size_bytes,checksum,remark,status,uploaded_by,uploaded_at,processed_at)
 VALUES (73341,505,18497,1,'V1','isolated-${RUN_ID}','fixture.ifc','application/ifc',${SOURCE_SIZE},'${SOURCE_CHECKSUM}','real isolated READY','READY',1,UTC_TIMESTAMP(),UTC_TIMESTAMP());
UPDATE data_file_resources SET current_revision_id=73341 WHERE id=18497;
INSERT INTO data_storage_objects (id,provider,bucket,object_key,object_version,checksum,content_type,size_bytes,source_provider,source_uri_digest,source_path_digest,storage_state,migration_status,last_verified_at,created_by,updated_by,deleted,delete_token)
 VALUES (11463,'MINIO','${MINIO_BUCKET}','${OBJECT_PREFIX}/source.ifc','${SOURCE_PHYSICAL}','${SOURCE_CHECKSUM}','application/ifc',${SOURCE_SIZE},'ISOLATED',REPEAT('1',64),REPEAT('2',64),'OBJECT_STORED','COMPLETED',UTC_TIMESTAMP(),1,1,0,0);
INSERT INTO data_file_object_versions (id,file_id,storage_object_id,version_no,active,storage_state,migration_status,checksum,content_type,size_bytes,last_verified_at,created_by,updated_by,deleted,delete_token)
 VALUES (11458,18497,11463,'V1',1,'OBJECT_STORED','COMPLETED','${SOURCE_CHECKSUM}','application/ifc',${SOURCE_SIZE},UTC_TIMESTAMP(),1,1,0,0);
INSERT INTO data_file_revision_objects (id,project_id,file_id,revision_id,object_version_id,binding_type,current_read,bound_at,retired_at,created_by)
 VALUES (61964,505,18497,73341,11458,'OBJECTIFIED_SOURCE',1,UTC_TIMESTAMP(),NULL,1);
INSERT INTO data_model_integrations (id,project_id,name,model_file_id,published_revision_id,version_no,status,component_count,published_at,published_by,created_by,updated_by,deleted,delete_token)
 VALUES (74,505,'Real IFC Fixture',18497,73341,'V1','PUBLISHED',1,UTC_TIMESTAMP(),1,1,1,0,0);
INSERT INTO visualization_bim_lw_jobs (id,job_key,project_id,model_id,file_id,revision_id,source_revision_object_id,source_object_version_id,source_storage_object_id,source_physical_object_version_id,desired_profile,package_schema_version,desired_worker_build_id,desired_converter_version,desired_config_hash,target_generation,source_checksum,source_size_bytes,source_mime_type,status,row_version)
 VALUES (1,REPEAT('1',64),505,74,18497,73341,61964,11458,11463,'${SOURCE_PHYSICAL}','BIM_VIEW','bim-view-v2','isolated-worker','isolated-converter',REPEAT('2',64),1,'${SOURCE_CHECKSUM}',${SOURCE_SIZE},'application/ifc','READY',1);
INSERT INTO visualization_bim_lw_attempts (id,job_id,attempt_no,provider_id,worker_build_id,converter_version,provider_version,config_digest,status,lease_epoch,fencing_token,started_at,finished_at)
 VALUES (2,1,1,'IFCOPENSHELL','isolated-worker','isolated-converter','isolated',REPEAT('2',64),'SUCCEEDED',1,REPEAT('4',64),UTC_TIMESTAMP(),UTC_TIMESTAMP());
INSERT INTO data_storage_objects (id,provider,bucket,object_key,object_version,checksum,content_type,size_bytes,source_provider,source_uri_digest,source_path_digest,storage_state,migration_status,last_verified_at,created_by,updated_by,deleted,delete_token)
 VALUES (200009,'MINIO','${MINIO_BUCKET}','${OBJECT_PREFIX}/manifest.json','${MANIFEST_VERSION}','${MANIFEST_SHA}','application/json',${MANIFEST_SIZE},'BIM_LW',REPEAT('3',64),REPEAT('4',64),'OBJECT_STORED','NOT_REQUIRED',UTC_TIMESTAMP(),1,1,0,0);
UPDATE data_storage_objects SET etag='${MANIFEST_ETAG}' WHERE id=200009;
INSERT INTO visualization_bim_lw_artifact_sets (id,job_id,attempt_id,project_id,model_id,file_id,revision_id,source_object_version_id,source_storage_object_id,source_physical_object_version_id,desired_profile,artifact_set_digest,manifest_storage_object_id,manifest_checksum,manifest_size_bytes,manifest_content_type,status,ready_at)
 VALUES (1,1,2,505,74,18497,73341,11458,11463,'${SOURCE_PHYSICAL}','BIM_VIEW','${ARTIFACT_SET_DIGEST}',200009,'${MANIFEST_SHA}',${MANIFEST_SIZE},'application/json','READY',UTC_TIMESTAMP());"

SLOT_CODES=(FRAGMENTS_MODEL PROPERTIES RELATIONS COMPONENT_INDEX MODEL_METADATA QUALITY_REPORT THUMBNAIL_IMAGE PREVIEW_IMAGE)
SLOT_FILES=(model.frag properties.json relations.json component-index.json model-metadata.json quality-report.json thumbnail.png preview.png)
SLOT_TYPES=(application/vnd.zhuoyu.bim.fragments application/json application/json application/json application/json application/json image/png image/png)
for index in "${!SLOT_CODES[@]}"; do
  object_id=$((200001 + index))
  code="${SLOT_CODES[$index]}"
  name="${SLOT_FILES[$index]}"
  type="${SLOT_TYPES[$index]}"
  sha="$(file_sha "${name}")"
  size="$(file_size "${name}")"
  version="$(cat "${RUNTIME_DIR}/${name}.version")"
  etag="$(cat "${RUNTIME_DIR}/${name}.etag")"
  mysql_db "INSERT INTO data_storage_objects (id,provider,bucket,object_key,object_version,checksum,content_type,size_bytes,source_provider,source_uri_digest,source_path_digest,storage_state,migration_status,last_verified_at,created_by,updated_by,deleted,delete_token) VALUES (${object_id},'MINIO','${MINIO_BUCKET}','${OBJECT_PREFIX}/${name}','${version}','${sha}','${type}',${size},'BIM_LW',REPEAT('5',64),REPEAT('6',64),'OBJECT_STORED','NOT_REQUIRED',UTC_TIMESTAMP(),1,1,0,0); UPDATE data_storage_objects SET etag='${etag}' WHERE id=${object_id}; INSERT INTO visualization_bim_lw_artifact_slots (artifact_set_id,slot_code,storage_object_id,checksum,size_bytes,content_type,verification_status,verified_at) VALUES (1,'${code}',${object_id},'${sha}',${size},'${type}','VERIFIED',UTC_TIMESTAMP());"
done

mysql_db "
INSERT INTO visualization_bim_lw_component_projection_headers (artifact_set_id,projection_version,artifact_set_digest,row_count,component_index_digest,properties_digest,relations_digest,status,completed_at)
 VALUES (1,'real-fixture-v1','${ARTIFACT_SET_DIGEST}',1,'$(file_sha component-index.json)','$(file_sha properties.json)','$(file_sha relations.json)','COMPLETE',UTC_TIMESTAMP());
INSERT INTO visualization_bim_lw_component_projection_rows (artifact_set_id,project_id,model_id,file_id,component_local_id,source_system,source_stable_id,component_identity_id,mapping_status,component_name,component_category,component_type,floor_name,parent_component_local_id,component_discipline,component_external_id)
 VALUES (1,505,74,18497,'${FIXTURE_COMPONENT_LOCAL_ID_SQL}','IFC','${FIXTURE_COMPONENT_SOURCE_STABLE_ID_SQL}',NULL,'UNMAPPED','Fixture Cube','${FIXTURE_COMPONENT_CATEGORY_SQL}',NULL,NULL,NULL,NULL,'${FIXTURE_COMPONENT_SOURCE_STABLE_ID_SQL}');
INSERT INTO visualization_bim_lw_ready_pointers (id,project_id,model_id,file_id,revision_id,source_object_version_id,desired_profile,readiness_level,current_artifact_set_id,current_target_generation,previous_artifact_set_id,pointer_epoch,row_version,published_at)
 VALUES (1,505,74,18497,73341,11458,'BIM_VIEW','VISUAL',1,1,NULL,1,0,UTC_TIMESTAMP());
INSERT INTO collab_project_spaces (project_id,status,initialized_by) VALUES (505,'ACTIVE',1);
INSERT INTO collab_roles (project_id,code,name,description,role_type,status,created_by)
 VALUES (505,'PROJECT_OWNER','项目负责人','isolated V105 viewer','SYSTEM','ACTIVE',1);
SET @collab_role=LAST_INSERT_ID();
INSERT INTO collab_role_permissions (project_id,role_id,module_code,action_code,data_scope,created_by)
 VALUES (505,@collab_role,'HOME','VIEW','PROJECT',1),(505,@collab_role,'BIM','VIEW','PROJECT',1);
INSERT INTO collab_project_members (public_id,project_id,user_id,member_type,status,auth_version,invited_by)
 VALUES (CONCAT('mbr_',LOWER(HEX(RANDOM_BYTES(16)))),505,700,'INTERNAL','ACTIVE',1,1);
SET @member=LAST_INSERT_ID();
INSERT INTO collab_member_roles (project_id,member_id,role_id,assigned_by)
 VALUES (505,@member,@collab_role,1);
INSERT INTO mobile_device_sessions (user_id,user_auth_version,device_id,device_name,platform,system_info,access_token_hash,refresh_token_hash,access_expires_at,refresh_expires_at,current_project_id,status,rotation_counter,last_seen_at)
 VALUES (700,1,'preview-${RUN_ID}','isolated','WECHAT_MINIAPP','isolated','${MOBILE_ACCESS_HASH}','${MOBILE_REFRESH_HASH}',DATE_ADD(UTC_TIMESTAMP(),INTERVAL 2 HOUR),DATE_ADD(UTC_TIMESTAMP(),INTERVAL 1 DAY),505,'ACTIVE',0,UTC_TIMESTAMP());"
[[ "$(mysql_db "SELECT CONCAT((SELECT COUNT(*) FROM visualization_bim_lw_artifact_slots WHERE artifact_set_id=1),':',(SELECT COUNT(*) FROM visualization_bim_lw_component_projection_rows WHERE artifact_set_id=1),':',(SELECT COUNT(*) FROM visualization_bim_lw_ready_pointers WHERE current_artifact_set_id=1));")" == "8:1:1" ]]
pass "真实 READY IFC 已精确绑定，8+1 产物和构件投影完整"

AUTH=(-H "Authorization: Bearer ${MOBILE_ACCESS_TOKEN}")
TIMELINE="${RUNTIME_DIR}/timeline.json"
STATUS="$(request GET /api/mobile/v1/projects/505/bim-lw/models/74/versions "${TIMELINE}" "${AUTH[@]}")"
if [[ "${STATUS}" != "200" ]]; then
  printf 'timeline status=%s body=' "${STATUS}" >&2
  jq -c '{code,message,traceId}' "${TIMELINE}" >&2 || true
  tail -80 "${RUNTIME_DIR}/candidate.log" >&2 || true
  fail "移动端模型版本时间线失败"
  exit 1
fi
MODEL_HANDLE="$(jq -er '.data.modelId' "${TIMELINE}")"
REVISION_HANDLE="$(jq -er '.data.versions[0].revisionId' "${TIMELINE}")"
[[ "$(jq -r '.data.versions[0].readiness' "${TIMELINE}")" == "INTERACTIVE_READY" ]]
[[ "$(jq -r '.data.versions[0].versionLabel' "${TIMELINE}")" == "V1" ]]
pass "移动端时间线返回 opaque 模型/版本与 INTERACTIVE_READY"

exercise_internal_surface() {
  local surface="$1" root="$2" model_id="$3" revision_id="$4"
  shift 4
  local launch="${RUNTIME_DIR}/${surface}-launch.json"
  local exchange="${RUNTIME_DIR}/${surface}-exchange.json"
  local catalog="${RUNTIME_DIR}/${surface}-catalog.json"
  local components="${RUNTIME_DIR}/${surface}-components.json"
  local range_body="${RUNTIME_DIR}/${surface}-range.bin"
  local launch_code session fragment status
  status="$(request POST "${root}/models/${model_id}/revisions/${revision_id}/viewer-launches" "${launch}" "$@" -H 'Content-Type: application/json' -d '{}')"
  [[ "${status}" == "200" ]] || return 1
  launch_code="$(jq -er '.data.launchCode' "${launch}")"
  status="$(request POST "${root}/viewer-launches:exchange" "${exchange}" "$@" -H 'Content-Type: application/json' -d "{\"launchCode\":\"${launch_code}\"}")"
  [[ "${status}" == "200" ]] || return 1
  session="$(jq -er '.data.sessionHandle' "${exchange}")"
  status="$(request GET "${root}/viewer-session/artifacts" "${catalog}" -H "X-Zhuoyu-BIM-Viewer-Session: ${session}")"
  [[ "${status}" == "200" ]] || return 1
  [[ "$(jq -r '[.data.artifacts[].artifactCode] | index("FRAGMENTS_MODEL") != null' "${catalog}")" == "true" ]] || return 1
  status="$(request GET "${root}/viewer-session/components?pageSize=10" "${components}" -H "X-Zhuoyu-BIM-Viewer-Session: ${session}")"
  [[ "${status}" == "200" ]] || return 1
  [[ "$(jq -r '.data.total' "${components}")" == "1" ]] || return 1
  fragment="$(jq -er '.data.artifacts[] | select(.artifactCode=="FRAGMENTS_MODEL") | .artifactHandle' "${catalog}")"
  status="$(curl -sS --connect-timeout 2 --max-time 60 -o "${range_body}" -w '%{http_code}' -H "X-Zhuoyu-BIM-Viewer-Session: ${session}" -H 'Range: bytes=0-63' "${BASE_URL}${root}/viewer-session/artifacts/${fragment}/content")"
  [[ "${status}" == "206" ]] || return 1
  dd if="${READY_PACKAGE}/model.frag" bs=64 count=1 2>/dev/null | cmp - "${range_body}" >/dev/null || return 1
  printf '%s\n' "${session}" >"${RUNTIME_DIR}/${surface}-session.handle"
}

exercise_internal_surface mobile /api/mobile/v1/projects/505/bim-lw "${MODEL_HANDLE}" "${REVISION_HANDLE}" "${AUTH[@]}" \
  || { fail "移动端 launch/exchange/真实 FRAGMENTS_MODEL 读取失败"; exit 1; }
pass "移动会话 launch/exchange、构件分页与真实 FRAGMENTS_MODEL Range 通过"

DATAHUB_LOGIN="${RUNTIME_DIR}/datahub-login.json"
[[ "$(request POST /api/core/auth/login "${DATAHUB_LOGIN}" -H 'Content-Type: application/json' -d "{\"username\":\"${EMPLOYEE_LOGIN}\",\"password\":\"${EMPLOYEE_PASSWORD}\"}")" == "200" ]]
DATAHUB_TOKEN="$(jq -er '.data.accessToken' "${DATAHUB_LOGIN}")"
exercise_internal_surface datahub /api/data-steward/projects/505/bim-lw "${MODEL_HANDLE}" "${REVISION_HANDLE}" \
  -H "Authorization: Bearer ${DATAHUB_TOKEN}" \
  || { fail "DataHub launch/exchange/真实 FRAGMENTS_MODEL 读取失败"; exit 1; }
pass "DataHub Bearer 会话 launch/exchange 与真实 FRAGMENTS_MODEL Range 通过"

COLLAB_COOKIE="${RUNTIME_DIR}/collab.cookies"
COLLAB_LOGIN="${RUNTIME_DIR}/collab-login.json"
[[ "$(curl -sS --connect-timeout 2 --max-time 30 -c "${COLLAB_COOKIE}" -o "${COLLAB_LOGIN}" -w '%{http_code}' -H 'Content-Type: application/json' -H "Origin: ${BASE_URL}" -d "{\"loginName\":\"${EMPLOYEE_LOGIN}\",\"password\":\"${EMPLOYEE_PASSWORD}\"}" "${BASE_URL}/api/collaboration/auth/password-login")" == "200" ]]
CSRF="$(jq -er '.data.csrfToken' "${COLLAB_LOGIN}")"
[[ "$(curl -sS --connect-timeout 2 --max-time 30 -b "${COLLAB_COOKIE}" -o "${RUNTIME_DIR}/collab-enter.json" -w '%{http_code}' -X POST -H "Origin: ${BASE_URL}" -H "X-CSRF-Token: ${CSRF}" "${BASE_URL}/api/collaboration/projects/505:enter")" == "200" ]]
exercise_internal_surface collaboration /api/collaboration/projects/505/bim-lw "${MODEL_HANDLE}" "${REVISION_HANDLE}" \
  -b "${COLLAB_COOKIE}" -H "Origin: ${BASE_URL}" -H "X-CSRF-Token: ${CSRF}" \
  || { fail "Collab Cookie 工作区 launch/exchange/真实 FRAGMENTS_MODEL 读取失败"; exit 1; }
pass "Collab Cookie/CSRF 工作区 launch/exchange 与真实 FRAGMENTS_MODEL Range 通过"

EXPIRES="$(date -u -v+7d '+%Y-%m-%dT%H:%M:%SZ')"
CREATE="${RUNTIME_DIR}/create.json"
CREATE_REUSE="${RUNTIME_DIR}/create-reuse.json"
CREATE_PATH="/api/mobile/v1/projects/505/bim-lw/models/${MODEL_HANDLE}/revisions/${REVISION_HANDLE}/preview-shares"
[[ "$(request POST "${CREATE_PATH}" "${CREATE}" "${AUTH[@]}" -H 'Content-Type: application/json' -d "{\"expiresAt\":\"${EXPIRES}\"}")" == "200" ]]
[[ "$(request POST "${CREATE_PATH}" "${CREATE_REUSE}" "${AUTH[@]}" -H 'Content-Type: application/json' -d "{\"expiresAt\":\"${EXPIRES}\"}")" == "200" ]]
[[ "$(jq -r '.data.shareId' "${CREATE}")" == "$(jq -r '.data.shareId' "${CREATE_REUSE}")" ]]
PUBLIC_URL="$(jq -er '.data.publicUrl' "${CREATE}")"
SHARE_TOKEN="${PUBLIC_URL#*#}"
[[ "${PUBLIC_URL}" == "${PUBLIC_VIEWER_BASE_URL}/public/model-preview#"* ]]
[[ "${PUBLIC_URL#${PUBLIC_VIEWER_BASE_URL}/public/model-preview#}" != *"/public/model-preview"* ]]
[[ "$(mysql_db "SELECT CONCAT(COUNT(*),':',SUM(share_token_hash='${SHARE_TOKEN}'),':',SUM(status='ACTIVE')) FROM visualization_bim_lw_preview_shares;")" == "1:0:1" ]]
pass "同版本创建复用唯一链接，页面路径只出现一次且数据库只保存摘要"

EXTENDED_EXPIRES="$(date -u -v+10d '+%Y-%m-%dT%H:%M:%SZ')"
SHARE_ID="$(jq -er '.data.shareId' "${CREATE}")"
[[ "$(request PATCH "/api/mobile/v1/projects/505/bim-lw/preview-shares/${SHARE_ID}/expiry" "${RUNTIME_DIR}/extended.json" "${AUTH[@]}" -H 'Content-Type: application/json' -d "{\"expiresAt\":\"${EXTENDED_EXPIRES}\"}")" == "200" ]]
[[ "$(jq -r '.data.shareId' "${RUNTIME_DIR}/extended.json")" == "${SHARE_ID}" ]]
pass "固定版本公开分享可延期且不更换链接"

PREFLIGHT_HEADERS="${RUNTIME_DIR}/preflight.headers"
STATUS="$(curl -sS --connect-timeout 2 --max-time 60 -D "${PREFLIGHT_HEADERS}" \
  -o /dev/null -w '%{http_code}' -X OPTIONS \
  -H "Origin: ${VIEWER_ORIGIN}" \
  -H 'Access-Control-Request-Method: POST' \
  -H 'Access-Control-Request-Headers: content-type' \
  "${BASE_URL}/api/public/bim-lw/model-preview/shares:exchange")"
[[ "${STATUS}" =~ ^(200|204)$ ]]
rg -qi "^Access-Control-Allow-Origin: ${VIEWER_ORIGIN//./\\.}\\r?$" "${PREFLIGHT_HEADERS}"
rg -qi '^Access-Control-Allow-Credentials: true\r?$' "${PREFLIGHT_HEADERS}"
STATUS="$(curl -sS --connect-timeout 2 --max-time 60 -o /dev/null -w '%{http_code}' \
  -X OPTIONS -H "Origin: ${VIEWER_ORIGIN}.evil.invalid" \
  -H 'Access-Control-Request-Method: POST' \
  "${BASE_URL}/api/public/bim-lw/model-preview/shares:exchange")"
[[ "${STATUS}" == "403" ]]
pass "公开 Viewer 精确 CORS 预检通过，相似恶意 Origin 关闭失败"

EXCHANGE="${RUNTIME_DIR}/exchange.json"
HEADERS="${RUNTIME_DIR}/exchange.headers"
STATUS="$(curl -sS --connect-timeout 2 --max-time 60 -D "${HEADERS}" -o "${EXCHANGE}" -w '%{http_code}' -H "Origin: ${VIEWER_ORIGIN}" -H 'Content-Type: application/json' -d "{\"shareToken\":\"${SHARE_TOKEN}\"}" "${BASE_URL}/api/public/bim-lw/model-preview/shares:exchange")"
[[ "${STATUS}" == "200" ]]
COOKIE="$(sed -n 's/^Set-Cookie: \([^;]*\).*/\1/p' "${HEADERS}" | tr -d '\r')"
rg -q '^Set-Cookie: __Host-zhuoyu-bim-preview=.*; Path=/; Max-Age=.*; Expires=.*; Secure; HttpOnly; SameSite=Lax' "${HEADERS}"
rg -qi "^Access-Control-Allow-Origin: ${VIEWER_ORIGIN//./\\.}\\r?$" "${HEADERS}"
rg -qi '^Cache-Control: no-store\r?$' "${HEADERS}"
! rg -q "${SHARE_TOKEN}" "${EXCHANGE}"
pass "fragment 兑换只传一次，返回 Secure/HttpOnly/SameSite Cookie 且响应移除 token"

EXPIRED_HEADERS="${RUNTIME_DIR}/expired-session.headers"
[[ "$(curl -sS --connect-timeout 2 --max-time 60 -D "${EXPIRED_HEADERS}" \
  -o "${RUNTIME_DIR}/expired-session-exchange.json" -w '%{http_code}' \
  -H 'Content-Type: application/json' -d "{\"shareToken\":\"${SHARE_TOKEN}\"}" \
  "${BASE_URL}/api/public/bim-lw/model-preview/shares:exchange")" == "200" ]]
EXPIRED_COOKIE="$(sed -n 's/^Set-Cookie: \([^;]*\).*/\1/p' "${EXPIRED_HEADERS}" | tr -d '\r')"
EXPIRED_SESSION_VALUE="${EXPIRED_COOKIE#*=}"
mysql_db "UPDATE visualization_bim_lw_public_viewer_sessions SET expires_at=DATE_SUB(UTC_TIMESTAMP(),INTERVAL 1 SECOND) WHERE session_token_hash='$(hex_digest "${EXPIRED_SESSION_VALUE}")';"
[[ "$(request GET /api/public/bim-lw/model-preview/session "${RUNTIME_DIR}/expired-session.json" -H "Cookie: ${EXPIRED_COOKIE}")" =~ ^(404|410)$ ]]
pass "短时公开 Viewer 会话到期后不可重放"

CONTEXT="${RUNTIME_DIR}/context.json"
RESOURCES="${RUNTIME_DIR}/resources.json"
COMPONENTS="${RUNTIME_DIR}/components.json"
SEARCH="${RUNTIME_DIR}/search.json"
PROPERTIES="${RUNTIME_DIR}/properties.json"
for check in \
  "context|/api/public/bim-lw/model-preview/session|${CONTEXT}" \
  "resources|/api/public/bim-lw/model-preview/session/resources|${RESOURCES}" \
  "components|/api/public/bim-lw/model-preview/session/components?pageSize=1|${COMPONENTS}" \
  "search|/api/public/bim-lw/model-preview/session/components?search=fixture&pageSize=10|${SEARCH}"; do
  label="${check%%|*}"
  rest="${check#*|}"
  path="${rest%%|*}"
  output="${rest#*|}"
  STATUS="$(request GET "${path}" "${output}" -H "Cookie: ${COOKIE}")"
  if [[ "${STATUS}" != "200" ]]; then
    printf '%s status=%s body=' "${label}" "${STATUS}" >&2
    jq -c '{code,message,traceId}' "${output}" >&2 || true
    tail -80 "${RUNTIME_DIR}/candidate.log" >&2 || true
    fail "公开 ${label} 请求失败"
    exit 1
  fi
done
COMPONENT_REF="$(jq -er '.data.items[0].componentRef' "${COMPONENTS}")"
STATUS="$(request GET "/api/public/bim-lw/model-preview/session/components/${COMPONENT_REF}/properties" "${PROPERTIES}" -H "Cookie: ${COOKIE}")"
if [[ "${STATUS}" != "200" ]]; then
  printf 'properties status=%s body=' "${STATUS}" >&2
  jq -c '{code,message,traceId}' "${PROPERTIES}" >&2 || true
  tail -80 "${RUNTIME_DIR}/candidate.log" >&2 || true
  fail "公开构件属性请求失败"
  exit 1
fi
[[ "$(jq -r '.data.total' "${COMPONENTS}")" == "1" ]]
[[ "$(jq -r '.data.total' "${SEARCH}")" == "1" ]]
[[ "$(jq -r '.data.groups[0].items[] | select(.name=="Name") | .value' "${PROPERTIES}")" == "${EXPECTED_PROPERTY_NAME}" ]]
pass "公开构件树分页、搜索、componentRef 与按需属性读取通过"

FRAGMENT="$(jq -er '.data.resources[] | select(.artifactCode=="FRAGMENTS_MODEL") | .resourceHandle' "${RESOURCES}")"
RANGE_HEADERS="${RUNTIME_DIR}/range.headers"
RANGE_BODY="${RUNTIME_DIR}/range.bin"
STATUS="$(curl -sS --connect-timeout 2 --max-time 60 -D "${RANGE_HEADERS}" -o "${RANGE_BODY}" -w '%{http_code}' -H "Cookie: ${COOKIE}" -H 'Range: bytes=0-63' "${BASE_URL}/api/public/bim-lw/model-preview/session/resources/${FRAGMENT}/content")"
[[ "${STATUS}" == "206" ]]
dd if="${READY_PACKAGE}/model.frag" bs=64 count=1 2>/dev/null | cmp - "${RANGE_BODY}" >/dev/null
[[ "$(wc -c <"${RANGE_BODY}" | tr -d ' ')" == "64" ]]
pass "公开固定版本资源从隔离 MinIO 返回真实 Range 206"

TAMPERED="${SHARE_TOKEN%?}A"
[[ "$(request POST /api/public/bim-lw/model-preview/shares:exchange "${RUNTIME_DIR}/tampered.json" -H 'Content-Type: application/json' -d "{\"shareToken\":\"${TAMPERED}\"}")" =~ ^(404|410)$ ]]
[[ "$(request GET /api/mobile/v1/projects/506/bim-lw/models/${MODEL_HANDLE}/versions "${RUNTIME_DIR}/cross.json" "${AUTH[@]}")" =~ ^(403|404)$ ]]
mysql_db "UPDATE core_projects SET status='INACTIVE' WHERE id=505;"
[[ "$(request GET /api/public/bim-lw/model-preview/session "${RUNTIME_DIR}/inactive.json" -H "Cookie: ${COOKIE}")" =~ ^(404|410)$ ]]
mysql_db "UPDATE core_projects SET status='ACTIVE' WHERE id=505; UPDATE core_user_project_roles SET deleted=1 WHERE user_id=700 AND project_id=505;"
[[ "$(request PATCH "/api/mobile/v1/projects/505/bim-lw/preview-shares/$(jq -er '.data.shareId' "${CREATE}")/expiry" "${RUNTIME_DIR}/removed.json" "${AUTH[@]}" -H 'Content-Type: application/json' -d "{\"expiresAt\":\"${EXPIRES}\"}")" =~ ^(401|403|404)$ ]]
[[ "$(request GET /api/public/bim-lw/model-preview/session "${RUNTIME_DIR}/public-after-removal.json" -H "Cookie: ${COOKIE}")" == "200" ]]
pass "篡改、跨项目、项目停用关闭失败；成员移除后不能管理但既有公开链接仍有效"

mysql_db "UPDATE core_user_project_roles SET deleted=0 WHERE user_id=700 AND project_id=505; UPDATE visualization_bim_lw_ready_pointers SET pointer_epoch=pointer_epoch+1 WHERE id=1;"
[[ "$(request GET /api/public/bim-lw/model-preview/session "${RUNTIME_DIR}/drift.json" -H "Cookie: ${COOKIE}")" =~ ^(404|409|410)$ ]]
mysql_db "UPDATE visualization_bim_lw_ready_pointers SET pointer_epoch=1 WHERE id=1;"
SHARE_ID="$(jq -er '.data.shareId' "${CREATE}")"
[[ "$(request DELETE "/api/mobile/v1/projects/505/bim-lw/preview-shares/${SHARE_ID}" "${RUNTIME_DIR}/revoke.json" "${AUTH[@]}")" == "200" ]]
[[ "$(request GET /api/public/bim-lw/model-preview/session "${RUNTIME_DIR}/revoked.json" -H "Cookie: ${COOKIE}")" =~ ^(404|410)$ ]]
[[ "$(request POST "${CREATE_PATH}" "${RUNTIME_DIR}/recreated.json" "${AUTH[@]}" -H 'Content-Type: application/json' -d "{\"expiresAt\":\"${EXPIRES}\"}")" == "200" ]]
[[ "$(jq -r '.data.shareId' "${RUNTIME_DIR}/recreated.json")" != "${SHARE_ID}" ]]
pass "READY 漂移与撤销立即失效，撤销后创建新链接"

if [[ -n "${ACCEPTANCE_DIR}" ]]; then
  CREDENTIAL_FILE="${ACCEPTANCE_DIR}/private/credentials.json"
  ACTIVE_PUBLIC_URL="$(jq -er '.data.publicUrl' "${RUNTIME_DIR}/recreated.json")"
  jq -n \
    --arg baseUrl "${BASE_URL}" \
    --arg loginName "${EMPLOYEE_LOGIN}" \
    --arg password "${EMPLOYEE_PASSWORD}" \
    --arg mobileAccessToken "${MOBILE_ACCESS_TOKEN}" \
    --arg mobileRefreshToken "${MOBILE_REFRESH_TOKEN}" \
    --arg publicUrl "${ACTIVE_PUBLIC_URL}" \
    --arg modelId "${MODEL_HANDLE}" \
    --arg revisionId "${REVISION_HANDLE}" \
    '{baseUrl:$baseUrl,projectId:505,model:{modelId:$modelId,revisionId:$revisionId,fileId:18497},dataHub:{username:$loginName,password:$password},collaboration:{loginName:$loginName,password:$password},mobile:{accessToken:$mobileAccessToken,refreshToken:$mobileRefreshToken},publicPreview:{publicUrl:$publicUrl}}' \
    >"${CREDENTIAL_FILE}"
  chmod 600 "${CREDENTIAL_FILE}"

  CLEANUP_SCRIPT="${ACCEPTANCE_DIR}/cleanup.sh"
  cat >"${CLEANUP_SCRIPT}" <<EOF
#!/usr/bin/env bash
set -euo pipefail
APP_PID='${APP_PID}'
APP_JAR='${APP_JAR}'
CONFIG_FILE='${CONFIG_FILE}'
LAUNCH_LABEL='${LAUNCH_LABEL}'
LAUNCH_PLIST='${LAUNCH_PLIST}'
MYSQL_CONTAINER='${MYSQL_CONTAINER}'
MINIO_CONTAINER='${MINIO_CONTAINER}'
PRIVATE_DIR='${ACCEPTANCE_DIR}/private'
if [[ -n "\${LAUNCH_LABEL}" ]]; then
  launchctl bootout "gui/\$(id -u)/\${LAUNCH_LABEL}" >/dev/null 2>&1 || true
fi
if kill -0 "\${APP_PID}" 2>/dev/null; then
  COMMAND="\$(ps -ww -p "\${APP_PID}" -o command=)"
  case "\${COMMAND}" in
    *"\${APP_JAR}"*"\${CONFIG_FILE}"*) ;;
    *) printf 'refusing to stop unrelated pid %s\n' "\${APP_PID}" >&2; exit 1 ;;
  esac
  kill "\${APP_PID}"
  for _ in \$(seq 1 40); do
    kill -0 "\${APP_PID}" 2>/dev/null || break
    sleep 0.25
  done
  kill -0 "\${APP_PID}" 2>/dev/null && { printf 'candidate pid did not stop\n' >&2; exit 1; }
fi
docker rm -f "\${MYSQL_CONTAINER}" "\${MINIO_CONTAINER}" >/dev/null 2>&1 || true
find "\${PRIVATE_DIR}" -type f -delete 2>/dev/null || true
[[ -z "\${LAUNCH_PLIST}" ]] || rm -f "\${LAUNCH_PLIST}"
for port in ${CANDIDATE_PORT} ${MYSQL_PORT} ${MINIO_PORT}; do
  if lsof -nP -tiTCP:"\${port}" -sTCP:LISTEN 2>/dev/null | grep -q .; then
    printf 'isolated port %s is still listening\n' "\${port}" >&2
    exit 1
  fi
done
printf 'V105 isolated environment cleaned\n'
EOF
  chmod 700 "${CLEANUP_SCRIPT}"
fi

if rg -n -i 'object[_-]?key|storage[_-]?uri|source\.ifc|minio://|nas://|secret|password|token[_-]?key' \
  "${RUNTIME_DIR}"/*.json >/dev/null; then
  fail "公开 JSON 泄露底层存储定位或秘密"
  exit 1
fi
[[ "$(formal_fingerprint)" == "${FORMAL_BEFORE}" ]]
pass "敏感字段扫描与正式 8080 前后只读指纹通过"

printf '\nShared Viewer V105 isolated result: PASS=%s FAIL=%s\n' "${PASS}" "${FAIL}"
printf 'OpenAPI SHA-256: %s\n' "${OPENAPI_SHA256}"
[[ "${FAIL}" == "0" ]]
COMPLETED=1
if [[ "${KEEP_ENV}" == "true" ]]; then
  printf 'Retained base URL: %s\n' "${BASE_URL}"
  printf 'Credentials file: %s\n' "${CREDENTIAL_FILE}"
  printf 'Cleanup script: %s\n' "${CLEANUP_SCRIPT}"
fi
