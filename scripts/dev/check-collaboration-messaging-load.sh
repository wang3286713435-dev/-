#!/usr/bin/env bash
# Gate B retained-candidate load gate for collaboration messaging.
#
# Required input:
#   COLLAB_MESSAGING_LOAD_STATE_FILE=/absolute/path/to/credentials.json
#
# The state is compatible with the 0600 credentials.json created by
# check-collaboration-messaging-isolated.sh after its fixture setup. The fixture
# owner remains responsible for its lifetime and cleanup. This gate never owns
# application or database lifecycle and never prints credentials or message
# bodies.
set -euo pipefail
umask 077

ROOT_DIR="$(cd "$(dirname "$0")/../.." && pwd)"
readonly BASE_URL='http://127.0.0.1:18184'
readonly CANDIDATE_PORT='18184'
readonly DB_HOST='127.0.0.1'
readonly DB_PORT='13326'
readonly FORMAL_PORT='8080'
readonly SESSION_COUNT=100
readonly SEND_COUNT=20
readonly INVALID_SEND_COUNT=20
readonly RATE_LIMIT_PROBE_COUNT=20
readonly SMALL_POOL_MAX=10
readonly EXPECTED_ORIGIN="${COLLAB_ORIGIN:-https://collab.zhuoyusmart.top}"
export EXPECTED_ORIGIN
readonly FORMAL_READ_ROUNDS=600
readonly FORMAL_DURATION_SECONDS=1800
readonly POLL_INTERVAL_SECONDS=3
readonly CSRF_REFRESH_ROUNDS=80
readonly RATE_LIMIT_SETTLE_SECONDS=11
readonly READ_P95_LIMIT_SECONDS=1.0
readonly SEND_P95_LIMIT_SECONDS=2.0
readonly EXPECTED_AUDIT_DELTA=20

READ_ROUNDS="${FORMAL_READ_ROUNDS}"
RUN_MODE='FORMAL'
if [[ -n "${SMOKE_READ_ROUNDS:-}" ]]; then
  [[ "${SMOKE_READ_ROUNDS}" =~ ^[1-9][0-9]*$ ]] \
    || {
      printf 'Gate B load smoke configuration: FAIL\n' >&2
      exit 1
    }
  READ_ROUNDS="${SMOKE_READ_ROUNDS}"
  RUN_MODE='SMOKE_ONLY'
fi
readonly READ_ROUNDS RUN_MODE

STATE_FILE="${COLLAB_MESSAGING_LOAD_STATE_FILE:-}"
SESSION_SECRET_FILE="${COLLAB_MESSAGING_SESSION_SECRET_FILE:-}"
DB_CONTAINER="${DB_CONTAINER:-zhuoyu-collab-launch-mysql}"
CANDIDATE_LOG_FILE="${CANDIDATE_LOG_FILE:-}"
TMP_DIR=""
SUMMARY_FILE=""
CANDIDATE_PID=""
CANDIDATE_FINGERPRINT_BEFORE=""
FORMAL_FINGERPRINT_BEFORE=""
DB_ROOT_PASSWORD=""
DB_NAME=""
PROJECT_ID=""
LOG_START_BYTES="0"
LOG_IDENTITY_BEFORE=""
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
  local pid health jar_path jar_hash
  pid="$(listener_pid "${FORMAL_PORT}")"
  health="$(health_state "${FORMAL_PORT}")"
  jar_path=""
  jar_hash=""
  if [[ -n "${pid}" ]]; then
    jar_path="$(process_jar_path "${pid}")"
    if [[ "${jar_path}" == /* && -f "${jar_path}" && ! -L "${jar_path}" ]]; then
      jar_hash="$(shasum -a 256 "${jar_path}" | awk '{print $1}')"
    fi
  fi
  printf '%s|%s|%s' "${pid}" "${jar_hash}" "${health}"
}

candidate_fingerprint() {
  local pid health
  pid="$(listener_pid "${CANDIDATE_PORT}")"
  health="$(health_state "${CANDIDATE_PORT}")"
  printf '%s|%s' "${pid}" "${health}"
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
value = next(
    (part[len(prefix):] for part in shlex.split(command) if part.startswith(prefix)),
    "",
)
sys.exit(0 if len(value.encode("utf-8")) >= int(os.environ["MINIMUM"]) else 1)
PY
}

container_env_value() {
  local key="$1"
  docker inspect "${DB_CONTAINER}" --format '{{json .Config.Env}}' \
    | ENV_KEY="${key}" python3 -c '
import json, os, sys
prefix = os.environ["ENV_KEY"] + "="
for item in json.load(sys.stdin):
    if item.startswith(prefix):
        print(item[len(prefix):])
        break
'
}

db_status_value() {
  local key="$1"
  MYSQL_PWD="${DB_ROOT_PASSWORD}" docker exec -i -e MYSQL_PWD "${DB_CONTAINER}" \
    mysql --default-character-set=utf8mb4 -uroot -N -B \
    -e "SHOW GLOBAL STATUS LIKE '${key}';" \
    | awk 'NR == 1 {print $2}'
}

db_variable_value() {
  local key="$1"
  MYSQL_PWD="${DB_ROOT_PASSWORD}" docker exec -i -e MYSQL_PWD "${DB_CONTAINER}" \
    mysql --default-character-set=utf8mb4 -uroot -N -B \
    -e "SHOW GLOBAL VARIABLES LIKE '${key}';" \
    | awk 'NR == 1 {print $2}'
}

db_audit_counts() {
  local project_id="${1}"
  [[ "${project_id}" =~ ^[1-9][0-9]*$ ]] || return 1
  MYSQL_PWD="${DB_ROOT_PASSWORD}" docker exec -i -e MYSQL_PWD "${DB_CONTAINER}" \
    mysql --default-character-set=utf8mb4 -uroot -N -B "${DB_NAME}" \
    -e "
      SELECT CONCAT(
        COALESCE(SUM(CASE
          WHEN JSON_UNQUOTE(JSON_EXTRACT(details_json, '$.after.result')) = 'SENT'
          THEN 1 ELSE 0 END), 0), '|',
        COALESCE(SUM(CASE
          WHEN JSON_UNQUOTE(JSON_EXTRACT(details_json, '$.after.result')) = 'REJECTED'
          THEN 1 ELSE 0 END), 0), '|',
        COALESCE(SUM(CASE
          WHEN JSON_UNQUOTE(JSON_EXTRACT(details_json, '$.after.result')) = 'RATE_LIMITED'
          THEN 1 ELSE 0 END), 0)
      )
      FROM collab_audit_logs
      WHERE project_id = ${project_id}
        AND action_code = 'collaboration.message.send';
    "
}

finalize() {
  local exit_code="${1:-$?}"
  trap - EXIT INT TERM
  set +e

  if [[ -n "${FORMAL_FINGERPRINT_BEFORE}" ]]; then
    if [[ "$(formal_fingerprint)" == "${FORMAL_FINGERPRINT_BEFORE}" ]]; then
      pass "正式 8080 PID、JAR 与 UP 健康指纹前后不变"
    else
      fail "正式 8080 PID、JAR 或健康状态发生变化"
      exit_code=1
    fi
  fi

  if [[ -n "${CANDIDATE_FINGERPRINT_BEFORE}" ]]; then
    if [[ "$(candidate_fingerprint)" == "${CANDIDATE_FINGERPRINT_BEFORE}" ]]; then
      pass "候选 18184 PID 与 UP 健康指纹前后不变"
    else
      fail "候选 18184 PID 或健康状态发生变化"
      exit_code=1
    fi
  fi

  if [[ -n "${TMP_DIR}" ]]; then
    if ! rm -rf "${TMP_DIR}" || [[ -e "${TMP_DIR}" ]]; then
      fail "负载门禁临时证据目录清理失败"
      exit_code=1
    fi
  fi

  if [[ "${exit_code}" -ne 0 ]]; then
    if [[ "${FAIL}" -eq 0 ]]; then
      fail "负载门禁在完成证据链前异常退出"
    fi
    exit_code=1
  fi

  if [[ "${RUN_MODE}" == 'FORMAL' ]]; then
    printf '\nCOLLABORATION-MESSAGING load candidate result: PASS=%s FAIL=%s\n' \
      "${PASS}" "${FAIL}"
  else
    printf '\nCOLLABORATION-MESSAGING load candidate smoke result: SMOKE_ONLY PASS=%s FAIL=%s\n' \
      "${PASS}" "${FAIL}"
  fi
  if [[ "${FAIL}" -ne 0 ]]; then
    exit_code=1
  fi
  exit "${exit_code}"
}

trap 'finalize $?' EXIT
trap 'finalize 130' INT
trap 'finalize 143' TERM

printf 'Gate B collaboration messaging retained-candidate load gate\n'
cd "${ROOT_DIR}"

for command in awk curl docker grep head id lsof mktemp ps python3 rm sed shasum stat tr wc; do
  command -v "${command}" >/dev/null 2>&1 \
    || die "缺少负载门禁依赖：${command}"
done

[[ -n "${STATE_FILE}" ]] \
  || die "必须显式设置 COLLAB_MESSAGING_LOAD_STATE_FILE"
[[ "${STATE_FILE}" == /* ]] || die "状态文件必须使用绝对路径"
[[ -f "${STATE_FILE}" && -r "${STATE_FILE}" ]] \
  || die "状态文件不存在或不可读"
[[ ! -L "${STATE_FILE}" ]] || die "状态文件不得为软链接"

if stat -f '%Lp' "${STATE_FILE}" >/dev/null 2>&1; then
  STATE_FILE_MODE="$(stat -f '%Lp' "${STATE_FILE}")"
  STATE_FILE_UID="$(stat -f '%u' "${STATE_FILE}")"
else
  STATE_FILE_MODE="$(stat -c '%a' "${STATE_FILE}")"
  STATE_FILE_UID="$(stat -c '%u' "${STATE_FILE}")"
fi
[[ "${STATE_FILE_MODE}" == '600' ]] || die "状态文件权限必须精确为 0600"
[[ "${STATE_FILE_UID}" == "$(id -u)" ]] || die "状态文件必须属于当前执行用户"

[[ -n "${SESSION_SECRET_FILE}" ]] \
  || die "必须显式设置 COLLAB_MESSAGING_SESSION_SECRET_FILE"
[[ "${SESSION_SECRET_FILE}" == /* ]] || die "会话秘密清单必须使用绝对路径"
[[ -f "${SESSION_SECRET_FILE}" && -r "${SESSION_SECRET_FILE}" \
  && -w "${SESSION_SECRET_FILE}" ]] || die "会话秘密清单不存在或不可读写"
[[ ! -L "${SESSION_SECRET_FILE}" ]] || die "会话秘密清单不得为软链接"
if stat -f '%Lp' "${SESSION_SECRET_FILE}" >/dev/null 2>&1; then
  SESSION_SECRET_FILE_MODE="$(stat -f '%Lp' "${SESSION_SECRET_FILE}")"
  SESSION_SECRET_FILE_UID="$(stat -f '%u' "${SESSION_SECRET_FILE}")"
else
  SESSION_SECRET_FILE_MODE="$(stat -c '%a' "${SESSION_SECRET_FILE}")"
  SESSION_SECRET_FILE_UID="$(stat -c '%u' "${SESSION_SECRET_FILE}")"
fi
[[ "${SESSION_SECRET_FILE_MODE}" == '600' ]] \
  || die "会话秘密清单权限必须精确为 0600"
[[ "${SESSION_SECRET_FILE_UID}" == "$(id -u)" ]] \
  || die "会话秘密清单必须属于当前执行用户"

if ! STATE_FILE="${STATE_FILE}" python3 - <<'PY'
from pathlib import Path
import json
import os
import re
import sys

path = Path(os.environ["STATE_FILE"])
try:
    config = json.loads(path.read_text(encoding="utf-8"))
except Exception:
    raise SystemExit(1)

if config.get("baseUrl") != "http://127.0.0.1:18184":
    raise SystemExit(1)
if config.get("origin") != os.environ["EXPECTED_ORIGIN"]:
    raise SystemExit(1)
if not isinstance(config.get("projectA"), int) or config["projectA"] <= 0:
    raise SystemExit(1)
if re.fullmatch(r"GATEBMSG[A-Za-z0-9]+", str(config.get("sentinel", ""))) is None:
    raise SystemExit(1)

users = config.get("users")
if not isinstance(users, dict):
    raise SystemExit(1)
seen = set()
for name, suffix in (("alpha", "a"), ("bravo", "b")):
    fixture = users.get(name)
    if not isinstance(fixture, dict):
        raise SystemExit(1)
    username = fixture.get("username")
    password = fixture.get("password")
    if re.fullmatch(rf"gatebmsg_[A-Za-z0-9]+_{suffix}", str(username or "")) is None:
        raise SystemExit(1)
    if not isinstance(password, str) or len(password.encode("utf-8")) < 32:
        raise SystemExit(1)
    if username in seen:
        raise SystemExit(1)
    seen.add(username)

runtime = config.get("runtime")
if isinstance(runtime, dict) and runtime.get("discussionA") is not None:
    if re.fullmatch(r"cnv_[0-9a-f]{32}", str(runtime["discussionA"])) is None:
        raise SystemExit(1)
sys.exit(0)
PY
then
  die "状态文件不是 Gate B 隔离夹具的安全输入"
fi
pass "显式 Gate B 夹具状态已通过 0600、所有者与内容边界检查"

PROJECT_ID="$(STATE_FILE="${STATE_FILE}" python3 - <<'PY'
import json
import os

with open(os.environ["STATE_FILE"], encoding="utf-8") as handle:
    print(json.load(handle)["projectA"])
PY
)"
[[ "${PROJECT_ID}" =~ ^[1-9][0-9]*$ ]] \
  || die "无法从已验证状态中读取夹具项目"

CANDIDATE_PID="$(listener_pid "${CANDIDATE_PORT}")"
[[ -n "${CANDIDATE_PID}" ]] \
  || die "18184 没有已保留候选；本门禁不会代为启动"
if ! lsof -nP -a -p "${CANDIDATE_PID}" \
  -iTCP:"${CANDIDATE_PORT}" -sTCP:LISTEN \
  | grep -Fq '127.0.0.1:18184'; then
  die "18184 候选没有仅绑定 127.0.0.1"
fi

docker inspect "${DB_CONTAINER}" >/dev/null 2>&1 \
  || die "隔离 MySQL 容器不可读"
if ! docker inspect "${DB_CONTAINER}" --format '{{json .HostConfig.PortBindings}}' \
  | python3 -c '
import json, sys
bindings = json.load(sys.stdin).get("3306/tcp") or []
assert bindings == [{"HostIp": "127.0.0.1", "HostPort": "13326"}], bindings
'; then
  die "隔离 MySQL 必须仅映射 127.0.0.1:13326"
fi

DB_NAME="$(container_env_value MYSQL_DATABASE)"
DB_ROOT_PASSWORD="$(container_env_value MYSQL_ROOT_PASSWORD)"
if [[ -z "${DB_ROOT_PASSWORD}" \
  || ! "${DB_NAME}" =~ ^delivery_[A-Za-z0-9_]*(collab|candidate|isolated)[A-Za-z0-9_]*$ \
  || "${DB_NAME}" == 'delivery_platform' ]]; then
  die "13326 schema 或容器运行时凭据不符合隔离候选边界"
fi

DELIVERY_DB_URL="$(process_env_value "${CANDIDATE_PID}" DELIVERY_DB_URL)"
if [[ ! "${DELIVERY_DB_URL}" =~ ^jdbc:mysql://127\.0\.0\.1:13326/${DB_NAME}([?].*)?$ ]]; then
  die "18184 未精确绑定 127.0.0.1:13326 隔离 schema"
fi
[[ "$(process_env_value "${CANDIDATE_PID}" SPRING_PROFILES_ACTIVE)" == 'preprod' ]] \
  || die "18184 必须使用 preprod 配置档"
[[ "$(process_env_value "${CANDIDATE_PID}" DELIVERY_COLLABORATION_MESSAGING_ENABLED)" == 'true' ]] \
  || die "18184 未启用候选消息开关"
process_env_min_length "${CANDIDATE_PID}" \
  DELIVERY_COLLABORATION_MESSAGING_CURSOR_SECRET 32 \
  || die "18184 的游标签名密钥不满足候选安全边界"
CANDIDATE_POOL_SIZE="$(process_env_value \
  "${CANDIDATE_PID}" SPRING_DATASOURCE_HIKARI_MAXIMUM_POOL_SIZE)"
if [[ ! "${CANDIDATE_POOL_SIZE}" =~ ^[1-9][0-9]*$ \
  || "${CANDIDATE_POOL_SIZE}" -gt "${SMALL_POOL_MAX}" ]]; then
  die "18184 候选 Hikari 连接池上限必须显式设置且 <=10"
fi

[[ "$(health_state "${CANDIDATE_PORT}")" == 'UP' ]] \
  || die "18184 候选健康检查失败"
CANDIDATE_FINGERPRINT_BEFORE="$(candidate_fingerprint)"
[[ "${CANDIDATE_FINGERPRINT_BEFORE}" == "${CANDIDATE_PID}|UP" ]] \
  || die "无法记录候选 18184 PID 与 UP 健康指纹"

FORMAL_FINGERPRINT_BEFORE="$(formal_fingerprint)"
[[ "${FORMAL_FINGERPRINT_BEFORE}" =~ ^[0-9]+\|[0-9a-f]{64}\|UP$ ]] \
  || die "无法记录正式 8080 PID、JAR 与 UP 健康指纹"
pass "18184/13326 候选绑定与 8080 只读指纹已 fail-closed 固定"
pass "18184 Hikari 候选连接池上限已锁定为 <=10"

[[ -n "${CANDIDATE_LOG_FILE}" ]] \
  || die "必须显式提供候选运行日志"
[[ "${CANDIDATE_LOG_FILE}" == /* \
  && -f "${CANDIDATE_LOG_FILE}" \
  && -r "${CANDIDATE_LOG_FILE}" \
  && ! -L "${CANDIDATE_LOG_FILE}" ]] \
  || die "候选日志路径不可安全检查"
if ! process_writes_file "${CANDIDATE_PID}" "${CANDIDATE_LOG_FILE}"; then
  die "候选日志不是 18184 当前进程的可写日志文件"
fi
LOG_IDENTITY_BEFORE="$(log_file_identity "${CANDIDATE_LOG_FILE}")"
LOG_START_BYTES="$(wc -c <"${CANDIDATE_LOG_FILE}" | tr -d ' ')"
[[ "${LOG_IDENTITY_BEFORE}" =~ ^[0-9]+:[0-9]+$ \
  && "${LOG_START_BYTES}" =~ ^[0-9]+$ ]] \
  || die "无法锁定候选日志文件身份"
pass "候选日志已按设备与 inode 锁定，可检查凭据、正文与连接池信号"

DB_ERRORS_BEFORE="$(db_status_value Connection_errors_max_connections)"
DB_MAX_USED_BEFORE="$(db_status_value Max_used_connections)"
DB_MAX_CONNECTIONS="$(db_variable_value max_connections)"
if [[ ! "${DB_ERRORS_BEFORE}" =~ ^[0-9]+$ \
  || ! "${DB_MAX_USED_BEFORE}" =~ ^[0-9]+$ \
  || ! "${DB_MAX_CONNECTIONS}" =~ ^[1-9][0-9]*$ \
  || "${DB_MAX_USED_BEFORE}" -ge "${DB_MAX_CONNECTIONS}" ]]; then
  die "负载前 MySQL 连接池状态不可安全接受"
fi
pass "负载前 MySQL 连接错误与最大使用连接数已记录"

AUDIT_COUNTS_BEFORE="$(db_audit_counts "${PROJECT_ID}")"
IFS='|' read -r AUDIT_SENT_BEFORE AUDIT_REJECTED_BEFORE \
  AUDIT_RATE_LIMITED_BEFORE <<<"${AUDIT_COUNTS_BEFORE}"
if [[ ! "${AUDIT_SENT_BEFORE}" =~ ^[0-9]+$ \
  || ! "${AUDIT_REJECTED_BEFORE}" =~ ^[0-9]+$ \
  || ! "${AUDIT_RATE_LIMITED_BEFORE}" =~ ^[0-9]+$ ]]; then
  die "负载前消息审计基线不可读"
fi
pass "负载前夹具项目的消息审计基线已记录"

TMP_DIR="$(mktemp -d '/tmp/collaboration-messaging-load.XXXXXX')"
SUMMARY_FILE="${TMP_DIR}/summary.json"

export STATE_FILE BASE_URL SESSION_COUNT SEND_COUNT INVALID_SEND_COUNT
export RATE_LIMIT_PROBE_COUNT READ_ROUNDS RUN_MODE FORMAL_DURATION_SECONDS
export POLL_INTERVAL_SECONDS RATE_LIMIT_SETTLE_SECONDS
export CSRF_REFRESH_ROUNDS
export READ_P95_LIMIT_SECONDS SEND_P95_LIMIT_SECONDS
export SUMMARY_FILE CANDIDATE_LOG_FILE LOG_START_BYTES LOG_IDENTITY_BEFORE
export SESSION_SECRET_FILE

if ! python3 - <<'PY'
from collections import Counter
from concurrent.futures import ThreadPoolExecutor
from dataclasses import dataclass, field
from http.cookies import SimpleCookie
from pathlib import Path
from urllib.parse import urlencode, urlsplit
import http.client
import json
import math
import os
import re
import secrets
import sys
import threading
import time

SESSION_COUNT = int(os.environ["SESSION_COUNT"])
SEND_COUNT = int(os.environ["SEND_COUNT"])
INVALID_SEND_COUNT = int(os.environ["INVALID_SEND_COUNT"])
RATE_LIMIT_PROBE_COUNT = int(os.environ["RATE_LIMIT_PROBE_COUNT"])
READ_ROUNDS = int(os.environ["READ_ROUNDS"])
RUN_MODE = os.environ["RUN_MODE"]
FORMAL_DURATION_SECONDS = float(os.environ["FORMAL_DURATION_SECONDS"])
POLL_INTERVAL_SECONDS = float(os.environ["POLL_INTERVAL_SECONDS"])
CSRF_REFRESH_ROUNDS = int(os.environ["CSRF_REFRESH_ROUNDS"])
RATE_LIMIT_SETTLE_SECONDS = float(os.environ["RATE_LIMIT_SETTLE_SECONDS"])
READ_P95_LIMIT_SECONDS = float(os.environ["READ_P95_LIMIT_SECONDS"])
SEND_P95_LIMIT_SECONDS = float(os.environ["SEND_P95_LIMIT_SECONDS"])

with open(os.environ["STATE_FILE"], encoding="utf-8") as handle:
    config = json.load(handle)

base = urlsplit(os.environ["BASE_URL"])
origin = config["origin"]
project_id = config["projectA"]
body_sentinel = f"{config['sentinel']}_LOAD_{secrets.token_hex(8)}"
summary_path = Path(os.environ["SUMMARY_FILE"])
candidate_log_file = os.environ.get("CANDIDATE_LOG_FILE", "")
log_start_bytes = int(os.environ.get("LOG_START_BYTES", "0"))

status_counts = Counter()
status_lock = threading.Lock()
session_secret_lock = threading.Lock()


class LoadGateFailure(Exception):
    pass


def record_session_secrets(cookie, csrf):
    if not cookie or not csrf or "\n" in cookie or "\n" in csrf:
        raise LoadGateFailure("login returned an invalid session secret")
    record = f"{cookie}\n{csrf}\n".encode("utf-8")
    with session_secret_lock:
        descriptor = os.open(
            os.environ["SESSION_SECRET_FILE"],
            os.O_WRONLY | os.O_APPEND,
        )
        try:
            os.write(descriptor, record)
        finally:
            os.close(descriptor)


@dataclass
class Session:
    label: str
    principal: str
    username: str
    password: str
    cookie: str = ""
    csrf: str = ""
    cursor: str = ""
    seen: set[str] = field(default_factory=set)
    duplicates: set[str] = field(default_factory=set)


def api(method, path, session=None, body=None, include_csrf=True):
    connection = http.client.HTTPConnection(base.hostname, base.port, timeout=20)
    headers = {"Accept": "application/json", "Origin": origin}
    encoded = None
    if session is not None and session.cookie:
        headers["Cookie"] = f"ZHUOYU_COLLAB_LOBBY={session.cookie}"
    if body is not None:
        encoded = json.dumps(body, ensure_ascii=False).encode("utf-8")
        headers["Content-Type"] = "application/json"
    if (
        include_csrf
        and method in {"POST", "PUT", "PATCH", "DELETE"}
        and session is not None
    ):
        headers["X-CSRF-Token"] = session.csrf
    started = time.perf_counter()
    try:
        connection.request(method, path, body=encoded, headers=headers)
        response = connection.getresponse()
        raw = response.read()
        response_headers = {key.lower(): value for key, value in response.getheaders()}
        status = response.status
    except Exception:
        raise LoadGateFailure("network request failed") from None
    finally:
        connection.close()
    elapsed = time.perf_counter() - started
    with status_lock:
        status_counts[status] += 1
    try:
        payload = json.loads(raw.decode("utf-8"))
    except Exception:
        payload = None
    return status, response_headers, payload, elapsed


def require_ok(status, payload, label):
    if status in {401, 403}:
        raise LoadGateFailure(f"{label} rejected authentication or authorization")
    if status >= 500:
        raise LoadGateFailure(f"{label} returned a server error")
    if status != 200 or not isinstance(payload, dict) or payload.get("code") != "OK":
        raise LoadGateFailure(f"{label} returned a non-success response")
    data = payload.get("data")
    if not isinstance(data, dict):
        raise LoadGateFailure(f"{label} omitted response data")
    return data


def require_expected(status, payload, expected_status, expected_code, label):
    if status in {401, 403}:
        raise LoadGateFailure(f"{label} rejected authentication or authorization")
    if status >= 500:
        raise LoadGateFailure(f"{label} returned a server error")
    code = payload.get("code") if isinstance(payload, dict) else None
    if status != expected_status or code != expected_code:
        raise LoadGateFailure(f"{label} did not return its stable rejection")


def login(index):
    principal = "alpha" if index % 2 == 0 else "bravo"
    fixture = config["users"][principal]
    session = Session(
        label=f"session-{index:03d}",
        principal=principal,
        username=fixture["username"],
        password=fixture["password"],
    )
    status, headers, payload, _ = api(
        "POST",
        "/api/collaboration/auth/password-login",
        body={"loginName": session.username, "password": session.password},
    )
    data = require_ok(status, payload, "login")
    cookies = SimpleCookie()
    cookies.load(headers.get("set-cookie", ""))
    morsel = cookies.get("ZHUOYU_COLLAB_LOBBY")
    csrf = data.get("csrfToken")
    if morsel is None or not morsel.value or not isinstance(csrf, str) or not csrf:
        raise LoadGateFailure("login omitted hardened session fields")
    session.cookie = morsel.value
    session.csrf = csrf
    record_session_secrets(session.cookie, session.csrf)
    return session


def bootstrap_csrf(session):
    status, _, payload, _ = api(
        "POST",
        "/api/collaboration/auth/csrf:bootstrap",
        session=session,
        include_csrf=False,
    )
    data = require_ok(status, payload, "CSRF bootstrap")
    csrf = data.get("csrfToken")
    if not isinstance(csrf, str) or not csrf:
        raise LoadGateFailure("CSRF bootstrap omitted a token")
    session.csrf = csrf
    record_session_secrets(session.cookie, session.csrf)


def enter(session):
    status, _, payload, _ = api(
        "POST", f"/api/collaboration/projects/{project_id}:enter", session=session
    )
    if (
        status == 403
        and isinstance(payload, dict)
        and payload.get("code") == "COLLABORATION_CSRF_INVALID"
    ):
        bootstrap_csrf(session)
        status, _, payload, _ = api(
            "POST", f"/api/collaboration/projects/{project_id}:enter", session=session
        )
    data = require_ok(status, payload, "project entry")
    if data.get("projectId") != project_id:
        raise LoadGateFailure("project entry scope mismatch")


def verify_csrf_recovery(session):
    session.csrf = "csrf_invalid_gate_b_probe"
    enter(session)


def discover_discussion(session):
    status, _, payload, _ = api(
        "GET", f"/api/collaboration/projects/{project_id}/conversations", session=session
    )
    data = require_ok(status, payload, "conversation discovery")
    if data.get("projectId") != project_id:
        raise LoadGateFailure("conversation discovery scope mismatch")
    discussions = [
        item for item in data.get("items", [])
        if isinstance(item, dict) and item.get("type") == "PROJECT_DISCUSSION"
    ]
    if len(discussions) != 1:
        raise LoadGateFailure("project discussion is not unique")
    conversation_id = discussions[0].get("conversationId")
    if re.fullmatch(r"cnv_[0-9a-f]{32}", str(conversation_id or "")) is None:
        raise LoadGateFailure("project discussion id is invalid")
    expected = (config.get("runtime") or {}).get("discussionA")
    if expected is not None and expected != conversation_id:
        raise LoadGateFailure("fixture discussion id drifted")
    return conversation_id


def verify_approved_project_routes(session):
    runtime = config.get("runtime") or {}
    counterpart_member_id = runtime.get("bravoMemberId")
    expected_direct_id = runtime.get("directId")
    if re.fullmatch(r"mbr_[0-9a-f]{32}", str(counterpart_member_id or "")) is None:
        raise LoadGateFailure("fixture counterpart member id is invalid")
    status, _, payload, _ = api(
        "POST",
        f"/api/collaboration/projects/{project_id}/direct-conversations",
        session=session,
        body={"memberId": counterpart_member_id},
    )
    direct = require_ok(status, payload, "approved direct conversation route")
    conversation = direct.get("conversation")
    if (
        direct.get("projectId") != project_id
        or not isinstance(conversation, dict)
        or conversation.get("conversationId") != expected_direct_id
    ):
        raise LoadGateFailure("approved direct conversation route returned another scope")

    status, _, payload, _ = api(
        "GET",
        f"/api/collaboration/projects/{project_id}/unread-summary",
        session=session,
    )
    unread = require_ok(status, payload, "approved unread summary route")
    if (
        unread.get("projectId") != project_id
        or not isinstance(unread.get("unreadCount"), int)
        or not isinstance(unread.get("mentionCount"), int)
        or unread["unreadCount"] < 0
        or unread["mentionCount"] < 0
    ):
        raise LoadGateFailure("approved unread summary route returned invalid counts")


def initial_read(session, conversation_id):
    status, _, payload, _ = api(
        "GET",
        f"/api/collaboration/projects/{project_id}/conversations/"
        f"{conversation_id}/messages?limit=50",
        session=session,
    )
    data = require_ok(status, payload, "initial message read")
    if data.get("projectId") != project_id or data.get("conversationId") != conversation_id:
        raise LoadGateFailure("initial message scope mismatch")
    cursor = data.get("incrementalCursor")
    if not isinstance(cursor, str) or not cursor:
        raise LoadGateFailure("initial message read omitted incremental cursor")
    session.cursor = cursor


def incremental_read(session, conversation_id, barrier=None):
    if barrier is not None:
        barrier.wait(timeout=30)
    query = urlencode({"afterCursor": session.cursor, "limit": 50})
    status, _, payload, latency = api(
        "GET",
        f"/api/collaboration/projects/{project_id}/conversations/"
        f"{conversation_id}/messages?{query}",
        session=session,
    )
    data = require_ok(status, payload, "incremental message read")
    if data.get("projectId") != project_id or data.get("conversationId") != conversation_id:
        raise LoadGateFailure("incremental message scope mismatch")
    cursor = data.get("incrementalCursor")
    if not isinstance(cursor, str) or not cursor:
        raise LoadGateFailure("incremental message read omitted cursor")
    ids = []
    for item in data.get("items", []):
        if not isinstance(item, dict):
            raise LoadGateFailure("incremental message item is invalid")
        message_id = item.get("messageId")
        if re.fullmatch(r"msg_[0-9a-f]{32}", str(message_id or "")) is None:
            raise LoadGateFailure("incremental message id is invalid")
        ids.append(message_id)
    if len(ids) != len(set(ids)):
        raise LoadGateFailure("duplicate message occurred inside one response")
    repeated = session.seen.intersection(ids)
    session.duplicates.update(repeated)
    session.seen.update(ids)
    session.cursor = cursor
    return latency


def send_message(session, conversation_id, index, barrier):
    barrier.wait(timeout=30)
    client_key = f"load.{secrets.token_hex(12)}.{index}"
    status, _, payload, latency = api(
        "POST",
        f"/api/collaboration/projects/{project_id}/conversations/"
        f"{conversation_id}/messages",
        session=session,
        body={
            "clientMessageKey": client_key,
            "type": "TEXT",
            "text": f"{body_sentinel}_{index}",
            "mentionedMemberIds": [],
        },
    )
    data = require_ok(status, payload, "concurrent send")
    message = data.get("message")
    if (
        data.get("projectId") != project_id
        or data.get("conversationId") != conversation_id
        or data.get("clientMessageKey") != client_key
        or data.get("deduplicated") is not False
        or not isinstance(message, dict)
    ):
        raise LoadGateFailure("concurrent send response mismatch or unexplained deduplicated result")
    message_id = message.get("messageId")
    if re.fullmatch(r"msg_[0-9a-f]{32}", str(message_id or "")) is None:
        raise LoadGateFailure("concurrent send message id is invalid")
    return message_id, latency


def invalid_send(session, conversation_id, index, barrier):
    barrier.wait(timeout=30)
    status, _, payload, latency = api(
        "POST",
        f"/api/collaboration/projects/{project_id}/conversations/"
        f"{conversation_id}/messages",
        session=session,
        body={
            "clientMessageKey": f"invalid.{secrets.token_hex(12)}.{index}",
            "type": "TEXT",
            "text": "",
            "mentionedMemberIds": [],
        },
    )
    require_expected(status, payload, 400, "COLLAB_MESSAGE_INVALID", "invalid send")
    return latency


def rate_limit_probe(session, conversation_id, index, barrier):
    barrier.wait(timeout=30)
    status, headers, payload, latency = api(
        "POST",
        f"/api/collaboration/projects/{project_id}/conversations/"
        f"{conversation_id}/messages",
        session=session,
        body={
            "clientMessageKey": f"limited.{secrets.token_hex(12)}.{index}",
            "type": "TEXT",
            "text": f"{body_sentinel}_LIMITED_{index}",
            "mentionedMemberIds": [],
        },
    )
    require_expected(
        status,
        payload,
        429,
        "COLLAB_MESSAGE_RATE_LIMITED",
        "rate-limit probe",
    )
    retry_after = headers.get("retry-after", "")
    if not retry_after.isdigit() or int(retry_after) < 1:
        raise LoadGateFailure("rate-limit probe omitted Retry-After")
    return latency


def quantile_p95(values):
    if not values:
        raise LoadGateFailure("p95 sample is empty")
    ordered = sorted(values)
    return ordered[max(0, math.ceil(len(ordered) * 0.95) - 1)]


def inspect_candidate_log(sessions):
    try:
        status = os.stat(candidate_log_file)
        identity = f"{status.st_dev}:{status.st_ino}"
        if identity != os.environ["LOG_IDENTITY_BEFORE"]:
            raise LoadGateFailure("candidate log rotated during load")
        if status.st_size < log_start_bytes:
            raise LoadGateFailure("candidate log was truncated during load")
        with open(candidate_log_file, "rb") as handle:
            handle.seek(log_start_bytes)
            tail = handle.read().decode("utf-8", errors="replace")
    except LoadGateFailure:
        raise
    except Exception:
        raise LoadGateFailure("candidate log became unreadable") from None

    sensitive_values = [body_sentinel]
    for name in ("alpha", "bravo"):
        sensitive_values.append(config["users"][name]["password"])
    try:
        with open(os.environ["SESSION_SECRET_FILE"], encoding="utf-8") as handle:
            sensitive_values.extend(line.rstrip("\n") for line in handle)
    except Exception:
        raise LoadGateFailure("session secret ledger became unreadable") from None
    if any(value and value in tail for value in sensitive_values):
        raise LoadGateFailure("candidate log exposed a credential or message body")

    pool_exhaustion = re.compile(
        r"HikariPool.*(?:exhaust|timeout)|"
        r"connection is not available|"
        r"SQLTransientConnectionException|"
        r"too many connections|"
        r"unable to acquire JDBC connection|"
        r"could not obtain JDBC connection",
        re.IGNORECASE,
    )
    if pool_exhaustion.search(tail):
        raise LoadGateFailure("candidate log contains a pool exhaustion signal")
    audit_failure = re.compile(r"collaboration message audit failed", re.IGNORECASE)
    if audit_failure.search(tail):
        raise LoadGateFailure("candidate log contains a message audit write failure")
    return "checked"


def write_summary(payload):
    temporary = summary_path.with_suffix(".tmp")
    temporary.write_text(json.dumps(payload, sort_keys=True), encoding="utf-8")
    os.chmod(temporary, 0o600)
    temporary.replace(summary_path)


def main():
    if (
        SESSION_COUNT != 100
        or SEND_COUNT != 20
        or INVALID_SEND_COUNT != 20
        or RATE_LIMIT_PROBE_COUNT != 20
        or READ_ROUNDS < 1
    ):
        raise LoadGateFailure("fixed load shape changed")
    if RUN_MODE == "FORMAL" and READ_ROUNDS != 600:
        raise LoadGateFailure("formal read duration is not 600 rounds")

    time.sleep(RATE_LIMIT_SETTLE_SECONDS)
    with ThreadPoolExecutor(max_workers=10) as executor:
        sessions = list(executor.map(login, range(SESSION_COUNT)))
    if len(sessions) != SESSION_COUNT or len({session.cookie for session in sessions}) != SESSION_COUNT:
        raise LoadGateFailure("100 independent authenticated sessions were not issued")

    verify_csrf_recovery(sessions[0])
    with status_lock:
        status_counts.clear()

    with ThreadPoolExecutor(max_workers=20) as executor:
        list(executor.map(enter, sessions))
    conversation_id = discover_discussion(sessions[0])
    verify_approved_project_routes(sessions[0])

    with ThreadPoolExecutor(max_workers=SESSION_COUNT) as executor:
        list(executor.map(lambda session: initial_read(session, conversation_id), sessions))

    alpha_senders = [session for session in sessions if session.principal == "alpha"][:10]
    bravo_senders = [session for session in sessions if session.principal == "bravo"][:10]
    senders = alpha_senders + bravo_senders
    if len(senders) != SEND_COUNT:
        raise LoadGateFailure("20 send-capable sessions were not prepared")

    mixed_barrier = threading.Barrier(SESSION_COUNT + SEND_COUNT)
    read_latencies = []
    send_results = []
    poll_started = time.monotonic()
    time.sleep(POLL_INTERVAL_SECONDS)
    with ThreadPoolExecutor(max_workers=SESSION_COUNT + SEND_COUNT) as executor:
        read_futures = [
            executor.submit(incremental_read, session, conversation_id, mixed_barrier)
            for session in sessions
        ]
        send_futures = [
            executor.submit(send_message, session, conversation_id, index, mixed_barrier)
            for index, session in enumerate(senders)
        ]
        read_latencies.extend(future.result() for future in read_futures)
        send_results.extend(future.result() for future in send_futures)

    # Probe the rate limiter immediately after the ten accepted messages per
    # principal.  Running unrelated rejection work first could let the fixed
    # ten-second window expire and turn a healthy candidate into a false FAIL.
    rate_limit_barrier = threading.Barrier(RATE_LIMIT_PROBE_COUNT)
    with ThreadPoolExecutor(max_workers=RATE_LIMIT_PROBE_COUNT) as executor:
        rate_limit_futures = [
            executor.submit(
                rate_limit_probe,
                session,
                conversation_id,
                index,
                rate_limit_barrier,
            )
            for index, session in enumerate(senders)
        ]
        rate_limit_latencies = [future.result() for future in rate_limit_futures]

    invalid_barrier = threading.Barrier(INVALID_SEND_COUNT)
    with ThreadPoolExecutor(max_workers=INVALID_SEND_COUNT) as executor:
        invalid_futures = [
            executor.submit(
                invalid_send,
                session,
                conversation_id,
                index,
                invalid_barrier,
            )
            for index, session in enumerate(senders)
        ]
        invalid_latencies = [future.result() for future in invalid_futures]

    for round_index in range(1, READ_ROUNDS):
        time.sleep(POLL_INTERVAL_SECONDS)
        if round_index % CSRF_REFRESH_ROUNDS == 0:
            with ThreadPoolExecutor(max_workers=20) as executor:
                list(executor.map(bootstrap_csrf, sessions))
        if round_index % 100 == 0:
            with ThreadPoolExecutor(max_workers=20) as executor:
                list(executor.map(enter, sessions))
        with ThreadPoolExecutor(max_workers=SESSION_COUNT) as executor:
            futures = [
                executor.submit(incremental_read, session, conversation_id)
                for session in sessions
            ]
            read_latencies.extend(future.result() for future in futures)
    poll_elapsed = time.monotonic() - poll_started
    if poll_elapsed < READ_ROUNDS * POLL_INTERVAL_SECONDS:
        raise LoadGateFailure("incremental polling window ended before its fixed duration")
    if RUN_MODE == "FORMAL" and poll_elapsed < FORMAL_DURATION_SECONDS:
        raise LoadGateFailure("formal incremental polling window was shorter than 30 minutes")

    target_ids = {message_id for message_id, _ in send_results}
    if len(send_results) != SEND_COUNT or len(target_ids) != SEND_COUNT:
        raise LoadGateFailure("concurrent sends produced duplicate or missing message ids")
    for session in sessions:
        if session.duplicates:
            raise LoadGateFailure("duplicate incremental delivery was observed")
        if session.seen != target_ids:
            raise LoadGateFailure("incremental delivery has unexplained message loss or extras")

    if any(status in {401, 403} for status in status_counts):
        raise LoadGateFailure("load observed 401 or 403")
    if any(status >= 500 for status in status_counts):
        raise LoadGateFailure("load observed 5xx")

    send_latencies = [latency for _, latency in send_results]
    read_p95 = quantile_p95(read_latencies)
    send_p95 = quantile_p95(send_latencies)
    invalid_p95 = quantile_p95(invalid_latencies)
    rate_limit_p95 = quantile_p95(rate_limit_latencies)
    if read_p95 >= READ_P95_LIMIT_SECONDS:
        raise LoadGateFailure("incremental read p95 reached the one-second limit")
    if send_p95 >= SEND_P95_LIMIT_SECONDS:
        raise LoadGateFailure("send p95 reached the two-second limit")
    if invalid_p95 >= SEND_P95_LIMIT_SECONDS:
        raise LoadGateFailure("invalid-send p95 reached the two-second limit")
    if rate_limit_p95 >= SEND_P95_LIMIT_SECONDS:
        raise LoadGateFailure("rate-limit p95 reached the two-second limit")

    log_inspection = inspect_candidate_log(sessions)
    write_summary({
        "sessions": len(sessions),
        "sendCount": len(send_results),
        "invalidSendCount": len(invalid_latencies),
        "rateLimitedSendCount": len(rate_limit_latencies),
        "readCount": len(read_latencies),
        "readRounds": READ_ROUNDS,
        "pollElapsedSeconds": round(poll_elapsed, 6),
        "runMode": RUN_MODE,
        "readP95Seconds": round(read_p95, 9),
        "sendP95Seconds": round(send_p95, 9),
        "invalidSendP95Seconds": round(invalid_p95, 9),
        "rateLimitP95Seconds": round(rate_limit_p95, 9),
        "unauthorizedOrForbidden": sum(
            count for status, count in status_counts.items() if status in {401, 403}
        ),
        "serverErrors": sum(
            count for status, count in status_counts.items() if status >= 500
        ),
        "messagesObservedExactlyOncePerSession": True,
        "candidateLogInspection": log_inspection,
    })


try:
    main()
except Exception as error:
    detail = str(error) if isinstance(error, LoadGateFailure) else type(error).__name__
    print(
        f"Gate B load worker failed safely ({detail}); "
        "credentials and response bodies suppressed",
        file=sys.stderr,
    )
    raise SystemExit(1)
PY
then
  die "100 会话与 20 并发发送负载未通过（敏感响应已抑制）"
fi

AUDIT_COUNTS_AFTER="$(db_audit_counts "${PROJECT_ID}")"
IFS='|' read -r AUDIT_SENT_AFTER AUDIT_REJECTED_AFTER \
  AUDIT_RATE_LIMITED_AFTER <<<"${AUDIT_COUNTS_AFTER}"
if [[ ! "${AUDIT_SENT_AFTER}" =~ ^[0-9]+$ \
  || ! "${AUDIT_REJECTED_AFTER}" =~ ^[0-9]+$ \
  || ! "${AUDIT_RATE_LIMITED_AFTER}" =~ ^[0-9]+$ ]]; then
  die "负载后消息审计结果不可读"
fi
AUDIT_SENT_DELTA=$((AUDIT_SENT_AFTER - AUDIT_SENT_BEFORE))
AUDIT_REJECTED_DELTA=$((AUDIT_REJECTED_AFTER - AUDIT_REJECTED_BEFORE))
AUDIT_RATE_LIMITED_DELTA=$((
  AUDIT_RATE_LIMITED_AFTER - AUDIT_RATE_LIMITED_BEFORE
))
if [[ "${AUDIT_SENT_DELTA}" -ne "${EXPECTED_AUDIT_DELTA}" \
  || "${AUDIT_REJECTED_DELTA}" -ne "${EXPECTED_AUDIT_DELTA}" \
  || "${AUDIT_RATE_LIMITED_DELTA}" -ne "${EXPECTED_AUDIT_DELTA}" ]]; then
  die "本轮负载 SENT/REJECTED/RATE_LIMITED 审计未分别精确增加 20"
fi
pass "本轮负载 SENT/REJECTED/RATE_LIMITED 审计均精确增加 20"

DB_ERRORS_AFTER="$(db_status_value Connection_errors_max_connections)"
DB_MAX_USED_AFTER="$(db_status_value Max_used_connections)"
DB_THREADS_CONNECTED_AFTER="$(db_status_value Threads_connected)"
DB_THREADS_RUNNING_AFTER="$(db_status_value Threads_running)"
if [[ ! "${DB_ERRORS_AFTER}" =~ ^[0-9]+$ \
  || ! "${DB_MAX_USED_AFTER}" =~ ^[0-9]+$ \
  || ! "${DB_THREADS_CONNECTED_AFTER}" =~ ^[0-9]+$ \
  || ! "${DB_THREADS_RUNNING_AFTER}" =~ ^[0-9]+$ ]]; then
  die "负载后 MySQL 连接状态不可读"
fi
if [[ "${DB_ERRORS_AFTER}" -ne "${DB_ERRORS_BEFORE}" \
  || "${DB_MAX_USED_AFTER}" -ge "${DB_MAX_CONNECTIONS}" \
  || "${DB_THREADS_CONNECTED_AFTER}" -ge "${DB_MAX_CONNECTIONS}" \
  || "${DB_THREADS_RUNNING_AFTER}" -ge "${DB_MAX_CONNECTIONS}" ]]; then
  die "MySQL 出现连接上限错误或连接耗尽信号"
fi
pass "MySQL Connection_errors_max_connections 未增加且连接未触顶"

if ! python3 - <<'PY'
import json
import os
import sys

try:
    with open(os.environ["SUMMARY_FILE"], encoding="utf-8") as handle:
        summary = json.load(handle)
except Exception:
    raise SystemExit(1)

read_rounds = int(os.environ["READ_ROUNDS"])
run_mode = os.environ["RUN_MODE"]
expected = {
    "sessions": 100,
    "sendCount": 20,
    "invalidSendCount": 20,
    "rateLimitedSendCount": 20,
    "readCount": 100 * read_rounds,
    "readRounds": read_rounds,
    "runMode": run_mode,
    "unauthorizedOrForbidden": 0,
    "serverErrors": 0,
    "messagesObservedExactlyOncePerSession": True,
    "candidateLogInspection": "checked",
}
if any(summary.get(key) != value for key, value in expected.items()):
    raise SystemExit(1)
if not isinstance(summary.get("readP95Seconds"), (int, float)):
    raise SystemExit(1)
if not isinstance(summary.get("pollElapsedSeconds"), (int, float)):
    raise SystemExit(1)
if not isinstance(summary.get("sendP95Seconds"), (int, float)):
    raise SystemExit(1)
if not isinstance(summary.get("invalidSendP95Seconds"), (int, float)):
    raise SystemExit(1)
if not isinstance(summary.get("rateLimitP95Seconds"), (int, float)):
    raise SystemExit(1)
if (
    summary["pollElapsedSeconds"] < 3 * read_rounds
    or (run_mode == "FORMAL" and summary["pollElapsedSeconds"] < 1800)
    or summary["readP95Seconds"] >= 1.0
    or summary["sendP95Seconds"] >= 2.0
    or summary["invalidSendP95Seconds"] >= 2.0
    or summary["rateLimitP95Seconds"] >= 2.0
):
    raise SystemExit(1)

print(
    f"  [{'PASS' if run_mode == 'FORMAL' else 'SMOKE'}] "
    f"sessions=100 reads={100 * read_rounds} sends=20 "
    f"poll_elapsed={summary['pollElapsedSeconds']:.3f}s "
    f"read_p95={summary['readP95Seconds']:.6f}s "
    f"send_p95={summary['sendP95Seconds']:.6f}s "
    f"invalid_p95={summary['invalidSendP95Seconds']:.6f}s "
    f"rate_limit_p95={summary['rateLimitP95Seconds']:.6f}s "
    "invalid=20 rate_limited=20 401_403=0 5xx=0 duplicate_loss=0"
)
PY
then
  die "负载摘要缺失、漂移或超过 p95 阈值"
fi
PASS=$((PASS + 1))

if [[ "${RUN_MODE}" == 'FORMAL' ]]; then
  pass "100 个会话均在 600 轮增量读取中恰好一次收到 20 条确认消息"
  pass "正式候选负载门禁未操作服务生命周期，也未访问正式业务 API 或正式数据库"
else
  printf '  [SMOKE] 调试轮数=%s；结果不得用作正式 Gate B PASS\n' "${READ_ROUNDS}"
fi
exit 0
