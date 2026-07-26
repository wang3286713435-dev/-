#!/usr/bin/env bash
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
BACKEND_DIR="${ROOT_DIR}/backend"
RUN_ID="$(date +%Y%m%d%H%M%S)_$$_${RANDOM}"
CONTAINER="delivery-bim-lw-v69-v70-mysql-${RUN_ID}"
FRESH_DB="bim_lw_v70_fresh_${RUN_ID}"
UPGRADE_DB="bim_lw_v70_upgrade_${RUN_ID}"
INVALID_DB="bim_lw_v69_invalid_${RUN_ID}"
CONCURRENCY_DB="bim_lw_v70_concurrency_${RUN_ID}"
DB_USER="bim_lw_v70_$$_${RANDOM}"
ROOT_PASSWORD="$(openssl rand -hex 24)"
DB_PASSWORD="$(openssl rand -hex 24)"
RUNTIME_DIR="$(mktemp -d /tmp/bim-lw-v69-v70.XXXXXX)"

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

printf 'BIM-LW V69/V70 isolated MySQL 8.4 migration gate\n'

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
  CREATE DATABASE \`${INVALID_DB}\`
    CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci;
  CREATE DATABASE \`${CONCURRENCY_DB}\`
    CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci;
  CREATE USER '${DB_USER}'@'%' IDENTIFIED BY '${DB_PASSWORD}';
  GRANT ALL PRIVILEGES ON \`${FRESH_DB}\`.* TO '${DB_USER}'@'%';
  GRANT ALL PRIVILEGES ON \`${UPGRADE_DB}\`.* TO '${DB_USER}'@'%';
  GRANT ALL PRIVILEGES ON \`${INVALID_DB}\`.* TO '${DB_USER}'@'%';
  GRANT ALL PRIVILEGES ON \`${CONCURRENCY_DB}\`.* TO '${DB_USER}'@'%';
"

DB_PORT="$(
  docker port "${CONTAINER}" 3306/tcp \
    | sed -nE 's#.*:([0-9]+)$#\1#p' \
    | head -1
)"
JDBC_SUFFIX='?useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=UTC&characterEncoding=utf8'
export BIM_LW_V69_V70_FRESH_URL="jdbc:mysql://127.0.0.1:${DB_PORT}/${FRESH_DB}${JDBC_SUFFIX}"
export BIM_LW_V69_V70_UPGRADE_URL="jdbc:mysql://127.0.0.1:${DB_PORT}/${UPGRADE_DB}${JDBC_SUFFIX}"
export BIM_LW_V69_V70_INVALID_URL="jdbc:mysql://127.0.0.1:${DB_PORT}/${INVALID_DB}${JDBC_SUFFIX}"
export BIM_LW_V69_V70_CONCURRENCY_URL="jdbc:mysql://127.0.0.1:${DB_PORT}/${CONCURRENCY_DB}${JDBC_SUFFIX}"
export BIM_LW_V69_V70_TEST_USERNAME="${DB_USER}"
export BIM_LW_V69_V70_TEST_PASSWORD="${DB_PASSWORD}"

REPORT_APP="${BACKEND_DIR}/delivery-app/target/surefire-reports"
rm -f \
  "${REPORT_APP}/TEST-com.zhuoyu.delivery.app.BimLwV2PersistenceMigrationContractTest.xml" \
  "${REPORT_APP}/TEST-com.zhuoyu.delivery.app.BimLwV2V68MigrationContractTest.xml" \
  "${REPORT_APP}/TEST-com.zhuoyu.delivery.app.BimLwV2V69MigrationContractTest.xml" \
  "${REPORT_APP}/TEST-com.zhuoyu.delivery.app.BimLwV2V70MigrationContractTest.xml" \
  "${REPORT_APP}/TEST-com.zhuoyu.delivery.app.BimLwV2V69V70MigrationMysqlIntegrationTest.xml"

"${BACKEND_DIR}/mvnw" -f "${BACKEND_DIR}/pom.xml" \
  -pl delivery-app -am \
  -Dtest=BimLwV2PersistenceMigrationContractTest,BimLwV2V68MigrationContractTest,BimLwV2V69MigrationContractTest,BimLwV2V70MigrationContractTest,BimLwV2V69V70MigrationMysqlIntegrationTest \
  -Dsurefire.failIfNoSpecifiedTests=false test

REPORT_APP="${REPORT_APP}" python3 - <<'PY'
import os
import pathlib
import xml.etree.ElementTree as ET

expected = {
    "BimLwV2PersistenceMigrationContractTest": 1,
    "BimLwV2V68MigrationContractTest": 1,
    "BimLwV2V69MigrationContractTest": 1,
    "BimLwV2V70MigrationContractTest": 1,
    "BimLwV2V69V70MigrationMysqlIntegrationTest": 4,
}
report_dir = pathlib.Path(os.environ["REPORT_APP"])
for class_name, expected_tests in expected.items():
    report = report_dir / f"TEST-com.zhuoyu.delivery.app.{class_name}.xml"
    if not report.is_file():
        raise SystemExit(f"missing surefire report: {report}")
    suite = ET.parse(report).getroot()
    actual = {
        key: int(suite.attrib.get(key, "0"))
        for key in ("tests", "failures", "errors", "skipped")
    }
    wanted = {
        "tests": expected_tests,
        "failures": 0,
        "errors": 0,
        "skipped": 0,
    }
    if actual != wanted:
        raise SystemExit(f"unexpected surefire result for {report.name}: {actual}")
PY

for database in \
  "${FRESH_DB}" "${UPGRADE_DB}" "${INVALID_DB}" "${CONCURRENCY_DB}"; do
  history="$({
    mysql_candidate "${database}" \
      "SELECT CONCAT(MAX(CAST(version AS UNSIGNED)), ':', SUM(success = 1), ':', SUM(success = 0)) FROM flyway_schema_history WHERE version IS NOT NULL;"
  })"
  if [[ "${history}" != '70:67:0' ]]; then
    printf '%s migration history mismatch: %s\n' "${database}" "${history}" >&2
    exit 1
  fi
done

fresh_checksums="$(mysql_candidate "${FRESH_DB}" \
  "SELECT GROUP_CONCAT(CONCAT(version, ':', checksum) ORDER BY CAST(version AS UNSIGNED) SEPARATOR ',') FROM flyway_schema_history WHERE version IN ('69', '70') AND success = 1;")"
for database in "${UPGRADE_DB}" "${INVALID_DB}" "${CONCURRENCY_DB}"; do
  candidate_checksums="$(mysql_candidate "${database}" \
    "SELECT GROUP_CONCAT(CONCAT(version, ':', checksum) ORDER BY CAST(version AS UNSIGNED) SEPARATOR ',') FROM flyway_schema_history WHERE version IN ('69', '70') AND success = 1;")"
  if [[ "${candidate_checksums}" != "${fresh_checksums}" ]]; then
    printf '%s V69/V70 checksum mismatch\n' "${database}" >&2
    exit 1
  fi
done

printf 'BIM-LW V69/V70 gate passed: tests=8, fresh=V1->V70, upgrade=V68->V70, invalid-history=fail-closed-recoverable, generation-race=unique, checksums=stable\n'
