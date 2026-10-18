#!/usr/bin/env bash
# Static-only contract for the Gate B retained-candidate load gate.
# This script must never contact the candidate or execute the load workload.
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "$0")/../.." && pwd)"
LOAD_SCRIPT="${ROOT_DIR}/scripts/dev/check-collaboration-messaging-load.sh"
ISOLATED_SCRIPT="${ROOT_DIR}/scripts/dev/check-collaboration-messaging-isolated.sh"

fail() {
  printf 'COLLABORATION-MESSAGING load static contract: FAIL (%s)\n' "$1" >&2
  exit 1
}

[[ -f "${LOAD_SCRIPT}" ]] || fail "load script is missing"
[[ -f "${ISOLATED_SCRIPT}" ]] || fail "isolated acceptance script is missing"
bash -n "${LOAD_SCRIPT}" || fail "bash syntax"
bash -n "${ISOLATED_SCRIPT}" || fail "isolated acceptance bash syntax"

LOAD_SCRIPT="${LOAD_SCRIPT}" ISOLATED_SCRIPT="${ISOLATED_SCRIPT}" \
  python3 - <<'PY' || exit 1
from pathlib import Path
import os
import re
import sys

path = Path(os.environ["LOAD_SCRIPT"])
source = path.read_text(encoding="utf-8")
isolated_source = Path(os.environ["ISOLATED_SCRIPT"]).read_text(encoding="utf-8")


def require(pattern: str, label: str) -> None:
    if re.search(pattern, source, re.MULTILINE | re.DOTALL) is None:
        print(f"COLLABORATION-MESSAGING load static contract: FAIL ({label})", file=sys.stderr)
        raise SystemExit(1)


def forbid(pattern: str, label: str) -> None:
    if re.search(pattern, source, re.MULTILINE | re.IGNORECASE) is not None:
        print(f"COLLABORATION-MESSAGING load static contract: FAIL ({label})", file=sys.stderr)
        raise SystemExit(1)


# Every embedded Python program must parse without running the load gate.
blocks = re.findall(r"<<'PY'\n(.*?)\nPY(?=\n|$)", source, re.DOTALL)
blocks.extend(re.findall(r"python3 -c '\n(.*?)\n'", source, re.DOTALL))
if not blocks:
    print("COLLABORATION-MESSAGING load static contract: FAIL (embedded Python missing)", file=sys.stderr)
    raise SystemExit(1)
for index, block in enumerate(blocks, start=1):
    try:
        compile(block, f"{path.name}:embedded-python-{index}", "exec")
    except SyntaxError as error:
        print(
            "COLLABORATION-MESSAGING load static contract: "
            f"FAIL (embedded Python {index}: {error.msg})",
            file=sys.stderr,
        )
        raise SystemExit(1)

# Fixed candidate, database, state-file, and retained-process boundaries.
require(r"BASE_URL=['\"]http://127\.0\.0\.1:18184['\"]", "candidate URL is not fixed")
require(r"CANDIDATE_PORT=['\"]18184['\"]", "candidate port is not fixed")
require(r"DB_HOST=['\"]127\.0\.0\.1['\"]", "database host is not fixed")
require(r"DB_PORT=['\"]13326['\"]", "database port is not fixed")
require(r"COLLAB_MESSAGING_LOAD_STATE_FILE", "explicit state input is not required")
require(r'\[\[\s+-n\s+"\$\{CANDIDATE_LOG_FILE\}"', "candidate log is not mandatory")
require(r"-L\s+['\"]?\$\{?STATE_FILE", "state symlink rejection is missing")
require(r"STATE_FILE_MODE.*600|file_mode.*0o600", "0600 state check is missing")
require(r"STATE_FILE_UID|st_uid", "state owner check is missing")
require(r"gatebmsg_", "isolated fixture marker is missing")
require(r"listener_pid.*CANDIDATE_PORT", "retained candidate PID check is missing")
require(r"DELIVERY_DB_URL", "candidate database binding check is missing")
require(r"jdbc:mysql://127\\?\.0\\?\.0\\?\.1:13326|127\\\.0\\\.0\\\.1:13326", "13326 JDBC binding check is missing")
require(r"LOG_IDENTITY_BEFORE", "candidate log identity is not pinned")
require(r"st_dev.*st_ino|log_file_identity", "candidate log rotation detection is missing")
require(r"st_size.*log_start_bytes|LOG_CURRENT_BYTES.*LOG_START_BYTES", "candidate log truncation detection is missing")
require(r"process_writes_file", "candidate log write descriptor is not verified")
require(r'"candidateLogInspection"\s*:\s*"checked"', "formal summary does not require checked log evidence")
require(r"json\.load\(sys\.stdin\)\.get\(['\"]status['\"]\)\s*==\s*['\"]UP['\"]", "top-level health parsing is missing")
require(r"COLLAB_MESSAGING_SESSION_SECRET_FILE", "load session secret ledger input is missing")
require(r"SESSION_SECRET_FILE_MODE.*600|session_secret_mode.*0o600", "load session secret ledger 0600 check is missing")
require(r"record_session_secrets\(session\.cookie,\s*session\.csrf\)", "load login credentials are not recorded")
require(r"CSRF_REFRESH_ROUNDS=80", "proactive CSRF renewal cadence is not fixed")
require(r"/api/collaboration/auth/csrf:bootstrap", "CSRF bootstrap route is missing")
require(r"include_csrf=False", "CSRF bootstrap incorrectly requires the expired token")
require(r"COLLABORATION_CSRF_INVALID", "exact CSRF renewal error code is not checked")
require(
    r"def bootstrap_csrf\(session\):.*?record_session_secrets\(session\.cookie,\s*session\.csrf\)",
    "renewed CSRF credentials are not recorded for secret scanning",
)
require(
    r"def enter\(session\):.*?status\s*==\s*403.*?COLLABORATION_CSRF_INVALID.*?bootstrap_csrf\(session\).*?api\(",
    "project entry does not perform one exact-code CSRF renewal retry",
)
require(
    r"verify_csrf_recovery\(sessions\[0\]\).*?status_counts\.clear\(\)",
    "the exact 403 CSRF recovery branch is not exercised before load metrics",
)
require(
    r"round_index\s*%\s*CSRF_REFRESH_ROUNDS\s*==\s*0.*?executor\.map\(bootstrap_csrf,\s*sessions\)",
    "long-running sessions are not proactively renewed",
)
require(r"trap\s+['\"][^\n]*finalize[^\n]*['\"]\s+EXIT", "load EXIT cleanup trap is missing")
require(r"trap\s+['\"][^\n]*finalize[^\n]*['\"]\s+INT", "load INT cleanup trap is missing")
require(r"trap\s+['\"][^\n]*finalize[^\n]*['\"]\s+TERM", "load TERM cleanup trap is missing")
require(r"trap\s+-\s+EXIT\s+INT\s+TERM", "load cleanup does not disarm recursive traps")
require(
    r'if\s+\[\[\s+"\$\{exit_code\}"\s+-ne\s+0\s+\]\]',
    "load cleanup can overwrite an early nonzero exit with a false PASS",
)
require(
    r"if\s+!\s+python3\s+-\s+<<'PY'.*?summary\s*=\s*json\.load",
    "summary validation is not executed directly from exported readonly inputs",
)


def require_process_writer_eof(candidate: str, label: str) -> None:
    function = re.search(
        r"process_writes_file\(\)\s*\{(.*?)^\}",
        candidate,
        re.MULTILINE | re.DOTALL,
    )
    if function is None or re.search(
        r"found\s*=\s*False.*?found\s*=\s*True.*?"
        r"raise SystemExit\(0 if found else 1\)",
        function.group(1),
        re.DOTALL,
    ) is None:
        print(
            "COLLABORATION-MESSAGING load static contract: "
            f"FAIL ({label} process_writes_file exits before stdin EOF)",
            file=sys.stderr,
        )
        raise SystemExit(1)


require_process_writer_eof(source, "load")
require_process_writer_eof(isolated_source, "isolated")

# Exact load shape and incremental polling semantics.
require(r"SESSION_COUNT=100", "100 authenticated sessions are not fixed")
require(r"SEND_COUNT=20", "20 concurrent sends are not fixed")
require(r"INVALID_SEND_COUNT=20", "20 invalid-send pool probes are not fixed")
require(r"RATE_LIMIT_PROBE_COUNT=20", "20 rate-limit pool probes are not fixed")
require(r"SMALL_POOL_MAX=10", "small candidate pool ceiling is not fixed")
require(r"SPRING_DATASOURCE_HIKARI_MAXIMUM_POOL_SIZE", "explicit candidate pool binding is missing")
require(r"FORMAL_READ_ROUNDS=600", "formal 30-minute read rounds are not fixed")
require(r"FORMAL_DURATION_SECONDS=1800", "formal 30-minute duration is not fixed")
require(r"READ_ROUNDS=[\"']?\$\{?FORMAL_READ_ROUNDS", "formal rounds are not the default")
require(r"SMOKE_READ_ROUNDS", "explicit smoke override is missing")
require(r"SMOKE_ONLY", "smoke runs are not clearly non-formal")
require(r"POLL_INTERVAL_SECONDS=3", "three-second polling cadence is missing")
require(r"poll_elapsed\s*<\s*READ_ROUNDS\s*\*\s*POLL_INTERVAL_SECONDS", "poll duration enforcement is missing")
require(r"READ_P95_LIMIT_SECONDS=(?:1|1\.0)", "read p95 threshold is not fixed")
require(r"SEND_P95_LIMIT_SECONDS=(?:2|2\.0)", "send p95 threshold is not fixed")
require(r"ThreadPoolExecutor\(max_workers=SESSION_COUNT \+ SEND_COUNT\)", "120-way mixed wave is missing")
require(r"Barrier\(SESSION_COUNT \+ SEND_COUNT\)", "simultaneous mixed wave barrier is missing")
require(r"afterCursor", "incremental afterCursor reads are missing")
require(r"incrementalCursor", "cursor advancement is missing")
require(r"quantile_p95|p95", "p95 computation is missing")
require(r"read_p95\s*>=\s*READ_P95_LIMIT_SECONDS", "strict read p95 enforcement is missing")
require(r"send_p95\s*>=\s*SEND_P95_LIMIT_SECONDS", "strict send p95 enforcement is missing")
require(r"status\s*in\s*\{401,\s*403\}", "401/403 rejection gate is missing")
require(r"status\s*>=\s*500", "5xx rejection gate is missing")
require(r"deduplicated", "send deduplication assertion is missing")
require(r"duplicate|duplicates", "duplicate delivery assertion is missing")
require(r"missing|loss", "message loss assertion is missing")
require(r"COLLAB_MESSAGE_INVALID", "invalid-send rejection probe is missing")
require(r"COLLAB_MESSAGE_RATE_LIMITED", "rate-limit rejection probe is missing")
require(r"retry-after", "rate-limit Retry-After assertion is missing")
require(
    r"/api/collaboration/projects/\{project_id\}/direct-conversations",
    "load runtime does not exercise the approved direct route",
)
require(
    r"/api/collaboration/projects/\{project_id\}/unread-summary",
    "load runtime does not exercise the approved unread summary route",
)
require(
    r"verify_approved_project_routes\(sessions\[0\]\)",
    "approved routes are not part of the retained-candidate workload",
)

if "/api/collaboration/projects/{projectId}/conversations/direct" in isolated_source:
    print(
        "COLLABORATION-MESSAGING load static contract: "
        "FAIL (isolated acceptance still uses the superseded direct route)",
        file=sys.stderr,
    )
    raise SystemExit(1)
for approved_route in (
    "/api/collaboration/projects/{projectId}/direct-conversations",
    "/api/collaboration/projects/{projectId}/unread-summary",
    "/api/collaboration/projects/{projectId}/audit-events",
):
    if approved_route not in isolated_source:
        print(
            "COLLABORATION-MESSAGING load static contract: "
            f"FAIL (isolated acceptance omits {approved_route})",
            file=sys.stderr,
        )
        raise SystemExit(1)

if "CAST(details_json AS CHAR) LIKE '%\\\"result\\\"" in isolated_source:
    print(
        "COLLABORATION-MESSAGING load static contract: "
        "FAIL (isolated audit result gate still depends on JSON whitespace)",
        file=sys.stderr,
    )
    raise SystemExit(1)
if "JSON_UNQUOTE(JSON_EXTRACT(details_json, '$.after.result'))" not in isolated_source:
    print(
        "COLLABORATION-MESSAGING load static contract: "
        "FAIL (isolated audit result gate does not use the canonical JSON field)",
        file=sys.stderr,
    )
    raise SystemExit(1)

# Runtime stability and pool-exhaustion evidence.
require(r"FORMAL_FINGERPRINT_BEFORE", "formal 8080 before fingerprint is missing")
require(r"formal_fingerprint", "formal PID and health fingerprint is missing")
require(r"process_jar_path", "formal fingerprint does not resolve the running JAR")
require(r"shasum\s+-a\s+256\s+['\"]?\$\{jar_path\}", "formal fingerprint does not hash the running JAR")
require(r"CANDIDATE_FINGERPRINT_BEFORE", "candidate before fingerprint is missing")
require(r"Connection_errors_max_connections", "MySQL connection exhaustion delta is missing")
require(r"Max_used_connections", "MySQL maximum connection evidence is missing")
require(r"pool|Hikari", "candidate pool signal scan is missing")

# The load-specific send outcomes must each create their own audit rows. A
# historical audit from the functional prelude cannot satisfy this delta gate.
audit_delta_requirements = {
    r"JSON_EXTRACT\(details_json, '\$\.after\.result'\)":
        "audit result counter does not match ChangeDetails.after.result",
    r"EXPECTED_AUDIT_DELTA=20":
        "exact per-result audit delta is not fixed",
    r"db_audit_counts\(\)":
        "read-only load audit counter is missing",
    r"action_code\s*=\s*'collaboration\.message\.send'":
        "load audit counter is not scoped to message sends",
    r"AUDIT_COUNTS_BEFORE=.*db_audit_counts":
        "pre-load audit snapshot is missing",
    r"AUDIT_COUNTS_AFTER=.*db_audit_counts":
        "post-load audit snapshot is missing",
    r"AUDIT_SENT_DELTA=.*AUDIT_SENT_AFTER.*AUDIT_SENT_BEFORE":
        "SENT load-specific delta is missing",
    r"AUDIT_REJECTED_DELTA=.*AUDIT_REJECTED_AFTER.*AUDIT_REJECTED_BEFORE":
        "REJECTED load-specific delta is missing",
    r"AUDIT_RATE_LIMITED_DELTA=.*AUDIT_RATE_LIMITED_AFTER.*AUDIT_RATE_LIMITED_BEFORE":
        "RATE_LIMITED load-specific delta is missing",
    r"AUDIT_SENT_DELTA.*EXPECTED_AUDIT_DELTA.*AUDIT_REJECTED_DELTA.*"
    r"EXPECTED_AUDIT_DELTA.*AUDIT_RATE_LIMITED_DELTA.*EXPECTED_AUDIT_DELTA":
        "all three audit deltas are not enforced exactly",
    r"collaboration message audit failed":
        "best-effort message audit failure warning is not rejected",
}
for pattern, label in audit_delta_requirements.items():
    if re.search(pattern, source, re.MULTILINE | re.DOTALL | re.IGNORECASE) is None:
        print(
            f"COLLABORATION-MESSAGING load static contract: FAIL ({label})",
            file=sys.stderr,
        )
        raise SystemExit(1)

audit_before_position = source.find("AUDIT_COUNTS_BEFORE=")
workload_position = source.find("if ! python3 - <<'PY'")
audit_after_position = source.find("AUDIT_COUNTS_AFTER=")
if not (0 <= audit_before_position < workload_position < audit_after_position):
    print(
        "COLLABORATION-MESSAGING load static contract: "
        "FAIL (audit snapshots do not bracket the concurrent workload)",
        file=sys.stderr,
    )
    raise SystemExit(1)

# A load gate may write only through the messaging HTTP API. It cannot own
# application/database lifecycle or issue direct SQL mutations.
forbid(r"\b(?:docker\s+(?:run|rm|stop|kill|restart|compose\s+(?:up|down))|kill|pkill|killall|launchctl|systemctl)\b", "service lifecycle command present")
forbid(r"\b(?:INSERT|UPDATE|DELETE|DROP|TRUNCATE|ALTER|CREATE)\s+(?:INTO\s+|FROM\s+|TABLE\s+|DATABASE\s+)?[A-Za-z_`]", "direct SQL mutation present")
forbid(r"127\.0\.0\.1:8080/api/", "formal business API access present")
forbid(r"\bset\s+-x\b", "shell tracing could expose secrets")
forbid(r"(?:cat|jq)\s+[^\n]*STATE_FILE", "state contents could be printed")

# The functional acceptance owns the fixture lifecycle. Its formal path must
# invoke this gate before cleanup, pass the internal 0600 state and candidate
# log, and remove any inherited smoke override.
isolated_requirements = {
    r'CREDENTIAL_FILE="\$\{STATE_DIR\}/credentials\.json"':
        "isolated credentials.json source is missing",
    r"unset\s+SMOKE_READ_ROUNDS":
        "formal isolated path does not clear the smoke override",
    r'COLLAB_MESSAGING_LOAD_STATE_FILE="\$\{CREDENTIAL_FILE\}"':
        "isolated path does not pass its internal credential state",
    r'CANDIDATE_LOG_FILE="\$\{CANDIDATE_LOG_FILE\}"':
        "isolated path does not pass the retained candidate log",
    r'DB_CONTAINER="\$\{DB_CONTAINER\}"':
        "isolated path does not pass the isolated database container",
    r'COLLAB_MESSAGING_SESSION_SECRET_FILE="\$\{SESSION_SECRET_FILE\}"':
        "isolated path does not pass the session secret ledger to load",
    r'COLLAB_ORIGIN="\$\{COLLAB_ORIGIN\}"':
        "isolated path does not bind the load gate to the accepted candidate origin",
    r'bash\s+"\$\{ROOT_DIR\}/scripts/dev/check-collaboration-messaging-load\.sh"':
        "isolated path does not invoke the load gate",
    r"LOG_IDENTITY_BEFORE":
        "isolated candidate log identity is not pinned",
    r"process_writes_file":
        "isolated candidate log write descriptor is not verified",
    r"\^\[0-9\]\+.*UP\$":
        "isolated formal health fingerprint is not fail-closed",
}
for pattern, label in isolated_requirements.items():
    if re.search(pattern, isolated_source, re.MULTILINE) is None:
        print(f"COLLABORATION-MESSAGING load static contract: FAIL ({label})", file=sys.stderr)
        raise SystemExit(1)

if re.search(
    r'EXPECTED_ORIGIN="\$\{COLLAB_ORIGIN:-https://collab\.zhuoyusmart\.top\}"',
    source,
) is None or re.search(
    r'config\.get\("origin"\) != os\.environ\["EXPECTED_ORIGIN"\]',
    source,
) is None:
    print(
        "COLLABORATION-MESSAGING load static contract: "
        "FAIL (fixture origin is not bound to the explicit candidate origin)",
        file=sys.stderr,
    )
    raise SystemExit(1)

# An invalid browser Origin can be rejected either by the collaboration
# business guard (stable JSON code) or earlier by Spring's CORS firewall. The
# latter is accepted only when the script positively identifies the framework's
# standard transport-level rejection; an arbitrary non-JSON 403 must still fail.
origin_rejection_requirements = {
    r"def\s+require_origin_rejection\(status,\s*headers,\s*payload,\s*label\)":
        "dedicated invalid-Origin assertion is missing",
    r"COLLABORATION_ORIGIN_INVALID":
        "business-layer invalid-Origin code is not accepted",
    r"transportCorsRejected":
        "framework CORS rejection is not positively identified",
    r'raw_text\s*==\s*["\']Invalid CORS request["\']':
        "framework CORS rejection text is not matched exactly",
    r'decoded\[\s*["\']transportCorsRejected["\']\s*\]\s*=\s*False':
        "JSON responses can spoof the transport CORS marker",
    r"access-control-allow-origin":
        "invalid-Origin assertion does not reject CORS response permission",
    r"set-cookie":
        "invalid-Origin assertion does not reject session mutation",
    r"require_origin_rejection\(status,\s*headers,\s*payload,\s*['\"]invalid Origin send['\"]\)":
        "invalid-Origin probe does not use the dedicated assertion",
}
for pattern, label in origin_rejection_requirements.items():
    if re.search(pattern, isolated_source, re.MULTILINE) is None:
        print(
            f"COLLABORATION-MESSAGING load static contract: FAIL ({label})",
            file=sys.stderr,
        )
        raise SystemExit(1)
if re.search(r'raw_text\s+in\s+\{[^}]*["\']["\']', isolated_source):
    print(
        "COLLABORATION-MESSAGING load static contract: "
        "FAIL (empty non-JSON 403 is accepted as a CORS rejection)",
        file=sys.stderr,
    )
    raise SystemExit(1)

# Every successful login credential pair must enter one private append-only
# ledger, and the final log inspection must consume that entire ledger. This
# covers the four initial employees plus the revoked/rejoined login episodes.
session_secret_requirements = {
    r'SESSION_SECRET_FILE="\$\{STATE_DIR\}/session-secrets\.list"':
        "0600 session secret ledger path is missing",
    r'chmod\s+600\s+"\$\{SESSION_SECRET_FILE\}"':
        "session secret ledger mode is not fixed to 0600",
    r'sessions\s*=\s*\{name:\s*login\(name\)\s+for\s+name\s+in\s*\('
    r'"alpha",\s*"bravo",\s*"charlie",\s*"delta"\)\}':
        "the four initial employee sessions are not explicit",
    r'record_session_secrets\(session\.cookie,\s*session\.csrf\)':
        "initial login credentials are not recorded",
    r'done\s*<\s*"\$\{SESSION_SECRET_FILE\}"':
        "final log inspection does not scan the session secret ledger",
}
for pattern, label in session_secret_requirements.items():
    if re.search(pattern, isolated_source, re.MULTILINE | re.DOTALL) is None:
        print(
            f"COLLABORATION-MESSAGING load static contract: FAIL ({label})",
            file=sys.stderr,
        )
        raise SystemExit(1)
if isolated_source.count('SESSION_SECRET_FILE="${SESSION_SECRET_FILE}"') < 3:
    print(
        "COLLABORATION-MESSAGING load static contract: "
        "FAIL (not every login phase receives the session secret ledger)",
        file=sys.stderr,
    )
    raise SystemExit(1)
if isolated_source.count("def record_session_secrets") < 3:
    print(
        "COLLABORATION-MESSAGING load static contract: "
        "FAIL (not every login phase defines secure session recording)",
        file=sys.stderr,
    )
    raise SystemExit(1)
if isolated_source.count("record_session_secrets(cookie, csrf)") < 2:
    print(
        "COLLABORATION-MESSAGING load static contract: "
        "FAIL (revocation/rejoin login credentials are not fully recorded)",
        file=sys.stderr,
    )
    raise SystemExit(1)
if re.search(
    r'"COLLABORATION_SESSION_INVALID"[\s\S]{0,400}'
    r'revocation-fresh-enter',
    isolated_source,
) is None:
    print(
        "COLLABORATION-MESSAGING load static contract: "
        "FAIL (fresh project entry does not accept the deliberately normalized "
        "workspace rejection code)",
        file=sys.stderr,
    )
    raise SystemExit(1)
if isolated_source.count('grep -Fq -- "${secret}" "${LOG_TAIL_FILE}"') < 2:
    print(
        "COLLABORATION-MESSAGING load static contract: "
        "FAIL (secret scans do not terminate grep options safely)",
        file=sys.stderr,
    )
    raise SystemExit(1)

cleanup_function = re.search(
    r"cleanup_fixture_rows\(\)\s*\{(.*?)^\}",
    isolated_source,
    re.MULTILINE | re.DOTALL,
)
if cleanup_function is None or "|| true" in cleanup_function.group(1):
    print(
        "COLLABORATION-MESSAGING load static contract: "
        "FAIL (fixture cleanup still swallows SQL failures)",
        file=sys.stderr,
    )
    raise SystemExit(1)
if "GROUP_CONCAT(QUOTE(session_id)" in isolated_source:
    print(
        "COLLABORATION-MESSAGING load static contract: "
        "FAIL (session cleanup still depends on truncatable GROUP_CONCAT)",
        file=sys.stderr,
    )
    raise SystemExit(1)
if isolated_source.count("table_type = 'BASE TABLE'") < 2:
    print(
        "COLLABORATION-MESSAGING load static contract: "
        "FAIL (fixture cleanup may attempt to delete project-scoped SQL views)",
        file=sys.stderr,
    )
    raise SystemExit(1)
for pattern, label in {
    r"CLEANUP_ERROR": "cleanup failure state is missing",
    r"core_user_web_session_csrf_nonces": "CSRF nonce cleanup verification is missing",
    r"WEB_SESSION_IDS_FILE": "private web-session cleanup ledger is missing",
    r"chmod\s+600\s+\"\$\{WEB_SESSION_IDS_FILE\}\"":
        "web-session cleanup ledger is not private",
    r"if\s+!\s+chmod\s+600\s+\"\$\{WEB_SESSION_IDS_FILE\}\"[\s\S]*?CLEANUP_ERROR=1":
        "web-session cleanup ledger chmod failure is not fail-closed",
    r"\[\[\s+!\s+\"\$\{web_session_id\}\"\s+=~\s+\^\[A-Za-z0-9_\-\]\{43\}\$\s+\]\]":
        "web-session IDs are not validated before residue queries",
    r"while\s+IFS=\s+read\s+-r\s+web_session_id":
        "CSRF nonce residue is not checked per captured web session",
    r"information_schema\.columns[\s\S]*?column_name = 'project_id'":
        "all project-scoped tables are not covered by residue verification",
    r"\[\[\s*!\s+-e\s+\"\$\{STATE_DIR\}\"\s*\]\]":
        "private state directory deletion is not verified",
    r"trap\s+['\"][^\n]*cleanup[^\n]*['\"]\s+EXIT":
        "EXIT cleanup trap is missing",
    r"trap\s+['\"][^\n]*cleanup[^\n]*['\"]\s+INT":
        "INT cleanup trap is missing",
    r"trap\s+['\"][^\n]*cleanup[^\n]*['\"]\s+TERM":
        "TERM cleanup trap is missing",
    r"trap\s+-\s+EXIT\s+INT\s+TERM":
        "cleanup does not disarm recursive signal traps",
}.items():
    if re.search(pattern, isolated_source, re.MULTILINE | re.DOTALL) is None:
        print(
            f"COLLABORATION-MESSAGING load static contract: FAIL ({label})",
            file=sys.stderr,
        )
        raise SystemExit(1)

load_dependencies = re.search(
    r"for command in\s+([^;]+);\s+do",
    source,
)
if load_dependencies is None or "shasum" not in load_dependencies.group(1).split():
    print(
        "COLLABORATION-MESSAGING load static contract: "
        "FAIL (load dependency list omits shasum)",
        file=sys.stderr,
    )
    raise SystemExit(1)

rejoin_position = isolated_source.find("重新加入创建新成员周期")
smoke_unset_position = isolated_source.find("unset SMOKE_READ_ROUNDS")
load_position = isolated_source.find("scripts/dev/check-collaboration-messaging-load.sh")
audit_position = isolated_source.find("AUDIT_SENTINEL_COUNT=")
if not (0 <= rejoin_position < smoke_unset_position < load_position < audit_position):
    print(
        "COLLABORATION-MESSAGING load static contract: "
        "FAIL (load hook is outside the retained fixture evidence window)",
        file=sys.stderr,
    )
    raise SystemExit(1)

print(
    "COLLABORATION-MESSAGING load static contract: PASS "
    f"(embedded_python={len(blocks)})"
)
PY
