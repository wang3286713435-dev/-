#!/usr/bin/env bash
set -euo pipefail

BACKEND_PORT="${COLLAB_BACKEND_PORT:-}"
FRONTEND_PORT="${COLLAB_FRONTEND_PORT:-}"
DB_PORT="${COLLAB_DB_PORT:-}"
DB_NAME="${COLLAB_DB_NAME:-}"
DB_CONTAINER="${COLLAB_DB_CONTAINER:-delivery-mysql-collab-g1c-20260717}"
DB_USER="${COLLAB_DB_USER:-}"
DB_PASSWORD="${COLLAB_DB_PASSWORD:-}"
FLYWAY_ENABLED="${SPRING_FLYWAY_ENABLED:-}"
FORMAL_PID="${FORMAL_8080_EXPECTED_PID:-}"
FORMAL_JAR="${FORMAL_8080_EXPECTED_JAR:-}"
FORMAL_SHA="${FORMAL_8080_EXPECTED_SHA256:-}"

fail() {
  printf '[FAIL] %s\n' "$1" >&2
  exit 1
}

pass() {
  printf '[PASS] %s\n' "$1"
}

[[ "${BACKEND_PORT}" == "18081" ]] || fail 'COLLAB_BACKEND_PORT must equal 18081'
pass 'backend development port is 18081'

[[ "${FRONTEND_PORT}" == "15174" ]] || fail 'COLLAB_FRONTEND_PORT must equal 15174'
pass 'frontend development port is 15174'

[[ "${DB_PORT}" == "13316" ]] || fail 'COLLAB_DB_PORT must equal 13316'
pass 'isolated MySQL port is 13316'

[[ "${DB_NAME}" =~ ^delivery_platform_collab_g1c_[A-Za-z0-9_]+$ ]] \
  || fail 'COLLAB_DB_NAME must match delivery_platform_collab_g1c_%'
pass 'isolated database name is in the G1C namespace'

case "${FLYWAY_ENABLED}" in
  false|FALSE|False) ;;
  *) fail 'SPRING_FLYWAY_ENABLED must explicitly equal false' ;;
esac
pass 'Flyway is explicitly disabled for 18081'

[[ -n "${DB_USER}" ]] || fail 'COLLAB_DB_USER is required'
[[ -n "${DB_PASSWORD}" ]] || fail 'COLLAB_DB_PASSWORD is required'
command -v docker >/dev/null 2>&1 || fail 'docker is required for the isolated MySQL client'
docker ps --format '{{.Names}}' | rg -x "${DB_CONTAINER}" >/dev/null \
  || fail "isolated MySQL container is not running: ${DB_CONTAINER}"

database_name="$(
  docker exec -e MYSQL_PWD="${DB_PASSWORD}" "${DB_CONTAINER}" \
    mysql --protocol=TCP -h127.0.0.1 -P3306 --batch --raw --silent \
    -u"${DB_USER}" "${DB_NAME}" -e 'SELECT DATABASE();'
)"
[[ "${database_name}" == "${DB_NAME}" ]] || fail "connected to unexpected database: ${database_name}"
pass 'application account connects only to the named isolated database'

grants="$(
  docker exec -e MYSQL_PWD="${DB_PASSWORD}" "${DB_CONTAINER}" \
    mysql --protocol=TCP -h127.0.0.1 -P3306 --batch --raw --silent \
    -u"${DB_USER}" "${DB_NAME}" -e 'SHOW GRANTS FOR CURRENT_USER();'
)"
for required_privilege in SELECT INSERT UPDATE DELETE; do
  [[ "${grants}" == *"${required_privilege}"* ]] \
    || fail "application account is missing ${required_privilege}"
done
if [[ "${grants}" == *'ALL PRIVILEGES'* ]] \
  || [[ "${grants}" == *'CREATE'* ]] \
  || [[ "${grants}" == *'ALTER'* ]] \
  || [[ "${grants}" == *'DROP'* ]]; then
  fail 'application account must not have DDL privileges'
fi
pass 'application account has DML only and no DDL privileges'
grants=''

collab_table_count="$(
  docker exec -e MYSQL_PWD="${DB_PASSWORD}" "${DB_CONTAINER}" \
    mysql --protocol=TCP -h127.0.0.1 -P3306 --batch --raw --silent \
    -u"${DB_USER}" "${DB_NAME}" -e \
    "SELECT COUNT(*) FROM information_schema.tables WHERE table_schema = DATABASE() AND table_name LIKE 'collab\\_%';"
)"
[[ "${collab_table_count}" == "14" ]] || fail "expected 14 V48 collaboration tables, got ${collab_table_count}"
pass 'V48 collaboration table boundary is present'

[[ "${FORMAL_PID}" =~ ^[0-9]+$ ]] || fail 'FORMAL_8080_EXPECTED_PID must be a numeric baseline PID'
[[ -f "${FORMAL_JAR}" ]] || fail 'FORMAL_8080_EXPECTED_JAR must be an existing file'
[[ "${FORMAL_SHA}" =~ ^[0-9a-f]{64}$ ]] || fail 'FORMAL_8080_EXPECTED_SHA256 must be a lowercase SHA-256'

actual_pid="$(lsof -nP -iTCP:8080 -sTCP:LISTEN -t 2>/dev/null | head -n 1 || true)"
[[ "${actual_pid}" == "${FORMAL_PID}" ]] || fail "formal 8080 PID changed: expected ${FORMAL_PID}, got ${actual_pid:-none}"
actual_sha="$(shasum -a 256 "${FORMAL_JAR}" | awk '{print $1}')"
[[ "${actual_sha}" == "${FORMAL_SHA}" ]] || fail 'formal 8080 JAR SHA-256 changed'
formal_command="$(ps -p "${FORMAL_PID}" -o command=)"
[[ "${formal_command}" == *"${FORMAL_JAR}"* ]] || fail 'formal 8080 PID does not run the expected JAR'
pass 'formal 8080 PID, JAR path and SHA-256 still match the frozen baseline'

printf '%s\n' '=== RESULT: WEB-G1C ISOLATION_GUARD_PASS ==='
