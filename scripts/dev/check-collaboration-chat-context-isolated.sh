#!/usr/bin/env bash
# Collaboration CHAT context hotfix acceptance.
#
# This script only exercises an already-running loopback candidate. It never
# starts or stops the application and rejects port 8080. The supplied
# permission-control hook must prove that it targets an isolated test
# environment before it may revoke the test actor's central CHAT grants.
#
# Required environment:
#   BASE_URL                         http://127.0.0.1:<candidate-port>
#   COLLAB_ORIGIN                    Allowed Collaboration Origin
#   PROJECT_ID                       Dedicated test project id
#   CREDENTIALS_FILE                 Owner-only JSON file:
#                                      {"loginName":"...","password":"..."}
#   CHAT_PERMISSION_CONTROL_HOOK     Absolute executable path
#   CHAT_PERMISSION_SUBJECT          Hook-specific test actor selector
#   ACK_ISOLATED_CANDIDATE           Must be YES
#   ALLOW_CENTRAL_CHAT_PERMISSION_MUTATION
#                                    Must be YES
#
# Hook contract:
#   hook assert-isolated
#   hook revoke
#   hook restore
#
# The hook receives only these non-secret environment values:
#   COLLAB_CHAT_PROJECT_ID
#   COLLAB_CHAT_PERMISSION_SUBJECT
#   COLLAB_CHAT_REQUIRED_PERMISSIONS
#
# "revoke" must remove the test actor's effective central
# CHAT:VIEW/SEND/MENTION:PROJECT grants while leaving its account, project
# access, and Collaboration membership active. "restore" must restore exactly
# those grants. Hook stdout/stderr is never copied to the acceptance log.
set -euo pipefail
set +x

usage() {
  cat <<'USAGE'
Usage:
  BASE_URL=http://127.0.0.1:18184 \
  COLLAB_ORIGIN=https://collab.zhuoyusmart.top \
  PROJECT_ID=<isolated-test-project-id> \
  CREDENTIALS_FILE=/absolute/path/to/owner-only-credentials.json \
  CHAT_PERMISSION_CONTROL_HOOK=/absolute/path/to/permission-hook \
  CHAT_PERMISSION_SUBJECT=<isolated-test-actor-selector> \
  ACK_ISOLATED_CANDIDATE=YES \
  ALLOW_CENTRAL_CHAT_PERMISSION_MUTATION=YES \
  scripts/dev/check-collaboration-chat-context-isolated.sh

The candidate, dedicated test actor/project, and permission hook must already
exist. This script does not start services, create accounts, or contact port
8080. It sends one non-secret marker message to the dedicated test project.
USAGE
}

die() {
  printf '  [FAIL] %s\n' "$1" >&2
  exit 1
}

pass() {
  printf '  [PASS] %s\n' "$1"
}

env_value() {
  printenv "$1" 2>/dev/null || true
}

BASE_URL="$(env_value BASE_URL)"
COLLAB_ORIGIN="$(env_value COLLAB_ORIGIN)"
PROJECT_ID="$(env_value PROJECT_ID)"
CREDENTIALS_FILE="$(env_value CREDENTIALS_FILE)"
CHAT_PERMISSION_CONTROL_HOOK="$(env_value CHAT_PERMISSION_CONTROL_HOOK)"
CHAT_PERMISSION_SUBJECT="$(env_value CHAT_PERMISSION_SUBJECT)"
ACK_ISOLATED_CANDIDATE="$(env_value ACK_ISOLATED_CANDIDATE)"
ALLOW_CENTRAL_CHAT_PERMISSION_MUTATION="$(
  env_value ALLOW_CENTRAL_CHAT_PERMISSION_MUTATION
)"

if [[ "$#" -gt 0 ]]; then
  if [[ "$#" -eq 1 && "$1" == "--help" ]]; then
    usage
    exit 0
  fi
  usage >&2
  exit 2
fi

for command in mktemp python3 rm chmod printenv; do
  command -v "$command" >/dev/null 2>&1 \
    || die "缺少验收依赖：$command"
done

[[ "$ACK_ISOLATED_CANDIDATE" == "YES" ]] \
  || die "必须显式设置 ACK_ISOLATED_CANDIDATE=YES"
[[ "$ALLOW_CENTRAL_CHAT_PERMISSION_MUTATION" == "YES" ]] \
  || die "必须显式允许隔离环境中央 CHAT 权限撤销与恢复"
[[ "$BASE_URL" =~ ^http://127\.0\.0\.1:[0-9]+/?$ ]] \
  || die "BASE_URL 必须是显式端口的 127.0.0.1 HTTP 候选地址"
[[ "$BASE_URL" != "http://127.0.0.1:8080" \
  && "$BASE_URL" != "http://127.0.0.1:8080/" ]] \
  || die "拒绝访问正式 8080"
[[ "$PROJECT_ID" =~ ^[1-9][0-9]*$ ]] \
  || die "PROJECT_ID 必须是正整数"
[[ "$CREDENTIALS_FILE" == /* ]] \
  || die "CREDENTIALS_FILE 必须是绝对路径"
[[ -f "$CREDENTIALS_FILE" && ! -L "$CREDENTIALS_FILE" ]] \
  || die "凭据文件必须是普通文件且不能是符号链接"
[[ "$CHAT_PERMISSION_CONTROL_HOOK" == /* ]] \
  || die "CHAT_PERMISSION_CONTROL_HOOK 必须是绝对路径"
[[ -f "$CHAT_PERMISSION_CONTROL_HOOK" \
  && ! -L "$CHAT_PERMISSION_CONTROL_HOOK" \
  && -x "$CHAT_PERMISSION_CONTROL_HOOK" ]] \
  || die "权限控制钩子必须是可执行普通文件且不能是符号链接"
[[ "$CHAT_PERMISSION_SUBJECT" =~ ^[A-Za-z0-9_.@+-]+$ ]] \
  || die "CHAT_PERMISSION_SUBJECT 必须是非空安全测试账号选择器"

STATE_DIR="$(mktemp -d "/tmp/collab-chat-context-$$_XXXXXXXX")"
chmod 700 "$STATE_DIR"
STATE_FILE="$STATE_DIR/runtime-state.json"
HOOK_OUTPUT_FILE="$STATE_DIR/hook-output.log"
RESTORE_REQUIRED="false"

run_permission_hook() {
  local action="$1"
  : >"$HOOK_OUTPUT_FILE"
  chmod 600 "$HOOK_OUTPUT_FILE"
  if COLLAB_CHAT_PROJECT_ID="$PROJECT_ID" \
    COLLAB_CHAT_PERMISSION_SUBJECT="$CHAT_PERMISSION_SUBJECT" \
    COLLAB_CHAT_REQUIRED_PERMISSIONS="CHAT:VIEW:PROJECT,CHAT:SEND:PROJECT,CHAT:MENTION:PROJECT" \
    "$CHAT_PERMISSION_CONTROL_HOOK" "$action" \
      >"$HOOK_OUTPUT_FILE" 2>&1; then
    : >"$HOOK_OUTPUT_FILE"
    return 0
  fi
  : >"$HOOK_OUTPUT_FILE"
  return 1
}

cleanup() {
  local exit_code=$?
  trap - EXIT INT TERM
  set +e
  set +x
  if [[ "$RESTORE_REQUIRED" == "true" ]]; then
    if run_permission_hook restore; then
      RESTORE_REQUIRED="false"
      printf '  [PASS] 中断后已恢复隔离账号中央 CHAT 权限\n'
    else
      printf '  [FAIL] 中断后无法恢复隔离账号中央 CHAT 权限\n' >&2
      exit_code=1
    fi
  fi
  if ! rm -rf "$STATE_DIR"; then
    printf '  [FAIL] 无法清理本地临时状态\n' >&2
    exit_code=1
  fi
  exit "$exit_code"
}

trap cleanup EXIT
trap 'exit 130' INT
trap 'exit 143' TERM

run_phase() {
  local phase="$1"
  PHASE="$phase" \
  BASE_URL="$BASE_URL" \
  COLLAB_ORIGIN="$COLLAB_ORIGIN" \
  PROJECT_ID="$PROJECT_ID" \
  CREDENTIALS_FILE="$CREDENTIALS_FILE" \
  STATE_FILE="$STATE_FILE" \
  python3 - <<'PY'
from http.cookies import SimpleCookie
from pathlib import Path
from urllib.parse import urlencode, urlsplit
import http.client
import json
import os
import secrets
import stat
import sys


REQUIRED_CHAT = {
    "CHAT:VIEW:PROJECT",
    "CHAT:SEND:PROJECT",
    "CHAT:MENTION:PROJECT",
}
PHASE = os.environ["PHASE"]
BASE_URL = os.environ["BASE_URL"]
ORIGIN = os.environ["COLLAB_ORIGIN"]
PROJECT_ID = int(os.environ["PROJECT_ID"])
CREDENTIALS_PATH = Path(os.environ["CREDENTIALS_FILE"])
STATE_PATH = Path(os.environ["STATE_FILE"])
BASE = None
CREDENTIALS = {"loginName": "", "password": ""}


class AcceptanceFailure(Exception):
    def __init__(self, label, status=None, code=None):
        super().__init__(label)
        self.label = label
        self.status = status
        self.code = code


def reject(label, status=None, code=None):
    raise AcceptanceFailure(label, status, code)


def require_private_regular_file(path, label):
    try:
        file_stat = path.lstat()
    except OSError:
        reject(label)
    if (
        path.is_symlink()
        or not stat.S_ISREG(file_stat.st_mode)
        or file_stat.st_uid != os.getuid()
        or file_stat.st_mode & 0o077
    ):
        reject(label)


def parse_inputs():
    base = urlsplit(BASE_URL)
    if (
        base.scheme != "http"
        or base.hostname != "127.0.0.1"
        or base.port is None
        or base.port == 8080
        or base.username is not None
        or base.password is not None
        or base.path not in ("", "/")
        or base.query
        or base.fragment
    ):
        reject("candidate boundary")

    origin = urlsplit(ORIGIN)
    if (
        origin.scheme not in {"http", "https"}
        or not origin.hostname
        or origin.username is not None
        or origin.password is not None
        or origin.path not in ("", "/")
        or origin.query
        or origin.fragment
    ):
        reject("Origin boundary")

    require_private_regular_file(CREDENTIALS_PATH, "credential file boundary")
    try:
        credentials = json.loads(CREDENTIALS_PATH.read_text(encoding="utf-8"))
    except Exception:
        reject("credential file format")
    if not isinstance(credentials, dict):
        reject("credential file format")
    login_name = credentials.get("loginName")
    password = credentials.get("password")
    if (
        not isinstance(login_name, str)
        or not login_name.strip()
        or len(login_name) > 160
        or "\n" in login_name
        or "\r" in login_name
        or not isinstance(password, str)
        or not password
        or len(password) > 1024
        or "\n" in password
        or "\r" in password
    ):
        reject("credential file fields")
    if set(credentials) != {"loginName", "password"}:
        reject("credential file fields")
    return base, {"loginName": login_name, "password": password}


class Session:
    def __init__(self, cookie, csrf):
        self.cookie = cookie
        self.csrf = csrf


def request(method, path, session=None, body=None, include_origin=True):
    connection = http.client.HTTPConnection(
        BASE.hostname,
        BASE.port,
        timeout=20,
    )
    headers = {"Accept": "application/json"}
    if include_origin:
        headers["Origin"] = ORIGIN
    if session is not None:
        headers["Cookie"] = "ZHUOYU_COLLAB_LOBBY=" + session.cookie
    encoded = None
    if body is not None:
        encoded = json.dumps(
            body,
            ensure_ascii=False,
            separators=(",", ":"),
        ).encode("utf-8")
        headers["Content-Type"] = "application/json"
    if method in {"POST", "PUT", "PATCH", "DELETE"} and session is not None:
        headers["X-CSRF-Token"] = session.csrf
    try:
        connection.request(method, path, body=encoded, headers=headers)
        response = connection.getresponse()
        raw = response.read(1_000_001)
        response_headers = response.getheaders()
        status_code = response.status
    except Exception:
        reject("candidate request transport")
    finally:
        connection.close()
    if len(raw) > 1_000_000:
        reject("candidate response size", status_code, "OVERSIZED")
    try:
        payload = json.loads(raw.decode("utf-8"))
    except Exception:
        reject("candidate response JSON", status_code, "NON_JSON")
    if not isinstance(payload, dict):
        reject("candidate response envelope", status_code, "INVALID")
    return status_code, response_headers, payload


def require_ok(result, label):
    status_code, _, payload = result
    code = payload.get("code")
    if status_code != 200 or code != "OK":
        reject(label, status_code, code)
    if "data" not in payload:
        reject(label, status_code, "MISSING_DATA")
    return payload["data"]


def require_forbidden(result, label):
    status_code, _, payload = result
    code = payload.get("code")
    if status_code != 403 or code != "COLLAB_ACTION_FORBIDDEN":
        reject(label, status_code, code)


def login():
    result = request(
        "POST",
        "/api/collaboration/auth/password-login",
        body={
            "loginName": CREDENTIALS["loginName"],
            "password": CREDENTIALS["password"],
        },
    )
    data = require_ok(result, "password login")
    _, headers, _ = result
    cookies = SimpleCookie()
    for key, value in headers:
        if key.lower() == "set-cookie":
            cookies.load(value)
    lobby = cookies.get("ZHUOYU_COLLAB_LOBBY")
    csrf = data.get("csrfToken") if isinstance(data, dict) else None
    if (
        lobby is None
        or not lobby.value
        or not isinstance(csrf, str)
        or not csrf
        or "\n" in lobby.value
        or "\n" in csrf
    ):
        reject("hardened login fields")
    return Session(lobby.value, csrf)


def enter_project(session):
    data = require_ok(
        request(
            "POST",
            f"/api/collaboration/projects/{PROJECT_ID}:enter",
            session=session,
        ),
        "enter dedicated project",
    )
    if not isinstance(data, dict) or data.get("projectId") != PROJECT_ID:
        reject("enter project scope echo")


def project_context(session):
    data = require_ok(
        request(
            "GET",
            f"/api/collaboration/projects/{PROJECT_ID}/context",
            session=session,
        ),
        "project context",
    )
    if not isinstance(data, dict) or data.get("projectId") != PROJECT_ID:
        reject("context project scope echo")
    permissions = data.get("permissions")
    if (
        not isinstance(permissions, list)
        or any(not isinstance(value, str) for value in permissions)
    ):
        reject("context permission shape")
    chat_permissions = [
        value for value in permissions if value.startswith("CHAT:")
    ]
    if len(chat_permissions) != len(set(chat_permissions)):
        reject("duplicate CHAT context permissions")
    return set(chat_permissions)


def conversation_list(session):
    data = require_ok(
        request(
            "GET",
            (
                f"/api/collaboration/projects/{PROJECT_ID}/conversations?"
                + urlencode({"limit": 50})
            ),
            session=session,
        ),
        "conversation list",
    )
    if not isinstance(data, dict) or data.get("projectId") != PROJECT_ID:
        reject("conversation project scope echo")
    items = data.get("items")
    if not isinstance(items, list):
        reject("conversation list shape")
    discussions = [
        item
        for item in items
        if isinstance(item, dict)
        and item.get("type") == "PROJECT_DISCUSSION"
        and isinstance(item.get("conversationId"), str)
        and item.get("conversationId")
    ]
    if len(discussions) != 1:
        reject("unique project discussion")
    return discussions[0]["conversationId"]


def message_page(session, conversation_id):
    data = require_ok(
        request(
            "GET",
            (
                f"/api/collaboration/projects/{PROJECT_ID}/conversations/"
                f"{conversation_id}/messages?"
                + urlencode({"limit": 50})
            ),
            session=session,
        ),
        "message page",
    )
    if (
        not isinstance(data, dict)
        or data.get("projectId") != PROJECT_ID
        or data.get("conversationId") != conversation_id
        or not isinstance(data.get("items"), list)
    ):
        reject("message page scope echo")
    return data["items"]


def mention_candidates(session):
    data = require_ok(
        request(
            "GET",
            (
                f"/api/collaboration/projects/{PROJECT_ID}/mention-candidates?"
                + urlencode({"limit": 20})
            ),
            session=session,
        ),
        "mention candidates",
    )
    if (
        not isinstance(data, dict)
        or data.get("projectId") != PROJECT_ID
        or not isinstance(data.get("items"), list)
    ):
        reject("mention candidate scope echo")


def write_state(state):
    encoded = json.dumps(
        state,
        ensure_ascii=False,
        separators=(",", ":"),
    ).encode("utf-8")
    try:
        descriptor = os.open(
            STATE_PATH,
            os.O_WRONLY | os.O_CREAT | os.O_EXCL,
            0o600,
        )
        with os.fdopen(descriptor, "wb") as handle:
            handle.write(encoded)
    except Exception:
        reject("runtime state write")


def read_state():
    require_private_regular_file(STATE_PATH, "runtime state boundary")
    try:
        state = json.loads(STATE_PATH.read_text(encoding="utf-8"))
    except Exception:
        reject("runtime state format")
    if not isinstance(state, dict) or set(state) != {
        "conversationId",
        "messageId",
        "messageText",
        "oldCookie",
        "oldCsrf",
        "rejectedText",
    }:
        reject("runtime state format")
    if any(
        not isinstance(value, str)
        or not value
        or "\n" in value
        or "\r" in value
        for value in state.values()
    ):
        reject("runtime state fields")
    return state


def run_before():
    status_code, _, health = request(
        "GET",
        "/actuator/health",
        include_origin=False,
    )
    if status_code != 200 or health.get("status") != "UP":
        reject("candidate health", status_code, health.get("status"))

    session = login()
    enter_project(session)
    if project_context(session) != REQUIRED_CHAT:
        reject("context must contain exactly three central CHAT permissions")

    conversation_id = conversation_list(session)
    message_page(session, conversation_id)
    mention_candidates(session)

    marker = "CHATCTX_ACCEPTANCE_" + secrets.token_hex(12)
    rejected_marker = "CHATCTX_REVOKED_REJECT_" + secrets.token_hex(12)
    data = require_ok(
        request(
            "POST",
            (
                f"/api/collaboration/projects/{PROJECT_ID}/conversations/"
                f"{conversation_id}/messages"
            ),
            session=session,
            body={
                "clientMessageKey": "client_" + secrets.token_hex(16),
                "type": "TEXT",
                "text": marker,
                "mentionedMemberIds": [],
            },
        ),
        "discussion send",
    )
    message = data.get("message") if isinstance(data, dict) else None
    if (
        not isinstance(message, dict)
        or not isinstance(message.get("messageId"), str)
        or not message.get("messageId")
        or message.get("text") != marker
    ):
        reject("discussion send response")
    items = message_page(session, conversation_id)
    if not any(
        isinstance(item, dict)
        and item.get("messageId") == message["messageId"]
        and item.get("text") == marker
        for item in items
    ):
        reject("sent message read-back")
    write_state(
        {
            "conversationId": conversation_id,
            "messageId": message["messageId"],
            "messageText": marker,
            "oldCookie": session.cookie,
            "oldCsrf": session.csrf,
            "rejectedText": rejected_marker,
        }
    )


def assert_chat_revoked(session, state, session_label):
    if project_context(session):
        reject(f"{session_label} context retained CHAT permission")

    require_forbidden(
        request(
            "GET",
            f"/api/collaboration/projects/{PROJECT_ID}/conversations?limit=20",
            session=session,
        ),
        f"{session_label} conversation list",
    )
    require_forbidden(
        request(
            "GET",
            (
                f"/api/collaboration/projects/{PROJECT_ID}/conversations/"
                f"{state['conversationId']}/messages?limit=20"
            ),
            session=session,
        ),
        f"{session_label} message page",
    )
    require_forbidden(
        request(
            "GET",
            (
                f"/api/collaboration/projects/{PROJECT_ID}/mention-candidates?"
                "limit=20"
            ),
            session=session,
        ),
        f"{session_label} mention candidates",
    )
    require_forbidden(
        request(
            "POST",
            (
                f"/api/collaboration/projects/{PROJECT_ID}/conversations/"
                f"{state['conversationId']}/messages"
            ),
            session=session,
            body={
                "clientMessageKey": "client_" + secrets.token_hex(16),
                "type": "TEXT",
                "text": state["rejectedText"],
                "mentionedMemberIds": [],
            },
        ),
        f"{session_label} discussion send",
    )


def run_revoked():
    state = read_state()

    old_session = Session(state["oldCookie"], state["oldCsrf"])
    assert_chat_revoked(old_session, state, "pre-revocation workspace")

    fresh_session = login()
    enter_project(fresh_session)
    assert_chat_revoked(fresh_session, state, "fresh workspace")


def run_restored():
    state = read_state()
    session = login()
    enter_project(session)
    if project_context(session) != REQUIRED_CHAT:
        reject("restored context CHAT permissions")
    items = message_page(session, state["conversationId"])
    if not any(
        isinstance(item, dict)
        and item.get("messageId") == state["messageId"]
        and item.get("text") == state["messageText"]
        for item in items
    ):
        reject("restored message read")
    if any(
        isinstance(item, dict)
        and item.get("text") == state["rejectedText"]
        for item in items
    ):
        reject("revoked send changed message state")
    mention_candidates(session)


try:
    BASE, CREDENTIALS = parse_inputs()
    if PHASE == "preflight":
        pass
    elif PHASE == "before":
        run_before()
    elif PHASE == "revoked":
        run_revoked()
    elif PHASE == "restored":
        run_restored()
    else:
        reject("unknown phase")
except AcceptanceFailure as failure:
    details = ""
    if failure.status is not None or failure.code is not None:
        safe_code = (
            failure.code
            if isinstance(failure.code, str)
            and failure.code
            and len(failure.code) <= 80
            and all(character.isupper() or character.isdigit() or character == "_"
                    for character in failure.code)
            else "INVALID"
        )
        details = (
            f" status={failure.status if failure.status is not None else 'MISSING'}"
            f" code={safe_code}"
        )
    print(f"  [FAIL] {PHASE}: {failure.label}{details}", file=sys.stderr)
    sys.exit(1)
except Exception as failure:
    print(
        f"  [FAIL] {PHASE}: unexpected {type(failure).__name__}",
        file=sys.stderr,
    )
    sys.exit(1)
finally:
    CREDENTIALS["password"] = ""
PY
}

printf 'Collaboration CHAT context isolated acceptance\n'

run_phase preflight
pass "候选地址、Origin 与 owner-only 凭据文件通过 fail-closed 输入检查"

if run_permission_hook assert-isolated; then
  pass "权限钩子确认目标是隔离测试环境"
else
  die "权限钩子未确认隔离测试环境（钩子输出已抑制）"
fi

run_phase before
pass "候选健康，context 含 CHAT VIEW/SEND/MENTION，消息读写与提及候选接口正常"

RESTORE_REQUIRED="true"
if run_permission_hook revoke; then
  pass "隔离账号中央 CHAT 权限已受控撤销"
else
  die "中央 CHAT 权限撤销失败（钩子输出已抑制）"
fi

run_phase revoked
pass "撤权后旧 workspace 与新登录会话的 context 均清空 CHAT，消息读/写/提及均为 403"

if run_permission_hook restore; then
  RESTORE_REQUIRED="false"
  pass "隔离账号中央 CHAT 权限已恢复"
else
  die "中央 CHAT 权限恢复失败（钩子输出已抑制）"
fi

run_phase restored
pass "恢复后 context 与消息读取恢复，撤权期间未产生消息"

printf '\nCOLLABORATION-CHAT-CONTEXT isolated result: PASS\n'
