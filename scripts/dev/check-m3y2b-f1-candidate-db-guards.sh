#!/usr/bin/env bash
# M3Y-2B-F1: candidate database fail-closed guard and positive legacy regressions.
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "$0")/../.." && pwd)"
BASE_URL="${BASE_URL:-http://127.0.0.1:18185}"
STATE_DIR="${INT_BE1_STATE_DIR:-/tmp/delivery-m3y2b-f1}"
STATE_FILE="${INT_BE1_STATE_FILE:-${STATE_DIR}/state.env}"
ROOT_DB_CONTAINER="${DB_CONTAINER:-delivery-mysql}"
ROOT_DB_USER="${DB_ROOT_USER:-root}"
ROOT_DB_PASSWORD="${DB_ROOT_PASSWORD:-root123}"
FORMAL_DB="${FORMAL_DB:-delivery_platform}"
REAL_PROJECT_ID="${REAL_PROJECT_ID:-518}"
MINIO_IMAGE="${MINIO_IMAGE:-minio/minio:RELEASE.2025-04-22T22-12-26Z}"
MINIO_CONTAINER="delivery-m3y2b-f1-minio-$$"

INT_BE1_BASE_URL_EXPLICIT="x"
INT_BE1_DB_CONTAINER_EXPLICIT=""
INT_BE1_DB_NAME_EXPLICIT=""
INT_BE1_DB_USER_EXPLICIT=""
INT_BE1_DB_PASSWORD_EXPLICIT=""
DB_CONTAINER="${ROOT_DB_CONTAINER}"
DB_NAME="${FORMAL_DB}"
DB_USER="${ROOT_DB_USER}"
DB_PASSWORD="${ROOT_DB_PASSWORD}"
SCRIPT_DIR="${ROOT_DIR}/scripts/dev"
# shellcheck source=scripts/dev/lib/int-be1-candidate-db.sh
source "${SCRIPT_DIR}/lib/int-be1-candidate-db.sh"
int_be1_bind_candidate_db

PASS=0
FAIL=0
TMP_DIR="$(mktemp -d /tmp/delivery-m3y2b-f1.XXXXXX)"
M3XQ_SOURCE_DIR="$(mktemp -d /tmp/delivery-m3y2b-f1-m3xq.XXXXXX)"
CANDIDATE_HOME="$(dirname "${STATE_FILE}")"
CANDIDATE_TEMP_MODE=false
MINIO_STARTED=false
WORKER_SCREEN="delivery-m3y2b-f1-worker-$$"
ORIGINAL_CANDIDATE_SCREEN="${CANDIDATE_SCREEN}"
ORIGINAL_LAUNCHER="${CANDIDATE_HOME}/start-candidate.sh"
ORIGINAL_PROPERTIES="${CANDIDATE_HOME}/candidate.properties"

pass() {
  PASS=$((PASS + 1))
  printf '  [PASS] %s\n' "$1"
}

fail() {
  FAIL=$((FAIL + 1))
  printf '  [FAIL] %s\n' "$1" >&2
}

root_exec() {
  docker exec -e MYSQL_PWD="${ROOT_DB_PASSWORD}" "${ROOT_DB_CONTAINER}" \
    mysql --default-character-set=utf8mb4 -u"${ROOT_DB_USER}" -N -B "${FORMAL_DB}" -e "$1"
}

candidate_exec() {
  docker exec -e MYSQL_PWD="${DB_PASSWORD}" "${DB_CONTAINER}" \
    mysql --default-character-set=utf8mb4 -u"${DB_USER}" -N -B "${DB_NAME}" -e "$1"
}

formal_flyway_summary() {
  root_exec "
    SELECT CONCAT(COUNT(1), ':', MAX(CAST(version AS UNSIGNED)), ':',
      SHA2(GROUP_CONCAT(CONCAT_WS('|', installed_rank, version, script, checksum, success)
        ORDER BY installed_rank SEPARATOR '||'), 256))
    FROM flyway_schema_history
    WHERE version IS NOT NULL;
  "
}

formal_row_and_sequence_snapshot() {
  root_exec "
      SELECT CONCAT('count|core_projects|', COUNT(1)) FROM core_projects;
      SELECT CONCAT('count|core_users|', COUNT(1)) FROM core_users;
      SELECT CONCAT('count|core_user_project_roles|', COUNT(1)) FROM core_user_project_roles;
      SELECT CONCAT('count|data_file_resources|', COUNT(1)) FROM data_file_resources;
      SELECT CONCAT('count|data_storage_objects|', COUNT(1)) FROM data_storage_objects;
      SELECT CONCAT('count|data_file_object_versions|', COUNT(1)) FROM data_file_object_versions;
      SELECT CONCAT('count|data_asset_scan_tasks|', COUNT(1)) FROM data_asset_scan_tasks;
      SELECT CONCAT('count|data_asset_scan_candidates|', COUNT(1)) FROM data_asset_scan_candidates;
      SELECT CONCAT('count|data_objectification_jobs|', COUNT(1)) FROM data_objectification_jobs;
      SELECT CONCAT('count|data_objectification_job_items|', COUNT(1)) FROM data_objectification_job_items;
      SELECT CONCAT('auto|', table_name, '|', COALESCE(auto_increment, 0))
      FROM information_schema.tables
      WHERE table_schema='${FORMAL_DB}'
        AND table_name IN (
          'core_projects', 'core_users', 'core_user_project_roles',
          'data_asset_project_path_mappings', 'data_file_resources',
          'data_storage_objects', 'data_file_object_versions',
          'data_asset_scan_tasks', 'data_asset_scan_candidates',
          'data_objectification_jobs', 'data_objectification_job_items'
        )
      ORDER BY table_name;
      SELECT CONCAT('m3xq-user|', COALESCE(MAX(SHA2(CONCAT_WS('|',
        id, username, password_hash, display_name, status, deleted, updated_at), 256)), 'ABSENT'))
      FROM core_users WHERE username='m3xq.queue.viewer';
      SELECT CONCAT('m3xq-roles|', COALESCE(SHA2(GROUP_CONCAT(CONCAT_WS('|',
        assignment.id, assignment.user_id, assignment.project_id, assignment.role_id,
        assignment.deleted, assignment.updated_at) ORDER BY assignment.id SEPARATOR '||'), 256), 'ABSENT'))
      FROM core_user_project_roles assignment
      JOIN core_users user_account ON user_account.id=assignment.user_id
      WHERE user_account.username='m3xq.queue.viewer';
      SELECT CONCAT('project-518|',
        (SELECT COUNT(1) FROM data_file_resources WHERE project_id=${REAL_PROJECT_ID}), '|',
        (SELECT COUNT(1) FROM data_storage_reconciliation_batches WHERE project_id=${REAL_PROJECT_ID}), '|',
        (SELECT COUNT(1) FROM data_storage_reconciliation_items WHERE project_id=${REAL_PROJECT_ID}));
  "
}

formal_snapshot_changed_keys() {
  local before="$1"
  local after="$2"
  comm -3 \
    <(printf '%s\n' "${before}" | LC_ALL=C sort) \
    <(printf '%s\n' "${after}" | LC_ALL=C sort) \
    | sed 's/^[[:space:]]*//' \
    | awk -F'|' '
        $1 == "count" || $1 == "auto" { print $1 "/" $2; next }
        { print $1 }
      ' \
    | LC_ALL=C sort -u \
    | paste -sd, -
}

formal_runtime_fingerprint() {
  local pid jar sha
  pid="$(lsof -nP -tiTCP:8080 -sTCP:LISTEN 2>/dev/null | head -n 1 || true)"
  jar=""
  sha=""
  if [[ -n "${pid}" ]]; then
    jar="$(PID_VALUE="${pid}" python3 - <<'PY'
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
)"
  fi
  if [[ -n "${jar}" && -f "${jar}" ]]; then
    sha="$(shasum -a 256 "${jar}" | awk '{print $1}')"
  fi
  printf '%s|%s|%s' "${pid}" "${jar}" "${sha}"
}

assert_formal_unchanged() {
  local label="$1"
  local current_rows_and_sequences current_flyway current_runtime changed_keys
  current_rows_and_sequences="$(formal_row_and_sequence_snapshot)"
  current_flyway="$(formal_flyway_summary)"
  current_runtime="$(formal_runtime_fingerprint)"
  if [[ "${current_rows_and_sequences}" == "${FORMAL_ROWS_AND_SEQUENCES_BEFORE}" \
    && "${current_flyway}" == "${FORMAL_FLYWAY_BEFORE}" \
    && "${current_runtime}" == "${FORMAL_RUNTIME_BEFORE}" ]]; then
    pass "${label}：正式行摘要、AUTO_INCREMENT、Flyway 与 8080 指纹不变"
  else
    changed_keys="$(formal_snapshot_changed_keys \
      "${FORMAL_ROWS_AND_SEQUENCES_BEFORE}" "${current_rows_and_sequences}")"
    [[ "${current_flyway}" == "${FORMAL_FLYWAY_BEFORE}" ]] || changed_keys="${changed_keys:+${changed_keys},}flyway"
    [[ "${current_runtime}" == "${FORMAL_RUNTIME_BEFORE}" ]] || changed_keys="${changed_keys:+${changed_keys},}runtime-8080"
    fail "${label}：正式数据库或 8080 指纹发生变化"
    printf '  [INFO] 脱敏变化项：%s\n' "${changed_keys:-unknown}" >&2
  fi
}

run_expected_guard_failure() {
  local label="$1"
  shift
  local log_file="${TMP_DIR}/negative-$((PASS + FAIL + 1)).log"
  if "$@" >"${log_file}" 2>&1; then
    fail "${label}未被 fail-closed 门禁拒绝"
  elif grep -Fq 'INT-BE-1 candidate database guard refused to run:' "${log_file}"; then
    pass "${label}在业务 SQL 与 cleanup trap 前被拒绝"
  else
    fail "${label}虽失败但未命中候选数据库门禁"
  fi
}

stop_pid() {
  local pid="${1:-}"
  if [[ -z "${pid}" ]] || ! kill -0 "${pid}" >/dev/null 2>&1; then
    return 0
  fi
  kill "${pid}" >/dev/null 2>&1 || true
  for _ in {1..40}; do
    kill -0 "${pid}" >/dev/null 2>&1 || return 0
    sleep 0.25
  done
  kill -9 "${pid}" >/dev/null 2>&1 || true
}

listener_pid() {
  lsof -nP -tiTCP:"${CANDIDATE_PORT}" -sTCP:LISTEN 2>/dev/null | head -n 1 || true
}

replace_candidate_pid() {
  local new_pid="$1"
  NEW_PID="${new_pid}" perl -0pi -e 's/^CANDIDATE_PID=.*/CANDIDATE_PID=$ENV{NEW_PID}/m' "${STATE_FILE}"
  chmod 600 "${STATE_FILE}"
  CANDIDATE_PID="${new_pid}"
}

wait_candidate_health() {
  for _ in {1..90}; do
    if curl -fsS --connect-timeout 2 --max-time 5 "${BASE_URL}/actuator/health" >/dev/null 2>&1; then
      return 0
    fi
    sleep 1
  done
  return 1
}

restore_candidate() {
  if [[ "${CANDIDATE_TEMP_MODE}" != "true" ]]; then
    return 0
  fi
  stop_pid "${CANDIDATE_PID}"
  screen -S "${WORKER_SCREEN}" -X quit >/dev/null 2>&1 || true
  screen -S "${ORIGINAL_CANDIDATE_SCREEN}" -X quit >/dev/null 2>&1 || true
  screen -dmS "${ORIGINAL_CANDIDATE_SCREEN}" "${ORIGINAL_LAUNCHER}"
  if ! wait_candidate_health; then
    return 1
  fi
  local restored_pid
  restored_pid="$(listener_pid)"
  [[ -n "${restored_pid}" ]] || return 1
  replace_candidate_pid "${restored_pid}"
  CANDIDATE_TEMP_MODE=false
}

cleanup() {
  set +e
  restore_candidate >/dev/null 2>&1 || true
  if [[ "${MINIO_STARTED}" == "true" ]]; then
    docker stop "${MINIO_CONTAINER}" >/dev/null 2>&1 || true
  fi
  find "${M3XQ_SOURCE_DIR}" -type f -delete 2>/dev/null || true
  rmdir "${M3XQ_SOURCE_DIR}" 2>/dev/null || true
  find "${TMP_DIR}" -type f -delete 2>/dev/null || true
  find "${TMP_DIR}" -depth -type d -empty -delete 2>/dev/null || true
}
trap cleanup EXIT

cd "${ROOT_DIR}"
printf 'M3Y-2B-F1 candidate database guard and positive regression\n'

TARGET_SCRIPTS=(
  "scripts/dev/check-m3y1-nas-ledger-reconciliation.sh"
  "scripts/dev/check-m3xq-objectification-background-queue.sh"
)

for script in "${TARGET_SCRIPTS[@]}"; do
  guard_line="$(rg -n '^int_be1_bind_candidate_db$' "${script}" | cut -d: -f1 | head -n 1 || true)"
  trap_line="$(rg -n '^trap .* EXIT$' "${script}" | cut -d: -f1 | head -n 1 || true)"
  sql_line="$(rg -n '^[[:space:]]*mysql_(exec|root_exec)[[:space:]]+"' "${script}" | cut -d: -f1 | head -n 1 || true)"
  if [[ -n "${guard_line}" \
    && ( -z "${trap_line}" || "${guard_line}" -lt "${trap_line}" ) \
    && ( -z "${sql_line}" || "${guard_line}" -lt "${sql_line}" ) ]]; then
    pass "${script} 在 cleanup trap 和业务 SQL 前绑定候选库"
  else
    fail "${script} 的候选绑定顺序不安全"
  fi
done
if ! rg -n -- '-p"?\$\{DB_PASSWORD\}' "${TARGET_SCRIPTS[@]}" >/dev/null; then
  pass "两支脚本统一通过 MYSQL_PWD 传递数据库凭据"
else
  fail "两支脚本仍通过 -p 参数传递数据库密码"
fi
if [[ -f "${APP_JAR}" \
  && "$(shasum -a 256 "${APP_JAR}" | awk '{print $1}')" == "${APP_JAR_SHA}" ]]; then
  pass "候选应用 JAR 从受控进程解析并通过状态摘要校验"
else
  fail "候选应用 JAR 解析或摘要校验异常"
fi

FORMAL_ROWS_AND_SEQUENCES_BEFORE="$(formal_row_and_sequence_snapshot)"
FORMAL_FLYWAY_BEFORE="$(formal_flyway_summary)"
FORMAL_RUNTIME_BEFORE="$(formal_runtime_fingerprint)"
if [[ "${FORMAL_FLYWAY_BEFORE}" == "${FORMAL_FLYWAY_SUMMARY}" \
  && "${FORMAL_RUNTIME_BEFORE}" == "${FORMAL_PID}|${FORMAL_JAR}|${FORMAL_JAR_SHA}" ]]; then
  pass "负向测试前正式 Flyway 与 8080 指纹匹配候选启动基线"
else
  fail "负向测试前正式环境已偏离候选启动基线"
fi

MISSING_STATE="${TMP_DIR}/missing-state.env"
UNSAFE_STATE="${TMP_DIR}/unsafe-state.env"
FORGED_STATE="${TMP_DIR}/forged-state.env"
DEAD_STATE="${TMP_DIR}/dead-state.env"
FORGED_MARKER="${TMP_DIR}/forged-state-was-executed"
cp "${STATE_FILE}" "${UNSAFE_STATE}"
chmod 644 "${UNSAFE_STATE}"
cp "${STATE_FILE}" "${FORGED_STATE}"
printf 'FORGED_PAYLOAD=$(touch "%s")\n' "${FORGED_MARKER}" >>"${FORGED_STATE}"
chmod 600 "${FORGED_STATE}"
cp "${STATE_FILE}" "${DEAD_STATE}"
NEW_PID=99999999 perl -0pi -e 's/^CANDIDATE_PID=.*/CANDIDATE_PID=$ENV{NEW_PID}/m' "${DEAD_STATE}"
chmod 600 "${DEAD_STATE}"

for script in "${TARGET_SCRIPTS[@]}"; do
  run_expected_guard_failure "${script} 显式正式 schema" \
    env BASE_URL="${BASE_URL}" INT_BE1_STATE_FILE="${STATE_FILE}" DB_NAME="${FORMAL_DB}" bash "${script}"
  run_expected_guard_failure "${script} 显式错误候选 schema" \
    env BASE_URL="${BASE_URL}" INT_BE1_STATE_FILE="${STATE_FILE}" DB_NAME=delivery_int_be1_wrong bash "${script}"
  run_expected_guard_failure "${script} 显式 root" \
    env BASE_URL="${BASE_URL}" INT_BE1_STATE_FILE="${STATE_FILE}" DB_USER=root bash "${script}"
  run_expected_guard_failure "${script} 显式错误密码" \
    env BASE_URL="${BASE_URL}" INT_BE1_STATE_FILE="${STATE_FILE}" DB_PASSWORD=wrong-password bash "${script}"
  run_expected_guard_failure "${script} 缺少状态文件" \
    env BASE_URL="${BASE_URL}" INT_BE1_STATE_FILE="${MISSING_STATE}" bash "${script}"
  run_expected_guard_failure "${script} 0644 状态文件" \
    env BASE_URL="${BASE_URL}" INT_BE1_STATE_FILE="${UNSAFE_STATE}" bash "${script}"
  run_expected_guard_failure "${script} 伪造状态内容" \
    env BASE_URL="${BASE_URL}" INT_BE1_STATE_FILE="${FORGED_STATE}" bash "${script}"
  run_expected_guard_failure "${script} 失效候选 PID" \
    env BASE_URL="${BASE_URL}" INT_BE1_STATE_FILE="${DEAD_STATE}" bash "${script}"
  run_expected_guard_failure "${script} BASE_URL 与状态端口不一致" \
    env BASE_URL=http://127.0.0.1:18184 INT_BE1_STATE_FILE="${STATE_FILE}" bash "${script}"
  assert_formal_unchanged "${script} 全部负向门禁"
done
if [[ ! -e "${FORGED_MARKER}" ]]; then
  pass "伪造状态文件内容从未作为 shell 命令执行"
else
  fail "伪造状态文件内容被执行"
fi

M3Y1_LOG="${TMP_DIR}/m3y1-positive.log"
M3Y1_FIXTURE_SEEN=false
env -u DB_CONTAINER -u DB_NAME -u DB_USER -u DB_PASSWORD \
  BASE_URL="${BASE_URL}" INT_BE1_STATE_FILE="${STATE_FILE}" \
  MANIFEST_DIR="${TMP_DIR}/m3y1-manifests" \
  bash scripts/dev/check-m3y1-nas-ledger-reconciliation.sh >"${M3Y1_LOG}" 2>&1 &
M3Y1_PROCESS_PID=$!
for _ in {1..200}; do
  if [[ "$(candidate_exec "SELECT COUNT(1) FROM core_projects WHERE code LIKE 'M3Y1_F1_FIXTURE_%';")" -gt 0 ]]; then
    M3Y1_FIXTURE_SEEN=true
    break
  fi
  kill -0 "${M3Y1_PROCESS_PID}" >/dev/null 2>&1 || break
  sleep 0.05
done
if wait "${M3Y1_PROCESS_PID}" \
  && grep -Fq 'M3Y-1 smoke result: PASS=47 FAIL=0' "${M3Y1_LOG}"; then
  pass "M3Y-1 只传候选 BASE_URL 后自动绑定候选库并通过 47/0"
else
  fail "M3Y-1 候选自动绑定正向回归失败"
fi
M3Y1_RESIDUAL="$(candidate_exec "SELECT COUNT(1) FROM core_projects WHERE code LIKE 'M3Y1_F1_FIXTURE_%';")"
if [[ "${M3Y1_FIXTURE_SEEN}" == "true" && "${M3Y1_RESIDUAL}" == "0" ]]; then
  pass "M3Y-1 夹具只在候选 schema 出现且最终无残留"
else
  fail "M3Y-1 候选夹具生命周期证据异常"
fi
assert_formal_unchanged "M3Y-1 正向回归"

HOST_LAN_IP="${M3Y2B_F1_LAN_IP:-$(ipconfig getifaddr en0 2>/dev/null || true)}"
if [[ -z "${HOST_LAN_IP}" ]]; then
  DEFAULT_IFACE="$(route -n get default 2>/dev/null | awk '/interface:/{print $2; exit}')"
  HOST_LAN_IP="$(ipconfig getifaddr "${DEFAULT_IFACE}" 2>/dev/null || true)"
fi
if [[ -z "${HOST_LAN_IP}" ]]; then
  fail "无法取得临时 MinIO 所需的本机局域网地址"
else
  pass "已取得临时 NAS_SIDE_MINIO 局域网入口"
fi
MINIO_PORT="$(python3 - <<'PY'
import socket

with socket.socket() as sock:
    sock.bind(("", 0))
    print(sock.getsockname()[1])
PY
)"
MINIO_ACCESS_KEY="m3y2bf1smoke"
MINIO_SECRET_KEY="m3y2bf1smoke-secret-2026"
MINIO_ENV_FILE="${TMP_DIR}/m3xq-minio.env"
WORKER_PROPERTIES="${TMP_DIR}/candidate-worker.properties"
WORKER_LAUNCHER="${TMP_DIR}/start-worker-candidate.sh"
printf '%s\n' \
  'DELIVERY_MINIO_ENABLED=true' \
  "DELIVERY_MINIO_ENDPOINT=http://${HOST_LAN_IP}:${MINIO_PORT}" \
  "DELIVERY_MINIO_ACCESS_KEY=${MINIO_ACCESS_KEY}" \
  "DELIVERY_MINIO_SECRET_KEY=${MINIO_SECRET_KEY}" \
  'DELIVERY_MINIO_DEFAULT_BUCKET=m3y2b-f1-candidate-smoke' >"${MINIO_ENV_FILE}"
chmod 600 "${MINIO_ENV_FILE}"
docker run -d --rm --name "${MINIO_CONTAINER}" -p "${MINIO_PORT}:9000" \
  -e MINIO_ROOT_USER="${MINIO_ACCESS_KEY}" -e MINIO_ROOT_PASSWORD="${MINIO_SECRET_KEY}" \
  "${MINIO_IMAGE}" server /data --address :9000 >/dev/null
MINIO_STARTED=true
for _ in {1..60}; do
  curl -fsS "http://127.0.0.1:${MINIO_PORT}/minio/health/live" >/dev/null 2>&1 && break
  sleep 1
done
if curl -fsS "http://127.0.0.1:${MINIO_PORT}/minio/health/live" >/dev/null 2>&1; then
  pass "一次性 MinIO 已就绪"
else
  fail "一次性 MinIO 未就绪"
fi

cp "${ORIGINAL_PROPERTIES}" "${WORKER_PROPERTIES}"
if rg -q '^spring.main.lazy-initialization=' "${WORKER_PROPERTIES}"; then
  sed -i.bak 's/^spring.main.lazy-initialization=.*/spring.main.lazy-initialization=false/' "${WORKER_PROPERTIES}"
  find "${TMP_DIR}" -name '*.bak' -type f -delete
else
  printf 'spring.main.lazy-initialization=false\n' >>"${WORKER_PROPERTIES}"
fi
awk -v env_file="${MINIO_ENV_FILE}" -v old_properties="${ORIGINAL_PROPERTIES}" -v new_properties="${WORKER_PROPERTIES}" '
  NR == 1 {
    print
    printf "export DELIVERY_LOCAL_MINIO_ENV_FILE=\"%s\"\n", env_file
    next
  }
  {
    gsub(old_properties, new_properties)
    print
  }
' "${ORIGINAL_LAUNCHER}" >"${WORKER_LAUNCHER}"
chmod 700 "${WORKER_LAUNCHER}"

screen -S "${ORIGINAL_CANDIDATE_SCREEN}" -X quit >/dev/null 2>&1 || true
stop_pid "${CANDIDATE_PID}"
screen -dmS "${WORKER_SCREEN}" "${WORKER_LAUNCHER}"
CANDIDATE_TEMP_MODE=true
if wait_candidate_health; then
  WORKER_PID="$(listener_pid)"
  replace_candidate_pid "${WORKER_PID}"
else
  fail "对象化 worker 候选启动失败"
fi
if rg -q 'Storage objectification queue worker started' "${CANDIDATE_HOME}/candidate.log"; then
  pass "候选后台对象化 worker 已启动"
else
  fail "候选后台对象化 worker 未启动"
fi

printf 'M3X-Q isolated objectification fixture 1\n' >"${M3XQ_SOURCE_DIR}/fixture-1.txt"
printf 'M3X-Q isolated objectification fixture 2\n' >"${M3XQ_SOURCE_DIR}/fixture-2.txt"
printf 'M3X-Q isolated objectification fixture 3\n' >"${M3XQ_SOURCE_DIR}/fixture-3.txt"
M3XQ_BASENAME="$(basename "${M3XQ_SOURCE_DIR}")"
M3XQ_NAS_ROOT="/Volumes/../tmp/${M3XQ_BASENAME}"
M3XQ_PROJECT_ID="$(candidate_exec "SELECT id FROM core_projects WHERE id NOT IN (1, 503) AND deleted=1 AND NOT EXISTS (SELECT 1 FROM data_file_resources file WHERE file.project_id=core_projects.id AND file.deleted=0) ORDER BY id LIMIT 1;")"
if [[ -z "${M3XQ_PROJECT_ID}" ]]; then
  fail "候选库没有可复用的隔离空项目"
  exit 1
fi
CHECKSUM_1="$(shasum -a 256 "${M3XQ_SOURCE_DIR}/fixture-1.txt" | awk '{print $1}')"
CHECKSUM_2="$(shasum -a 256 "${M3XQ_SOURCE_DIR}/fixture-2.txt" | awk '{print $1}')"
CHECKSUM_3="$(shasum -a 256 "${M3XQ_SOURCE_DIR}/fixture-3.txt" | awk '{print $1}')"
candidate_exec "
  UPDATE core_projects
  SET code='M3XQ-F1-${M3XQ_PROJECT_ID}-$$', name='M3XQ-F1 隔离验证项目', industry_type='TEST',
      status='ACTIVE', asset_status='ACTIVE', asset_source='NAS_IMPORT', deleted=0
  WHERE id=${M3XQ_PROJECT_ID};
  INSERT INTO core_user_project_roles (user_id, project_id, role_id, created_by, updated_by)
  SELECT user_account.id, ${M3XQ_PROJECT_ID}, role_record.id, user_account.id, user_account.id
  FROM core_users user_account JOIN core_roles role_record ON role_record.code='PROJECT_ADMIN'
  WHERE user_account.username='admin'
  ON DUPLICATE KEY UPDATE role_id=VALUES(role_id), deleted=0;
  DELETE FROM data_asset_project_path_mappings WHERE project_id=${M3XQ_PROJECT_ID};
  INSERT INTO data_asset_project_path_mappings
    (project_id, provider_code, nas_path, match_strategy, enabled, sort_order, remark, created_by, updated_by)
  VALUES
    (${M3XQ_PROJECT_ID}, 'NAS', '${M3XQ_NAS_ROOT}', 'PREFIX', 1, 0, 'M3Y-2B-F1 isolated only', 1, 1);
  INSERT INTO data_file_resources
    (project_id, original_name, file_kind, mime_type, size_bytes, storage_uri, logical_path,
     storage_provider, checksum, source_type, source_state, source_missing_count,
     version_no, process_status, review_status, confidence_level, created_by, updated_by)
  VALUES
    (${M3XQ_PROJECT_ID}, 'fixture-1.txt', 'DOCUMENT', 'text/plain', 41,
     'nas://${M3XQ_NAS_ROOT}/fixture-1.txt', 'fixture-1.txt', 'NAS', '${CHECKSUM_1}',
     'NAS_SCAN', 'SOURCE_ACTIVE', 0, 'V1', 'PROCESSED', 'APPROVED', 'HIGH', 1, 1),
    (${M3XQ_PROJECT_ID}, 'fixture-2.txt', 'DOCUMENT', 'text/plain', 41,
     'nas://${M3XQ_NAS_ROOT}/fixture-2.txt', 'fixture-2.txt', 'NAS', '${CHECKSUM_2}',
     'NAS_SCAN', 'SOURCE_ACTIVE', 0, 'V1', 'PROCESSED', 'APPROVED', 'HIGH', 1, 1),
    (${M3XQ_PROJECT_ID}, 'fixture-3.txt', 'DOCUMENT', 'text/plain', 41,
     'nas://${M3XQ_NAS_ROOT}/fixture-3.txt', 'fixture-3.txt', 'NAS', '${CHECKSUM_3}',
     'NAS_SCAN', 'SOURCE_ACTIVE', 0, 'V1', 'PROCESSED', 'APPROVED', 'HIGH', 1, 1);
" >/dev/null
pass "M3X-Q 三个可读夹具只写入候选 schema"

M3XQ_JOB_COUNT_BEFORE="$(candidate_exec "SELECT COUNT(1) FROM data_objectification_jobs WHERE job_name='M3X-Q smoke background queue' AND deleted=0;")"
M3XQ_LOG="${TMP_DIR}/m3xq-positive.log"
if env -u DB_CONTAINER -u DB_NAME -u DB_USER -u DB_PASSWORD \
  BASE_URL="${BASE_URL}" INT_BE1_STATE_FILE="${STATE_FILE}" \
  bash scripts/dev/check-m3xq-objectification-background-queue.sh >"${M3XQ_LOG}" 2>&1 \
  && grep -Fq 'PASS=43 FAIL=0' "${M3XQ_LOG}"; then
  pass "M3X-Q 只传候选 BASE_URL 后自动绑定候选库并通过 43/0"
else
  fail "M3X-Q 候选自动绑定正向回归失败"
fi
M3XQ_JOB_COUNT_AFTER="$(candidate_exec "SELECT COUNT(1) FROM data_objectification_jobs WHERE job_name='M3X-Q smoke background queue' AND deleted=0;")"
M3XQ_OBJECTIFIED="$(candidate_exec "
  SELECT COUNT(1)
  FROM data_file_object_versions version
  JOIN data_file_resources file ON file.id=version.file_id
  WHERE file.project_id=${M3XQ_PROJECT_ID}
    AND version.active=1 AND version.deleted=0 AND version.storage_state='OBJECT_STORED';
")"
if [[ "${M3XQ_JOB_COUNT_AFTER}" -gt "${M3XQ_JOB_COUNT_BEFORE}" && "${M3XQ_OBJECTIFIED}" == "3" ]]; then
  pass "M3X-Q job/item/object 生命周期只发生在候选 schema"
else
  fail "M3X-Q 候选生命周期证据异常"
fi
assert_formal_unchanged "M3X-Q 正向回归"

if restore_candidate && curl -fsS "${BASE_URL}/actuator/health" >/dev/null; then
  pass "候选已恢复原始配置并更新受控状态文件 PID"
else
  fail "候选原始配置恢复失败"
fi
docker stop "${MINIO_CONTAINER}" >/dev/null
MINIO_STARTED=false
find "${M3XQ_SOURCE_DIR}" -type f -delete
rmdir "${M3XQ_SOURCE_DIR}"
assert_formal_unchanged "一次性 MinIO 与夹具清理后"

if docker exec -e MYSQL_PWD="${CANDIDATE_PASSWORD}" "${CANDIDATE_DB_CONTAINER}" \
  mysql --default-character-set=utf8mb4 -u"${CANDIDATE_USER}" -N -B \
    "${CANDIDATE_SCHEMA}" -e 'SELECT 1;' >/dev/null 2>&1 \
  && ! docker exec -e MYSQL_PWD="${CANDIDATE_PASSWORD}" "${CANDIDATE_DB_CONTAINER}" \
    mysql --default-character-set=utf8mb4 -u"${CANDIDATE_USER}" -N -B \
      "${CANDIDATE_FORMAL_SCHEMA}" -e 'SELECT 1;' >/dev/null 2>&1; then
  pass "候选受限账号只能访问候选 schema"
else
  fail "候选受限账号权限边界异常"
fi

printf '\nM3Y-2B-F1 result: PASS=%s FAIL=%s\n' "${PASS}" "${FAIL}"
if [[ "${FAIL}" -ne 0 ]]; then
  exit 1
fi
