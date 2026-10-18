#!/usr/bin/env bash
# BIM-LW V2 READY Viewer bridge. Uses only disposable MySQL/MinIO resources.
set -euo pipefail

umask 077

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
APP_JAR="${APP_JAR:-${ROOT_DIR}/backend/delivery-app/target/delivery-app-1.0.0-SNAPSHOT.jar}"
READY_PACKAGE="${BIM_LW_READY_PACKAGE:-/private/tmp/zhuoyu-bim-lw-job1-ready-package-20260813}"
CANDIDATE_PORT="${CANDIDATE_PORT:-18184}"
MYSQL_PORT="${MYSQL_PORT:-63396}"
MINIO_PORT="${MINIO_PORT:-19096}"
RUN_ID="$(date +%Y%m%d%H%M%S)-$$"
MYSQL_CONTAINER="zhuoyu-bim-viewer-mysql-${RUN_ID}"
MINIO_CONTAINER="zhuoyu-bim-viewer-minio-${RUN_ID}"
DB_NAME="bim_viewer_${RUN_ID//-/_}"
DB_USER="bim_viewer_${RANDOM}"
ROOT_PASSWORD="$(openssl rand -hex 24)"
DB_PASSWORD="$(openssl rand -hex 24)"
MINIO_ACCESS_KEY="$(openssl rand -hex 12)"
MINIO_SECRET_KEY="$(openssl rand -hex 24)"
MINIO_BUCKET="bim-viewer-${RUN_ID}"
OBJECT_PREFIX="isolated/${RUN_ID}/job-1"
RUNTIME_DIR="$(mktemp -d /tmp/bim-lw-v2-viewer.XXXXXX)"
BASE_URL="http://127.0.0.1:${CANDIDATE_PORT}"
APP_PID=""
VITE_PID=""
PARENT_HTTP_PID=""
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
  for _ in {1..40}; do
    kill -0 "${pid}" 2>/dev/null || return 0
    sleep 0.25
  done
  kill -9 "${pid}" 2>/dev/null || true
}

cleanup() {
  stop_pid "${PARENT_HTTP_PID}"
  stop_pid "${VITE_PID}"
  stop_pid "${APP_PID}"
  docker rm -f "${MYSQL_CONTAINER}" "${MINIO_CONTAINER}" >/dev/null 2>&1 || true
  rm -rf "${RUNTIME_DIR}"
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
import base64, hashlib, os
print(base64.urlsafe_b64encode(hashlib.sha256(os.environ['RAW_TOKEN'].encode()).digest()).decode().rstrip('='))
PY
}

json_data() {
  jq -er '.data' "$1"
}

request() {
  local method="$1" path="$2" output="$3"
  shift 3
  curl -sS --connect-timeout 2 --max-time 60 \
    -o "${output}" -w '%{http_code}' -X "${method}" "$@" "${BASE_URL}${path}"
}

wait_for_health() {
  for _ in {1..180}; do
    if curl -fsS --max-time 3 "${BASE_URL}/actuator/health" \
      >"${RUNTIME_DIR}/health.json" 2>/dev/null; then
      return 0
    fi
    kill -0 "${APP_PID}" 2>/dev/null || return 1
    sleep 1
  done
  return 1
}

printf 'BIM-LW V2 READY Viewer bridge isolated gate\n'

[[ -f "${APP_JAR}" ]] || { fail "统一候选 JAR 不存在"; exit 1; }
for name in model.frag properties.json relations.json component-index.json \
  model-metadata.json quality-report.json thumbnail.png preview.png manifest.json; do
  [[ -f "${READY_PACKAGE}/${name}" ]] || { fail "真实 READY 包缺少 ${name}"; exit 1; }
done
[[ -z "$(listener_pid "${CANDIDATE_PORT}")" ]] || { fail "${CANDIDATE_PORT} 已被占用"; exit 1; }
[[ -z "$(listener_pid "${MYSQL_PORT}")" ]] || { fail "${MYSQL_PORT} 已被占用"; exit 1; }
[[ -z "$(listener_pid "${MINIO_PORT}")" ]] || { fail "${MINIO_PORT} 已被占用"; exit 1; }
pass "候选端口与真实 8+1 READY 包已核对"

FORMAL_PID_BEFORE="$(listener_pid 8080)"
FORMAL_HEALTH_BEFORE="$(curl -fsS --max-time 5 http://127.0.0.1:8080/actuator/health | jq -r '.status')"
FORMAL_COMMAND_BEFORE="$(ps -ww -p "${FORMAL_PID_BEFORE}" -o command= | shasum -a 256 | awk '{print $1}')"

docker run -d --name "${MYSQL_CONTAINER}" \
  -p "127.0.0.1:${MYSQL_PORT}:3306" \
  -e "MYSQL_ROOT_PASSWORD=${ROOT_PASSWORD}" mysql:8.4 \
  --character-set-server=utf8mb4 --collation-server=utf8mb4_unicode_ci \
  --log-bin-trust-function-creators=1 >/dev/null
docker run -d --name "${MINIO_CONTAINER}" \
  -p "127.0.0.1:${MINIO_PORT}:9000" \
  -e "MINIO_ROOT_USER=${MINIO_ACCESS_KEY}" \
  -e "MINIO_ROOT_PASSWORD=${MINIO_SECRET_KEY}" \
  minio/minio:RELEASE.2025-04-22T22-12-26Z server /data >/dev/null

for _ in {1..90}; do
  docker exec -e MYSQL_PWD="${ROOT_PASSWORD}" "${MYSQL_CONTAINER}" \
    mysqladmin ping -h 127.0.0.1 -uroot --silent >/dev/null 2>&1 && break
  sleep 1
done
for _ in {1..90}; do
  mc_run "mc ready isolated >/dev/null" >/dev/null 2>&1 && break
  sleep 1
done
mc_run "mc mb isolated/${MINIO_BUCKET} >/dev/null"
mc_run "mc version enable isolated/${MINIO_BUCKET} >/dev/null"
pass "一次性 MySQL 8.4 与 MinIO 已就绪"

mysql_root "CREATE DATABASE \`${DB_NAME}\` CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci; CREATE USER '${DB_USER}'@'%' IDENTIFIED BY '${DB_PASSWORD}'; GRANT ALL PRIVILEGES ON \`${DB_NAME}\`.* TO '${DB_USER}'@'%';"

cat >"${RUNTIME_DIR}/candidate.properties" <<EOF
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
delivery.bim-lw.viewer.origin=http://127.0.0.1:15174
delivery.bim-lw.activation.worker.enabled=false
delivery.bim-lw.activation.retry.enabled=false
delivery.bim-lw.remote-gateway.enabled=false
delivery.bim-lw.submission.enabled=false
delivery.bim-lw.maintenance.stale-binding.enabled=false
delivery.mobile.enabled=true
delivery.mobile.registration.enabled=false
delivery.mobile.upload.enabled=false
delivery.collaboration.messaging.enabled=false
delivery.notification.data-steward.enabled=false
delivery.visualization.blender.enabled=false
bim.blender.enabled=false
delivery.remote-download.enabled=false
delivery.feishu.bitable.enabled=false
delivery.collaboration.public-base-url=${BASE_URL}
delivery.collaboration.viewer-cookie-secure=false
delivery.cors.allowed-origins=http://127.0.0.1:15173
EOF
chmod 600 "${RUNTIME_DIR}/candidate.properties"

java -jar "${APP_JAR}" \
  --spring.config.additional-location="file:${RUNTIME_DIR}/candidate.properties" \
  >"${RUNTIME_DIR}/candidate.log" 2>&1 &
APP_PID=$!
if ! wait_for_health; then
  tail -100 "${RUNTIME_DIR}/candidate.log" >&2 || true
  fail "18184 候选未健康启动"
  exit 1
fi
[[ "$(listener_pid "${CANDIDATE_PORT}")" == "${APP_PID}" ]] || {
  fail "18184 监听 PID 不属于候选 JAR"; exit 1;
}
[[ "$(mysql_db "SELECT CONCAT(MAX(CAST(version AS UNSIGNED)),':',SUM(success=0)) FROM flyway_schema_history WHERE version IS NOT NULL;")" == "96:0" ]] || {
  fail "隔离库未迁移到 V96"; exit 1;
}
pass "统一 JAR 在 18184 健康启动，fresh V1→V96 完整"

if [[ "${BIM_LW_CONTRACT_GATE:-false}" == "true" ]]; then
  (
    cd "${ROOT_DIR}/packages/platform-contracts"
    PLATFORM_OPENAPI_URL="${BASE_URL}/v3/api-docs" pnpm check:generated
  ) >"${RUNTIME_DIR}/contract-gate.log" 2>&1 || {
    cat "${RUNTIME_DIR}/contract-gate.log" >&2
    fail "18184 OpenAPI 与生成契约不一致"
    exit 1
  }
  pass "18184 OpenAPI 与共享 TypeScript 生成契约一致"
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
  printf '%s' "${stat_json}" | jq -er '.etag' \
    >"${RUNTIME_DIR}/${name}.etag"
done
pass "真实 Job 1 的 8 个业务产物与独立 manifest 已写入一次性 MinIO"

file_size() { stat -f '%z' "${READY_PACKAGE}/$1"; }
file_sha() { shasum -a 256 "${READY_PACKAGE}/$1" | awk '{print $1}'; }

MOBILE_ACCESS_TOKEN="mobile_${RUN_ID}_$(openssl rand -hex 18)"
MOBILE_REFRESH_TOKEN="refresh_${RUN_ID}_$(openssl rand -hex 18)"
MOBILE_ACCESS_HASH="$(token_digest "${MOBILE_ACCESS_TOKEN}")"
MOBILE_REFRESH_HASH="$(token_digest "${MOBILE_REFRESH_TOKEN}")"
ARTIFACT_SET_DIGEST="$(jq -r '.artifactSetDigest' "${READY_PACKAGE}/manifest.json")"
SOURCE_CHECKSUM="$(jq -r '.source.checksum' "${READY_PACKAGE}/manifest.json")"
SOURCE_SIZE="$(jq -r '.source.sizeBytes' "${READY_PACKAGE}/manifest.json")"
SOURCE_PHYSICAL="isolated-source-${RUN_ID}"
MANIFEST_SHA="$(file_sha manifest.json)"
MANIFEST_SIZE="$(file_size manifest.json)"
MANIFEST_VERSION="$(cat "${RUNTIME_DIR}/manifest.json.version")"
MANIFEST_ETAG="$(cat "${RUNTIME_DIR}/manifest.json.etag")"

mysql_db "
INSERT INTO core_users (id,username,password_hash,display_name,status,account_type,auth_version,created_by,updated_by,deleted)
 VALUES (700,'viewer-mobile-${RUN_ID}','{noop}unused','Viewer 普通员工','ACTIVE','COMPANY',1,1,1,0);
INSERT INTO core_projects (id,code,name,industry_type,status,asset_status,deleted) VALUES
 (505,'ISOLATED-505','C塔真实 READY 隔离项目','BIM','ACTIVE','ACTIVE',0),
 (506,'ISOLATED-506','跨项目拒绝夹具','BIM','ACTIVE','ACTIVE',0);
INSERT INTO core_user_project_roles (user_id,project_id,role_id,grant_source,created_by,updated_by,deleted)
 SELECT 1,505,id,'MANUAL',1,1,0 FROM core_roles WHERE code='PROJECT_ADMIN';
INSERT INTO core_user_project_roles (user_id,project_id,role_id,grant_source,created_by,updated_by,deleted)
 SELECT 700,505,id,'MANUAL',1,1,0 FROM core_roles WHERE code='PROJECT_ADMIN';
INSERT INTO core_role_permissions (role_id,permission_id,data_scope,created_by,updated_by,deleted)
 SELECT role.id,permission.id,'PROJECT',1,1,0 FROM core_roles role JOIN core_permissions permission ON permission.code='BIM:VIEW_LIGHTWEIGHT:PROJECT' WHERE role.code='PROJECT_ADMIN'
 ON DUPLICATE KEY UPDATE data_scope='PROJECT',deleted=0;
INSERT INTO data_file_resources (id,asset_uuid,project_id,original_name,file_kind,mime_type,size_bytes,storage_uri,logical_path,storage_provider,storage_key,checksum,business_tag,source_type,last_verified_at,source_state,version_no,current_revision_id,process_status,review_status,confidence_level,processed_at,created_by,updated_by,deleted,delete_token)
 VALUES (18497,'738c38b2-58b2-11f1-aae9-1e851063bccc',505,'job1.ifc','MODEL','application/ifc',${SOURCE_SIZE},'isolated://job-1-source','job1.ifc','MINIO','isolated-source','${SOURCE_CHECKSUM}','BIM','USER_UPLOAD',UTC_TIMESTAMP(),'SOURCE_ACTIVE','V1',NULL,'PROCESSED','APPROVED','HIGH',UTC_TIMESTAMP(),1,1,0,0);
INSERT INTO data_file_revisions (id,project_id,file_id,revision_no,version_label,source_upload_session_id,original_name,mime_type,size_bytes,checksum,remark,status,uploaded_by,uploaded_at,processed_at)
 VALUES (73341,505,18497,1,'V1','isolated-job1-revision-${RUN_ID}','job1.ifc','application/ifc',${SOURCE_SIZE},'${SOURCE_CHECKSUM}','isolated real READY package','READY',1,UTC_TIMESTAMP(),UTC_TIMESTAMP());
UPDATE data_file_resources SET current_revision_id=73341 WHERE id=18497;
INSERT INTO data_storage_objects (id,provider,bucket,object_key,object_version,checksum,content_type,size_bytes,source_provider,source_uri_digest,source_path_digest,storage_state,migration_status,last_verified_at,created_by,updated_by,deleted,delete_token)
 VALUES (11463,'MINIO','${MINIO_BUCKET}','${OBJECT_PREFIX}/source.ifc','${SOURCE_PHYSICAL}','${SOURCE_CHECKSUM}','application/ifc',${SOURCE_SIZE},'ISOLATED','$(openssl rand -hex 32)','$(openssl rand -hex 32)','OBJECT_STORED','COMPLETED',UTC_TIMESTAMP(),1,1,0,0);
INSERT INTO data_file_object_versions (id,file_id,storage_object_id,version_no,active,storage_state,migration_status,checksum,content_type,size_bytes,last_verified_at,created_by,updated_by,deleted,delete_token)
 VALUES (11458,18497,11463,'V1',1,'OBJECT_STORED','COMPLETED','${SOURCE_CHECKSUM}','application/ifc',${SOURCE_SIZE},UTC_TIMESTAMP(),1,1,0,0);
INSERT INTO data_file_revision_objects (id,project_id,file_id,revision_id,object_version_id,binding_type,current_read,bound_at,retired_at,created_by)
 VALUES (61964,505,18497,73341,11458,'OBJECTIFIED_SOURCE',1,UTC_TIMESTAMP(),NULL,1);
INSERT INTO data_model_integrations (id,project_id,name,model_file_id,published_revision_id,version_no,status,component_count,published_at,published_by,created_by,updated_by,deleted,delete_token)
 VALUES (74,505,'Job 1 IFC 实际模型',18497,73341,'V1','PUBLISHED',5667,UTC_TIMESTAMP(),1,1,1,0,0);
INSERT INTO visualization_bim_lw_jobs (id,job_key,project_id,model_id,file_id,revision_id,source_revision_object_id,source_object_version_id,source_storage_object_id,source_physical_object_version_id,desired_profile,package_schema_version,desired_worker_build_id,desired_converter_version,desired_config_hash,target_generation,source_checksum,source_size_bytes,source_mime_type,status,row_version)
 VALUES (1,REPEAT('1',64),505,74,18497,73341,61964,11458,11463,'${SOURCE_PHYSICAL}','BIM_VIEW','bim-view-v2','isolated-worker','isolated-converter',REPEAT('2',64),1,'${SOURCE_CHECKSUM}',${SOURCE_SIZE},'application/ifc','READY',1);
INSERT INTO visualization_bim_lw_attempts (id,job_id,attempt_no,provider_id,worker_build_id,converter_version,provider_version,config_digest,status,lease_epoch,fencing_token,started_at,finished_at,failure_code,failure_message)
 VALUES
 (1,1,1,'IFCOPENSHELL','isolated-worker','isolated-converter','isolated',REPEAT('2',64),'RETRYABLE_FAILED',1,REPEAT('3',64),UTC_TIMESTAMP(),UTC_TIMESTAMP(),'ISOLATED_FIRST_ATTEMPT','isolated terminal attempt'),
 (2,1,2,'IFCOPENSHELL','isolated-worker','isolated-converter','isolated',REPEAT('2',64),'SUCCEEDED',2,REPEAT('4',64),UTC_TIMESTAMP(),UTC_TIMESTAMP(),NULL,NULL);
INSERT INTO data_storage_objects (id,provider,bucket,object_key,object_version,checksum,content_type,size_bytes,source_provider,source_uri_digest,source_path_digest,storage_state,migration_status,last_verified_at,created_by,updated_by,deleted,delete_token)
 VALUES (200009,'MINIO','${MINIO_BUCKET}','${OBJECT_PREFIX}/manifest.json','${MANIFEST_VERSION}','${MANIFEST_SHA}','application/json',${MANIFEST_SIZE},'BIM_LW','$(openssl rand -hex 32)','$(openssl rand -hex 32)','OBJECT_STORED','NOT_REQUIRED',UTC_TIMESTAMP(),1,1,0,0);
UPDATE data_storage_objects SET etag='${MANIFEST_ETAG}' WHERE id=200009;
INSERT INTO visualization_bim_lw_artifact_sets (id,job_id,attempt_id,project_id,model_id,file_id,revision_id,source_object_version_id,source_storage_object_id,source_physical_object_version_id,desired_profile,artifact_set_digest,manifest_storage_object_id,manifest_checksum,manifest_size_bytes,manifest_content_type,status,ready_at)
 VALUES (1,1,2,505,74,18497,73341,11458,11463,'${SOURCE_PHYSICAL}','BIM_VIEW','${ARTIFACT_SET_DIGEST}',200009,'${MANIFEST_SHA}',${MANIFEST_SIZE},'application/json','READY',UTC_TIMESTAMP());
"

declare -a SLOT_CODES=(FRAGMENTS_MODEL PROPERTIES RELATIONS COMPONENT_INDEX MODEL_METADATA QUALITY_REPORT THUMBNAIL_IMAGE PREVIEW_IMAGE)
declare -a SLOT_FILES=(model.frag properties.json relations.json component-index.json model-metadata.json quality-report.json thumbnail.png preview.png)
declare -a SLOT_TYPES=(application/vnd.zhuoyu.bim.fragments application/json application/json application/json application/json application/json image/png image/png)
for index in "${!SLOT_CODES[@]}"; do
  object_id=$((200001 + index))
  code="${SLOT_CODES[$index]}"
  name="${SLOT_FILES[$index]}"
  type="${SLOT_TYPES[$index]}"
  sha="$(file_sha "${name}")"
  size="$(file_size "${name}")"
  version="$(cat "${RUNTIME_DIR}/${name}.version")"
  etag="$(cat "${RUNTIME_DIR}/${name}.etag")"
  mysql_db "INSERT INTO data_storage_objects (id,provider,bucket,object_key,object_version,checksum,content_type,size_bytes,source_provider,source_uri_digest,source_path_digest,storage_state,migration_status,last_verified_at,created_by,updated_by,deleted,delete_token) VALUES (${object_id},'MINIO','${MINIO_BUCKET}','${OBJECT_PREFIX}/${name}','${version}','${sha}','${type}',${size},'BIM_LW','$(openssl rand -hex 32)','$(openssl rand -hex 32)','OBJECT_STORED','NOT_REQUIRED',UTC_TIMESTAMP(),1,1,0,0); UPDATE data_storage_objects SET etag='${etag}' WHERE id=${object_id}; INSERT INTO visualization_bim_lw_artifact_slots (artifact_set_id,slot_code,storage_object_id,checksum,size_bytes,content_type,verification_status,verified_at) VALUES (1,'${code}',${object_id},'${sha}',${size},'${type}','VERIFIED',UTC_TIMESTAMP());"
done

COMPONENT_INDEX_SHA="$(file_sha component-index.json)"
PROPERTIES_SHA="$(file_sha properties.json)"
RELATIONS_SHA="$(file_sha relations.json)"
mysql_db "INSERT INTO visualization_bim_lw_component_projection_headers (artifact_set_id,projection_version,artifact_set_digest,row_count,component_index_digest,properties_digest,relations_digest,status,completed_at) VALUES (1,'job1-real-v1','${ARTIFACT_SET_DIGEST}',5667,'${COMPONENT_INDEX_SHA}','${PROPERTIES_SHA}','${RELATIONS_SHA}','COMPLETE',UTC_TIMESTAMP());"

jq -r '.components[] | [(.localId|tostring),.sourceStableId,.ifcClass] | @tsv' \
  "${READY_PACKAGE}/component-index.json" \
  | awk -F '\t' 'BEGIN { print "START TRANSACTION;" } { gsub(/\047/,"\047\047",$2); gsub(/\047/,"\047\047",$3); printf "INSERT INTO visualization_bim_lw_component_projection_rows (artifact_set_id,project_id,model_id,file_id,component_local_id,source_system,source_stable_id,component_identity_id,mapping_status,component_name,component_category,component_type,floor_name) VALUES (1,505,74,18497,\047%s\047,\047IFC\047,\047%s\047,NULL,\047UNMAPPED\047,\047%s %s\047,\047%s\047,NULL,NULL);\n",$1,$2,$3,$1,$3 } END { print "COMMIT;" }' \
  | docker exec -i -e MYSQL_PWD="${DB_PASSWORD}" "${MYSQL_CONTAINER}" \
      mysql --default-character-set=utf8mb4 -u"${DB_USER}" "${DB_NAME}"

mysql_db "
INSERT INTO visualization_bim_lw_ready_pointers (id,project_id,model_id,file_id,revision_id,source_object_version_id,desired_profile,readiness_level,current_artifact_set_id,current_target_generation,previous_artifact_set_id,pointer_epoch,row_version,published_at)
 VALUES (1,505,74,18497,73341,11458,'BIM_VIEW','VISUAL',1,1,NULL,1,0,UTC_TIMESTAMP());
INSERT INTO mobile_device_sessions (user_id,user_auth_version,device_id,device_name,platform,system_info,access_token_hash,refresh_token_hash,access_expires_at,refresh_expires_at,current_project_id,status,rotation_counter,last_seen_at)
 VALUES (700,1,'bim-viewer-${RUN_ID}','isolated viewer','WECHAT_MINIAPP','isolated','${MOBILE_ACCESS_HASH}','${MOBILE_REFRESH_HASH}',DATE_ADD(UTC_TIMESTAMP(),INTERVAL 2 HOUR),DATE_ADD(UTC_TIMESTAMP(),INTERVAL 1 DAY),505,'ACTIVE',0,UTC_TIMESTAMP());
INSERT INTO collab_project_spaces (project_id,status,initialized_by) VALUES (505,'ACTIVE',1);
INSERT INTO collab_roles (project_id,code,name,description,role_type,status,created_by) VALUES (505,'PROJECT_OWNER','项目负责人','isolated viewer','SYSTEM','ACTIVE',1);
SET @collab_role=LAST_INSERT_ID();
INSERT INTO collab_role_permissions (project_id,role_id,module_code,action_code,data_scope,created_by) VALUES (505,@collab_role,'HOME','VIEW','PROJECT',1),(505,@collab_role,'BIM','VIEW','PROJECT',1);
INSERT INTO collab_project_members (public_id,project_id,user_id,member_type,status,auth_version,invited_by) VALUES (CONCAT('mbr_',LOWER(HEX(RANDOM_BYTES(16)))),505,1,'INTERNAL','ACTIVE',1,1);
SET @member=LAST_INSERT_ID();
INSERT INTO collab_member_roles (project_id,member_id,role_id,assigned_by) VALUES (505,@member,@collab_role,1);
"
[[ "$(mysql_db "SELECT CONCAT((SELECT COUNT(*) FROM visualization_bim_lw_artifact_slots WHERE artifact_set_id=1),':',(SELECT row_count FROM visualization_bim_lw_component_projection_headers WHERE artifact_set_id=1),':',(SELECT COUNT(*) FROM visualization_bim_lw_component_projection_rows WHERE artifact_set_id=1),':',(SELECT COUNT(*) FROM visualization_bim_lw_ready_pointers WHERE current_artifact_set_id=1));")" == "8:5667:5667:1" ]] || {
  fail "隔离 READY 台账不完整"; exit 1;
}
pass "隔离台账精确绑定 505/74/18497/73341/61964/11458，8+1 与 5667 构件完整"

CORE_LOGIN="${RUNTIME_DIR}/core-login.json"
CORE_LOGIN_STATUS="$(request POST /api/core/auth/login "${CORE_LOGIN}" -H 'Content-Type: application/json' -d '{"username":"admin","password":"123456"}')"
if [[ "${CORE_LOGIN_STATUS}" != "200" ]]; then
  printf 'DataHub login diagnostic: status=%s code=%s account=%s\n' \
    "${CORE_LOGIN_STATUS}" \
    "$(jq -r '.code // "unknown"' "${CORE_LOGIN}" 2>/dev/null || printf unknown)" \
    "$(mysql_db "SELECT CONCAT(username,':',status,':',deleted,':',password_hash='{noop}123456') FROM core_users WHERE id=1;")" >&2
  tail -80 "${RUNTIME_DIR}/candidate.log" >&2 || true
  fail "DataHub 登录失败"
  exit 1
fi
CORE_TOKEN="$(jq -er '.data.accessToken' "${CORE_LOGIN}")"

READY_JSON="${RUNTIME_DIR}/ready.json"
[[ "$(request GET /api/data-steward/projects/505/bim-lw/ready-models "${READY_JSON}" -H "Authorization: Bearer ${CORE_TOKEN}")" == "200" ]] \
  && [[ "$(jq -r '.data.items|length' "${READY_JSON}")" == "1" ]] || { fail "DataHub READY 列表失败"; exit 1; }
pass "DataHub 只显示 V2 READY 模型，不依赖 legacy visualization job"

exercise_surface() {
  local surface="$1" root="$2" auth_mode="$3" auth_value="$4" csrf_value="${5:-}"
  local -a auth_args
  if [[ "${auth_mode}" == "header" ]]; then
    auth_args=(-H "${auth_value}")
  else
    auth_args=(-b "${auth_value}" -H "Origin: ${BASE_URL}" -H "X-CSRF-Token: ${csrf_value}")
  fi
  local launch="${RUNTIME_DIR}/${surface}-launch.json"
  local exchange="${RUNTIME_DIR}/${surface}-exchange.json"
  local catalog="${RUNTIME_DIR}/${surface}-catalog.json"
  local components="${RUNTIME_DIR}/${surface}-components.json"
  local status
  status="$(request POST "${root}/models/74/revisions/73341/viewer-launches" "${launch}" "${auth_args[@]}" -H 'Content-Type: application/json' -d '{}')"
  [[ "${status}" == "200" ]] || return 1
  local launch_code
  launch_code="$(jq -er '.data.launchCode' "${launch}")"
  status="$(request POST "${root}/viewer-launches:exchange" "${exchange}" "${auth_args[@]}" -H 'Content-Type: application/json' -d "{\"launchCode\":\"${launch_code}\"}")"
  [[ "${status}" == "200" ]] || return 1
  local session
  session="$(jq -er '.data.sessionHandle' "${exchange}")"
  status="$(request GET "${root}/viewer-session/artifacts" "${catalog}" -H "X-Zhuoyu-BIM-Viewer-Session: ${session}")"
  [[ "${status}" == "200" ]] && [[ "$(jq -r '.data.artifacts|length' "${catalog}")" == "9" ]] || return 1
  status="$(request GET "${root}/viewer-session/components?pageSize=100" "${components}" -H "X-Zhuoyu-BIM-Viewer-Session: ${session}")"
  [[ "${status}" == "200" ]] && [[ "$(jq -r '.data.total' "${components}")" == "5667" ]] || return 1
  local fragment
  fragment="$(jq -er '.data.artifacts[] | select(.artifactCode=="FRAGMENTS_MODEL") | .artifactHandle' "${catalog}")"
  local headers="${RUNTIME_DIR}/${surface}-range.headers" body="${RUNTIME_DIR}/${surface}-range.bin"
  status="$(curl -sS --connect-timeout 2 --max-time 60 -D "${headers}" -o "${body}" -w '%{http_code}' -H "X-Zhuoyu-BIM-Viewer-Session: ${session}" -H 'Range: bytes=0-1023' "${BASE_URL}${root}/viewer-session/artifacts/${fragment}/content")"
  if [[ "${status}" != "206" ]] \
    || ! dd if="${READY_PACKAGE}/model.frag" bs=1024 count=1 2>/dev/null | cmp - "${body}" >/dev/null; then
    printf 'Range diagnostic: surface=%s status=%s bytes=%s\n' \
      "${surface}" "${status}" "$(wc -c <"${body}" | tr -d ' ')" >&2
    sed -n '1,20p' "${headers}" >&2
    return 1
  fi
  grep -Eiq '^Content-Range: bytes 0-1023/4656835' "${headers}" || return 1
  printf '%s\t%s\t%s\n' "${session}" "${fragment}" "${root}" >"${RUNTIME_DIR}/${surface}-session.tsv"
}

exercise_surface datahub /api/data-steward/projects/505/bim-lw header "Authorization: Bearer ${CORE_TOKEN}" || { fail "DataHub Viewer 会话/Range 失败"; exit 1; }
pass "DataHub launch→session→9 产物→5667 构件→MinIO Range 206"

COLLAB_COOKIE="${RUNTIME_DIR}/collab.cookies"
COLLAB_LOGIN="${RUNTIME_DIR}/collab-login.json"
COLLAB_STATUS="$(curl -sS --connect-timeout 2 --max-time 30 -c "${COLLAB_COOKIE}" -o "${COLLAB_LOGIN}" -w '%{http_code}' -H 'Content-Type: application/json' -H "Origin: ${BASE_URL}" -d '{"loginName":"admin","password":"123456"}' "${BASE_URL}/api/collaboration/auth/password-login")" || COLLAB_STATUS="curl-failed"
[[ "${COLLAB_STATUS}" == "200" ]] || { fail "Collab 登录失败"; exit 1; }
CSRF="$(jq -er '.data.csrfToken' "${COLLAB_LOGIN}")"
COLLAB_ENTER="${RUNTIME_DIR}/collab-enter.json"
COLLAB_ENTER_STATUS="$(curl -sS --connect-timeout 2 --max-time 30 -b "${COLLAB_COOKIE}" -o "${COLLAB_ENTER}" -w '%{http_code}' -X POST -H "Origin: ${BASE_URL}" -H "X-CSRF-Token: ${CSRF}" "${BASE_URL}/api/collaboration/projects/505:enter")" || COLLAB_ENTER_STATUS="curl-failed"
[[ "${COLLAB_ENTER_STATUS}" == "200" ]] || { fail "Collab 项目进入失败 status=${COLLAB_ENTER_STATUS}"; exit 1; }
exercise_surface collaboration /api/collaboration/projects/505/bim-lw cookie "${COLLAB_COOKIE}" "${CSRF}" || { fail "Collab Viewer 会话/Range 失败"; exit 1; }
pass "Collab 使用 HttpOnly Cookie/CSRF 与服务端绑定工作区签发，同一 V2 READY Range 206"

exercise_surface mobile /api/mobile/v1/projects/505/bim-lw header "Authorization: Bearer ${MOBILE_ACCESS_TOKEN}" || { fail "移动 Viewer 会话/Range 失败"; exit 1; }
pass "移动会话独立签发，同一 V2 READY Range 206"

if [[ "${BIM_LW_BROWSER_GATE:-false}" == "true" ]]; then
  VITE_PORT="${BIM_LW_VIEWER_VITE_PORT:-15174}"
  PARENT_PORT="${BIM_LW_VIEWER_PARENT_PORT:-15173}"
  [[ -z "$(listener_pid "${VITE_PORT}")" ]] || { fail "Viewer Vite 端口 ${VITE_PORT} 已被占用"; exit 1; }
  [[ -z "$(listener_pid "${PARENT_PORT}")" ]] || { fail "Viewer 父页面端口 ${PARENT_PORT} 已被占用"; exit 1; }
  BROWSER_NODE="${BIM_LW_BROWSER_NODE:-$(command -v node || true)}"
  BROWSER_NODE_PATH="${BIM_LW_BROWSER_NODE_PATH:-}"
  VITE_JS="${ROOT_DIR}/collaboration-frontend/node_modules/vite/bin/vite.js"
  [[ -f "${VITE_JS}" && -x "${BROWSER_NODE}" && -n "${BROWSER_NODE_PATH}" ]] \
    || { fail "Playwright/Vite 验收运行时未配置"; exit 1; }
  VITE_DATAHUB_BASE_URL="${BASE_URL}" \
  VITE_COLLABORATION_BASE_URL="${BASE_URL}" \
  VITE_MOBILE_API_BASE_URL="${BASE_URL}" \
  VITE_API_PROXY_TARGET="${BASE_URL}" \
  VITE_COLLABORATION_ORIGIN="http://127.0.0.1:${VITE_PORT}" \
  VITE_BIM_VIEWER_PARENT_ORIGINS="http://127.0.0.1:${PARENT_PORT}" \
  VITE_CORS=true \
    "${BROWSER_NODE}" "${VITE_JS}" "${ROOT_DIR}/collaboration-frontend" --force \
      --host 127.0.0.1 --port "${VITE_PORT}" --strictPort --cors \
      >"${RUNTIME_DIR}/viewer-vite.log" 2>&1 &
  VITE_PID=$!
  for _ in {1..90}; do
    curl -fsS --max-time 2 "http://127.0.0.1:${VITE_PORT}/bim-viewer.html" >/dev/null 2>&1 && break
    kill -0 "${VITE_PID}" 2>/dev/null || { tail -80 "${RUNTIME_DIR}/viewer-vite.log"; fail "Viewer Vite 未启动"; exit 1; }
    sleep 1
  done
  [[ -n "$(listener_pid "${VITE_PORT}")" ]] \
    || { fail "Viewer Vite 未监听验收端口"; exit 1; }

  cat >"${RUNTIME_DIR}/bim-viewer-gate-host.html" <<EOF
<!doctype html><html><head><meta charset="utf-8"><style>
html,body,iframe{border:0;height:100%;margin:0;padding:0;width:100%;overflow:hidden}
</style></head><body>
<iframe id="viewer" src="http://127.0.0.1:${VITE_PORT}/bim-viewer.html"
  title="BIM Viewer isolated gate" sandbox="allow-scripts allow-same-origin"></iframe>
</body></html>
EOF
  python3 -m http.server "${PARENT_PORT}" --bind 127.0.0.1 \
    --directory "${RUNTIME_DIR}" >"${RUNTIME_DIR}/viewer-parent.log" 2>&1 &
  PARENT_HTTP_PID=$!
  for _ in {1..60}; do
    curl -fsS --max-time 2 "http://127.0.0.1:${PARENT_PORT}/bim-viewer-gate-host.html" >/dev/null 2>&1 && break
    kill -0 "${PARENT_HTTP_PID}" 2>/dev/null \
      || { fail "Viewer 父页面未启动"; exit 1; }
    sleep 0.25
  done

  viewer_bootstrap() {
    local surface="$1"
    local session fragment component_index relations
    session="$(cut -f1 "${RUNTIME_DIR}/${surface}-session.tsv")"
    fragment="$(jq -er '.data.artifacts[] | select(.artifactCode=="FRAGMENTS_MODEL") | .artifactHandle' "${RUNTIME_DIR}/${surface}-catalog.json")"
    component_index="$(jq -er '.data.artifacts[] | select(.artifactCode=="COMPONENT_INDEX") | .artifactHandle' "${RUNTIME_DIR}/${surface}-catalog.json")"
    relations="$(jq -er '.data.artifacts[] | select(.artifactCode=="RELATIONS") | .artifactHandle' "${RUNTIME_DIR}/${surface}-catalog.json")"
    jq -nc \
      --arg surface "${surface}" \
      --arg session "${session}" \
      --arg fragment "${fragment}" \
      --arg componentIndex "${component_index}" \
      --arg relations "${relations}" \
      '{surface:$surface,projectId:"505",modelId:"74",revisionId:"73341",session:$session,fragment:$fragment,componentIndex:$componentIndex,relations:$relations}'
  }

  BROWSER_EVIDENCE_DIR="${BIM_LW_VIEWER_EVIDENCE_DIR:-${HOME}/.zhuoyu-delivery/acceptance/bim-lw-v2-viewer-${RUN_ID}}"
  BROWSER_CASES="$(jq -nc \
    --arg viewer "http://127.0.0.1:${VITE_PORT}/bim-viewer.html" \
    --arg host "http://127.0.0.1:${PARENT_PORT}/bim-viewer-gate-host.html" \
    --argjson datahub "$(viewer_bootstrap datahub)" \
    --argjson collaboration "$(viewer_bootstrap collaboration)" \
    --argjson mobile "$(viewer_bootstrap mobile)" \
    '[
      {name:"datahub-desktop",url:$viewer,hostUrl:$host,bootstrap:$datahub,viewport:{width:1440,height:900}},
      {name:"collab-desktop",url:$viewer,hostUrl:$host,bootstrap:$collaboration,viewport:{width:1365,height:768}},
      {name:"mobile-narrow",url:$viewer,hostUrl:$host,bootstrap:$mobile,viewport:{width:390,height:844}}
    ]')"
  NODE_PATH="${BROWSER_NODE_PATH}" \
  BIM_LW_VIEWER_CASES="${BROWSER_CASES}" \
  BIM_LW_VIEWER_EVIDENCE_DIR="${BROWSER_EVIDENCE_DIR}" \
    "${BROWSER_NODE}" "${ROOT_DIR}/scripts/dev/check-bim-lw-v2-viewer-browser.cjs"
  pass "DataHub/Collab/移动端真实 Viewer 桌面与窄屏画布、像素及滚轮缩放门禁通过"
  printf 'Viewer browser evidence: %s\n' "${BROWSER_EVIDENCE_DIR}"
fi

DATAHUB_SESSION="$(cut -f1 "${RUNTIME_DIR}/datahub-session.tsv")"
DATAHUB_FRAGMENT="$(cut -f2 "${RUNTIME_DIR}/datahub-session.tsv")"
STATUS="$(request GET "/api/data-steward/projects/506/bim-lw/viewer-session/artifacts" "${RUNTIME_DIR}/cross.json" -H "X-Zhuoyu-BIM-Viewer-Session: ${DATAHUB_SESSION}")"
[[ "${STATUS}" =~ ^(401|403|404)$ ]] || { fail "跨项目短会话未关闭失败"; exit 1; }
STATUS="$(curl -sS --connect-timeout 2 --max-time 30 -o "${RUNTIME_DIR}/range-invalid.json" -w '%{http_code}' -H "X-Zhuoyu-BIM-Viewer-Session: ${DATAHUB_SESSION}" -H 'Range: bytes=999999999-' "${BASE_URL}/api/data-steward/projects/505/bim-lw/viewer-session/artifacts/${DATAHUB_FRAGMENT}/content")"
[[ "${STATUS}" == "416" ]] || { fail "越界 Range 未返回 416"; exit 1; }
pass "跨项目与越界 Range 均关闭失败"

LAUNCH_REPLAY="${RUNTIME_DIR}/replay-launch.json"
request POST /api/data-steward/projects/505/bim-lw/models/74/revisions/73341/viewer-launches "${LAUNCH_REPLAY}" -H "Authorization: Bearer ${CORE_TOKEN}" -H 'Content-Type: application/json' -d '{}' >/dev/null
REPLAY_CODE="$(jq -er '.data.launchCode' "${LAUNCH_REPLAY}")"
request POST /api/data-steward/projects/505/bim-lw/viewer-launches:exchange "${RUNTIME_DIR}/replay-first.json" -H "Authorization: Bearer ${CORE_TOKEN}" -H 'Content-Type: application/json' -d "{\"launchCode\":\"${REPLAY_CODE}\"}" >/dev/null
[[ "$(request POST /api/data-steward/projects/505/bim-lw/viewer-launches:exchange "${RUNTIME_DIR}/replay-second.json" -H "Authorization: Bearer ${CORE_TOKEN}" -H 'Content-Type: application/json' -d "{\"launchCode\":\"${REPLAY_CODE}\"}")" =~ ^(401|403|409)$ ]] || { fail "launch replay 未拒绝"; exit 1; }
pass "一次性 launch code 重放被拒绝"

mysql_db "UPDATE visualization_bim_lw_ready_pointers SET pointer_epoch=pointer_epoch+1,row_version=row_version+1 WHERE id=1;"
[[ "$(request GET /api/data-steward/projects/505/bim-lw/viewer-session/artifacts "${RUNTIME_DIR}/changed.json" -H "X-Zhuoyu-BIM-Viewer-Session: ${DATAHUB_SESSION}")" == "409" ]] || { fail "READY 指针变化未使旧会话失效"; exit 1; }
mysql_db "UPDATE visualization_bim_lw_ready_pointers SET pointer_epoch=1,row_version=row_version+1 WHERE id=1; UPDATE core_user_project_roles SET deleted=1 WHERE user_id=700 AND project_id=505;"
MOBILE_SESSION="$(cut -f1 "${RUNTIME_DIR}/mobile-session.tsv")"
[[ "$(request GET /api/mobile/v1/projects/505/bim-lw/viewer-session/artifacts "${RUNTIME_DIR}/revoked.json" -H "X-Zhuoyu-BIM-Viewer-Session: ${MOBILE_SESSION}")" =~ ^(403|404)$ ]] || { fail "项目撤权后旧短会话仍可读取"; exit 1; }
pass "READY 版本变化与项目撤权会立即使旧会话失效"

if rg -n -i '"(bucket|objectKey|storageUri|secretId|secretKey|password)"|minio://|nas://' \
  "${RUNTIME_DIR}"/*.json >/dev/null; then
  fail "公开 DTO 泄露底层定位或秘密"
  exit 1
fi
pass "三端 DTO 未泄露 bucket、object key、NAS/MinIO 定位或凭据"

FORMAL_PID_AFTER="$(listener_pid 8080)"
FORMAL_HEALTH_AFTER="$(curl -fsS --max-time 5 http://127.0.0.1:8080/actuator/health | jq -r '.status')"
FORMAL_COMMAND_AFTER="$(ps -ww -p "${FORMAL_PID_AFTER}" -o command= | shasum -a 256 | awk '{print $1}')"
[[ "${FORMAL_PID_BEFORE}:${FORMAL_HEALTH_BEFORE}:${FORMAL_COMMAND_BEFORE}" == "${FORMAL_PID_AFTER}:${FORMAL_HEALTH_AFTER}:${FORMAL_COMMAND_AFTER}" ]] || { fail "正式 8080 指纹发生变化"; exit 1; }
pass "正式 8080 PID/JAR/health 前后不变"

printf '\nBIM-LW V2 Viewer bridge isolated result: PASS=%s FAIL=%s\n' "${PASS}" "${FAIL}"
[[ "${FAIL}" == "0" ]]
