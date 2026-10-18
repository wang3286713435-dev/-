#!/bin/bash -p
# Compare final read-only formal-environment fingerprints around one isolated gate.
# A PASS proves only that the observed final state matches the observed initial state.
set -Eeuo pipefail
set +x
umask 077

readonly SCHEMA_VERSION="BIM_LW2_FORMAL_ZERO_CHANGE_V1"
readonly RESULT_SCHEMA_VERSION="BIM_LW2_FORMAL_ZERO_CHANGE_RESULT_V1"
readonly RELEASE_STATE="NOT_RELEASED"
readonly EVIDENCE_MEANING="FINAL_STATE_UNCHANGED"
readonly FAILURE_MESSAGE="BIM-LW2 formal integrity guard rejected"
readonly DEFAULT_DARWIN_PYTHON_BIN="/usr/bin/python3"
readonly DEFAULT_DARWIN_PYTHON_APPROVED_SHA256="12bed4523661307059b879b9b54e77a73176e9d27d27a0e40363271d8f0668ba"
readonly FIXED_PATH="/usr/bin:/bin:/usr/sbin:/sbin"
export PATH="$FIXED_PATH"

HOST_SYSTEM=""
PYTHON_BIN=""
PYTHON_APPROVED_SHA256=""
FORMAL_RUNTIME_TRUST_VALUE="${FORMAL_RUNTIME_TRUST:-}"

MODE=""
RUN_ID=""
STATE_FILE=""
STATE_SHA=""
STATE_DEVICE=""
STATE_INODE=""
SNAPSHOT_CONFIG="${BIM_LW2_FORMAL_SNAPSHOT_CONFIG:-}"

SCRIPT_DIR="$(CDPATH= cd -- "$(/usr/bin/dirname -- "$0")" && pwd)"
readonly SCRIPT_DIR
readonly GUARD_PATH="$SCRIPT_DIR/$(/usr/bin/basename -- "$0")"
readonly SNAPSHOT_HELPER="$SCRIPT_DIR/bim-lw2-formal-readonly-snapshot.py"
readonly SNAPSHOT_HELPER_APPROVED_SHA256="2ff94ac6bb897a716cbb2070cfd8b38e31b7e961a6b3c916e5af62ab9217711c"
readonly DEFAULT_FORMAL_STATE_ANCHOR="/private/var/db/zhuoyu/acceptance/bim-lw2-e1-formal-state"
readonly DEFAULT_FORMAL_STATE_ANCHOR_OWNER="0"
FORMAL_STATE_ANCHOR=""
FORMAL_STATE_ANCHOR_OWNER=""

PYTHON_SHA256=""
PYTHON_DEVICE=""
PYTHON_INODE=""
PYTHON_MODE=""

reject() {
  printf '%s\n' "$FAILURE_MESSAGE" >&2
  exit 2
}

unexpected_failure() {
  local status=$?
  trap - ERR
  printf '%s\n' "$FAILURE_MESSAGE" >&2
  if ((status == 0)); then
    status=1
  fi
  exit "$status"
}
trap unexpected_failure ERR

usage() {
  printf '%s\n' \
    'usage: check-bim-lw2-formal-zero-change.sh (--before|--after|--self-test) [receipts]' >&2
}

detect_host_system() {
  HOST_SYSTEM="$(/usr/bin/uname -s 2>/dev/null)" || reject
  case "$HOST_SYSTEM" in
    Darwin|Linux)
      ;;
    *)
      reject
      ;;
  esac
}

portable_runtime_stat() {
  case "$HOST_SYSTEM" in
    Darwin)
      /usr/bin/stat -f '%d:%i:%Lp:%u' "$1" 2>/dev/null
      ;;
    Linux)
      /usr/bin/stat -c '%d:%i:%a:%u' "$1" 2>/dev/null
      ;;
    *)
      return 1
      ;;
  esac
}

portable_sha256() {
  case "$HOST_SYSTEM" in
    Darwin)
      /usr/bin/shasum -a 256 "$1" 2>/dev/null | /usr/bin/awk '{print $1}'
      ;;
    Linux)
      /usr/bin/sha256sum "$1" 2>/dev/null | /usr/bin/awk '{print $1}'
      ;;
    *)
      return 1
      ;;
  esac
}

select_approved_python_runtime() {
  local requested_path="${BIM_LW2_FORMAL_PYTHON_PATH:-}"
  local requested_sha="${BIM_LW2_FORMAL_PYTHON_APPROVED_SHA256:-}"
  local requested_anchor="${BIM_LW2_FORMAL_STATE_ANCHOR:-}"
  local requested_anchor_owner="${BIM_LW2_FORMAL_STATE_ANCHOR_OWNER:-}"
  if [[ -n "$requested_path$requested_sha$requested_anchor$requested_anchor_owner$FORMAL_RUNTIME_TRUST_VALUE" ]]; then
    [[ "$FORMAL_RUNTIME_TRUST_VALUE" == "launcher-provisioned" \
      && "$requested_path" == /* \
      && "$requested_sha" =~ ^[0-9a-f]{64}$ \
      && "$requested_anchor" == /* \
      && "$requested_anchor_owner" =~ ^[0-9]+$ ]] || reject
    PYTHON_BIN="$requested_path"
    PYTHON_APPROVED_SHA256="$requested_sha"
    FORMAL_STATE_ANCHOR="$requested_anchor"
    FORMAL_STATE_ANCHOR_OWNER="$requested_anchor_owner"
    return
  fi
  [[ "$HOST_SYSTEM" == "Darwin" ]] || reject
  PYTHON_BIN="$DEFAULT_DARWIN_PYTHON_BIN"
  PYTHON_APPROVED_SHA256="$DEFAULT_DARWIN_PYTHON_APPROVED_SHA256"
  FORMAL_STATE_ANCHOR="$DEFAULT_FORMAL_STATE_ANCHOR"
  FORMAL_STATE_ANCHOR_OWNER="$DEFAULT_FORMAL_STATE_ANCHOR_OWNER"
}

require_fixed_runtime() {
  [[ "${BASH:-}" == "/bin/bash" ]] || reject
  [[ "$-" == *p* ]] || reject
  detect_host_system
  select_approved_python_runtime
  [[ -x "$PYTHON_BIN" && ! -L "$PYTHON_BIN" ]] || reject

  local runtime_stat runtime_owner
  runtime_stat="$(portable_runtime_stat "$PYTHON_BIN")" || reject
  IFS=: read -r PYTHON_DEVICE PYTHON_INODE PYTHON_MODE runtime_owner <<<"$runtime_stat"
  [[ "$runtime_owner" == "0" && "$PYTHON_MODE" == "755" ]] || reject
  PYTHON_SHA256="$(portable_sha256 "$PYTHON_BIN")" || reject
  [[ "$PYTHON_SHA256" == "$PYTHON_APPROVED_SHA256" ]] || reject
}

reject_test_controls() {
  local name
  while IFS= read -r name; do
    case "$name" in
      BIM_LW2_FORMAL_SNAPSHOT_CONFIG|BIM_LW2_FORMAL_PYTHON_PATH|BIM_LW2_FORMAL_PYTHON_APPROVED_SHA256|BIM_LW2_FORMAL_STATE_ANCHOR|BIM_LW2_FORMAL_STATE_ANCHOR_OWNER)
        ;;
      *)
        reject
        ;;
    esac
  done < <(compgen -v BIM_LW2_FORMAL_ || true)
}

reject_all_external_controls_for_self_test() {
  local name
  [[ -z "$FORMAL_RUNTIME_TRUST_VALUE" ]] || reject
  while IFS= read -r name; do
    reject
  done < <(compgen -v BIM_LW2_FORMAL_ || true)
}

run_internal_self_test() {
  reject_all_external_controls_for_self_test
  /usr/bin/env -i \
    PATH="$FIXED_PATH" \
    HOME="/var/empty" \
    TMPDIR="/tmp" \
    SCHEMA_VERSION_VALUE="$SCHEMA_VERSION" \
    RELEASE_STATE_VALUE="$RELEASE_STATE" \
    "$PYTHON_BIN" -I -E -S - <<'PY'
import hashlib
import json
import os
import stat
import tempfile


def write_all(descriptor, payload):
    remaining = memoryview(payload)
    while remaining:
        written = os.write(descriptor, remaining)
        if written <= 0:
            raise OSError("write stalled")
        remaining = remaining[written:]


def publish_no_clobber(parent_fd, name, payload):
    partial = f".{name}.partial.{os.getpid()}"
    descriptor = -1
    try:
        descriptor = os.open(
            partial,
            os.O_WRONLY | os.O_CREAT | os.O_EXCL | getattr(os, "O_NOFOLLOW", 0),
            0o600,
            dir_fd=parent_fd,
        )
        os.fchmod(descriptor, 0o600)
        write_all(descriptor, payload)
        os.fsync(descriptor)
        os.close(descriptor)
        descriptor = -1
        os.link(
            partial,
            name,
            src_dir_fd=parent_fd,
            dst_dir_fd=parent_fd,
            follow_symlinks=False,
        )
        os.fsync(parent_fd)
    finally:
        if descriptor >= 0:
            os.close(descriptor)
        try:
            os.unlink(partial, dir_fd=parent_fd)
        except FileNotFoundError:
            pass


tests = 0
with tempfile.TemporaryDirectory(prefix="bim-lw2-integrity-self-test-") as root:
    os.chmod(root, 0o700)
    parent_fd = os.open(
        root,
        os.O_RDONLY | getattr(os, "O_DIRECTORY", 0) | getattr(os, "O_NOFOLLOW", 0),
    )
    try:
        info = os.fstat(parent_fd)
        assert stat.S_ISDIR(info.st_mode) and stat.S_IMODE(info.st_mode) == 0o700
        tests += 1

        payload = b'{"testOnly":true,"eligible":false}\n'
        publish_no_clobber(parent_fd, "state.json", payload)
        state_fd = os.open(
            "state.json",
            os.O_RDONLY | getattr(os, "O_NOFOLLOW", 0),
            dir_fd=parent_fd,
        )
        try:
            assert os.read(state_fd, len(payload) + 1) == payload
            assert stat.S_IMODE(os.fstat(state_fd).st_mode) == 0o600
        finally:
            os.close(state_fd)
        tests += 1

        try:
            publish_no_clobber(parent_fd, "state.json", b"replacement\n")
        except FileExistsError:
            pass
        else:
            raise AssertionError("no-clobber publication was replaced")
        tests += 1

        before = hashlib.sha256(b"before").hexdigest()
        after = hashlib.sha256(b"after").hexdigest()
        assert before != after
        tests += 1

        assert not any(".partial." in name for name in os.listdir(root))
        tests += 1
    finally:
        os.close(parent_fd)

assert tests == 5
print(json.dumps({
    "schemaVersion": os.environ["SCHEMA_VERSION_VALUE"],
    "releaseState": os.environ["RELEASE_STATE_VALUE"],
    "status": "PASS",
    "evidenceMeaning": "TEST_ONLY",
    "testOnly": True,
    "eligible": False,
    "provesNoTransientWrites": False,
    "tests": tests,
}, sort_keys=True, separators=(",", ":")))
PY
}

run_guard() {
  /usr/bin/env -i \
    PATH="$FIXED_PATH" \
    HOME="/var/empty" \
    TMPDIR="/tmp" \
    MODE_VALUE="$MODE" \
    RUN_ID_VALUE="$RUN_ID" \
    STATE_FILE_VALUE="$STATE_FILE" \
    STATE_SHA_VALUE="$STATE_SHA" \
    STATE_DEVICE_VALUE="$STATE_DEVICE" \
    STATE_INODE_VALUE="$STATE_INODE" \
    SNAPSHOT_CONFIG_VALUE="$SNAPSHOT_CONFIG" \
    SNAPSHOT_HELPER_VALUE="$SNAPSHOT_HELPER" \
    SNAPSHOT_HELPER_APPROVED_SHA_VALUE="$SNAPSHOT_HELPER_APPROVED_SHA256" \
    GUARD_PATH_VALUE="$GUARD_PATH" \
    PYTHON_PATH_VALUE="$PYTHON_BIN" \
    PYTHON_SHA_VALUE="$PYTHON_SHA256" \
    PYTHON_DEVICE_VALUE="$PYTHON_DEVICE" \
    PYTHON_INODE_VALUE="$PYTHON_INODE" \
    PYTHON_MODE_VALUE="$PYTHON_MODE" \
    SCHEMA_VERSION_VALUE="$SCHEMA_VERSION" \
    RESULT_SCHEMA_VERSION_VALUE="$RESULT_SCHEMA_VERSION" \
    RELEASE_STATE_VALUE="$RELEASE_STATE" \
    EVIDENCE_MEANING_VALUE="$EVIDENCE_MEANING" \
    FORMAL_STATE_ANCHOR_VALUE="$FORMAL_STATE_ANCHOR" \
    FORMAL_STATE_ANCHOR_OWNER_VALUE="$FORMAL_STATE_ANCHOR_OWNER" \
    "$PYTHON_BIN" -I -E -S - <<'PY'
import datetime
import hashlib
import json
import os
from pathlib import Path
import re
import secrets
import signal
import stat
import subprocess
import sys


FIXED_FAILURE = "BIM-LW2 formal integrity guard rejected"
HEX64 = re.compile(r"[0-9a-f]{64}")
RUN_ID = re.compile(r"[A-Za-z0-9][A-Za-z0-9._-]{7,127}")
SNAPSHOT_FIELDS = {
    "schemaVersion",
    "appSha256",
    "databaseSha256",
    "minioSha256",
    "workerSha256",
}


class GuardFailure(Exception):
    pass


def reject():
    raise GuardFailure()


def write_all(descriptor, payload):
    remaining = memoryview(payload)
    while remaining:
        written = os.write(descriptor, remaining)
        if written <= 0:
            reject()
        remaining = remaining[written:]


def read_all(descriptor, limit):
    os.lseek(descriptor, 0, os.SEEK_SET)
    chunks = []
    total = 0
    while True:
        chunk = os.read(descriptor, min(65_536, limit + 1 - total))
        if not chunk:
            return b"".join(chunks)
        chunks.append(chunk)
        total += len(chunk)
        if total > limit:
            reject()


def identity_from_descriptor(descriptor, *, max_bytes):
    info = os.fstat(descriptor)
    if not stat.S_ISREG(info.st_mode):
        reject()
    payload = read_all(descriptor, max_bytes)
    return {
        "sha256": hashlib.sha256(payload).hexdigest(),
        "device": info.st_dev,
        "inode": info.st_ino,
        "mode": stat.S_IMODE(info.st_mode),
    }, payload


def identity_from_path(path_text, *, owner_uid, required_mode=None, executable=False, max_bytes):
    if not os.path.isabs(path_text):
        reject()
    descriptor = os.open(path_text, os.O_RDONLY | getattr(os, "O_NOFOLLOW", 0))
    try:
        info = os.fstat(descriptor)
        if (
            not stat.S_ISREG(info.st_mode)
            or info.st_uid != owner_uid
            or stat.S_IMODE(info.st_mode) & 0o022
            or (required_mode is not None and stat.S_IMODE(info.st_mode) != required_mode)
            or (executable and stat.S_IMODE(info.st_mode) & 0o100 == 0)
            or has_extended_acl(path_text)
        ):
            reject()
        return identity_from_descriptor(descriptor, max_bytes=max_bytes)
    finally:
        os.close(descriptor)


def has_extended_acl(path_text):
    if sys.platform.startswith("linux"):
        command = [
            "/usr/bin/getfacl", "--absolute-names", "--omit-header", path_text,
        ]
    elif sys.platform == "darwin":
        command = ["/bin/ls", "-lde", path_text]
    else:
        reject()
    try:
        completed = subprocess.run(
            command,
            stdin=subprocess.DEVNULL,
            stdout=subprocess.PIPE,
            stderr=subprocess.PIPE,
            env={"PATH": "/usr/bin:/bin:/usr/sbin:/sbin", "LC_ALL": "C"},
            check=False,
            timeout=10,
        )
    except (OSError, subprocess.TimeoutExpired):
        reject()
    if completed.returncode != 0 or completed.stderr:
        reject()
    if sys.platform.startswith("linux"):
        entries = {
            line.decode("utf-8", "strict")
            for line in completed.stdout.splitlines()
            if line and not line.startswith(b"#")
        }
        base_prefixes = ("user::", "group::", "other::")
        if len(entries) != 3 or not all(
            any(entry.startswith(prefix) for entry in entries)
            for prefix in base_prefixes
        ):
            return True
        return False
    first_line = completed.stdout.splitlines()[0:1]
    if len(first_line) != 1:
        reject()
    fields = first_line[0].decode("utf-8", "strict").split()
    if not fields:
        reject()
    return fields[0].endswith("+")


def exact_directory(path_text, *, owner_uid, required_mode):
    if (
        not os.path.isabs(path_text)
        or path_text != os.path.normpath(path_text)
        or os.path.realpath(path_text) != path_text
    ):
        reject()
    path_info = os.lstat(path_text)
    descriptor = os.open(
        path_text,
        os.O_RDONLY | getattr(os, "O_DIRECTORY", 0) | getattr(os, "O_NOFOLLOW", 0),
    )
    try:
        descriptor_info = os.fstat(descriptor)
        if (
            stat.S_ISLNK(path_info.st_mode)
            or not stat.S_ISDIR(path_info.st_mode)
            or not stat.S_ISDIR(descriptor_info.st_mode)
            or path_info.st_dev != descriptor_info.st_dev
            or path_info.st_ino != descriptor_info.st_ino
            or descriptor_info.st_uid != owner_uid
            or stat.S_IMODE(descriptor_info.st_mode) != required_mode
            or has_extended_acl(path_text)
        ):
            reject()
    finally:
        os.close(descriptor)


def root_owned_parent_chain(path_text):
    current = os.path.dirname(path_text)
    while True:
        info = os.lstat(current)
        if (
            stat.S_ISLNK(info.st_mode)
            or not stat.S_ISDIR(info.st_mode)
            or info.st_uid != 0
            or stat.S_IMODE(info.st_mode) & 0o022
            or has_extended_acl(current)
        ):
            reject()
        if current == "/":
            return
        current = os.path.dirname(current)


def validate_formal_state_layout(state_text, run_id):
    anchor = os.environ["FORMAL_STATE_ANCHOR_VALUE"]
    try:
        anchor_owner = int(os.environ["FORMAL_STATE_ANCHOR_OWNER_VALUE"])
    except ValueError:
        reject()
    if anchor_owner not in {0, os.getuid()}:
        reject()
    user_parent = os.path.join(anchor, str(os.getuid()))
    run_root = os.path.join(user_parent, run_id)
    expected_state = os.path.join(run_root, f"{run_id}-formal-state.json")
    if state_text != expected_state:
        reject()
    exact_directory(anchor, owner_uid=anchor_owner, required_mode=0o711)
    if anchor_owner == 0:
        root_owned_parent_chain(anchor)
    exact_directory(user_parent, owner_uid=os.getuid(), required_mode=0o700)
    exact_directory(run_root, owner_uid=os.getuid(), required_mode=0o700)
    return run_root


def publish_no_clobber(parent_fd, name, payload):
    partial = f".{name}.partial.{os.getpid()}.{secrets.token_hex(8)}"
    descriptor = -1
    try:
        descriptor = os.open(
            partial,
            os.O_WRONLY | os.O_CREAT | os.O_EXCL | getattr(os, "O_NOFOLLOW", 0),
            0o600,
            dir_fd=parent_fd,
        )
        os.fchmod(descriptor, 0o600)
        write_all(descriptor, payload)
        os.fsync(descriptor)
        os.close(descriptor)
        descriptor = -1
        os.link(
            partial,
            name,
            src_dir_fd=parent_fd,
            dst_dir_fd=parent_fd,
            follow_symlinks=False,
        )
        os.fsync(parent_fd)
    finally:
        if descriptor >= 0:
            os.close(descriptor)
        try:
            os.unlink(partial, dir_fd=parent_fd)
        except FileNotFoundError:
            pass


def validate_snapshot(snapshot):
    if (
        not isinstance(snapshot, dict)
        or set(snapshot) != SNAPSHOT_FIELDS
        or snapshot.get("schemaVersion") != "BIM_LW2_FORMAL_SNAPSHOT_V1"
    ):
        reject()
    for field in SNAPSHOT_FIELDS - {"schemaVersion"}:
        if not isinstance(snapshot[field], str) or HEX64.fullmatch(snapshot[field]) is None:
            reject()
    return snapshot


def stable_json(payload):
    return (json.dumps(payload, ensure_ascii=True, sort_keys=True, separators=(",", ":")) + "\n").encode("utf-8")


def validate_runtime():
    python_path = os.environ["PYTHON_PATH_VALUE"]
    root_owned_parent_chain(python_path)
    invocation_identity, _ = identity_from_path(
        python_path,
        owner_uid=0,
        required_mode=0o755,
        executable=True,
        max_bytes=32 * 1024 * 1024,
    )
    expected = {
        "sha256": os.environ["PYTHON_SHA_VALUE"],
        "device": int(os.environ["PYTHON_DEVICE_VALUE"]),
        "inode": int(os.environ["PYTHON_INODE_VALUE"]),
        "mode": int(os.environ["PYTHON_MODE_VALUE"], 8),
    }
    if invocation_identity != expected:
        reject()
    interpreter_path = os.path.realpath(sys.executable)
    if not os.path.isabs(interpreter_path):
        reject()
    root_owned_parent_chain(interpreter_path)
    interpreter_identity, _ = identity_from_path(
        interpreter_path,
        owner_uid=0,
        required_mode=0o755,
        executable=True,
        max_bytes=32 * 1024 * 1024,
    )
    return {
        "invocationIdentity": invocation_identity,
        "interpreterPathSha256": hashlib.sha256(
            interpreter_path.encode("utf-8")
        ).hexdigest(),
        "interpreterIdentity": interpreter_identity,
    }


def open_parent(state_text):
    if not os.path.isabs(state_text) or state_text != os.path.normpath(state_text):
        reject()
    state_path = Path(state_text)
    if state_path.name in {"", ".", ".."}:
        reject()
    descriptor = os.open(
        str(state_path.parent),
        os.O_RDONLY | getattr(os, "O_DIRECTORY", 0) | getattr(os, "O_NOFOLLOW", 0),
    )
    info = os.fstat(descriptor)
    if (
        not stat.S_ISDIR(info.st_mode)
        or info.st_uid != os.getuid()
        or stat.S_IMODE(info.st_mode) != 0o700
    ):
        os.close(descriptor)
        reject()
    return descriptor, state_path.name


def capture_snapshot(expected_helper=None, expected_config=None):
    helper_path = os.environ["SNAPSHOT_HELPER_VALUE"]
    helper_identity, helper_source = identity_from_path(
        helper_path,
        owner_uid=os.getuid(),
        required_mode=0o644,
        max_bytes=4 * 1024 * 1024,
    )
    if helper_identity["sha256"] != os.environ["SNAPSHOT_HELPER_APPROVED_SHA_VALUE"]:
        reject()
    if expected_helper is not None and helper_identity != expected_helper:
        return None, helper_identity, None, "FINGERPRINT_SOURCE_CHANGED", ["SNAPSHOT_HELPER"]

    config_path = os.environ["SNAPSHOT_CONFIG_VALUE"]
    if not os.path.isabs(config_path):
        reject()
    config_fd = os.open(config_path, os.O_RDONLY | getattr(os, "O_NOFOLLOW", 0))
    try:
        config_info = os.fstat(config_fd)
        if (
            not stat.S_ISREG(config_info.st_mode)
            or config_info.st_uid != os.getuid()
            or stat.S_IMODE(config_info.st_mode) != 0o600
        ):
            reject()
        config_identity, _ = identity_from_descriptor(config_fd, max_bytes=65_536)
        config_identity["pathSha256"] = hashlib.sha256(config_path.encode("utf-8")).hexdigest()
        if expected_config is not None and config_identity != expected_config:
            return None, helper_identity, config_identity, "FINGERPRINT_SOURCE_CHANGED", ["SNAPSHOT_CONFIG"]

        os.lseek(config_fd, 0, os.SEEK_SET)
        helper_env = {
            "PATH": "/usr/bin:/bin:/usr/sbin:/sbin",
            "HOME": "/var/empty",
            "TMPDIR": "/tmp",
            "BIM_LW2_FORMAL_SNAPSHOT_CONFIG_FD": str(config_fd),
            "BIM_LW2_FORMAL_SNAPSHOT_CONFIG_SHA256": config_identity["sha256"],
            "BIM_LW2_FORMAL_SNAPSHOT_CONFIG_DEVICE": str(config_identity["device"]),
            "BIM_LW2_FORMAL_SNAPSHOT_CONFIG_INODE": str(config_identity["inode"]),
            "BIM_LW2_FORMAL_SNAPSHOT_CONFIG_MODE": str(config_identity["mode"]),
            "BIM_LW2_FORMAL_SNAPSHOT_TRUSTED_SOURCE_SHA256": helper_identity["sha256"],
            "BIM_LW2_FORMAL_SNAPSHOT_REPOSITORY_PATH": helper_path,
        }
        try:
            source_text = helper_source.decode("utf-8", "strict")
        except UnicodeError:
            reject()
        helper_process = None
        try:
            helper_process = subprocess.Popen(
                [os.environ["PYTHON_PATH_VALUE"], "-I", "-E", "-S", "-"],
                stdin=subprocess.PIPE,
                stdout=subprocess.PIPE,
                stderr=subprocess.PIPE,
                text=True,
                env=helper_env,
                pass_fds=(config_fd,),
                start_new_session=True,
            )
            helper_stdout, helper_stderr = helper_process.communicate(
                source_text, timeout=900
            )
            helper_returncode = helper_process.returncode
        except (OSError, subprocess.TimeoutExpired):
            if helper_process is not None and helper_process.poll() is None:
                try:
                    os.killpg(helper_process.pid, signal.SIGKILL)
                except ProcessLookupError:
                    pass
                helper_process.wait()
            return None, helper_identity, config_identity, "FINGERPRINT_CAPTURE_FAILED", ["SNAPSHOT_CAPTURE"]

        final_config_identity, _ = identity_from_descriptor(config_fd, max_bytes=65_536)
        final_config_identity["pathSha256"] = config_identity["pathSha256"]
        final_helper_identity, _ = identity_from_path(
            helper_path,
            owner_uid=os.getuid(),
            required_mode=0o644,
            max_bytes=4 * 1024 * 1024,
        )
        if final_helper_identity != helper_identity or final_config_identity != config_identity:
            return None, final_helper_identity, final_config_identity, "FINGERPRINT_SOURCE_CHANGED", ["SNAPSHOT_HELPER_OR_CONFIG"]
        if (
            helper_returncode != 0
            or helper_stderr
            or len(helper_stdout.encode("utf-8")) > 65_536
        ):
            return None, helper_identity, config_identity, "FINGERPRINT_CAPTURE_FAILED", ["SNAPSHOT_CAPTURE"]
        try:
            snapshot = validate_snapshot(json.loads(helper_stdout))
        except (json.JSONDecodeError, GuardFailure):
            return None, helper_identity, config_identity, "FINGERPRINT_CAPTURE_FAILED", ["SNAPSHOT_CAPTURE"]
        return snapshot, helper_identity, config_identity, None, []
    finally:
        os.close(config_fd)


def before():
    run_id = os.environ["RUN_ID_VALUE"]
    state_text = os.environ["STATE_FILE_VALUE"]
    if RUN_ID.fullmatch(run_id) is None:
        reject()
    validate_formal_state_layout(state_text, run_id)
    parent_fd, state_name = open_parent(state_text)
    try:
        runtime_identity = validate_runtime()
        guard_identity, _ = identity_from_path(
            os.environ["GUARD_PATH_VALUE"],
            owner_uid=os.getuid(),
            executable=True,
            max_bytes=4 * 1024 * 1024,
        )
        snapshot, helper_identity, config_identity, failure, _ = capture_snapshot()
        if failure is not None or snapshot is None:
            reject()
        final_guard_identity, _ = identity_from_path(
            os.environ["GUARD_PATH_VALUE"],
            owner_uid=os.getuid(),
            executable=True,
            max_bytes=4 * 1024 * 1024,
        )
        final_runtime_identity = validate_runtime()
        if final_guard_identity != guard_identity or final_runtime_identity != runtime_identity:
            reject()
        snapshot_bytes = stable_json(snapshot)
        state = {
            "schemaVersion": os.environ["SCHEMA_VERSION_VALUE"],
            "runId": run_id,
            "releaseState": os.environ["RELEASE_STATE_VALUE"],
            "phase": "BEFORE_CAPTURED",
            "evidenceMeaning": os.environ["EVIDENCE_MEANING_VALUE"],
            "provesNoTransientWrites": False,
            "capturedAt": datetime.datetime.now(datetime.timezone.utc).isoformat(),
            "guardIdentity": guard_identity,
            "pythonRuntimeIdentity": runtime_identity,
            "snapshotHelperIdentity": helper_identity,
            "snapshotConfigIdentity": config_identity,
            "beforeSnapshot": snapshot,
            "beforeSnapshotSha256": hashlib.sha256(snapshot_bytes).hexdigest(),
        }
        state_bytes = stable_json(state)
        publish_no_clobber(parent_fd, state_name, state_bytes)
        state_fd = os.open(
            state_name,
            os.O_RDONLY | getattr(os, "O_NOFOLLOW", 0),
            dir_fd=parent_fd,
        )
        try:
            state_info = os.fstat(state_fd)
            published = read_all(state_fd, 4 * 1024 * 1024)
        finally:
            os.close(state_fd)
        if published != state_bytes:
            reject()
        receipt = {
            "schemaVersion": os.environ["SCHEMA_VERSION_VALUE"],
            "runId": run_id,
            "releaseState": os.environ["RELEASE_STATE_VALUE"],
            "status": "BEFORE_CAPTURED",
            "eligible": False,
            "stateSha256": hashlib.sha256(published).hexdigest(),
            "stateDevice": state_info.st_dev,
            "stateInode": state_info.st_ino,
        }
        print(json.dumps(receipt, sort_keys=True, separators=(",", ":")))
    finally:
        os.close(parent_fd)


def result_payload(
    *,
    run_id,
    status,
    change_state,
    changed_scopes,
    state_receipt,
    before_guard_identity=None,
    final_guard_identity=None,
    before_helper_identity=None,
    final_helper_identity=None,
    before_python_identity=None,
    final_python_identity=None,
    before_sha=None,
    after_sha=None,
):
    return {
        "schemaVersion": os.environ["RESULT_SCHEMA_VERSION_VALUE"],
        "runId": run_id,
        "releaseState": os.environ["RELEASE_STATE_VALUE"],
        "status": status,
        "eligible": False,
        "integrityCheckPassed": status == "PASS",
        "evidenceMeaning": os.environ["EVIDENCE_MEANING_VALUE"],
        "provesNoTransientWrites": False,
        "changeState": change_state,
        "differenceOrigin": None if status == "PASS" else "UNKNOWN_ORIGIN",
        "changedScopes": changed_scopes,
        "stateReceipt": state_receipt,
        "beforeGuardIdentity": before_guard_identity,
        "finalGuardIdentity": final_guard_identity,
        "beforeSnapshotHelperIdentity": before_helper_identity,
        "finalSnapshotHelperIdentity": final_helper_identity,
        "beforePythonRuntimeIdentity": before_python_identity,
        "finalPythonRuntimeIdentity": final_python_identity,
        "beforeSnapshotSha256": before_sha,
        "afterSnapshotSha256": after_sha,
        "verifiedAt": datetime.datetime.now(datetime.timezone.utc).isoformat(),
    }


def after():
    run_id = os.environ["RUN_ID_VALUE"]
    state_text = os.environ["STATE_FILE_VALUE"]
    expected_sha = os.environ["STATE_SHA_VALUE"]
    if RUN_ID.fullmatch(run_id) is None or HEX64.fullmatch(expected_sha) is None:
        reject()
    validate_formal_state_layout(state_text, run_id)
    try:
        expected_device = int(os.environ["STATE_DEVICE_VALUE"])
        expected_inode = int(os.environ["STATE_INODE_VALUE"])
    except ValueError:
        reject()
    state_receipt = {
        "sha256": expected_sha,
        "device": expected_device,
        "inode": expected_inode,
    }
    parent_fd, state_name = open_parent(state_text)
    result_name = state_name + ".result.json"
    result = None
    try:
        try:
            state_fd = os.open(
                state_name,
                os.O_RDONLY | getattr(os, "O_NOFOLLOW", 0),
                dir_fd=parent_fd,
            )
            try:
                state_info = os.fstat(state_fd)
                state_bytes = read_all(state_fd, 4 * 1024 * 1024)
            finally:
                os.close(state_fd)
            if (
                not stat.S_ISREG(state_info.st_mode)
                or state_info.st_uid != os.getuid()
                or stat.S_IMODE(state_info.st_mode) != 0o600
                or state_info.st_dev != expected_device
                or state_info.st_ino != expected_inode
                or hashlib.sha256(state_bytes).hexdigest() != expected_sha
            ):
                reject()
            state = json.loads(state_bytes)
            required_state = {
                "schemaVersion", "runId", "releaseState", "phase",
                "evidenceMeaning", "provesNoTransientWrites", "capturedAt",
                "guardIdentity", "pythonRuntimeIdentity", "snapshotHelperIdentity",
                "snapshotConfigIdentity", "beforeSnapshot", "beforeSnapshotSha256",
            }
            if not isinstance(state, dict) or set(state) != required_state:
                reject()
            if (
                state["schemaVersion"] != os.environ["SCHEMA_VERSION_VALUE"]
                or state["runId"] != run_id
                or state["releaseState"] != os.environ["RELEASE_STATE_VALUE"]
                or state["phase"] != "BEFORE_CAPTURED"
                or state["evidenceMeaning"] != os.environ["EVIDENCE_MEANING_VALUE"]
                or state["provesNoTransientWrites"] is not False
            ):
                reject()
            validate_snapshot(state["beforeSnapshot"])
            if hashlib.sha256(stable_json(state["beforeSnapshot"])).hexdigest() != state["beforeSnapshotSha256"]:
                reject()

            runtime_identity = validate_runtime()
            guard_identity, _ = identity_from_path(
                os.environ["GUARD_PATH_VALUE"],
                owner_uid=os.getuid(),
                executable=True,
                max_bytes=4 * 1024 * 1024,
            )
            helper_identity, _ = identity_from_path(
                os.environ["SNAPSHOT_HELPER_VALUE"],
                owner_uid=os.getuid(),
                required_mode=0o644,
                max_bytes=4 * 1024 * 1024,
            )
            source_scopes = []
            if runtime_identity != state["pythonRuntimeIdentity"]:
                source_scopes.append("PYTHON_RUNTIME")
            if guard_identity != state["guardIdentity"]:
                source_scopes.append("GUARD")
            if helper_identity != state["snapshotHelperIdentity"]:
                source_scopes.append("SNAPSHOT_HELPER")
            if source_scopes:
                result = result_payload(
                    run_id=run_id,
                    status="FAIL",
                    change_state="FINGERPRINT_SOURCE_CHANGED",
                    changed_scopes=source_scopes,
                    state_receipt=state_receipt,
                    before_guard_identity=state["guardIdentity"],
                    final_guard_identity=guard_identity,
                    before_helper_identity=state["snapshotHelperIdentity"],
                    final_helper_identity=helper_identity,
                    before_python_identity=state["pythonRuntimeIdentity"],
                    final_python_identity=runtime_identity,
                    before_sha=state["beforeSnapshotSha256"],
                )
            else:
                snapshot, helper_identity, config_identity, failure, failure_scopes = capture_snapshot(
                    state["snapshotHelperIdentity"],
                    state["snapshotConfigIdentity"],
                )
                if failure is not None or snapshot is None:
                    result = result_payload(
                        run_id=run_id,
                        status="FAIL",
                        change_state=failure or "FINGERPRINT_CAPTURE_FAILED",
                        changed_scopes=failure_scopes or ["SNAPSHOT_CAPTURE"],
                        state_receipt=state_receipt,
                        before_guard_identity=state["guardIdentity"],
                        final_guard_identity=guard_identity,
                        before_helper_identity=state["snapshotHelperIdentity"],
                        final_helper_identity=helper_identity,
                        before_python_identity=state["pythonRuntimeIdentity"],
                        final_python_identity=runtime_identity,
                        before_sha=state["beforeSnapshotSha256"],
                    )
                else:
                    after_sha = hashlib.sha256(stable_json(snapshot)).hexdigest()
                    scopes = [
                        scope
                        for field, scope in {
                            "appSha256": "APP",
                            "databaseSha256": "DATABASE",
                            "minioSha256": "MINIO",
                            "workerSha256": "WORKER",
                        }.items()
                        if snapshot[field] != state["beforeSnapshot"][field]
                    ]
                    unchanged = not scopes and snapshot == state["beforeSnapshot"]
                    result = result_payload(
                        run_id=run_id,
                        status="PASS" if unchanged else "FAIL",
                        change_state="FINAL_STATE_UNCHANGED" if unchanged else "UNKNOWN_ORIGIN",
                        changed_scopes=scopes,
                        state_receipt=state_receipt,
                        before_guard_identity=state["guardIdentity"],
                        final_guard_identity=guard_identity,
                        before_helper_identity=state["snapshotHelperIdentity"],
                        final_helper_identity=helper_identity,
                        before_python_identity=state["pythonRuntimeIdentity"],
                        final_python_identity=runtime_identity,
                        before_sha=state["beforeSnapshotSha256"],
                        after_sha=after_sha,
                    )
        except (GuardFailure, OSError, ValueError, KeyError, TypeError, json.JSONDecodeError):
            result = result_payload(
                run_id=run_id,
                status="FAIL",
                change_state="GUARD_EXECUTION_FAILED",
                changed_scopes=["GUARD"],
                state_receipt=state_receipt,
            )

        result_bytes = stable_json(result)
        publish_no_clobber(parent_fd, result_name, result_bytes)
        result_fd = os.open(
            result_name,
            os.O_RDONLY | getattr(os, "O_NOFOLLOW", 0),
            dir_fd=parent_fd,
        )
        try:
            result_info = os.fstat(result_fd)
            published = read_all(result_fd, 4 * 1024 * 1024)
        finally:
            os.close(result_fd)
        if published != result_bytes:
            reject()
        receipt = {
            "schemaVersion": os.environ["RESULT_SCHEMA_VERSION_VALUE"],
            "runId": run_id,
            "releaseState": os.environ["RELEASE_STATE_VALUE"],
            "status": result["status"],
            "eligible": result["eligible"],
            "integrityCheckPassed": result["integrityCheckPassed"],
            "changeState": result["changeState"],
            "resultSha256": hashlib.sha256(published).hexdigest(),
            "resultDevice": result_info.st_dev,
            "resultInode": result_info.st_ino,
            "stateReceipt": state_receipt,
        }
        print(json.dumps(receipt, sort_keys=True, separators=(",", ":")))
        if result["status"] != "PASS":
            raise SystemExit(1)
    finally:
        os.close(parent_fd)


def main():
    if os.environ["MODE_VALUE"] == "--before":
        before()
    elif os.environ["MODE_VALUE"] == "--after":
        after()
    else:
        reject()


try:
    main()
except SystemExit:
    raise
except BaseException:
    print(FIXED_FAILURE, file=sys.stderr)
    raise SystemExit(1)
PY
}

while (($# > 0)); do
  case "$1" in
    --before|--after|--self-test)
      [[ -z "$MODE" ]] || reject
      MODE="$1"
      shift
      ;;
    --run-id)
      (($# >= 2)) || reject
      RUN_ID="$2"
      shift 2
      ;;
    --state)
      (($# >= 2)) || reject
      STATE_FILE="$2"
      shift 2
      ;;
    --state-sha)
      (($# >= 2)) || reject
      STATE_SHA="$2"
      shift 2
      ;;
    --state-device)
      (($# >= 2)) || reject
      STATE_DEVICE="$2"
      shift 2
      ;;
    --state-inode)
      (($# >= 2)) || reject
      STATE_INODE="$2"
      shift 2
      ;;
    *)
      usage
      reject
      ;;
  esac
done

require_fixed_runtime

case "$MODE" in
  --self-test)
    [[ -z "$RUN_ID$STATE_FILE$STATE_SHA$STATE_DEVICE$STATE_INODE" ]] || reject
    run_internal_self_test
    ;;
  --before)
    reject_test_controls
    [[ -n "$RUN_ID" && -n "$STATE_FILE" && -n "$SNAPSHOT_CONFIG" ]] || reject
    [[ -z "$STATE_SHA$STATE_DEVICE$STATE_INODE" ]] || reject
    run_guard
    ;;
  --after)
    reject_test_controls
    [[ -n "$RUN_ID" && -n "$STATE_FILE" && -n "$SNAPSHOT_CONFIG" ]] || reject
    [[ "$STATE_SHA" =~ ^[0-9a-f]{64}$ ]] || reject
    [[ "$STATE_DEVICE" =~ ^[0-9]+$ && "$STATE_INODE" =~ ^[0-9]+$ ]] || reject
    # A changed final snapshot is a canonical, expected negative result.  Keep
    # its JSON receipt on stdout and its status=1 intact instead of allowing
    # the shell ERR trap to replace it with the generic execution failure.
    if run_guard; then
      exit 0
    else
      status=$?
      exit "$status"
    fi
    ;;
  *)
    usage
    reject
    ;;
esac
