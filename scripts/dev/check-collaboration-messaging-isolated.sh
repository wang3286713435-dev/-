#!/usr/bin/env bash
# Gate B: retained-candidate acceptance for project messaging.
#
# This script never starts or stops the application. It only accepts the
# retained 127.0.0.1:18184 process when that exact process is bound to the
# dedicated MySQL 8.4 instance on 127.0.0.1:13326. All fixtures are tagged,
# created with one-time passwords, and deleted from the isolated schema on
# exit. A candidate log file owned by the retained process is mandatory so the
# message-body logging negative gate cannot be silently skipped.
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "$0")/../.." && pwd)"
BASE_URL="${BASE_URL:-http://127.0.0.1:18184}"
CANDIDATE_PORT="${CANDIDATE_PORT:-18184}"
DB_HOST="${DB_HOST:-127.0.0.1}"
DB_PORT="${DB_PORT:-13326}"
DB_CONTAINER="${DB_CONTAINER:-zhuoyu-collab-launch-mysql}"
CANDIDATE_LOG_FILE="${CANDIDATE_LOG_FILE:-}"
COLLAB_ORIGIN="${COLLAB_ORIGIN:-https://collab.zhuoyusmart.top}"
RUN_ID="$(date +%Y%m%d%H%M%S)_$$_$(openssl rand -hex 4)"
FIXTURE_PREFIX="gatebmsg_${RUN_ID//[^A-Za-z0-9]/}"
STATE_DIR=""
CREDENTIAL_FILE=""
SESSION_SECRET_FILE=""
WEB_SESSION_IDS_FILE=""
MESSAGE_SENTINEL="GATEBMSG${RUN_ID//[^A-Za-z0-9]/}"

DB_ROOT_PASSWORD=""
DB_NAME=""
CANDIDATE_PID=""
FORMAL_FINGERPRINT_BEFORE=""
LOG_START_BYTES="0"
LOG_IDENTITY_BEFORE=""
PROJECT_A_ID=""
PROJECT_B_ID=""
USER_IDS=""
VIEW_ROLE_ID=""
AUDIT_ROLE_ID=""
FIXTURES_CREATED="false"
CLEANUP_ERROR=0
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

listener_pid() {
  lsof -nP -tiTCP:"$1" -sTCP:LISTEN 2>/dev/null | head -n 1 || true
}

health_state() {
  local port="$1"
  if curl -fsS --connect-timeout 2 --max-time 5 \
    "http://127.0.0.1:${port}/actuator/health" 2>/dev/null \
    | python3 -c '
import json, sys
try:
    healthy = json.load(sys.stdin).get("status") == "UP"
except Exception:
    healthy = False
raise SystemExit(0 if healthy else 1)
'; then
    printf 'UP'
  else
    printf 'DOWN'
  fi
}

log_file_identity() {
  local path="$1"
  if stat -f '%d:%i' "${path}" >/dev/null 2>&1; then
    stat -f '%d:%i' "${path}"
  else
    stat -c '%d:%i' "${path}"
  fi
}

process_writes_file() {
  local pid="$1"
  local path="$2"
  lsof -a -p "${pid}" -Ffan 2>/dev/null \
    | EXPECTED_PATH="${path}" python3 -c '
import os, sys

expected = os.environ["EXPECTED_PATH"]
access = ""
found = False
for raw in sys.stdin:
    line = raw.rstrip("\n")
    if line.startswith("f"):
        access = ""
    elif line.startswith("a"):
        access = line[1:]
    elif line.startswith("n") and line[1:] == expected and access in {"w", "u"}:
        found = True
raise SystemExit(0 if found else 1)
'
}

process_env_value() {
  local pid="$1"
  local key="$2"
  PROCESS_ID="${pid}" ENV_KEY="${key}" python3 - <<'PY'
import os
import shlex
import subprocess

command = subprocess.check_output(
    ["ps", "eww", "-p", os.environ["PROCESS_ID"], "-o", "command="],
    text=True,
).strip()
prefix = os.environ["ENV_KEY"] + "="
for token in shlex.split(command):
    if token.startswith(prefix):
        print(token[len(prefix):])
        break
PY
}

process_env_min_length() {
  local pid="$1"
  local key="$2"
  local minimum="$3"
  PROCESS_ID="${pid}" ENV_KEY="${key}" MINIMUM="${minimum}" python3 - <<'PY'
import os
import shlex
import subprocess
import sys

command = subprocess.check_output(
    ["ps", "eww", "-p", os.environ["PROCESS_ID"], "-o", "command="],
    text=True,
).strip()
prefix = os.environ["ENV_KEY"] + "="
value = next((part[len(prefix):] for part in shlex.split(command)
              if part.startswith(prefix)), "")
sys.exit(0 if len(value.encode("utf-8")) >= int(os.environ["MINIMUM"]) else 1)
PY
}

container_env_value() {
  local key="$1"
  docker inspect "${DB_CONTAINER}" \
    --format '{{json .Config.Env}}' \
    | ENV_KEY="${key}" python3 -c '
import json, os, sys
prefix = os.environ["ENV_KEY"] + "="
for item in json.load(sys.stdin):
    if item.startswith(prefix):
        print(item[len(prefix):])
        break
'
}

db_exec() {
  local sql="$1"
  MYSQL_PWD="${DB_ROOT_PASSWORD}" docker exec -i -e MYSQL_PWD "${DB_CONTAINER}" \
    mysql --default-character-set=utf8mb4 -uroot -N -B "${DB_NAME}" <<<"${sql}"
}

process_jar_path() {
  local pid="$1"
  PROCESS_ID="${pid}" python3 - <<'PY'
import os
import shlex
import subprocess

command = subprocess.check_output(
    ["ps", "eww", "-p", os.environ["PROCESS_ID"], "-o", "command="],
    text=True,
).strip()
tokens = shlex.split(command)
for index, token in enumerate(tokens[:-1]):
    if token == "-jar":
        print(tokens[index + 1])
        break
PY
}

formal_fingerprint() {
  local pid jar_path jar_hash health
  pid="$(listener_pid 8080)"
  jar_path=""
  jar_hash=""
  health="$(health_state 8080)"
  if [[ -n "${pid}" ]]; then
    jar_path="$(process_jar_path "${pid}")"
    if [[ "${jar_path}" == /* && -f "${jar_path}" && ! -L "${jar_path}" ]]; then
      jar_hash="$(shasum -a 256 "${jar_path}" | awk '{print $1}')"
    fi
  fi
  printf '%s|%s|%s' "${pid}" "${jar_hash}" "${health}"
}

password_hash() {
  local password="$1"
  local bcrypt_hash
  bcrypt_hash="$(printf '%s\n' "${password}" \
    | htpasswd -inBC 10 '' | cut -d: -f2 | tr -d '\r\n')"
  printf '{bcrypt}%s' "${bcrypt_hash}"
}

cleanup_fixture_rows() {
  if [[ "${FIXTURES_CREATED}" != "true" || -z "${DB_ROOT_PASSWORD}" || -z "${DB_NAME}" ]]; then
    return 0
  fi

  local table table_list project_ids user_ids fixture_role_ids
  project_ids="${PROJECT_A_ID}${PROJECT_B_ID:+,${PROJECT_B_ID}}"
  if [[ -z "${PROJECT_A_ID}" ]]; then
    if ! project_ids="$(db_exec "
      SELECT GROUP_CONCAT(id ORDER BY id)
      FROM core_projects
      WHERE code LIKE '${FIXTURE_PREFIX}%';
    " 2>/dev/null)"; then
      CLEANUP_ERROR=1
      project_ids=""
    fi
  fi
  if [[ "${project_ids}" =~ ^[0-9]+(,[0-9]+)*$ ]]; then
    if ! table_list="$(db_exec "
      SELECT column_info.table_name
      FROM information_schema.columns column_info
      JOIN information_schema.tables table_info
        ON table_info.table_schema = column_info.table_schema
       AND table_info.table_name = column_info.table_name
      WHERE column_info.table_schema = DATABASE()
        AND column_info.column_name = 'project_id'
        AND table_info.table_type = 'BASE TABLE'
      ORDER BY column_info.table_name;
    " 2>/dev/null)"; then
      CLEANUP_ERROR=1
      table_list=""
    fi
    while IFS= read -r table; do
      [[ "${table}" =~ ^[A-Za-z0-9_]+$ ]] || continue
      if ! db_exec "SET FOREIGN_KEY_CHECKS=0;
        DELETE FROM \`${table}\`
        WHERE project_id IN (${project_ids});
        SET FOREIGN_KEY_CHECKS=1;" >/dev/null 2>&1; then
        CLEANUP_ERROR=1
      fi
    done <<<"${table_list}"
    if ! db_exec "SET FOREIGN_KEY_CHECKS=0;
      DELETE FROM core_projects WHERE id IN (${project_ids});
      SET FOREIGN_KEY_CHECKS=1;" >/dev/null 2>&1; then
      CLEANUP_ERROR=1
    fi
  fi

  user_ids="${USER_IDS}"
  if [[ -z "${user_ids}" ]]; then
    if ! user_ids="$(db_exec "
      SELECT GROUP_CONCAT(id ORDER BY id)
      FROM core_users
      WHERE username LIKE '${FIXTURE_PREFIX}%';
    " 2>/dev/null)"; then
      CLEANUP_ERROR=1
      user_ids=""
    fi
  fi
  if [[ "${user_ids}" =~ ^[0-9]+(,[0-9]+)*$ ]]; then
    if ! db_exec "
      SELECT session_id
      FROM core_user_web_sessions
      WHERE user_id IN (${user_ids})
      ORDER BY session_id;
    " >"${WEB_SESSION_IDS_FILE}" 2>/dev/null; then
      CLEANUP_ERROR=1
      : >"${WEB_SESSION_IDS_FILE}"
    fi
    if ! chmod 600 "${WEB_SESSION_IDS_FILE}"; then
      CLEANUP_ERROR=1
    fi
    while IFS= read -r web_session_id; do
      [[ -z "${web_session_id}" ]] && continue
      if [[ ! "${web_session_id}" =~ ^[A-Za-z0-9_-]{43}$ ]]; then
        CLEANUP_ERROR=1
      fi
    done <"${WEB_SESSION_IDS_FILE}"
    if [[ "${CLEANUP_ERROR}" != "0" ]]; then
      : # Keep deleting fixture-owned rows, but fail the residue gate below.
    fi
    if ! db_exec "SET FOREIGN_KEY_CHECKS=0;
      DELETE nonce
      FROM core_user_web_session_csrf_nonces nonce
      JOIN core_user_web_sessions web_session
        ON web_session.session_id = nonce.session_id
      WHERE web_session.user_id IN (${user_ids});
      DELETE FROM core_user_web_sessions WHERE user_id IN (${user_ids});
      DELETE FROM collab_lobby_sessions WHERE user_id IN (${user_ids});
      DELETE FROM collab_launch_tickets WHERE user_id IN (${user_ids});
      DELETE FROM core_users WHERE id IN (${user_ids});
      SET FOREIGN_KEY_CHECKS=1;" >/dev/null 2>&1; then
      CLEANUP_ERROR=1
    fi
  fi
  if ! fixture_role_ids="$(db_exec "
    SELECT GROUP_CONCAT(id ORDER BY id)
    FROM core_roles
    WHERE code LIKE '${FIXTURE_PREFIX}%';
  " 2>/dev/null)"; then
    CLEANUP_ERROR=1
    fixture_role_ids="${VIEW_ROLE_ID}${AUDIT_ROLE_ID:+,${AUDIT_ROLE_ID}}"
  fi
  if [[ "${fixture_role_ids}" =~ ^[1-9][0-9]*(,[1-9][0-9]*)*$ ]]; then
    if ! db_exec "SET FOREIGN_KEY_CHECKS=0;
      DELETE FROM core_role_permissions WHERE role_id IN (${fixture_role_ids});
      DELETE FROM core_roles WHERE id IN (${fixture_role_ids});
      SET FOREIGN_KEY_CHECKS=1;" >/dev/null 2>&1; then
      CLEANUP_ERROR=1
    fi
  fi
}

cleanup() {
  local exit_code="${1:-$?}"
  local remaining="0" residue_count="0" residue_tables="" table="" state_removed="false"
  trap - EXIT INT TERM
  set +e
  cleanup_fixture_rows

  if [[ -n "${FORMAL_FINGERPRINT_BEFORE}" ]] \
    && [[ "$(formal_fingerprint)" == "${FORMAL_FINGERPRINT_BEFORE}" ]]; then
    pass "正式 8080 进程与健康指纹未变化"
  elif [[ -n "${FORMAL_FINGERPRINT_BEFORE}" ]]; then
    fail "正式 8080 进程或健康指纹发生变化"
    exit_code=1
  fi

  if [[ -n "${CANDIDATE_PID}" ]] \
    && kill -0 "${CANDIDATE_PID}" >/dev/null 2>&1 \
    && [[ "$(listener_pid "${CANDIDATE_PORT}")" == "${CANDIDATE_PID}" ]] \
    && [[ "$(health_state "${CANDIDATE_PORT}")" == 'UP' ]]; then
    pass "验收未停止、替换或损坏 18184 候选进程"
  elif [[ -n "${CANDIDATE_PID}" ]]; then
    fail "18184 候选进程在验收期间发生变化或不再健康"
    exit_code=1
  fi

  if [[ -n "${DB_ROOT_PASSWORD}" && -n "${DB_NAME}" ]]; then
    if ! remaining="$(db_exec "
      SELECT
        (SELECT COUNT(*) FROM core_users WHERE username LIKE '${FIXTURE_PREFIX}%')
        +
        (SELECT COUNT(*) FROM core_projects WHERE code LIKE '${FIXTURE_PREFIX}%')
        +
        (SELECT COUNT(*) FROM core_roles WHERE code LIKE '${FIXTURE_PREFIX}%');
    " 2>/dev/null)"; then
      CLEANUP_ERROR=1
      remaining="1"
    fi
    if [[ "${PROJECT_A_ID}${PROJECT_B_ID:+,${PROJECT_B_ID}}" =~ ^[0-9]+(,[0-9]+)*$ ]]; then
      if ! residue_tables="$(db_exec "
        SELECT column_info.table_name
        FROM information_schema.columns column_info
        JOIN information_schema.tables table_info
          ON table_info.table_schema = column_info.table_schema
         AND table_info.table_name = column_info.table_name
        WHERE column_info.table_schema = DATABASE()
          AND column_info.column_name = 'project_id'
          AND table_info.table_type = 'BASE TABLE'
        ORDER BY column_info.table_name;
      " 2>/dev/null)"; then
        CLEANUP_ERROR=1
        residue_tables=""
        remaining=$((remaining + 1))
      fi
      while IFS= read -r table; do
        [[ "${table}" =~ ^[A-Za-z0-9_]+$ ]] || continue
        if ! residue_count="$(db_exec "
          SELECT COUNT(*) FROM \`${table}\`
          WHERE project_id IN (${PROJECT_A_ID}${PROJECT_B_ID:+,${PROJECT_B_ID}});
        " 2>/dev/null)" || [[ ! "${residue_count}" =~ ^[0-9]+$ ]]; then
          CLEANUP_ERROR=1
          residue_count="1"
        fi
        remaining=$((remaining + residue_count))
      done <<<"${residue_tables}"
    fi
    if [[ "${USER_IDS}" =~ ^[0-9]+(,[0-9]+)*$ ]]; then
      if ! residue_count="$(db_exec "
        SELECT
          (SELECT COUNT(*) FROM core_users WHERE id IN (${USER_IDS}))
          + (SELECT COUNT(*) FROM core_user_web_sessions WHERE user_id IN (${USER_IDS}))
          + (SELECT COUNT(*) FROM collab_lobby_sessions WHERE user_id IN (${USER_IDS}))
          + (SELECT COUNT(*) FROM collab_launch_tickets WHERE user_id IN (${USER_IDS}));
      " 2>/dev/null)" || [[ ! "${residue_count}" =~ ^[0-9]+$ ]]; then
        CLEANUP_ERROR=1
        residue_count="1"
      fi
      remaining=$((remaining + residue_count))
    fi
    if [[ -f "${WEB_SESSION_IDS_FILE}" ]]; then
      while IFS= read -r web_session_id; do
        [[ -z "${web_session_id}" ]] && continue
        if [[ ! "${web_session_id}" =~ ^[A-Za-z0-9_-]{43}$ ]]; then
          CLEANUP_ERROR=1
          remaining=$((remaining + 1))
          continue
        fi
        if ! residue_count="$(db_exec "
        SELECT COUNT(*) FROM core_user_web_session_csrf_nonces
        WHERE session_id = '${web_session_id}';
        " 2>/dev/null)" || [[ ! "${residue_count}" =~ ^[0-9]+$ ]]; then
          CLEANUP_ERROR=1
          residue_count="1"
        fi
        remaining=$((remaining + residue_count))
      done <"${WEB_SESSION_IDS_FILE}"
    fi
    if [[ "${VIEW_ROLE_ID}" =~ ^[1-9][0-9]*$ ]]; then
      if ! residue_count="$(db_exec "
        SELECT
          (SELECT COUNT(*) FROM core_roles WHERE id = ${VIEW_ROLE_ID})
          + (SELECT COUNT(*) FROM core_role_permissions WHERE role_id = ${VIEW_ROLE_ID});
      " 2>/dev/null)" || [[ ! "${residue_count}" =~ ^[0-9]+$ ]]; then
        CLEANUP_ERROR=1
        residue_count="1"
      fi
      remaining=$((remaining + residue_count))
    fi
  fi
  if rm -rf "${STATE_DIR}" && [[ ! -e "${STATE_DIR}" ]]; then
    state_removed="true"
  else
    CLEANUP_ERROR=1
  fi
  if [[ "${remaining}" == "0" && "${CLEANUP_ERROR}" == "0" \
    && "${state_removed}" == "true" ]]; then
    pass "候选四员工两项目夹具和一次性凭据已清理"
  else
    fail "候选夹具清理不完整"
    exit_code=1
  fi

  if [[ "${exit_code}" -ne 0 && "${FAIL}" -eq 0 ]]; then
    fail "验收在完成证据链前中断"
  fi
  printf '\nCOLLABORATION-MESSAGING isolated result: PASS=%s FAIL=%s\n' "${PASS}" "${FAIL}"
  if [[ "${FAIL}" -ne 0 ]]; then
    exit_code=1
  fi
  exit "${exit_code}"
}

STATE_DIR="$(mktemp -d "/tmp/collaboration-messaging-${RUN_ID}.XXXXXX")"
CREDENTIAL_FILE="${STATE_DIR}/credentials.json"
SESSION_SECRET_FILE="${STATE_DIR}/session-secrets.list"
WEB_SESSION_IDS_FILE="${STATE_DIR}/web-session-ids.list"
trap 'cleanup $?' EXIT
trap 'cleanup 130' INT
trap 'cleanup 143' TERM

printf 'Gate B collaboration messaging isolated acceptance\n'
cd "${ROOT_DIR}"

for command in curl docker htpasswd jq lsof openssl python3 sed shasum; do
  if ! command -v "${command}" >/dev/null 2>&1; then
    fail "缺少验收依赖：${command}"
    exit 1
  fi
done

if [[ "${BASE_URL}" != 'http://127.0.0.1:18184' \
  || "${CANDIDATE_PORT}" != '18184' \
  || "${DB_HOST}" != '127.0.0.1' \
  || "${DB_PORT}" != '13326' ]]; then
  fail "验收只允许 127.0.0.1:18184 和 127.0.0.1:13326"
  exit 1
fi

CANDIDATE_PID="$(listener_pid "${CANDIDATE_PORT}")"
if [[ -z "${CANDIDATE_PID}" ]]; then
  fail "18184 没有已保留的候选进程；本脚本不会代为启动"
  exit 1
fi
if ! lsof -nP -a -p "${CANDIDATE_PID}" -iTCP:"${CANDIDATE_PORT}" -sTCP:LISTEN \
  | grep -Fq '127.0.0.1:18184'; then
  fail "18184 候选没有仅绑定 127.0.0.1"
  exit 1
fi

if ! docker inspect "${DB_CONTAINER}" >/dev/null 2>&1; then
  fail "隔离 MySQL 容器不存在：${DB_CONTAINER}"
  exit 1
fi
if ! docker inspect "${DB_CONTAINER}" --format '{{json .HostConfig.PortBindings}}' \
  | python3 -c '
import json, sys
bindings = json.load(sys.stdin).get("3306/tcp") or []
assert bindings == [{"HostIp": "127.0.0.1", "HostPort": "13326"}], bindings
'; then
  fail "隔离 MySQL 必须仅映射 127.0.0.1:13326"
  exit 1
fi

DB_NAME="$(container_env_value MYSQL_DATABASE)"
DB_ROOT_PASSWORD="$(container_env_value MYSQL_ROOT_PASSWORD)"
if [[ -z "${DB_ROOT_PASSWORD}" \
  || ! "${DB_NAME}" =~ ^delivery_[A-Za-z0-9_]*(collab|candidate|isolated)[A-Za-z0-9_]*$ \
  || "${DB_NAME}" == 'delivery_platform' ]]; then
  fail "隔离 MySQL 的 schema 或运行时凭据不符合候选边界"
  exit 1
fi

DELIVERY_DB_URL="$(process_env_value "${CANDIDATE_PID}" DELIVERY_DB_URL)"
if [[ ! "${DELIVERY_DB_URL}" =~ ^jdbc:mysql://127\.0\.0\.1:13326/${DB_NAME}([?].*)?$ ]]; then
  fail "18184 进程未精确绑定 13326 隔离 schema"
  exit 1
fi
if [[ "$(process_env_value "${CANDIDATE_PID}" SPRING_PROFILES_ACTIVE)" != 'preprod' ]]; then
  fail "18184 必须使用 preprod 配置档"
  exit 1
fi
if [[ "$(process_env_value "${CANDIDATE_PID}" DELIVERY_COLLABORATION_MESSAGING_ENABLED)" != 'true' ]] \
  || ! process_env_min_length "${CANDIDATE_PID}" \
    DELIVERY_COLLABORATION_MESSAGING_CURSOR_SECRET 32; then
  fail "协同消息开关或独立游标签名密钥未安全启用"
  exit 1
fi

if [[ -z "${CANDIDATE_LOG_FILE}" \
  || "${CANDIDATE_LOG_FILE}" != /* \
  || ! -f "${CANDIDATE_LOG_FILE}" \
  || -L "${CANDIDATE_LOG_FILE}" \
  || ! -r "${CANDIDATE_LOG_FILE}" ]]; then
  fail "必须提供由 18184 进程实际写入的 CANDIDATE_LOG_FILE"
  exit 1
fi
if ! process_writes_file "${CANDIDATE_PID}" "${CANDIDATE_LOG_FILE}"; then
  fail "必须提供由 18184 进程实际写入的 CANDIDATE_LOG_FILE"
  exit 1
fi
LOG_IDENTITY_BEFORE="$(log_file_identity "${CANDIDATE_LOG_FILE}")"
LOG_START_BYTES="$(wc -c <"${CANDIDATE_LOG_FILE}" | tr -d ' ')"
if [[ ! "${LOG_IDENTITY_BEFORE}" =~ ^[0-9]+:[0-9]+$ \
  || ! "${LOG_START_BYTES}" =~ ^[0-9]+$ ]]; then
  fail "无法锁定 18184 候选日志文件身份"
  exit 1
fi

if [[ "$(health_state "${CANDIDATE_PORT}")" != 'UP' ]]; then
  fail "18184 候选健康检查失败"
  exit 1
fi
pass "18184、13326、preprod、消息开关和候选日志 inode 均 fail-closed 绑定"

FORMAL_FINGERPRINT_BEFORE="$(formal_fingerprint)"
if [[ ! "${FORMAL_FINGERPRINT_BEFORE}" =~ ^[0-9]+\|[0-9a-f]{64}\|UP$ ]]; then
  fail "无法记录正式 8080 只读健康指纹"
  exit 1
fi
pass "正式 8080 只读指纹已记录"

FLYWAY_STATE="$(db_exec "
  SELECT CONCAT(
    SUM(version = '76' AND success = 1), ':',
    SUM(success = 0), ':',
    MAX(CAST(version AS UNSIGNED))
  )
  FROM flyway_schema_history
  WHERE version IS NOT NULL;
")"
if [[ "${FLYWAY_STATE}" != 1:0:* ]]; then
  fail "隔离 schema 尚未成功应用 V76：${FLYWAY_STATE}"
  exit 1
fi

OPENAPI_FILE="${STATE_DIR}/openapi.json"
curl -fsS --connect-timeout 3 --max-time 20 "${BASE_URL}/v3/api-docs" >"${OPENAPI_FILE}"
if ! OPENAPI_FILE="${OPENAPI_FILE}" python3 - <<'PY'
import json
import os

with open(os.environ["OPENAPI_FILE"], encoding="utf-8") as handle:
    paths = json.load(handle).get("paths", {})
required = {
    ("GET", "/api/collaboration/projects/{projectId}/conversations"):
        "listCollaborationConversations",
    ("POST", "/api/collaboration/projects/{projectId}/direct-conversations"):
        "openCollaborationDirectConversation",
    ("GET", "/api/collaboration/projects/{projectId}/conversations/{conversationId}/messages"):
        "listCollaborationMessages",
    ("POST", "/api/collaboration/projects/{projectId}/conversations/{conversationId}/messages"):
        "sendCollaborationMessage",
    ("PUT", "/api/collaboration/projects/{projectId}/conversations/{conversationId}/read-position"):
        "updateCollaborationReadPosition",
    ("GET", "/api/collaboration/projects/{projectId}/mentions/me"):
        "listCollaborationMentions",
    ("GET", "/api/collaboration/projects/{projectId}/unread-summary"):
        "getCollaborationUnreadSummary",
    ("GET", "/api/collaboration/projects/{projectId}/audit-events"):
        "listCollaborationAuditEvents",
    ("GET", "/api/collaboration/projects/{projectId}/mention-candidates"):
        "listCollaborationMentionCandidates",
}
required_query_parameters = {
    ("GET", "/api/collaboration/projects/{projectId}/conversations"):
        {"cursor", "afterCursor", "limit"},
    ("GET", "/api/collaboration/projects/{projectId}/conversations/{conversationId}/messages"):
        {"beforeCursor", "afterCursor", "limit"},
    ("GET", "/api/collaboration/projects/{projectId}/mentions/me"):
        {"beforeCursor", "afterCursor", "limit"},
    ("GET", "/api/collaboration/projects/{projectId}/audit-events"):
        {"cursor", "limit"},
    ("GET", "/api/collaboration/projects/{projectId}/mention-candidates"):
        {"query", "limit"},
}
for (method, path), operation_id in required.items():
    operation = paths.get(path, {}).get(method.lower(), {})
    assert operation.get("operationId") == operation_id, (method, path)
    actual_query_parameters = {
        parameter.get("name")
        for parameter in operation.get("parameters", [])
        if parameter.get("in") == "query"
    }
    assert required_query_parameters.get((method, path), set()) <= actual_query_parameters, (
        method,
        path,
    )
PY
then
  fail "OpenAPI 缺少冻结的 8 个协同消息/审计操作或 operationId 漂移"
  exit 1
fi
pass "V76、8 个批准消息/审计操作和 mention-candidates 辅助操作已就绪"

ROLE_ID="$(db_exec "
  SELECT role.id
  FROM core_roles role
  JOIN core_role_permissions assignment
    ON assignment.role_id = role.id AND assignment.deleted = 0
  JOIN core_permissions permission
    ON permission.id = assignment.permission_id AND permission.deleted = 0
  WHERE role.code = 'PROJECT_VIEWER'
    AND role.template_status = 'ACTIVE'
    AND role.deleted = 0
    AND permission.code IN (
      'COLLAB:ENTER:PROJECT',
      'TEAM:VIEW:PROJECT',
      'CHAT:VIEW:PROJECT',
      'CHAT:SEND:PROJECT',
      'CHAT:MENTION:PROJECT'
    )
  GROUP BY role.id
  HAVING COUNT(DISTINCT permission.code) = 5
  LIMIT 1;
")"
if [[ ! "${ROLE_ID}" =~ ^[1-9][0-9]*$ ]]; then
  fail "候选缺少具备最小协同权限的 PROJECT_VIEWER 模板"
  exit 1
fi

PASSWORD_ALPHA="$(openssl rand -hex 24)"
PASSWORD_BRAVO="$(openssl rand -hex 24)"
PASSWORD_CHARLIE="$(openssl rand -hex 24)"
PASSWORD_DELTA="$(openssl rand -hex 24)"
HASH_ALPHA="$(password_hash "${PASSWORD_ALPHA}")"
HASH_BRAVO="$(password_hash "${PASSWORD_BRAVO}")"
HASH_CHARLIE="$(password_hash "${PASSWORD_CHARLIE}")"
HASH_DELTA="$(password_hash "${PASSWORD_DELTA}")"
USERNAME_ALPHA="${FIXTURE_PREFIX}_a"
USERNAME_BRAVO="${FIXTURE_PREFIX}_b"
USERNAME_CHARLIE="${FIXTURE_PREFIX}_c"
USERNAME_DELTA="${FIXTURE_PREFIX}_d"
PROJECT_A_CODE="${FIXTURE_PREFIX}_pa"
PROJECT_B_CODE="${FIXTURE_PREFIX}_pb"
VIEW_ROLE_CODE="${FIXTURE_PREFIX}_view"
AUDIT_ROLE_CODE="${FIXTURE_PREFIX}_audit"

FIXTURES_CREATED="true"
db_exec "
  INSERT INTO core_roles (
    code, name, description, template_type, template_status,
    is_protected, sort_order, deleted
  ) VALUES
  (
    '${VIEW_ROLE_CODE}', 'Gate B View Only',
    'Candidate-only view permission fixture', 'LEGACY', 'ACTIVE', 0, 9999, 0
  ),
  (
    '${AUDIT_ROLE_CODE}', 'Gate B Audit Reader',
    'Candidate-only audit permission fixture', 'LEGACY', 'ACTIVE', 0, 9998, 0
  );
  SET @view_role = (SELECT id FROM core_roles WHERE code='${VIEW_ROLE_CODE}');
  SET @audit_role = (SELECT id FROM core_roles WHERE code='${AUDIT_ROLE_CODE}');
  INSERT INTO core_role_permissions (
    role_id, permission_id, data_scope, deleted
  )
  SELECT @view_role, permission.id, 'PROJECT', 0
  FROM core_permissions permission
  WHERE permission.code IN (
    'COLLAB:ENTER:PROJECT', 'TEAM:VIEW:PROJECT', 'CHAT:VIEW:PROJECT'
  ) AND permission.deleted = 0;
  INSERT INTO core_role_permissions (
    role_id, permission_id, data_scope, deleted
  )
  SELECT @audit_role, permission.id, 'PROJECT', 0
  FROM core_permissions permission
  WHERE permission.code = 'COLLAB_AUDIT:VIEW:PROJECT'
    AND permission.deleted = 0;
  INSERT INTO core_users (
    username, password_hash, display_name, status, auth_version,
    account_type, deleted
  ) VALUES
    ('${USERNAME_ALPHA}', '${HASH_ALPHA}', 'Gate B Alpha', 'ACTIVE', 1, 'COMPANY', 0),
    ('${USERNAME_BRAVO}', '${HASH_BRAVO}', 'Gate B Bravo', 'ACTIVE', 1, 'COMPANY', 0),
    ('${USERNAME_CHARLIE}', '${HASH_CHARLIE}', 'Gate B Charlie', 'ACTIVE', 1, 'COMPANY', 0),
    ('${USERNAME_DELTA}', '${HASH_DELTA}', 'Gate B Delta', 'ACTIVE', 1, 'COMPANY', 0);
  INSERT INTO core_projects (
    code, name, industry_type, asset_status, asset_source, status, deleted
  ) VALUES
    ('${PROJECT_A_CODE}', 'Gate B Project A', 'TEST', 'ACTIVE', 'CANDIDATE', 'ACTIVE', 0),
    ('${PROJECT_B_CODE}', 'Gate B Project B', 'TEST', 'ACTIVE', 'CANDIDATE', 'ACTIVE', 0);
  SET @alpha = (SELECT id FROM core_users WHERE username='${USERNAME_ALPHA}');
  SET @bravo = (SELECT id FROM core_users WHERE username='${USERNAME_BRAVO}');
  SET @charlie = (SELECT id FROM core_users WHERE username='${USERNAME_CHARLIE}');
  SET @delta = (SELECT id FROM core_users WHERE username='${USERNAME_DELTA}');
  SET @project_a = (SELECT id FROM core_projects WHERE code='${PROJECT_A_CODE}');
  SET @project_b = (SELECT id FROM core_projects WHERE code='${PROJECT_B_CODE}');
  INSERT INTO core_user_project_roles (
    user_id, project_id, role_id, grant_source, deleted
  ) VALUES
    (@alpha, @project_a, ${ROLE_ID}, 'MANUAL', 0),
    (@alpha, @project_b, ${ROLE_ID}, 'MANUAL', 0),
    (@alpha, @project_a, @audit_role, 'MANUAL', 0),
    (@alpha, @project_b, @audit_role, 'MANUAL', 0),
    (@bravo, @project_a, ${ROLE_ID}, 'MANUAL', 0),
    (@charlie, @project_a, @view_role, 'MANUAL', 0),
    (@delta, @project_b, ${ROLE_ID}, 'MANUAL', 0);
" >/dev/null

PROJECT_A_ID="$(db_exec "SELECT id FROM core_projects WHERE code='${PROJECT_A_CODE}';")"
PROJECT_B_ID="$(db_exec "SELECT id FROM core_projects WHERE code='${PROJECT_B_CODE}';")"
VIEW_ROLE_ID="$(db_exec "SELECT id FROM core_roles WHERE code='${VIEW_ROLE_CODE}';")"
AUDIT_ROLE_ID="$(db_exec "SELECT id FROM core_roles WHERE code='${AUDIT_ROLE_CODE}';")"
USER_IDS="$(db_exec "
  SELECT GROUP_CONCAT(id ORDER BY id)
  FROM core_users
  WHERE username IN (
    '${USERNAME_ALPHA}', '${USERNAME_BRAVO}',
    '${USERNAME_CHARLIE}', '${USERNAME_DELTA}'
  );
")"
if [[ ! "${PROJECT_A_ID}" =~ ^[1-9][0-9]*$ \
  || ! "${PROJECT_B_ID}" =~ ^[1-9][0-9]*$ \
  || ! "${VIEW_ROLE_ID}" =~ ^[1-9][0-9]*$ \
  || ! "${AUDIT_ROLE_ID}" =~ ^[1-9][0-9]*$ \
  || ! "${USER_IDS}" =~ ^[0-9]+(,[0-9]+){3}$ ]]; then
  fail "候选四员工两项目夹具创建失败"
  exit 1
fi

jq -n \
  --arg baseUrl "${BASE_URL}" \
  --arg origin "${COLLAB_ORIGIN}" \
  --arg sentinel "${MESSAGE_SENTINEL}" \
  --arg alphaUser "${USERNAME_ALPHA}" --arg alphaPassword "${PASSWORD_ALPHA}" \
  --arg bravoUser "${USERNAME_BRAVO}" --arg bravoPassword "${PASSWORD_BRAVO}" \
  --arg charlieUser "${USERNAME_CHARLIE}" --arg charliePassword "${PASSWORD_CHARLIE}" \
  --arg deltaUser "${USERNAME_DELTA}" --arg deltaPassword "${PASSWORD_DELTA}" \
  --argjson projectA "${PROJECT_A_ID}" --argjson projectB "${PROJECT_B_ID}" \
  '{
    baseUrl: $baseUrl,
    origin: $origin,
    sentinel: $sentinel,
    projectA: $projectA,
    projectB: $projectB,
    users: {
      alpha: {username: $alphaUser, password: $alphaPassword},
      bravo: {username: $bravoUser, password: $bravoPassword},
      charlie: {username: $charlieUser, password: $charliePassword},
      delta: {username: $deltaUser, password: $deltaPassword}
    }
  }' >"${CREDENTIAL_FILE}"
chmod 600 "${CREDENTIAL_FILE}"
: >"${SESSION_SECRET_FILE}"
chmod 600 "${SESSION_SECRET_FILE}"
unset PASSWORD_ALPHA PASSWORD_BRAVO PASSWORD_CHARLIE PASSWORD_DELTA
unset HASH_ALPHA HASH_BRAVO HASH_CHARLIE HASH_DELTA
LOG_START_BYTES="$(wc -c <"${CANDIDATE_LOG_FILE}" | tr -d ' ')"
pass "运行时随机凭据、四员工和两项目夹具已写入隔离库"

if ! CREDENTIAL_FILE="${CREDENTIAL_FILE}" \
  SESSION_SECRET_FILE="${SESSION_SECRET_FILE}" python3 - <<'PY'
from concurrent.futures import ThreadPoolExecutor
from http.cookies import SimpleCookie
from urllib.parse import urlencode, urlsplit
import http.client
import json
import os
import re
import secrets
import sys

with open(os.environ["CREDENTIAL_FILE"], encoding="utf-8") as handle:
    config = json.load(handle)

base = urlsplit(config["baseUrl"])
origin = config["origin"]
sentinel = config["sentinel"]
project_a = config["projectA"]
project_b = config["projectB"]


class AcceptanceFailure(Exception):
    pass


def record_session_secrets(*values):
    if any(not value or "\n" in value for value in values):
        raise AcceptanceFailure("login returned an invalid session secret")
    descriptor = os.open(
        os.environ["SESSION_SECRET_FILE"],
        os.O_WRONLY | os.O_APPEND,
    )
    try:
        os.write(descriptor, ("\n".join(values) + "\n").encode("utf-8"))
    finally:
        os.close(descriptor)


class Session:
    def __init__(self, label, username, password):
        self.label = label
        self.username = username
        self.password = password
        self.cookie = None
        self.csrf = None


def api(
    method,
    path,
    session=None,
    body=None,
    request_origin=origin,
    csrf_override=None,
    omit_csrf=False,
):
    connection = http.client.HTTPConnection(base.hostname, base.port, timeout=20)
    headers = {"Accept": "application/json"}
    if request_origin is not None:
        headers["Origin"] = request_origin
    payload = None
    if session is not None and session.cookie:
        headers["Cookie"] = f"ZHUOYU_COLLAB_LOBBY={session.cookie}"
    if body is not None:
        payload = json.dumps(body, ensure_ascii=False).encode("utf-8")
        headers["Content-Type"] = "application/json"
    if (method in {"POST", "PUT", "PATCH", "DELETE"}
            and session is not None and not omit_csrf):
        headers["X-CSRF-Token"] = (
            csrf_override if csrf_override is not None else session.csrf or ""
        )
    connection.request(method, path, body=payload, headers=headers)
    response = connection.getresponse()
    raw = response.read()
    response_headers = {key.lower(): value for key, value in response.getheaders()}
    try:
        decoded = json.loads(raw.decode("utf-8"))
        if isinstance(decoded, dict):
            decoded["transportCorsRejected"] = False
    except Exception:
        raw_text = raw.decode("utf-8", errors="replace").strip()
        decoded = {
            "code": "NON_JSON",
            "transportCorsRejected": (
                response.status == 403
                and raw_text == "Invalid CORS request"
            ),
        }
    connection.close()
    return response.status, response_headers, decoded


def require(status, payload, expected_status=200, expected_code="OK", label="request"):
    code = payload.get("code") if isinstance(payload, dict) else "INVALID"
    if status != expected_status or code != expected_code:
        raise AcceptanceFailure(
            f"{label} returned HTTP {status} code {code}"
        )
    return payload.get("data")


def require_origin_rejection(status, headers, payload, label):
    code = payload.get("code") if isinstance(payload, dict) else "INVALID"
    business_rejection = code == "COLLABORATION_ORIGIN_INVALID"
    transport_rejection = (
        code == "NON_JSON"
        and payload.get("transportCorsRejected") is True
    )
    if (
        status != 403
        or not (business_rejection or transport_rejection)
        or "access-control-allow-origin" in headers
        or "set-cookie" in headers
    ):
        raise AcceptanceFailure(
            f"{label} returned HTTP {status} code {code} with unsafe headers"
        )


def login(name):
    fixture = config["users"][name]
    session = Session(name, fixture["username"], fixture["password"])
    status, headers, payload = api("POST", "/api/collaboration/auth/password-login", body={
        "loginName": session.username,
        "password": session.password,
    })
    data = require(status, payload, label=f"{name} login")
    cookies = SimpleCookie()
    cookies.load(headers.get("set-cookie", ""))
    morsel = cookies.get("ZHUOYU_COLLAB_LOBBY")
    if morsel is None or not morsel.value or not data.get("csrfToken"):
        raise AcceptanceFailure(f"{name} login omitted hardened session fields")
    session.cookie = morsel.value
    session.csrf = data["csrfToken"]
    record_session_secrets(session.cookie, session.csrf)
    return session


def enter(session, project_id):
    status, _, payload = api(
        "POST", f"/api/collaboration/projects/{project_id}:enter", session=session
    )
    data = require(status, payload, label=f"{session.label} enter project")
    if data.get("projectId") != project_id:
        raise AcceptanceFailure(f"{session.label} project echo mismatch")


def conversations(session, project_id):
    status, _, payload = api(
        "GET", f"/api/collaboration/projects/{project_id}/conversations", session=session
    )
    data = require(status, payload, label="conversation list")
    if data.get("projectId") != project_id:
        raise AcceptanceFailure("conversation project echo mismatch")
    return data


def unread_summary(session, project_id):
    status, _, payload = api(
        "GET", f"/api/collaboration/projects/{project_id}/unread-summary",
        session=session,
    )
    data = require(status, payload, label="unread summary")
    if data.get("projectId") != project_id:
        raise AcceptanceFailure("unread summary project echo mismatch")
    return data


def audit_events(session, project_id, cursor=None, limit=50):
    query = {"limit": limit}
    if cursor:
        query["cursor"] = cursor
    status, _, payload = api(
        "GET",
        f"/api/collaboration/projects/{project_id}/audit-events?"
        + urlencode(query),
        session=session,
    )
    data = require(status, payload, label="project audit events")
    if data.get("projectId") != project_id:
        raise AcceptanceFailure("audit project echo mismatch")
    return data


def discussion_id(session, project_id):
    items = conversations(session, project_id).get("items") or []
    discussions = [item for item in items if item.get("type") == "PROJECT_DISCUSSION"]
    if len(discussions) != 1:
        raise AcceptanceFailure("project discussion is not unique")
    return discussions[0]["conversationId"]


def send(session, project_id, conversation_id, key, text, mentions=None):
    return api(
        "POST",
        f"/api/collaboration/projects/{project_id}/conversations/{conversation_id}/messages",
        session=session,
        body={
            "clientMessageKey": key,
            "type": "TEXT",
            "text": text,
            "mentionedMemberIds": mentions or [],
        },
    )


def message_page(session, project_id, conversation_id):
    status, _, payload = api(
        "GET",
        f"/api/collaboration/projects/{project_id}/conversations/{conversation_id}/messages?limit=50",
        session=session,
    )
    data = require(status, payload, label="message page")
    if data.get("projectId") != project_id or data.get("conversationId") != conversation_id:
        raise AcceptanceFailure("message page scope echo mismatch")
    return data


status, _, payload = api(
    "GET", f"/api/collaboration/projects/{project_a}/conversations"
)
require(status, payload, 401, "COLLAB_SESSION_EXPIRED", "unauthenticated conversation list")
print("  [PASS] unauthenticated messaging request fails closed as 401")

sessions = {name: login(name) for name in ("alpha", "bravo", "charlie", "delta")}
for name in ("alpha", "bravo", "charlie"):
    enter(sessions[name], project_a)
for name in ("alpha", "delta"):
    enter(sessions[name], project_b)
print("  [PASS] four employees entered only their authorized projects")

discussion_a = discussion_id(sessions["alpha"], project_a)
discussion_b = discussion_id(sessions["alpha"], project_b)
if discussion_a == discussion_b:
    raise AcceptanceFailure("project discussions shared one public id")

messages_before_header_rejections = {
    item.get("messageId") for item in message_page(
        sessions["alpha"], project_a, discussion_a
    ).get("items", [])
}
negative_write = {
    "clientMessageKey": "client_" + secrets.token_hex(16),
    "type": "TEXT",
    "text": sentinel + "_REJECTED_HEADER_WRITE",
    "mentionedMemberIds": [],
}
message_path_a = (
    f"/api/collaboration/projects/{project_a}/conversations/"
    f"{discussion_a}/messages"
)
status, _, payload = api(
    "POST", message_path_a, session=sessions["alpha"],
    body=negative_write, omit_csrf=True,
)
require(status, payload, 403, "COLLABORATION_CSRF_INVALID", "missing CSRF send")
negative_write["clientMessageKey"] = "client_" + secrets.token_hex(16)
status, _, payload = api(
    "POST", message_path_a, session=sessions["alpha"], body=negative_write,
    csrf_override="csrf_" + secrets.token_hex(16),
)
require(status, payload, 403, "COLLABORATION_CSRF_INVALID", "invalid CSRF send")
negative_write["clientMessageKey"] = "client_" + secrets.token_hex(16)
status, headers, payload = api(
    "POST", message_path_a, session=sessions["alpha"], body=negative_write,
    request_origin="https://invalid.example",
)
require_origin_rejection(status, headers, payload, "invalid Origin send")
messages_after_header_rejections = {
    item.get("messageId") for item in message_page(
        sessions["alpha"], project_a, discussion_a
    ).get("items", [])
}
if messages_after_header_rejections != messages_before_header_rejections:
    raise AcceptanceFailure("rejected write headers changed message state")
print("  [PASS] missing/invalid CSRF and invalid Origin reject writes without messages")

status, _, payload = api(
    "GET", f"/api/collaboration/projects/{project_a}/mention-candidates?limit=100",
    session=sessions["alpha"],
)
candidates_a = require(status, payload, label="mention candidates A")
if candidates_a.get("projectId") != project_a:
    raise AcceptanceFailure("mention candidate project echo mismatch")
candidate_by_name = {item["displayName"]: item["memberId"] for item in candidates_a.get("items", [])}
if "Gate B Bravo" not in candidate_by_name or "Gate B Charlie" not in candidate_by_name:
    raise AcceptanceFailure("project A mention candidates are incomplete")
if "Gate B Delta" in candidate_by_name:
    raise AcceptanceFailure("project B member leaked into project A mention candidates")
bravo_member_id = candidate_by_name["Gate B Bravo"]

status, _, payload = api(
    "GET", f"/api/collaboration/projects/{project_b}/mention-candidates?limit=100",
    session=sessions["alpha"],
)
candidates_b = require(status, payload, label="mention candidates B")
candidate_b_by_name = {item["displayName"]: item["memberId"] for item in candidates_b.get("items", [])}
if "Gate B Delta" not in candidate_b_by_name:
    raise AcceptanceFailure("project B mention candidate is missing")
delta_member_id = candidate_b_by_name["Gate B Delta"]
print("  [PASS] mention candidates are limited to active internal members of one project")

project_a_text = sentinel + "_PROJECT_A"
status, _, payload = send(
    sessions["alpha"], project_a, discussion_a,
    "client_" + secrets.token_hex(16), project_a_text, [bravo_member_id]
)
message_a = require(status, payload, label="project A discussion send")["message"]
project_b_text = sentinel + "_PROJECT_B"
status, _, payload = send(
    sessions["alpha"], project_b, discussion_b,
    "client_" + secrets.token_hex(16), project_b_text
)
require(status, payload, label="project B discussion send")

texts_a = {item.get("text") for item in message_page(
    sessions["alpha"], project_a, discussion_a
).get("items", [])}
texts_b = {item.get("text") for item in message_page(
    sessions["alpha"], project_b, discussion_b
).get("items", [])}
if project_a_text not in texts_a or project_b_text in texts_a:
    raise AcceptanceFailure("project A discussion content isolation failed")
if project_b_text not in texts_b or project_a_text in texts_b:
    raise AcceptanceFailure("project B discussion content isolation failed")
print("  [PASS] project discussions are unique and content is project-isolated")

audit_page = audit_events(sessions["alpha"], project_a, limit=1)
audit_items = audit_page.get("items") or []
if len(audit_items) != 1 or not audit_page.get("hasMore"):
    raise AcceptanceFailure("project audit pagination did not return a stable cursor page")
audit_item = audit_items[0]
if not re.fullmatch(r"(?:SYSTEM|act_[A-Za-z0-9_-]+)", audit_item.get("actor", "")):
    raise AcceptanceFailure("project audit actor is not opaque")
target = audit_item.get("target") or {}
if not re.fullmatch(r"tgt_[A-Za-z0-9_-]+", target.get("id", "")):
    raise AcceptanceFailure("project audit target is not opaque")
trace_id = audit_item.get("traceId")
if trace_id is not None and not re.fullmatch(r"[0-9a-f]{32}", trace_id):
    raise AcceptanceFailure("project audit trace id is not server-issued")
audit_json = json.dumps(audit_page, ensure_ascii=False)
for forbidden_text in (
    sentinel, "password", "cookie", "csrf", "bucket", "objectKey", "nas://"
):
    if forbidden_text in audit_json:
        raise AcceptanceFailure("project audit response exposed sensitive details")
audit_cursor = audit_page.get("nextCursor")
if not audit_cursor or len(audit_cursor) < 12:
    raise AcceptanceFailure("project audit page omitted its opaque cursor")
tampered_cursor = (
    audit_cursor[:8]
    + ("A" if audit_cursor[8] != "A" else "B")
    + audit_cursor[9:]
)
status, _, payload = api(
    "GET",
    f"/api/collaboration/projects/{project_a}/audit-events?"
    + urlencode({"cursor": tampered_cursor, "limit": 1}),
    session=sessions["alpha"],
)
require(status, payload, 400, "COLLAB_AUDIT_CURSOR_INVALID", "tampered audit cursor")
status, _, payload = api(
    "GET",
    f"/api/collaboration/projects/{project_b}/audit-events?"
    + urlencode({"cursor": audit_cursor, "limit": 1}),
    session=sessions["alpha"],
)
require(status, payload, 400, "COLLAB_AUDIT_CURSOR_INVALID", "cross-project audit cursor")
status, _, payload = api(
    "GET", f"/api/collaboration/projects/{project_a}/audit-events?limit=1",
    session=sessions["bravo"],
)
require(status, payload, 403, "COLLAB_ACTION_FORBIDDEN", "audit permission boundary")
print("  [PASS] project audit is permission-scoped, opaque, paged and sensitive-field free")

status, _, payload = send(
    sessions["charlie"], project_a, discussion_a,
    "client_" + secrets.token_hex(16), sentinel + "_FORBIDDEN_SEND"
)
require(status, payload, 403, "COLLAB_ACTION_FORBIDDEN", "view-only member send")
print("  [PASS] authenticated view-only member is denied with stable 403")

status, _, payload = send(
    sessions["alpha"], project_a, discussion_a,
    "client_" + secrets.token_hex(16), sentinel + "_CROSS_MENTION", [delta_member_id]
)
require(status, payload, 400, "COLLAB_MESSAGE_MENTION_INVALID", "cross-project mention")

status, _, payload = api(
    "GET", f"/api/collaboration/projects/{project_a}/mentions/me?limit=50",
    session=sessions["bravo"],
)
mentions = require(status, payload, label="bravo mention inbox")
if mentions.get("projectId") != project_a:
    raise AcceptanceFailure("mention inbox project echo mismatch")
if message_a["messageId"] not in {item.get("messageId") for item in mentions.get("items", [])}:
    raise AcceptanceFailure("mentioned message is absent from inbox")
mention_after_cursor = mentions.get("incrementalCursor")
if not mention_after_cursor:
    raise AcceptanceFailure("mention inbox omitted its incremental cursor")

status, _, payload = send(
    sessions["alpha"], project_a, discussion_a,
    "client_" + secrets.token_hex(16), sentinel + "_MENTION_INCREMENTAL",
    [bravo_member_id],
)
latest_mention_message = require(
    status, payload, label="incremental mention send"
)["message"]
status, _, payload = api(
    "GET",
    f"/api/collaboration/projects/{project_a}/mentions/me?"
    + urlencode({"afterCursor": mention_after_cursor, "limit": 50}),
    session=sessions["bravo"],
)
incremental_mentions = require(status, payload, label="incremental mention inbox")
if latest_mention_message["messageId"] not in {
    item.get("messageId") for item in incremental_mentions.get("items", [])
}:
    raise AcceptanceFailure("afterCursor did not return the new mention")

status, _, payload = api(
    "GET", f"/api/collaboration/projects/{project_a}/mentions/me?limit=1",
    session=sessions["bravo"],
)
latest_mention_page = require(status, payload, label="latest one mention")
mention_before_cursor = latest_mention_page.get("olderCursor")
if not mention_before_cursor or not latest_mention_page.get("hasOlder"):
    raise AcceptanceFailure("mention history omitted its beforeCursor")
status, _, payload = api(
    "GET",
    f"/api/collaboration/projects/{project_a}/mentions/me?"
    + urlencode({"beforeCursor": mention_before_cursor, "limit": 50}),
    session=sessions["bravo"],
)
older_mentions = require(status, payload, label="older mention inbox")
if message_a["messageId"] not in {
    item.get("messageId") for item in older_mentions.get("items", [])
}:
    raise AcceptanceFailure("beforeCursor did not return the older mention")

bravo_conversations = conversations(sessions["bravo"], project_a)
bravo_discussion = next(
    item for item in bravo_conversations["items"]
    if item["conversationId"] == discussion_a
)
if bravo_discussion.get("unreadCount", 0) < 1 or bravo_discussion.get("mentionCount", 0) < 1:
    raise AcceptanceFailure("unread or mention counter did not advance")
bravo_unread = unread_summary(sessions["bravo"], project_a)
if bravo_unread.get("unreadCount", 0) < 1 or bravo_unread.get("mentionCount", 0) < 1:
    raise AcceptanceFailure("aggregate unread summary did not advance")
status, _, payload = api(
    "PUT",
    f"/api/collaboration/projects/{project_a}/conversations/{discussion_a}/read-position",
    session=sessions["bravo"],
    body={"lastReadMessageId": latest_mention_message["messageId"]},
)
read_position = require(status, payload, label="advance read position")
if read_position.get("lastReadMessageId") != latest_mention_message["messageId"]:
    raise AcceptanceFailure("read position did not bind the requested opaque message")
bravo_after_read = next(
    item for item in conversations(sessions["bravo"], project_a)["items"]
    if item["conversationId"] == discussion_a
)
if bravo_after_read.get("unreadCount") != 0 or bravo_after_read.get("mentionCount") != 0:
    raise AcceptanceFailure("read position did not clear unread mention counters")
bravo_unread_after_read = unread_summary(sessions["bravo"], project_a)
if (
    bravo_unread_after_read.get("unreadCount") != 0
    or bravo_unread_after_read.get("mentionCount") != 0
):
    raise AcceptanceFailure("aggregate unread summary did not clear")
print("  [PASS] mention before/after cursors and monotonic unread/read state are correct")


def open_direct():
    return api(
        "POST", f"/api/collaboration/projects/{project_a}/direct-conversations",
        session=sessions["alpha"], body={"memberId": bravo_member_id}
    )


with ThreadPoolExecutor(max_workers=2) as executor:
    direct_responses = list(executor.map(lambda _: open_direct(), range(2)))
direct_ids = []
for status, _, payload in direct_responses:
    data = require(status, payload, label="concurrent direct open")
    direct_ids.append(data["conversation"]["conversationId"])
if len(set(direct_ids)) != 1:
    raise AcceptanceFailure("concurrent direct opens created different conversations")
direct_id = direct_ids[0]
print("  [PASS] concurrent direct opens converge on one conversation")

status, _, payload = api(
    "GET",
    f"/api/collaboration/projects/{project_a}/conversations/{direct_id}/messages?limit=50",
    session=sessions["charlie"],
)
require(status, payload, 404, "COLLAB_CONVERSATION_NOT_FOUND", "third-party direct read")
print("  [PASS] third-party direct conversation access is hidden as 404")

direct_before_invalid_mention = {
    item.get("messageId") for item in message_page(
        sessions["alpha"], project_a, direct_id
    ).get("items", [])
}
status, _, payload = send(
    sessions["alpha"], project_a, direct_id,
    "client_" + secrets.token_hex(16), sentinel + "_DIRECT_MENTION",
    [bravo_member_id],
)
require(
    status, payload, 400, "COLLAB_MESSAGE_MENTION_INVALID",
    "direct conversation mention",
)
direct_after_invalid_mention = {
    item.get("messageId") for item in message_page(
        sessions["alpha"], project_a, direct_id
    ).get("items", [])
}
if direct_after_invalid_mention != direct_before_invalid_mention:
    raise AcceptanceFailure("direct mention rejection created a message")
print("  [PASS] direct conversations reject mention ids without creating messages")

idempotency_key = "client_" + secrets.token_hex(16)
idempotency_text = sentinel + "_IDEMPOTENT"
status, _, payload = send(
    sessions["alpha"], project_a, direct_id, idempotency_key, idempotency_text
)
first = require(status, payload, label="idempotent first send")
if first.get("deduplicated") is not False:
    raise AcceptanceFailure("first idempotent send was marked as duplicate")
status, _, payload = send(
    sessions["alpha"], project_a, direct_id, idempotency_key, idempotency_text
)
second = require(status, payload, label="idempotent repeated send")
if second.get("deduplicated") is not True \
        or second["message"]["messageId"] != first["message"]["messageId"]:
    raise AcceptanceFailure("same idempotency request did not reuse one message")
status, _, payload = send(
    sessions["alpha"], project_a, direct_id, idempotency_key,
    sentinel + "_IDEMPOTENCY_CONFLICT"
)
require(
    status, payload, 409, "COLLAB_MESSAGE_IDEMPOTENCY_CONFLICT",
    "idempotency digest conflict"
)
print("  [PASS] message idempotency deduplicates same content and rejects conflicts")

rate_limited = False
for index in range(1, 46):
    status, headers, payload = send(
        sessions["delta"], project_b, discussion_b,
        "client_" + secrets.token_hex(16), f"{sentinel}_RATE_{index}"
    )
    if status == 429:
        require(status, payload, 429, "COLLAB_MESSAGE_RATE_LIMITED", "message rate limit")
        retry_after = headers.get("retry-after", "")
        if not retry_after.isdigit() or int(retry_after) < 1:
            raise AcceptanceFailure("rate-limit response omitted Retry-After")
        rate_limited = True
        break
    require(status, payload, label="rate-limit prelude send")
if not rate_limited:
    raise AcceptanceFailure("message rate limit was not reached within 45 sends")
print("  [PASS] message rate limit returns 429 and Retry-After")

config["runtime"] = {
    "alphaCookie": sessions["alpha"].cookie,
    "alphaCsrf": sessions["alpha"].csrf,
    "bravoCookie": sessions["bravo"].cookie,
    "bravoCsrf": sessions["bravo"].csrf,
    "discussionA": discussion_a,
    "directId": direct_id,
    "bravoMemberId": bravo_member_id,
    "preRevokeMessageId": message_a["messageId"],
}
temporary_path = os.environ["CREDENTIAL_FILE"] + ".tmp"
with open(temporary_path, "w", encoding="utf-8") as handle:
    json.dump(config, handle, ensure_ascii=False)
os.chmod(temporary_path, 0o600)
os.replace(temporary_path, os.environ["CREDENTIAL_FILE"])

print("  [PASS] Gate B runtime API checks completed without printing credentials or bodies")
PY
then
  fail "Gate B 运行时消息验收失败（响应正文已抑制）"
  exit 1
fi
pass "项目讨论、私聊、@、已读、幂等和限流运行时验收通过"

BRAVO_USER_ID="$(db_exec "SELECT id FROM core_users WHERE username='${USERNAME_BRAVO}';")"
db_exec "
  UPDATE core_user_project_roles
  SET deleted = 1
  WHERE user_id = ${BRAVO_USER_ID}
    AND project_id = ${PROJECT_A_ID}
    AND grant_source = 'MANUAL'
    AND deleted = 0;
" >/dev/null

if CREDENTIAL_FILE="${CREDENTIAL_FILE}" \
  SESSION_SECRET_FILE="${SESSION_SECRET_FILE}" python3 - <<'PY'
from http.cookies import SimpleCookie
from urllib.parse import urlsplit
import http.client
import json
import os
import sys

with open(os.environ["CREDENTIAL_FILE"], encoding="utf-8") as handle:
    config = json.load(handle)
base = urlsplit(config["baseUrl"])
fixture = config["users"]["bravo"]
runtime = config["runtime"]


def record_session_secrets(*values):
    if any(not value or "\n" in value for value in values):
        sys.exit(1)
    descriptor = os.open(
        os.environ["SESSION_SECRET_FILE"],
        os.O_WRONLY | os.O_APPEND,
    )
    try:
        os.write(descriptor, ("\n".join(values) + "\n").encode("utf-8"))
    finally:
        os.close(descriptor)


def request(method, path, body=None, cookie=None, csrf=None):
    connection = http.client.HTTPConnection(base.hostname, base.port, timeout=20)
    headers = {"Accept": "application/json", "Origin": config["origin"]}
    encoded = None
    if body is not None:
        encoded = json.dumps(body).encode()
        headers["Content-Type"] = "application/json"
    if cookie:
        headers["Cookie"] = f"ZHUOYU_COLLAB_LOBBY={cookie}"
    if csrf:
        headers["X-CSRF-Token"] = csrf
    connection.request(method, path, encoded, headers)
    response = connection.getresponse()
    raw = response.read()
    response_headers = dict(response.getheaders())
    try:
        payload = json.loads(raw)
    except Exception:
        payload = {"code": "NON_JSON"}
    connection.close()
    return response.status, response_headers, payload


# The already-issued workspace must fail first. Logging in again is allowed at
# the account level, but a new workspace for the revoked project is not.
status, _, payload = request(
    "GET", f"/api/collaboration/projects/{config['projectA']}/conversations",
    cookie=runtime["bravoCookie"]
)
if status != 401 or payload.get("code") not in {
    "COLLAB_SESSION_STALE", "COLLAB_SESSION_EXPIRED"
}:
    print(
        "revocation-old-workspace "
        f"status={status} code={payload.get('code', 'MISSING')}",
        file=sys.stderr,
    )
    sys.exit(1)

status, headers, payload = request(
    "POST", "/api/collaboration/auth/password-login",
    {"loginName": fixture["username"], "password": fixture["password"]}
)
if status != 200 or payload.get("code") != "OK":
    sys.exit(1)
cookies = SimpleCookie()
cookies.load(headers.get("Set-Cookie", headers.get("set-cookie", "")))
cookie = cookies["ZHUOYU_COLLAB_LOBBY"].value
csrf = payload["data"]["csrfToken"]
record_session_secrets(cookie, csrf)

status, _, payload = request(
    "POST", f"/api/collaboration/projects/{config['projectA']}:enter",
    cookie=cookie, csrf=csrf
)
if status not in (401, 403, 404):
    print(
        "revocation-fresh-enter "
        f"status={status} code={payload.get('code', 'MISSING')}",
        file=sys.stderr,
    )
    sys.exit(1)
if payload.get("code") not in {
    "COLLAB_SESSION_STALE", "COLLAB_SESSION_EXPIRED",
    "COLLABORATION_SESSION_INVALID",
    "COLLAB_PROJECT_ACCESS_REQUIRED", "CORE_PROJECT_NOT_FOUND",
    "CORE_AUTH_FORBIDDEN",
}:
    print(
        "revocation-fresh-enter "
        f"status={status} code={payload.get('code', 'MISSING')}",
        file=sys.stderr,
    )
    sys.exit(1)
PY
then
  pass "项目撤权使旧 workspace 返回 401，且新会话不能进入项目"
else
  fail "撤权后旧 workspace 或新进入请求仍可使用"
  exit 1
fi

db_exec "
  UPDATE core_user_project_roles
  SET deleted = 0
  WHERE user_id = ${BRAVO_USER_ID}
    AND project_id = ${PROJECT_A_ID}
    AND grant_source = 'MANUAL'
    AND deleted = 1;
" >/dev/null

if CREDENTIAL_FILE="${CREDENTIAL_FILE}" \
  SESSION_SECRET_FILE="${SESSION_SECRET_FILE}" python3 - <<'PY'
from http.cookies import SimpleCookie
from urllib.parse import urlsplit
import http.client
import json
import os
import secrets
import sys

with open(os.environ["CREDENTIAL_FILE"], encoding="utf-8") as handle:
    config = json.load(handle)
base = urlsplit(config["baseUrl"])
runtime = config["runtime"]


def record_session_secrets(*values):
    if any(not value or "\n" in value for value in values):
        sys.exit(1)
    descriptor = os.open(
        os.environ["SESSION_SECRET_FILE"],
        os.O_WRONLY | os.O_APPEND,
    )
    try:
        os.write(descriptor, ("\n".join(values) + "\n").encode("utf-8"))
    finally:
        os.close(descriptor)


def request(method, path, body=None, cookie=None, csrf=None):
    connection = http.client.HTTPConnection(base.hostname, base.port, timeout=20)
    headers = {"Accept": "application/json", "Origin": config["origin"]}
    encoded = None
    if body is not None:
        encoded = json.dumps(body).encode()
        headers["Content-Type"] = "application/json"
    if cookie:
        headers["Cookie"] = f"ZHUOYU_COLLAB_LOBBY={cookie}"
    if csrf:
        headers["X-CSRF-Token"] = csrf
    connection.request(method, path, encoded, headers)
    response = connection.getresponse()
    raw = response.read()
    response_headers = dict(response.getheaders())
    try:
        payload = json.loads(raw)
    except Exception:
        payload = {"code": "NON_JSON"}
    connection.close()
    return response.status, response_headers, payload


def login(name):
    fixture = config["users"][name]
    status, headers, payload = request(
        "POST", "/api/collaboration/auth/password-login",
        {"loginName": fixture["username"], "password": fixture["password"]}
    )
    if status != 200 or payload.get("code") != "OK":
        sys.exit(1)
    cookies = SimpleCookie()
    cookies.load(headers.get("Set-Cookie", headers.get("set-cookie", "")))
    cookie = cookies["ZHUOYU_COLLAB_LOBBY"].value
    csrf = payload["data"]["csrfToken"]
    record_session_secrets(cookie, csrf)
    return cookie, csrf


def expect_ok(method, path, cookie, csrf=None, body=None, label="request"):
    status, _, payload = request(method, path, body=body, cookie=cookie, csrf=csrf)
    if status != 200 or payload.get("code") != "OK":
        print(
            f"rejoin-{label} status={status} "
            f"code={payload.get('code', 'MISSING')}",
            file=sys.stderr,
        )
        sys.exit(1)
    return payload["data"]


bravo_cookie, bravo_csrf = login("bravo")
expect_ok(
    "POST", f"/api/collaboration/projects/{config['projectA']}:enter",
    bravo_cookie, bravo_csrf, label="enter"
)

# A new membership episode must not reactivate the old workspace or expose the
# private conversation/history from the prior episode.
status, _, payload = request(
    "GET", f"/api/collaboration/projects/{config['projectA']}/conversations",
    cookie=runtime["bravoCookie"]
)
if status != 401 or payload.get("code") not in {
    "COLLAB_SESSION_STALE", "COLLAB_SESSION_EXPIRED"
}:
    print(
        "rejoin-old-workspace "
        f"status={status} code={payload.get('code', 'MISSING')}",
        file=sys.stderr,
    )
    sys.exit(1)

conversation_data = expect_ok(
    "GET", f"/api/collaboration/projects/{config['projectA']}/conversations",
    bravo_cookie, label="conversation-list"
)
if runtime["directId"] in {
    item.get("conversationId") for item in conversation_data.get("items", [])
}:
    print("rejoin-old-direct-visible", file=sys.stderr)
    sys.exit(1)

history = expect_ok(
    "GET",
    f"/api/collaboration/projects/{config['projectA']}/conversations/"
    f"{runtime['discussionA']}/messages?limit=50",
    bravo_cookie, label="old-history"
)
if runtime["preRevokeMessageId"] in {
    item.get("messageId") for item in history.get("items", [])
}:
    print("rejoin-old-message-visible", file=sys.stderr)
    sys.exit(1)

status, _, payload = request(
    "PUT",
    f"/api/collaboration/projects/{config['projectA']}/conversations/"
    f"{runtime['discussionA']}/read-position",
    {"lastReadMessageId": runtime["preRevokeMessageId"]},
    bravo_cookie,
    bravo_csrf,
)
if status != 404 or payload.get("code") != "COLLAB_CONVERSATION_NOT_FOUND":
    print(
        "rejoin-old-read-position "
        f"status={status} code={payload.get('code', 'MISSING')}",
        file=sys.stderr,
    )
    sys.exit(1)

alpha_cookie, alpha_csrf = login("alpha")
expect_ok(
    "POST", f"/api/collaboration/projects/{config['projectA']}:enter",
    alpha_cookie, alpha_csrf, label="alpha-enter"
)
new_message = expect_ok(
    "POST",
    f"/api/collaboration/projects/{config['projectA']}/conversations/"
    f"{runtime['discussionA']}/messages",
    alpha_cookie,
    alpha_csrf,
    {
        "clientMessageKey": "client_" + secrets.token_hex(16),
        "type": "TEXT",
        "text": config["sentinel"] + "_AFTER_REJOIN",
        "mentionedMemberIds": [],
    },
    label="new-message",
)["message"]
new_history = expect_ok(
    "GET",
    f"/api/collaboration/projects/{config['projectA']}/conversations/"
    f"{runtime['discussionA']}/messages?limit=50",
    bravo_cookie, label="new-history"
)
if new_message["messageId"] not in {
    item.get("messageId") for item in new_history.get("items", [])
}:
    print("rejoin-new-message-hidden", file=sys.stderr)
    sys.exit(1)
PY
then
  pass "重新加入创建新成员周期：旧会话/私聊/历史/已读位置不可复活，新消息可见"
else
  fail "重新加入的成员周期隔离或新消息可见性异常"
  exit 1
fi

# The formal retained-candidate load gate deliberately reuses this script's
# short-lived 0600 fixture state.  It must run before audit/log inspection and
# before the EXIT trap removes credentials and fixture rows.  A smoke override
# from an interactive shell is explicitly discarded so this path can only
# produce the full 30-minute Gate B evidence.
if (
  unset SMOKE_READ_ROUNDS
  COLLAB_MESSAGING_LOAD_STATE_FILE="${CREDENTIAL_FILE}" \
    COLLAB_MESSAGING_SESSION_SECRET_FILE="${SESSION_SECRET_FILE}" \
    CANDIDATE_LOG_FILE="${CANDIDATE_LOG_FILE}" \
    DB_CONTAINER="${DB_CONTAINER}" \
    COLLAB_ORIGIN="${COLLAB_ORIGIN}" \
    bash "${ROOT_DIR}/scripts/dev/check-collaboration-messaging-load.sh"
); then
  pass "100 会话、20 并发发送与 30 分钟增量读取门禁通过"
else
  fail "Gate B 正式负载门禁失败"
  exit 1
fi

AUDIT_SENTINEL_COUNT="$(db_exec "
  SELECT
    (SELECT COUNT(*) FROM collab_audit_logs
      WHERE project_id IN (${PROJECT_A_ID}, ${PROJECT_B_ID})
        AND CAST(details_json AS CHAR) LIKE '%${MESSAGE_SENTINEL}%')
    +
    (SELECT COUNT(*) FROM core_audit_logs
      WHERE project_id IN (${PROJECT_A_ID}, ${PROJECT_B_ID})
        AND CAST(details_json AS CHAR) LIKE '%${MESSAGE_SENTINEL}%');
")"
if [[ "${AUDIT_SENTINEL_COUNT}" == "0" ]]; then
  pass "消息正文未写入核心或协同审计详情"
else
  fail "消息正文进入了审计详情"
  exit 1
fi

AUDIT_RESULT_COUNTS="$(db_exec "
  SELECT CONCAT(
    COALESCE(SUM(CASE WHEN JSON_UNQUOTE(JSON_EXTRACT(details_json, '$.after.result')) = 'SENT' THEN 1 ELSE 0 END), 0), '|',
    COALESCE(SUM(CASE WHEN JSON_UNQUOTE(JSON_EXTRACT(details_json, '$.after.result')) = 'DEDUPLICATED' THEN 1 ELSE 0 END), 0), '|',
    COALESCE(SUM(CASE WHEN JSON_UNQUOTE(JSON_EXTRACT(details_json, '$.after.result')) = 'IDEMPOTENCY_CONFLICT' THEN 1 ELSE 0 END), 0), '|',
    COALESCE(SUM(CASE WHEN JSON_UNQUOTE(JSON_EXTRACT(details_json, '$.after.result')) = 'RATE_LIMITED' THEN 1 ELSE 0 END), 0), '|',
    COALESCE(SUM(CASE WHEN JSON_UNQUOTE(JSON_EXTRACT(details_json, '$.after.result')) = 'REJECTED' THEN 1 ELSE 0 END), 0)
  )
  FROM collab_audit_logs
  WHERE project_id IN (${PROJECT_A_ID}, ${PROJECT_B_ID})
    AND action_code = 'collaboration.message.send';
")"
IFS='|' read -r AUDIT_SENT AUDIT_DEDUPLICATED AUDIT_CONFLICT AUDIT_RATE_LIMITED AUDIT_REJECTED \
  <<<"${AUDIT_RESULT_COUNTS}"
if [[ "${AUDIT_SENT:-0}" =~ ^[1-9][0-9]*$ \
  && "${AUDIT_DEDUPLICATED:-0}" =~ ^[1-9][0-9]*$ \
  && "${AUDIT_CONFLICT:-0}" =~ ^[1-9][0-9]*$ \
  && "${AUDIT_RATE_LIMITED:-0}" =~ ^[1-9][0-9]*$ \
  && "${AUDIT_REJECTED:-0}" =~ ^[1-9][0-9]*$ ]]; then
  pass "发送、去重、冲突、限流和拒绝均留下脱敏业务审计"
else
  fail "消息发送结果审计不完整"
  exit 1
fi

LOG_TAIL_FILE="${STATE_DIR}/candidate-log-tail.txt"
LOG_IDENTITY_AFTER="$(log_file_identity "${CANDIDATE_LOG_FILE}")"
LOG_CURRENT_BYTES="$(wc -c <"${CANDIDATE_LOG_FILE}" | tr -d ' ')"
if [[ "${LOG_IDENTITY_AFTER}" != "${LOG_IDENTITY_BEFORE}" \
  || ! "${LOG_CURRENT_BYTES}" =~ ^[0-9]+$ \
  || "${LOG_CURRENT_BYTES}" -lt "${LOG_START_BYTES}" ]]; then
  fail "候选日志在验收期间发生轮转或截断，不能证明脱敏门禁"
  exit 1
fi
tail -c "+$((LOG_START_BYTES + 1))" "${CANDIDATE_LOG_FILE}" >"${LOG_TAIL_FILE}"
if grep -Fq "${MESSAGE_SENTINEL}" "${LOG_TAIL_FILE}"; then
  fail "消息正文出现在候选运行日志"
  exit 1
fi
while IFS= read -r secret; do
  [[ -n "${secret}" ]] || continue
  if grep -Fq -- "${secret}" "${LOG_TAIL_FILE}"; then
    fail "一次性候选凭据出现在运行日志"
    exit 1
  fi
done < <(jq -r '
  .users[]?.password
  | select(type == "string" and length > 0)
' "${CREDENTIAL_FILE}")
while IFS= read -r secret; do
  [[ -n "${secret}" ]] || continue
  if grep -Fq -- "${secret}" "${LOG_TAIL_FILE}"; then
    fail "会话 Cookie 或 CSRF 出现在运行日志"
    exit 1
  fi
done <"${SESSION_SECRET_FILE}"
pass "消息正文、密码、Cookie 和 CSRF 均未进入候选运行日志"

REJOIN_STATE="$(db_exec "
  SELECT CONCAT(
    (SELECT COUNT(*)
     FROM core_user_project_roles
     WHERE user_id = ${BRAVO_USER_ID}
       AND project_id = ${PROJECT_A_ID}
       AND deleted = 0),
    ':',
    (SELECT COUNT(*)
     FROM collab_project_members
     WHERE user_id = ${BRAVO_USER_ID}
       AND project_id = ${PROJECT_A_ID}
       AND status = 'ACTIVE'
       AND messaging_episode >= 2)
  );
")"
if [[ "${REJOIN_STATE}" == "1:1" ]]; then
  pass "DataHub 重新授权与新成员周期均已持久化"
else
  fail "重新授权或成员周期台账异常"
  exit 1
fi
