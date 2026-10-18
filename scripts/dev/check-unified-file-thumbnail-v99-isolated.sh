#!/usr/bin/env bash
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
BACKEND_DIR="${ROOT_DIR}/backend"
APP_JAR="${BACKEND_DIR}/delivery-app/target/delivery-app-1.0.0-SNAPSHOT.jar"
PORT=18184
RUN_ID="$(date +%Y%m%d%H%M%S)_$$_${RANDOM}"
CONTAINER="delivery-unified-file-thumbnail-v99-${RUN_ID}"
FRESH_DB="unified_file_thumbnail_v99_fresh_${RUN_ID}"
UPGRADE_DB="unified_file_thumbnail_v99_upgrade_${RUN_ID}"
DB_USER="thumbnail_v99_$$_${RANDOM}"
ROOT_PASSWORD="$(openssl rand -hex 24)"
DB_PASSWORD="$(openssl rand -hex 24)"
RUNTIME_DIR="$(mktemp -d /tmp/unified-file-thumbnail-v99.XXXXXX)"
CANDIDATE_PID=""

listener_pid() {
  lsof -nP -iTCP:"$1" -sTCP:LISTEN -t 2>/dev/null | head -1 || true
}

cleanup() {
  local exit_code=$?
  trap - EXIT INT TERM
  if [[ -n "${CANDIDATE_PID}" ]]; then
    kill "${CANDIDATE_PID}" >/dev/null 2>&1 || true
    wait "${CANDIDATE_PID}" >/dev/null 2>&1 || true
  fi
  docker rm -f "${CONTAINER}" >/dev/null 2>&1 || true
  rm -rf "${RUNTIME_DIR}"
  exit "${exit_code}"
}
trap cleanup EXIT INT TERM

mysql_root() {
  docker exec -e MYSQL_PWD="${ROOT_PASSWORD}" "${CONTAINER}" \
    mysql --protocol=TCP -h127.0.0.1 --default-character-set=utf8mb4 \
      -uroot -N -B -e "$1"
}

mysql_candidate() {
  local database="$1"
  local sql="$2"
  docker exec -e MYSQL_PWD="${DB_PASSWORD}" "${CONTAINER}" \
    mysql --protocol=TCP -h127.0.0.1 --default-character-set=utf8mb4 \
      -u"${DB_USER}" -N -B \
      "${database}" -e "${sql}"
}

[[ -f "${APP_JAR}" ]] || {
  printf 'Missing candidate JAR: %s\n' "${APP_JAR}" >&2
  exit 1
}
[[ -z "$(listener_pid "${PORT}")" ]] || {
  printf 'Port %s is already in use\n' "${PORT}" >&2
  exit 1
}

FORMAL_PID_BEFORE="$(listener_pid 8080)"
FORMAL_COMMAND_SHA_BEFORE=""
FORMAL_HEALTH_BEFORE=""
if [[ -n "${FORMAL_PID_BEFORE}" ]]; then
  FORMAL_COMMAND_SHA_BEFORE="$(ps -ww -p "${FORMAL_PID_BEFORE}" -o command= \
    | shasum -a 256 | awk '{print $1}')"
  FORMAL_HEALTH_BEFORE="$(curl -fsS --max-time 5 \
    http://127.0.0.1:8080/actuator/health | jq -r '.status')"
fi

docker run -d --rm \
  --name "${CONTAINER}" \
  -p 127.0.0.1::3306 \
  -e MYSQL_ROOT_PASSWORD="${ROOT_PASSWORD}" \
  mysql:8.4 --character-set-server=utf8mb4 \
  --collation-server=utf8mb4_unicode_ci \
  --log-bin-trust-function-creators=1 >"${RUNTIME_DIR}/container-id"

ready=false
for _ in {1..120}; do
  if mysql_root 'SELECT 1;' >/dev/null 2>&1; then
    ready=true
    break
  fi
  sleep 0.5
done
[[ "${ready}" == "true" ]] || {
  printf 'Isolated MySQL 8.4 did not become ready\n' >&2
  exit 1
}

mysql_root "
  CREATE DATABASE \`${FRESH_DB}\` CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci;
  CREATE DATABASE \`${UPGRADE_DB}\` CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci;
  CREATE USER '${DB_USER}'@'%' IDENTIFIED BY '${DB_PASSWORD}';
  GRANT ALL PRIVILEGES ON \`${FRESH_DB}\`.* TO '${DB_USER}'@'%';
  GRANT ALL PRIVILEGES ON \`${UPGRADE_DB}\`.* TO '${DB_USER}'@'%';
"

DB_PORT="$(docker port "${CONTAINER}" 3306/tcp \
  | sed -nE 's#.*:([0-9]+)$#\1#p' | head -1)"
JDBC_SUFFIX='?useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=UTC&characterEncoding=utf8'
export UNIFIED_FILE_THUMBNAIL_V99_FRESH_URL="jdbc:mysql://127.0.0.1:${DB_PORT}/${FRESH_DB}${JDBC_SUFFIX}"
export UNIFIED_FILE_THUMBNAIL_V99_UPGRADE_URL="jdbc:mysql://127.0.0.1:${DB_PORT}/${UPGRADE_DB}${JDBC_SUFFIX}"
export UNIFIED_FILE_THUMBNAIL_V99_MYSQL_USERNAME="${DB_USER}"
export UNIFIED_FILE_THUMBNAIL_V99_MYSQL_PASSWORD="${DB_PASSWORD}"

if ! "${BACKEND_DIR}/mvnw" -f "${BACKEND_DIR}/pom.xml" \
    -pl delivery-app -am \
    -Dtest='UnifiedFileThumbnailV99MigrationContractTest,UnifiedFileThumbnailV99MysqlIntegrationTest' \
    -Dsurefire.failIfNoSpecifiedTests=false test \
    >"${RUNTIME_DIR}/mysql-gate.log" 2>&1; then
  sed -E \
    -e 's#(password|secret|token|code)[^ ]*#[REDACTED]#Ig' \
    -e 's#jdbc:mysql://[^ ]+#jdbc:mysql://[REDACTED]#g' \
    "${RUNTIME_DIR}/mysql-gate.log" | tail -n 120 >&2
  exit 1
fi

REPORT="${BACKEND_DIR}/delivery-app/target/surefire-reports/TEST-com.zhuoyu.delivery.app.UnifiedFileThumbnailV99MysqlIntegrationTest.xml"
REPORT="${REPORT}" python3 - <<'PY'
import os
import pathlib
import xml.etree.ElementTree as ET

report = pathlib.Path(os.environ["REPORT"])
suite = ET.parse(report).getroot()
actual = {key: int(suite.attrib.get(key, "0")) for key in (
    "tests", "failures", "errors", "skipped"
)}
expected = {"tests": 2, "failures": 0, "errors": 0, "skipped": 0}
if actual != expected:
    raise SystemExit(f"unexpected MySQL integration result: {actual}")
PY

for database in "${FRESH_DB}" "${UPGRADE_DB}"; do
  history="$(mysql_candidate "${database}" \
    "SELECT CONCAT(MAX(CAST(version AS UNSIGNED)), ':', SUM(success = 0)) FROM flyway_schema_history WHERE version IS NOT NULL;")"
  [[ "${history}" == '99:0' ]] || {
    printf '%s migration history mismatch: %s\n' "${database}" "${history}" >&2
    exit 1
  }
done

cat >"${RUNTIME_DIR}/candidate.properties" <<EOF
server.address=127.0.0.1
server.port=${PORT}
spring.datasource.url=${UNIFIED_FILE_THUMBNAIL_V99_FRESH_URL}
spring.datasource.username=${DB_USER}
spring.datasource.password=${DB_PASSWORD}
spring.flyway.enabled=true
spring.flyway.clean-disabled=true
spring.flyway.validate-on-migrate=true
spring.task.scheduling.enabled=false
delivery.security.jwt.secret=$(openssl rand -hex 32)
delivery.asset.worker.enabled=false
delivery.asset.job-worker.enabled=false
delivery.asset.nas-scan-patrol.enabled=false
delivery.storage.objectification.queue-worker.enabled=false
delivery.storage.objectification.autopilot.enabled=false
delivery.storage.objectification.integrity-sweep.enabled=false
delivery.storage.high-confidence-governance.auto-apply-enabled=false
delivery.bim-lw.activation.worker.enabled=false
delivery.bim-lw.activation.retry.enabled=false
delivery.bim-lw.activation-worker.enabled=false
delivery.bim-lw.retry.enabled=false
delivery.bim-lw.viewer.enabled=true
delivery.bim-lw.viewer.origin=http://127.0.0.1:15174
delivery.bim-lw.remote-gateway.enabled=false
delivery.bim-lw.submission.enabled=false
delivery.collaboration.messaging.enabled=false
delivery.notification.data-steward.enabled=false
delivery.storage.minio.enabled=false
delivery.storage.read-policy.nas-fallback-enabled=false
delivery.remote-download.enabled=false
delivery.feishu.bitable.enabled=false
EOF
chmod 600 "${RUNTIME_DIR}/candidate.properties"

java -jar "${APP_JAR}" \
  --spring.config.additional-location="file:${RUNTIME_DIR}/candidate.properties" \
  >"${RUNTIME_DIR}/candidate.log" 2>&1 &
CANDIDATE_PID=$!

healthy=false
for _ in {1..120}; do
  if curl -fsS --max-time 3 "http://127.0.0.1:${PORT}/actuator/health" \
      | jq -e '.status == "UP"' >/dev/null 2>&1; then
    healthy=true
    break
  fi
  if ! kill -0 "${CANDIDATE_PID}" >/dev/null 2>&1; then
    break
  fi
  sleep 1
done
if [[ "${healthy}" != "true" ]]; then
  tail -n 120 "${RUNTIME_DIR}/candidate.log" >&2 || true
  exit 1
fi
[[ "$(listener_pid "${PORT}")" == "${CANDIDATE_PID}" ]] || {
  printf '18184 listener does not belong to this candidate\n' >&2
  exit 1
}

(
  cd "${ROOT_DIR}/packages/platform-contracts"
  if [[ "${UPDATE_GENERATED_CONTRACTS:-false}" == "true" ]]; then
    PLATFORM_OPENAPI_URL="http://127.0.0.1:${PORT}/v3/api-docs" pnpm generate
  fi
  PLATFORM_OPENAPI_URL="http://127.0.0.1:${PORT}/v3/api-docs" \
    pnpm check:unified-file-generated
) >"${RUNTIME_DIR}/contract-gate.log"

kill "${CANDIDATE_PID}"
wait "${CANDIDATE_PID}" >/dev/null 2>&1 || true
CANDIDATE_PID=""
[[ -z "$(listener_pid "${PORT}")" ]] || {
  printf '18184 did not release after candidate shutdown\n' >&2
  exit 1
}

FORMAL_PID_AFTER="$(listener_pid 8080)"
if [[ -n "${FORMAL_PID_BEFORE}" ]]; then
  FORMAL_COMMAND_SHA_AFTER="$(ps -ww -p "${FORMAL_PID_AFTER}" -o command= \
    | shasum -a 256 | awk '{print $1}')"
  FORMAL_HEALTH_AFTER="$(curl -fsS --max-time 5 \
    http://127.0.0.1:8080/actuator/health | jq -r '.status')"
  [[ "${FORMAL_PID_AFTER}" == "${FORMAL_PID_BEFORE}" ]]
  [[ "${FORMAL_COMMAND_SHA_AFTER}" == "${FORMAL_COMMAND_SHA_BEFORE}" ]]
  [[ "${FORMAL_HEALTH_AFTER}" == "${FORMAL_HEALTH_BEFORE}" ]]
fi

printf 'Unified file thumbnail V99 isolated gate PASS\n'
printf 'MySQL 8.4: fresh V1->V99 and V98->V99; tests=2 failures=0 errors=0 skipped=0\n'
printf 'HTTP: 127.0.0.1:18184 health UP; generated contract exact; resources cleaned\n'
printf 'Formal 8080: PID/JAR command/health unchanged\n'
