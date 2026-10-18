#!/usr/bin/env bash
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
BACKEND_DIR="${ROOT_DIR}/backend"
RUN_ID="$(date +%Y%m%d%H%M%S)_$$_${RANDOM}"
CONTAINER="delivery-bim-lw-v2-mysql-${RUN_ID}"
FRESH_DB="bim_lw_v2_fresh_${RUN_ID}"
UPGRADE_DB="bim_lw_v2_upgrade_${RUN_ID}"
INVALID_UPGRADE_DB="bim_lw_v2_invalid_upgrade_${RUN_ID}"
DB_USER="bim_lw_v2_$$_${RANDOM}"
ROOT_PASSWORD="$(openssl rand -hex 24)"
DB_PASSWORD="$(openssl rand -hex 24)"
RUNTIME_DIR="$(mktemp -d /tmp/bim-lw-v2-persistence.XXXXXX)"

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

printf 'BIM-LW V2 persistence foundation isolated gate\n'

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
  CREATE DATABASE \`${FRESH_DB}\`
    CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci;
  CREATE DATABASE \`${UPGRADE_DB}\`
    CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci;
  CREATE DATABASE \`${INVALID_UPGRADE_DB}\`
    CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci;
  CREATE USER '${DB_USER}'@'%' IDENTIFIED BY '${DB_PASSWORD}';
  GRANT ALL PRIVILEGES ON \`${FRESH_DB}\`.* TO '${DB_USER}'@'%';
  GRANT ALL PRIVILEGES ON \`${UPGRADE_DB}\`.* TO '${DB_USER}'@'%';
  GRANT ALL PRIVILEGES ON \`${INVALID_UPGRADE_DB}\`.* TO '${DB_USER}'@'%';
"

DB_PORT="$(
  docker port "${CONTAINER}" 3306/tcp \
    | sed -nE 's#.*:([0-9]+)$#\1#p' \
    | head -1
)"
JDBC_SUFFIX='?useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=UTC&characterEncoding=utf8'
export BIM_LW_V2_FRESH_URL="jdbc:mysql://127.0.0.1:${DB_PORT}/${FRESH_DB}${JDBC_SUFFIX}"
export BIM_LW_V2_UPGRADE_URL="jdbc:mysql://127.0.0.1:${DB_PORT}/${UPGRADE_DB}${JDBC_SUFFIX}"
export BIM_LW_V2_INVALID_UPGRADE_URL="jdbc:mysql://127.0.0.1:${DB_PORT}/${INVALID_UPGRADE_DB}${JDBC_SUFFIX}"
export BIM_LW_V2_TEST_USERNAME="${DB_USER}"
export BIM_LW_V2_TEST_PASSWORD="${DB_PASSWORD}"

REPORT_APP="${BACKEND_DIR}/delivery-app/target/surefire-reports"
REPORT_ADAPTER="${BACKEND_DIR}/delivery-visualization-adapter/target/surefire-reports"
rm -f \
  "${REPORT_APP}/TEST-com.zhuoyu.delivery.app.BimLwV2PersistenceMigrationContractTest.xml" \
  "${REPORT_APP}/TEST-com.zhuoyu.delivery.app.BimLwV2V68MigrationContractTest.xml" \
  "${REPORT_APP}/TEST-com.zhuoyu.delivery.app.BimLwV2PersistenceMysqlIntegrationTest.xml" \
  "${REPORT_ADAPTER}/TEST-com.zhuoyu.delivery.visualization.bimlw.persistence.BimLwV2PublicationRepositoryContractTest.xml"

"${BACKEND_DIR}/mvnw" -f "${BACKEND_DIR}/pom.xml" \
  -pl delivery-app -am \
  -Dtest=BimLwV2PersistenceMigrationContractTest,BimLwV2V68MigrationContractTest,BimLwV2PersistenceMysqlIntegrationTest,BimLwV2PublicationRepositoryContractTest \
  -Dsurefire.failIfNoSpecifiedTests=false test

REPORT_APP="${REPORT_APP}" REPORT_ADAPTER="${REPORT_ADAPTER}" python3 - <<'PY'
import os
import pathlib
import xml.etree.ElementTree as ET

expected = {
    pathlib.Path(os.environ["REPORT_APP"])
    / "TEST-com.zhuoyu.delivery.app.BimLwV2PersistenceMigrationContractTest.xml": (1, 0),
    pathlib.Path(os.environ["REPORT_APP"])
    / "TEST-com.zhuoyu.delivery.app.BimLwV2V68MigrationContractTest.xml": (1, 0),
    pathlib.Path(os.environ["REPORT_APP"])
    / "TEST-com.zhuoyu.delivery.app.BimLwV2PersistenceMysqlIntegrationTest.xml": (11, 8),
    pathlib.Path(os.environ["REPORT_ADAPTER"])
    / "TEST-com.zhuoyu.delivery.visualization.bimlw.persistence.BimLwV2PublicationRepositoryContractTest.xml": (6, 0),
}
for report, (expected_tests, expected_skipped) in expected.items():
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
        "skipped": expected_skipped,
    }
    if actual != wanted:
        raise SystemExit(f"unexpected surefire result for {report.name}: {actual}")
PY

if [[ "$(mysql_candidate "${FRESH_DB}" \
    "SELECT CONCAT(MAX(CAST(version AS UNSIGNED)), ':', SUM(success = 0)) FROM flyway_schema_history WHERE version IS NOT NULL;")" != '84:0' ]]; then
  printf '%s did not finish current runtime cleanly at V84\n' "${FRESH_DB}" >&2
  exit 1
fi

if [[ "$(mysql_candidate "${UPGRADE_DB}" \
  "SELECT CONCAT(MAX(CAST(version AS UNSIGNED)), ':', SUM(success = 0)) FROM flyway_schema_history WHERE version IS NOT NULL;")" != '69:0' ]]; then
  printf '%s did not finish cleanly at V69\n' "${UPGRADE_DB}" >&2
  exit 1
fi

printf 'BIM-LW V2 persistence gate passed: executed=11 skipped=8, fresh-runtime=V1->V84, history-upgrade=V68->V69, invalid-scope=fail-closed\n'
