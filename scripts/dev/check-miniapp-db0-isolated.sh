#!/usr/bin/env bash
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
DB_CONTAINER="${DB_CONTAINER:-delivery-mysql-miniapp-dev-20260721}"
FORMAL_DB_CONTAINER="${FORMAL_DB_CONTAINER:-delivery-mysql}"
FORMAL_DB="${FORMAL_DB:-delivery_platform}"
CANDIDATE_PORT="${CANDIDATE_PORT:-18184}"
APP_JAR="${ROOT_DIR}/backend/delivery-app/target/delivery-app-1.0.0-SNAPSHOT.jar"

PASS=0
FAIL=0
CANDIDATE_PID=""
FRESH_DB=""
UPGRADE_DB=""
DB_USER=""
DB_PASSWORD=""
TMP_DIR=""
FORMAL_PID=""
FORMAL_JAR=""
FORMAL_JAR_SHA=""
FORMAL_DB_FINGERPRINT=""
FORMAL_MINIO_CONFIG_FINGERPRINT=""

pass() {
  PASS=$((PASS + 1))
  printf '  [PASS] %s\n' "$1"
}

fail() {
  FAIL=$((FAIL + 1))
  printf '  [FAIL] %s\n' "$1" >&2
}

container_password() {
  docker inspect -f '{{range .Config.Env}}{{println .}}{{end}}' "$1" \
    | sed -n 's/^MYSQL_ROOT_PASSWORD=//p' | head -1
}

DB_ROOT_PASSWORD="$(container_password "${DB_CONTAINER}")"
FORMAL_DB_ROOT_PASSWORD="$(container_password "${FORMAL_DB_CONTAINER}")"

mysql_server_exec() {
  docker exec -e MYSQL_PWD="${DB_ROOT_PASSWORD}" "${DB_CONTAINER}" \
    mysql --default-character-set=utf8mb4 -uroot -N -B -e "$1"
}

mysql_exec() {
  local database="$1"
  local sql="$2"
  docker exec -e MYSQL_PWD="${DB_ROOT_PASSWORD}" "${DB_CONTAINER}" \
    mysql --default-character-set=utf8mb4 -uroot -N -B "${database}" -e "${sql}"
}

formal_mysql_exec() {
  local sql="$1"
  docker exec -e MYSQL_PWD="${FORMAL_DB_ROOT_PASSWORD}" "${FORMAL_DB_CONTAINER}" \
    mysql --default-character-set=utf8mb4 -uroot -N -B "${FORMAL_DB}" -e "${sql}"
}

listener_pid() {
  lsof -nP -tiTCP:"$1" -sTCP:LISTEN 2>/dev/null | head -1 || true
}

process_jar() {
  PID_VALUE="$1" python3 - <<'PY'
import os
import shlex
import subprocess

command = subprocess.check_output(
    ["ps", "-p", os.environ["PID_VALUE"], "-o", "command="],
    text=True,
).strip()
parts = shlex.split(command)
try:
    print(parts[parts.index("-jar") + 1])
except (ValueError, IndexError):
    pass
PY
}

formal_database_fingerprint() {
  {
    formal_mysql_exec "SELECT CONCAT('flyway|', COUNT(*), '|', MAX(CAST(version AS UNSIGNED)), '|', SHA2(GROUP_CONCAT(CONCAT_WS(':', installed_rank, version, script, checksum, success) ORDER BY installed_rank SEPARATOR '||'), 256)) FROM flyway_schema_history WHERE version IS NOT NULL;"
    formal_mysql_exec "SELECT CONCAT('projects|', COUNT(*)) FROM core_projects;"
    formal_mysql_exec "SELECT CONCAT('users|', COUNT(*)) FROM core_users;"
    formal_mysql_exec "SELECT CONCAT('files|', COUNT(*)) FROM data_file_resources;"
    formal_mysql_exec "SELECT CONCAT('objects|', COUNT(*)) FROM data_storage_objects;"
    formal_mysql_exec "SELECT CONCAT('versions|', COUNT(*)) FROM data_file_object_versions;"
    formal_mysql_exec "SELECT CONCAT('audit|', COUNT(*), '|', COALESCE(MAX(id), 0)) FROM core_audit_logs;"
  } | shasum -a 256 | awk '{print $1}'
}

formal_minio_config_fingerprint() {
  shasum -a 256 \
    "${HOME}/.zhuoyu-delivery/application-nas-minio.properties" \
    "${HOME}/.zhuoyu-delivery/nas-minio.env" \
    | shasum -a 256 | awk '{print $1}'
}

stop_candidate() {
  if [[ -n "${CANDIDATE_PID}" ]] && kill -0 "${CANDIDATE_PID}" >/dev/null 2>&1; then
    kill "${CANDIDATE_PID}" >/dev/null 2>&1 || true
    for _ in {1..40}; do
      kill -0 "${CANDIDATE_PID}" >/dev/null 2>&1 || return 0
      sleep 0.25
    done
    kill -9 "${CANDIDATE_PID}" >/dev/null 2>&1 || true
  fi
}

cleanup() {
  local exit_code=$?
  trap - EXIT INT TERM
  stop_candidate
  if [[ -n "${FRESH_DB}" && -n "${UPGRADE_DB}" && -n "${DB_USER}" ]]; then
    mysql_server_exec "
      DROP DATABASE IF EXISTS \`${FRESH_DB}\`;
      DROP DATABASE IF EXISTS \`${UPGRADE_DB}\`;
      DROP USER IF EXISTS '${DB_USER}'@'%';
    " >/dev/null 2>&1 || true
  fi
  [[ -z "${TMP_DIR}" || ! -d "${TMP_DIR}" ]] || rm -rf "${TMP_DIR}"

  local current_pid current_jar current_sha current_db current_minio
  current_pid="$(listener_pid 8080)"
  current_jar="$(process_jar "${current_pid}" 2>/dev/null || true)"
  current_sha=""
  [[ -z "${current_jar}" || ! -f "${current_jar}" ]] \
    || current_sha="$(shasum -a 256 "${current_jar}" | awk '{print $1}')"
  current_db="$(formal_database_fingerprint)"
  current_minio="$(formal_minio_config_fingerprint)"

  if [[ "${exit_code}" -ne 0 && "${FAIL}" -eq 0 ]]; then
    fail "DB-0 候选验收命令异常退出"
  fi
  if [[ "${current_pid}" == "${FORMAL_PID}" \
    && "${current_jar}" == "${FORMAL_JAR}" \
    && "${current_sha}" == "${FORMAL_JAR_SHA}" ]]; then
    pass "正式 8080 PID、JAR 与 SHA-256 未变化"
  else
    fail "正式 8080 运行指纹发生变化"
    exit_code=1
  fi
  if [[ "${current_db}" == "${FORMAL_DB_FINGERPRINT}" ]]; then
    pass "正式数据库 Flyway、业务计数及审计指纹未变化"
  else
    fail "正式数据库指纹发生变化"
    exit_code=1
  fi
  if [[ "${current_minio}" == "${FORMAL_MINIO_CONFIG_FINGERPRINT}" ]]; then
    pass "正式 MinIO 配置文件指纹未变化"
  else
    fail "正式 MinIO 配置文件指纹发生变化"
    exit_code=1
  fi
  if [[ -z "$(listener_pid "${CANDIDATE_PORT}")" \
    && "$(mysql_server_exec "SELECT COUNT(*) FROM information_schema.schemata WHERE schema_name IN ('${FRESH_DB}', '${UPGRADE_DB}');")" == "0" \
    && "$(mysql_server_exec "SELECT COUNT(*) FROM mysql.user WHERE user='${DB_USER}';")" == "0" ]]; then
    pass "18184、隔离数据库和受限账号已清理"
  else
    fail "DB-0 候选资源清理不完整"
    exit_code=1
  fi

  printf '\nMINIAPP DB-0 isolated result: PASS=%s FAIL=%s\n' "${PASS}" "${FAIL}"
  exit "${exit_code}"
}
trap cleanup EXIT INT TERM

printf 'MINIAPP DB-0 isolated MySQL 8.4 and 18184 gate\n'
cd "${ROOT_DIR}"

if [[ -z "${DB_ROOT_PASSWORD}" || -z "${FORMAL_DB_ROOT_PASSWORD}" ]]; then
  fail "无法读取隔离或正式 MySQL 容器凭据"
  exit 1
fi
if [[ "$(docker inspect -f '{{.State.Running}}' "${DB_CONTAINER}")" == "true" \
  && "$(docker exec -e MYSQL_PWD="${DB_ROOT_PASSWORD}" "${DB_CONTAINER}" mysql -uroot -N -B -e 'SELECT VERSION();')" == 8.4.* ]]; then
  pass "隔离 MySQL 8.4 容器可用"
else
  fail "隔离 MySQL 8.4 容器不可用"
  exit 1
fi
if [[ -n "$(listener_pid "${CANDIDATE_PORT}")" ]]; then
  fail "候选端口 ${CANDIDATE_PORT} 已被占用"
  exit 1
fi

FORMAL_PID="$(listener_pid 8080)"
FORMAL_JAR="$(process_jar "${FORMAL_PID}" 2>/dev/null || true)"
if [[ -z "${FORMAL_PID}" || -z "${FORMAL_JAR}" || ! -f "${FORMAL_JAR}" ]]; then
  fail "无法取得正式 8080 指纹"
  exit 1
fi
FORMAL_JAR_SHA="$(shasum -a 256 "${FORMAL_JAR}" | awk '{print $1}')"
FORMAL_DB_FINGERPRINT="$(formal_database_fingerprint)"
FORMAL_MINIO_CONFIG_FINGERPRINT="$(formal_minio_config_fingerprint)"
if curl -fsS --connect-timeout 2 --max-time 10 \
  http://127.0.0.1:8080/actuator/health | grep -q '"status":"UP"'; then
  pass "正式 8080 健康且只读指纹已记录"
else
  fail "正式 8080 不健康"
  exit 1
fi

MINIAPP_BASE_REF="375a5651ab1d1ed5b0994f042931768170ba7811" \
  bash scripts/dev/check-miniapp-migrations.sh
pass "唯一 V59 静态迁移门禁通过"

RUN_ID="$(date +%Y%m%d%H%M%S)_$$"
FRESH_DB="delivery_db0_fresh_${RUN_ID}"
UPGRADE_DB="delivery_db0_upgrade_${RUN_ID}"
DB_USER="db0_$(date +%H%M%S)_$$"
DB_PASSWORD="$(openssl rand -hex 24)"
TMP_DIR="$(mktemp -d /tmp/miniapp-db0.XXXXXX)"
chmod 700 "${TMP_DIR}"

mysql_server_exec "
  CREATE DATABASE \`${FRESH_DB}\` CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci;
  CREATE DATABASE \`${UPGRADE_DB}\` CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci;
  CREATE USER '${DB_USER}'@'%' IDENTIFIED BY '${DB_PASSWORD}';
  GRANT ALL PRIVILEGES ON \`${FRESH_DB}\`.* TO '${DB_USER}'@'%';
  GRANT ALL PRIVILEGES ON \`${UPGRADE_DB}\`.* TO '${DB_USER}'@'%';
" >/dev/null
if docker exec -e MYSQL_PWD="${DB_PASSWORD}" "${DB_CONTAINER}" \
  mysql -u"${DB_USER}" -N -B "${FORMAL_DB}" -e 'SELECT 1;' >/dev/null 2>&1; then
  fail "隔离账号可访问正式数据库"
  exit 1
else
  pass "隔离账号只能访问两个 DB-0 候选库"
fi

DB_PORT="$(
  docker port "${DB_CONTAINER}" 3306/tcp \
    | sed -nE 's#.*:([0-9]+)$#\1#p' | head -1
)"
JDBC_SUFFIX="?useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=UTC&characterEncoding=utf8"
export MINIAPP_DB0_FRESH_URL="jdbc:mysql://127.0.0.1:${DB_PORT}/${FRESH_DB}${JDBC_SUFFIX}"
export MINIAPP_DB0_UPGRADE_URL="jdbc:mysql://127.0.0.1:${DB_PORT}/${UPGRADE_DB}${JDBC_SUFFIX}"
export MINIAPP_DB0_TEST_USERNAME="${DB_USER}"
export MINIAPP_DB0_TEST_PASSWORD="${DB_PASSWORD}"

TEST_REPORT_DIR="${ROOT_DIR}/backend/delivery-app/target/surefire-reports"
rm -f \
  "${TEST_REPORT_DIR}/TEST-com.zhuoyu.delivery.app.MobileUploadV53MysqlIntegrationTest.xml" \
  "${TEST_REPORT_DIR}/TEST-com.zhuoyu.delivery.app.MiniappMinimumLaunchMigrationMysqlIntegrationTest.xml" \
  "${TEST_REPORT_DIR}/TEST-com.zhuoyu.delivery.PlatformContractOpenApiConfigurationTest.xml"

./backend/mvnw -f backend/pom.xml -pl delivery-app -am \
  -Dtest=MobileUploadV53MysqlIntegrationTest,MiniappMinimumLaunchMigrationMysqlIntegrationTest,PlatformContractOpenApiConfigurationTest \
  -Dsurefire.failIfNoSpecifiedTests=false test

REPORT_DIR="${TEST_REPORT_DIR}" python3 - <<'PY'
import os
import pathlib
import sys
import xml.etree.ElementTree as ET

report_dir = pathlib.Path(os.environ["REPORT_DIR"])
expected = {
    "com.zhuoyu.delivery.app.MobileUploadV53MysqlIntegrationTest": 1,
    "com.zhuoyu.delivery.app.MiniappMinimumLaunchMigrationMysqlIntegrationTest": 3,
    "com.zhuoyu.delivery.PlatformContractOpenApiConfigurationTest": 6,
}
for class_name, expected_tests in expected.items():
    report = report_dir / f"TEST-{class_name}.xml"
    if not report.is_file():
        print(f"missing surefire report: {report}", file=sys.stderr)
        sys.exit(1)
    suite = ET.parse(report).getroot()
    counts = {
        key: int(suite.attrib.get(key, "0"))
        for key in ("tests", "failures", "errors", "skipped")
    }
    if counts != {
        "tests": expected_tests,
        "failures": 0,
        "errors": 0,
        "skipped": 0,
    }:
        print(f"unexpected surefire result for {class_name}: {counts}", file=sys.stderr)
        sys.exit(1)
PY
pass "指定 DB-0 测试均真实执行且 fresh/upgrade 无跳过"

if [[ "$(mysql_exec "${FRESH_DB}" "SELECT COUNT(*) FROM information_schema.tables WHERE table_schema = DATABASE() AND table_name = 'flyway_schema_history';")" == "1" \
  && "$(mysql_exec "${UPGRADE_DB}" "SELECT COUNT(*) FROM information_schema.tables WHERE table_schema = DATABASE() AND table_name = 'flyway_schema_history';")" == "1" \
  && "$(mysql_exec "${FRESH_DB}" "SELECT CONCAT(COUNT(*), ':', MAX(CAST(version AS UNSIGNED)), ':', SUM(success=0)) FROM flyway_schema_history WHERE version IS NOT NULL;")" == "59:59:0" \
  && "$(mysql_exec "${UPGRADE_DB}" "SELECT CONCAT(COUNT(*), ':', MAX(CAST(version AS UNSIGNED)), ':', SUM(success=0)) FROM flyway_schema_history WHERE version IS NOT NULL;")" == "59:59:0" ]]; then
  pass "两个隔离库均完整迁移至 V59"
else
  fail "隔离库 Flyway 状态异常"
  exit 1
fi

./backend/mvnw -f backend/pom.xml -pl delivery-app -am -DskipTests package
if [[ -f "${APP_JAR}" ]] \
  && [[ "$(
    unzip -Z1 "${APP_JAR}" \
      'BOOT-INF/classes/db/migration/V59__miniapp_minimum_launch_hardening.sql'
  )" == 'BOOT-INF/classes/db/migration/V59__miniapp_minimum_launch_hardening.sql' ]]; then
  pass "统一候选 JAR 包含唯一 V59"
else
  fail "统一候选 JAR 缺少 V59"
  exit 1
fi

CONFIG_FILE="${TMP_DIR}/candidate.properties"
LOG_FILE="${TMP_DIR}/candidate.log"
cat >"${CONFIG_FILE}" <<EOF
server.port=${CANDIDATE_PORT}
spring.datasource.url=${MINIAPP_DB0_FRESH_URL}
spring.datasource.username=${DB_USER}
spring.datasource.password=${DB_PASSWORD}
spring.flyway.enabled=true
spring.flyway.clean-disabled=true
spring.flyway.validate-on-migrate=true
spring.task.scheduling.enabled=false
delivery.asset.nas-scan-patrol.enabled=false
delivery.notification.data-steward.enabled=false
delivery.visualization.blender.enabled=false
bim.blender.enabled=false
delivery.remote-download.enabled=false
delivery.feishu.bitable.enabled=false
delivery.collaboration.public-base-url=http://127.0.0.1:${CANDIDATE_PORT}
delivery.collaboration.viewer-cookie-secure=false
EOF
chmod 600 "${CONFIG_FILE}"

java -Djava.io.tmpdir="${TMP_DIR}" -jar "${APP_JAR}" \
  --spring.config.additional-location="file:${CONFIG_FILE}" \
  >"${LOG_FILE}" 2>&1 &
CANDIDATE_PID=$!

HEALTHY=false
for _ in {1..120}; do
  if curl -fsS --connect-timeout 1 --max-time 3 \
    "http://127.0.0.1:${CANDIDATE_PORT}/actuator/health" 2>/dev/null \
    | grep -q '"status":"UP"'; then
    HEALTHY=true
    break
  fi
  kill -0 "${CANDIDATE_PID}" >/dev/null 2>&1 || break
  sleep 0.5
done
if [[ "${HEALTHY}" == "true" \
  && "$(listener_pid "${CANDIDATE_PORT}")" == "${CANDIDATE_PID}" ]]; then
  pass "统一 JAR 在 18184 + 隔离 V59 数据库健康启动"
else
  fail "统一 JAR 候选启动失败"
  tail -80 "${LOG_FILE}" >&2 || true
  exit 1
fi

if [[ "$(formal_database_fingerprint)" == "${FORMAL_DB_FINGERPRINT}" ]]; then
  pass "候选验证期间正式数据库始终未变化"
else
  fail "候选验证期间正式数据库发生变化"
  exit 1
fi

if [[ "${FAIL}" -ne 0 ]]; then
  exit 1
fi
