#!/usr/bin/env bash
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
BACKEND_DIR="${ROOT_DIR}/backend"
RUN_ID="$(date +%Y%m%d%H%M%S)_$$_${RANDOM}"
CONTAINER="delivery-bim-worker-v92-mysql-${RUN_ID}"
FRESH_DB="bim_worker_v92_fresh_${RUN_ID}"
UPGRADE_DB="bim_worker_v92_upgrade_${RUN_ID}"
FORMAL_UPGRADE_DB="bim_worker_v92_formal_upgrade_${RUN_ID}"
DB_USER="bim_worker_v92_$$_${RANDOM}"
ROOT_PASSWORD="$(openssl rand -hex 24)"
DB_PASSWORD="$(openssl rand -hex 24)"
RUNTIME_DIR="$(mktemp -d /tmp/bim-worker-v92-ledger.XXXXXX)"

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

printf 'BIM remote-worker V92 ledger isolated gate\n'

docker run -d --rm \
  --label zhuoyu.test-scope=bim-worker-v92-ledger \
  --name "${CONTAINER}" \
  -p 127.0.0.1::3306 \
  -e MYSQL_ROOT_PASSWORD="${ROOT_PASSWORD}" \
  mysql:8.4 >"${RUNTIME_DIR}/container-id"

ready=false
consecutive_ready=0
for _ in {1..240}; do
  if mysql_root 'SELECT 1;' >/dev/null 2>&1; then
    consecutive_ready=$((consecutive_ready + 1))
    if [[ "${consecutive_ready}" -ge 3 ]]; then
      ready=true
      break
    fi
  else
    consecutive_ready=0
  fi
  sleep 0.25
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
  CREATE DATABASE \`${FORMAL_UPGRADE_DB}\`
    CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci;
  CREATE USER '${DB_USER}'@'%' IDENTIFIED BY '${DB_PASSWORD}';
  GRANT ALL PRIVILEGES ON \`${FRESH_DB}\`.* TO '${DB_USER}'@'%';
  GRANT ALL PRIVILEGES ON \`${UPGRADE_DB}\`.* TO '${DB_USER}'@'%';
  GRANT ALL PRIVILEGES ON \`${FORMAL_UPGRADE_DB}\`.* TO '${DB_USER}'@'%';
"

DB_PORT="$(
  docker port "${CONTAINER}" 3306/tcp \
    | sed -nE 's#.*:([0-9]+)$#\1#p' \
    | head -1
)"
JDBC_SUFFIX='?useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=UTC&characterEncoding=utf8'
export BIM_WORKER_V92_FRESH_URL="jdbc:mysql://127.0.0.1:${DB_PORT}/${FRESH_DB}${JDBC_SUFFIX}"
export BIM_WORKER_V92_UPGRADE_URL="jdbc:mysql://127.0.0.1:${DB_PORT}/${UPGRADE_DB}${JDBC_SUFFIX}"
export BIM_WORKER_V92_FORMAL_UPGRADE_URL="jdbc:mysql://127.0.0.1:${DB_PORT}/${FORMAL_UPGRADE_DB}${JDBC_SUFFIX}"
export BIM_WORKER_V92_TEST_USERNAME="${DB_USER}"
export BIM_WORKER_V92_TEST_PASSWORD="${DB_PASSWORD}"

REPORT_APP="${BACKEND_DIR}/delivery-app/target/surefire-reports"
REPORT_ADAPTER="${BACKEND_DIR}/delivery-visualization-adapter/target/surefire-reports"
rm -f \
  "${REPORT_APP}/TEST-com.zhuoyu.delivery.app.BimWorkerRemoteGatewayV92MigrationContractTest.xml" \
  "${REPORT_APP}/TEST-com.zhuoyu.delivery.app.BimWorkerRemoteGatewayV92MysqlIntegrationTest.xml" \
  "${REPORT_ADAPTER}/TEST-com.zhuoyu.delivery.visualization.bimlw.transfer.persistence.JdbcBimWorkerRequestReplayAdapterTest.xml" \
  "${REPORT_ADAPTER}/TEST-com.zhuoyu.delivery.visualization.bimlw.transfer.persistence.JdbcBimWorkerNodeCertificateRepositoryTest.xml"

"${BACKEND_DIR}/mvnw" -f "${BACKEND_DIR}/pom.xml" \
  -pl delivery-app -am \
  -Dtest=BimWorkerRemoteGatewayV92MigrationContractTest,BimWorkerRemoteGatewayV92MysqlIntegrationTest,JdbcBimWorkerRequestReplayAdapterTest,JdbcBimWorkerNodeCertificateRepositoryTest \
  -Dsurefire.failIfNoSpecifiedTests=false clean test

REPORT_APP="${REPORT_APP}" REPORT_ADAPTER="${REPORT_ADAPTER}" python3 - <<'PY'
import os
import pathlib
import xml.etree.ElementTree as ET

expected = {
    pathlib.Path(os.environ["REPORT_APP"])
    / "TEST-com.zhuoyu.delivery.app.BimWorkerRemoteGatewayV92MigrationContractTest.xml": 1,
    pathlib.Path(os.environ["REPORT_APP"])
    / "TEST-com.zhuoyu.delivery.app.BimWorkerRemoteGatewayV92MysqlIntegrationTest.xml": 3,
    pathlib.Path(os.environ["REPORT_ADAPTER"])
    / "TEST-com.zhuoyu.delivery.visualization.bimlw.transfer.persistence.JdbcBimWorkerRequestReplayAdapterTest.xml": 1,
    pathlib.Path(os.environ["REPORT_ADAPTER"])
    / "TEST-com.zhuoyu.delivery.visualization.bimlw.transfer.persistence.JdbcBimWorkerNodeCertificateRepositoryTest.xml": 2,
}
for report, expected_tests in expected.items():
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

EXPECTED_MIGRATION_COUNT="$(
  find "${BACKEND_DIR}/delivery-app/src/main/resources/db/migration" \
    -maxdepth 1 -type f -name 'V*.sql' \
    | sed -nE 's#^.*/V([0-9]+)__.*#\1#p' \
    | awk '$1 <= 92 { count++ } END { print count + 0 }'
)"
for database in "${FRESH_DB}" "${UPGRADE_DB}" "${FORMAL_UPGRADE_DB}"; do
  history="$(mysql_candidate "${database}" \
    "SELECT CONCAT(MAX(CAST(version AS UNSIGNED)), ':', SUM(success = 1), ':', SUM(success = 0)) FROM flyway_schema_history WHERE version IS NOT NULL;")"
  if [[ "${history}" != "92:${EXPECTED_MIGRATION_COUNT}:0" ]]; then
    printf '%s migration history mismatch: %s\n' "${database}" "${history}" >&2
    exit 1
  fi
  table_count="$(mysql_candidate "${database}" \
    "SELECT COUNT(*) FROM information_schema.tables WHERE table_schema = DATABASE() AND table_name LIKE 'visualization_bim_worker_%';")"
  if [[ "${table_count}" != '16' ]]; then
    printf '%s remote-worker table count mismatch: %s\n' \
      "${database}" "${table_count}" >&2
    exit 1
  fi
done

printf 'BIM remote-worker V92 gate passed: tests=7, tables=16, fresh=V1->V92, formal-upgrade=V90->V92, upgrade=V91->V92, file-delivery-preserved, replay=single-winner, drain=durable, cancel-ack=idempotent, recovery=descriptor-complete, upload=restart-safe, publication=reconciled, terminal-cleanup=independent, cleanup=one-time-and-idempotent\n'
