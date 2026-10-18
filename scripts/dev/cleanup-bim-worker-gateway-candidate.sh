#!/usr/bin/env bash
set -euo pipefail
umask 077

fail() {
  printf 'BIM worker gateway candidate cleanup failed: %s\n' "$1" >&2
  exit 1
}

private_mode() {
  stat -f '%Lp' "$1" 2>/dev/null || stat -c '%a' "$1"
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

state_value() {
  manifest_value "$1" "$2"
}

verify_process_identity() {
  local pid="$1"
  local expected_sha="$2"
  local expected_started_at="$3"
  local expected_jar_path="$4"
  local expected_jar_sha256="$5"
  local command
  command="$(ps -p "${pid}" -o command= 2>/dev/null || true)"
  [[ -n "${command}" ]] || return 1
  [[ "${command}" == *'production,bim-worker-gateway'* \
    && "${command}" == *'--server.port=18443'* \
    && "${command}" == *"${expected_jar_path}"* ]] || return 1
  local actual_sha
  actual_sha="$(printf '%s' "${command}" | shasum -a 256 | awk '{print $1}')"
  [[ "${actual_sha}" == "${expected_sha}" ]] || return 1
  local actual_started_at
  actual_started_at="$(
    ps -p "${pid}" -o lstart= 2>/dev/null \
      | sed -E 's/^[[:space:]]+//; s/[[:space:]]+$//'
  )"
  [[ "${actual_started_at}" == "${expected_started_at}" ]] || return 1
  [[ -f "${expected_jar_path}" && ! -L "${expected_jar_path}" ]] \
    || return 1
  local actual_jar_sha256
  actual_jar_sha256="$(
    shasum -a 256 "${expected_jar_path}" | awk '{print $1}'
  )"
  [[ "${actual_jar_sha256}" == "${expected_jar_sha256}" ]]
}

RUN_DIR="${BIM_WORKER_GATEWAY_RUN_DIR:-}"
RUN_PREFIX='/private/tmp/zhuoyu-bim-worker-gateway-candidate/'
[[ "${RUN_DIR}" == "${RUN_PREFIX}"* ]] \
  || fail 'run directory is outside the dedicated candidate root'
RUN_BASENAME="${RUN_DIR#"${RUN_PREFIX}"}"
[[ "${RUN_BASENAME}" =~ ^[A-Za-z0-9][A-Za-z0-9._-]{5,79}$ ]] \
  || fail 'run directory name is not one safe candidate run id'
if [[ ! -e "${RUN_DIR}" ]]; then
  printf 'status=ALREADY_CLEAN run_id=%s run_dir=%s\n' \
    "${RUN_BASENAME}" "${RUN_DIR}"
  exit 0
fi
[[ -d "${RUN_DIR}" && ! -L "${RUN_DIR}" ]] \
  || fail 'run directory must be a non-symlink directory'
RUN_DIR="$(cd "${RUN_DIR}" && pwd -P)"
MANIFEST="${RUN_DIR}/run.manifest"
[[ -f "${MANIFEST}" && ! -L "${MANIFEST}" \
  && "$(private_mode "${MANIFEST}")" == '600' ]] \
  || fail 'private run manifest is unavailable'
[[ "$(manifest_value "${MANIFEST}" manifest_version)" == '1' \
  && "$(manifest_value "${MANIFEST}" run_dir)" == "${RUN_DIR}" \
  && "$(manifest_value "${MANIFEST}" run_id)" == "$(basename "${RUN_DIR}")" \
  && "$(manifest_value "${MANIFEST}" port)" == '18443' ]] \
  || fail 'run manifest ownership or dedicated port is invalid'

PID="$(manifest_value "${MANIFEST}" process_pid)"
PROCESS_COMMAND_SHA256="$(manifest_value "${MANIFEST}" process_command_sha256)"
PROCESS_STARTED_AT="$(manifest_value "${MANIFEST}" process_started_at)"
JAR_PATH="$(manifest_value "${MANIFEST}" jar_path)"
JAR_SHA256="$(manifest_value "${MANIFEST}" jar_sha256)"
if [[ -n "${PID}" ]]; then
  [[ "${PID}" =~ ^[0-9]+$ \
    && "${PROCESS_COMMAND_SHA256}" =~ ^[0-9a-f]{64}$ \
    && -n "${PROCESS_STARTED_AT}" \
    && "${JAR_PATH}" == /private/tmp/* \
    && "${JAR_SHA256}" =~ ^[0-9a-f]{64}$ ]] \
    || fail 'run manifest process identity is invalid'
  if kill -0 "${PID}" 2>/dev/null; then
    verify_process_identity "${PID}" "${PROCESS_COMMAND_SHA256}" \
      "${PROCESS_STARTED_AT}" "${JAR_PATH}" "${JAR_SHA256}" \
      || fail 'PID exists but no longer belongs to this candidate run'
    kill -TERM "${PID}"
    for _ in {1..30}; do
      kill -0 "${PID}" 2>/dev/null || break
      sleep 1
    done
    if kill -0 "${PID}" 2>/dev/null; then
      verify_process_identity "${PID}" "${PROCESS_COMMAND_SHA256}" \
        "${PROCESS_STARTED_AT}" "${JAR_PATH}" "${JAR_SHA256}" \
        || fail 'PID was reused while waiting for candidate shutdown'
      kill -KILL "${PID}"
    fi
  fi
fi

SEED_STATE="$(manifest_value "${MANIFEST}" seed_state_file)"
if [[ -n "${SEED_STATE}" ]]; then
  [[ "${SEED_STATE}" == "${RUN_DIR}/"* \
    && -f "${SEED_STATE}" && ! -L "${SEED_STATE}" \
    && "$(private_mode "${SEED_STATE}")" == '600' ]] \
    || fail 'seed state is not owned by this candidate run'
  [[ "$(state_value "${SEED_STATE}" state_version)" == '1' ]] \
    || fail 'unsupported seed state version'

  MYSQL_EXECUTOR="${BIM_WORKER_GATEWAY_MYSQL_EXECUTOR:-}"
  [[ "${MYSQL_EXECUTOR}" == "${RUN_DIR}/"* \
    && -f "${MYSQL_EXECUTOR}" && -x "${MYSQL_EXECUTOR}" \
    && ! -L "${MYSQL_EXECUTOR}" \
    && "$(private_mode "${MYSQL_EXECUTOR}")" == '700' ]] \
    || fail 'run-owned candidate MySQL executor is required for seed cleanup'

  DATABASE="$(state_value "${SEED_STATE}" database)"
  NODE_ID="$(state_value "${SEED_STATE}" node_id)"
  NODE_HANDLE="$(state_value "${SEED_STATE}" node_handle)"
  NODE_CREATED="$(state_value "${SEED_STATE}" node_created)"
  CERTIFICATE_ID="$(state_value "${SEED_STATE}" certificate_id)"
  CERTIFICATE_FINGERPRINT="$(state_value "${SEED_STATE}" certificate_fingerprint_sha256)"
  CERTIFICATE_CREATED="$(state_value "${SEED_STATE}" certificate_created)"
  [[ "${DATABASE}" =~ ^bim_worker_gateway_candidate_[A-Za-z0-9_]{6,64}$ \
    && "${NODE_ID}" =~ ^[0-9]+$ \
    && "${NODE_HANDLE}" =~ ^bimnode_[0-9a-f]{64}$ \
    && "${NODE_CREATED}" =~ ^[01]$ \
    && "${CERTIFICATE_ID}" =~ ^[0-9]+$ \
    && "${CERTIFICATE_FINGERPRINT}" =~ ^[0-9a-f]{64}$ \
    && "${CERTIFICATE_CREATED}" =~ ^[01]$ ]] \
    || fail 'seed state identity is invalid'

  CLEANUP_RESULT="$("${MYSQL_EXECUTOR}" "${DATABASE}" <<SQL
START TRANSACTION;
DELETE FROM visualization_bim_worker_node_certificates
WHERE ${CERTIFICATE_CREATED} = 1
  AND id = ${CERTIFICATE_ID}
  AND node_id = ${NODE_ID}
  AND certificate_fingerprint_sha256 = '${CERTIFICATE_FINGERPRINT}';
DELETE FROM visualization_bim_worker_nodes
WHERE ${NODE_CREATED} = 1
  AND id = ${NODE_ID}
  AND node_handle = '${NODE_HANDLE}';
COMMIT;
SELECT CONCAT('certificate_remaining=', COUNT(*))
FROM visualization_bim_worker_node_certificates
WHERE ${CERTIFICATE_CREATED} = 1
  AND id = ${CERTIFICATE_ID}
  AND certificate_fingerprint_sha256 = '${CERTIFICATE_FINGERPRINT}';
SELECT CONCAT('node_remaining=', COUNT(*))
FROM visualization_bim_worker_nodes
WHERE ${NODE_CREATED} = 1
  AND id = ${NODE_ID}
  AND node_handle = '${NODE_HANDLE}';
SQL
)"
  [[ "${CLEANUP_RESULT}" == *'certificate_remaining=0'* \
    && "${CLEANUP_RESULT}" == *'node_remaining=0'* ]] \
    || fail 'candidate seed cleanup was not exact and complete'
fi

RUN_ID="$(manifest_value "${MANIFEST}" run_id)"
rm -rf -- "${RUN_DIR}"
printf 'status=CLEANED run_id=%s run_dir=%s\n' "${RUN_ID}" "${RUN_DIR}"
