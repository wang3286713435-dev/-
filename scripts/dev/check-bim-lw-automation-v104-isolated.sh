#!/usr/bin/env bash
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
RUN_ID="${BIM_LW_AUTOMATION_RUN_ID:-$(date -u +%Y%m%dT%H%M%SZ)-$$}"
CONTAINER_NAME="zhuoyu-bim-lw-v104-${RUN_ID}"
MYSQL_PORT="${BIM_LW_AUTOMATION_MYSQL_PORT:-13346}"
APP_PORT="${BIM_LW_AUTOMATION_APP_PORT:-18184}"
WORK_DIR="$(mktemp -d "/private/tmp/zhuoyu-bim-lw-v104-${RUN_ID}.XXXXXX")"
MYSQL_ENV_FILE="${WORK_DIR}/mysql.env"
APP_CONFIG="${WORK_DIR}/candidate.properties"
APP_LOG="${WORK_DIR}/candidate.log"
OPENAPI_FILE="${WORK_DIR}/openapi.json"
APP_PID=""
PASS=0
FAIL=0

cleanup() {
  local status=$?
  if [[ -n "${APP_PID}" ]] && kill -0 "${APP_PID}" 2>/dev/null; then
    kill "${APP_PID}" 2>/dev/null || true
    wait "${APP_PID}" 2>/dev/null || true
  fi
  docker rm -f "${CONTAINER_NAME}" >/dev/null 2>&1 || true
  rm -rf "${WORK_DIR}"
  exit "${status}"
}
trap cleanup EXIT INT TERM

require_command() {
  command -v "$1" >/dev/null 2>&1 || {
    printf 'missing required command: %s\n' "$1" >&2
    exit 1
  }
}

pass() {
  PASS=$((PASS + 1))
  printf 'PASS: %s\n' "$1"
}

fail() {
  FAIL=$((FAIL + 1))
  printf 'FAIL: %s\n' "$1" >&2
  return 1
}

expect_status() {
  local method="$1"
  local endpoint="$2"
  local expected="$3"
  local actual
  actual="$(curl -sS -o "${WORK_DIR}/response.json" -w '%{http_code}' \
    --max-time 5 -X "${method}" \
    -H 'Content-Type: application/json' \
    -H 'Idempotency-Key: isolated-contract-probe' \
    --data '{"enabled":true,"expectedRowVersion":0,"reason":"isolated contract probe"}' \
    "http://127.0.0.1:${APP_PORT}${endpoint}")"
  [[ "${actual}" == "${expected}" ]] \
    && pass "${method} ${endpoint} -> ${expected}" \
    || fail "${method} ${endpoint}: expected ${expected}, got ${actual}"
}

for tool in awk curl docker java jq lsof openssl pnpm rg sed shasum; do
  require_command "${tool}"
done

if lsof -nP -iTCP:"${APP_PORT}" -sTCP:LISTEN >/dev/null 2>&1; then
  printf 'candidate port %s is already in use\n' "${APP_PORT}" >&2
  exit 1
fi
if lsof -nP -iTCP:"${MYSQL_PORT}" -sTCP:LISTEN >/dev/null 2>&1; then
  printf 'isolated MySQL port %s is already in use\n' "${MYSQL_PORT}" >&2
  exit 1
fi

JAR_PATH="${BIM_LW_AUTOMATION_JAR:-${ROOT_DIR}/backend/delivery-app/target/delivery-app-1.0.0-SNAPSHOT.jar}"
[[ -f "${JAR_PATH}" ]] || {
  printf 'candidate JAR not found: %s\n' "${JAR_PATH}" >&2
  exit 1
}

MYSQL_PASSWORD="$(openssl rand -hex 24)"
JWT_SECRET="$(openssl rand -hex 48)"
umask 077
printf 'MYSQL_ROOT_PASSWORD=%s\n' "${MYSQL_PASSWORD}" >"${MYSQL_ENV_FILE}"

docker run -d --name "${CONTAINER_NAME}" \
  --env-file "${MYSQL_ENV_FILE}" \
  -p "127.0.0.1:${MYSQL_PORT}:3306" \
  'mysql@sha256:8dbcf531a03aade657e181b9cf2f1d1803ce621a1d55610cb44cb531ab7d7db6' \
  --character-set-server=utf8mb4 \
  --collation-server=utf8mb4_unicode_ci >/dev/null

for _ in $(seq 1 90); do
  if docker exec "${CONTAINER_NAME}" sh -c \
    'MYSQL_PWD="$MYSQL_ROOT_PASSWORD" mysql -N -uroot -e "SELECT 1"' \
    >/dev/null 2>&1; then
    break
  fi
  sleep 1
done
docker exec "${CONTAINER_NAME}" sh -c \
  'MYSQL_PWD="$MYSQL_ROOT_PASSWORD" mysql -N -uroot -e "SELECT 1"' >/dev/null

docker exec "${CONTAINER_NAME}" sh -c \
  'MYSQL_PWD="$MYSQL_ROOT_PASSWORD" mysql -uroot -e "CREATE DATABASE bim_lw_v104_fresh CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci; CREATE DATABASE bim_lw_v104_upgrade CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci;"' \
  >/dev/null

export BIM_LW_AUTOMATION_V104_FRESH_URL="jdbc:mysql://127.0.0.1:${MYSQL_PORT}/bim_lw_v104_fresh?useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=UTC"
export BIM_LW_AUTOMATION_V104_UPGRADE_URL="jdbc:mysql://127.0.0.1:${MYSQL_PORT}/bim_lw_v104_upgrade?useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=UTC"
export BIM_LW_AUTOMATION_V104_MYSQL_USER=root
export BIM_LW_AUTOMATION_V104_MYSQL_PASSWORD="${MYSQL_PASSWORD}"

(cd "${ROOT_DIR}/backend" && ./mvnw -pl delivery-app -am \
  -Dtest=BimLwAutomationV104MysqlIntegrationTest \
  -Dsurefire.failIfNoSpecifiedTests=false test)
pass 'MySQL 8.4 fresh and V102 upgrade migrations'

cat >"${APP_CONFIG}" <<EOF
server.address=127.0.0.1
server.port=${APP_PORT}
spring.profiles.active=production
spring.datasource.url=${BIM_LW_AUTOMATION_V104_FRESH_URL}
spring.datasource.username=root
spring.datasource.password=${MYSQL_PASSWORD}
spring.flyway.enabled=true
spring.flyway.clean-disabled=true
spring.flyway.validate-on-migrate=true
spring.main.lazy-initialization=true
spring.task.scheduling.enabled=false
delivery.security.jwt.secret=${JWT_SECRET}
delivery.asset.worker.enabled=false
delivery.asset.job-worker.enabled=false
delivery.asset.nas-scan-patrol.enabled=false
delivery.storage.objectification.worker.enabled=false
delivery.storage.objectification.queue-worker.enabled=false
delivery.storage.objectification.autopilot.enabled=false
delivery.storage.objectification.integrity-worker.enabled=false
delivery.storage.objectification.integrity-sweep.enabled=false
delivery.file-delivery.enabled=false
delivery.file-delivery.worker-enabled=false
delivery.file-delivery.cos.enabled=false
delivery.storage.minio.enabled=false
delivery.storage.s3-compatible.enabled=false
delivery.mobile.enabled=false
delivery.collaboration.public-base-url=http://127.0.0.1:${APP_PORT}
delivery.collaboration.viewer-cookie-secure=false
delivery.collaboration.legacy-workspace-header-enabled=true
delivery.collaboration.viewer-enabled=true
delivery.collaboration.business-writes-enabled=false
delivery.collaboration.model-mutations-enabled=false
delivery.collaboration.model-upload.enabled=false
delivery.bim-lw.viewer.enabled=true
delivery.bim-lw.viewer.origin=http://127.0.0.1:15174
delivery.bim-lw.submission.enabled=false
delivery.bim-lw.worker.enabled=false
delivery.bim-lw.retry.enabled=false
delivery.bim-lw.remote-gateway.enabled=false
delivery.bim-lw.activation.worker.enabled=false
delivery.bim-lw.activation.retry.enabled=false
delivery.bim-lw.automation.discovery-enabled=false
delivery.bim-lw.maintenance.stale-binding.enabled=false
delivery.notification.data-steward.enabled=false
delivery.visualization.blender.enabled=false
bim.blender.enabled=false
delivery.remote-download.enabled=false
delivery.feishu.bitable.enabled=false
EOF
chmod 600 "${APP_CONFIG}"

java -jar "${JAR_PATH}" \
  --spring.config.additional-location="file:${APP_CONFIG}" \
  >"${APP_LOG}" 2>&1 &
APP_PID=$!
for _ in $(seq 1 120); do
  if curl -fsS --max-time 3 \
    "http://127.0.0.1:${APP_PORT}/actuator/health" >/dev/null 2>&1; then
    break
  fi
  kill -0 "${APP_PID}" 2>/dev/null || {
    sed -n '1,200p' "${APP_LOG}" >&2
    exit 1
  }
  sleep 1
done
curl -fsS --max-time 5 \
  "http://127.0.0.1:${APP_PORT}/actuator/health" | jq -e '.status == "UP"' >/dev/null
pass '18184 candidate health is UP'

curl -fsS --max-time 10 \
  "http://127.0.0.1:${APP_PORT}/v3/api-docs" >"${OPENAPI_FILE}"
for operation in \
  prioritizeCollaborationFileModelPreview \
  updateCollaborationProjectBimLwAutomationPolicy \
  readGlobalBimLwAutomationPolicy \
  updateGlobalBimLwAutomationPolicy; do
  jq -e --arg operation "${operation}" \
    '.. | objects | select(.operationId? == $operation)' \
    "${OPENAPI_FILE}" >/dev/null
done
pass 'automation policy and priority OpenAPI operations are present'

(cd "${ROOT_DIR}/packages/platform-contracts" && \
  PLATFORM_OPENAPI_URL="http://127.0.0.1:${APP_PORT}/v3/api-docs" \
  pnpm check:generated)
pass 'generated platform contract matches runtime OpenAPI'

expect_status POST \
  '/api/collaboration/projects/505/files-v2/files/lfh_invalid:prioritize-model-preview' \
  401
expect_status PATCH \
  '/api/collaboration/projects/505/bim-lw/automation-policy' \
  401
expect_status GET '/api/core/admin/bim-lw/automation-policy' 401

SQL_RESULT="$(docker exec "${CONTAINER_NAME}" sh -c \
  'MYSQL_PWD="$MYSQL_ROOT_PASSWORD" mysql -N -uroot bim_lw_v104_fresh -e "
    SELECT MAX(CAST(version AS UNSIGNED)), SUM(success = 0)
      FROM flyway_schema_history;
    SELECT enabled, row_version
      FROM visualization_bim_lw_global_automation_policy
      WHERE singleton_id = 1;
    SELECT
      (SELECT COUNT(*) FROM visualization_bim_lw_automation_policy_decisions),
      (SELECT COUNT(*) FROM visualization_bim_lw_priority_decisions),
      (SELECT COUNT(*) FROM visualization_bim_lw_auto_discovery_events),
      (SELECT COUNT(*) FROM visualization_bim_lw_jobs WHERE request_origin <> '\''LEGACY'\'');
  "' 2>/dev/null)"
[[ "${SQL_RESULT}" == $'104\t0\n0\t0\n0\t0\t0\t0' ]] \
  && pass 'V104 is disabled by default and creates zero jobs or decisions' \
  || fail "unexpected isolated database state: ${SQL_RESULT}"

if rg -F "${MYSQL_PASSWORD}" "${APP_LOG}" >/dev/null \
  || rg -F "${JWT_SECRET}" "${APP_LOG}" >/dev/null \
  || rg -n -i \
    '(appsecret|secretid|secretkey|access[_-]?token|phonecode|openid|objectKey|nasPath)[=:][^[:space:]]{4,}' \
    "${APP_LOG}" >/dev/null; then
  fail 'candidate log contains sensitive material'
else
  pass 'candidate log contains no sensitive material'
fi

printf 'SUMMARY PASS=%s FAIL=%s\n' "${PASS}" "${FAIL}"
printf 'JAR_SHA256=%s\n' "$(shasum -a 256 "${JAR_PATH}" | awk '{print $1}')"
printf 'V104_SQL_SHA256=%s\n' "$(shasum -a 256 \
  "${ROOT_DIR}/backend/delivery-app/src/main/resources/db/migration/V104__bim_lw_automation_control_plane.sql" \
  | awk '{print $1}')"
printf 'OPENAPI_SHA256=%s\n' "$(shasum -a 256 "${OPENAPI_FILE}" | awk '{print $1}')"
[[ "${FAIL}" -eq 0 ]]
