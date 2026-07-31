#!/usr/bin/env bash
# Remove one retained MINIAPP-MESSAGING-V1.2 isolated candidate.
set -euo pipefail
umask 077

STATE_FILE="${1:-}"

die() {
  printf 'cleanup refused: %s\n' "$1" >&2
  exit 1
}

[[ -n "${STATE_FILE}" && -f "${STATE_FILE}" && ! -L "${STATE_FILE}" ]] \
  || die "pass a regular candidate-state.json file"
command -v jq >/dev/null 2>&1 || die "jq is required"

VERSION="$(jq -r '.version // empty' "${STATE_FILE}")"
CANDIDATE_PID="$(jq -r '.candidatePid // empty' "${STATE_FILE}")"
CANDIDATE_PORT="$(jq -r '.candidatePort // empty' "${STATE_FILE}")"
APP_JAR="$(jq -r '.appJar // empty' "${STATE_FILE}")"
DB_CONTAINER="$(jq -r '.database.container // empty' "${STATE_FILE}")"
DB_CONTAINER_OWNED="$(jq -r '.database.owned // false' "${STATE_FILE}")"
DB_NAME="$(jq -r '.database.name // empty' "${STATE_FILE}")"
DB_USER="$(jq -r '.database.user // empty' "${STATE_FILE}")"
RUNTIME_DIR="$(jq -r '.runtimeDir // empty' "${STATE_FILE}")"
CANDIDATE_LABEL="$(jq -r '.launchAgent.label // empty' "${STATE_FILE}")"
CANDIDATE_PLIST="$(jq -r '.launchAgent.plist // empty' "${STATE_FILE}")"

[[ "${VERSION}" == "MINIAPP-MESSAGING-V1.2" ]] || die "unexpected candidate version"
[[ "${CANDIDATE_PORT}" == "18184" ]] || die "unexpected candidate port"
[[ "${DB_NAME}" =~ ^delivery_candidate_msgv12_[A-Za-z0-9]+$ ]] \
  || die "unexpected isolated database name"
[[ "${DB_USER}" =~ ^cand_[a-f0-9]{20}$ ]] || die "unexpected isolated database user"
[[ "$(basename "${RUNTIME_DIR}")" == zhuoyu-miniapp-msg-v12-* ]] \
  || die "unexpected runtime directory"
[[ "${RUNTIME_DIR}" == /tmp/* || "${RUNTIME_DIR}" == "${HOME}/.zhuoyu-delivery/candidates/"* ]] \
  || die "runtime directory is outside the allowed candidate roots"
[[ "${CANDIDATE_LABEL}" =~ ^com\.zhuoyu\.miniapp\.messaging\.v12\.[A-Za-z0-9.-]+$ ]] \
  || die "unexpected candidate LaunchAgent label"
[[ "${CANDIDATE_PLIST}" == "${RUNTIME_DIR}/"*".plist" ]] \
  || die "unexpected candidate LaunchAgent plist"

launchctl bootout "gui/$(id -u)/${CANDIDATE_LABEL}" >/dev/null 2>&1 || true
if [[ "${CANDIDATE_PID}" =~ ^[1-9][0-9]*$ ]] \
  && kill -0 "${CANDIDATE_PID}" >/dev/null 2>&1; then
  PROCESS_COMMAND="$(ps -p "${CANDIDATE_PID}" -o command= 2>/dev/null || true)"
  [[ "${PROCESS_COMMAND}" == *"-jar ${APP_JAR}"* || "${PROCESS_COMMAND}" == *"-jar \"${APP_JAR}\""* ]] \
    || die "candidate PID does not run the recorded JAR"
  kill "${CANDIDATE_PID}"
  for _ in {1..40}; do
    kill -0 "${CANDIDATE_PID}" >/dev/null 2>&1 || break
    sleep 0.25
  done
  if kill -0 "${CANDIDATE_PID}" >/dev/null 2>&1; then
    kill -9 "${CANDIDATE_PID}"
  fi
fi

LISTENER_PID="$(lsof -nP -tiTCP:18184 -sTCP:LISTEN 2>/dev/null | head -n 1 || true)"
[[ -z "${LISTENER_PID}" ]] || die "port 18184 is still owned by another process"

if [[ "${DB_CONTAINER_OWNED}" == "true" ]]; then
  [[ "${DB_CONTAINER}" == zhuoyu-miniapp-messaging-v12-* ]] \
    || die "refusing to remove an unexpected database container"
  docker rm -f -v "${DB_CONTAINER}" >/dev/null 2>&1 || true
else
  docker inspect "${DB_CONTAINER}" >/dev/null 2>&1 \
    || die "isolated database container is unavailable"
  DB_ROOT_PASSWORD="$(
    docker inspect "${DB_CONTAINER}" --format '{{json .Config.Env}}' \
      | python3 -c '
import json
import sys

for item in json.load(sys.stdin):
    if item.startswith("MYSQL_ROOT_PASSWORD="):
        print(item.split("=", 1)[1])
        break
'
  )"
  [[ -n "${DB_ROOT_PASSWORD}" ]] || die "cannot read isolated database root credential"
  MYSQL_PWD="${DB_ROOT_PASSWORD}" docker exec -i -e MYSQL_PWD \
    "${DB_CONTAINER}" mysql --default-character-set=utf8mb4 -uroot -N -B <<SQL
DROP DATABASE IF EXISTS \`${DB_NAME}\`;
DROP USER IF EXISTS '${DB_USER}'@'%';
SQL
fi

rm -rf "${RUNTIME_DIR}"
printf 'MINIAPP-MESSAGING-V1.2 isolated candidate cleaned\n'
