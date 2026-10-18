#!/usr/bin/env bash
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
BACKEND_DIR="${ROOT_DIR}/backend"
RUN_ID="$(date +%Y%m%d%H%M%S)_$$_${RANDOM}"
CONTAINER="delivery-bim-lw-v83-mysql-${RUN_ID}"
FRESH_DB="bim_lw_v83_fresh_${RUN_ID}"
UPGRADE_DB="bim_lw_v83_upgrade_${RUN_ID}"
CLAIM_DB="bim_lw_v83_claim_${RUN_ID}"
RETRY_DB="bim_lw_v83_retry_${RUN_ID}"
DB_USER="bim_lw_v83_$$_${RANDOM}"
ROOT_PASSWORD="$(openssl rand -hex 24)"
DB_PASSWORD="$(openssl rand -hex 24)"
RUNTIME_DIR="$(mktemp -d /tmp/bim-lw-v83-admission.XXXXXX)"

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

printf 'BIM-LW V83 rollout admission isolated gate\n'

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
  CREATE DATABASE \`${CLAIM_DB}\`
    CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci;
  CREATE DATABASE \`${RETRY_DB}\`
    CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci;
  CREATE USER '${DB_USER}'@'%' IDENTIFIED BY '${DB_PASSWORD}';
  GRANT ALL PRIVILEGES ON \`${FRESH_DB}\`.* TO '${DB_USER}'@'%';
  GRANT ALL PRIVILEGES ON \`${UPGRADE_DB}\`.* TO '${DB_USER}'@'%';
  GRANT ALL PRIVILEGES ON \`${CLAIM_DB}\`.* TO '${DB_USER}'@'%';
  GRANT ALL PRIVILEGES ON \`${RETRY_DB}\`.* TO '${DB_USER}'@'%';
"

DB_PORT="$(
  docker port "${CONTAINER}" 3306/tcp \
    | sed -nE 's#.*:([0-9]+)$#\1#p' \
    | head -1
)"
JDBC_SUFFIX='?useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=UTC&characterEncoding=utf8'
export BIM_LW_V83_FRESH_URL="jdbc:mysql://127.0.0.1:${DB_PORT}/${FRESH_DB}${JDBC_SUFFIX}"
export BIM_LW_V83_UPGRADE_URL="jdbc:mysql://127.0.0.1:${DB_PORT}/${UPGRADE_DB}${JDBC_SUFFIX}"
export BIM_LW_V2_CLAIM_URL="jdbc:mysql://127.0.0.1:${DB_PORT}/${CLAIM_DB}${JDBC_SUFFIX}"
export BIM_LW_V2_RETRY_URL="jdbc:mysql://127.0.0.1:${DB_PORT}/${RETRY_DB}${JDBC_SUFFIX}"
export BIM_LW_V83_TEST_USERNAME="${DB_USER}"
export BIM_LW_V83_TEST_PASSWORD="${DB_PASSWORD}"
export BIM_LW_V2_TEST_USERNAME="${DB_USER}"
export BIM_LW_V2_TEST_PASSWORD="${DB_PASSWORD}"

REPORT_APP="${BACKEND_DIR}/delivery-app/target/surefire-reports"
EXPECTED_V84_MIGRATION_COUNT="$(
  find "${BACKEND_DIR}/delivery-app/src/main/resources/db/migration" \
    -maxdepth 1 -type f -name 'V*.sql' \
    | sed -nE 's#^.*/V([0-9]+)__.*#\1#p' \
    | awk '$1 <= 84 { count++ } END { print count + 0 }'
)"
REPOSITORY_MIGRATION_VERSION="$(
  find "${BACKEND_DIR}/delivery-app/src/main/resources/db/migration" \
    -maxdepth 1 -type f -name 'V*.sql' \
    | sed -nE 's#^.*/V([0-9]+)__.*#\1#p' \
    | sort -n | tail -1
)"
EXPECTED_V83_MIGRATION_COUNT="$(
  find "${BACKEND_DIR}/delivery-app/src/main/resources/db/migration" \
    -maxdepth 1 -type f -name 'V*.sql' \
    | sed -nE 's#^.*/V([0-9]+)__.*#\1#p' \
    | awk '$1 <= 83 { count++ } END { print count + 0 }'
)"
rm -f \
  "${REPORT_APP}/TEST-com.zhuoyu.delivery.app.BimLwV2V83RolloutAdmissionMigrationContractTest.xml" \
  "${REPORT_APP}/TEST-com.zhuoyu.delivery.app.BimLwV2V83RolloutAdmissionMysqlIntegrationTest.xml" \
  "${REPORT_APP}/TEST-com.zhuoyu.delivery.app.BimLwV2PersistenceMysqlIntegrationTest.xml"

"${BACKEND_DIR}/mvnw" -f "${BACKEND_DIR}/pom.xml" \
  -pl delivery-app -am \
  -Dtest='BimLwV2V83RolloutAdmissionMigrationContractTest,BimLwV2V83RolloutAdmissionMysqlIntegrationTest,BimLwV2PersistenceMysqlIntegrationTest#v83ClaimsOnePendingJobOnceAndRejectsStaleLifecycleTargets+v83PauseAndResumeInvalidatesAPreviouslySelectedAdmissionFence+v83RequeuesOneDueRetryAcrossTwoCoordinatorsAndHonorsRolloutPause+v84CanonicalFenceBlocksPhysicalVersionReplacementAndLaterClaimRejectsDrift' \
  -Dsurefire.failIfNoSpecifiedTests=false test

REPORT_APP="${REPORT_APP}" python3 - <<'PY'
import os
import pathlib
import xml.etree.ElementTree as ET

expected = {
    "BimLwV2V83RolloutAdmissionMigrationContractTest": 1,
    "BimLwV2V83RolloutAdmissionMysqlIntegrationTest": 2,
    "BimLwV2PersistenceMysqlIntegrationTest": 4,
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

for database in "${FRESH_DB}" "${UPGRADE_DB}"; do
  history="$(mysql_candidate "${database}" \
    "SELECT CONCAT(MAX(CAST(version AS UNSIGNED)), ':', SUM(success = 1), ':', SUM(success = 0)) FROM flyway_schema_history WHERE version IS NOT NULL;")"
  if [[ "${history}" != "83:${EXPECTED_V83_MIGRATION_COUNT}:0" ]]; then
    printf '%s migration history mismatch: %s\n' "${database}" "${history}" >&2
    exit 1
  fi
done
for database in "${CLAIM_DB}" "${RETRY_DB}"; do
  history="$(mysql_candidate "${database}" \
    "SELECT CONCAT(MAX(CAST(version AS UNSIGNED)), ':', SUM(success = 1), ':', SUM(success = 0)) FROM flyway_schema_history WHERE version IS NOT NULL;")"
  if [[ "${history}" != "84:${EXPECTED_V84_MIGRATION_COUNT}:0" ]]; then
    printf '%s BIM-runtime migration history mismatch: %s\n' \
      "${database}" "${history}" >&2
    exit 1
  fi
done

fresh_checksum="$(mysql_candidate "${FRESH_DB}" \
  "SELECT checksum FROM flyway_schema_history WHERE version = '83' AND success = 1;")"
for database in "${UPGRADE_DB}" "${CLAIM_DB}" "${RETRY_DB}"; do
  candidate_checksum="$(mysql_candidate "${database}" \
    "SELECT checksum FROM flyway_schema_history WHERE version = '83' AND success = 1;")"
  if [[ "${candidate_checksum}" != "${fresh_checksum}" ]]; then
    printf '%s V83 checksum mismatch\n' "${database}" >&2
    exit 1
  fi
done

printf 'BIM-LW rollout gate passed: tests=7, history=V1/V81->V83, current-runtime=V84, repository-head=V%s, two-worker=single-winner, stale-fence=blocked, physical-drift=blocked, retry-admission=fail-closed\n' \
  "${REPOSITORY_MIGRATION_VERSION}"
