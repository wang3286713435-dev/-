#!/usr/bin/env bash
# Candidate-only acceptance for browser resumable uploads. It creates and removes
# its own MySQL, MinIO and ClamAV resources; formal services are read only.
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "$0")/../.." && pwd)"
SOURCE_JAR="${APP_JAR:-${ROOT_DIR}/backend/delivery-app/target/delivery-app-1.0.0-SNAPSHOT.jar}"
PORT="${CANDIDATE_PORT:-18184}"
BASE_URL="http://127.0.0.1:${PORT}"
KEEP_CANDIDATE="${KEEP_CANDIDATE:-false}"
DEBUG_RETAIN_ON_FAILURE="${DEBUG_RETAIN_ON_FAILURE:-false}"
RUN_ID="$(date +%Y%m%d-%H%M%S)-$$"
RUNTIME_DIR="${RESUMABLE_UPLOAD_RUNTIME_DIR:-${HOME}/.zhuoyu-delivery/candidates/resumable-upload-${RUN_ID}}"
MYSQL_CONTAINER="zhuoyu-resumable-upload-mysql-${RUN_ID}"
MINIO_CONTAINER="zhuoyu-resumable-upload-minio-${RUN_ID}"
CLAMAV_CONTAINER="zhuoyu-resumable-upload-clamav-${RUN_ID}"
MYSQL_PORT="$((33000 + ($$ % 900)))"
MINIO_PORT="$((24000 + ($$ % 900)))"
CLAMAV_PORT="$((26000 + ($$ % 900)))"
MYSQL_IMAGE="${MYSQL_IMAGE:-mysql:8.4}"
MINIO_IMAGE="${MINIO_IMAGE:-minio/minio:RELEASE.2025-04-22T22-12-26Z}"
MINIO_MC_IMAGE="${MINIO_MC_IMAGE:-minio/mc:RELEASE.2025-04-16T18-13-26Z}"
CLAMAV_IMAGE="${CLAMAV_IMAGE:-clamav/clamav-debian@sha256:a73435b0fa51886e9e6dd1881656023ba9dce756e055f23981270badbb8ca3d7}"
DB_NAME="resumable_${RUN_ID//[^A-Za-z0-9]/_}"
DB_USER="resumable_user"
DB_ROOT_PASSWORD="$(openssl rand -hex 24)"
DB_PASSWORD="$(openssl rand -hex 24)"
JWT_SECRET="$(openssl rand -hex 32)"
MINIO_ACCESS_KEY="resumable$(openssl rand -hex 6)"
MINIO_SECRET_KEY="$(openssl rand -hex 24)"
MINIO_BUCKET="resumable-${RUN_ID//[^a-zA-Z0-9]/-}"
EXPECTED_FLYWAY_VERSION="${EXPECTED_FLYWAY_VERSION:-$(
  find "${ROOT_DIR}/backend/delivery-app/src/main/resources/db/migration" \
    -maxdepth 1 -type f -name 'V[0-9]*__*.sql' -print \
    | sed -nE 's#^.*/V([0-9]+)__.*#\1#p' \
    | sort -n \
    | tail -1
)}"
CANDIDATE_PID=""
FORMAL_PID=""
FORMAL_JAR=""
FORMAL_JAR_SHA=""
PASS=0
FAIL=0
SUCCESS=false

pass() { PASS=$((PASS + 1)); printf '  [PASS] %s\n' "$1"; }
fail() { FAIL=$((FAIL + 1)); printf '  [FAIL] %s\n' "$1" >&2; }
die() { fail "$1"; exit 1; }

listener_pid() { lsof -nP -tiTCP:"$1" -sTCP:LISTEN 2>/dev/null | head -n 1 || true; }

process_jar() {
  local pid="$1"
  PID_VALUE="$pid" python3 - <<'PY'
import os
import shlex
import subprocess

parts = shlex.split(subprocess.check_output(
    ['ps', '-p', os.environ['PID_VALUE'], '-o', 'command='], text=True).strip())
print(parts[parts.index('-jar') + 1])
PY
}

json_value() {
  local file="$1"
  local expr="$2"
  JSON_FILE="$file" JSON_EXPR="$expr" python3 - <<'PY'
import json
import os

payload = json.load(open(os.environ['JSON_FILE'], encoding='utf-8'))
print(eval(os.environ['JSON_EXPR'], {'__builtins__': {}}, {'payload': payload, 'data': payload.get('data')}))
PY
}

mysql_exec() {
  docker exec -e MYSQL_PWD="${DB_ROOT_PASSWORD}" "${MYSQL_CONTAINER}" \
    mysql --protocol=TCP -h127.0.0.1 --default-character-set=utf8mb4 -uroot -N -B "${DB_NAME}" -e "$1"
}

wait_for_mysql() {
  for _ in {1..120}; do
    if docker exec -e MYSQL_PWD="${DB_ROOT_PASSWORD}" "${MYSQL_CONTAINER}" mysqladmin --protocol=TCP -h127.0.0.1 -uroot ping --silent >/dev/null 2>&1; then return 0; fi
    sleep 1
  done
  return 1
}

wait_for_minio() {
  for _ in {1..120}; do
    curl -fsS --connect-timeout 2 --max-time 3 "http://127.0.0.1:${MINIO_PORT}/minio/health/ready" >/dev/null 2>&1 && return 0
    sleep 1
  done
  return 1
}

clamav_ping() {
  CLAMAV_PORT_VALUE="${CLAMAV_PORT}" python3 - <<'PY'
import os
import socket
with socket.create_connection(('127.0.0.1', int(os.environ['CLAMAV_PORT_VALUE'])), 2) as sock:
    sock.settimeout(3)
    sock.sendall(b'zPING\0')
    assert b'PONG' in sock.recv(64)
PY
}

wait_for_clamav() {
  for _ in {1..300}; do clamav_ping >/dev/null 2>&1 && return 0; sleep 1; done
  return 1
}

wait_for_health() {
  for _ in {1..180}; do
    curl -fsS --connect-timeout 2 --max-time 5 "${BASE_URL}/actuator/health" 2>/dev/null | grep -q '"status":"UP"' && return 0
    [[ -n "${CANDIDATE_PID}" ]] && ! kill -0 "${CANDIDATE_PID}" >/dev/null 2>&1 && return 1
    sleep 1
  done
  return 1
}

stop_candidate() {
  local pid="${1:-}"
  [[ "${pid}" =~ ^[1-9][0-9]*$ ]] || return 0
  kill -0 "${pid}" >/dev/null 2>&1 || return 0
  local command
  command="$(ps -p "${pid}" -o command= 2>/dev/null || true)"
  [[ "${command}" == *"${RUNTIME_DIR}/delivery-app.jar"* ]] || return 1
  kill "${pid}" >/dev/null 2>&1 || true
  for _ in {1..40}; do kill -0 "${pid}" >/dev/null 2>&1 || return 0; sleep 0.25; done
  kill -9 "${pid}" >/dev/null 2>&1 || true
}

formal_unchanged() {
  local pid jar sha
  pid="$(listener_pid 8080)"
  [[ "${pid}" == "${FORMAL_PID}" ]] || return 1
  jar="$(process_jar "${pid}" 2>/dev/null || true)"
  [[ "${jar}" == "${FORMAL_JAR}" ]] || return 1
  sha="$(shasum -a 256 "${jar}" | awk '{print $1}')"
  [[ "${sha}" == "${FORMAL_JAR_SHA}" ]]
}

cleanup() {
  local result=$?
  if [[ "${SUCCESS}" != true && "${FAIL}" -eq 0 ]]; then
    fail "验收脚本在完成所有断言前异常退出（exit=${result}）"
  fi
  if [[ "${SUCCESS}" != true && "${DEBUG_RETAIN_ON_FAILURE}" != true ]] \
    || [[ "${SUCCESS}" == true && "${KEEP_CANDIDATE}" != true ]]; then
    stop_candidate "${CANDIDATE_PID}" || true
    docker rm -f "${MYSQL_CONTAINER}" "${MINIO_CONTAINER}" "${CLAMAV_CONTAINER}" >/dev/null 2>&1 || true
    rm -rf "${RUNTIME_DIR}"
  fi
  if formal_unchanged; then pass "正式 8080 PID/JAR/SHA 未改变"; else fail "正式 8080 指纹发生变化"; result=1; fi
  printf '\nResumable upload isolated acceptance: PASS=%s FAIL=%s\n' "${PASS}" "${FAIL}"
  [[ "${FAIL}" -eq 0 ]] || result=1
  exit "${result}"
}

trap cleanup EXIT

[[ -f "${SOURCE_JAR}" ]] || die "统一 JAR 不存在，请先完成 package"
[[ -z "$(listener_pid "${PORT}")" ]] || die "候选端口 ${PORT} 已被占用"
FORMAL_PID="$(listener_pid 8080)"
[[ "${FORMAL_PID}" =~ ^[1-9][0-9]*$ ]] || die "正式 8080 未监听"
FORMAL_JAR="$(process_jar "${FORMAL_PID}")"
FORMAL_JAR_SHA="$(shasum -a 256 "${FORMAL_JAR}" | awk '{print $1}')"
curl -fsS --connect-timeout 2 --max-time 5 http://127.0.0.1:8080/actuator/health | grep -q '"status":"UP"' || die "正式 health 非 UP"
pass "正式 8080 指纹已冻结"

mkdir -p "${RUNTIME_DIR}/tmp" "${RUNTIME_DIR}/minio-data" "${RUNTIME_DIR}/clamav-db"
chmod 700 "${RUNTIME_DIR}"
cp "${SOURCE_JAR}" "${RUNTIME_DIR}/delivery-app.jar"
[[ "$(shasum -a 256 "${SOURCE_JAR}" | awk '{print $1}')" == "$(shasum -a 256 "${RUNTIME_DIR}/delivery-app.jar" | awk '{print $1}')" ]] || die "候选 JAR 摘要不一致"

docker run -d --name "${MYSQL_CONTAINER}" -p "127.0.0.1:${MYSQL_PORT}:3306" \
  -e "MYSQL_ROOT_PASSWORD=${DB_ROOT_PASSWORD}" "${MYSQL_IMAGE}" \
  --log-bin-trust-function-creators=1 >/dev/null
wait_for_mysql || die "隔离 MySQL 未就绪"
docker exec -e MYSQL_PWD="${DB_ROOT_PASSWORD}" "${MYSQL_CONTAINER}" mysql --protocol=TCP -h127.0.0.1 -uroot -e "CREATE DATABASE \`${DB_NAME}\` CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci; CREATE USER '${DB_USER}'@'%' IDENTIFIED BY '${DB_PASSWORD}'; GRANT ALL ON \`${DB_NAME}\`.* TO '${DB_USER}'@'%';" >/dev/null
pass "新建受限隔离 MySQL schema"

docker run -d --name "${MINIO_CONTAINER}" -p "127.0.0.1:${MINIO_PORT}:9000" \
  -e "MINIO_ROOT_USER=${MINIO_ACCESS_KEY}" -e "MINIO_ROOT_PASSWORD=${MINIO_SECRET_KEY}" \
  -v "${RUNTIME_DIR}/minio-data:/data" "${MINIO_IMAGE}" server /data >/dev/null
wait_for_minio || die "隔离 MinIO 未就绪"
docker run --rm --network "container:${MINIO_CONTAINER}" -e "MINIO_ACCESS_KEY=${MINIO_ACCESS_KEY}" -e "MINIO_SECRET_KEY=${MINIO_SECRET_KEY}" -e "MINIO_BUCKET=${MINIO_BUCKET}" --entrypoint /bin/sh "${MINIO_MC_IMAGE}" -c 'mc alias set isolated http://127.0.0.1:9000 "$MINIO_ACCESS_KEY" "$MINIO_SECRET_KEY" >/dev/null && mc mb --ignore-existing "isolated/$MINIO_BUCKET" >/dev/null && mc version enable "isolated/$MINIO_BUCKET" >/dev/null'
pass "隔离 MinIO 仅用于本次验收"

docker run -d --name "${CLAMAV_CONTAINER}" -p "127.0.0.1:${CLAMAV_PORT}:3310" \
  -e CLAMAV_NO_FRESHCLAMD=true \
  -v "${RUNTIME_DIR}/clamav-db:/var/lib/clamav" "${CLAMAV_IMAGE}" >/dev/null
wait_for_clamav || die "隔离 ClamAV 未就绪"
pass "隔离 ClamAV 已就绪"

cat >"${RUNTIME_DIR}/candidate.properties" <<EOF
server.port=${PORT}
spring.datasource.url=jdbc:mysql://127.0.0.1:${MYSQL_PORT}/${DB_NAME}?useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=UTC&characterEncoding=utf8
spring.datasource.username=${DB_USER}
spring.datasource.password=${DB_PASSWORD}
spring.flyway.enabled=true
spring.flyway.clean-disabled=true
spring.flyway.validate-on-migrate=true
spring.task.scheduling.enabled=false
delivery.security.jwt.secret=${JWT_SECRET}
delivery.asset.nas-scan-patrol.enabled=false
delivery.asset.job-worker.enabled=false
delivery.storage.objectification.queue-worker.enabled=false
delivery.storage.objectification.integrity-sweep.enabled=false
delivery.storage.high-confidence-governance.auto-apply-enabled=false
delivery.file-upload.cleanup.enabled=false
delivery.bim-lw.activation-worker.enabled=false
delivery.bim-lw.retry.enabled=false
delivery.bim-lw.viewer.enabled=true
delivery.notification.data-steward.enabled=false
delivery.collaboration.public-base-url=${BASE_URL}
delivery.storage.minio.enabled=true
delivery.storage.minio.endpoint=http://127.0.0.1:${MINIO_PORT}
delivery.storage.minio.access-key=${MINIO_ACCESS_KEY}
delivery.storage.minio.secret-key=${MINIO_SECRET_KEY}
delivery.storage.minio.default-bucket=${MINIO_BUCKET}
delivery.storage.s3-compatible.enabled=false
delivery.storage.read-policy.object-first-enabled=true
delivery.storage.read-policy.nas-fallback-enabled=false
delivery.mobile.upload.scanner-mode=CLAMAV
delivery.mobile.upload.require-external-scanner=true
delivery.mobile.upload.clamav.host=127.0.0.1
delivery.mobile.upload.clamav.port=${CLAMAV_PORT}
delivery.mobile.upload.temporary-directory=${RUNTIME_DIR}/tmp
delivery.remote-download.enabled=false
delivery.feishu.bitable.enabled=false
EOF
chmod 600 "${RUNTIME_DIR}/candidate.properties"

if [[ "${KEEP_CANDIDATE}" == true ]]; then
  nohup java -Djava.io.tmpdir="${RUNTIME_DIR}/tmp" -jar "${RUNTIME_DIR}/delivery-app.jar" \
    --spring.config.additional-location="file:${RUNTIME_DIR}/candidate.properties" \
    >"${RUNTIME_DIR}/candidate.log" 2>&1 < /dev/null &
else
  java -Djava.io.tmpdir="${RUNTIME_DIR}/tmp" -jar "${RUNTIME_DIR}/delivery-app.jar" \
    --spring.config.additional-location="file:${RUNTIME_DIR}/candidate.properties" \
    >"${RUNTIME_DIR}/candidate.log" 2>&1 &
fi
CANDIDATE_PID="$!"
printf '%s\n' "${CANDIDATE_PID}" >"${RUNTIME_DIR}/candidate.pid"
wait_for_health || { tail -n 160 "${RUNTIME_DIR}/candidate.log" >&2 || true; die "18184 候选 JAR 未健康启动"; }
[[ "$(process_jar "$(listener_pid "${PORT}")")" == "${RUNTIME_DIR}/delivery-app.jar" ]] || die "18184 listener 不是本次统一 JAR"
pass "统一 JAR 在 18184 隔离健康启动"

[[ "${EXPECTED_FLYWAY_VERSION}" =~ ^[1-9][0-9]*$ ]] \
  || die "无法确定候选最高 Flyway 版本"
[[ "$(mysql_exec "SELECT MAX(CAST(version AS UNSIGNED)) FROM flyway_schema_history WHERE success=1;")" == "${EXPECTED_FLYWAY_VERSION}" ]] \
  || die "fresh V1→V${EXPECTED_FLYWAY_VERSION} 迁移未完成"
pass "fresh V1→V${EXPECTED_FLYWAY_VERSION} Flyway 完成"

api_post() {
  local token="$1" path="$2" json="$3" out="$4"
  curl -sS --connect-timeout 3 --max-time 60 -o "${out}" -w '%{http_code}' \
    -H "Authorization: Bearer ${token}" -H 'Content-Type: application/json' \
    -X POST -d "${json}" "${BASE_URL}${path}"
}

api_get() {
  local token="$1" path="$2" out="$3"
  curl -sS --connect-timeout 3 --max-time 30 -o "${out}" -w '%{http_code}' \
    -H "Authorization: Bearer ${token}" "${BASE_URL}${path}"
}

login() {
  curl -sS --connect-timeout 3 --max-time 30 -o "${RUNTIME_DIR}/login.json" -w '%{http_code}' \
    -H 'Content-Type: application/json' -X POST \
    -d '{"username":"admin","password":"123456"}' "${BASE_URL}/api/core/auth/login"
}

[[ "$(login)" == "200" ]] || die "隔离 DataHub 管理员登录失败"
TOKEN="$(json_value "${RUNTIME_DIR}/login.json" "data.get('accessToken', '')")"
[[ -n "${TOKEN}" ]] || die "隔离登录未返回 access token"
pass "隔离管理员登录并获得短时会话"

PROJECT_BODY="$(python3 - <<PY
import json
print(json.dumps({
    'code': 'RESUMABLE-E2E-${RUN_ID}',
    'name': '断点上传隔离验收',
    'industryType': 'BUILDING_MEP',
    'projectStage': 'PREPARATION',
    'projectManagerName': 'isolated',
    'ownerOrgName': 'isolated',
    'assetSource': 'MANUAL',
}, ensure_ascii=False))
PY
)"
[[ "$(api_post "${TOKEN}" "/api/data-steward/assets/projects:lifecycle-create" "${PROJECT_BODY}" "${RUNTIME_DIR}/project-create.json")" == "200" ]] \
  || die "隔离项目生命周期创建失败"
PROJECT_ID="$(json_value "${RUNTIME_DIR}/project-create.json" "data.get('projectId', '')")"
[[ "${PROJECT_ID}" =~ ^[1-9][0-9]*$ && "$(json_value "${RUNTIME_DIR}/project-create.json" "data.get('storageWorkspaceStatus', '')")" == "CREATED" ]] \
  || die "隔离项目未创建对象主存逻辑根目录"
pass "验收项目通过生命周期建立对象主存逻辑根目录"

ROOT_DIRECTORY_ID="$(mysql_exec "SELECT root_directory_id FROM data_project_storage_workspaces WHERE project_id=${PROJECT_ID} AND deleted=0 LIMIT 1;")"
[[ "${ROOT_DIRECTORY_ID}" =~ ^[1-9][0-9]*$ ]] || die "隔离项目根目录台账无效"
mysql_exec "
UPDATE data_project_storage_workspaces
SET storage_mode = 'LEGACY_HYBRID', workspace_status = 'LEGACY_COMPATIBLE'
WHERE project_id = ${PROJECT_ID} AND deleted = 0;
UPDATE data_nas_directory_records
SET directory_mode = 'LEGACY_NAS'
WHERE project_id = ${PROJECT_ID} AND id = ${ROOT_DIRECTORY_ID} AND deleted = 0;
" >/dev/null
[[ "$(mysql_exec "SELECT COUNT(*) FROM data_project_storage_workspaces workspace JOIN data_nas_directory_records directory ON directory.id=workspace.root_directory_id AND directory.project_id=workspace.project_id WHERE workspace.project_id=${PROJECT_ID} AND workspace.storage_mode='LEGACY_HYBRID' AND workspace.workspace_status='LEGACY_COMPATIBLE' AND directory.directory_mode='LEGACY_NAS' AND workspace.deleted=0 AND directory.deleted=0;")" == "1" ]] \
  || die "隔离项目未形成历史目录投影形态"
pass "验收项目已转换为 LEGACY_HYBRID 历史目录投影形态"

[[ "$(api_get "${TOKEN}" "/api/data-steward/projects/${PROJECT_ID}/nas/write-trial?directoryPath=" "${RUNTIME_DIR}/projected-status.json")" == "200" ]] \
  || die "历史投影目录文件管理状态读取失败"
[[ "$(json_value "${RUNTIME_DIR}/projected-status.json" "data.get('objectPrimaryReady')")" == "False" \
    && "$(json_value "${RUNTIME_DIR}/projected-status.json" "data.get('canCreateDirectory')")" == "True" \
    && "$(json_value "${RUNTIME_DIR}/projected-status.json" "data.get('canUploadObject')")" == "True" ]] \
  || die "历史投影目录仍被工作区标签或项目角色错误阻断"
pass "历史投影目录按精确权限开放新建与对象上传，不要求物理目录可写"

[[ "$(api_post "${TOKEN}" "/api/data-steward/projects/${PROJECT_ID}/nas/directories" '{"parentPath":"","name":"platform-managed","confirmed":true}' "${RUNTIME_DIR}/logical-child.json")" == "200" ]] \
  || die "无法在历史投影目录下创建平台逻辑子目录"
[[ "$(mysql_exec "SELECT COUNT(*) FROM data_nas_directory_records WHERE project_id=${PROJECT_ID} AND parent_id=${ROOT_DIRECTORY_ID} AND relative_path='platform-managed' AND directory_mode='LOGICAL_OBJECT' AND status='ACTIVE' AND deleted=0;")" == "1" ]] \
  || die "新文件夹没有写入统一逻辑目录台账"
pass "历史投影目录下的新文件夹只写统一逻辑目录台账"

resolve_target() {
  local project="$1" output="$2"
  [[ "$(api_post "${TOKEN}" "/api/data-steward/projects/${project}/uploads/upload-targets:resolve" '{"directoryPath":""}' "${output}")" == "200" ]]
}

[[ "$(api_post "${TOKEN}" "/api/data-steward/projects/${PROJECT_ID}/uploads/upload-targets:resolve" '{"directoryPath":"platform-managed"}' "${RUNTIME_DIR}/root-target.json")" == "200" ]] \
  || die "平台逻辑子目录 opaque upload target 未返回"
ROOT_TARGET="$(json_value "${RUNTIME_DIR}/root-target.json" "data.get('targetDirectoryId', '')")"
[[ "${ROOT_TARGET}" == ldh_* || "${ROOT_TARGET}" == cdh_* ]] || die "上传目标不是 opaque logical directory ID"
pass "平台逻辑子目录仅以 opaque directory handle 暴露"

sha256() { shasum -a 256 "$1" | awk '{print $1}'; }

prepare_file() {
  local project="$1" file="$2" target="$3" request_key="$4" response="$5" relative_path="${6:-}" content_type="${7:-}"
  FILE_PATH="$file" TARGET_ID="$target" REQUEST_KEY="$request_key" RELATIVE_PATH="$relative_path" CONTENT_TYPE="$content_type" python3 - <<'PY' >"${response}.request"
import json
import mimetypes
import os
from pathlib import Path

path = Path(os.environ['FILE_PATH'])
digest = __import__('hashlib').sha256()
with path.open('rb') as stream:
    for chunk in iter(lambda: stream.read(1024 * 1024), b''):
        digest.update(chunk)
payload = {
    'idempotencyKey': os.environ['REQUEST_KEY'],
    'entries': [{
        'targetDirectoryId': os.environ['TARGET_ID'],
        'requestedRelativePath': os.environ['RELATIVE_PATH'] or None,
        'originalName': path.name,
        'contentType': os.environ['CONTENT_TYPE'] or mimetypes.guess_type(path.name)[0] or 'application/octet-stream',
        'declaredSizeBytes': path.stat().st_size,
        'declaredChecksum': digest.hexdigest(),
    }],
}
print(json.dumps(payload, ensure_ascii=False))
PY
  api_post "${TOKEN}" "/api/data-steward/projects/${project}/uploads" "$(cat "${response}.request")" "${response}"
}

session_id() { json_value "$1" "data.get('sessionId', '')"; }

store_part() {
  local project="$1" session="$2" file="$3" part="$4" content_type="$5" output="$6"
  local part_file="${RUNTIME_DIR}/part-${session}-${part}.bin"
  dd if="${file}" of="${part_file}" bs=33554432 skip=$((part - 1)) count=1 status=none
  local bytes checksum status
  bytes="$(stat -f '%z' "${part_file}")"
  checksum="$(sha256 "${part_file}")"
  status="$(curl -sS --connect-timeout 3 --max-time 180 -o "${output}" -w '%{http_code}' \
    -H "Authorization: Bearer ${TOKEN}" -H 'Content-Type: application/octet-stream' \
    -H "X-Upload-Content-Type: ${content_type}" -H "X-Upload-Part-Checksum: ${checksum}" \
    -H "Content-Length: ${bytes}" -X PUT --data-binary @"${part_file}" \
    "${BASE_URL}/api/data-steward/projects/${project}/uploads/${session}/entries/1/parts/${part}")"
  rm -f "${part_file}"
  [[ "${status}" == "200" ]]
}

finalize_entry() {
  local project="$1" session="$2" output="$3"
  api_post "${TOKEN}" "/api/data-steward/projects/${project}/uploads/${session}/entries/1:finalize" '{}' "${output}"
}

change_session() {
  local project="$1" session="$2" action="$3" output="$4"
  api_post "${TOKEN}" "/api/data-steward/projects/${project}/uploads/${session}:${action}" '{}' "${output}"
}

session_state() { json_value "$1" "data.get('state', '')"; }
entry_state() { json_value "$1" "data.get('state', '')"; }
session_entry_state() { json_value "$1" "data.get('entries', [{}])[0].get('state', '')"; }
error_code() { json_value "$1" "payload.get('code', '')"; }

dd if=/dev/zero of="${RUNTIME_DIR}/large.bin" bs=1048576 count=65 status=none
LARGE_CHECKSUM="$(sha256 "${RUNTIME_DIR}/large.bin")"
PREPARE_RESPONSE="${RUNTIME_DIR}/large-prepare.json"
[[ "$(prepare_file "${PROJECT_ID}" "${RUNTIME_DIR}/large.bin" "${ROOT_TARGET}" "large-${RUN_ID}" "${PREPARE_RESPONSE}")" == "200" ]] \
  || die "65MiB 分片会话创建失败"
LARGE_SESSION="$(session_id "${PREPARE_RESPONSE}")"
[[ -n "${LARGE_SESSION}" ]] || die "会话未返回 opaque session id"
pass "65MiB 文件创建统一 3 分片会话"

store_part "${PROJECT_ID}" "${LARGE_SESSION}" "${RUNTIME_DIR}/large.bin" 1 application/octet-stream "${RUNTIME_DIR}/large-part1.json" \
  || die "第一分片上传失败"
store_part "${PROJECT_ID}" "${LARGE_SESSION}" "${RUNTIME_DIR}/large.bin" 1 application/octet-stream "${RUNTIME_DIR}/large-part1-repeat.json" \
  || die "重复第一分片无法幂等确认"
[[ "$(json_value "${RUNTIME_DIR}/large-part1-repeat.json" "data.get('idempotent')")" == "True" ]] \
  || die "重复分片未返回幂等收据"
pass "重复分片只返回幂等收据，不重新写入"

[[ "$(change_session "${PROJECT_ID}" "${LARGE_SESSION}" pause "${RUNTIME_DIR}/large-paused.json")" == "200" && "$(session_state "${RUNTIME_DIR}/large-paused.json")" == "PAUSED" ]] \
  || die "上传会话暂停失败"
[[ "$(api_get "${TOKEN}" "/api/data-steward/projects/${PROJECT_ID}/uploads/${LARGE_SESSION}" "${RUNTIME_DIR}/large-resume-view.json")" == "200" ]] \
  || die "上传进度查询失败"
[[ "$(json_value "${RUNTIME_DIR}/large-resume-view.json" "data['entries'][0].get('receivedPartNumbers')")" == "[1]" ]] \
  || die "刷新后缺失分片收据不正确"
[[ "$(change_session "${PROJECT_ID}" "${LARGE_SESSION}" resume "${RUNTIME_DIR}/large-resumed.json")" == "200" && "$(session_state "${RUNTIME_DIR}/large-resumed.json")" == "UPLOADING" ]] \
  || die "上传会话恢复失败"
pass "暂停、刷新读取进度与恢复仅补传缺失分片"

store_part "${PROJECT_ID}" "${LARGE_SESSION}" "${RUNTIME_DIR}/large.bin" 2 application/octet-stream "${RUNTIME_DIR}/large-part2.json" \
  || die "第二分片上传失败"
store_part "${PROJECT_ID}" "${LARGE_SESSION}" "${RUNTIME_DIR}/large.bin" 3 application/octet-stream "${RUNTIME_DIR}/large-part3.json" \
  || die "第三分片上传失败"
[[ "$(finalize_entry "${PROJECT_ID}" "${LARGE_SESSION}" "${RUNTIME_DIR}/large-final.json")" == "200" && "$(entry_state "${RUNTIME_DIR}/large-final.json")" == "AVAILABLE" ]] \
  || die "大文件合并、扫描和提交失败"
pass "大文件经 MinIO 合并、ClamAV 和统一台账后才 AVAILABLE"

LARGE_FILE_ID="$(mysql_exec "SELECT target_file_id FROM data_file_upload_entries WHERE session_id='${LARGE_SESSION}' AND entry_ordinal=1;")"
[[ "${LARGE_FILE_ID}" =~ ^[1-9][0-9]*$ ]] || die "AVAILABLE 条目没有统一 file 台账引用"
[[ "$(mysql_exec "SELECT COUNT(*) FROM data_file_resources resource JOIN data_file_object_versions version ON version.file_id=resource.id AND version.active=1 AND version.deleted=0 JOIN data_storage_objects object ON object.id=version.storage_object_id AND object.deleted=0 WHERE resource.id=${LARGE_FILE_ID} AND resource.project_id=${PROJECT_ID} AND resource.source_type='USER_UPLOAD' AND resource.business_tag='RESUMABLE_UPLOAD' AND version.storage_state='OBJECT_STORED' AND version.checksum=object.checksum AND version.size_bytes=object.size_bytes;")" == "1" ]] \
  || die "提交后文件、active object version 与对象校验不一致"
[[ -z "$(find "${RUNTIME_DIR}/tmp" -type f -size +32M -print -quit)" ]] || die "应用临时目录出现完整大文件副本"
pass "统一文件台账、active object version 与对象摘要一致，应用未落完整文件"

[[ "$(api_post "${TOKEN}" "/api/data-steward/assets/files/${LARGE_FILE_ID}/access-tickets" '{"action":"DOWNLOAD"}' "${RUNTIME_DIR}/large-ticket.json")" == "200" ]] \
  || die "已提交文件无法签发下载票据"
LARGE_TICKET="$(json_value "${RUNTIME_DIR}/large-ticket.json" "data.get('ticket', '')")"
[[ -n "${LARGE_TICKET}" ]] || die "下载票据为空"
RANGE_STATUS="$(curl -sS --connect-timeout 3 --max-time 30 -D "${RUNTIME_DIR}/range.headers" -o "${RUNTIME_DIR}/range.bin" -w '%{http_code}' -H 'Range: bytes=0-1023' "${BASE_URL}/api/data-steward/assets/file-access/${LARGE_TICKET}")"
[[ "${RANGE_STATUS}" == "206" && "$(stat -f '%z' "${RUNTIME_DIR}/range.bin")" == "1024" && "$(head -c 1024 "${RUNTIME_DIR}/range.bin" | shasum -a 256 | awk '{print $1}')" == "$(head -c 1024 "${RUNTIME_DIR}/large.bin" | shasum -a 256 | awk '{print $1}')" ]] \
  || die "对象 Range 读取校验失败"
pass "已提交对象通过受控票据提供正确的 1KiB Range"

upload_single_part() {
  local project="$1" session="$2" file="$3" output="$4"
  store_part "${project}" "${session}" "${file}" 1 text/plain "${output}"
}

printf 'first immutable revision\n' >"${RUNTIME_DIR}/conflict.txt"
[[ "$(prepare_file "${PROJECT_ID}" "${RUNTIME_DIR}/conflict.txt" "${ROOT_TARGET}" "conflict-first-${RUN_ID}" "${RUNTIME_DIR}/conflict-first.json")" == "200" ]] || die "冲突基线会话创建失败"
CONFLICT_FIRST_SESSION="$(session_id "${RUNTIME_DIR}/conflict-first.json")"
upload_single_part "${PROJECT_ID}" "${CONFLICT_FIRST_SESSION}" "${RUNTIME_DIR}/conflict.txt" "${RUNTIME_DIR}/conflict-first-part.json" || die "冲突基线分片失败"
[[ "$(finalize_entry "${PROJECT_ID}" "${CONFLICT_FIRST_SESSION}" "${RUNTIME_DIR}/conflict-first-final.json")" == "200" && "$(entry_state "${RUNTIME_DIR}/conflict-first-final.json")" == "AVAILABLE" ]] || die "冲突基线提交失败"
CONFLICT_FILE_ID="$(mysql_exec "SELECT target_file_id FROM data_file_upload_entries WHERE session_id='${CONFLICT_FIRST_SESSION}' AND entry_ordinal=1;")"

printf 'candidate revision should skip\n' >"${RUNTIME_DIR}/conflict.txt"
[[ "$(prepare_file "${PROJECT_ID}" "${RUNTIME_DIR}/conflict.txt" "${ROOT_TARGET}" "conflict-skip-${RUN_ID}" "${RUNTIME_DIR}/conflict-skip.json")" == "200" ]] || die "跳过冲突会话创建失败"
CONFLICT_SKIP_SESSION="$(session_id "${RUNTIME_DIR}/conflict-skip.json")"
upload_single_part "${PROJECT_ID}" "${CONFLICT_SKIP_SESSION}" "${RUNTIME_DIR}/conflict.txt" "${RUNTIME_DIR}/conflict-skip-part.json" || die "跳过冲突分片失败"
[[ "$(finalize_entry "${PROJECT_ID}" "${CONFLICT_SKIP_SESSION}" "${RUNTIME_DIR}/conflict-waiting.json")" == "200" && "$(entry_state "${RUNTIME_DIR}/conflict-waiting.json")" == "WAITING_FOR_CONFLICT" ]] || die "同名冲突没有进入等待决策"
[[ "$(api_post "${TOKEN}" "/api/data-steward/projects/${PROJECT_ID}/uploads/${CONFLICT_SKIP_SESSION}/entries/1:conflict" '{"action":"SKIP"}' "${RUNTIME_DIR}/conflict-skipped.json")" == "200" && "$(entry_state "${RUNTIME_DIR}/conflict-skipped.json")" == "SKIPPED" ]] || die "同名跳过决策失败"
[[ "$(mysql_exec "SELECT COUNT(*) FROM data_file_revisions WHERE file_id=${CONFLICT_FILE_ID};")" == "1" ]] || die "跳过冲突意外创建新版本"
pass "同名跳过不会创建文件或新版本"

printf 'candidate revision should overwrite\n' >"${RUNTIME_DIR}/conflict.txt"
[[ "$(prepare_file "${PROJECT_ID}" "${RUNTIME_DIR}/conflict.txt" "${ROOT_TARGET}" "conflict-overwrite-${RUN_ID}" "${RUNTIME_DIR}/conflict-overwrite.json")" == "200" ]] || die "覆盖冲突会话创建失败"
CONFLICT_OVERWRITE_SESSION="$(session_id "${RUNTIME_DIR}/conflict-overwrite.json")"
upload_single_part "${PROJECT_ID}" "${CONFLICT_OVERWRITE_SESSION}" "${RUNTIME_DIR}/conflict.txt" "${RUNTIME_DIR}/conflict-overwrite-part.json" || die "覆盖冲突分片失败"
[[ "$(finalize_entry "${PROJECT_ID}" "${CONFLICT_OVERWRITE_SESSION}" "${RUNTIME_DIR}/conflict-overwrite-waiting.json")" == "200" && "$(entry_state "${RUNTIME_DIR}/conflict-overwrite-waiting.json")" == "WAITING_FOR_CONFLICT" ]] || die "覆盖冲突未等待明确选择"
[[ "$(api_post "${TOKEN}" "/api/data-steward/projects/${PROJECT_ID}/uploads/${CONFLICT_OVERWRITE_SESSION}/entries/1:conflict" '{"action":"OVERWRITE"}' "${RUNTIME_DIR}/conflict-overwritten.json")" == "200" && "$(entry_state "${RUNTIME_DIR}/conflict-overwritten.json")" == "AVAILABLE" ]] || die "覆盖未创建新不可变版本"
[[ "$(mysql_exec "SELECT COUNT(*) FROM data_file_revisions WHERE file_id=${CONFLICT_FILE_ID};")" == "2" ]] || die "覆盖没有保留两份不可变修订"
pass "同名覆盖创建新版本并保留旧修订"

printf 'cancel me\n' >"${RUNTIME_DIR}/cancel.txt"
[[ "$(prepare_file "${PROJECT_ID}" "${RUNTIME_DIR}/cancel.txt" "${ROOT_TARGET}" "cancel-${RUN_ID}" "${RUNTIME_DIR}/cancel-prepare.json")" == "200" ]] || die "取消会话创建失败"
CANCEL_SESSION="$(session_id "${RUNTIME_DIR}/cancel-prepare.json")"
[[ "$(change_session "${PROJECT_ID}" "${CANCEL_SESSION}" cancel "${RUNTIME_DIR}/cancelled.json")" == "200" && "$(session_state "${RUNTIME_DIR}/cancelled.json")" == "CANCELLED" ]] || die "取消会话失败"
if store_part "${PROJECT_ID}" "${CANCEL_SESSION}" "${RUNTIME_DIR}/cancel.txt" 1 text/plain "${RUNTIME_DIR}/cancel-after.json"; then
  die "取消会话仍接受新分片"
fi
pass "取消后不再接受分片，已提交文件不受影响"

cat >"${RUNTIME_DIR}/eicar.txt" <<'EOF'
X5O!P%@AP[4\PZX54(P^)7CC)7}$EICAR-STANDARD-ANTIVIRUS-TEST-FILE!$H+H*
EOF
[[ "$(prepare_file "${PROJECT_ID}" "${RUNTIME_DIR}/eicar.txt" "${ROOT_TARGET}" "eicar-${RUN_ID}" "${RUNTIME_DIR}/eicar-prepare.json")" == "200" ]] || die "EICAR 会话创建失败"
EICAR_SESSION="$(session_id "${RUNTIME_DIR}/eicar-prepare.json")"
upload_single_part "${PROJECT_ID}" "${EICAR_SESSION}" "${RUNTIME_DIR}/eicar.txt" "${RUNTIME_DIR}/eicar-part.json" || die "EICAR 分片上传失败"
[[ "$(finalize_entry "${PROJECT_ID}" "${EICAR_SESSION}" "${RUNTIME_DIR}/eicar-final.json")" == "422" && "$(error_code "${RUNTIME_DIR}/eicar-final.json")" == "UPLOAD_MALWARE_REJECTED" ]] || die "EICAR 未被 ClamAV 阻断"
[[ "$(mysql_exec "SELECT COUNT(*) FROM data_file_resources WHERE project_id=${PROJECT_ID} AND original_name='eicar.txt' AND deleted=0;")" == "0" ]] || die "恶意文件创建了可见台账"
pass "EICAR 被扫描拒绝且不会进入可见文件台账"

printf 'scanner unavailable must wait\n' >"${RUNTIME_DIR}/scanner-wait.txt"
[[ "$(prepare_file "${PROJECT_ID}" "${RUNTIME_DIR}/scanner-wait.txt" "${ROOT_TARGET}" "scanner-${RUN_ID}" "${RUNTIME_DIR}/scanner-prepare.json")" == "200" ]] || die "扫描不可用会话创建失败"
SCANNER_SESSION="$(session_id "${RUNTIME_DIR}/scanner-prepare.json")"
upload_single_part "${PROJECT_ID}" "${SCANNER_SESSION}" "${RUNTIME_DIR}/scanner-wait.txt" "${RUNTIME_DIR}/scanner-part.json" || die "扫描不可用分片失败"
docker stop "${CLAMAV_CONTAINER}" >/dev/null
[[ "$(finalize_entry "${PROJECT_ID}" "${SCANNER_SESSION}" "${RUNTIME_DIR}/scanner-final.json")" == "200" && "$(entry_state "${RUNTIME_DIR}/scanner-final.json")" == "SCANNING" ]] || die "扫描不可用未安全停留在 SCANNING"
[[ "$(mysql_exec "SELECT COUNT(*) FROM data_file_resources WHERE project_id=${PROJECT_ID} AND original_name='scanner-wait.txt' AND deleted=0;")" == "0" ]] || die "扫描不可用仍发布文件"
docker start "${CLAMAV_CONTAINER}" >/dev/null
wait_for_clamav || die "隔离 ClamAV 无法恢复"
pass "扫描不可用保持 SCANNING，不伪装为完成"

cat >"${RUNTIME_DIR}/shared-pipeline.ifc" <<'EOF'
ISO-10303-21;
HEADER;
FILE_DESCRIPTION(('ViewDefinition [CoordinationView]'),'2;1');
FILE_NAME('shared-pipeline.ifc','2026-08-10T00:00:00',(),(),'DataHub','DataHub','');
FILE_SCHEMA(('IFC4'));
ENDSEC;
DATA;
ENDSEC;
END-ISO-10303-21;
EOF
MODEL_JOB_COUNT_BEFORE="$(mysql_exec "SELECT COUNT(*) FROM visualization_bim_lw_jobs;")"
MODEL_ATTEMPT_COUNT_BEFORE="$(mysql_exec "SELECT COUNT(*) FROM visualization_bim_lw_attempts;")"
[[ "$(prepare_file "${PROJECT_ID}" "${RUNTIME_DIR}/shared-pipeline.ifc" "${ROOT_TARGET}" "model-${RUN_ID}" "${RUNTIME_DIR}/model-prepare.json" "" "application/ifc")" == "200" ]] \
  || die "模型未能通过统一分片上传创建会话"
MODEL_SESSION="$(session_id "${RUNTIME_DIR}/model-prepare.json")"
store_part "${PROJECT_ID}" "${MODEL_SESSION}" "${RUNTIME_DIR}/shared-pipeline.ifc" 1 application/ifc "${RUNTIME_DIR}/model-part.json" \
  || die "模型统一上传分片失败"
[[ "$(finalize_entry "${PROJECT_ID}" "${MODEL_SESSION}" "${RUNTIME_DIR}/model-final.json")" == "200" && "$(entry_state "${RUNTIME_DIR}/model-final.json")" == "AVAILABLE" ]] \
  || die "模型未能通过统一文件台账完成上传"
MODEL_FILE_ID="$(mysql_exec "SELECT target_file_id FROM data_file_upload_entries WHERE session_id='${MODEL_SESSION}' AND entry_ordinal=1;")"
MODEL_REVISION_ID="$(mysql_exec "SELECT target_revision_id FROM data_file_upload_entries WHERE session_id='${MODEL_SESSION}' AND entry_ordinal=1;")"
MODEL_OBJECT_VERSION_ID="$(mysql_exec "SELECT target_object_version_id FROM data_file_upload_entries WHERE session_id='${MODEL_SESSION}' AND entry_ordinal=1;")"
MODEL_ID="$(mysql_exec "SELECT id FROM data_model_integrations WHERE project_id=${PROJECT_ID} AND model_file_id=${MODEL_FILE_ID} AND deleted=0 AND delete_token=0;")"
[[ "${MODEL_FILE_ID}" =~ ^[1-9][0-9]*$ && "${MODEL_REVISION_ID}" =~ ^[1-9][0-9]*$ \
    && "${MODEL_OBJECT_VERSION_ID}" =~ ^[1-9][0-9]*$ && "${MODEL_ID}" =~ ^[1-9][0-9]*$ ]] \
  || die "模型上传缺少精确文件、修订、对象版本或模型身份"
[[ "$(mysql_exec "SELECT COUNT(*) FROM data_file_resources file JOIN data_file_revisions revision ON revision.project_id=file.project_id AND revision.file_id=file.id AND revision.id=${MODEL_REVISION_ID} JOIN data_file_revision_objects binding ON binding.project_id=file.project_id AND binding.file_id=file.id AND binding.revision_id=revision.id AND binding.object_version_id=${MODEL_OBJECT_VERSION_ID} AND binding.current_read=1 AND binding.retired_at IS NULL JOIN data_file_object_versions version ON version.file_id=file.id AND version.id=binding.object_version_id AND version.active=1 AND version.deleted=0 JOIN data_storage_objects object ON object.id=version.storage_object_id AND object.deleted=0 WHERE file.id=${MODEL_FILE_ID} AND file.project_id=${PROJECT_ID} AND file.file_kind='MODEL' AND revision.status='PROCESSING' AND version.storage_state='OBJECT_STORED' AND revision.checksum=version.checksum AND version.checksum=object.checksum AND revision.size_bytes=version.size_bytes AND version.size_bytes=object.size_bytes;")" == "1" ]] \
  || die "模型文件、PROCESSING 修订、active object version 与对象摘要不一致"
[[ "$(mysql_exec "SELECT COUNT(*) FROM data_model_integrations WHERE project_id=${PROJECT_ID} AND id=${MODEL_ID} AND published_revision_id IS NULL;")" == "1" ]] \
  || die "模型尚未生成 READY 产物却提前切换了发布修订"
[[ "$(mysql_exec "SELECT COUNT(*) FROM data_asset_events WHERE project_id=${PROJECT_ID} AND event_type='MODEL' AND aggregate_type='MODEL_INTEGRATION' AND aggregate_id='${MODEL_ID}' AND action_code='model.lightweight.requested' AND JSON_UNQUOTE(JSON_EXTRACT(payload_json, '$.fileId'))='${MODEL_FILE_ID}' AND JSON_UNQUOTE(JSON_EXTRACT(payload_json, '$.revisionId'))='${MODEL_REVISION_ID}' AND JSON_UNQUOTE(JSON_EXTRACT(payload_json, '$.objectVersionId'))='${MODEL_OBJECT_VERSION_ID}';")" == "1" ]] \
  || die "轻量化请求未精确绑定模型文件、修订与对象版本"
pass "模型复用统一上传和对象台账，并以精确版本进入轻量化请求链"

[[ "$(api_post "${TOKEN}" "/api/data-steward/assets/files/${MODEL_FILE_ID}/access-tickets" '{"action":"DOWNLOAD"}' "${RUNTIME_DIR}/model-ticket.json")" == "200" ]] \
  || die "模型上传后无法签发统一下载票据"
MODEL_TICKET="$(json_value "${RUNTIME_DIR}/model-ticket.json" "data.get('ticket', '')")"
MODEL_RANGE_STATUS="$(curl -sS --connect-timeout 3 --max-time 30 -o "${RUNTIME_DIR}/model-range.bin" -w '%{http_code}' -H 'Range: bytes=0-12' "${BASE_URL}/api/data-steward/assets/file-access/${MODEL_TICKET}")"
[[ "${MODEL_RANGE_STATUS}" == "206" && "$(stat -f '%z' "${RUNTIME_DIR}/model-range.bin")" == "13" \
    && "$(cat "${RUNTIME_DIR}/model-range.bin")" == "ISO-10303-21;" ]] \
  || die "模型对象上传后不能通过同一受控 Range 链读取"
pass "模型上传完成后立即可下载和 Range 读取，不等待轻量化产物"

cat >>"${RUNTIME_DIR}/shared-pipeline.ifc" <<'EOF'
/* uploaded revision V2 */
EOF
[[ "$(prepare_file "${PROJECT_ID}" "${RUNTIME_DIR}/shared-pipeline.ifc" "${ROOT_TARGET}" "model-v2-${RUN_ID}" "${RUNTIME_DIR}/model-v2-prepare.json" "" "application/ifc")" == "200" ]] \
  || die "模型 V2 未能复用统一上传会话"
MODEL_V2_SESSION="$(session_id "${RUNTIME_DIR}/model-v2-prepare.json")"
store_part "${PROJECT_ID}" "${MODEL_V2_SESSION}" "${RUNTIME_DIR}/shared-pipeline.ifc" 1 application/ifc "${RUNTIME_DIR}/model-v2-part.json" \
  || die "模型 V2 分片上传失败"
[[ "$(finalize_entry "${PROJECT_ID}" "${MODEL_V2_SESSION}" "${RUNTIME_DIR}/model-v2-waiting.json")" == "200" && "$(entry_state "${RUNTIME_DIR}/model-v2-waiting.json")" == "WAITING_FOR_CONFLICT" ]] \
  || die "模型同名 V2 未等待明确覆盖选择"
[[ "$(api_post "${TOKEN}" "/api/data-steward/projects/${PROJECT_ID}/uploads/${MODEL_V2_SESSION}/entries/1:conflict" '{"action":"OVERWRITE"}' "${RUNTIME_DIR}/model-v2-final.json")" == "200" && "$(entry_state "${RUNTIME_DIR}/model-v2-final.json")" == "AVAILABLE" ]] \
  || die "模型同名覆盖未创建新版本"
MODEL_V2_FILE_ID="$(mysql_exec "SELECT target_file_id FROM data_file_upload_entries WHERE session_id='${MODEL_V2_SESSION}' AND entry_ordinal=1;")"
MODEL_V2_REVISION_ID="$(mysql_exec "SELECT target_revision_id FROM data_file_upload_entries WHERE session_id='${MODEL_V2_SESSION}' AND entry_ordinal=1;")"
MODEL_V2_OBJECT_VERSION_ID="$(mysql_exec "SELECT target_object_version_id FROM data_file_upload_entries WHERE session_id='${MODEL_V2_SESSION}' AND entry_ordinal=1;")"
[[ "${MODEL_V2_FILE_ID}" == "${MODEL_FILE_ID}" && "${MODEL_V2_REVISION_ID}" != "${MODEL_REVISION_ID}" \
    && "${MODEL_V2_OBJECT_VERSION_ID}" != "${MODEL_OBJECT_VERSION_ID}" ]] \
  || die "模型 V2 未保持同一文件身份或未创建新修订/对象版本"
[[ "$(mysql_exec "SELECT COUNT(*) FROM data_model_integrations WHERE project_id=${PROJECT_ID} AND id=${MODEL_ID} AND model_file_id=${MODEL_FILE_ID} AND version_no='V2' AND deleted=0;")" == "1" \
    && "$(mysql_exec "SELECT COUNT(*) FROM data_file_revisions WHERE project_id=${PROJECT_ID} AND file_id=${MODEL_FILE_ID};")" == "2" \
    && "$(mysql_exec "SELECT COUNT(*) FROM data_file_object_versions WHERE file_id=${MODEL_FILE_ID} AND deleted=0;")" == "2" \
    && "$(mysql_exec "SELECT COUNT(*) FROM data_file_object_versions WHERE file_id=${MODEL_FILE_ID} AND active=1 AND id=${MODEL_V2_OBJECT_VERSION_ID};")" == "1" ]] \
  || die "模型 V2 没有保留唯一模型身份和两份不可变版本"
[[ "$(mysql_exec "SELECT COUNT(*) FROM data_asset_events WHERE project_id=${PROJECT_ID} AND aggregate_type='MODEL_INTEGRATION' AND aggregate_id='${MODEL_ID}' AND action_code='model.lightweight.requested' AND JSON_UNQUOTE(JSON_EXTRACT(payload_json, '$.revisionId'))='${MODEL_V2_REVISION_ID}' AND JSON_UNQUOTE(JSON_EXTRACT(payload_json, '$.objectVersionId'))='${MODEL_V2_OBJECT_VERSION_ID}';")" == "1" ]] \
  || die "模型 V2 轻量化请求没有绑定新修订和对象版本"
pass "同名模型覆盖沿用文件与模型身份，并创建不可变 V2 后重新请求轻量化"

[[ "$(mysql_exec "SELECT COUNT(*) FROM visualization_bim_lw_jobs;")" == "${MODEL_JOB_COUNT_BEFORE}" \
    && "$(mysql_exec "SELECT COUNT(*) FROM visualization_bim_lw_attempts;")" == "${MODEL_ATTEMPT_COUNT_BEFORE}" ]] \
  || die "上传请求绕过准入闸门直接创建了 BIM-LW job/attempt"
pass "BIM-LW Worker/Retry 保持关闭，上传不会绕过准入直接启动转换"

LIMIT_BODY="$(python3 - <<PY
import json
print(json.dumps({'idempotencyKey': 'limit-${RUN_ID}', 'entries': [{'targetDirectoryId': '${ROOT_TARGET}', 'originalName': 'too-large.bin', 'contentType': 'application/octet-stream', 'declaredSizeBytes': 21 * 1024 * 1024 * 1024, 'declaredChecksum': 'b'*64}]}))
PY
)"
[[ "$(api_post "${TOKEN}" "/api/data-steward/projects/${PROJECT_ID}/uploads" "${LIMIT_BODY}" "${RUNTIME_DIR}/limit-reject.json")" == "413" && "$(error_code "${RUNTIME_DIR}/limit-reject.json")" == "UPLOAD_FILE_SIZE_LIMIT_EXCEEDED" ]] || die "20GiB 单文件限制未关闭失败"
pass "20GiB 单文件限制通过声明尺寸关闭失败"

login_employee() {
  curl -sS --connect-timeout 3 --max-time 30 -o "${RUNTIME_DIR}/employee-login.json" -w '%{http_code}' -H 'Content-Type: application/json' -X POST -d '{"username":"delivery.engineer","password":"Engineer@123"}' "${BASE_URL}/api/core/auth/login"
}
[[ "$(login_employee)" == "200" ]] || die "隔离普通员工登录失败"
EMPLOYEE_TOKEN="$(json_value "${RUNTIME_DIR}/employee-login.json" "data.get('accessToken', '')")"
CROSS_BODY="$(python3 - <<PY
import json
print(json.dumps({'idempotencyKey': 'cross-${RUN_ID}', 'entries': [{'targetDirectoryId': '${ROOT_TARGET}', 'originalName': 'cross.txt', 'contentType': 'text/plain', 'declaredSizeBytes': 1, 'declaredChecksum': 'c'*64}]}))
PY
)"
CROSS_STATUS="$(curl -sS --connect-timeout 3 --max-time 30 -o "${RUNTIME_DIR}/cross-reject.json" -w '%{http_code}' -H "Authorization: Bearer ${EMPLOYEE_TOKEN}" -H 'Content-Type: application/json' -X POST -d "${CROSS_BODY}" "${BASE_URL}/api/data-steward/projects/${PROJECT_ID}/uploads")"
[[ "${CROSS_STATUS}" == "403" || "${CROSS_STATUS}" == "404" ]] || die "跨项目 opaque target 未关闭失败"
pass "跨项目目录、会话和资源归属被逐次拒绝"

COLLAB_COOKIE="${RUNTIME_DIR}/collab.cookies"
COLLAB_LOGIN="${RUNTIME_DIR}/collab-login.json"
COLLAB_ENTER="${RUNTIME_DIR}/collab-enter.json"
COLLAB_ORIGIN="${BASE_URL}"
COLLAB_LOGIN_STATUS="$(curl -sS --connect-timeout 3 --max-time 30 \
  -c "${COLLAB_COOKIE}" -o "${COLLAB_LOGIN}" -w '%{http_code}' \
  -H 'Content-Type: application/json' -H "Origin: ${COLLAB_ORIGIN}" \
  -d '{"loginName":"admin","password":"123456"}' \
  "${BASE_URL}/api/collaboration/auth/password-login")"
[[ "${COLLAB_LOGIN_STATUS}" == "200" ]] || die "隔离 Collab 管理员登录失败"
COLLAB_CSRF="$(json_value "${COLLAB_LOGIN}" "data.get('csrfToken', '')")"
[[ -n "${COLLAB_CSRF}" ]] || die "隔离 Collab 登录未返回 CSRF"
COLLAB_ENTER_STATUS="$(curl -sS --connect-timeout 3 --max-time 30 \
  -b "${COLLAB_COOKIE}" -o "${COLLAB_ENTER}" -w '%{http_code}' -X POST \
  -H "Origin: ${COLLAB_ORIGIN}" -H "X-CSRF-Token: ${COLLAB_CSRF}" \
  "${BASE_URL}/api/collaboration/projects/${PROJECT_ID}:enter")"
[[ "${COLLAB_ENTER_STATUS}" == "200" ]] || die "隔离 Collab 项目进入失败"
curl -sS --connect-timeout 3 --max-time 30 \
  -b "${COLLAB_COOKIE}" \
  "${BASE_URL}/api/collaboration/projects/${PROJECT_ID}/files-v2/root?limit=1" \
  >"${RUNTIME_DIR}/collab-root.json"
COLLAB_ROOT_ID="$(json_value "${RUNTIME_DIR}/collab-root.json" "data['currentDirectoryAccess']['identity']['directoryId']")"
COLLAB_ROOT_VERSION="$(json_value "${RUNTIME_DIR}/collab-root.json" "data['currentDirectoryAccess']['rowVersion']")"
CFM_BASE_URL="${BASE_URL}" \
CFM_PROJECT_ID="${PROJECT_ID}" \
CFM_ROOT_DIRECTORY_ID="${COLLAB_ROOT_ID}" \
CFM_ROOT_ROW_VERSION="${COLLAB_ROOT_VERSION}" \
CFM_WORKSPACE_TOKEN="" \
CFM_CSRF_TOKEN="${COLLAB_CSRF}" \
CFM_COOKIE_FILE="${COLLAB_COOKIE}" \
CFM_ORIGIN="${COLLAB_ORIGIN}" \
CFM_RUN_ID="${RUN_ID}" \
python3 "${ROOT_DIR}/scripts/dev/check-collaboration-file-manager-m2-http.py" \
  >"${RUNTIME_DIR}/collab-m2-http.log"
cat "${RUNTIME_DIR}/collab-m2-http.log"
pass "Collab M2 真实 HTTP 链复用同一 MySQL/MinIO/ClamAV"

(cd "${ROOT_DIR}/packages/platform-contracts" \
  && PLATFORM_OPENAPI_URL="${BASE_URL}/v3/api-docs" pnpm generate \
  && pnpm check:generated >"${RUNTIME_DIR}/contract-check.log" 2>&1) \
  || { cat "${RUNTIME_DIR}/contract-check.log" >&2; die "共享 TypeScript 上传契约未与 18184 OpenAPI 同步"; }
pass "共享 TypeScript 上传契约与 18184 OpenAPI 同步"

! rg -n -i 'nas://|object_key|storage_uri|access-key|secret-key|password=' "${RUNTIME_DIR}/candidate.log" "${RUNTIME_DIR}"/*.json >/dev/null 2>&1 || die "候选 API 或日志泄露了底层定位或凭据"
pass "候选 API 记录与日志未暴露 NAS/对象定位或凭据"

SUCCESS=true
