#!/usr/bin/env bash
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
BACKEND_DIR="${ROOT_DIR}/backend"
RUN_ID="$(date +%Y%m%d%H%M%S)_$$_${RANDOM}"
CONTAINER="delivery-project-identity-v87-mysql-${RUN_ID}"
FRESH_DB="project_identity_v87_fresh_${RUN_ID}"
UPGRADE_DB="project_identity_v87_upgrade_${RUN_ID}"
DB_USER="project_identity_v87_$$_${RANDOM}"
ROOT_PASSWORD="$(openssl rand -hex 24)"
DB_PASSWORD="$(openssl rand -hex 24)"
RUNTIME_DIR="$(mktemp -d /tmp/project-identity-v87.XXXXXX)"

cleanup() {
  local exit_code=$?
  trap - EXIT INT TERM
  docker rm -f "${CONTAINER}" >/dev/null 2>&1 || true
  rm -rf "${RUNTIME_DIR}"
  exit "${exit_code}"
}
trap cleanup EXIT INT TERM

mysql_root() {
  docker exec -e MYSQL_PWD="${ROOT_PASSWORD}" "${CONTAINER}" \
    mysql --default-character-set=utf8mb4 -uroot -N -B -e "$1"
}

mysql_candidate() {
  local database="$1"
  local sql="$2"
  docker exec -e MYSQL_PWD="${DB_PASSWORD}" "${CONTAINER}" \
    mysql --default-character-set=utf8mb4 -u"${DB_USER}" -N -B \
      "${database}" -e "${sql}"
}

printf 'Project display identity V87 isolated gate\n'

docker run -d --rm \
  --name "${CONTAINER}" \
  -p 127.0.0.1::3306 \
  -e MYSQL_ROOT_PASSWORD="${ROOT_PASSWORD}" \
  mysql:8.4 >"${RUNTIME_DIR}/container-id"

ready=false
for _ in {1..120}; do
  if mysql_root 'SELECT 1;' >/dev/null 2>&1; then
    ready=true
    break
  fi
  sleep 0.5
done
if [[ "${ready}" != "true" ]]; then
  docker logs "${CONTAINER}" >&2 || true
  printf 'MySQL 8.4 did not become ready\n' >&2
  exit 1
fi

mysql_root "
  SET GLOBAL log_bin_trust_function_creators = 1;
  CREATE DATABASE \`${FRESH_DB}\`
    CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci;
  CREATE DATABASE \`${UPGRADE_DB}\`
    CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci;
  CREATE USER '${DB_USER}'@'%' IDENTIFIED BY '${DB_PASSWORD}';
  GRANT ALL PRIVILEGES ON \`${FRESH_DB}\`.* TO '${DB_USER}'@'%';
  GRANT ALL PRIVILEGES ON \`${UPGRADE_DB}\`.* TO '${DB_USER}'@'%';
"

DB_PORT="$(
  docker port "${CONTAINER}" 3306/tcp \
    | sed -nE 's#.*:([0-9]+)$#\1#p' \
    | head -1
)"
JDBC_SUFFIX='?useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=UTC&characterEncoding=utf8'
export PROJECT_IDENTITY_V87_FRESH_URL="jdbc:mysql://127.0.0.1:${DB_PORT}/${FRESH_DB}${JDBC_SUFFIX}"
export PROJECT_IDENTITY_V87_UPGRADE_URL="jdbc:mysql://127.0.0.1:${DB_PORT}/${UPGRADE_DB}${JDBC_SUFFIX}"
export PROJECT_IDENTITY_V87_TEST_USERNAME="${DB_USER}"
export PROJECT_IDENTITY_V87_TEST_PASSWORD="${DB_PASSWORD}"

REPORT="${BACKEND_DIR}/delivery-app/target/surefire-reports/TEST-com.zhuoyu.delivery.app.ProjectDisplayIdentityV87MysqlIntegrationTest.xml"
rm -f "${REPORT}"

"${BACKEND_DIR}/mvnw" -f "${BACKEND_DIR}/pom.xml" \
  -pl delivery-app -am \
  -Dtest='ProjectDisplayIdentityV87MigrationContractTest,ProjectDisplayIdentityV87MysqlIntegrationTest' \
  -Dsurefire.failIfNoSpecifiedTests=false test

REPORT="${REPORT}" python3 - <<'PY'
import os
import pathlib
import xml.etree.ElementTree as ET

report = pathlib.Path(os.environ["REPORT"])
if not report.is_file():
    raise SystemExit(f"missing surefire report: {report}")
suite = ET.parse(report).getroot()
actual = {
    key: int(suite.attrib.get(key, "0"))
    for key in ("tests", "failures", "errors", "skipped")
}
expected = {"tests": 2, "failures": 0, "errors": 0, "skipped": 0}
if actual != expected:
    raise SystemExit(f"unexpected MySQL integration result: {actual}")
PY

for database in "${FRESH_DB}" "${UPGRADE_DB}"; do
  history="$(mysql_candidate "${database}" \
    "SELECT CONCAT(MAX(CAST(version AS UNSIGNED)), ':', SUM(success = 0)) FROM flyway_schema_history WHERE version IS NOT NULL;")"
  if [[ "${history}" != '87:0' ]]; then
    printf '%s migration history mismatch: %s\n' "${database}" "${history}" >&2
    exit 1
  fi
done

printf 'Project display identity gate passed: MySQL 8.4 fresh V1->V87, V86->V87, ordered backfill, release/reuse, duplicate guards\n'
