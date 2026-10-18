#!/usr/bin/env bash
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
JAR_PATH="${BIM_LW_G1_JAR_PATH:-${ROOT_DIR}/backend/delivery-app/target/delivery-app-1.0.0-SNAPSHOT.jar}"
CANDIDATE_PORT="${BIM_LW_G1_CANDIDATE_PORT:-18184}"
MYSQL_PORT="${BIM_LW_G1_MYSQL_PORT:-13383}"
RUN_ID="$(date +%Y%m%d%H%M%S)-$$"
MYSQL_CONTAINER="delivery-bim-lw2-g1-mysql-${RUN_ID}"
MYSQL_DATABASE="delivery_bim_lw2_g1_${RUN_ID//-/_}"
MYSQL_PASSWORD="$(openssl rand -hex 18)"
DISABLED_OBSERVATION_SECONDS="${BIM_LW_G1_DISABLED_OBSERVATION_SECONDS:-90}"
APP_LOG="$(mktemp /tmp/bim-lw2-g1-app.XXXXXX.log)"
HEALTH_JSON="$(mktemp /tmp/bim-lw2-g1-health.XXXXXX.json)"
APP_PID=""
CLEANED=false

safe_unlink() {
  local path="$1"
  if [[ -e "${path}" ]]; then
    unlink "${path}"
  fi
}

listener_pid() {
  local port="$1"
  lsof -nP -iTCP:"${port}" -sTCP:LISTEN -t 2>/dev/null | head -1 || true
}

cleanup() {
  if [[ "${CLEANED}" == true ]]; then
    return
  fi
  if [[ -n "${APP_PID}" ]] && kill -0 "${APP_PID}" >/dev/null 2>&1; then
    kill "${APP_PID}" >/dev/null 2>&1 || true
    wait "${APP_PID}" >/dev/null 2>&1 || true
  fi
  if docker inspect "${MYSQL_CONTAINER}" >/dev/null 2>&1; then
    docker stop "${MYSQL_CONTAINER}" >/dev/null 2>&1 || true
    docker rm "${MYSQL_CONTAINER}" >/dev/null 2>&1 || true
  fi
  safe_unlink "${APP_LOG}"
  safe_unlink "${HEALTH_JSON}"
  CLEANED=true
}

fail() {
  if [[ -s "${APP_LOG}" ]]; then
    tail -80 "${APP_LOG}" \
      | sed -E \
        -e 's/(password|secret|token|access-key|accessKey)([=:][^ ,;}]*)/\1=<redacted>/Ig' \
        -e 's#(jdbc:mysql://[^/]+/)[^? ]+#\1<isolated>#g' \
      >&2
  fi
  printf 'status=FAIL reason=%s\n' "$1" >&2
  exit 1
}

trap cleanup EXIT

[[ -f "${JAR_PATH}" ]] || fail "candidate_jar_missing"
[[ "${DISABLED_OBSERVATION_SECONDS}" =~ ^[0-9]+$ ]] \
  || fail "disabled_observation_seconds_invalid"
(( DISABLED_OBSERVATION_SECONDS >= 60 && DISABLED_OBSERVATION_SECONDS <= 300 )) \
  || fail "disabled_observation_seconds_out_of_bounds"
[[ -z "$(listener_pid "${CANDIDATE_PORT}")" ]] || fail "candidate_port_in_use"
[[ -z "$(listener_pid "${MYSQL_PORT}")" ]] || fail "mysql_port_in_use"

docker run -d \
  --name "${MYSQL_CONTAINER}" \
  -p "127.0.0.1:${MYSQL_PORT}:3306" \
  -e "MYSQL_ROOT_PASSWORD=${MYSQL_PASSWORD}" \
  -e "MYSQL_DATABASE=${MYSQL_DATABASE}" \
  mysql:8.4 \
  --character-set-server=utf8mb4 \
  --collation-server=utf8mb4_unicode_ci >/dev/null

mysql_ready=false
for ((attempt = 1; attempt <= 60; attempt++)); do
  if docker exec \
    -e "MYSQL_PWD=${MYSQL_PASSWORD}" \
    "${MYSQL_CONTAINER}" \
    mysqladmin ping -h 127.0.0.1 -uroot --silent >/dev/null 2>&1; then
    mysql_ready=true
    break
  fi
  sleep 1
done
[[ "${mysql_ready}" == true ]] || fail "isolated_mysql_not_ready"

SERVER_PORT="${CANDIDATE_PORT}" \
DELIVERY_DB_URL="jdbc:mysql://127.0.0.1:${MYSQL_PORT}/${MYSQL_DATABASE}?useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=UTC&characterEncoding=utf8" \
DELIVERY_DB_USERNAME=root \
DELIVERY_DB_PASSWORD="${MYSQL_PASSWORD}" \
DELIVERY_ASSET_JOB_WORKER_ENABLED=false \
DELIVERY_STORAGE_OBJECTIFICATION_QUEUE_WORKER_ENABLED=false \
SPRING_TASK_SCHEDULING_ENABLED=false \
DELIVERY_MINIO_ENABLED=false \
DELIVERY_BIM_LW_ACTIVATION_WORKER=false \
DELIVERY_BIM_LW_ACTIVATION_RETRY=false \
java -jar "${JAR_PATH}" >"${APP_LOG}" 2>&1 &
APP_PID=$!

candidate_ready=false
for ((attempt = 1; attempt <= 90; attempt++)); do
  if curl -fsS --max-time 2 \
    "http://127.0.0.1:${CANDIDATE_PORT}/actuator/health" \
    >"${HEALTH_JSON}" 2>/dev/null; then
    candidate_ready=true
    break
  fi
  kill -0 "${APP_PID}" >/dev/null 2>&1 || fail "candidate_process_exited"
  sleep 1
done
[[ "${candidate_ready}" == true ]] || fail "candidate_health_timeout"

for ((second = 1; second <= DISABLED_OBSERVATION_SECONDS; second++)); do
  kill -0 "${APP_PID}" >/dev/null 2>&1 \
    || fail "candidate_process_exited_during_disabled_observation"
  sleep 1
done

health="$(jq -r '.status' "${HEALTH_JSON}")"
flyway_state="$(
  docker exec \
    -e "MYSQL_PWD=${MYSQL_PASSWORD}" \
    "${MYSQL_CONTAINER}" \
    mysql -N -B -uroot "${MYSQL_DATABASE}" \
    -e "SELECT CONCAT(MAX(CAST(version AS UNSIGNED)), ':', SUM(CASE WHEN success=0 THEN 1 ELSE 0 END)) FROM flyway_schema_history WHERE version IS NOT NULL;"
)"
ledger_state="$(
  docker exec \
    -e "MYSQL_PWD=${MYSQL_PASSWORD}" \
    "${MYSQL_CONTAINER}" \
    mysql -N -B -uroot "${MYSQL_DATABASE}" \
    -e "SELECT CONCAT((SELECT COUNT(*) FROM visualization_bim_lw_jobs), ':', (SELECT COUNT(*) FROM visualization_bim_lw_attempts), ':', (SELECT COUNT(*) FROM visualization_bim_lw_rollout_admissions));"
)"

[[ "${health}" == "UP" ]] || fail "candidate_health_not_up"
[[ "${flyway_state}" == "84:0" ]] || fail "fresh_flyway_not_v84"
[[ "${ledger_state}" == "0:0:0" ]] || fail "disabled_candidate_created_work"

cleanup
trap - EXIT

[[ -z "$(listener_pid "${CANDIDATE_PORT}")" ]] || fail "candidate_port_not_cleaned"
[[ -z "$(listener_pid "${MYSQL_PORT}")" ]] || fail "mysql_port_not_cleaned"
if docker inspect "${MYSQL_CONTAINER}" >/dev/null 2>&1; then
  fail "mysql_container_not_cleaned"
fi

printf 'status=PASS health=%s flyway=%s ledger=%s worker=false retry=false cleanup=PASS\n' \
  "${health}" "${flyway_state}" "${ledger_state}"
