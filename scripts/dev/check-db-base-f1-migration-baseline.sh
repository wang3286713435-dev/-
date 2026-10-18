#!/usr/bin/env bash
# DB-BASE-F1-F1: align V34/V46/V48 migration sources without changing the current database.
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "$0")/../.." && pwd)"
SOURCE_COMMIT="${SOURCE_COMMIT:-829fd93283b88b8c25b2f41dd1bc2743710ea69b}"
V34_PATH="backend/delivery-app/src/main/resources/db/migration/V34__m3xq_objectification_background_queue.sql"
V46_PATH="backend/delivery-app/src/main/resources/db/migration/V46__collaboration_identity.sql"
V48_PATH="backend/delivery-app/src/main/resources/db/migration/V48__collaboration_web_foundation.sql"
APP_JAR="${APP_JAR:-${ROOT_DIR}/backend/delivery-app/target/delivery-app-1.0.0-SNAPSHOT.jar}"
DEPLOY_JAR="${DEPLOY_JAR:-/Users/vc/.zhuoyu-delivery/deployments/delivery-app-collaboration-g0-3751c4dbee5a.jar}"
BASE_URL="${BASE_URL:-http://127.0.0.1:8080}"
DB_CONTAINER="${DB_CONTAINER:-delivery-mysql}"
DB_HOST="${DB_HOST:-127.0.0.1}"
DB_PORT="${DB_PORT:-3306}"
DB_NAME="${DB_NAME:-delivery_platform}"
DB_USER="${DB_USER:-root}"
DB_PASSWORD="${DB_PASSWORD:-root123}"
CURRENT_CHECK_PORT="${CURRENT_CHECK_PORT:-18092}"
CLEAN_CHECK_PORT="${CLEAN_CHECK_PORT:-18093}"
RUN_ID="$(date +%s)-$$"
TEMP_DB="db_base_f1_${RUN_ID//-/_}"
TEMP_ROOT="$(mktemp -d "/tmp/db-base-f1-${RUN_ID}-XXXX")"
CURRENT_LOG="${TEMP_ROOT}/current-db-start.log"
CLEAN_LOG="${TEMP_ROOT}/clean-db-start.log"
CURRENT_PID=""
CLEAN_PID=""
STARTED_PID=""
TEMP_DB_CREATED=false
PASS=0
FAIL=0

pass() {
  PASS=$((PASS + 1))
  printf '  [PASS] %s\n' "$1"
}

fail() {
  FAIL=$((FAIL + 1))
  printf '  [FAIL] %s\n' "$1" >&2
}

mysql_exec() {
  local database="$1"
  local sql="$2"
  docker exec -e MYSQL_PWD="${DB_PASSWORD}" "${DB_CONTAINER}" \
    mysql --default-character-set=utf8mb4 -u"${DB_USER}" -N -B "${database}" -e "${sql}"
}

mysql_server_exec() {
  local sql="$1"
  docker exec -e MYSQL_PWD="${DB_PASSWORD}" "${DB_CONTAINER}" \
    mysql --default-character-set=utf8mb4 -u"${DB_USER}" -N -B -e "${sql}"
}

stop_pid() {
  local pid="$1"
  if [[ -n "${pid}" ]] && kill -0 "${pid}" >/dev/null 2>&1; then
    kill "${pid}" >/dev/null 2>&1 || true
    for _ in {1..20}; do
      kill -0 "${pid}" >/dev/null 2>&1 || return 0
      sleep 0.25
    done
    kill -9 "${pid}" >/dev/null 2>&1 || true
  fi
}

cleanup() {
  stop_pid "${CURRENT_PID}"
  stop_pid "${CLEAN_PID}"
  if [[ "${TEMP_DB_CREATED}" == "true" ]]; then
    mysql_server_exec "DROP DATABASE IF EXISTS \`${TEMP_DB}\`;" >/dev/null 2>&1 || true
  fi
  rm -rf "${TEMP_ROOT}" >/dev/null 2>&1 || true
}
trap cleanup EXIT

wait_for_health() {
  local port="$1"
  local pid="$2"
  local log_file="$3"
  for _ in {1..90}; do
    if curl -fsS --connect-timeout 1 --max-time 2 "http://127.0.0.1:${port}/actuator/health" \
      | grep -q '"status":"UP"'; then
      return 0
    fi
    if ! kill -0 "${pid}" >/dev/null 2>&1; then
      tail -n 80 "${log_file}" >&2 || true
      return 1
    fi
    sleep 1
  done
  tail -n 80 "${log_file}" >&2 || true
  return 1
}

start_validation_app() {
  local database="$1"
  local port="$2"
  local log_file="$3"
  java -jar "${APP_JAR}" \
    --server.port="${port}" \
    --spring.datasource.url="jdbc:mysql://${DB_HOST}:${DB_PORT}/${database}?useUnicode=true&characterEncoding=utf8&serverTimezone=Asia/Shanghai&useSSL=false&allowPublicKeyRetrieval=true" \
    --spring.datasource.username="${DB_USER}" \
    --spring.datasource.password="${DB_PASSWORD}" \
    --spring.main.lazy-initialization=true \
    --spring.task.scheduling.enabled=false \
    --delivery.storage.minio.enabled=false \
    --delivery.feishu.bitable.enabled=false \
    --delivery.remote-download.enabled=false \
    --delivery.visualization.blender.enabled=false \
    >"${log_file}" 2>&1 &
  STARTED_PID="$!"
}

history_snapshot() {
  local database="$1"
  mysql_exec "${database}" "
    SELECT CONCAT_WS('|', installed_rank, version, description, script, checksum, success)
    FROM flyway_schema_history
    WHERE version IN ('34','36','45','46','47','48')
    ORDER BY installed_rank;
  "
}

business_snapshot() {
  local database="$1"
  {
    printf 'core_projects|%s\n' "$(mysql_exec "${database}" "SELECT COUNT(1) FROM core_projects;")"
    printf 'core_users|%s\n' "$(mysql_exec "${database}" "SELECT COUNT(1) FROM core_users;")"
    printf 'data_file_resources|%s\n' "$(mysql_exec "${database}" "SELECT COUNT(1) FROM data_file_resources;")"
    while IFS= read -r table_name; do
      [[ -z "${table_name}" ]] && continue
      printf '%s|%s\n' "${table_name}" "$(mysql_exec "${database}" "SELECT COUNT(1) FROM \`${table_name}\`;")"
    done < <(mysql_exec "${database}" "SHOW TABLES LIKE 'collab\\_%';" | sort)
  } | shasum -a 256 | awk '{print $1}'
}

printf 'DB-BASE-F1-F1 migration baseline smoke\n'

cd "${ROOT_DIR}"
EXPECTED_V34="$(git rev-parse "${SOURCE_COMMIT}:${V34_PATH}")"
EXPECTED_V46="$(git rev-parse "${SOURCE_COMMIT}:${V46_PATH}")"
EXPECTED_V48="$(git rev-parse "${SOURCE_COMMIT}:${V48_PATH}")"
ACTUAL_V34="$(git hash-object "${V34_PATH}")"
ACTUAL_V46="$(git hash-object "${V46_PATH}")"
ACTUAL_V48="$(git hash-object "${V48_PATH}")"
if [[ "${ACTUAL_V34}" == "${EXPECTED_V34}" \
  && "${ACTUAL_V46}" == "${EXPECTED_V46}" \
  && "${ACTUAL_V48}" == "${EXPECTED_V48}" ]]; then
  pass "V34/V46/V48 与指定提交 blob 逐字节一致"
else
  fail "V34/V46/V48 与指定提交 blob 不一致"
  exit 1
fi

JAR_ENTRIES="$(unzip -Z1 "${APP_JAR}" 2>/dev/null || true)"
if [[ -f "${APP_JAR}" ]] \
  && grep -Fxq 'BOOT-INF/classes/db/migration/V34__m3xq_objectification_background_queue.sql' <<<"${JAR_ENTRIES}" \
  && grep -Fxq 'BOOT-INF/classes/db/migration/V36__m3xq_objectification_background_queue.sql' <<<"${JAR_ENTRIES}" \
  && grep -Fxq 'BOOT-INF/classes/db/migration/V45__m3y1_nas_source_state.sql' <<<"${JAR_ENTRIES}" \
  && grep -Fxq 'BOOT-INF/classes/db/migration/V46__collaboration_identity.sql' <<<"${JAR_ENTRIES}" \
  && grep -Fxq 'BOOT-INF/classes/db/migration/V47__m3y2_reconciliation_governance_drafts.sql' <<<"${JAR_ENTRIES}" \
  && grep -Fxq 'BOOT-INF/classes/db/migration/V48__collaboration_web_foundation.sql' <<<"${JAR_ENTRIES}"; then
  pass "当前源码构建 jar 包含 V34/V36/V45/V46/V47/V48"
else
  fail "当前源码构建 jar 缺少 V34/V36/V45-V48 迁移资源"
  exit 1
fi

MISSING_APPLIED_SCRIPTS=""
while IFS= read -r applied_script; do
  [[ -z "${applied_script}" ]] && continue
  if ! grep -Fxq "BOOT-INF/classes/db/migration/${applied_script}" <<<"${JAR_ENTRIES}"; then
    MISSING_APPLIED_SCRIPTS+="${applied_script} "
  fi
done < <(mysql_exec "${DB_NAME}" "
  SELECT script
  FROM flyway_schema_history
  WHERE version IS NOT NULL AND success = 1
  ORDER BY installed_rank;
")
if [[ -z "${MISSING_APPLIED_SCRIPTS}" ]]; then
  pass "当前库已执行迁移在新 jar 中均有对应档案"
else
  fail "当前库已执行但新 jar 缺少迁移档案：${MISSING_APPLIED_SCRIPTS% }"
  exit 1
fi

HISTORY_BEFORE="$(history_snapshot "${DB_NAME}")"
BUSINESS_BEFORE="$(business_snapshot "${DB_NAME}")"
start_validation_app "${DB_NAME}" "${CURRENT_CHECK_PORT}" "${CURRENT_LOG}"
CURRENT_PID="${STARTED_PID}"
if wait_for_health "${CURRENT_CHECK_PORT}" "${CURRENT_PID}" "${CURRENT_LOG}"; then
  pass "新 jar 不使用 missing-migration 忽略参数即可连接当前库并健康启动"
else
  fail "新 jar 无忽略参数连接当前库启动失败"
  exit 1
fi
if grep -q 'Successfully validated 48 migrations' "${CURRENT_LOG}" \
  && ! grep -q 'ignore-migration-patterns' "${CURRENT_LOG}"; then
  pass "当前库 Flyway 真实校验 48 条迁移"
else
  fail "当前库 Flyway 校验日志不符合预期"
fi
stop_pid "${CURRENT_PID}"
CURRENT_PID=""

HISTORY_AFTER="$(history_snapshot "${DB_NAME}")"
BUSINESS_AFTER="$(business_snapshot "${DB_NAME}")"
if [[ "${HISTORY_BEFORE}" == "${HISTORY_AFTER}" ]]; then
  pass "当前库 V34/V36/V45-V48 版本、script、checksum 和 success 前后不变"
else
  fail "当前库 Flyway 历史发生变化"
fi
if [[ "${BUSINESS_BEFORE}" == "${BUSINESS_AFTER}" ]]; then
  pass "当前库项目、用户、文件和 collab 表精确行数前后不变"
else
  fail "当前库关键业务行数发生变化"
fi

mysql_server_exec "CREATE DATABASE \`${TEMP_DB}\` CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci;"
TEMP_DB_CREATED=true
start_validation_app "${TEMP_DB}" "${CLEAN_CHECK_PORT}" "${CLEAN_LOG}"
CLEAN_PID="${STARTED_PID}"
if wait_for_health "${CLEAN_CHECK_PORT}" "${CLEAN_PID}" "${CLEAN_LOG}"; then
  pass "一次性空库由当前 jar 从零迁移并健康启动"
else
  fail "一次性空库迁移或健康启动失败"
  exit 1
fi

CLEAN_SEQUENCE="$(mysql_exec "${TEMP_DB}" "
  SELECT GROUP_CONCAT(CONCAT(version, ':', success) ORDER BY installed_rank SEPARATOR ',')
  FROM flyway_schema_history
  WHERE version IN ('34','36','45','46','47','48');
")"
if [[ "${CLEAN_SEQUENCE}" == "34:1,36:1,45:1,46:1,47:1,48:1" ]]; then
  pass "空库 V34/V36/V45/V46/V47/V48 按顺序 success"
else
  fail "空库 V34/V36/V45-V48 顺序或状态异常：${CLEAN_SEQUENCE}"
fi

CLEAN_HISTORY_SUMMARY="$(mysql_exec "${TEMP_DB}" "
  SELECT CONCAT(COUNT(1), ':', MAX(CAST(version AS UNSIGNED)))
  FROM flyway_schema_history
  WHERE version IS NOT NULL AND success = 1;
")"
if [[ "${CLEAN_HISTORY_SUMMARY}" == "48:48" ]]; then
  pass "空库共成功执行 48 条版本迁移并最终到 V48"
else
  fail "空库迁移总数或最终版本异常：${CLEAN_HISTORY_SUMMARY}"
fi

REQUIRED_TABLE_COUNT="$(mysql_exec "${TEMP_DB}" "
  SELECT COUNT(1)
  FROM information_schema.tables
  WHERE table_schema = DATABASE()
    AND table_name IN (
      'data_objectification_jobs',
      'data_objectification_job_items',
      'collab_project_invitations',
      'collab_provider_identity_bindings',
      'collab_project_spaces',
      'data_storage_reconciliation_batches',
      'data_storage_reconciliation_items'
    );
")"
if [[ "${REQUIRED_TABLE_COUNT}" == "7" ]]; then
  pass "空库 V34/V36/V46/V47/V48 代表表均存在"
else
  fail "空库缺少 V34/V36/V46/V47/V48 代表表"
fi

stop_pid "${CLEAN_PID}"
CLEAN_PID=""
mysql_server_exec "DROP DATABASE \`${TEMP_DB}\`;"
TEMP_DB_CREATED=false
rm -f "${CURRENT_LOG}" "${CLEAN_LOG}"
if [[ ! -e "${CURRENT_LOG}" && ! -e "${CLEAN_LOG}" ]] \
  && [[ "$(mysql_server_exec "SELECT COUNT(1) FROM information_schema.schemata WHERE schema_name='${TEMP_DB}';")" == "0" ]]; then
  pass "临时应用、数据库、日志和文件已清理"
else
  fail "临时验证资源清理不完整"
fi

if curl -fsS --connect-timeout 2 --max-time 10 "${BASE_URL}/actuator/health" | grep -q '"status":"UP"'; then
  pass "正式 8080 健康运行"
else
  fail "正式 8080 健康检查失败"
fi

if [[ -f "${DEPLOY_JAR}" ]] && cmp -s "${APP_JAR}" "${DEPLOY_JAR}"; then
  pass "正式 8080 部署 jar 与当前源码 clean build 产物一致"
else
  fail "正式部署 jar 不是当前源码构建产物"
fi

LAUNCHD_STATE="$(launchctl print "gui/$(id -u)/com.zhuoyu.datahub.backend" 2>/dev/null || true)"
if [[ "${LAUNCHD_STATE}" != *"ignore-migration-patterns"* ]]; then
  pass "正式 8080 不再依赖 missing-migration 忽略参数"
else
  fail "正式 8080 仍带 missing-migration 忽略参数"
fi

rm -rf "${TEMP_ROOT}"
printf '\nDB-BASE-F1-F1 smoke result: PASS=%s FAIL=%s\n' "${PASS}" "${FAIL}"
if [[ "${FAIL}" -ne 0 ]]; then
  exit 1
fi
