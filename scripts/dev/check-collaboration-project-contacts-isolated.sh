#!/usr/bin/env bash
# Collaboration project-contacts isolated candidate gate.
#
# Owns one run-id-labelled MySQL 8.4 container, one 18184 Java candidate and
# one 15174 Vite UI process. Unknown listeners are reported and never killed.
# Formal 8080/database state is read only and fingerprinted before and after.
set -euo pipefail
set +x
umask 077

ROOT_DIR="$(cd "$(dirname "$0")/../.." && pwd)"
MODE="${1:-run}"
APP_JAR="${APP_JAR:-${ROOT_DIR}/backend/delivery-app/target/delivery-app-1.0.0-SNAPSHOT.jar}"
MIGRATION_DIR="${ROOT_DIR}/backend/delivery-app/src/main/resources/db/migration"
LATEST_MIGRATION_VERSION="$(
  find "${MIGRATION_DIR}" -maxdepth 1 -type f -name 'V*.sql' -print \
    | sed -nE 's#^.*/V([0-9]+)__.*#\1#p' \
    | sort -n \
    | tail -n 1
)"
MYSQL_IMAGE="${MYSQL_IMAGE:-mysql:8.4}"
CANDIDATE_PORT="${CANDIDATE_PORT:-18184}"
DB_PORT="${DB_PORT:-13326}"
FRONTEND_PORT="${FRONTEND_PORT:-15174}"
BASE_URL="http://127.0.0.1:${CANDIDATE_PORT}"
COLLAB_ORIGIN="http://127.0.0.1:${FRONTEND_PORT}"
DATAHUB_REVIEW_ORIGIN="${DATAHUB_REVIEW_ORIGIN:-http://127.0.0.1:15175}"
FORMAL_DB_CONTAINER="${FORMAL_DB_CONTAINER:-delivery-mysql}"
FORMAL_DB_NAME="${FORMAL_DB_NAME:-delivery_platform}"
FORMAL_COLLAB_BASE_URL="${FORMAL_COLLAB_BASE_URL:-https://collab.zhuoyusmart.top}"
FORMAL_ROLLBACK_DIR="${FORMAL_ROLLBACK_DIR:-${HOME}/.zhuoyu-delivery/releases/collab-chat-context-v77-20260730-132758}"
FORMAL_ROLLBACK_SCRIPT_SHA="${FORMAL_ROLLBACK_SCRIPT_SHA:-2c483849840f257c4dbc9e3441da8fba14ad16974e0097c423d9a5415fadcf3a}"
FORMAL_ROLLBACK_JAR_SHA="${FORMAL_ROLLBACK_JAR_SHA:-258da7666dc5d185b9696fec480ecdabd9ba59ab066b82075214dbd1a6bfb6da}"
RUN_BUILD_GATES="${RUN_BUILD_GATES:-true}"
REVIEW_HOLD_SECONDS="${REVIEW_HOLD_SECONDS:-0}"
RUN_ID="$(date +%Y%m%d%H%M%S)_$$_$(openssl rand -hex 5)"
SAFE_RUN_ID="${RUN_ID//[^A-Za-z0-9]/}"
SHORT_ID="$(printf '%s' "${RUN_ID}" | shasum -a 256 | cut -c1-12)"
DB_PREFIX="delivery_platform_collab_contacts_"
DB_NAME="${DB_PREFIX}fresh_${SHORT_ID}"
UPGRADE_DB_NAME="${DB_PREFIX}upgrade_${SHORT_ID}"
DB_USER="cc_$(printf '%s' "${RUN_ID}" | shasum -a 256 | cut -c1-20)"
DB_PASSWORD="$(openssl rand -hex 24)"
DB_ROOT_PASSWORD="$(openssl rand -hex 24)"
CONTAINER_NAME="zhuoyu-collab-contacts-${SHORT_ID}"
CONTAINER_LABEL_KEY="com.zhuoyu.acceptance.run-id"
CONTAINER_PURPOSE_KEY="com.zhuoyu.acceptance.purpose"
CONTAINER_PURPOSE="collaboration-project-contacts"
RUNTIME_DIR="/tmp/zhuoyu-collab-contacts-${SAFE_RUN_ID}"
STATE_FILE="${RUNTIME_DIR}/owned-state.json"
LOG_FILE="${RUNTIME_DIR}/candidate.log"
FRONTEND_LOG_FILE="${RUNTIME_DIR}/frontend.log"
CREDENTIALS_FILE="${RUNTIME_DIR}/credentials.json"
CONTRACT_STATE_FILE="${RUNTIME_DIR}/contract-state.json"
SESSION_SECRETS_FILE="${RUNTIME_DIR}/session-secrets.list"
GENERATED_SECRETS_FILE="${RUNTIME_DIR}/generated-secrets.list"
HOOK_FILE="${RUNTIME_DIR}/permission-hook.sh"
HOOK_ENV_FILE="${RUNTIME_DIR}/permission-hook.env"
SNAPSHOT_FILE="${RUNTIME_DIR}/business-snapshot.txt"
FORMAL_APP_FINGERPRINT_BEFORE=""
FORMAL_SCHEMA_FINGERPRINT_BEFORE=""
FORMAL_ACTIVITY_FINGERPRINT_BEFORE=""
FORMAL_MARKER_COUNT_BEFORE=""
FORMAL_STATIC_FINGERPRINT_BEFORE=""
FORMAL_ROLLBACK_FINGERPRINT_BEFORE=""
FORMAL_MARKER_PREFIX="contacts_${SHORT_ID}"
FORMAL_MESSAGE_SENTINEL="CONTACTS${SAFE_RUN_ID}"
FORMAL_DB_ROOT_PASSWORD=""
CANDIDATE_PID=""
CANDIDATE_START_INDEX=0
FRONTEND_PID=""
CONTAINER_STARTED="false"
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

die() {
  fail "$1"
  exit 1
}

usage() {
  cat <<'USAGE'
Usage:
  scripts/dev/check-collaboration-project-contacts-isolated.sh

Optional:
  APP_JAR=/absolute/path/to/delivery-app.jar
  MYSQL_IMAGE=mysql:8.4
  RUN_BUILD_GATES=true
  REVIEW_HOLD_SECONDS=0
  FORMAL_DB_CONTAINER=delivery-mysql
  FORMAL_DB_NAME=delivery_platform

Fixed candidate boundary:
  backend   127.0.0.1:18184
  MySQL 8.4 127.0.0.1:13326
  frontend  127.0.0.1:15174

Static guard test (no build/network/process/database access):
  scripts/dev/check-collaboration-project-contacts-isolated.sh --self-test

Formal static and rollback readiness (read only):
  scripts/dev/check-collaboration-project-contacts-isolated.sh --formal-readiness-only
USAGE
}

listener_pid() {
  lsof -nP -tiTCP:"$1" -sTCP:LISTEN 2>/dev/null | head -n 1 || true
}

safe_process_name() {
  local pid="$1"
  ps -p "${pid}" -o comm= 2>/dev/null | tr -d '\r\n' || true
}

valid_schema_name() {
  [[ "$1" =~ ^delivery_platform_collab_contacts_[A-Za-z0-9_]+$ ]]
}

valid_candidate_ports() {
  [[ "${CANDIDATE_PORT}" == "18184" \
    && "${DB_PORT}" == "13326" \
    && "${FRONTEND_PORT}" == "15174" ]]
}

process_has_marker() {
  local pid="$1"
  local marker="$2"
  PID_VALUE="${pid}" EXPECTED_MARKER="${marker}" python3 - <<'PY'
import os
import shlex
import subprocess

try:
    command = subprocess.check_output(
        ["ps", "-p", os.environ["PID_VALUE"], "-o", "command="],
        text=True,
    ).strip()
except Exception:
    raise SystemExit(1)
tokens = shlex.split(command)
raise SystemExit(0 if os.environ["EXPECTED_MARKER"] in tokens else 1)
PY
}

process_jar_path() {
  local pid="$1"
  PID_VALUE="${pid}" python3 - <<'PY'
import os
import shlex
import subprocess

try:
    command = subprocess.check_output(
        ["ps", "-p", os.environ["PID_VALUE"], "-o", "command="],
        text=True,
    ).strip()
    tokens = shlex.split(command)
    index = tokens.index("-jar")
    print(tokens[index + 1])
except Exception:
    raise SystemExit(1)
PY
}

container_env_value() {
  local container="$1"
  local key="$2"
  docker inspect "${container}" --format '{{json .Config.Env}}' \
    | ENV_KEY="${key}" python3 -c '
import json, os, sys
prefix = os.environ["ENV_KEY"] + "="
for value in json.load(sys.stdin):
    if value.startswith(prefix):
        print(value[len(prefix):])
        break
'
}

owned_container() {
  [[ "$(docker inspect "${CONTAINER_NAME}" \
    --format "{{index .Config.Labels \"${CONTAINER_LABEL_KEY}\"}}" \
    2>/dev/null || true)" == "${RUN_ID}" \
    && "$(docker inspect "${CONTAINER_NAME}" \
      --format "{{index .Config.Labels \"${CONTAINER_PURPOSE_KEY}\"}}" \
      2>/dev/null || true)" == "${CONTAINER_PURPOSE}" ]]
}

write_state() {
  local temporary="${STATE_FILE}.tmp"
  jq -n \
    --arg runId "${RUN_ID}" \
    --arg container "${CONTAINER_NAME}" \
    --arg database "${DB_NAME}" \
    --arg upgradeDatabase "${UPGRADE_DB_NAME}" \
    --arg databaseUser "${DB_USER}" \
    --argjson candidatePid "${CANDIDATE_PID:-0}" \
    --argjson frontendPid "${FRONTEND_PID:-0}" \
    '{
      runId: $runId,
      container: $container,
      database: $database,
      upgradeDatabase: $upgradeDatabase,
      databaseUser: $databaseUser,
      candidatePid: $candidatePid,
      frontendPid: $frontendPid
    }' >"${temporary}"
  chmod 600 "${temporary}"
  mv -f "${temporary}" "${STATE_FILE}"
}

state_matches_run() {
  [[ -f "${STATE_FILE}" && ! -L "${STATE_FILE}" ]] || return 1
  RUN_ID_EXPECTED="${RUN_ID}" \
  CONTAINER_EXPECTED="${CONTAINER_NAME}" \
  DB_EXPECTED="${DB_NAME}" \
  UPGRADE_DB_EXPECTED="${UPGRADE_DB_NAME}" \
  DB_USER_EXPECTED="${DB_USER}" \
  STATE_FILE_TO_CHECK="${STATE_FILE}" \
    python3 - <<'PY'
import json
import os
import stat

path = os.environ["STATE_FILE_TO_CHECK"]
info = os.lstat(path)
if (
    not stat.S_ISREG(info.st_mode)
    or info.st_uid != os.getuid()
    or info.st_mode & 0o077
):
    raise SystemExit(1)
with open(path, encoding="utf-8") as handle:
    state = json.load(handle)
expected = {
    "runId": os.environ["RUN_ID_EXPECTED"],
    "container": os.environ["CONTAINER_EXPECTED"],
    "database": os.environ["DB_EXPECTED"],
    "upgradeDatabase": os.environ["UPGRADE_DB_EXPECTED"],
    "databaseUser": os.environ["DB_USER_EXPECTED"],
}
raise SystemExit(
    0 if all(state.get(key) == value for key, value in expected.items())
    and isinstance(state.get("candidatePid"), int)
    and isinstance(state.get("frontendPid"), int)
    else 1
)
PY
}

db_root_exec() {
  MYSQL_PWD="${DB_ROOT_PASSWORD}" docker exec -i -e MYSQL_PWD \
    "${CONTAINER_NAME}" mysql --default-character-set=utf8mb4 \
    -uroot -N -B -e "$1"
}

db_exec() {
  local database="$1"
  local sql="$2"
  MYSQL_PWD="${DB_ROOT_PASSWORD}" docker exec -i -e MYSQL_PWD \
    "${CONTAINER_NAME}" mysql --default-character-set=utf8mb4 \
    -uroot -N -B "${database}" -e "${sql}"
}

formal_db_exec() {
  local sql="$1"
  MYSQL_PWD="${FORMAL_DB_ROOT_PASSWORD}" docker exec -i -e MYSQL_PWD \
    "${FORMAL_DB_CONTAINER}" mysql --default-character-set=utf8mb4 \
    -uroot -N -B "${FORMAL_DB_NAME}" -e "${sql}"
}

health_state() {
  local port="$1"
  if curl -fsS --connect-timeout 2 --max-time 5 \
    "http://127.0.0.1:${port}/actuator/health" 2>/dev/null \
    | python3 -c '
import json, sys
try:
    ok = json.load(sys.stdin).get("status") == "UP"
except Exception:
    ok = False
raise SystemExit(0 if ok else 1)
'; then
    printf 'UP'
  else
    printf 'DOWN'
  fi
}

formal_app_fingerprint() {
  local pid jar hash health
  pid="$(listener_pid 8080)"
  jar=""
  hash=""
  health="$(health_state 8080)"
  if [[ "${pid}" =~ ^[1-9][0-9]*$ ]]; then
    jar="$(process_jar_path "${pid}" 2>/dev/null || true)"
    if [[ "${jar}" == /* && -f "${jar}" && ! -L "${jar}" ]]; then
      hash="$(shasum -a 256 "${jar}" | awk '{print $1}')"
    fi
  fi
  printf '%s|%s|%s' "${pid}" "${hash}" "${health}"
}

formal_static_manifest() {
  local index_sha assets asset asset_sha
  index_sha="$(
    curl -fsS --connect-timeout 5 --max-time 20 \
      "${FORMAL_COLLAB_BASE_URL}/" \
      | shasum -a 256 \
      | awk '{print $1}'
  )" || return 1
  [[ "${index_sha}" =~ ^[0-9a-f]{64}$ ]] || return 1
  assets="$(
    curl -fsS --connect-timeout 5 --max-time 20 \
      "${FORMAL_COLLAB_BASE_URL}/" \
      | rg -o '/assets/[^" ]+\.(js|css)' \
      | sort -u
  )" || return 1
  [[ -n "${assets}" ]] || return 1
  printf 'index|%s\n' "${index_sha}"
  while IFS= read -r asset; do
    [[ "${asset}" =~ ^/assets/[A-Za-z0-9._-]+\.(js|css)$ ]] || return 1
    asset_sha="$(
      curl -fsS --connect-timeout 5 --max-time 20 \
        "${FORMAL_COLLAB_BASE_URL}${asset}" \
        | shasum -a 256 \
        | awk '{print $1}'
    )" || return 1
    [[ "${asset_sha}" =~ ^[0-9a-f]{64}$ ]] || return 1
    printf '%s|%s\n' "${asset}" "${asset_sha}"
  done <<<"${assets}"
}

formal_static_fingerprint() {
  local manifest
  manifest="$(formal_static_manifest)" || return 1
  printf '%s' "${manifest}" | shasum -a 256 | awk '{print $1}'
}

formal_rollback_fingerprint() {
  local rollback_script rollback_jar rollback_plist script_sha jar_sha plist_sha
  rollback_script="${FORMAL_ROLLBACK_DIR}/rollback.sh"
  rollback_jar="${FORMAL_ROLLBACK_DIR}/backup/formal-before.jar"
  rollback_plist="${FORMAL_ROLLBACK_DIR}/staged/com.zhuoyu.datahub.backend.rollback.plist"
  [[ -f "${rollback_script}" && ! -L "${rollback_script}" \
    && -f "${rollback_jar}" && ! -L "${rollback_jar}" \
    && -f "${rollback_plist}" && ! -L "${rollback_plist}" ]] || return 1
  bash -n "${rollback_script}" || return 1
  plutil -lint "${rollback_plist}" >/dev/null || return 1
  script_sha="$(shasum -a 256 "${rollback_script}" | awk '{print $1}')"
  jar_sha="$(shasum -a 256 "${rollback_jar}" | awk '{print $1}')"
  plist_sha="$(shasum -a 256 "${rollback_plist}" | awk '{print $1}')"
  [[ "${script_sha}" == "${FORMAL_ROLLBACK_SCRIPT_SHA}" \
    && "${jar_sha}" == "${FORMAL_ROLLBACK_JAR_SHA}" \
    && "${plist_sha}" =~ ^[0-9a-f]{64}$ ]] || return 1
  printf '%s|%s|%s' "${script_sha}" "${jar_sha}" "${plist_sha}" \
    | shasum -a 256 \
    | awk '{print $1}'
}

formal_schema_fingerprint() {
  formal_db_exec "
    SELECT SHA2(COALESCE(GROUP_CONCAT(
      CONCAT_WS('|', installed_rank, version, script, checksum, success)
      ORDER BY installed_rank SEPARATOR '||'
    ), ''), 256)
    FROM flyway_schema_history
    WHERE version IS NOT NULL;
  "
}

formal_activity_fingerprint() {
  local rows table exists row
  rows=""
  for table in \
    collab_project_members \
    collab_conversations \
    collab_conversation_participants \
    collab_messages \
    collab_message_mentions \
    collab_conversation_read_positions \
    collab_message_notification_outbox \
    collab_message_notification_sources \
    collab_audit_logs \
    core_audit_logs; do
    exists="$(formal_db_exec "
      SELECT COUNT(*)
      FROM information_schema.tables
      WHERE table_schema=DATABASE() AND table_name='${table}';
    ")"
    if [[ "${exists}" == "1" ]]; then
      row="$(formal_db_exec "
        SELECT CONCAT(COUNT(*), ':', COALESCE(MAX(id), 0))
        FROM \`${table}\`;
      ")"
    else
      row="absent"
    fi
    rows+="${table}:${row}|"
  done
  printf '%s' "${rows}" | shasum -a 256 | awk '{print $1}'
}

formal_candidate_marker_count() {
  formal_db_exec "
    SELECT
      (SELECT COUNT(*) FROM core_users
        WHERE LEFT(username, ${#FORMAL_MARKER_PREFIX})='${FORMAL_MARKER_PREFIX}')
      + (SELECT COUNT(*) FROM core_projects
        WHERE LEFT(code, ${#FORMAL_MARKER_PREFIX})='${FORMAL_MARKER_PREFIX}')
      + (SELECT COUNT(*) FROM collab_messages
        WHERE LEFT(body_text, ${#FORMAL_MESSAGE_SENTINEL})='${FORMAL_MESSAGE_SENTINEL}');
  "
}

wait_for_mysql() {
  for _ in {1..120}; do
    if db_root_exec "SELECT 1;" >/dev/null 2>&1; then
      return 0
    fi
    sleep 1
  done
  return 1
}

wait_for_health() {
  for _ in {1..180}; do
    if [[ "$(health_state "${CANDIDATE_PORT}")" == "UP" ]]; then
      return 0
    fi
    if [[ -n "${CANDIDATE_PID}" ]] \
      && ! kill -0 "${CANDIDATE_PID}" >/dev/null 2>&1; then
      return 1
    fi
    sleep 1
  done
  return 1
}

wait_for_frontend() {
  for _ in {1..120}; do
    if curl -fsS --connect-timeout 1 --max-time 3 \
      "${COLLAB_ORIGIN}/" >/dev/null 2>&1; then
      return 0
    fi
    if [[ -n "${FRONTEND_PID}" ]] \
      && ! kill -0 "${FRONTEND_PID}" >/dev/null 2>&1; then
      return 1
    fi
    sleep 1
  done
  return 1
}

stop_owned_pid() {
  local pid="$1"
  local marker="$2"
  local port="$3"
  [[ "${pid}" =~ ^[1-9][0-9]*$ ]] || return 0
  kill -0 "${pid}" >/dev/null 2>&1 || return 0
  if ! process_has_marker "${pid}" "${marker}"; then
    fail "PID ${pid} 缺少本批 run-id 标记；拒绝终止未知进程"
    return 1
  fi
  local listener
  listener="$(listener_pid "${port}")"
  if [[ -n "${listener}" && "${listener}" != "${pid}" ]]; then
    fail "端口 ${port} 已由 PID ${listener} 接管；拒绝终止任何进程"
    return 1
  fi
  kill "${pid}" >/dev/null 2>&1 || true
  for _ in {1..40}; do
    if ! kill -0 "${pid}" >/dev/null 2>&1; then
      wait "${pid}" 2>/dev/null || true
      return 0
    fi
    sleep 0.25
  done
  kill -9 "${pid}" >/dev/null 2>&1 || true
  wait "${pid}" 2>/dev/null || true
}

stop_candidate() {
  local pid="${CANDIDATE_PID:-}"
  if stop_owned_pid \
    "${pid}" "-Dcollab.contacts.run-id=${RUN_ID}" "${CANDIDATE_PORT}"; then
    CANDIDATE_PID=""
    write_state
    return 0
  fi
  return 1
}

stop_frontend() {
  local pid="${FRONTEND_PID:-}"
  if stop_owned_pid \
    "${pid}" "collab-contacts-${RUN_ID}" "${FRONTEND_PORT}"; then
    FRONTEND_PID=""
    write_state
    return 0
  fi
  return 1
}

cleanup() {
  local exit_code="${1:-$?}"
  local formal_activity_after formal_marker_count_after
  trap - EXIT INT TERM
  set +e
  set +x

  local cleanup_authorized="false"
  if state_matches_run; then
    cleanup_authorized="true"
  else
    fail "0600 状态文件与本批 run-id/资源身份不匹配；拒绝自动清理"
    exit_code=1
  fi

  if [[ "${cleanup_authorized}" == "true" ]]; then
    stop_frontend || exit_code=1
    stop_candidate || exit_code=1
  fi

  if [[ "${cleanup_authorized}" == "true" ]] \
    && docker inspect "${CONTAINER_NAME}" >/dev/null 2>&1; then
    if owned_container; then
      docker rm -f "${CONTAINER_NAME}" >/dev/null 2>&1 || exit_code=1
      CONTAINER_STARTED="false"
    else
      fail "MySQL 容器标签与本批 run-id 不匹配；拒绝清理未知容器"
      exit_code=1
    fi
  fi

  if [[ -n "${FORMAL_APP_FINGERPRINT_BEFORE}" ]]; then
    if [[ "$(formal_app_fingerprint)" == "${FORMAL_APP_FINGERPRINT_BEFORE}" ]]; then
      pass "正式 8080、JAR 与健康状态前后不变"
    else
      fail "正式 8080、JAR 或健康状态发生变化"
      exit_code=1
    fi
    if [[ "$(formal_schema_fingerprint)" == "${FORMAL_SCHEMA_FINGERPRINT_BEFORE}" ]]; then
      pass "正式 Flyway 历史前后不变"
    else
      fail "正式 Flyway 历史发生变化"
      exit_code=1
    fi
    formal_marker_count_after="$(formal_candidate_marker_count 2>/dev/null || true)"
    if [[ "${FORMAL_MARKER_COUNT_BEFORE}" == "0" \
      && "${formal_marker_count_after}" == "0" ]]; then
      pass "正式数据库未出现本批用户、项目或消息标识"
    else
      fail "正式数据库出现本批候选标识或标识检查失败"
      exit_code=1
    fi
    formal_activity_after="$(formal_activity_fingerprint 2>/dev/null || true)"
    if [[ ! "${formal_activity_after}" =~ ^[0-9a-f]{64}$ ]]; then
      fail "正式协同业务高水位复核失败"
      exit_code=1
    elif [[ "${formal_activity_after}" == "${FORMAL_ACTIVITY_FINGERPRINT_BEFORE}" ]]; then
      pass "正式协同业务高水位前后不变"
    else
      pass "正式协同业务高水位存在并发变化；本批唯一标识仍为零命中"
    fi
    if [[ "$(formal_static_fingerprint)" == "${FORMAL_STATIC_FINGERPRINT_BEFORE}" ]]; then
      pass "正式 Collaboration 静态制品前后不变"
    else
      fail "正式 Collaboration 静态制品发生变化或无法读取"
      exit_code=1
    fi
    if [[ "$(formal_rollback_fingerprint)" == "${FORMAL_ROLLBACK_FINGERPRINT_BEFORE}" ]]; then
      pass "正式后端回滚脚本、旧 JAR 与 LaunchAgent 制品前后可复核"
    else
      fail "正式后端回滚制品发生变化或校验失败"
      exit_code=1
    fi
  fi

  if [[ "${cleanup_authorized}" == "true" \
    && "${RUNTIME_DIR}" == "/tmp/zhuoyu-collab-contacts-${SAFE_RUN_ID}" \
    && -d "${RUNTIME_DIR}" \
    && ! -L "${RUNTIME_DIR}" ]]; then
    rm -rf -- "${RUNTIME_DIR}" || exit_code=1
  fi
  if [[ -n "$(listener_pid "${CANDIDATE_PORT}")" \
    || -n "$(listener_pid "${DB_PORT}")" \
    || -n "$(listener_pid "${FRONTEND_PORT}")" ]]; then
    fail "候选端口清理后仍有监听；不会终止未知进程"
    exit_code=1
  else
    pass "18184、13326、15174 与本批临时凭据已精确清理"
  fi

  printf '\nCOLLABORATION-PROJECT-CONTACTS isolated result: PASS=%s FAIL=%s\n' \
    "${PASS}" "${FAIL}"
  [[ "${FAIL}" -eq 0 ]] || exit_code=1
  exit "${exit_code}"
}

self_test() {
  valid_candidate_ports || die "self-test: fixed candidate ports drifted"
  valid_schema_name "delivery_platform_collab_contacts_test" \
    || die "self-test: valid schema prefix was rejected"
  ! valid_schema_name "delivery_platform" \
    || die "self-test: formal schema was accepted"
  ! valid_schema_name "delivery_platform_collab_contacts_bad-name" \
    || die "self-test: unsafe schema name was accepted"
  [[ "${DB_USER}" != "root" && "${DB_USER}" =~ ^cc_[0-9a-f]{20}$ ]] \
    || die "self-test: random non-root account format drifted"
  for required in \
    'delivery.asset.job-worker.enabled=false' \
    'delivery.asset.nas-scan-patrol.enabled=false' \
    'delivery.storage.objectification.queue-worker.enabled=false' \
    'delivery.storage.objectification.autopilot.enabled=false' \
    'delivery.collaboration.messaging.notifications.worker-enabled=false' \
    'delivery.bim-lw.activation.worker=false' \
    'delivery.bim-lw.activation.retry=false'; do
    rg -Fq "${required}" "$0" \
      || die "self-test: worker shutdown gate missing: ${required}"
  done
  rg -Fq "\"${CONTAINER_LABEL_KEY}\"" "$0" \
    || die "self-test: run-id container label gate is missing"
  rg -Fq '"${pid}" "collab-contacts-${RUN_ID}" "${FRONTEND_PORT}"' "$0" \
    || die "self-test: frontend run-id process marker is missing"
  rg -Fq '"${listener}" "-Dcollab.contacts.run-id=${RUN_ID}"' "$0" \
    || die "self-test: Java listener run-id adoption guard is missing"
  rg -Fq 'exec env SPRING_PROFILES_ACTIVE=preprod' "$0" \
    || die "self-test: candidate Java process is not exec-owned"
  rg -Fq 'wait "${pid}" 2>/dev/null || true' "$0" \
    || die "self-test: candidate child reaping is missing"
  rg -Fq 'candidate-${CANDIDATE_START_INDEX}.log' "$0" \
    || die "self-test: migration phases do not use isolated logs"
  rg -Fq 'GENERATED_SECRETS_FILE="${RUNTIME_DIR}/generated-secrets.list"' "$0" \
    || die "self-test: generated secret ledger is missing"
  rg -Fq '"${RUNTIME_DIR}"/candidate-*.log' "$0" \
    || die "self-test: all candidate phase logs are not scanned"
  ! rg -q 'tail -[0-9]+ .*LOG_FILE.*>&2' "$0" \
    || die "self-test: raw startup logs may expose generated secrets"
  rg -Fq 'LATEST_MIGRATION_VERSION' "$0" \
    || die "self-test: current latest migration gate is missing"
  rg -Fq 'ALTER DATABASE \`${DB_NAME}\`' "$0" \
    || die "self-test: platform database collation normalization is missing"
  rg -Fq 'delivery.cors.allowed-origins=${COLLAB_ORIGIN}' "$0" \
    || die "self-test: exact candidate Origin allow-list is missing"
  rg -Fq 'formal_candidate_marker_count' "$0" \
    || die "self-test: candidate marker zero-write attribution is missing"
  rg -Fq 'formal_activity_fingerprint' "$0" \
    || die "self-test: concurrent formal activity attribution is missing"
  rg -Fq 'formal_static_fingerprint' "$0" \
    || die "self-test: formal Collaboration static fingerprint is missing"
  rg -Fq 'formal_rollback_fingerprint' "$0" \
    || die "self-test: formal rollback artifact verification is missing"
  rg -Fq '"${messages}" == "1"' "$0" \
    || die "self-test: exact message/outbox idempotency assertion is missing"
  rg -Fq 'candidate fixture entry role' "$0" \
    || die "self-test: isolated workspace entry role fixture is missing"
  [[ "$(rg -Foc 'candidate fixture reconciliation role' "$0")" -ge 2 ]] \
    || die "self-test: reconciliation observer role fixture is missing"
  [[ "$(rg -Foc 'candidate fixture project discussion' "$0")" -ge 2 ]] \
    || die "self-test: project discussion fixture is missing"
  pass "fixed ports, schema/account, worker shutdown and ownership guards are present"
  printf '\nCOLLABORATION-PROJECT-CONTACTS isolated self-test: PASS=%s FAIL=%s\n' \
    "${PASS}" "${FAIL}"
}

if [[ "${MODE}" == "--help" ]]; then
  usage
  exit 0
fi
if [[ "${MODE}" == "--self-test" ]]; then
  [[ "$#" -eq 1 ]] || {
    usage >&2
    exit 2
  }
  self_test
  exit 0
fi
if [[ "${MODE}" == "--formal-readiness-only" ]]; then
  [[ "$#" -eq 1 ]] || {
    usage >&2
    exit 2
  }
  formal_static_manifest >/dev/null \
    || die "正式 Collaboration 静态制品无法读取"
  [[ "$(formal_static_fingerprint)" =~ ^[0-9a-f]{64}$ ]] \
    || die "正式 Collaboration 静态制品指纹无效"
  [[ "$(formal_rollback_fingerprint)" =~ ^[0-9a-f]{64}$ ]] \
    || die "正式后端回滚制品校验失败"
  pass "正式 Collaboration 静态制品与后端回滚制品只读校验通过"
  printf '\nCOLLABORATION-PROJECT-CONTACTS formal readiness: PASS=%s FAIL=%s\n' \
    "${PASS}" "${FAIL}"
  exit 0
fi
[[ "${MODE}" == "run" && "$#" -eq 0 ]] || {
  usage >&2
  exit 2
}
[[ "${LATEST_MIGRATION_VERSION}" =~ ^[1-9][0-9]*$ ]] \
  || die "无法从仓库迁移目录读取当前最高版本"

for command in corepack curl docker htpasswd jq lsof openssl python3 rg \
  shasum java; do
  command -v "${command}" >/dev/null 2>&1 \
    || die "缺少隔离验收依赖：${command}"
done
valid_candidate_ports \
  || die "候选端口必须固定为 18184、13326 和 15174"
valid_schema_name "${DB_NAME}" && valid_schema_name "${UPGRADE_DB_NAME}" \
  || die "候选 schema 不符合 delivery_platform_collab_contacts_ 前缀"
[[ "${DB_USER}" != "root" ]] || die "候选应用账号禁止使用 root"
[[ "${REVIEW_HOLD_SECONDS}" =~ ^[0-9]+$ \
  && "${REVIEW_HOLD_SECONDS}" -le 600 ]] \
  || die "REVIEW_HOLD_SECONDS 只允许 0–600 秒"

for port in "${CANDIDATE_PORT}" "${DB_PORT}" "${FRONTEND_PORT}"; do
  occupied_pid="$(listener_pid "${port}")"
  if [[ -n "${occupied_pid}" ]]; then
    fail "端口 ${port} 已被 PID ${occupied_pid} ($(safe_process_name "${occupied_pid}")) 占用；本脚本不会终止它"
    exit 1
  fi
done
pass "18184、13326、15174 均空闲，未触碰未知进程"

if [[ "${RUN_BUILD_GATES}" == "true" ]]; then
  (
    cd "${ROOT_DIR}/backend"
    ./mvnw -pl delivery-app -am clean test
    ./mvnw -pl delivery-app -am package -DskipTests
  ) >/dev/null || die "后端完整测试或统一 JAR 构建失败"
  (
    cd "${ROOT_DIR}/packages/platform-contracts"
    corepack pnpm test
    corepack pnpm typecheck
  ) >/dev/null || die "共享契约测试或类型检查失败"
  (
    cd "${ROOT_DIR}/collaboration-frontend"
    corepack pnpm test
    corepack pnpm typecheck
    VITE_DATAHUB_BASE_URL=https://datahub.zhuoyusmart.top/ \
      corepack pnpm build
  ) >/dev/null || die "Collaboration 测试、类型检查或生产构建失败"
  pass "后端、共享契约与 Collaboration 完整构建门禁通过"
elif [[ "${RUN_BUILD_GATES}" != "false" ]]; then
  die "RUN_BUILD_GATES 只允许 true 或 false"
fi
[[ -f "${APP_JAR}" && ! -L "${APP_JAR}" ]] \
  || die "统一候选 JAR 不存在或不是普通文件：${APP_JAR}"

docker inspect "${FORMAL_DB_CONTAINER}" >/dev/null 2>&1 \
  || die "正式数据库容器不存在，无法建立只读指纹"
FORMAL_DB_ROOT_PASSWORD="$(
  container_env_value "${FORMAL_DB_CONTAINER}" MYSQL_ROOT_PASSWORD
)"
[[ -n "${FORMAL_DB_ROOT_PASSWORD}" ]] \
  || die "无法安全读取正式数据库容器的运行时凭据"
FORMAL_APP_FINGERPRINT_BEFORE="$(formal_app_fingerprint)"
FORMAL_SCHEMA_FINGERPRINT_BEFORE="$(formal_schema_fingerprint)"
FORMAL_ACTIVITY_FINGERPRINT_BEFORE="$(formal_activity_fingerprint)"
FORMAL_MARKER_COUNT_BEFORE="$(formal_candidate_marker_count)"
FORMAL_STATIC_FINGERPRINT_BEFORE="$(formal_static_fingerprint)"
FORMAL_ROLLBACK_FINGERPRINT_BEFORE="$(formal_rollback_fingerprint)"
[[ "${FORMAL_APP_FINGERPRINT_BEFORE}" =~ ^[1-9][0-9]*\|[0-9a-f]{64}\|UP$ \
  && "${FORMAL_SCHEMA_FINGERPRINT_BEFORE}" =~ ^[0-9a-f]{64}$ \
  && "${FORMAL_ACTIVITY_FINGERPRINT_BEFORE}" =~ ^[0-9a-f]{64}$ \
  && "${FORMAL_MARKER_COUNT_BEFORE}" == "0" \
  && "${FORMAL_STATIC_FINGERPRINT_BEFORE}" =~ ^[0-9a-f]{64}$ \
  && "${FORMAL_ROLLBACK_FINGERPRINT_BEFORE}" =~ ^[0-9a-f]{64}$ ]] \
  || die "正式 8080/Flyway/协同高水位/静态制品/回滚制品只读指纹不可用"
pass "正式环境、静态制品与回滚制品只读指纹已在创建候选资源前冻结"

mkdir -p "${RUNTIME_DIR}"
chmod 700 "${RUNTIME_DIR}"
: >"${SESSION_SECRETS_FILE}"
chmod 600 "${SESSION_SECRETS_FILE}"
: >"${GENERATED_SECRETS_FILE}"
chmod 600 "${GENERATED_SECRETS_FILE}"
printf '%s\n' \
  "${DB_PASSWORD}" \
  "${DB_ROOT_PASSWORD}" \
  "${FORMAL_DB_ROOT_PASSWORD}" \
  >>"${GENERATED_SECRETS_FILE}"
write_state
trap 'cleanup $?' EXIT
trap 'cleanup 130' INT
trap 'cleanup 143' TERM

docker run -d --rm \
  --name "${CONTAINER_NAME}" \
  --label "${CONTAINER_LABEL_KEY}=${RUN_ID}" \
  --label "${CONTAINER_PURPOSE_KEY}=${CONTAINER_PURPOSE}" \
  -e "MYSQL_ROOT_PASSWORD=${DB_ROOT_PASSWORD}" \
  -e "MYSQL_DATABASE=${DB_NAME}" \
  -e "MYSQL_USER=${DB_USER}" \
  -e "MYSQL_PASSWORD=${DB_PASSWORD}" \
  -p "127.0.0.1:${DB_PORT}:3306" \
  "${MYSQL_IMAGE}" >/dev/null \
  || die "无法启动本批 MySQL 8.4 容器"
CONTAINER_STARTED="true"
write_state
owned_container || die "MySQL 容器 run-id 标签不匹配"
wait_for_mysql || die "MySQL 8.4 隔离容器未就绪"
MYSQL_VERSION="$(db_root_exec "SELECT VERSION();")"
[[ "${MYSQL_VERSION}" == 8.4.* ]] \
  || die "隔离数据库不是 MySQL 8.4：${MYSQL_VERSION}"
docker inspect "${CONTAINER_NAME}" --format '{{json .HostConfig.PortBindings}}' \
  | DB_PORT="${DB_PORT}" python3 -c '
import json, os, sys
bindings = json.load(sys.stdin).get("3306/tcp") or []
assert bindings == [{"HostIp": "127.0.0.1", "HostPort": os.environ["DB_PORT"]}]
' || die "MySQL 必须仅映射 127.0.0.1:13326"

db_root_exec "
  ALTER DATABASE \`${DB_NAME}\`
    CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci;
  CREATE DATABASE \`${UPGRADE_DB_NAME}\`
    CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci;
  CREATE DATABASE \`delivery_platform\`
    CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci;
  GRANT ALL PRIVILEGES ON \`${UPGRADE_DB_NAME}\`.* TO '${DB_USER}'@'%';
" >/dev/null
APP_IDENTITY="$(
  MYSQL_PWD="${DB_PASSWORD}" docker exec -i -e MYSQL_PWD \
    "${CONTAINER_NAME}" mysql -u"${DB_USER}" -N -B "${DB_NAME}" \
    -e "SELECT CURRENT_USER();"
)"
[[ "${APP_IDENTITY}" == "${DB_USER}@%" ]] \
  || die "候选应用账号身份异常"
if MYSQL_PWD="${DB_PASSWORD}" docker exec -i -e MYSQL_PWD \
  "${CONTAINER_NAME}" mysql -u"${DB_USER}" -N -B delivery_platform \
  -e "SELECT 1;" >/dev/null 2>&1; then
  die "候选应用账号能够读取隔离容器中的正式 schema 名称"
fi
pass "MySQL 8.4 仅监听 loopback，随机非 root 账号只获两份候选 schema 权限"

candidate_properties() {
  local database="$1"
  local target="${2:-}"
  local target_property=""
  local jwt_secret
  local cursor_secret
  if [[ -n "${target}" ]]; then
    target_property="spring.flyway.target=${target}"
  fi
  jwt_secret="$(openssl rand -hex 32)"
  cursor_secret="$(openssl rand -hex 32)"
  printf '%s\n' "${jwt_secret}" "${cursor_secret}" \
    >>"${GENERATED_SECRETS_FILE}"
  cat >"${RUNTIME_DIR}/candidate.properties" <<EOF
server.port=${CANDIDATE_PORT}
spring.datasource.url=jdbc:mysql://127.0.0.1:${DB_PORT}/${database}?useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=UTC&characterEncoding=utf8
spring.datasource.username=${DB_USER}
spring.datasource.password=${DB_PASSWORD}
spring.flyway.enabled=true
spring.flyway.clean-disabled=true
spring.flyway.validate-on-migrate=true
${target_property}
spring.task.scheduling.enabled=false
delivery.security.jwt.secret=${jwt_secret}
delivery.cors.allowed-origins=${COLLAB_ORIGIN},${DATAHUB_REVIEW_ORIGIN}
delivery.asset.job-worker.enabled=false
delivery.asset.nas-scan-patrol.enabled=false
delivery.storage.objectification.queue-worker.enabled=false
delivery.storage.objectification.autopilot.enabled=false
delivery.storage.minio.enabled=false
delivery.storage.s3-compatible.enabled=false
delivery.notification.data-steward.enabled=false
delivery.mobile.enabled=false
delivery.collaboration.public-base-url=${COLLAB_ORIGIN}
delivery.collaboration.viewer-cookie-secure=false
delivery.collaboration.viewer-enabled=false
delivery.collaboration.external-members-enabled=false
delivery.collaboration.team-management-enabled=false
delivery.collaboration.business-writes-enabled=false
delivery.collaboration.model-mutations-enabled=false
delivery.collaboration.asset-share-enabled=false
delivery.collaboration.model-upload.enabled=false
delivery.collaboration.model-upload-cleanup.enabled=false
delivery.collaboration.legacy-file-access.enabled=false
delivery.collaboration.legacy-workspace-header-enabled=false
delivery.collaboration.messaging.enabled=true
delivery.collaboration.messaging.cursor-secret=${cursor_secret}
delivery.collaboration.messaging.cursor-version=contacts-v1
delivery.collaboration.messaging.notifications.enabled=true
delivery.collaboration.messaging.notifications.worker-enabled=false
delivery.remote-download.enabled=false
delivery.feishu.bitable.enabled=false
delivery.bim-lw.activation.worker=false
delivery.bim-lw.activation.retry=false
EOF
  chmod 600 "${RUNTIME_DIR}/candidate.properties"
}

start_candidate() {
  local database="$1"
  local target="${2:-}"
  local listener
  CANDIDATE_START_INDEX=$((CANDIDATE_START_INDEX + 1))
  LOG_FILE="${RUNTIME_DIR}/candidate-${CANDIDATE_START_INDEX}.log"
  candidate_properties "${database}" "${target}"
  : >"${LOG_FILE}"
  chmod 600 "${LOG_FILE}"
  (
    exec env SPRING_PROFILES_ACTIVE=preprod \
      java "-Dcollab.contacts.run-id=${RUN_ID}" \
      -Djava.io.tmpdir="${RUNTIME_DIR}" \
      -Ddelivery.local-minio-env-file="${RUNTIME_DIR}/no-formal-minio.env" \
      -jar "${APP_JAR}" \
      --spring.config.additional-location="file:${RUNTIME_DIR}/candidate.properties"
  ) >>"${LOG_FILE}" 2>&1 &
  CANDIDATE_PID=$!
  write_state
  wait_for_health || {
    die "18184 preprod 候选启动失败；原始日志不会输出，以免泄露本批密钥"
  }
  listener="$(listener_pid "${CANDIDATE_PORT}")"
  [[ "${listener}" =~ ^[1-9][0-9]*$ ]] \
    || die "18184 没有可识别的监听 PID"
  if [[ "${listener}" != "${CANDIDATE_PID}" ]]; then
    process_has_marker \
      "${listener}" "-Dcollab.contacts.run-id=${RUN_ID}" \
      || die "18184 由不属于本批的进程接管"
    CANDIDATE_PID="${listener}"
    write_state
  fi
  process_has_marker \
    "${CANDIDATE_PID}" "-Dcollab.contacts.run-id=${RUN_ID}" \
    || die "候选进程缺少本批 run-id 标记"
}

start_candidate "${UPGRADE_DB_NAME}" 77
V77_STATE="$(db_exec "${UPGRADE_DB_NAME}" "
  SELECT CONCAT(
    SUM(version='77' AND success=1), ':',
    SUM(version='78' AND success=1), ':',
    SUM(success=0), ':',
    MAX(CAST(version AS UNSIGNED))
  )
  FROM flyway_schema_history WHERE version IS NOT NULL;
")"
[[ "${V77_STATE}" == "1:0:0:77" ]] \
  || die "V77 停点迁移异常：${V77_STATE}"
stop_candidate || die "无法按精确 PID 停止 V77 候选"

start_candidate "${UPGRADE_DB_NAME}"
UPGRADE_STATE="$(db_exec "${UPGRADE_DB_NAME}" "
  SELECT CONCAT(
    SUM(version='77' AND success=1), ':',
    SUM(version='78' AND success=1), ':',
    SUM(success=0), ':',
    MAX(CAST(version AS UNSIGNED))
  )
  FROM flyway_schema_history WHERE version IS NOT NULL;
")"
[[ "${UPGRADE_STATE}" == "1:1:0:${LATEST_MIGRATION_VERSION}" ]] \
  || die "V77→V${LATEST_MIGRATION_VERSION} 升级迁移异常：${UPGRADE_STATE}"
stop_candidate || die "无法按精确 PID 停止 V${LATEST_MIGRATION_VERSION} 升级候选"
pass "MySQL 8.4 V77→V${LATEST_MIGRATION_VERSION} 升级链通过"

start_candidate "${DB_NAME}"
FRESH_STATE="$(db_exec "${DB_NAME}" "
  SELECT CONCAT(
    SUM(version='78' AND success=1), ':',
    SUM(success=0), ':',
    MAX(CAST(version AS UNSIGNED))
  )
  FROM flyway_schema_history WHERE version IS NOT NULL;
")"
[[ "${FRESH_STATE}" == "1:0:${LATEST_MIGRATION_VERSION}" ]] \
  || die "fresh V1→V${LATEST_MIGRATION_VERSION} 迁移异常：${FRESH_STATE}"
pass "MySQL 8.4 fresh V1→V${LATEST_MIGRATION_VERSION} 迁移链通过"

VITE_BIN="${ROOT_DIR}/collaboration-frontend/node_modules/vite/bin/vite.js"
[[ -f "${VITE_BIN}" ]] || die "Collaboration Vite 依赖未安装"
(
  cd "${ROOT_DIR}/collaboration-frontend"
  exec env \
    VITE_API_PROXY_TARGET="${BASE_URL}" \
    VITE_COLLABORATION_ORIGIN="${COLLAB_ORIGIN}" \
    node "--title=collab-contacts-${RUN_ID}" "${VITE_BIN}" \
      --host 127.0.0.1 --port "${FRONTEND_PORT}" --strictPort
) >"${FRONTEND_LOG_FILE}" 2>&1 &
FRONTEND_PID=$!
write_state
wait_for_frontend || {
  die "15174 Collaboration 候选页面启动失败；原始日志不会输出，以免泄露本批密钥"
}
[[ "$(listener_pid "${FRONTEND_PORT}")" == "${FRONTEND_PID}" ]] \
  || die "15174 监听 PID 与本批前端 PID 不一致"
process_has_marker "${FRONTEND_PID}" "collab-contacts-${RUN_ID}" \
  || die "15174 前端进程缺少本批 run-id 标记"
pass "18184 preprod 后端与 15174 Collaboration 页面均健康"

PASSWORD_HASH() {
  local password="$1"
  local value
  value="$(printf '%s\n' "${password}" \
    | htpasswd -inBC 10 '' | cut -d: -f2 | tr -d '\r\n')"
  printf '{bcrypt}%s' "${value}"
}

PREFIX="${FORMAL_MARKER_PREFIX}"
ROLE_NO_SEND="${PREFIX}_nosend"
ROLE_NO_CHAT="${PREFIX}_nochat"
ALPHA_USER="${PREFIX}_alpha"
BRAVO_USER="${PREFIX}_bravo"
NO_SEND_USER="${PREFIX}_requester"
NO_CHAT_USER="${PREFIX}_nochat"
EXTERNAL_USER="${PREFIX}_external"
DISABLED_USER="${PREFIX}_disabled"
DELTA_USER="${PREFIX}_delta"
PROJECT_A_CODE="${PREFIX}_pa"
PROJECT_B_CODE="${PREFIX}_pb"
ALPHA_PASSWORD="$(openssl rand -hex 20)"
NO_SEND_PASSWORD="$(openssl rand -hex 20)"
ALPHA_HASH="$(PASSWORD_HASH "${ALPHA_PASSWORD}")"
NO_SEND_HASH="$(PASSWORD_HASH "${NO_SEND_PASSWORD}")"
RANDOM_HASH="$(PASSWORD_HASH "$(openssl rand -hex 20)")"

FULL_ROLE_ID="$(db_exec "${DB_NAME}" "
  SELECT role.id
  FROM core_roles role
  JOIN core_role_permissions assignment
    ON assignment.role_id=role.id AND assignment.deleted=0
  JOIN core_permissions permission
    ON permission.id=assignment.permission_id AND permission.deleted=0
  WHERE role.code='DELIVERY_ENGINEER'
    AND role.template_status='ACTIVE'
    AND role.deleted=0
    AND permission.code IN (
      'CORE_PROJECT_SWITCH',
      'COLLAB:ENTER:PROJECT',
      'TEAM:VIEW:PROJECT',
      'CHAT:VIEW:PROJECT',
      'CHAT:SEND:PROJECT',
      'CHAT:MENTION:PROJECT'
    )
  GROUP BY role.id
  HAVING COUNT(DISTINCT permission.code)=6
  LIMIT 1;
")"
[[ "${FULL_ROLE_ID}" =~ ^[1-9][0-9]*$ ]] \
  || die "候选缺少具备项目切换、COLLAB、TEAM 和 CHAT 的 DELIVERY_ENGINEER 模板"

db_exec "${DB_NAME}" "
  INSERT INTO core_roles (
    code, name, description, template_type, template_status,
    is_protected, sort_order, deleted
  ) VALUES
    ('${ROLE_NO_SEND}', 'Contacts no send', 'candidate only',
      'LEGACY', 'ACTIVE', 0, 9999, 0),
    ('${ROLE_NO_CHAT}', 'Contacts no chat', 'candidate only',
      'LEGACY', 'ACTIVE', 0, 9998, 0);
  SET @role_no_send=(SELECT id FROM core_roles WHERE code='${ROLE_NO_SEND}');
  SET @role_no_chat=(SELECT id FROM core_roles WHERE code='${ROLE_NO_CHAT}');
  INSERT INTO core_role_permissions (
    role_id, permission_id, data_scope, deleted
  )
  SELECT @role_no_send, permission.id, 'PROJECT', 0
  FROM core_permissions permission
  WHERE permission.code IN (
    'CORE_PROJECT_SWITCH', 'COLLAB:ENTER:PROJECT',
    'TEAM:VIEW:PROJECT', 'CHAT:VIEW:PROJECT'
  ) AND permission.deleted=0;
  INSERT INTO core_role_permissions (
    role_id, permission_id, data_scope, deleted
  )
  SELECT @role_no_chat, permission.id, 'PROJECT', 0
  FROM core_permissions permission
  WHERE permission.code IN (
    'CORE_PROJECT_SWITCH', 'COLLAB:ENTER:PROJECT', 'TEAM:VIEW:PROJECT'
  ) AND permission.deleted=0;

  INSERT INTO core_users (
    username, password_hash, display_name, status,
    auth_version, account_type, deleted
  ) VALUES
    ('${ALPHA_USER}', '${ALPHA_HASH}', 'Contacts Alpha', 'ACTIVE', 1, 'COMPANY', 0),
    ('${BRAVO_USER}', '${RANDOM_HASH}', 'Contacts Bravo', 'ACTIVE', 1, 'COMPANY', 0),
    ('${NO_SEND_USER}', '${NO_SEND_HASH}', 'Contacts Requester No Send', 'ACTIVE', 1, 'COMPANY', 0),
    ('${NO_CHAT_USER}', '${RANDOM_HASH}', 'Contacts Target No Chat', 'ACTIVE', 1, 'COMPANY', 0),
    ('${EXTERNAL_USER}', '${RANDOM_HASH}', 'Contacts External', 'ACTIVE', 1, 'COMPANY', 0),
    ('${DISABLED_USER}', '${RANDOM_HASH}', 'Contacts Disabled', 'DISABLED', 1, 'COMPANY', 0),
    ('${DELTA_USER}', '${RANDOM_HASH}', 'Contacts Delta', 'ACTIVE', 1, 'COMPANY', 0);
  INSERT INTO core_projects (
    code, name, industry_type, asset_status, asset_source, status, deleted
  ) VALUES
    ('${PROJECT_A_CODE}', 'Contacts Project A', 'TEST', 'ACTIVE', 'CANDIDATE', 'ACTIVE', 0),
    ('${PROJECT_B_CODE}', 'Contacts Project B', 'TEST', 'ACTIVE', 'CANDIDATE', 'ACTIVE', 0);
  SET @alpha=(SELECT id FROM core_users WHERE username='${ALPHA_USER}');
  SET @bravo=(SELECT id FROM core_users WHERE username='${BRAVO_USER}');
  SET @requester=(SELECT id FROM core_users WHERE username='${NO_SEND_USER}');
  SET @no_chat=(SELECT id FROM core_users WHERE username='${NO_CHAT_USER}');
  SET @external=(SELECT id FROM core_users WHERE username='${EXTERNAL_USER}');
  SET @disabled=(SELECT id FROM core_users WHERE username='${DISABLED_USER}');
  SET @delta=(SELECT id FROM core_users WHERE username='${DELTA_USER}');
  SET @project_a=(SELECT id FROM core_projects WHERE code='${PROJECT_A_CODE}');
  SET @project_b=(SELECT id FROM core_projects WHERE code='${PROJECT_B_CODE}');
  SET @role_no_send=(SELECT id FROM core_roles WHERE code='${ROLE_NO_SEND}');
  SET @role_no_chat=(SELECT id FROM core_roles WHERE code='${ROLE_NO_CHAT}');
  INSERT INTO core_user_project_roles (
    user_id, project_id, role_id, grant_source, deleted
  ) VALUES
    (@alpha, @project_a, ${FULL_ROLE_ID}, 'MANUAL', 0),
    (@alpha, @project_b, ${FULL_ROLE_ID}, 'MANUAL', 0),
    (@bravo, @project_a, ${FULL_ROLE_ID}, 'MANUAL', 0),
    (@requester, @project_a, @role_no_send, 'MANUAL', 0),
    (@no_chat, @project_a, @role_no_chat, 'MANUAL', 0),
    (@delta, @project_b, ${FULL_ROLE_ID}, 'MANUAL', 0);
  INSERT INTO collab_project_spaces (project_id, status, initialized_by)
  VALUES (@project_a, 'ACTIVE', @alpha), (@project_b, 'ACTIVE', @alpha);
  INSERT INTO collab_roles (
    project_id, code, name, description, role_type, status, created_by
  ) VALUES
    (@project_a, 'PARTICIPANT', '项目参与人',
      'candidate fixture entry role', 'SYSTEM', 'ACTIVE', @alpha),
    (@project_b, 'PARTICIPANT', '项目参与人',
      'candidate fixture entry role', 'SYSTEM', 'ACTIVE', @alpha),
    (@project_a, 'OBSERVER', '只读观察者',
      'candidate fixture reconciliation role', 'SYSTEM', 'ACTIVE', @alpha),
    (@project_b, 'OBSERVER', '只读观察者',
      'candidate fixture reconciliation role', 'SYSTEM', 'ACTIVE', @alpha);
  INSERT INTO collab_project_members (
    public_id, project_id, user_id, member_type, status,
    auth_version, messaging_episode, messaging_episode_started_at,
    messaging_episode_auth_version, invited_by
  ) VALUES
    (CONCAT('mbr_', LOWER(HEX(RANDOM_BYTES(16)))), @project_a, @alpha,
      'INTERNAL', 'ACTIVE', 1, 1, CURRENT_TIMESTAMP(6), 1, @alpha),
    (CONCAT('mbr_', LOWER(HEX(RANDOM_BYTES(16)))), @project_b, @alpha,
      'INTERNAL', 'ACTIVE', 1, 1, CURRENT_TIMESTAMP(6), 1, @alpha),
    (CONCAT('mbr_', LOWER(HEX(RANDOM_BYTES(16)))), @project_a, @bravo,
      'INTERNAL', 'ACTIVE', 1, 1, CURRENT_TIMESTAMP(6), 1, @alpha),
    (CONCAT('mbr_', LOWER(HEX(RANDOM_BYTES(16)))), @project_a, @requester,
      'INTERNAL', 'ACTIVE', 1, 1, CURRENT_TIMESTAMP(6), 1, @alpha),
    (CONCAT('mbr_', LOWER(HEX(RANDOM_BYTES(16)))), @project_a, @no_chat,
      'INTERNAL', 'ACTIVE', 1, 1, CURRENT_TIMESTAMP(6), 1, @alpha),
    (CONCAT('mbr_', LOWER(HEX(RANDOM_BYTES(16)))), @project_a, @external,
      'EXTERNAL', 'ACTIVE', 1, 1, CURRENT_TIMESTAMP(6), 1, @alpha),
    (CONCAT('mbr_', LOWER(HEX(RANDOM_BYTES(16)))), @project_a, @disabled,
      'INTERNAL', 'DISABLED', 1, 1, CURRENT_TIMESTAMP(6), 1, @alpha),
    (CONCAT('mbr_', LOWER(HEX(RANDOM_BYTES(16)))), @project_b, @delta,
      'INTERNAL', 'ACTIVE', 1, 1, CURRENT_TIMESTAMP(6), 1, @alpha);
  SET @participant_a=(
    SELECT id FROM collab_roles
    WHERE project_id=@project_a AND code='PARTICIPANT'
  );
  SET @participant_b=(
    SELECT id FROM collab_roles
    WHERE project_id=@project_b AND code='PARTICIPANT'
  );
  INSERT INTO collab_member_roles (
    project_id, member_id, role_id, assigned_by
  )
  SELECT member.project_id,
         member.id,
         CASE
           WHEN member.project_id=@project_a THEN @participant_a
           ELSE @participant_b
         END,
         @alpha
  FROM collab_project_members member
  WHERE member.project_id IN (@project_a, @project_b);
  INSERT IGNORE INTO collab_conversations (
    public_id, project_id, conversation_type, discussion_marker,
    status, created_by_member_id
  )
  SELECT CONCAT('cnv_', LOWER(HEX(RANDOM_BYTES(16)))),
         member.project_id,
         'PROJECT_DISCUSSION',
         1,
         'ACTIVE',
         member.id
  FROM collab_project_members member
  WHERE member.user_id=@alpha
    AND member.project_id IN (@project_a, @project_b)
    AND member.member_type='INTERNAL'
    AND member.status='ACTIVE'
    /* candidate fixture project discussion */;
" >/dev/null

PROJECT_A_ID="$(db_exec "${DB_NAME}" \
  "SELECT id FROM core_projects WHERE code='${PROJECT_A_CODE}';")"
PROJECT_B_ID="$(db_exec "${DB_NAME}" \
  "SELECT id FROM core_projects WHERE code='${PROJECT_B_CODE}';")"
BRAVO_USER_ID="$(db_exec "${DB_NAME}" \
  "SELECT id FROM core_users WHERE username='${BRAVO_USER}';")"
BRAVO_MEMBER_ID="$(db_exec "${DB_NAME}" "
  SELECT member.public_id
  FROM collab_project_members member
  WHERE member.project_id=${PROJECT_A_ID}
    AND member.user_id=${BRAVO_USER_ID};
")"
DELTA_MEMBER_ID="$(db_exec "${DB_NAME}" "
  SELECT member.public_id
  FROM collab_project_members member
  JOIN core_users user ON user.id=member.user_id
  WHERE member.project_id=${PROJECT_B_ID}
    AND user.username='${DELTA_USER}';
")"
[[ "${PROJECT_A_ID}" =~ ^[1-9][0-9]*$ \
  && "${PROJECT_B_ID}" =~ ^[1-9][0-9]*$ \
  && "${BRAVO_MEMBER_ID}" == mbr_* \
  && "${DELTA_MEMBER_ID}" == mbr_* ]] \
  || die "通讯录隔离夹具创建失败"

SENTINEL="${FORMAL_MESSAGE_SENTINEL}"
jq -n \
  --arg baseUrl "${BASE_URL}" \
  --arg origin "${COLLAB_ORIGIN}" \
  --arg alphaUser "${ALPHA_USER}" \
  --arg alphaPassword "${ALPHA_PASSWORD}" \
  --arg noSendUser "${NO_SEND_USER}" \
  --arg noSendPassword "${NO_SEND_PASSWORD}" \
  --arg crossProjectTarget "${DELTA_MEMBER_ID}" \
  --arg sentinel "${SENTINEL}" \
  --argjson projectA "${PROJECT_A_ID}" \
  --argjson projectB "${PROJECT_B_ID}" \
  '{
    baseUrl: $baseUrl,
    origin: $origin,
    projectA: $projectA,
    projectB: $projectB,
    users: {
      alpha: {username: $alphaUser, password: $alphaPassword},
      noSend: {username: $noSendUser, password: $noSendPassword}
    },
    expected: {
      self: "Contacts Alpha",
      available: "Contacts Bravo",
      noChat: "Contacts Target No Chat",
      external: "Contacts External",
      disabled: "Contacts Disabled",
      crossProjectTarget: $crossProjectTarget,
      sentinel: $sentinel
    }
  }' >"${CREDENTIALS_FILE}"
chmod 600 "${CREDENTIALS_FILE}"
unset ALPHA_PASSWORD NO_SEND_PASSWORD ALPHA_HASH NO_SEND_HASH RANDOM_HASH

cat >"${HOOK_ENV_FILE}" <<EOF
RUN_ID='${RUN_ID}'
CONTAINER_NAME='${CONTAINER_NAME}'
DB_NAME='${DB_NAME}'
DB_ROOT_PASSWORD='${DB_ROOT_PASSWORD}'
PROJECT_A_ID='${PROJECT_A_ID}'
BRAVO_USER_ID='${BRAVO_USER_ID}'
FULL_ROLE_ID='${FULL_ROLE_ID}'
CONTRACT_STATE_FILE='${CONTRACT_STATE_FILE}'
SNAPSHOT_FILE='${SNAPSHOT_FILE}'
CONTAINER_LABEL_KEY='${CONTAINER_LABEL_KEY}'
CONTAINER_PURPOSE_KEY='${CONTAINER_PURPOSE_KEY}'
CONTAINER_PURPOSE='${CONTAINER_PURPOSE}'
EOF
chmod 600 "${HOOK_ENV_FILE}"
cat >"${HOOK_FILE}" <<'HOOK'
#!/usr/bin/env bash
set -euo pipefail
set +x
umask 077

ENV_FILE="$(cd "$(dirname "$0")" && pwd)/permission-hook.env"
[[ -f "${ENV_FILE}" && ! -L "${ENV_FILE}" ]] || exit 1
# shellcheck disable=SC1090
source "${ENV_FILE}"

[[ "$(docker inspect "${CONTAINER_NAME}" \
  --format "{{index .Config.Labels \"${CONTAINER_LABEL_KEY}\"}}" \
  2>/dev/null || true)" == "${RUN_ID}" ]] || exit 1
[[ "$(docker inspect "${CONTAINER_NAME}" \
  --format "{{index .Config.Labels \"${CONTAINER_PURPOSE_KEY}\"}}" \
  2>/dev/null || true)" == "${CONTAINER_PURPOSE}" ]] || exit 1
[[ "${DB_NAME}" =~ ^delivery_platform_collab_contacts_[A-Za-z0-9_]+$ ]] \
  || exit 1
[[ "${PROJECT_A_ID}" =~ ^[1-9][0-9]*$ \
  && "${BRAVO_USER_ID}" =~ ^[1-9][0-9]*$ \
  && "${FULL_ROLE_ID}" =~ ^[1-9][0-9]*$ ]] || exit 1

db() {
  MYSQL_PWD="${DB_ROOT_PASSWORD}" docker exec -i -e MYSQL_PWD \
    "${CONTAINER_NAME}" mysql --default-character-set=utf8mb4 \
    -uroot -N -B "${DB_NAME}" -e "$1"
}

conversation_id() {
  [[ -f "${CONTRACT_STATE_FILE}" && ! -L "${CONTRACT_STATE_FILE}" ]] || exit 1
  python3 - "${CONTRACT_STATE_FILE}" <<'PY'
import json, sys
with open(sys.argv[1], encoding="utf-8") as handle:
    value = json.load(handle).get("conversationId", "")
if not isinstance(value, str) or not value.startswith("cnv_"):
    raise SystemExit(1)
print(value)
PY
}

snapshot() {
  local public_id numeric_id
  public_id="$(conversation_id)"
  numeric_id="$(db "
    SELECT id FROM collab_conversations
    WHERE project_id=${PROJECT_A_ID} AND public_id='${public_id}';
  ")"
  [[ "${numeric_id}" =~ ^[1-9][0-9]*$ ]] || exit 1
  db "
    SELECT CONCAT_WS('|',
      conversation.last_sequence,
      COALESCE(UNIX_TIMESTAMP(conversation.last_message_at), 0),
      (SELECT COUNT(*) FROM collab_conversation_participants
        WHERE project_id=${PROJECT_A_ID} AND conversation_id=${numeric_id}),
      (SELECT COUNT(*) FROM collab_messages
        WHERE project_id=${PROJECT_A_ID} AND conversation_id=${numeric_id}),
      (SELECT COUNT(*) FROM collab_message_mentions
        WHERE project_id=${PROJECT_A_ID} AND conversation_id=${numeric_id}),
      (SELECT COUNT(*) FROM collab_conversation_read_positions
        WHERE project_id=${PROJECT_A_ID} AND conversation_id=${numeric_id}),
      (SELECT COUNT(*) FROM collab_message_notification_outbox
        WHERE project_id=${PROJECT_A_ID} AND conversation_id=${numeric_id}),
      (SELECT COALESCE(SUM(message_count), 0)
        FROM collab_message_notification_outbox
        WHERE project_id=${PROJECT_A_ID} AND conversation_id=${numeric_id}),
      (SELECT COUNT(*) FROM collab_message_notification_sources source
        JOIN collab_message_notification_outbox outbox
          ON outbox.id=source.outbox_id
        JOIN collab_messages message
          ON message.project_id=source.project_id
         AND message.id=source.message_id
        WHERE outbox.project_id=${PROJECT_A_ID}
          AND outbox.conversation_id=${numeric_id}
          AND source.message_id=outbox.latest_message_id
          AND message.conversation_id=${numeric_id})
    )
    FROM collab_conversations conversation
    WHERE conversation.project_id=${PROJECT_A_ID}
      AND conversation.id=${numeric_id};
  "
}

case "${1:-}" in
  assert-isolated)
    [[ "$(db "SELECT DATABASE();")" == "${DB_NAME}" ]]
    ;;
  assert-outbox)
    value="$(snapshot)"
    IFS='|' read -r _ _ _ messages _ _ outbox message_count sources <<<"${value}"
    [[ "${messages}" == "1" \
      && "${outbox}" == "1" \
      && "${message_count}" == "1" \
      && "${sources}" == "1" ]]
    ;;
  snapshot)
    snapshot >"${SNAPSHOT_FILE}"
    chmod 600 "${SNAPSHOT_FILE}"
    ;;
  revoke)
    db "
      UPDATE core_user_project_roles
      SET deleted=1
      WHERE user_id=${BRAVO_USER_ID}
        AND project_id=${PROJECT_A_ID}
        AND role_id=${FULL_ROLE_ID}
        AND deleted=0;
    " >/dev/null
    [[ "$(db "
      SELECT COUNT(*) FROM core_user_project_roles
      WHERE user_id=${BRAVO_USER_ID}
        AND project_id=${PROJECT_A_ID}
        AND deleted=0;
    ")" == "0" ]]
    ;;
  assert-zero-write)
    [[ -f "${SNAPSHOT_FILE}" && ! -L "${SNAPSHOT_FILE}" ]]
    [[ "$(snapshot)" == "$(cat "${SNAPSHOT_FILE}")" ]]
    ;;
  restore)
    db "
      UPDATE core_user_project_roles
      SET deleted=0
      WHERE user_id=${BRAVO_USER_ID}
        AND project_id=${PROJECT_A_ID}
        AND role_id=${FULL_ROLE_ID};
    " >/dev/null
    [[ "$(db "
      SELECT COUNT(*) FROM core_user_project_roles
      WHERE user_id=${BRAVO_USER_ID}
        AND project_id=${PROJECT_A_ID}
        AND role_id=${FULL_ROLE_ID}
        AND deleted=0;
    ")" == "1" ]]
    ;;
  *)
    exit 2
    ;;
esac
HOOK
chmod 700 "${HOOK_FILE}"

ACK_ISOLATED_CANDIDATE=YES \
BASE_URL="${BASE_URL}" \
COLLAB_ORIGIN="${COLLAB_ORIGIN}" \
CONTACTS_CREDENTIALS_FILE="${CREDENTIALS_FILE}" \
CONTACTS_STATE_FILE="${CONTRACT_STATE_FILE}" \
CONTACTS_SESSION_SECRETS_FILE="${SESSION_SECRETS_FILE}" \
CONTACTS_MUTATION_HOOK="${HOOK_FILE}" \
  "${ROOT_DIR}/scripts/dev/check-collaboration-project-contacts-contract.sh" \
  || die "通讯录、DIRECT 深链、V78 outbox 或撤权零写门禁失败"
pass "通讯录、DIRECT 深链、V78 outbox、撤权零写与 OpenAPI 契约通过"

shopt -s nullglob
CANDIDATE_LOG_FILES=("${RUNTIME_DIR}"/candidate-*.log)
shopt -u nullglob
[[ "${#CANDIDATE_LOG_FILES[@]}" -eq "${CANDIDATE_START_INDEX}" ]] \
  || die "候选阶段日志数量不完整"
ALL_LOG_FILES=("${CANDIDATE_LOG_FILES[@]}" "${FRONTEND_LOG_FILE}")
if grep -Fq "${SENTINEL}" "${ALL_LOG_FILES[@]}"; then
  die "消息正文出现在候选日志"
fi
while IFS= read -r secret; do
  [[ -n "${secret}" ]] || continue
  grep -Fq -- "${secret}" "${ALL_LOG_FILES[@]}" \
    && die "候选生成密钥、密码、Cookie 或 CSRF 出现在日志"
done < <(
  cat "${GENERATED_SECRETS_FILE}"
  jq -r '.users[]?.password // empty' "${CREDENTIALS_FILE}"
  cat "${SESSION_SECRETS_FILE}"
)
if rg -i \
  '(jdbc:mysql://|mysql_root_password|delivery_db_password|nas://|object[_-]?key|bucket[_-]?name)' \
  "${ALL_LOG_FILES[@]}" >/dev/null; then
  die "候选日志包含数据库连接或存储定位信息"
fi
pass "全部候选阶段日志不包含正文、生成密钥、密码、Cookie、CSRF、JDBC 或存储定位信息"

if [[ "${REVIEW_HOLD_SECONDS}" -gt 0 ]]; then
  pass "候选保持 ${REVIEW_HOLD_SECONDS} 秒供本机响应式与键盘复核"
  for ((remaining=REVIEW_HOLD_SECONDS; remaining>0; remaining--)); do
    sleep 1
  done
fi

exit 0
