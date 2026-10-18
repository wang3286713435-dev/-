#!/usr/bin/env bash
# Candidate-only acceptance for WeChat general file uploads. All mutable
# infrastructure is isolated and removed when the run finishes.
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "$0")/../.." && pwd)"
SOURCE_JAR="${APP_JAR:-${ROOT_DIR}/backend/delivery-app/target/delivery-app-1.0.0-SNAPSHOT.jar}"
PORT="${CANDIDATE_PORT:-18184}"
BASE_URL="http://127.0.0.1:${PORT}"
RUN_ID="$(date +%Y%m%d-%H%M%S)-$$"
RUNTIME_DIR="${GENERAL_UPLOAD_RUNTIME_DIR:-${HOME}/.zhuoyu-delivery/candidates/general-upload-${RUN_ID}}"
MYSQL_CONTAINER="zhuoyu-general-upload-mysql-${RUN_ID}"
MINIO_CONTAINER="zhuoyu-general-upload-minio-${RUN_ID}"
CLAMAV_CONTAINER="zhuoyu-general-upload-clamav-${RUN_ID}"
MYSQL_PORT="$((34000 + ($$ % 700)))"
MINIO_PORT="$((25000 + ($$ % 700)))"
CLAMAV_PORT="$((27000 + ($$ % 700)))"
MYSQL_IMAGE="${MYSQL_IMAGE:-mysql:8.4}"
MINIO_IMAGE="${MINIO_IMAGE:-minio/minio:RELEASE.2025-04-22T22-12-26Z}"
MINIO_MC_IMAGE="${MINIO_MC_IMAGE:-minio/mc:RELEASE.2025-04-16T18-13-26Z}"
CLAMAV_IMAGE="${CLAMAV_IMAGE:-clamav/clamav-debian@sha256:a73435b0fa51886e9e6dd1881656023ba9dce756e055f23981270badbb8ca3d7}"
DB_NAME="general_upload_${RUN_ID//[^A-Za-z0-9]/_}"
DB_USER="general_upload_user"
DB_ROOT_PASSWORD="$(openssl rand -hex 24)"
DB_PASSWORD="$(openssl rand -hex 24)"
JWT_SECRET="$(openssl rand -hex 32)"
MINIO_ACCESS_KEY="general$(openssl rand -hex 6)"
MINIO_SECRET_KEY="$(openssl rand -hex 24)"
MINIO_BUCKET="general-upload-${RUN_ID//[^a-zA-Z0-9]/-}"
EXPECTED_FLYWAY_VERSION="103"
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

require_command() {
  command -v "$1" >/dev/null 2>&1 || die "missing command: $1"
}

for command in awk curl docker grep lsof openssl python3 rg sed shasum unzip; do
  require_command "${command}"
done

listener_pid() {
  lsof -nP -tiTCP:"$1" -sTCP:LISTEN 2>/dev/null | head -n 1 || true
}

process_jar() {
  PID_VALUE="$1" python3 - <<'PY'
import os, shlex, subprocess
parts = shlex.split(subprocess.check_output(
    ['ps', '-p', os.environ['PID_VALUE'], '-o', 'command='], text=True).strip())
print(parts[parts.index('-jar') + 1])
PY
}

json_value() {
  JSON_FILE="$1" JSON_EXPR="$2" python3 - <<'PY'
import json, os
payload = json.load(open(os.environ['JSON_FILE'], encoding='utf-8'))
print(eval(os.environ['JSON_EXPR'], {'__builtins__': {}}, {
    'payload': payload, 'data': payload.get('data')
}))
PY
}

error_code() {
  JSON_FILE="$1" python3 - <<'PY'
import json, os
payload = json.load(open(os.environ['JSON_FILE'], encoding='utf-8'))
data = payload.get('data')
print(payload.get('code') or payload.get('errorCode') or (
    data.get('code') if isinstance(data, dict) else ''
))
PY
}

mysql_exec() {
  docker exec -e MYSQL_PWD="${DB_ROOT_PASSWORD}" "${MYSQL_CONTAINER}" \
    mysql --protocol=TCP -h127.0.0.1 --default-character-set=utf8mb4 \
    -uroot -N -B "${DB_NAME}" -e "$1"
}

wait_for_mysql() {
  for _ in {1..120}; do
    docker exec -e MYSQL_PWD="${DB_ROOT_PASSWORD}" "${MYSQL_CONTAINER}" \
      mysqladmin --protocol=TCP -h127.0.0.1 -uroot ping --silent \
      >/dev/null 2>&1 && return 0
    sleep 1
  done
  return 1
}

wait_for_minio() {
  for _ in {1..120}; do
    curl -fsS --connect-timeout 2 --max-time 3 \
      "http://127.0.0.1:${MINIO_PORT}/minio/health/ready" >/dev/null 2>&1 \
      && return 0
    sleep 1
  done
  return 1
}

clamav_ping() {
  CLAMAV_PORT_VALUE="${CLAMAV_PORT}" python3 - <<'PY'
import os, socket
with socket.create_connection(('127.0.0.1', int(os.environ['CLAMAV_PORT_VALUE'])), 2) as sock:
    sock.settimeout(3)
    sock.sendall(b'zPING\0')
    assert b'PONG' in sock.recv(64)
PY
}

wait_for_clamav() {
  for _ in {1..300}; do
    clamav_ping >/dev/null 2>&1 && return 0
    sleep 1
  done
  return 1
}

wait_for_health() {
  for _ in {1..180}; do
    curl -fsS --connect-timeout 2 --max-time 5 "${BASE_URL}/actuator/health" \
      2>/dev/null | grep -q '"status":"UP"' && return 0
    [[ -n "${CANDIDATE_PID}" ]] \
      && ! kill -0 "${CANDIDATE_PID}" >/dev/null 2>&1 && return 1
    sleep 1
  done
  return 1
}

stop_candidate() {
  local pid="${1:-}"
  [[ "${pid}" =~ ^[1-9][0-9]*$ ]] || return 0
  kill -0 "${pid}" >/dev/null 2>&1 || return 0
  [[ "$(ps -p "${pid}" -o command= 2>/dev/null || true)" == *"${RUNTIME_DIR}/delivery-app.jar"* ]] \
    || return 1
  kill "${pid}" >/dev/null 2>&1 || true
  for _ in {1..40}; do
    kill -0 "${pid}" >/dev/null 2>&1 || return 0
    sleep 0.25
  done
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
    fail "acceptance stopped before all assertions completed (exit=${result})"
  fi
  stop_candidate "${CANDIDATE_PID}" || true
  docker rm -f "${MYSQL_CONTAINER}" "${MINIO_CONTAINER}" "${CLAMAV_CONTAINER}" \
    >/dev/null 2>&1 || true
  rm -rf "${RUNTIME_DIR}"
  if formal_unchanged; then
    pass "formal 8080 PID/JAR/SHA stayed unchanged"
  else
    fail "formal 8080 fingerprint changed"
    result=1
  fi
  printf '\nGeneral upload isolated acceptance: PASS=%s FAIL=%s\n' "${PASS}" "${FAIL}"
  [[ "${FAIL}" -eq 0 ]] || result=1
  exit "${result}"
}
trap cleanup EXIT

[[ -f "${SOURCE_JAR}" ]] || die "candidate JAR is missing"
[[ -z "$(listener_pid "${PORT}")" ]] || die "candidate port ${PORT} is occupied"
FORMAL_PID="$(listener_pid 8080)"
[[ "${FORMAL_PID}" =~ ^[1-9][0-9]*$ ]] || die "formal 8080 is not listening"
FORMAL_JAR="$(process_jar "${FORMAL_PID}")"
FORMAL_JAR_SHA="$(shasum -a 256 "${FORMAL_JAR}" | awk '{print $1}')"
curl -fsS --connect-timeout 2 --max-time 5 \
  http://127.0.0.1:8080/actuator/health | grep -q '"status":"UP"' \
  || die "formal health is not UP"
pass "formal 8080 fingerprint frozen"

mkdir -p "${RUNTIME_DIR}/tmp" "${RUNTIME_DIR}/samples"
chmod 700 "${RUNTIME_DIR}"
cp "${SOURCE_JAR}" "${RUNTIME_DIR}/delivery-app.jar"

docker run -d --name "${MYSQL_CONTAINER}" -p "127.0.0.1:${MYSQL_PORT}:3306" \
  -e "MYSQL_ROOT_PASSWORD=${DB_ROOT_PASSWORD}" "${MYSQL_IMAGE}" \
  --log-bin-trust-function-creators=1 >/dev/null
wait_for_mysql || die "isolated MySQL did not become ready"
docker exec -e MYSQL_PWD="${DB_ROOT_PASSWORD}" "${MYSQL_CONTAINER}" \
  mysql --protocol=TCP -h127.0.0.1 -uroot -e \
  "CREATE DATABASE \`${DB_NAME}\` CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci;
   CREATE USER '${DB_USER}'@'%' IDENTIFIED BY '${DB_PASSWORD}';
   GRANT ALL ON \`${DB_NAME}\`.* TO '${DB_USER}'@'%';" >/dev/null
pass "isolated MySQL 8.4 schema ready"

docker run -d --name "${MINIO_CONTAINER}" -p "127.0.0.1:${MINIO_PORT}:9000" \
  -e "MINIO_ROOT_USER=${MINIO_ACCESS_KEY}" -e "MINIO_ROOT_PASSWORD=${MINIO_SECRET_KEY}" \
  "${MINIO_IMAGE}" server /data >/dev/null
wait_for_minio || die "isolated MinIO did not become ready"
docker run --rm --network "container:${MINIO_CONTAINER}" \
  -e "MINIO_ACCESS_KEY=${MINIO_ACCESS_KEY}" -e "MINIO_SECRET_KEY=${MINIO_SECRET_KEY}" \
  -e "MINIO_BUCKET=${MINIO_BUCKET}" --entrypoint /bin/sh "${MINIO_MC_IMAGE}" -c \
  'mc alias set isolated http://127.0.0.1:9000 "$MINIO_ACCESS_KEY" "$MINIO_SECRET_KEY" >/dev/null && mc mb --ignore-existing "isolated/$MINIO_BUCKET" >/dev/null && mc version enable "isolated/$MINIO_BUCKET" >/dev/null'
pass "isolated versioned MinIO bucket ready"

docker run -d --name "${CLAMAV_CONTAINER}" -p "127.0.0.1:${CLAMAV_PORT}:3310" \
  -e CLAMAV_NO_FRESHCLAMD=true \
  -e CLAMD_CONF_StreamMaxLength=110M \
  -e CLAMD_CONF_MaxFileSize=110M \
  -e CLAMD_CONF_MaxScanSize=110M \
  "${CLAMAV_IMAGE}" >/dev/null
wait_for_clamav || die "isolated ClamAV did not become ready"
pass "isolated ClamAV ready"

cat >"${RUNTIME_DIR}/candidate.properties" <<EOF
server.port=${PORT}
spring.datasource.url=jdbc:mysql://127.0.0.1:${MYSQL_PORT}/${DB_NAME}?useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=UTC&characterEncoding=utf8
spring.datasource.username=${DB_USER}
spring.datasource.password=${DB_PASSWORD}
spring.flyway.enabled=true
spring.flyway.clean-disabled=true
spring.flyway.validate-on-migrate=true
spring.task.scheduling.enabled=false
spring.servlet.multipart.max-file-size=100MB
spring.servlet.multipart.max-request-size=101MB
delivery.security.jwt.secret=${JWT_SECRET}
delivery.mobile.enabled=true
delivery.mobile.upload.enabled=true
delivery.mobile.registration.enabled=false
delivery.mobile.viewer.enabled=false
delivery.mobile.development-password-login.enabled=false
delivery.mobile.upload.scanner-mode=CLAMAV
delivery.mobile.upload.require-external-scanner=true
delivery.mobile.upload.clamav.host=127.0.0.1
delivery.mobile.upload.clamav.port=${CLAMAV_PORT}
delivery.mobile.upload.clamav.read-timeout-millis=180000
delivery.mobile.upload.temporary-directory=${RUNTIME_DIR}/tmp
delivery.storage.minio.enabled=true
delivery.storage.minio.endpoint=http://127.0.0.1:${MINIO_PORT}
delivery.storage.minio.access-key=${MINIO_ACCESS_KEY}
delivery.storage.minio.secret-key=${MINIO_SECRET_KEY}
delivery.storage.minio.default-bucket=${MINIO_BUCKET}
delivery.storage.s3-compatible.enabled=false
delivery.storage.read-policy.object-first-enabled=true
delivery.storage.read-policy.nas-fallback-enabled=false
delivery.asset.nas-scan-patrol.enabled=false
delivery.asset.job-worker.enabled=false
delivery.storage.objectification.queue-worker.enabled=false
delivery.storage.objectification.integrity-sweep.enabled=false
delivery.storage.high-confidence-governance.auto-apply-enabled=false
delivery.file-upload.cleanup.enabled=false
delivery.bim-lw.activation-worker.enabled=false
delivery.bim-lw.retry.enabled=false
delivery.bim-lw.remote-gateway.enabled=false
delivery.bim-lw.submission.enabled=false
delivery.notification.data-steward.enabled=false
delivery.remote-download.enabled=false
delivery.feishu.bitable.enabled=false
EOF
chmod 600 "${RUNTIME_DIR}/candidate.properties"

java -Djava.io.tmpdir="${RUNTIME_DIR}/tmp" -jar "${RUNTIME_DIR}/delivery-app.jar" \
  --spring.config.additional-location="file:${RUNTIME_DIR}/candidate.properties" \
  >"${RUNTIME_DIR}/candidate.log" 2>&1 &
CANDIDATE_PID=$!
wait_for_health || { tail -n 160 "${RUNTIME_DIR}/candidate.log" >&2 || true; die "18184 candidate failed health"; }
[[ "$(process_jar "$(listener_pid "${PORT}")")" == "${RUNTIME_DIR}/delivery-app.jar" ]] \
  || die "18184 listener is not the candidate JAR"
pass "candidate JAR healthy on 18184"

[[ "$(mysql_exec "SELECT MAX(CAST(version AS UNSIGNED)) FROM flyway_schema_history WHERE success=1;")" == "${EXPECTED_FLYWAY_VERSION}" ]] \
  || die "fresh V1 to V103 migration did not complete"
[[ "$(mysql_exec "SELECT COUNT(*) FROM flyway_schema_history WHERE success=0;")" == "0" ]] \
  || die "Flyway recorded failed migrations"
pass "fresh V1 to V103 completed with zero failed migrations"

PROJECT_ID="1"
USER_ID="2"
[[ "$(mysql_exec "SELECT COUNT(*) FROM core_projects WHERE id=${PROJECT_ID} AND status='ACTIVE' AND deleted=0;")" == "1" ]] \
  || die "isolated project fixture is missing"
[[ "$(mysql_exec "SELECT COUNT(*) FROM core_user_project_roles grant_row JOIN core_roles role ON role.id=grant_row.role_id JOIN core_role_permissions role_permission ON role_permission.role_id=role.id AND role_permission.deleted=0 JOIN core_permissions permission ON permission.id=role_permission.permission_id AND permission.deleted=0 WHERE grant_row.user_id=${USER_ID} AND grant_row.project_id=${PROJECT_ID} AND grant_row.deleted=0 AND permission.code='DATA_STEWARD_FIELD_UPLOAD';")" -ge 1 ]] \
  || die "isolated employee lacks upload permission"

MOBILE_TOKEN="$(openssl rand -hex 24)"
MOBILE_ACCESS_HASH="$(RAW_TOKEN="${MOBILE_TOKEN}" python3 - <<'PY'
import base64, hashlib, os
print(base64.urlsafe_b64encode(hashlib.sha256(os.environ['RAW_TOKEN'].encode()).digest()).decode().rstrip('='))
PY
)"
MOBILE_REFRESH_HASH="$(openssl rand -base64 32 | tr '+/' '-_' | tr -d '=\n' | cut -c1-43)"
USER_AUTH_VERSION="$(mysql_exec "SELECT auth_version FROM core_users WHERE id=${USER_ID};")"
mysql_exec "INSERT INTO mobile_device_sessions (
 user_id,user_auth_version,device_id,platform,access_token_hash,refresh_token_hash,
 access_expires_at,refresh_expires_at,current_project_id,status
) VALUES (${USER_ID},${USER_AUTH_VERSION},'general-upload-${RUN_ID}','WECHAT',
 '${MOBILE_ACCESS_HASH}','${MOBILE_REFRESH_HASH}',DATE_ADD(NOW(),INTERVAL 2 HOUR),
 DATE_ADD(NOW(),INTERVAL 1 DAY),${PROJECT_ID},'ACTIVE');" >/dev/null
pass "temporary isolated mobile session ready"

python3 - "${RUNTIME_DIR}/samples" <<'PY'
import base64, os, pathlib, struct, sys, zipfile
root = pathlib.Path(sys.argv[1])
def office(name, entries):
    with zipfile.ZipFile(root / name, 'w', zipfile.ZIP_DEFLATED) as z:
        z.writestr('[Content_Types].xml', '<Types/>')
        for path, value in entries.items(): z.writestr(path, value)
office('sample.docx', {'word/document.xml': '<document>docx</document>'})
office('sample.xlsx', {'xl/workbook.xml': '<workbook>xlsx</workbook>'})
office('sample.pptx', {'ppt/presentation.xml': '<presentation>pptx</presentation>'})
with zipfile.ZipFile(root / 'sample.zip', 'w', zipfile.ZIP_DEFLATED) as z:
    z.writestr('readme.txt', 'zip fixture')
(root / 'sample.pdf').write_bytes(b'%PDF-1.7\n1 0 obj\n<<>>\nendobj\n%%EOF\n')
(root / 'sample.txt').write_text('wechat general upload fixture\n', encoding='utf-8')
(root / 'sample.rvt').write_bytes(bytes.fromhex('d0cf11e0a1b11ae1') + b'RVT fixture')
(root / 'sample.bin').write_bytes(bytes(range(1, 64)))
(root / 'sample.exe').write_bytes(b'MZ' + b'clean executable archive fixture')
(root / 'legacy.pdf').write_bytes(b'%PDF-1.7\nlegacy pdf\n%%EOF\n')
(root / 'photo.png').write_bytes(base64.b64decode(
    'iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mNk+A8AAQUBAScY42YAAAAASUVORK5CYII='
))
(root / 'mismatch.pdf').write_text('this is not a pdf', encoding='utf-8')
(root / 'eicar.txt').write_text('X5O!P%@AP[4\\PZX54(P^)7CC)7}$EICAR-STANDARD-ANTIVIRUS-TEST-FILE!$H+H*', encoding='ascii')
with open(root / 'exact-100mb.bin', 'wb') as stream:
    stream.seek(100 * 1024 * 1024 - 1); stream.write(b'X')
with open(root / 'over-100mb.bin', 'wb') as stream:
    stream.seek(100 * 1024 * 1024); stream.write(b'X')
PY

upload_file() {
  local file="$1" original="$2" batch="$3" size="$4" index="$5" key="$6" out="$7"
  curl -sS --connect-timeout 3 --max-time 240 -o "${out}" -w '%{http_code}' \
    -H "Authorization: Bearer ${MOBILE_TOKEN}" -H "Idempotency-Key: ${key}" \
    -X POST -F "file=@${file};type=application/octet-stream;filename=wx-temp.bin" \
    -F "originalFileName=${original}" -F "description=isolated acceptance" \
    -F "batchId=${batch}" -F "batchSize=${size}" -F "batchIndex=${index}" \
    "${BASE_URL}/api/mobile/v1/projects/${PROJECT_ID}/uploads"
}

BATCH_ID="document-batch-${RUN_ID}"
SAMPLES=(sample.docx sample.xlsx sample.pptx sample.pdf sample.txt sample.zip sample.rvt sample.bin sample.exe)
for index in "${!SAMPLES[@]}"; do
  sample="${SAMPLES[$index]}"
  original="${sample}"
  [[ "${sample}" == "sample.txt" ]] && original='../../unsafe/folder/weekly-report.txt'
  output="${RUNTIME_DIR}/upload-${index}.json"
  status="$(upload_file "${RUNTIME_DIR}/samples/${sample}" "${original}" "${BATCH_ID}" 9 "${index}" "document-${RUN_ID}-${index}" "${output}")"
  if [[ "${status}" != "200" || "$(json_value "${output}" "data.get('state')")" != "AVAILABLE" ]]; then
    printf 'sample=%s http=%s code=%s message=%s\n' \
      "${sample}" "${status}" "$(error_code "${output}")" \
      "$(json_value "${output}" "payload.get('message') or ''")" >&2
    die "document sample ${sample} failed"
  fi
done
[[ "$(mysql_exec "SELECT COUNT(*) FROM mobile_file_upload_requests request JOIN mobile_file_upload_batches batch ON batch.id=request.batch_id WHERE batch.client_batch_id='${BATCH_ID}' AND batch.kind='DOCUMENT' AND batch.expected_size=9 AND request.state='AVAILABLE';")" == "9" ]] \
  || die "1-9 DOCUMENT batch did not preserve all files"
pass "DOCX XLSX PPTX PDF TXT ZIP RVT unknown and executable uploaded independently in one 9-file batch"

[[ "$(mysql_exec "SELECT COUNT(*) FROM data_file_resources WHERE project_id=${PROJECT_ID} AND source_type='MOBILE' AND deleted=0 AND original_name LIKE 'sample_%';")" -ge 8 ]] \
  || die "mobile source was not recorded in the unified file ledger"
[[ "$(mysql_exec "SELECT COUNT(*) FROM data_file_resources file JOIN data_file_object_versions version ON version.file_id=file.id AND version.active=1 AND version.deleted=0 JOIN data_storage_objects object_row ON object_row.id=version.storage_object_id AND object_row.deleted=0 WHERE file.project_id=${PROJECT_ID} AND file.source_type='MOBILE' AND file.deleted=0;")" -ge 9 ]] \
  || die "unified active version and MinIO object binding is incomplete"
[[ "$(mysql_exec "SELECT COUNT(*) FROM data_asset_events WHERE project_id=${PROJECT_ID} AND action_code='field_upload.available' AND source_type='MOBILE';")" -ge 9 ]] \
  || die "mobile file events were not recorded"
[[ "$(mysql_exec "SELECT COUNT(*) FROM core_audit_logs WHERE project_id=${PROJECT_ID} AND action_code='mobile.file.upload';")" -ge 9 ]] \
  || die "project audit was not recorded"
[[ "$(mysql_exec "SELECT COUNT(*) FROM data_file_resources WHERE project_id=${PROJECT_ID} AND (original_name LIKE '%/%' OR INSTR(original_name, CHAR(92)) > 0 OR original_name REGEXP '[[:cntrl:]]');")" == "0" ]] \
  || die "unsafe original path leaked into the file ledger"
pass "safe basename, MOBILE source, unified file/version/object/event/audit ledger verified"

curl -fsS --connect-timeout 3 --max-time 30 \
  -H "Authorization: Bearer ${MOBILE_TOKEN}" \
  "${BASE_URL}/api/mobile/v1/projects/${PROJECT_ID}/files-v2/search?q=sample&scope=PROJECT&limit=20" \
  >"${RUNTIME_DIR}/executable-search.json"
JSON_FILE="${RUNTIME_DIR}/executable-search.json" python3 - <<'PY' \
  || die "clean executable was not exposed as archive/download-only"
import json, os
data = json.load(open(os.environ['JSON_FILE'], encoding='utf-8'))['data']
items = data.get('items', [])
match = next(item for item in items if item.get('name', '').lower().endswith('.exe'))
actions = set(match.get('access', {}).get('allowedActions', []))
assert 'PREVIEW' not in actions
assert match.get('mimeType') == 'application/vnd.microsoft.portable-executable'
PY
[[ "$(mysql_exec "SELECT COUNT(*) FROM data_file_resources WHERE project_id=${PROJECT_ID} AND mime_type='application/vnd.microsoft.portable-executable' AND file_kind='DOCUMENT' AND source_type='MOBILE' AND deleted=0;")" == "1" ]] \
  || die "clean executable was not retained as a mobile document archive"
pass "executable sample was archived and never advertised as previewable"

LEGACY_STATUS="$(curl -sS --connect-timeout 3 --max-time 60 -o "${RUNTIME_DIR}/legacy-pdf.json" -w '%{http_code}' \
  -H "Authorization: Bearer ${MOBILE_TOKEN}" -H "Idempotency-Key: legacy-pdf-${RUN_ID}" \
  -X POST -F "file=@${RUNTIME_DIR}/samples/legacy.pdf;type=application/pdf;filename=legacy.pdf" \
  -F "batchId=legacy-pdf-batch-${RUN_ID}" -F 'batchSize=1' -F 'batchIndex=0' \
  "${BASE_URL}/api/mobile/v1/projects/${PROJECT_ID}/uploads")"
[[ "${LEGACY_STATUS}" == "200" && "$(mysql_exec "SELECT COUNT(*) FROM mobile_file_upload_batches WHERE client_batch_id='legacy-pdf-batch-${RUN_ID}' AND kind='PDF' AND expected_size=1;")" == "1" ]] \
  || die "historical PDF upload compatibility regressed"
PHOTO_STATUS="$(upload_file "${RUNTIME_DIR}/samples/photo.png" 'photo.png' "photo-batch-${RUN_ID}" 1 0 "photo-${RUN_ID}-0001" "${RUNTIME_DIR}/photo.json")"
[[ "${PHOTO_STATUS}" == "200" && "$(mysql_exec "SELECT COUNT(*) FROM mobile_file_upload_batches WHERE client_batch_id='photo-batch-${RUN_ID}' AND kind='PHOTO' AND expected_size=1;")" == "1" ]] \
  || die "photo upload compatibility regressed"
pass "PHOTO and historical PDF behavior remained compatible"

IDEMPOTENT_STATUS="$(upload_file "${RUNTIME_DIR}/samples/sample.docx" 'sample.docx' "${BATCH_ID}" 9 0 "document-${RUN_ID}-0" "${RUNTIME_DIR}/idempotent.json")"
[[ "${IDEMPOTENT_STATUS}" == "200" && "$(mysql_exec "SELECT COUNT(*) FROM mobile_file_upload_requests request JOIN mobile_file_upload_batches batch ON batch.id=request.batch_id WHERE batch.client_batch_id='${BATCH_ID}' AND request.batch_index=0;")" == "1" ]] \
  || die "idempotent replay created a duplicate ledger entry"
pass "idempotent replay reused the existing file request"

MISMATCH_STATUS="$(upload_file "${RUNTIME_DIR}/samples/mismatch.pdf" 'mismatch.pdf' "mismatch-batch-${RUN_ID}" 2 0 "mismatch-${RUN_ID}-0001" "${RUNTIME_DIR}/mismatch.json")"
[[ "${MISMATCH_STATUS}" == "400" || "${MISMATCH_STATUS}" == "422" ]] \
  || die "extension/content mismatch was not rejected"
[[ "$(error_code "${RUNTIME_DIR}/mismatch.json")" == "FIELD_UPLOAD_EXTENSION_MISMATCH" ]] \
  || die "extension mismatch did not return its stable error"
CONTINUE_STATUS="$(upload_file "${RUNTIME_DIR}/samples/sample.txt" 'continued.txt' "mismatch-batch-${RUN_ID}" 2 1 "mismatch-${RUN_ID}-0002" "${RUNTIME_DIR}/continued.json")"
[[ "${CONTINUE_STATUS}" == "200" ]] || die "one failed file blocked another file in the batch"
pass "one rejected file did not block another item in the same batch"

VIRUS_STATUS="$(upload_file "${RUNTIME_DIR}/samples/eicar.txt" 'eicar.txt' "virus-batch-${RUN_ID}" 1 0 "virus-${RUN_ID}-0001" "${RUNTIME_DIR}/virus.json")"
[[ "${VIRUS_STATUS}" == "422" && "$(error_code "${RUNTIME_DIR}/virus.json")" == "FIELD_UPLOAD_MALWARE_DETECTED" ]] \
  || die "ClamAV malware rejection failed"
pass "EICAR sample rejected by isolated ClamAV"

EXACT_STATUS="$(upload_file "${RUNTIME_DIR}/samples/exact-100mb.bin" 'exact-100mb.bin' "exact-size-${RUN_ID}" 1 0 "exact-size-${RUN_ID}" "${RUNTIME_DIR}/exact-size.json")"
[[ "${EXACT_STATUS}" == "200" ]] || die "exact 100MB document boundary was rejected"
OVER_STATUS="$(upload_file "${RUNTIME_DIR}/samples/over-100mb.bin" 'over-100mb.bin' "over-size-${RUN_ID}" 1 0 "over-size-${RUN_ID}" "${RUNTIME_DIR}/over-size.json")"
[[ "${OVER_STATUS}" == "413" && "$(error_code "${RUNTIME_DIR}/over-size.json")" == "FIELD_UPLOAD_DOCUMENT_TOO_LARGE" ]] \
  || die "over 100MB request did not return the stable size error"
pass "100MB boundary accepted and 100MB+1 rejected"

CROSS_STATUS="$(curl -sS --connect-timeout 3 --max-time 30 -o "${RUNTIME_DIR}/cross.json" -w '%{http_code}' \
  -H "Authorization: Bearer ${MOBILE_TOKEN}" -H "Idempotency-Key: cross-${RUN_ID}-0001" \
  -X POST -F "file=@${RUNTIME_DIR}/samples/sample.txt;type=application/octet-stream;filename=wx.bin" \
  -F 'originalFileName=cross.txt' -F "batchId=cross-batch-${RUN_ID}" -F 'batchSize=1' -F 'batchIndex=0' \
  "${BASE_URL}/api/mobile/v1/projects/2/uploads")"
[[ "${CROSS_STATUS}" == "403" || "${CROSS_STATUS}" == "404" ]] \
  || die "cross-project upload was not rejected"
pass "cross-project mobile upload rejected"

mysql_exec "UPDATE core_projects SET status='ARCHIVED' WHERE id=${PROJECT_ID};" >/dev/null
INACTIVE_STATUS="$(upload_file "${RUNTIME_DIR}/samples/sample.txt" 'inactive.txt' "inactive-batch-${RUN_ID}" 1 0 "inactive-${RUN_ID}-0001" "${RUNTIME_DIR}/inactive.json")"
[[ "${INACTIVE_STATUS}" == "403" || "${INACTIVE_STATUS}" == "404" || "${INACTIVE_STATUS}" == "409" ]] \
  || die "inactive project accepted an upload"
mysql_exec "UPDATE core_projects SET status='ACTIVE' WHERE id=${PROJECT_ID};" >/dev/null
pass "inactive project failed closed"

mysql_exec "UPDATE core_user_project_roles SET deleted=1 WHERE user_id=${USER_ID} AND project_id=${PROJECT_ID} AND deleted=0;" >/dev/null
REVOKED_STATUS="$(upload_file "${RUNTIME_DIR}/samples/sample.txt" 'revoked.txt' "revoked-batch-${RUN_ID}" 1 0 "revoked-${RUN_ID}-0001" "${RUNTIME_DIR}/revoked.json")"
[[ "${REVOKED_STATUS}" == "401" || "${REVOKED_STATUS}" == "403" || "${REVOKED_STATUS}" == "404" ]] \
  || die "revoked project access remained usable"
pass "revoked project access invalidated the old mobile session path"

mysql_exec "UPDATE core_user_project_roles SET deleted=0 WHERE user_id=${USER_ID} AND project_id=${PROJECT_ID};" >/dev/null

docker stop "${CLAMAV_CONTAINER}" >/dev/null
SCANNER_STATUS="$(upload_file "${RUNTIME_DIR}/samples/sample.txt" 'scanner-down.txt' "scanner-down-${RUN_ID}" 1 0 "scanner-down-${RUN_ID}" "${RUNTIME_DIR}/scanner-down.json")"
[[ "${SCANNER_STATUS}" == "503" && "$(error_code "${RUNTIME_DIR}/scanner-down.json")" == "FIELD_UPLOAD_SCANNER_UNAVAILABLE" ]] \
  || die "scanner outage did not fail closed"
pass "production-style scanner outage failed closed"

curl -fsS "${BASE_URL}/v3/api-docs" >"${RUNTIME_DIR}/openapi.json"
rg -q 'originalFileName' "${RUNTIME_DIR}/openapi.json" \
  || die "runtime OpenAPI does not expose originalFileName"
RUNTIME_DIR_VALUE="${RUNTIME_DIR}" python3 - <<'PY' \
  || die "an upload response leaked a protected locator or credential"
import glob, json, os, re
blocked_keys = {
    'bucket', 'objectkey', 'storageuri', 'naspath', 'miniopath',
    'accesstoken', 'refreshtoken', 'phonecode', 'secretkey'
}
def walk(value):
    if isinstance(value, dict):
        for key, child in value.items():
            assert re.sub(r'[^a-z0-9]', '', key.lower()) not in blocked_keys
            walk(child)
    elif isinstance(value, list):
        for child in value: walk(child)
    elif isinstance(value, str):
        assert not re.search(r'(?i)(nas|smb|minio)://|/Volumes/', value)
root = os.environ['RUNTIME_DIR_VALUE']
for path in glob.glob(os.path.join(root, '*.json')):
    if path.endswith('openapi.json'): continue
    walk(json.load(open(path, encoding='utf-8')))
PY
! rg -n -i '(nas|smb|minio)://|/Volumes/|Authorization:[[:space:]]*Bearer[[:space:]]+|secret[-_.]?key[[:space:]]*[=:][[:space:]]*[^[:space:]]+|phoneCode[[:space:]]*[=:][[:space:]]*[^[:space:]]+' \
  "${RUNTIME_DIR}/candidate.log" >/dev/null 2>&1 \
  || die "application log leaked a protected locator or credential value"
pass "runtime OpenAPI and sensitive-output scan passed"

SUCCESS=true
