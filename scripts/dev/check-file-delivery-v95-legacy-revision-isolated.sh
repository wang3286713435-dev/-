#!/usr/bin/env bash
# V95: prove historical OBJECT_STORED files receive one immutable revision and
# become consumable through the shared DataHub/Collab/mobile delivery service.
set -euo pipefail

umask 077

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
APP_JAR="${APP_JAR:-${ROOT_DIR}/backend/delivery-app/target/delivery-app-1.0.0-SNAPSHOT.jar}"
CANDIDATE_PORT=18184
BASE_URL="http://127.0.0.1:${CANDIDATE_PORT}"
FORMAL_DB_CONTAINER="${FORMAL_DB_CONTAINER:-delivery-mysql}"
FORMAL_DB="${FORMAL_DB:-delivery_platform}"
MYSQL84_CONTAINER="${FILE_DELIVERY_V95_MYSQL84_CONTAINER:-zhuoyu-file-delivery-v94-20260812}"
MYSQL84_PORT="${FILE_DELIVERY_V95_MYSQL84_PORT:-33394}"
PROJECT_ID=505
CROSS_PROJECT_ID=506
SMALL_ASSET_UUID='ff8fe697-3838-40d0-a735-d60763e1bd81'
LARGE_ASSET_UUID='738dab70-58b2-11f1-aae9-1e851063bccc'
PERF_ONE_MIB_ASSET_UUID='735f4bb8-58b2-11f1-aae9-1e851063bccc'
PERF_TEN_MIB_ASSET_UUID='c8ead8ab-2d6c-4150-98a9-459862fbd964'
PERF_HUNDRED_MIB_ASSET_UUID='020d1785-cd96-4a00-8ad7-7f474dc0ffaa'
PERF_MODEL_ASSET_UUID='d85e3fba-130b-4fbd-bbd5-d23efe0aadb4'
SAMPLE_UUIDS_SQL="'${SMALL_ASSET_UUID}','${LARGE_ASSET_UUID}',\
'${PERF_ONE_MIB_ASSET_UUID}','${PERF_TEN_MIB_ASSET_UUID}',\
'${PERF_HUNDRED_MIB_ASSET_UUID}','${PERF_MODEL_ASSET_UUID}'"
COS_SOURCE_CONFIG="${FILE_DELIVERY_COS_CONFIG:-${HOME}/.zhuoyu-delivery/file-delivery-cos.properties}"
MINIO_SOURCE_CONFIG="${FILE_DELIVERY_MINIO_CONFIG:-${HOME}/.zhuoyu-delivery/application-nas-minio.properties}"
COS_BASE_PREFIX=''
CANDIDATE_COS_PREFIX=''
RUN_ID="v95-legacy-$(date +%Y%m%d%H%M%S)-$$-$RANDOM"
SHORT_ID="$(printf '%s' "${RUN_ID}" | shasum -a 256 | cut -c1-12)"
DB_NAME="file_delivery_v95_e2e_${SHORT_ID}"
DB_USER="fdv95_${SHORT_ID}"
DB_PASSWORD="$(openssl rand -hex 24)"
TEST_USERNAME="fdv95.${SHORT_ID}"
TEST_PASSWORD="$(openssl rand -hex 20)"
JWT_SECRET="$(openssl rand -hex 48)"
ACCESS_TOKEN="fdv95-mobile-${SHORT_ID}-$(openssl rand -hex 24)"
REFRESH_TOKEN="fdv95-refresh-${SHORT_ID}-$(openssl rand -hex 24)"
RUNTIME_DIR="$(mktemp -d /private/tmp/file-delivery-v95-e2e.XXXXXX)"
EVIDENCE_DIR="${HOME}/.zhuoyu-delivery/acceptance/file-delivery-v124-${RUN_ID}"
PERFORMANCE_REPORT="${EVIDENCE_DIR}/performance.tsv"
FORMAL_ROOT_PASSWORD=''
MYSQL84_ROOT_PASSWORD=''
CANDIDATE_PID=''
FORMAL_PID=''
FORMAL_JAR=''
FORMAL_JAR_SHA=''
FORMAL_FLYWAY=''
FORMAL_SOURCE_STATE=''
FORMAL_ROOT_DIRECTORY_ID=''
PASS=0
FAIL=0

mkdir -p "${EVIDENCE_DIR}"
chmod 700 "${EVIDENCE_DIR}"
printf 'sample\tsize_bytes\tdirect_ttfb_s\tdirect_total_s\tdirect_bytes_per_s\tcos_prepare_s\tcos_ttfb_s\tcos_total_s\tcos_bytes_per_s\tpeak_cpu_pct\tpeak_rss_kib\n' \
  >"${PERFORMANCE_REPORT}"
chmod 600 "${PERFORMANCE_REPORT}"

pass() { PASS=$((PASS + 1)); printf '  [PASS] %s\n' "$1"; }
fail() { FAIL=$((FAIL + 1)); printf '  [FAIL] %s\n' "$1" >&2; }
die() { fail "$1"; exit 1; }

listener_pid() {
  lsof -nP -tiTCP:"$1" -sTCP:LISTEN 2>/dev/null | head -1 || true
}

process_jar() {
  PID_VALUE="$1" python3 - <<'PY'
import os, shlex, subprocess
parts = shlex.split(subprocess.check_output(
    ["ps", "-p", os.environ["PID_VALUE"], "-o", "command="], text=True
).strip())
print(parts[parts.index("-jar") + 1])
PY
}

mysql84_root() {
  docker exec -e MYSQL_PWD="${MYSQL84_ROOT_PASSWORD}" "${MYSQL84_CONTAINER}" \
    mysql --default-character-set=utf8mb4 -uroot -N -B -e "$1"
}

mysql84_db() {
  docker exec -e MYSQL_PWD="${DB_PASSWORD}" "${MYSQL84_CONTAINER}" \
    mysql --default-character-set=utf8mb4 -u"${DB_USER}" -N -B "${DB_NAME}" -e "$1"
}

formal_db() {
  docker exec -e MYSQL_PWD="${FORMAL_ROOT_PASSWORD}" "${FORMAL_DB_CONTAINER}" \
    mysql --default-character-set=utf8mb4 -uroot -N -B "${FORMAL_DB}" -e "$1"
}

json_value() {
  BODY_FILE="$1" EXPR="$2" python3 - <<'PY'
import json, os
payload = json.load(open(os.environ["BODY_FILE"], encoding="utf-8"))
scope = {"__builtins__": {}, "payload": payload, "data": payload.get("data"),
         "len": len, "set": set, "sorted": sorted, "str": str, "any": any,
         "bool": bool}
value = eval(os.environ["EXPR"], scope, scope)
if value is None: print("")
elif isinstance(value, bool): print("true" if value else "false")
else: print(value)
PY
}

token_digest() {
  RAW_TOKEN="$1" python3 - <<'PY'
import base64, hashlib, os
print(base64.urlsafe_b64encode(
    hashlib.sha256(os.environ["RAW_TOKEN"].encode()).digest()
).rstrip(b"=").decode())
PY
}

request() {
  local method="$1" path="$2" output="$3"; shift 3
  curl -sS --connect-timeout 3 --max-time 60 -o "${output}" -w '%{http_code}' \
    -X "${method}" "${BASE_URL}${path}" "$@"
}

assert_ok() {
  local label="$1" file="$2"
  if [[ "$(json_value "${file}" "payload.get('code') == 'OK' and bool(payload.get('traceId'))")" == true ]]; then
    pass "${label}"
  else
    fail "${label}"
  fi
}

assert_safe_json() {
  local label="$1" file="$2"
  if FILE_VALUE="${file}" python3 - <<'PY'
import json, os
value = json.dumps(json.load(open(os.environ["FILE_VALUE"], encoding="utf-8")), ensure_ascii=False).lower()
blocked = ("object_key", '"bucket"', "storage_uri", "nas://", "smb://", "/volumes/",
           "secret-id", "secret-key", "access-key", '"sql"')
assert not any(item in value for item in blocked)
PY
  then pass "${label}"; else fail "${label}"; fi
}

start_process_monitor() {
  local output="$1"
  (
    while [[ -n "${CANDIDATE_PID}" ]] && kill -0 "${CANDIDATE_PID}" >/dev/null 2>&1; do
      ps -p "${CANDIDATE_PID}" -o '%cpu=,rss=' 2>/dev/null || true
      sleep 0.25
    done
  ) >"${output}" &
  printf '%s\n' "$!"
}

stop_process_monitor() {
  local monitor_pid="$1" output="$2"
  kill "${monitor_pid}" >/dev/null 2>&1 || true
  wait "${monitor_pid}" 2>/dev/null || true
  awk '
    BEGIN { cpu=0; rss=0 }
    NF >= 2 { if ($1+0 > cpu) cpu=$1+0; if ($2+0 > rss) rss=$2+0 }
    END { printf "%.1f\t%d", cpu, rss }
  ' "${output}"
}

now_millis() {
  python3 - <<'PY'
import time
print(time.time_ns() // 1_000_000)
PY
}

stop_candidate() {
  local pid="${CANDIDATE_PID:-}"
  if [[ "${pid}" =~ ^[1-9][0-9]*$ ]] && kill -0 "${pid}" >/dev/null 2>&1; then
    kill "${pid}" >/dev/null 2>&1 || true
    for _ in {1..60}; do
      kill -0 "${pid}" >/dev/null 2>&1 || break
      sleep 0.25
    done
    kill -9 "${pid}" >/dev/null 2>&1 || true
  fi
  CANDIDATE_PID=''
}

cleanup_cos() {
  [[ -n "${MYSQL84_ROOT_PASSWORD}" ]] || return 0
  [[ "$(mysql84_root "SELECT COUNT(*) FROM information_schema.schemata WHERE schema_name='${DB_NAME}';" 2>/dev/null || true)" == 1 ]] || return 0
  mysql84_root "SELECT provider_object_ref, COALESCE((SELECT provider_upload_id FROM ${DB_NAME}.data_file_delivery_cache_attempts a WHERE a.cache_entry_id=e.id AND a.deleted=0 ORDER BY a.id DESC LIMIT 1), '') FROM ${DB_NAME}.data_file_delivery_cache_entries e WHERE e.provider_object_ref LIKE '${CANDIDATE_COS_PREFIX}/%' AND e.deleted=0;" \
    >"${RUNTIME_DIR}/cos-cleanup.tsv" 2>/dev/null || true
  chmod 600 "${RUNTIME_DIR}/cos-cleanup.tsv"
  if [[ -s "${RUNTIME_DIR}/cos-cleanup.tsv" ]]; then
    if ! FILE_DELIVERY_COS_TEST_CONFIG="${RUNTIME_DIR}/candidate.properties" \
      FILE_DELIVERY_COS_CLEANUP_REFS="${RUNTIME_DIR}/cos-cleanup.tsv" \
        "${ROOT_DIR}/backend/mvnw" -q -f "${ROOT_DIR}/backend/pom.xml" \
        -pl delivery-data-steward -am \
        -Dtest=TencentCosCacheGatewayCleanupIntegrationTest \
        -Dsurefire.failIfNoSpecifiedTests=false test \
        >"${RUNTIME_DIR}/cos-cleanup.log" 2>&1; then
      tail -n 80 "${RUNTIME_DIR}/cos-cleanup.log" >&2
      return 1
    fi
  fi
}

diagnose_preparation_failure() {
  local preparation_id="$1"
  mysql84_db "
    SELECT CONCAT(
      'cache=', cache.state,
      ',cacheCode=', COALESCE(cache.failure_code, 'NONE'),
      ',attempt=', attempt.state,
      ',attemptCode=', COALESCE(attempt.failure_code, 'NONE'),
      ',retry=', attempt.retry_count,
      ',multipart=', IF(attempt.provider_upload_id IS NULL, 'NO', 'YES'),
      ',parts=', (SELECT COUNT(*) FROM data_file_delivery_cache_parts part
                   WHERE part.attempt_id=attempt.id AND part.deleted=0)
    )
    FROM data_file_delivery_cache_entries cache
    JOIN data_file_delivery_cache_attempts attempt
      ON attempt.cache_entry_id=cache.id AND attempt.deleted=0
    WHERE cache.cache_uuid='${preparation_id}' AND cache.deleted=0
    ORDER BY attempt.id DESC LIMIT 1;
  " 2>/dev/null || printf 'diagnostic-unavailable\n'
}

cleanup() {
  local exit_code=$?
  trap - EXIT
  stop_candidate
  cleanup_cos || { fail 'run-id COS 精确清理失败'; exit_code=1; }
  if [[ -n "${MYSQL84_ROOT_PASSWORD}" ]]; then
    mysql84_root "DROP DATABASE IF EXISTS \`${DB_NAME}\`; DROP USER IF EXISTS '${DB_USER}'@'%';" >/dev/null 2>&1 || true
  fi
  rm -rf "${RUNTIME_DIR}"

  local current_pid current_jar current_sha current_flyway current_source
  current_pid="$(listener_pid 8080)"
  current_jar="$(process_jar "${current_pid}" 2>/dev/null || true)"
  current_sha=''
  [[ -f "${current_jar}" ]] && current_sha="$(shasum -a 256 "${current_jar}" | awk '{print $1}')"
  current_flyway="$(formal_db "SELECT CONCAT(MAX(CAST(version AS UNSIGNED)), ':', SUM(success=0)) FROM flyway_schema_history WHERE version IS NOT NULL;" 2>/dev/null || true)"
  current_source="$(formal_db "SELECT GROUP_CONCAT(CONCAT(asset_uuid, ':', COALESCE(current_revision_id, 'NULL'), ':', (SELECT COUNT(*) FROM data_file_revisions r WHERE r.file_id=f.id)) ORDER BY asset_uuid SEPARATOR '|') FROM data_file_resources f WHERE project_id=${PROJECT_ID} AND asset_uuid IN (${SAMPLE_UUIDS_SQL});" 2>/dev/null || true)"
  if [[ "${current_pid}" == "${FORMAL_PID}" && "${current_jar}" == "${FORMAL_JAR}" \
    && "${current_sha}" == "${FORMAL_JAR_SHA}" && "${current_flyway}" == "${FORMAL_FLYWAY}" \
    && "${current_source}" == "${FORMAL_SOURCE_STATE}" ]]; then
    pass '正式 8080/JAR/Flyway 与六个样本 revision 台账前后不变'
  else
    fail '正式环境只读指纹发生变化'
    exit_code=1
  fi
  [[ -z "$(listener_pid 18184)" ]] || { fail '18184 未释放'; exit_code=1; }
  [[ "$(mysql84_root "SELECT COUNT(*) FROM information_schema.schemata WHERE schema_name='${DB_NAME}';" 2>/dev/null || true)" == 0 ]] \
    || { fail '隔离数据库未清理'; exit_code=1; }
  printf '\nFILE-DELIVERY-V95 isolated result: PASS=%s FAIL=%s\n' "${PASS}" "${FAIL}"
  [[ "${FAIL}" == 0 ]] || exit_code=1
  exit "${exit_code}"
}

wait_for_health() {
  for _ in {1..240}; do
    if [[ -n "${CANDIDATE_PID}" ]] && ! kill -0 "${CANDIDATE_PID}" >/dev/null 2>&1; then return 1; fi
    local listener
    listener="$(listener_pid 18184)"
    if [[ -n "${listener}" ]] && curl -fsS --connect-timeout 2 --max-time 5 \
      "${BASE_URL}/actuator/health" | grep -q '"status":"UP"'; then
      CANDIDATE_PID="${listener}"
      return 0
    fi
    sleep 0.5
  done
  return 1
}

write_properties() {
  {
    printf 'server.port=%s\n' "${CANDIDATE_PORT}"
    printf 'spring.datasource.url=jdbc:mysql://127.0.0.1:%s/%s?useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=UTC&characterEncoding=utf8\n' "${MYSQL84_PORT}" "${DB_NAME}"
    printf 'spring.datasource.username=%s\n' "${DB_USER}"
    printf 'spring.datasource.password=%s\n' "${DB_PASSWORD}"
    printf 'delivery.security.jwt.secret=%s\n' "${JWT_SECRET}"
    grep '^delivery\.storage\.minio\.' "${MINIO_SOURCE_CONFIG}"
    grep '^delivery\.file-delivery\.' "${COS_SOURCE_CONFIG}"
    printf 'delivery.file-delivery.enabled=true\n'
    printf 'delivery.file-delivery.worker-enabled=true\n'
    printf 'delivery.file-delivery.cos.enabled=true\n'
    printf 'delivery.file-delivery.cos.prefix=%s\n' "${CANDIDATE_COS_PREFIX}"
    printf 'delivery.mobile.enabled=true\n'
    printf 'delivery.mobile.development-password-login.enabled=false\n'
    printf 'delivery.mobile.upload.enabled=false\n'
    printf 'delivery.asset.job-worker.enabled=false\n'
    printf 'delivery.storage.objectification.queue-worker.enabled=false\n'
    printf 'delivery.storage.objectification.integrity-worker.enabled=false\n'
    printf 'delivery.asset.nas-scan-patrol.enabled=false\n'
    printf 'delivery.bim-lw.activation.worker=false\n'
    printf 'delivery.bim-lw.activation.retry=false\n'
    printf 'delivery.collaboration.messaging.notifications.worker-enabled=false\n'
    printf 'delivery.collaboration.viewer-enabled=false\n'
    printf 'delivery.collaboration.business-writes-enabled=false\n'
    printf 'delivery.collaboration.public-base-url=https://collab-isolated.invalid\n'
    printf 'delivery.cors.allowed-origins=https://collab-isolated.invalid\n'
  } >"${RUNTIME_DIR}/candidate.properties"
  chmod 600 "${RUNTIME_DIR}/candidate.properties"
}

start_candidate() {
  java -Djava.io.tmpdir="${RUNTIME_DIR}" -Dfile.delivery.v95.run-id="${RUN_ID}" \
    -jar "${APP_JAR}" --spring.config.additional-location="file:${RUNTIME_DIR}/candidate.properties" \
    "$@" >"${RUNTIME_DIR}/candidate.log" 2>&1 &
  CANDIDATE_PID=$!
}

printf 'FILE-DELIVERY-V95 historical revision isolated E2E\n'
[[ -f "${APP_JAR}" ]] || die '候选统一 JAR 不存在'
[[ -f "${COS_SOURCE_CONFIG}" && -f "${MINIO_SOURCE_CONFIG}" ]] || die '私密 COS/MinIO 配置缺失'
[[ "$(stat -f '%Lp' "${COS_SOURCE_CONFIG}")" == 600 && "$(stat -f '%Lp' "${MINIO_SOURCE_CONFIG}")" == 600 ]] \
  || die '私密 COS/MinIO 配置权限必须为 0600'
COS_BASE_PREFIX="$(awk -F= '$1=="delivery.file-delivery.cos.prefix"{sub(/^[^=]*=/,""); print; exit}' "${COS_SOURCE_CONFIG}")"
COS_BASE_PREFIX="${COS_BASE_PREFIX%/}"
[[ -n "${COS_BASE_PREFIX}" ]] || die 'COS 授权前缀缺失'
CANDIDATE_COS_PREFIX="${COS_BASE_PREFIX}/isolated/${RUN_ID}"
[[ -z "$(listener_pid 18184)" ]] || die '18184 已被其他任务占用'
docker inspect "${FORMAL_DB_CONTAINER}" >/dev/null 2>&1 || die '正式 MySQL 容器不可用'
docker inspect "${MYSQL84_CONTAINER}" >/dev/null 2>&1 || die '隔离 MySQL 8.4 容器不可用'
FORMAL_ROOT_PASSWORD="$(docker inspect "${FORMAL_DB_CONTAINER}" --format '{{range .Config.Env}}{{println .}}{{end}}' | awk -F= '$1=="MYSQL_ROOT_PASSWORD"{sub(/^[^=]*=/,""); print}')"
MYSQL84_ROOT_PASSWORD="$(docker inspect "${MYSQL84_CONTAINER}" --format '{{range .Config.Env}}{{println .}}{{end}}' | awk -F= '$1=="MYSQL_ROOT_PASSWORD"{sub(/^[^=]*=/,""); print}')"
[[ -n "${FORMAL_ROOT_PASSWORD}" && -n "${MYSQL84_ROOT_PASSWORD}" ]] || die '无法取得本机 MySQL 私密配置'

FORMAL_PID="$(listener_pid 8080)"
FORMAL_JAR="$(process_jar "${FORMAL_PID}" 2>/dev/null || true)"
[[ -f "${FORMAL_JAR}" ]] || die '正式 8080 JAR 指纹不可用'
FORMAL_JAR_SHA="$(shasum -a 256 "${FORMAL_JAR}" | awk '{print $1}')"
FORMAL_FLYWAY="$(formal_db "SELECT CONCAT(MAX(CAST(version AS UNSIGNED)), ':', SUM(success=0)) FROM flyway_schema_history WHERE version IS NOT NULL;")"
FORMAL_SOURCE_STATE="$(formal_db "SELECT GROUP_CONCAT(CONCAT(asset_uuid, ':', COALESCE(current_revision_id, 'NULL'), ':', (SELECT COUNT(*) FROM data_file_revisions r WHERE r.file_id=f.id)) ORDER BY asset_uuid SEPARATOR '|') FROM data_file_resources f WHERE project_id=${PROJECT_ID} AND asset_uuid IN (${SAMPLE_UUIDS_SQL});")"
FORMAL_ROOT_DIRECTORY_ID="$(formal_db "SELECT id FROM data_nas_directory_records WHERE project_id=${PROJECT_ID} AND parent_id IS NULL AND root_node=1 AND status='ACTIVE' AND deleted=0 ORDER BY id LIMIT 1;")"
[[ "${FORMAL_ROOT_DIRECTORY_ID}" =~ ^[1-9][0-9]*$ ]] || die '无法唯一确定 C塔项目逻辑根目录'
[[ "$(curl -fsS --connect-timeout 3 --max-time 15 http://127.0.0.1:8080/actuator/health)" == *'"UP"'* ]] \
  || die '正式 8080 不健康'
pass '正式 8080/JAR/Flyway 与六个只读样本状态已固定'

trap cleanup EXIT
mysql84_root "DROP DATABASE IF EXISTS \`${DB_NAME}\`; DROP USER IF EXISTS '${DB_USER}'@'%'; CREATE DATABASE \`${DB_NAME}\` CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci; CREATE USER '${DB_USER}'@'%' IDENTIFIED BY '${DB_PASSWORD}'; GRANT ALL PRIVILEGES ON \`${DB_NAME}\`.* TO '${DB_USER}'@'%';" >/dev/null
write_properties

# Build the exact V94 boundary without opening a listener, then insert two
# read-only formal sample identities before V95 runs its closure migration.
start_candidate --spring.main.web-application-type=none --spring.flyway.target=94 \
  --delivery.file-delivery.worker-enabled=false
for _ in {1..240}; do
  state="$(mysql84_db "SELECT CONCAT(COALESCE(MAX(CAST(version AS UNSIGNED)),0), ':', SUM(success=0)) FROM flyway_schema_history WHERE version IS NOT NULL;" 2>/dev/null || true)"
  [[ "${state}" == '94:0' ]] && break
  sleep 0.5
done
[[ "${state:-}" == '94:0' ]] || die '隔离库未达到 V94'
stop_candidate
pass 'MySQL 8.4 隔离库完成 fresh V1→V94'

{
  printf 'SET FOREIGN_KEY_CHECKS=0;\n'
  for spec in \
    "core_projects:id=${PROJECT_ID}" \
    "data_nas_directory_records:id=${FORMAL_ROOT_DIRECTORY_ID}" \
    "data_project_storage_workspaces:project_id=${PROJECT_ID}" \
    "data_file_resources:project_id=${PROJECT_ID} AND asset_uuid IN (${SAMPLE_UUIDS_SQL})" \
    "data_storage_objects:id IN (SELECT storage_object_id FROM data_file_object_versions WHERE file_id IN (SELECT id FROM data_file_resources WHERE project_id=${PROJECT_ID} AND asset_uuid IN (${SAMPLE_UUIDS_SQL})))" \
    "data_file_object_versions:file_id IN (SELECT id FROM data_file_resources WHERE project_id=${PROJECT_ID} AND asset_uuid IN (${SAMPLE_UUIDS_SQL}))"; do
    table="${spec%%:*}"; predicate="${spec#*:}"
    docker exec -e MYSQL_PWD="${FORMAL_ROOT_PASSWORD}" "${FORMAL_DB_CONTAINER}" \
      mysqldump -uroot --single-transaction --quick --no-tablespaces \
      --set-gtid-purged=OFF --skip-triggers --compact --no-create-info \
      --where="${predicate}" "${FORMAL_DB}" "${table}"
  done
  printf 'SET FOREIGN_KEY_CHECKS=1;\n'
} >"${RUNTIME_DIR}/exact-samples.sql"
chmod 600 "${RUNTIME_DIR}/exact-samples.sql"
docker exec -i -e MYSQL_PWD="${DB_PASSWORD}" "${MYSQL84_CONTAINER}" \
  mysql --default-character-set=utf8mb4 -u"${DB_USER}" "${DB_NAME}" \
  <"${RUNTIME_DIR}/exact-samples.sql"
# The formal samples are already V95-bound. Recreate their historical V94
# shape in the isolated database so this gate still exercises the migration.
mysql84_db "UPDATE data_file_resources SET current_revision_id=NULL, logical_directory_id=${FORMAL_ROOT_DIRECTORY_ID}, logical_path=original_name WHERE project_id=${PROJECT_ID} AND asset_uuid IN (${SAMPLE_UUIDS_SQL}); INSERT INTO core_projects (id, code, name, industry_type, status) VALUES (${CROSS_PROJECT_ID}, 'FDV95-CROSS-${SHORT_ID}', 'V95 cross project', 'BIM', 'ACTIVE'); INSERT INTO core_users (username,password_hash,display_name,status,account_type,auth_version,deleted) VALUES ('${TEST_USERNAME}','{noop}${TEST_PASSWORD}','V95 isolated user','ACTIVE','COMPANY',1,0); SET @user_id=LAST_INSERT_ID(); INSERT INTO core_user_project_roles (user_id,project_id,role_id,grant_source,created_by,updated_by,deleted) SELECT @user_id,${PROJECT_ID},id,'MANUAL',@user_id,@user_id,0 FROM core_roles WHERE code='PROJECT_ADMIN'; INSERT INTO core_role_permissions (role_id,permission_id,data_scope,created_by,updated_by,deleted) SELECT role.id,permission.id,'PROJECT',@user_id,@user_id,0 FROM core_roles role JOIN core_permissions permission ON permission.code='FILE:SHARE:PROJECT' AND permission.deleted=0 WHERE role.code='PROJECT_ADMIN' AND role.deleted=0 ON DUPLICATE KEY UPDATE data_scope='PROJECT',deleted=0; INSERT INTO mobile_device_sessions (user_id,user_auth_version,device_id,device_name,platform,system_info,access_token_hash,refresh_token_hash,access_expires_at,refresh_expires_at,current_project_id,status,rotation_counter,last_seen_at) VALUES (@user_id,1,'fdv95-${SHORT_ID}','V95 isolated','WECHAT_MINIAPP','isolated','$(token_digest "${ACCESS_TOKEN}")','$(token_digest "${REFRESH_TOKEN}")',DATE_ADD(UTC_TIMESTAMP(),INTERVAL 2 HOUR),DATE_ADD(UTC_TIMESTAMP(),INTERVAL 1 DAY),${PROJECT_ID},'ACTIVE',0,UTC_TIMESTAMP()); INSERT INTO collab_project_spaces (project_id,status,initialized_by) VALUES (${PROJECT_ID},'ACTIVE',@user_id); INSERT INTO collab_roles (project_id,code,name,description,role_type,status,created_by) VALUES (${PROJECT_ID},'PROJECT_OWNER','Project owner','V95 isolated','SYSTEM','ACTIVE',@user_id); SET @collab_role=LAST_INSERT_ID(); INSERT INTO collab_role_permissions (project_id,role_id,module_code,action_code,data_scope,created_by) VALUES (${PROJECT_ID},@collab_role,'HOME','VIEW','PROJECT',@user_id),(${PROJECT_ID},@collab_role,'FILE','VIEW','PROJECT',@user_id),(${PROJECT_ID},@collab_role,'FILE','PREVIEW','PROJECT',@user_id),(${PROJECT_ID},@collab_role,'FILE','DOWNLOAD','PROJECT',@user_id),(${PROJECT_ID},@collab_role,'FILE','SHARE','PROJECT',@user_id); INSERT INTO collab_project_members (project_id,user_id,member_type,status,auth_version,invited_by) VALUES (${PROJECT_ID},@user_id,'INTERNAL','ACTIVE',1,@user_id); SET @member_id=LAST_INSERT_ID(); INSERT INTO collab_member_roles (project_id,member_id,role_id,assigned_by) VALUES (${PROJECT_ID},@member_id,@collab_role,@user_id);" >/dev/null
pass '六个 C塔 exact-source 身份及三端隔离授权已建立'

start_candidate
wait_for_health || { tail -n 120 "${RUNTIME_DIR}/candidate.log" | sed -E 's/(secret|token|code|phone)[^ ]*/[REDACTED]/Ig' >&2; die '18184 候选启动失败'; }
pass '统一候选在 18184 + MySQL 8.4 V95 健康启动'
[[ "$(mysql84_db "SELECT CONCAT(MAX(CAST(version AS UNSIGNED)), ':', SUM(success=0)) FROM flyway_schema_history WHERE version IS NOT NULL;")" == '95:0' ]] || die 'V94→V95 失败'
[[ "$(mysql84_db "SELECT COUNT(*) FROM data_file_resources f JOIN data_file_revisions r ON r.id=f.current_revision_id AND r.file_id=f.id AND r.status='READY' JOIN data_file_revision_objects b ON b.revision_id=r.id AND b.current_read=1 AND b.binding_type='OBJECTIFICATION_PROVEN' WHERE f.project_id=${PROJECT_ID} AND f.asset_uuid IN (${SAMPLE_UUIDS_SQL});")" == 6 ]] || die '六个样本未被 V95 唯一证据回填'
pass 'V95 仅凭唯一可读对象为六个历史文件生成 READY revision/current binding'

MOBILE_HEADER="Authorization: Bearer ${ACCESS_TOKEN}"
SMALL_HANDLE="lfh_${SMALL_ASSET_UUID}"
LARGE_HANDLE="lfh_${LARGE_ASSET_UUID}"
for pair in "small:${SMALL_HANDLE}" "large:${LARGE_HANDLE}"; do
  label="${pair%%:*}"; handle="${pair#*:}"
  code="$(request GET "/api/mobile/v1/projects/${PROJECT_ID}/files-v2/files/${handle}" "${RUNTIME_DIR}/${label}-detail.json" -H "${MOBILE_HEADER}")"
  [[ "${code}" == 200 ]] || die "${label} 移动详情不是 200"
  assert_ok "${label} 历史文件详情可读" "${RUNTIME_DIR}/${label}-detail.json"
  assert_safe_json "${label} 详情不泄露存储定位" "${RUNTIME_DIR}/${label}-detail.json"
  [[ -n "$(json_value "${RUNTIME_DIR}/${label}-detail.json" "data['access']['identity']['revisionId']")" ]] || die "${label} revisionId 仍为空"
  [[ "$(json_value "${RUNTIME_DIR}/${label}-detail.json" "set(('PREVIEW','DOWNLOAD','SHARE')).issubset(set(data['access']['allowedActions']))")" == true ]] || die "${label} 可用动作未恢复"
  code="$(request POST "/api/mobile/v1/projects/${PROJECT_ID}/files-v2/files/${handle}/delivery-preparations" "${RUNTIME_DIR}/${label}-prepare.json" -H "${MOBILE_HEADER}")"
  [[ "${code}" == 200 ]] || die "${label} prepare 失败"
  assert_ok "${label} 创建共享缓存准备任务" "${RUNTIME_DIR}/${label}-prepare.json"
done

for label in small large; do
  preparation="$(json_value "${RUNTIME_DIR}/${label}-prepare.json" "data['preparationId']")"
  for _ in {1..240}; do
    code="$(request GET "/api/mobile/v1/projects/${PROJECT_ID}/files-v2/delivery-preparations/${preparation}" "${RUNTIME_DIR}/${label}-status.json" -H "${MOBILE_HEADER}")"
    state="$(json_value "${RUNTIME_DIR}/${label}-status.json" "data.get('state')")"
    [[ "${code}" == 200 && "${state}" == READY ]] && break
    if [[ "${state}" == FAILED ]]; then
      printf '  [DIAGNOSTIC] %s statusError=%s %s\n' "${label}" \
        "$(json_value "${RUNTIME_DIR}/${label}-status.json" "data.get('errorCode')")" \
        "$(diagnose_preparation_failure "${preparation}")" >&2
      die "${label} COS 准备失败"
    fi
    sleep 1
  done
  [[ "${state:-}" == READY ]] || die "${label} 未在时限内 READY"
  pass "${label} exact MinIO Range→COS multipart→HEAD/checksum 达到 READY"
done

for perf_spec in \
  "one-mib:${PERF_ONE_MIB_ASSET_UUID}" \
  "ten-mib:${PERF_TEN_MIB_ASSET_UUID}" \
  "hundred-mib:${PERF_HUNDRED_MIB_ASSET_UUID}" \
  "real-model:${PERF_MODEL_ASSET_UUID}"; do
  perf_label="${perf_spec%%:*}"
  perf_uuid="${perf_spec#*:}"
  perf_handle="lfh_${perf_uuid}"
  perf_size="$(mysql84_db "SELECT o.size_bytes FROM data_file_resources f JOIN data_file_object_versions v ON v.file_id=f.id AND v.active=1 AND v.deleted=0 JOIN data_storage_objects o ON o.id=v.storage_object_id AND o.deleted=0 WHERE f.project_id=${PROJECT_ID} AND f.asset_uuid='${perf_uuid}' AND o.storage_state='OBJECT_STORED' LIMIT 1;")"
  [[ "${perf_size}" =~ ^[1-9][0-9]*$ ]] || die "${perf_label} 样本大小不可用"

  code="$(request GET "/api/mobile/v1/projects/${PROJECT_ID}/files-v2/files/${perf_handle}" "${RUNTIME_DIR}/${perf_label}-detail.json" -H "${MOBILE_HEADER}")"
  [[ "${code}" == 200 ]] || die "${perf_label} 详情不是 200"
  perf_revision="$(json_value "${RUNTIME_DIR}/${perf_label}-detail.json" "data['access']['identity']['revisionId']")"
  [[ -n "${perf_revision}" ]] || die "${perf_label} revisionId 为空"

  code="$(request POST "/api/mobile/v1/projects/${PROJECT_ID}/files-v2/files/${perf_handle}/download-tickets" "${RUNTIME_DIR}/${perf_label}-ticket.json" -H "${MOBILE_HEADER}")"
  [[ "${code}" == 200 ]] || die "${perf_label} 公司源下载票据签发失败"
  direct_path="$(json_value "${RUNTIME_DIR}/${perf_label}-ticket.json" "data['contentPath']")"
  [[ "${direct_path}" == /api/mobile/v1/file-content/* ]] || die "${perf_label} 公司源内容路径不受控"

  monitor_file="${RUNTIME_DIR}/${perf_label}-process.tsv"
  monitor_pid="$(start_process_monitor "${monitor_file}")"
  direct_metrics_file="${RUNTIME_DIR}/${perf_label}-direct.metrics"
  direct_pid=''
  if [[ "${perf_label}" == one-mib || "${perf_label}" == ten-mib ]]; then
    (
      curl -sS --connect-timeout 5 --max-time 900 -o /dev/null \
        -H "${MOBILE_HEADER}" \
        -w '%{time_starttransfer} %{time_total} %{speed_download} %{size_download} %{http_code}\n' \
        "${BASE_URL}${direct_path}" >"${direct_metrics_file}"
    ) &
    direct_pid=$!
  else
    curl -sS --connect-timeout 5 --max-time 900 -o /dev/null \
      -H "${MOBILE_HEADER}" \
      -w '%{time_starttransfer} %{time_total} %{speed_download} %{size_download} %{http_code}\n' \
      "${BASE_URL}${direct_path}" >"${direct_metrics_file}"
  fi

  prepare_started="$(now_millis)"
  code="$(request POST "/api/mobile/v1/projects/${PROJECT_ID}/files-v2/files/${perf_handle}/delivery-preparations" "${RUNTIME_DIR}/${perf_label}-prepare.json" -H "${MOBILE_HEADER}")"
  [[ "${code}" == 200 ]] || die "${perf_label} prepare 失败"
  preparation="$(json_value "${RUNTIME_DIR}/${perf_label}-prepare.json" "data['preparationId']")"
  idempotency_key="v124-${perf_label}-same-key"
  if [[ "${perf_label}" == real-model ]]; then
    early_code="$(request POST "/api/mobile/v1/projects/${PROJECT_ID}/files-v2/files/${perf_handle}/delivery-download-sessions" "${RUNTIME_DIR}/${perf_label}-early-session.json" -H "${MOBILE_HEADER}" -H "Idempotency-Key: ${idempotency_key}")"
    [[ "${early_code}" == 409 ]] || die '冷缓存首次签发未返回 409'
    [[ "$(json_value "${RUNTIME_DIR}/${perf_label}-early-session.json" "payload.get('code')")" == FILE_DELIVERY_CACHE_NOT_READY ]] \
      || die '冷缓存首次签发错误码不稳定'
  fi
  for _ in {1..1200}; do
    code="$(request GET "/api/mobile/v1/projects/${PROJECT_ID}/files-v2/delivery-preparations/${preparation}" "${RUNTIME_DIR}/${perf_label}-status.json" -H "${MOBILE_HEADER}")"
    state="$(json_value "${RUNTIME_DIR}/${perf_label}-status.json" "data.get('state')")"
    [[ "${code}" == 200 && "${state}" == READY ]] && break
    if [[ "${state}" == FAILED ]]; then
      printf '  [DIAGNOSTIC] %s statusError=%s %s\n' "${perf_label}" \
        "$(json_value "${RUNTIME_DIR}/${perf_label}-status.json" "data.get('errorCode')")" \
        "$(diagnose_preparation_failure "${preparation}")" >&2
      die "${perf_label} COS 准备失败"
    fi
    sleep 0.5
  done
  [[ "${state:-}" == READY ]] || die "${perf_label} 未在时限内 READY"
  prepare_finished="$(now_millis)"
  prepare_seconds="$(awk -v start="${prepare_started}" -v finish="${prepare_finished}" 'BEGIN { printf "%.3f", (finish-start)/1000 }')"
  if [[ -n "${direct_pid}" ]]; then
    wait "${direct_pid}" || die "${perf_label} 双通道公司源下载失败"
    pass "${perf_label} 冷缓存 prepare 与公司源手机流并行完成"
  fi
  read -r direct_ttfb direct_total direct_speed direct_size direct_code <"${direct_metrics_file}"
  [[ "${direct_code}" == 200 && "${direct_size%.*}" == "${perf_size}" ]] \
    || die "${perf_label} 公司源流式下载不完整"

  if [[ "${perf_label}" == one-mib ]]; then
    code="$(request POST "/api/mobile/v1/projects/${PROJECT_ID}/files-v2/files/${perf_handle}/download-tickets" "${RUNTIME_DIR}/${perf_label}-range-ticket.json" -H "${MOBILE_HEADER}")"
    [[ "${code}" == 200 ]] || die '公司源 Range 票据签发失败'
    range_path="$(json_value "${RUNTIME_DIR}/${perf_label}-range-ticket.json" "data['contentPath']")"
    range_code="$(curl -sS --connect-timeout 5 --max-time 60 -D "${RUNTIME_DIR}/direct-range.headers" -o "${RUNTIME_DIR}/direct-range.bin" -w '%{http_code}' -H "${MOBILE_HEADER}" -H 'Range: bytes=0-1023' "${BASE_URL}${range_path}")"
    [[ "${range_code}" == 206 && "$(wc -c <"${RUNTIME_DIR}/direct-range.bin" | tr -d ' ')" == 1024 ]] || die '公司源 Range 206 失败'
    rg -qi '^X-Accel-Buffering: no' "${RUNTIME_DIR}/direct-range.headers" || die '公司源未关闭 Nginx 响应缓冲'
    rg -qi '^Accept-Ranges: bytes' "${RUNTIME_DIR}/direct-range.headers" || die '公司源未声明 Range'
    pass '公司源流式响应保留 Range 206 且关闭代理缓冲'
  fi

  code="$(request POST "/api/mobile/v1/projects/${PROJECT_ID}/files-v2/files/${perf_handle}/delivery-download-sessions" "${RUNTIME_DIR}/${perf_label}-hot-session.json" -H "${MOBILE_HEADER}" -H "Idempotency-Key: ${idempotency_key}")"
  [[ "${code}" == 200 ]] || die "${perf_label} READY 后同幂等键签发失败"
  if [[ "${perf_label}" == real-model ]]; then
    request POST "/api/mobile/v1/projects/${PROJECT_ID}/files-v2/files/${perf_handle}/delivery-download-sessions" "${RUNTIME_DIR}/${perf_label}-hot-session-retry.json" -H "${MOBILE_HEADER}" -H "Idempotency-Key: ${idempotency_key}" >/dev/null
    [[ "$(json_value "${RUNTIME_DIR}/${perf_label}-hot-session.json" "data['downloadSessionId']")" == "$(json_value "${RUNTIME_DIR}/${perf_label}-hot-session-retry.json" "data['downloadSessionId']")" ]] \
      || die '409→READY 后同幂等键未复用下载会话'
    pass '同一幂等键 409→READY 后成功签发且重试复用'
  fi
  cos_url="$(json_value "${RUNTIME_DIR}/${perf_label}-hot-session.json" "data['downloadUrl']")"
  [[ "${cos_url}" == https://* ]] || die "${perf_label} 未返回 COS HTTPS"
  read -r cos_ttfb cos_total cos_speed cos_size cos_code <<<"$(
    curl -sS --connect-timeout 5 --max-time 900 -o /dev/null \
      -w '%{time_starttransfer} %{time_total} %{speed_download} %{size_download} %{http_code}' \
      "${cos_url}"
  )"
  [[ "${cos_code}" == 200 && "${cos_size%.*}" == "${perf_size}" ]] \
    || die "${perf_label} COS 热下载不完整"
  read -r peak_cpu peak_rss <<<"$(stop_process_monitor "${monitor_pid}" "${monitor_file}")"
  printf '%s\t%s\t%s\t%s\t%s\t%s\t%s\t%s\t%s\t%s\t%s\n' \
    "${perf_label}" "${perf_size}" "${direct_ttfb}" "${direct_total}" \
    "${direct_speed}" "${prepare_seconds}" "${cos_ttfb}" "${cos_total}" \
    "${cos_speed}" "${peak_cpu}" "${peak_rss}" >>"${PERFORMANCE_REPORT}"
  pass "${perf_label} 公司源直达、COS 准备与热下载性能已记录"
done

[[ "$(mysql84_db "SELECT COUNT(*) FROM data_file_delivery_cache_attempts WHERE state IN ('PENDING','UPLOADING','VERIFYING') AND deleted=0;")" == 0 ]] \
  || die '性能样本完成后仍有活动缓存任务'
pass '性能批次结束后缓存队列无活动任务'

if ! rg -q '^real-model[[:space:]]' "${PERFORMANCE_REPORT}"; then
  die '真实性能报告缺少模型样本'
fi
printf '  [EVIDENCE] %s\n' "${PERFORMANCE_REPORT}"

# Mobile, DataHub and Collaboration each use their own session but resolve the
# same opaque file and immutable revision.
code="$(request POST "/api/mobile/v1/projects/${PROJECT_ID}/files-v2/files/${SMALL_HANDLE}/delivery-download-sessions" "${RUNTIME_DIR}/mobile-download.json" -H "${MOBILE_HEADER}" -H 'Idempotency-Key: v95-mobile-small')"
[[ "${code}" == 200 ]] || die '移动下载会话签发失败'
request POST "/api/mobile/v1/projects/${PROJECT_ID}/files-v2/files/${SMALL_HANDLE}/delivery-download-sessions" "${RUNTIME_DIR}/mobile-download-retry.json" -H "${MOBILE_HEADER}" -H 'Idempotency-Key: v95-mobile-small' >/dev/null
[[ "$(json_value "${RUNTIME_DIR}/mobile-download.json" "data['downloadSessionId']")" == "$(json_value "${RUNTIME_DIR}/mobile-download-retry.json" "data['downloadSessionId']")" ]] || die '移动幂等重试重复签发'
pass '移动下载同幂等键复用同一会话'

LOGIN_CODE="$(request POST '/api/core/auth/login' "${RUNTIME_DIR}/core-login.json" -H 'Content-Type: application/json' -d "{\"username\":\"${TEST_USERNAME}\",\"password\":\"${TEST_PASSWORD}\"}")"
[[ "${LOGIN_CODE}" == 200 ]] || die 'DataHub 隔离登录失败'
WEB_TOKEN="$(json_value "${RUNTIME_DIR}/core-login.json" "data['accessToken']")"
request POST "/api/data-steward/file-delivery/projects/${PROJECT_ID}/files/${SMALL_HANDLE}/download-sessions" "${RUNTIME_DIR}/datahub-download.json" -H "Authorization: Bearer ${WEB_TOKEN}" -H 'Idempotency-Key: v95-datahub-small' >/dev/null
assert_ok 'DataHub 通过共享服务签发高速下载' "${RUNTIME_DIR}/datahub-download.json"

COLLAB_ORIGIN='https://collab-isolated.invalid'
COLLAB_LOGIN_CODE="$(curl -sS -c "${RUNTIME_DIR}/collab.cookies" -o "${RUNTIME_DIR}/collab-login.json" -w '%{http_code}' \
  -H 'Content-Type: application/json' -H "Origin: ${COLLAB_ORIGIN}" \
  -d "{\"loginName\":\"${TEST_USERNAME}\",\"password\":\"${TEST_PASSWORD}\"}" \
  "${BASE_URL}/api/collaboration/auth/password-login")"
if [[ "${COLLAB_LOGIN_CODE}" != 200 ]]; then
  printf '  [DIAGNOSTIC] Collab login http=%s code=%s\n' "${COLLAB_LOGIN_CODE}" \
    "$(json_value "${RUNTIME_DIR}/collab-login.json" "payload.get('code')")" >&2
  die 'Collab 隔离登录失败'
fi
assert_ok 'Collab 隔离登录' "${RUNTIME_DIR}/collab-login.json"
COLLAB_CSRF="$(json_value "${RUNTIME_DIR}/collab-login.json" "data['csrfToken']")"
COLLAB_ENTER_CODE="$(curl -sS -b "${RUNTIME_DIR}/collab.cookies" -o "${RUNTIME_DIR}/collab-enter.json" -w '%{http_code}' \
  -X POST -H "Origin: ${COLLAB_ORIGIN}" -H "X-CSRF-Token: ${COLLAB_CSRF}" \
  "${BASE_URL}/api/collaboration/projects/${PROJECT_ID}:enter")"
[[ "${COLLAB_ENTER_CODE}" == 200 ]] || die 'Collab 锁定 C塔隔离项目失败'
assert_ok 'Collab 锁定 C塔隔离项目' "${RUNTIME_DIR}/collab-enter.json"
COLLAB_DOWNLOAD_CODE="$(request POST "/api/collaboration/projects/${PROJECT_ID}/files-v2/files/${SMALL_HANDLE}/delivery-download-sessions" "${RUNTIME_DIR}/collab-download.json" \
  -b "${RUNTIME_DIR}/collab.cookies" -H "Origin: ${COLLAB_ORIGIN}" -H "X-CSRF-Token: ${COLLAB_CSRF}" \
  -H 'Idempotency-Key: v95-collab-small')"
[[ "${COLLAB_DOWNLOAD_CODE}" == 200 ]] || die 'Collab 高速下载会话签发失败'
assert_ok 'Collab 通过共享服务签发高速下载' "${RUNTIME_DIR}/collab-download.json"

MOBILE_REVISION="$(json_value "${RUNTIME_DIR}/small-detail.json" "data['access']['identity']['revisionId']")"
for file in mobile-download datahub-download collab-download; do
  [[ "$(json_value "${RUNTIME_DIR}/${file}.json" "data['revisionId']")" == "${MOBILE_REVISION}" ]] || die "${file} revision 不一致"
done
pass 'DataHub/Collab/移动端解析为同一不可变 revision'

for file in mobile-download datahub-download collab-download; do
  url="$(json_value "${RUNTIME_DIR}/${file}.json" "data['downloadUrl']")"
  [[ "${url}" == https://* ]] || die "${file} 未返回 COS HTTPS"
  status="$(curl -sS --connect-timeout 5 --max-time 60 -H 'Range: bytes=0-1023' -o "${RUNTIME_DIR}/${file}.range" -w '%{http_code}' "${url}")"
  [[ "${status}" == 206 && "$(wc -c <"${RUNTIME_DIR}/${file}.range" | tr -d ' ')" == 1024 ]] || die "${file} Range 读取失败"
done
pass '三端短时 COS URL 均支持真实 Range 206'

LARGE_REVISION="$(json_value "${RUNTIME_DIR}/large-detail.json" "data['access']['identity']['revisionId']")"
LARGE_CHECKSUM="$(json_value "${RUNTIME_DIR}/large-prepare.json" "data['checksum']")"
code="$(request POST "/api/mobile/v1/projects/${PROJECT_ID}/files-v2/files/${LARGE_HANDLE}/shares" "${RUNTIME_DIR}/share-create.json" -H "${MOBILE_HEADER}" -H 'Content-Type: application/json' -d "{\"revisionId\":\"${LARGE_REVISION}\",\"checksum\":\"${LARGE_CHECKSUM}\",\"expiresInDays\":1,\"maxDownloads\":1}")"
if [[ "${code}" != 200 ]]; then
  printf '  [DIAGNOSTIC] share create http=%s code=%s\n' "${code}" \
    "$(json_value "${RUNTIME_DIR}/share-create.json" "payload.get('code')")" >&2
  die '大文件分享创建失败'
fi
PUBLIC_URL="$(json_value "${RUNTIME_DIR}/share-create.json" "data['publicUrl']")"
EXTRACT_CODE="$(json_value "${RUNTIME_DIR}/share-create.json" "data['extractCode']")"
SHARE_ID="$(json_value "${RUNTIME_DIR}/share-create.json" "data['grant']['shareId']")"
SHARE_TOKEN="${PUBLIC_URL##*/}"
[[ "${PUBLIC_URL}" == https://download.zhuoyusmart.top/s/* ]] || die '公开页 URL 不符合唯一域名'
request GET "/api/public/file-shares/${SHARE_TOKEN}" "${RUNTIME_DIR}/share-summary.json" >/dev/null
assert_ok '匿名公开分享摘要可读' "${RUNTIME_DIR}/share-summary.json"
request POST "/api/public/file-shares/${SHARE_TOKEN}/access-sessions" "${RUNTIME_DIR}/share-access.json" -H 'Content-Type: application/json' -H 'User-Agent: V95-Isolated' -d "{\"extractCode\":\"${EXTRACT_CODE}\"}" >/dev/null
assert_ok '匿名提取码换取短时 access session' "${RUNTIME_DIR}/share-access.json"
ACCESS_SESSION="$(json_value "${RUNTIME_DIR}/share-access.json" "data['accessSessionId']")"
request POST "/api/public/file-shares/${SHARE_TOKEN}/access-sessions/${ACCESS_SESSION}/download-sessions" "${RUNTIME_DIR}/share-download.json" -H 'Idempotency-Key: v95-public-large' -H 'User-Agent: V95-Isolated' >/dev/null
assert_ok '匿名单文件分享签发 COS 下载会话' "${RUNTIME_DIR}/share-download.json"
SHARE_URL="$(json_value "${RUNTIME_DIR}/share-download.json" "data['downloadUrl']")"
[[ "$(curl -sS --connect-timeout 5 --max-time 60 -H 'Range: bytes=0-1023' -o "${RUNTIME_DIR}/share.range" -w '%{http_code}' "${SHARE_URL}")" == 206 ]] || die '公开分享 Range 失败'
request POST "/api/mobile/v1/projects/${PROJECT_ID}/files-v2/shares/${SHARE_ID}:revoke" "${RUNTIME_DIR}/share-revoke.json" -H "${MOBILE_HEADER}" >/dev/null
assert_ok '分享撤销成功' "${RUNTIME_DIR}/share-revoke.json"
[[ "$(request POST "/api/public/file-shares/${SHARE_TOKEN}/access-sessions" "${RUNTIME_DIR}/share-new-access-after-revoke.json" -H 'Content-Type: application/json' -H 'User-Agent: V95-Isolated' -d "{\"extractCode\":\"${EXTRACT_CODE}\"}")" =~ ^(403|404|410)$ ]] \
  || die '撤销后仍可换取公开 access session'
[[ "$(request POST "/api/public/file-shares/${SHARE_TOKEN}/access-sessions/${ACCESS_SESSION}/download-sessions" "${RUNTIME_DIR}/share-old-access-after-revoke.json" -H 'Idempotency-Key: v95-public-after-revoke' -H 'User-Agent: V95-Isolated')" =~ ^(403|404|410)$ ]] \
  || die '撤销后旧 access session 仍可签发下载'
pass '大文件提取码、Range 与撤销关闭链路通过'

[[ "$(request GET "/api/mobile/v1/projects/${CROSS_PROJECT_ID}/files-v2/files/${SMALL_HANDLE}" "${RUNTIME_DIR}/cross.json" -H "${MOBILE_HEADER}")" =~ ^(403|404)$ ]] || die '跨项目未拒绝'
mysql84_db "INSERT INTO core_user_project_denials (user_id,project_id,reason,created_by,updated_by,deleted) SELECT id,${PROJECT_ID},'V95 isolated revoke',id,id,0 FROM core_users WHERE username='${TEST_USERNAME}';" >/dev/null
[[ "$(request POST "/api/mobile/v1/projects/${PROJECT_ID}/files-v2/files/${SMALL_HANDLE}/delivery-download-sessions" "${RUNTIME_DIR}/revoked.json" -H "${MOBILE_HEADER}" -H 'Idempotency-Key: v95-revoked')" =~ ^(403|404)$ ]] || die '撤权后下载仍可用'
mysql84_db "UPDATE core_user_project_denials d JOIN core_users u ON u.id=d.user_id SET d.deleted=1,d.revoked_at=UTC_TIMESTAMP(6),d.revoked_by=u.id,d.updated_by=u.id WHERE d.project_id=${PROJECT_ID} AND d.deleted=0;" >/dev/null
SMALL_FILE_ID="$(mysql84_db "SELECT id FROM data_file_resources WHERE asset_uuid='${SMALL_ASSET_UUID}';")"
SMALL_REVISION_ID="$(mysql84_db "SELECT current_revision_id FROM data_file_resources WHERE id=${SMALL_FILE_ID};")"
mysql84_db "UPDATE data_file_resources SET process_status='DELETED' WHERE id=${SMALL_FILE_ID};" >/dev/null
[[ "$(request GET "/api/mobile/v1/projects/${PROJECT_ID}/files-v2/files/${SMALL_HANDLE}" "${RUNTIME_DIR}/recycled.json" -H "${MOBILE_HEADER}")" =~ ^(404|410)$ ]] || die '回收文件仍可读取'
mysql84_db "UPDATE data_file_resources SET process_status='READY', current_revision_id=NULL WHERE id=${SMALL_FILE_ID};" >/dev/null
[[ "$(request POST "/api/mobile/v1/projects/${PROJECT_ID}/files-v2/files/${SMALL_HANDLE}/delivery-download-sessions" "${RUNTIME_DIR}/changed.json" -H "${MOBILE_HEADER}" -H 'Idempotency-Key: v95-version-changed')" == 404 ]] || die 'current revision 变化未关闭失败'
mysql84_db "UPDATE data_file_resources SET current_revision_id=${SMALL_REVISION_ID} WHERE id=${SMALL_FILE_ID};" >/dev/null
pass '跨项目、撤权、回收与 current revision 变化均 fail-closed'

assert_safe_json '高速下载/分享响应无底层定位' "${RUNTIME_DIR}/share-download.json"
if rg -i '(secret(id|key)|access[_-]?key|phone(code|number)|object[_-]?key|storage_uri)' "${RUNTIME_DIR}/candidate.log" >/dev/null; then
  die '候选日志敏感字段扫描失败'
fi
pass '候选日志未暴露凭据、手机号或存储定位'

printf 'V95 isolated E2E completed; cleanup will now remove candidate resources.\n'
