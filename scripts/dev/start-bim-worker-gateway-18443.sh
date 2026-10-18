#!/usr/bin/env bash
set -euo pipefail
umask 077

GATEWAY_PORT=18443

fail() {
  printf 'BIM worker gateway candidate start failed: %s\n' "$1" >&2
  exit 1
}

require_private_file() {
  local path="$1"
  local label="$2"
  [[ "${path}" == /* ]] || fail "${label} must be an absolute path"
  [[ -f "${path}" && ! -L "${path}" ]] \
    || fail "${label} must be a regular non-symlink file"
  local mode
  mode="$(stat -f '%Lp' "${path}" 2>/dev/null || stat -c '%a' "${path}")"
  [[ "${mode}" == '600' ]] || fail "${label} must have mode 0600"
}

manifest_value() {
  local manifest="$1"
  local key="$2"
  awk -F= -v wanted="${key}" '
    $1 == wanted {
      if (seen++) exit 2
      sub(/^[^=]*=/, "")
      value=$0
    }
    END {
      if (seen == 1) print value
      else exit 1
    }
  ' "${manifest}"
}

update_manifest_value() {
  local manifest="$1"
  local key="$2"
  local value="$3"
  local temporary="${manifest}.tmp.$$"
  awk -F= -v wanted="${key}" -v replacement="${value}" '
    BEGIN { changed=0 }
    $1 == wanted {
      if (changed++) exit 2
      print wanted "=" replacement
      next
    }
    { print }
    END { if (changed != 1) exit 1 }
  ' "${manifest}" >"${temporary}" \
    || { rm -f "${temporary}"; fail "manifest key is invalid: ${key}"; }
  chmod 600 "${temporary}"
  mv "${temporary}" "${manifest}"
}

RUN_DIR="${BIM_WORKER_GATEWAY_RUN_DIR:-}"
JAR_PATH="${BIM_WORKER_GATEWAY_JAR_PATH:-}"
APPLICATION_CONFIG="${BIM_WORKER_GATEWAY_APPLICATION_CONFIG:-}"
JAVA_BIN="${BIM_WORKER_GATEWAY_JAVA_BIN:-$(command -v java || true)}"
START_TIMEOUT_SECONDS="${BIM_WORKER_GATEWAY_START_TIMEOUT_SECONDS:-60}"

[[ "${RUN_DIR}" == /* ]] || fail 'BIM_WORKER_GATEWAY_RUN_DIR is required'
[[ -d "${RUN_DIR}" && ! -L "${RUN_DIR}" ]] \
  || fail 'run directory must be a non-symlink directory'
RUN_DIR="$(cd "${RUN_DIR}" && pwd -P)"
MANIFEST="${RUN_DIR}/run.manifest"
require_private_file "${MANIFEST}" 'run manifest'

[[ "$(manifest_value "${MANIFEST}" manifest_version)" == '1' ]] \
  || fail 'unsupported run manifest version'
[[ "$(manifest_value "${MANIFEST}" run_dir)" == "${RUN_DIR}" ]] \
  || fail 'run manifest does not own the requested run directory'
[[ "$(manifest_value "${MANIFEST}" port)" == "${GATEWAY_PORT}" ]] \
  || fail 'run manifest must bind the dedicated 18443 port'
[[ -z "$(manifest_value "${MANIFEST}" process_pid)" ]] \
  || fail 'run manifest already owns a process'

BIND_ADDRESS="$(manifest_value "${MANIFEST}" bind_address)"
case "${BIND_ADDRESS}" in
  ''|'0.0.0.0'|'::'|'[::]'|'127.0.0.1'|'localhost'|'::1'|'[::1]')
    fail 'gateway bind address must be non-loopback and non-wildcard'
    ;;
esac

RUNTIME_PROPERTIES="$(manifest_value "${MANIFEST}" runtime_properties)"
require_private_file "${RUNTIME_PROPERTIES}" 'gateway runtime properties'
[[ "${RUNTIME_PROPERTIES}" == "${RUN_DIR}/"* ]] \
  || fail 'gateway runtime properties must be owned by this run directory'
require_private_file "${APPLICATION_CONFIG}" 'candidate application config'
[[ "${APPLICATION_CONFIG}" == "${RUN_DIR}/"* ]] \
  || fail 'candidate application config must be owned by this run directory'

[[ "${JAR_PATH}" == /* ]] || fail 'candidate JAR path is required'
[[ -f "${JAR_PATH}" && ! -L "${JAR_PATH}" ]] \
  || fail 'candidate JAR must be a regular non-symlink file'
JAR_PATH="$(cd "$(dirname "${JAR_PATH}")" && pwd -P)/$(basename "${JAR_PATH}")"
[[ "${JAR_PATH}" == /private/tmp/* ]] \
  || fail 'candidate JAR must come from an isolated /private/tmp worktree'
JAR_SHA256="$(shasum -a 256 "${JAR_PATH}" | awk '{print $1}')"
[[ "${JAR_SHA256}" =~ ^[0-9a-f]{64}$ ]] \
  || fail 'candidate JAR SHA-256 could not be computed'
[[ "${JAVA_BIN}" == /* && -x "${JAVA_BIN}" && ! -L "${JAVA_BIN}" ]] \
  || fail 'Java executable must be an absolute non-symlink executable'
[[ "${START_TIMEOUT_SECONDS}" =~ ^[0-9]+$ ]] \
  || fail 'start timeout must be a positive integer'
(( START_TIMEOUT_SECONDS >= 1 && START_TIMEOUT_SECONDS <= 300 )) \
  || fail 'start timeout must be between 1 and 300 seconds'

if lsof -nP -iTCP:"${GATEWAY_PORT}" -sTCP:LISTEN >/dev/null 2>&1; then
  fail 'dedicated 18443 port is already in use'
fi

LOG_FILE="${RUN_DIR}/gateway.log"
PID_FILE="${RUN_DIR}/gateway.pid"
touch "${LOG_FILE}"
chmod 600 "${LOG_FILE}"

COMMAND=(
  "${JAVA_BIN}"
  -jar "${JAR_PATH}"
  --spring.profiles.active=production,bim-worker-gateway
  "--spring.config.additional-location=file:${RUNTIME_PROPERTIES},file:${APPLICATION_CONFIG}"
  "--server.address=${BIND_ADDRESS}"
  "--server.port=${GATEWAY_PORT}"
  --server.ssl.enabled=true
  --server.ssl.client-auth=need
  --spring.flyway.enabled=false
  --springdoc.api-docs.enabled=false
  --springdoc.swagger-ui.enabled=false
  --delivery.asset.job-worker.enabled=false
  --delivery.storage.objectification.queue-worker.enabled=false
  --delivery.bim-lw.activation.worker=false
  --delivery.bim-lw.activation.retry=false
  --delivery.mobile.enabled=false
  --delivery.mobile.development-password-login.enabled=false
  --delivery.mobile.registration.enabled=false
  --delivery.mobile.upload.enabled=false
  --delivery.mobile.viewer.enabled=false
  --delivery.bim-lw.remote-gateway.enabled=true
)

nohup "${COMMAND[@]}" >>"${LOG_FILE}" 2>&1 &
PID=$!
printf '%s\n' "${PID}" >"${PID_FILE}"
chmod 600 "${PID_FILE}"

started=false
for (( waited=0; waited<START_TIMEOUT_SECONDS; waited++ )); do
  if ! kill -0 "${PID}" 2>/dev/null; then
    wait "${PID}" 2>/dev/null || true
    fail "candidate process exited before listening; inspect ${LOG_FILE}"
  fi
  if lsof -nP -a -p "${PID}" -iTCP:"${GATEWAY_PORT}" -sTCP:LISTEN \
      >/dev/null 2>&1; then
    started=true
    break
  fi
  sleep 1
done

if [[ "${started}" != 'true' ]]; then
  kill -TERM "${PID}" 2>/dev/null || true
  fail "candidate process did not bind 18443 within ${START_TIMEOUT_SECONDS}s"
fi

PROCESS_COMMAND="$(ps -p "${PID}" -o command=)"
[[ "${PROCESS_COMMAND}" == *"${JAR_PATH}"* \
  && "${PROCESS_COMMAND}" == *'production,bim-worker-gateway'* \
  && "${PROCESS_COMMAND}" == *'--server.port=18443'* ]] \
  || { kill -TERM "${PID}" 2>/dev/null || true; fail 'started process identity is unsafe'; }
PROCESS_COMMAND_SHA256="$(printf '%s' "${PROCESS_COMMAND}" | shasum -a 256 | awk '{print $1}')"
PROCESS_STARTED_AT="$(
  ps -p "${PID}" -o lstart= \
    | sed -E 's/^[[:space:]]+//; s/[[:space:]]+$//'
)"
[[ -n "${PROCESS_STARTED_AT}" ]] \
  || { kill -TERM "${PID}" 2>/dev/null || true; fail 'process start time is unavailable'; }

update_manifest_value "${MANIFEST}" process_pid "${PID}"
update_manifest_value "${MANIFEST}" process_command_sha256 \
  "${PROCESS_COMMAND_SHA256}"
update_manifest_value "${MANIFEST}" process_started_at "${PROCESS_STARTED_AT}"
update_manifest_value "${MANIFEST}" jar_path "${JAR_PATH}"
update_manifest_value "${MANIFEST}" jar_sha256 "${JAR_SHA256}"
chmod 600 "${MANIFEST}"

printf 'status=RUNNING run_id=%s pid=%s bind=%s port=%s\n' \
  "$(manifest_value "${MANIFEST}" run_id)" "${PID}" \
  "${BIND_ADDRESS}" "${GATEWAY_PORT}"
