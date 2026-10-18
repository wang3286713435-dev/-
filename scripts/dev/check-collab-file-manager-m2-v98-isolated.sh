#!/usr/bin/env bash
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
BACKEND_DIR="${ROOT_DIR}/backend"
RUN_ID="$(date +%Y%m%d%H%M%S)_$$_${RANDOM}"
CONTAINER="delivery-collab-file-m2-v98-${RUN_ID}"
FRESH_DB="collab_file_m2_v98_fresh_${RUN_ID}"
UPGRADE_DB="collab_file_m2_v98_upgrade_${RUN_ID}"
DB_USER="collab_m2_v98_$$_${RANDOM}"
ROOT_PASSWORD="$(openssl rand -hex 24)"
DB_PASSWORD="$(openssl rand -hex 24)"
RUNTIME_DIR="$(mktemp -d /tmp/collab-file-m2-v98.XXXXXX)"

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

printf 'Collab file manager M2 V98 isolated migration gate\n'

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
[[ "${ready}" == "true" ]] || { docker logs "${CONTAINER}" >&2 || true; exit 1; }

mysql_root "
  SET GLOBAL log_bin_trust_function_creators = 1;
  CREATE DATABASE \`${FRESH_DB}\` CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci;
  CREATE DATABASE \`${UPGRADE_DB}\` CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci;
  CREATE USER '${DB_USER}'@'%' IDENTIFIED BY '${DB_PASSWORD}';
  GRANT ALL PRIVILEGES ON \`${FRESH_DB}\`.* TO '${DB_USER}'@'%';
  GRANT ALL PRIVILEGES ON \`${UPGRADE_DB}\`.* TO '${DB_USER}'@'%';
"

DB_PORT="$(docker port "${CONTAINER}" 3306/tcp | sed -nE 's#.*:([0-9]+)$#\1#p' | head -1)"
JDBC_SUFFIX='?useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=UTC&characterEncoding=utf8'
export COLLAB_FILE_M2_V98_FRESH_URL="jdbc:mysql://127.0.0.1:${DB_PORT}/${FRESH_DB}${JDBC_SUFFIX}"
export COLLAB_FILE_M2_V98_UPGRADE_URL="jdbc:mysql://127.0.0.1:${DB_PORT}/${UPGRADE_DB}${JDBC_SUFFIX}"
export COLLAB_FILE_M2_V98_MYSQL_URL="${COLLAB_FILE_M2_V98_FRESH_URL}"
export COLLAB_FILE_M2_V98_MYSQL_USERNAME="${DB_USER}"
export COLLAB_FILE_M2_V98_MYSQL_PASSWORD="${DB_PASSWORD}"

INTEGRATION_REPORT="${BACKEND_DIR}/delivery-app/target/surefire-reports/TEST-com.zhuoyu.delivery.app.CollaborationFileBackgroundTasksV98MysqlIntegrationTest.xml"
CONTRACT_REPORT="${BACKEND_DIR}/delivery-app/target/surefire-reports/TEST-com.zhuoyu.delivery.app.CollaborationFileBackgroundTasksV98MigrationContractTest.xml"
rm -f "${INTEGRATION_REPORT}" "${CONTRACT_REPORT}"

"${BACKEND_DIR}/mvnw" -f "${BACKEND_DIR}/pom.xml" \
  -pl delivery-app -am \
  -Dtest='CollaborationFileBackgroundTasksV98MigrationContractTest,CollaborationFileBackgroundTasksV98MysqlIntegrationTest' \
  -Dsurefire.failIfNoSpecifiedTests=false test

INTEGRATION_REPORT="${INTEGRATION_REPORT}" CONTRACT_REPORT="${CONTRACT_REPORT}" python3 - <<'PY'
import os
import pathlib
import xml.etree.ElementTree as ET

expected = {
    os.environ["INTEGRATION_REPORT"]: {"tests": 2, "failures": 0, "errors": 0, "skipped": 0},
    os.environ["CONTRACT_REPORT"]: {"tests": 7, "failures": 0, "errors": 0, "skipped": 0},
}
for raw_path, wanted in expected.items():
    report = pathlib.Path(raw_path)
    if not report.is_file():
        raise SystemExit(f"missing surefire report: {report}")
    suite = ET.parse(report).getroot()
    actual = {key: int(suite.attrib.get(key, "0")) for key in wanted}
    if actual != wanted:
        raise SystemExit(f"unexpected MySQL result for {report.name}: {actual}")
PY

for database in "${FRESH_DB}" "${UPGRADE_DB}"; do
  history="$(mysql_candidate "${database}" \
    "SELECT CONCAT(MAX(CAST(version AS UNSIGNED)), ':', SUM(success = 0)) FROM flyway_schema_history WHERE version IS NOT NULL;")"
  [[ "${history}" == '98:0' ]] || { printf '%s migration history mismatch: %s\n' "${database}" "${history}" >&2; exit 1; }
done

printf 'Collab file manager M2 gate passed: MySQL 8.4 fresh V1->V98 and V97->V98\n'
