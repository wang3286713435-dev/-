#!/usr/bin/env bash
# HO-1: verify the unified JAR against a disposable empty database on 18184.
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "$0")/../.." && pwd)"
APP_JAR="${APP_JAR:-${ROOT_DIR}/backend/delivery-app/target/delivery-app-1.0.0-SNAPSHOT.jar}"
CANDIDATE_PORT="${CANDIDATE_PORT:-18184}"
DB_CONTAINER="${DB_CONTAINER:-delivery-mysql}"
DB_ROOT_USER="${DB_ROOT_USER:-root}"
DB_ROOT_PASSWORD="${DB_ROOT_PASSWORD:-root123}"
FORMAL_DB="${FORMAL_DB:-delivery_platform}"
EXPECTED_BRANCH="${EXPECTED_BRANCH:-codex/ho1-unified-candidate}"
EXPECTED_BASE="${EXPECTED_BASE:-1f867f9}"
EXPECTED_FLYWAY_VERSION="${EXPECTED_FLYWAY_VERSION:-51}"

PASS=0
FAIL=0
CANDIDATE_PID=""
SCHEMA_NAME=""
DB_USER=""
DB_PASSWORD=""
TMP_DIR=""
FORMAL_PID=""
FORMAL_JAR=""
FORMAL_JAR_SHA=""
FORMAL_DB_FINGERPRINT=""

pass() {
  PASS=$((PASS + 1))
  printf '  [PASS] %s\n' "$1"
}

fail() {
  FAIL=$((FAIL + 1))
  printf '  [FAIL] %s\n' "$1" >&2
}

mysql_server_exec() {
  docker exec -e MYSQL_PWD="${DB_ROOT_PASSWORD}" "${DB_CONTAINER}" \
    mysql --default-character-set=utf8mb4 -u"${DB_ROOT_USER}" -N -B -e "$1"
}

mysql_exec() {
  local database="$1"
  local sql="$2"
  docker exec -e MYSQL_PWD="${DB_ROOT_PASSWORD}" "${DB_CONTAINER}" \
    mysql --default-character-set=utf8mb4 -u"${DB_ROOT_USER}" -N -B "${database}" -e "${sql}"
}

listener_pid() {
  lsof -nP -tiTCP:"$1" -sTCP:LISTEN 2>/dev/null | head -n 1 || true
}

process_jar() {
  PID_VALUE="$1" python3 - <<'PY'
import os
import shlex
import subprocess

command = subprocess.check_output(
    ["ps", "-p", os.environ["PID_VALUE"], "-o", "command="], text=True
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
    mysql_exec "${FORMAL_DB}" "SELECT CONCAT('flyway|', COUNT(1), '|', MAX(CAST(version AS UNSIGNED)), '|', SHA2(GROUP_CONCAT(CONCAT_WS(':', installed_rank, version, script, checksum, success) ORDER BY installed_rank SEPARATOR '||'), 256)) FROM flyway_schema_history WHERE version IS NOT NULL;"
    mysql_exec "${FORMAL_DB}" "SELECT CONCAT('projects|', COUNT(1)) FROM core_projects;"
    mysql_exec "${FORMAL_DB}" "SELECT CONCAT('users|', COUNT(1)) FROM core_users;"
    mysql_exec "${FORMAL_DB}" "SELECT CONCAT('files|', COUNT(1)) FROM data_file_resources;"
    mysql_exec "${FORMAL_DB}" "SELECT CONCAT('objects|', COUNT(1)) FROM data_storage_objects;"
    mysql_exec "${FORMAL_DB}" "SELECT CONCAT('collab_spaces|', COUNT(1)) FROM collab_project_spaces;"
    mysql_exec "${FORMAL_DB}" "SELECT CONCAT('reconciliation_batches|', COUNT(1)) FROM data_storage_reconciliation_batches;"
  } | shasum -a 256 | awk '{print $1}'
}

stop_candidate() {
  if [[ -z "${CANDIDATE_PID}" ]] || ! kill -0 "${CANDIDATE_PID}" >/dev/null 2>&1; then
    return 0
  fi
  kill "${CANDIDATE_PID}" >/dev/null 2>&1 || true
  for _ in {1..40}; do
    kill -0 "${CANDIDATE_PID}" >/dev/null 2>&1 || return 0
    sleep 0.25
  done
  kill -9 "${CANDIDATE_PID}" >/dev/null 2>&1 || true
}

cleanup() {
  local exit_code=$?
  trap - EXIT INT TERM
  stop_candidate
  if [[ -n "${SCHEMA_NAME}" && -n "${DB_USER}" ]]; then
    mysql_server_exec "DROP DATABASE IF EXISTS \`${SCHEMA_NAME}\`; DROP USER IF EXISTS '${DB_USER}'@'%';" >/dev/null 2>&1 || true
  fi
  if [[ -n "${TMP_DIR}" && -d "${TMP_DIR}" ]]; then
    rm -rf "${TMP_DIR}"
  fi

  local current_formal_pid current_formal_jar current_formal_sha current_db_fingerprint
  current_formal_pid="$(listener_pid 8080)"
  current_formal_jar="$(process_jar "${current_formal_pid}" 2>/dev/null || true)"
  current_formal_sha=""
  if [[ -n "${current_formal_jar}" && -f "${current_formal_jar}" ]]; then
    current_formal_sha="$(shasum -a 256 "${current_formal_jar}" | awk '{print $1}')"
  fi
  current_db_fingerprint="$(formal_database_fingerprint)"

  if [[ "${current_formal_pid}" == "${FORMAL_PID}" \
    && "${current_formal_jar}" == "${FORMAL_JAR}" \
    && "${current_formal_sha}" == "${FORMAL_JAR_SHA}" ]]; then
    pass "正式 8080 PID、JAR 与 SHA-256 未变化"
  else
    fail "正式 8080 运行指纹发生变化"
    exit_code=1
  fi
  if [[ "${current_db_fingerprint}" == "${FORMAL_DB_FINGERPRINT}" ]]; then
    pass "正式数据库 Flyway 与关键业务计数未变化"
  else
    fail "正式数据库指纹发生变化"
    exit_code=1
  fi
  if [[ -z "$(listener_pid "${CANDIDATE_PORT}")" ]] \
    && [[ "$(mysql_server_exec "SELECT COUNT(1) FROM information_schema.schemata WHERE schema_name='${SCHEMA_NAME}';")" == "0" ]] \
    && [[ "$(mysql_server_exec "SELECT COUNT(1) FROM mysql.user WHERE user='${DB_USER}';")" == "0" ]]; then
    pass "18184、临时空库与受限账号已清理"
  else
    fail "HO-1 临时资源清理不完整"
    exit_code=1
  fi

  printf '\nHO-1 empty-database result: PASS=%s FAIL=%s\n' "${PASS}" "${FAIL}"
  exit "${exit_code}"
}
trap cleanup EXIT INT TERM

printf 'HO-1 unified JAR empty-database migration check\n'
cd "${ROOT_DIR}"

if [[ "$(git branch --show-current)" == "${EXPECTED_BRANCH}" ]] \
  && git merge-base --is-ancestor "${EXPECTED_BASE}" HEAD; then
  pass "HO-1 分支与 main 基线正确"
else
  fail "HO-1 分支或 main 基线不正确"
  exit 1
fi

if [[ ! -f "${APP_JAR}" ]]; then
  fail "统一 JAR 不存在，请先完成 clean package"
  exit 1
fi
JAR_ENTRIES="$(unzip -Z1 "${APP_JAR}")"
if grep -Eq '^BOOT-INF/lib/delivery-collaboration-[^/]+\.jar$' <<<"${JAR_ENTRIES}" \
  && grep -Fxq 'BOOT-INF/classes/db/migration/V49__m3y2b_reconciliation_soft_retirement.sql' <<<"${JAR_ENTRIES}"; then
  pass "统一 JAR 同时包含协同模块和当前 V49 迁移"
else
  fail "统一 JAR 模块或迁移不完整"
  exit 1
fi

FORMAL_PID="$(listener_pid 8080)"
FORMAL_JAR="$(process_jar "${FORMAL_PID}" 2>/dev/null || true)"
if [[ -z "${FORMAL_PID}" || -z "${FORMAL_JAR}" || ! -f "${FORMAL_JAR}" ]]; then
  fail "无法取得正式 8080 运行指纹"
  exit 1
fi
FORMAL_JAR_SHA="$(shasum -a 256 "${FORMAL_JAR}" | awk '{print $1}')"
FORMAL_DB_FINGERPRINT="$(formal_database_fingerprint)"
if curl -fsS --connect-timeout 2 --max-time 10 http://127.0.0.1:8080/actuator/health | grep -q '"status":"UP"'; then
  pass "正式 8080 健康且只读指纹已记录"
else
  fail "正式 8080 不健康"
  exit 1
fi
if [[ -n "$(listener_pid "${CANDIDATE_PORT}")" ]]; then
  fail "18184 已被占用"
  exit 1
fi

RUN_ID="$(date +%Y%m%d%H%M%S)_$$"
SCHEMA_NAME="delivery_ho1_fresh_${RUN_ID}"
DB_USER="ho1_$(date +%H%M%S)_$$"
DB_PASSWORD="$(openssl rand -hex 24)"
TMP_DIR="$(mktemp -d /tmp/delivery-ho1-fresh.XXXXXX)"
chmod 700 "${TMP_DIR}"

mysql_server_exec "CREATE DATABASE \`${SCHEMA_NAME}\` CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci; CREATE USER '${DB_USER}'@'%' IDENTIFIED BY '${DB_PASSWORD}'; GRANT ALL PRIVILEGES ON \`${SCHEMA_NAME}\`.* TO '${DB_USER}'@'%';" >/dev/null
GRANTS="$(mysql_server_exec "SHOW GRANTS FOR '${DB_USER}'@'%';")"
if [[ "${GRANTS}" == *"\`${SCHEMA_NAME}\`.*"* && "${GRANTS}" != *"\`${FORMAL_DB}\`.*"* ]]; then
  pass "临时账号只获得空库权限"
else
  fail "临时账号权限越界"
  exit 1
fi
if docker exec -e MYSQL_PWD="${DB_PASSWORD}" "${DB_CONTAINER}" \
  mysql -u"${DB_USER}" -N -B "${FORMAL_DB}" -e 'SELECT 1;' >/dev/null 2>&1; then
  fail "临时账号可访问正式数据库"
  exit 1
else
  pass "临时账号不能访问正式数据库"
fi

CONFIG_FILE="${TMP_DIR}/candidate.properties"
LOG_FILE="${TMP_DIR}/candidate.log"
cat >"${CONFIG_FILE}" <<EOF
server.port=${CANDIDATE_PORT}
spring.datasource.url=jdbc:mysql://127.0.0.1:3306/${SCHEMA_NAME}?useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=UTC&characterEncoding=utf8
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
  if curl -fsS --connect-timeout 1 --max-time 3 "http://127.0.0.1:${CANDIDATE_PORT}/actuator/health" 2>/dev/null | grep -q '"status":"UP"'; then
    HEALTHY=true
    break
  fi
  if ! kill -0 "${CANDIDATE_PID}" >/dev/null 2>&1; then
    break
  fi
  sleep 0.5
done
if [[ "${HEALTHY}" == "true" && "$(listener_pid "${CANDIDATE_PORT}")" == "${CANDIDATE_PID}" ]]; then
  pass "统一 JAR 在 18184 使用临时空库健康启动"
else
  fail "统一 JAR 空库启动失败"
  tail -80 "${LOG_FILE}" >&2 || true
  exit 1
fi

FLYWAY_STATE="$(mysql_exec "${SCHEMA_NAME}" "SELECT CONCAT(COUNT(1), ':', MAX(CAST(version AS UNSIGNED)), ':', SUM(CASE WHEN success=0 THEN 1 ELSE 0 END)) FROM flyway_schema_history WHERE version IS NOT NULL;")"
if [[ "${FLYWAY_STATE}" == "${EXPECTED_FLYWAY_VERSION}:${EXPECTED_FLYWAY_VERSION}:0" ]]; then
  pass "临时空库完整迁移至 V${EXPECTED_FLYWAY_VERSION} 且无失败记录"
else
  fail "临时空库 Flyway 状态异常：${FLYWAY_STATE}"
fi

COLLAB_TABLES="$(mysql_exec "${SCHEMA_NAME}" "SELECT COUNT(1) FROM information_schema.tables WHERE table_schema='${SCHEMA_NAME}' AND table_name LIKE 'collab\\_%';")"
V49_TABLES="$(mysql_exec "${SCHEMA_NAME}" "SELECT COUNT(1) FROM information_schema.tables WHERE table_schema='${SCHEMA_NAME}' AND table_name IN ('data_storage_reconciliation_executions','data_storage_reconciliation_execution_items');")"
if [[ "${COLLAB_TABLES}" -ge 14 && "${V49_TABLES}" == "2" ]]; then
  pass "空库包含协同表和 M3Y-2B V49 执行台账"
else
  fail "空库结构不完整：collab=${COLLAB_TABLES}, v49=${V49_TABLES}"
fi

OPENAPI="$(curl -fsS --connect-timeout 2 --max-time 30 "http://127.0.0.1:${CANDIDATE_PORT}/v3/api-docs")"
if OPENAPI="${OPENAPI}" python3 - <<'PY'
import json
import os

paths = json.loads(os.environ["OPENAPI"]).get("paths", {})
required = [
    "/api/data-steward/storage-reconciliation-batches/{batchId}/soft-retirement:execute",
    "/api/data-steward/storage-reconciliation-executions/{executionId}:rollback",
    "/api/collaboration/me/projects",
    "/api/collaboration/projects/{projectId}/members",
    "/api/collaboration/projects/{projectId}/roles",
    "/api/collaboration/projects/{projectId}/units",
    "/api/collaboration/projects/{projectId}/web-invitations",
]
missing = [path for path in required if path not in paths]
assert not missing, missing
PY
then
  pass "OpenAPI 同时暴露数据中台与 WEB-G1C 团队契约"
else
  fail "统一 OpenAPI 缺少数据中台或协同团队接口"
fi

if [[ "$(formal_database_fingerprint)" == "${FORMAL_DB_FINGERPRINT}" ]]; then
  pass "空库验证期间正式数据库始终未变化"
else
  fail "空库验证期间正式数据库发生变化"
fi

if [[ "${FAIL}" -ne 0 ]]; then
  exit 1
fi
