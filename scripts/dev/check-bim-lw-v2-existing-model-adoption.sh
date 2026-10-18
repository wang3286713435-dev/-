#!/usr/bin/env bash
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
BACKEND_DIR="${ROOT_DIR}/backend"
RUN_ID="$(date +%Y%m%d%H%M%S)_$$_${RANDOM}"
CONTAINER="zhuoyu-bim-adoption-mysql-${RUN_ID}"
DATABASE="bim_adoption_${RUN_ID}"
DB_USER="bim_adoption_$$_${RANDOM}"
ROOT_PASSWORD="$(openssl rand -hex 24)"
DB_PASSWORD="$(openssl rand -hex 24)"
RUNTIME_DIR="$(mktemp -d /tmp/zhuoyu-bim-adoption.XXXXXX)"

cleanup() {
  local exit_code=$?
  trap - EXIT INT TERM
  docker stop "${CONTAINER}" >/dev/null 2>&1 || true
  if [[ -f "${RUNTIME_DIR}/container-id" ]]; then
    unlink "${RUNTIME_DIR}/container-id"
  fi
  rmdir "${RUNTIME_DIR}" >/dev/null 2>&1 || true
  exit "${exit_code}"
}
trap cleanup EXIT INT TERM

mysql_root() {
  docker exec -e MYSQL_PWD="${ROOT_PASSWORD}" "${CONTAINER}" \
    mysql --default-character-set=utf8mb4 -uroot -N -B -e "$1"
}

docker run -d --rm \
  --label zhuoyu.test-scope=bim-existing-model-adoption \
  --name "${CONTAINER}" \
  -p 127.0.0.1::3306 \
  -e MYSQL_ROOT_PASSWORD="${ROOT_PASSWORD}" \
  mysql:8.4 >"${RUNTIME_DIR}/container-id"

ready=false
for _ in {1..240}; do
  if mysql_root 'SELECT 1;' >/dev/null 2>&1; then
    ready=true
    break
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
  CREATE DATABASE \`${DATABASE}\`
    CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci;
  CREATE USER '${DB_USER}'@'%' IDENTIFIED BY '${DB_PASSWORD}';
  GRANT ALL PRIVILEGES ON \`${DATABASE}\`.* TO '${DB_USER}'@'%';
" >/dev/null

DB_PORT="$(
  docker port "${CONTAINER}" 3306/tcp \
    | sed -nE 's#.*:([0-9]+)$#\1#p' \
    | head -1
)"
JDBC_URL="jdbc:mysql://127.0.0.1:${DB_PORT}/${DATABASE}?useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=UTC&characterEncoding=utf8"

export BIM_WORKER_V92_FRESH_URL="${JDBC_URL}"
export BIM_WORKER_V92_TEST_USERNAME="${DB_USER}"
export BIM_WORKER_V92_TEST_PASSWORD="${DB_PASSWORD}"
"${BACKEND_DIR}/mvnw" -f "${BACKEND_DIR}/pom.xml" \
  -pl delivery-app -am \
  -Dtest='BimWorkerRemoteGatewayV92MysqlIntegrationTest#freshV1ToV92CreatesOnlyTransportAndRecoveryLedgers' \
  -Dsurefire.failIfNoSpecifiedTests=false test

export BIM_LW_ADOPTION_MYSQL_URL="${JDBC_URL}"
export BIM_LW_ADOPTION_MYSQL_USER="${DB_USER}"
export BIM_LW_ADOPTION_MYSQL_PASSWORD="${DB_PASSWORD}"
"${BACKEND_DIR}/mvnw" -f "${BACKEND_DIR}/pom.xml" \
  -pl delivery-app -am \
  -Dtest=BimLwV2ExistingModelAdoptionMysqlIntegrationTest \
  -Dsurefire.failIfNoSpecifiedTests=false test

REPORT="${BACKEND_DIR}/delivery-app/target/surefire-reports/TEST-com.zhuoyu.delivery.app.BimLwV2ExistingModelAdoptionMysqlIntegrationTest.xml"
python3 - "${REPORT}" <<'PY'
import pathlib
import sys
import xml.etree.ElementTree as ET

report = pathlib.Path(sys.argv[1])
if not report.is_file():
    raise SystemExit(f"missing surefire report: {report}")
suite = ET.parse(report).getroot()
actual = {key: int(suite.attrib.get(key, "0")) for key in ("tests", "failures", "errors", "skipped")}
expected = {"tests": 1, "failures": 0, "errors": 0, "skipped": 0}
if actual != expected:
    raise SystemExit(f"unexpected MySQL integration result: {actual}")
PY

printf 'BIM_LW_ADOPTION_MYSQL_GATE_PASS tests=1 revisions=1 models=1 jobs=1 attempts=0\n'
