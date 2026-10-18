#!/bin/bash -p
# Exercise the production formal before/after guard protocol without touching
# Docker, MySQL, MinIO, the network, or any externally managed service.
set -Eeuo pipefail
set +x
umask 077

readonly FIXED_PATH="/usr/bin:/bin:/usr/sbin:/sbin"
export PATH="$FIXED_PATH"

SCRIPT_DIR="$(CDPATH= cd -- "$(/usr/bin/dirname -- "$0")" && pwd)"
readonly SCRIPT_DIR
readonly REAL_GUARD="${SCRIPT_DIR}/check-bim-lw2-formal-zero-change.sh"
readonly LAUNCHER_BUILD="${SCRIPT_DIR}/build-bim-lw2-e1-launcher.sh"
case "$(/usr/bin/uname -s)" in
  Darwin) readonly OS_TMP_ROOT="/private/tmp" ;;
  Linux) readonly OS_TMP_ROOT="/tmp" ;;
  *) exit 2 ;;
esac

PASS=0
FAIL=0
FIXTURE_ROOT=""
PROBE_LAUNCHER=""
FIXTURE_GUARD=""
FIXTURE_HELPER=""
FIXTURE_STATE_ANCHOR=""
CURRENT_CASE=""

portable_sha256() {
  case "$(/usr/bin/uname -s)" in
    Darwin)
      /usr/bin/shasum -a 256 "$1" | /usr/bin/awk '{print $1}'
      ;;
    Linux)
      /usr/bin/sha256sum "$1" | /usr/bin/awk '{print $1}'
      ;;
    *)
      return 1
      ;;
  esac
}

portable_file_identity() {
  case "$(/usr/bin/uname -s)" in
    Darwin)
      /usr/bin/stat -f '%d:%i' "$1"
      ;;
    Linux)
      /usr/bin/stat -c '%d:%i' "$1"
      ;;
    *)
      return 1
      ;;
  esac
}

add_extended_acl() {
  case "$(/usr/bin/uname -s)" in
    Darwin)
      /bin/chmod +a "user:$(/usr/bin/id -un) allow read" "$1"
      ;;
    Linux)
      [[ -x /usr/bin/setfacl ]] || return 1
      /usr/bin/setfacl -m "u:$(/usr/bin/id -u):r--" "$1"
      ;;
    *)
      return 1
      ;;
  esac
}

pass() {
  PASS=$((PASS + 1))
}

fail() {
  FAIL=$((FAIL + 1))
  printf 'BIM-LW2 E1 formal lifecycle offline fixture rejected case=%s\n' \
    "${CURRENT_CASE:-unknown}" >&2
}

cleanup_fixture() {
  if [[ -n "$FIXTURE_ROOT" && -d "$FIXTURE_ROOT" ]]; then
    /usr/bin/python3 -I -E -S - "$FIXTURE_ROOT" <<'PY' >/dev/null 2>&1 || true
import os
import stat
import sys

root = sys.argv[1]
try:
    info = os.lstat(root)
    if (
        stat.S_ISDIR(info.st_mode)
        and info.st_uid == os.getuid()
        and stat.S_IMODE(info.st_mode) == 0o700
        and not stat.S_ISLNK(info.st_mode)
    ):
        for current, directories, files in os.walk(root, topdown=False, followlinks=False):
            for name in files:
                path = os.path.join(current, name)
                if not stat.S_ISLNK(os.lstat(path).st_mode):
                    os.unlink(path)
            for name in directories:
                path = os.path.join(current, name)
                if stat.S_ISLNK(os.lstat(path).st_mode):
                    os.unlink(path)
                else:
                    os.rmdir(path)
        os.rmdir(root)
except FileNotFoundError:
    pass
PY
  fi
}
trap cleanup_fixture EXIT

run_guard() {
  local config=$1 phase=$2 run_id=$3 state_file=$4
  shift 4
  local config_sha guard_sha helper_sha
  config_sha="$(portable_sha256 "$config")"
  guard_sha="$(portable_sha256 "$FIXTURE_GUARD")"
  helper_sha="$(portable_sha256 "$FIXTURE_HELPER")"
  /usr/bin/env -i \
    PATH="$FIXED_PATH" \
    HOME="${HOME:-/var/empty}" \
    TMPDIR="/tmp" \
    "$PROBE_LAUNCHER" \
    --formal-guard-offline-probe-v1 "$phase" "$run_id" \
    "$config" "$config_sha" "$FIXTURE_GUARD" "$guard_sha" \
    "$FIXTURE_HELPER" "$helper_sha" "$(/usr/bin/dirname -- "$state_file")" \
    "$state_file" "$@"
}

parse_before_receipt() {
  /usr/bin/python3 -I -E -S - "$1" <<'PY'
import json
import re
import sys

receipt = json.loads(sys.argv[1])
required = {
    "schemaVersion", "runId", "releaseState", "status", "eligible",
    "stateSha256", "stateDevice", "stateInode",
}
if (
    set(receipt) != required
    or receipt["schemaVersion"] != "BIM_LW2_FORMAL_ZERO_CHANGE_V1"
    or receipt["releaseState"] != "NOT_RELEASED"
    or receipt["status"] != "BEFORE_CAPTURED"
    or receipt["eligible"] is not False
    or re.fullmatch(r"[0-9a-f]{64}", receipt["stateSha256"]) is None
    or not isinstance(receipt["stateDevice"], int)
    or not isinstance(receipt["stateInode"], int)
):
    raise SystemExit(1)
print(
    receipt["stateSha256"],
    receipt["stateDevice"],
    receipt["stateInode"],
    sep="\t",
)
PY
}

validate_after_receipt() {
  local receipt=$1 expected_status=$2 expected_change=$3 result_file=$4
  /usr/bin/python3 -I -E -S - \
    "$receipt" "$expected_status" "$expected_change" "$result_file" <<'PY'
import hashlib
import json
import os
import re
import stat
import sys

receipt = json.loads(sys.argv[1])
expected_status = sys.argv[2]
expected_change = sys.argv[3]
result_path = sys.argv[4]
required = {
    "schemaVersion", "runId", "releaseState", "status", "eligible",
    "integrityCheckPassed", "changeState", "resultSha256", "resultDevice",
    "resultInode", "stateReceipt",
}
if (
    set(receipt) != required
    or receipt["schemaVersion"] != "BIM_LW2_FORMAL_ZERO_CHANGE_RESULT_V1"
    or receipt["releaseState"] != "NOT_RELEASED"
    or receipt["status"] != expected_status
    or receipt["eligible"] is not False
    or receipt["integrityCheckPassed"] is (expected_status != "PASS")
    or receipt["changeState"] != expected_change
    or re.fullmatch(r"[0-9a-f]{64}", receipt["resultSha256"]) is None
):
    raise SystemExit(1)
descriptor = os.open(result_path, os.O_RDONLY | getattr(os, "O_NOFOLLOW", 0))
try:
    info = os.fstat(descriptor)
    payload = b""
    while True:
        chunk = os.read(descriptor, 65_536)
        if not chunk:
            break
        payload += chunk
        if len(payload) > 4 * 1024 * 1024:
            raise SystemExit(1)
finally:
    os.close(descriptor)
result = json.loads(payload)
if (
    not stat.S_ISREG(info.st_mode)
    or info.st_uid != os.getuid()
    or stat.S_IMODE(info.st_mode) != 0o600
    or info.st_dev != receipt["resultDevice"]
    or info.st_ino != receipt["resultInode"]
    or hashlib.sha256(payload).hexdigest() != receipt["resultSha256"]
    or result["schemaVersion"] != "BIM_LW2_FORMAL_ZERO_CHANGE_RESULT_V1"
    or result["status"] != expected_status
    or result["changeState"] != expected_change
    or result["provesNoTransientWrites"] is not False
):
    raise SystemExit(1)
PY
}

remove_exact_empty_run_root() {
  local parent=$1 name=$2 expected_device=$3 expected_inode=$4
  /usr/bin/python3 -I -E -S - \
    "$parent" "$name" "$expected_device" "$expected_inode" <<'PY'
import os
import stat
import sys

parent, name = sys.argv[1], sys.argv[2]
expected_device, expected_inode = int(sys.argv[3]), int(sys.argv[4])
if not name or name in {".", ".."} or "/" in name:
    raise SystemExit(1)
parent_fd = os.open(
    parent,
    os.O_RDONLY | getattr(os, "O_DIRECTORY", 0) | getattr(os, "O_NOFOLLOW", 0),
)
try:
    info = os.stat(name, dir_fd=parent_fd, follow_symlinks=False)
    if (
        not stat.S_ISDIR(info.st_mode)
        or stat.S_ISLNK(info.st_mode)
        or info.st_uid != os.getuid()
        or stat.S_IMODE(info.st_mode) != 0o700
        or info.st_dev != expected_device
        or info.st_ino != expected_inode
    ):
        raise SystemExit(1)
    child_fd = os.open(
        name,
        os.O_RDONLY | getattr(os, "O_DIRECTORY", 0) | getattr(os, "O_NOFOLLOW", 0),
        dir_fd=parent_fd,
    )
    try:
        if os.listdir(child_fd):
            raise SystemExit(1)
    finally:
        os.close(child_fd)
    os.rmdir(name, dir_fd=parent_fd)
    os.fsync(parent_fd)
    try:
        os.stat(name, dir_fd=parent_fd, follow_symlinks=False)
    except FileNotFoundError:
        pass
    else:
        raise SystemExit(1)
finally:
    os.close(parent_fd)
PY
}

prepare_case_config() {
  local case_root=$1
  /bin/mkdir -m 0700 "$case_root"
  /usr/bin/python3 -I -E -S - \
    "$case_root/config" "$case_root/snapshot-value" <<'PY'
import json
import os
import sys

config, value = sys.argv[1], sys.argv[2]
with open(value, "x", encoding="utf-8") as stream:
    stream.write("stable-snapshot\n")
os.chmod(value, 0o600)
with open(config, "x", encoding="utf-8") as stream:
    stream.write(json.dumps({"snapshotFile": value}, sort_keys=True, separators=(",", ":")) + "\n")
os.chmod(config, 0o600)
PY
}

validate_armed_failure_artifacts() {
  local case_root=$1 run_id=$2 marker=$3 output=$4 expected_marker=${5:-AUTHORIZATION_CONSUMED}
  local state_root="$FIXTURE_STATE_ANCHOR/$(/usr/bin/id -u)/$run_id"
  [[ "$(<"$marker")" == "$expected_marker" \
    && ! -e "$OS_TMP_ROOT/bim-lw2-e1-$run_id" \
    && ! -L "$OS_TMP_ROOT/bim-lw2-e1-$run_id" \
    && "$output" != *"BIM_LW2_E1_NATIVE_SUMMARY"* \
    && "$output" != *"_PASS"* ]] || return 1
  /usr/bin/python3 -I -E -S - \
    "$state_root" "$run_id" <<'PY'
import json
import os
import stat
import sys

root, run_id = sys.argv[1:]
names = sorted(os.listdir(root))
state = f"{run_id}-formal-state.json"
result = state + ".result.json"
if names != [state, result]:
    raise SystemExit(1)
with open(os.path.join(root, result), "rb") as stream:
    payload = stream.read()
    info = os.fstat(stream.fileno())
document = json.loads(payload)
if (
    document.get("schemaVersion") != "BIM_LW2_FORMAL_ZERO_CHANGE_RESULT_V1"
    or document.get("runId") != run_id
    or document.get("eligible") is not False
    or document.get("provesNoTransientWrites") is not False
    or not stat.S_ISREG(info.st_mode)
    or stat.S_IMODE(info.st_mode) != 0o600
):
    raise SystemExit(1)
PY
}

run_armed_failure_case() {
  local run_id=$1 target=$2 condition=$3
  local case_root="$FIXTURE_ROOT/$run_id"
  local state_root="$FIXTURE_STATE_ANCHOR/$(/usr/bin/id -u)/$run_id"
  local fault_root="$case_root/fault-root"
  local marker="$case_root/authorization-consumed.marker"
  local output_file="$case_root/probe.stdout"
  local error_file="$case_root/probe.stderr"
  prepare_case_config "$case_root"
  /bin/mkdir -m 0700 "$state_root"
  case "$condition" in
    missing)
      ;;
    mode)
      if [[ "$target" == "snapshot" ]]; then
        /bin/mkdir -m 0700 "$fault_root"
      else
        /bin/mkdir -m 0711 "$fault_root"
      fi
      ;;
    acl)
      if [[ "$target" == "snapshot" ]]; then
        /bin/mkdir -m 0711 "$fault_root"
      else
        /bin/mkdir -m 0700 "$fault_root"
      fi
      add_extended_acl "$fault_root"
      ;;
    *)
      return 1
      ;;
  esac
  local config_sha guard_sha helper_sha status=0
  config_sha="$(portable_sha256 "$case_root/config")"
  guard_sha="$(portable_sha256 "$FIXTURE_GUARD")"
  helper_sha="$(portable_sha256 "$FIXTURE_HELPER")"
  if /usr/bin/env -i PATH="$FIXED_PATH" HOME="${HOME:-/var/empty}" TMPDIR="/tmp" \
      "$PROBE_LAUNCHER" --formal-armed-failure-offline-probe-v1 \
      "$target" "$run_id" "$case_root/config" "$config_sha" \
      "$FIXTURE_GUARD" "$guard_sha" "$FIXTURE_HELPER" "$helper_sha" \
      "$state_root" "$state_root/$run_id-formal-state.json" \
      "$fault_root" "$marker" >"$output_file" 2>"$error_file"; then
    status=0
  else
    status=$?
  fi
  if [[ $status -eq 0 || ! -s "$error_file" \
      || "$(<"$error_file")" != *"NOT_PROVISIONED"* ]]; then
    printf 'fault probe detail status=%s stderr=%s\n' \
      "$status" "$(<"$error_file")" >&2
    /bin/ls -la "$state_root" >&2 || true
    [[ ! -f "$state_root/$run_id-formal-state.json" ]] \
      || /bin/cat "$state_root/$run_id-formal-state.json" >&2
    return 1
  fi
  if ! validate_armed_failure_artifacts \
      "$case_root" "$run_id" "$marker" "$(<"$output_file")"; then
    printf 'fault artifact detail marker=%s output=%s files=%s runRoot=%s\n' \
      "$([[ -f "$marker" ]] && <"$marker" || printf MISSING)" \
      "$(<"$output_file")" \
      "$(/bin/ls -la "$state_root" 2>&1)" \
      "$([[ -e "$OS_TMP_ROOT/bim-lw2-e1-$run_id" ]] && printf PRESENT || printf ABSENT)" >&2
    return 1
  fi
}

run_signal_case() {
  local run_id=$1 signal_name=$2 expected_number=$3
  local case_root="$FIXTURE_ROOT/$run_id"
  local state_root="$FIXTURE_STATE_ANCHOR/$(/usr/bin/id -u)/$run_id"
  local ready="$case_root/child.ready"
  local observed="$case_root/signal.observed"
  local output_file="$case_root/probe.stdout"
  local error_file="$case_root/probe.stderr"
  prepare_case_config "$case_root"
  /bin/mkdir -m 0700 "$state_root"
  local config_sha guard_sha helper_sha
  config_sha="$(portable_sha256 "$case_root/config")"
  guard_sha="$(portable_sha256 "$FIXTURE_GUARD")"
  helper_sha="$(portable_sha256 "$FIXTURE_HELPER")"
  /usr/bin/env -i PATH="$FIXED_PATH" HOME="${HOME:-/var/empty}" TMPDIR="/tmp" \
    "$PROBE_LAUNCHER" --formal-signal-offline-probe-v1 \
    "$signal_name" "$run_id" "$case_root/config" "$config_sha" \
    "$FIXTURE_GUARD" "$guard_sha" "$FIXTURE_HELPER" "$helper_sha" \
    "$state_root" "$state_root/$run_id-formal-state.json" \
    "$ready" "$observed" >"$output_file" 2>"$error_file" &
  local probe_pid=$!
  local attempt
  for attempt in {1..200}; do
    [[ -f "$ready" ]] && break
    /bin/sleep 0.02
  done
  [[ -f "$ready" ]] || {
    printf 'signal probe did not become ready signal=%s status=%s stderr=%s\n' \
      "$signal_name" \
      "$(/bin/ps -o state= -p "$probe_pid" 2>/dev/null || printf EXITED)" \
      "$([[ -f "$error_file" ]] && /bin/cat "$error_file" || printf MISSING)" >&2
    /bin/kill -KILL "$probe_pid" 2>/dev/null || true
    wait "$probe_pid" 2>/dev/null || true
    return 1
  }
  /bin/kill "-$signal_name" "$probe_pid"
  local status=0
  if wait "$probe_pid"; then status=0; else status=$?; fi
  if [[ $status -eq 0 || ! -f "$observed" \
      || "$(<"$observed")" != "FORWARDED:$expected_number" \
      || ! -s "$error_file" \
      || "$(<"$error_file")" != *"without a PASS summary"* ]]; then
    printf 'signal probe detail status=%s observed=%s stderr=%s\n' \
      "$status" "$([[ -f "$observed" ]] && <"$observed" || printf MISSING)" \
      "$([[ -f "$error_file" ]] && <"$error_file" || printf MISSING)" >&2
    return 1
  fi
  if ! validate_armed_failure_artifacts \
      "$case_root" "$run_id" "$ready" "$(<"$output_file")" READY; then
    printf 'signal artifact detail output=%s files=%s runRoot=%s\n' \
      "$(<"$output_file")" "$(/bin/ls -la "$state_root" 2>&1)" \
      "$([[ -e "$OS_TMP_ROOT/bim-lw2-e1-$run_id" ]] && printf PRESENT || printf ABSENT)" >&2
    return 1
  fi
}

run_canonical_fail_case() {
  local run_id=e1canonfail
  local case_root="$FIXTURE_ROOT/$run_id"
  local state_root="$FIXTURE_STATE_ANCHOR/$(/usr/bin/id -u)/$run_id"
  local marker="$case_root/canonical-fail.marker"
  local output_file="$case_root/probe.stdout"
  local error_file="$case_root/probe.stderr"
  prepare_case_config "$case_root"
  /bin/mkdir -m 0700 "$state_root"
  local config_sha guard_sha helper_sha status=0
  config_sha="$(portable_sha256 "$case_root/config")"
  guard_sha="$(portable_sha256 "$FIXTURE_GUARD")"
  helper_sha="$(portable_sha256 "$FIXTURE_HELPER")"
  if /usr/bin/env -i PATH="$FIXED_PATH" HOME="${HOME:-/var/empty}" TMPDIR="/tmp" \
      "$PROBE_LAUNCHER" --formal-canonical-fail-offline-probe-v1 \
      changed "$run_id" "$case_root/config" "$config_sha" \
      "$FIXTURE_GUARD" "$guard_sha" "$FIXTURE_HELPER" "$helper_sha" \
      "$state_root" "$state_root/$run_id-formal-state.json" \
      "$case_root/snapshot-value" "$marker" \
      >"$output_file" 2>"$error_file"; then
    status=0
  else
    status=$?
  fi
  if [[ $status -eq 0 || ! -f "$marker" \
      || "$(<"$marker")" != "CANONICAL_FAIL_VALIDATED" \
      || ! -s "$error_file" \
      || "$(<"$error_file")" != *"canonical FAIL remained fail closed"* \
      || -e "$OS_TMP_ROOT/bim-lw2-e1-$run_id" \
      || -L "$OS_TMP_ROOT/bim-lw2-e1-$run_id" \
      || "$(<"$output_file")" == *"BIM_LW2_E1_NATIVE_SUMMARY"* \
      || "$(<"$output_file")" == *"_PASS"* ]]; then
    printf 'canonical FAIL probe detail status=%s marker=%s stdout=%s stderr=%s\n' \
      "$status" "$([[ -f "$marker" ]] && <"$marker" || printf MISSING)" \
      "$(<"$output_file")" "$(<"$error_file")" >&2
    /bin/ls -la "$state_root" >&2 || true
    [[ ! -f "$state_root/$run_id-formal-state.json.result.json" ]] \
      || /bin/cat "$state_root/$run_id-formal-state.json.result.json" >&2
    return 1
  fi
  /usr/bin/python3 -I -E -S - "$state_root" "$run_id" <<'PY'
import json
import os
import stat
import sys

root, run_id = sys.argv[1:]
state_name = f"{run_id}-formal-state.json"
result_name = state_name + ".result.json"
if sorted(os.listdir(root)) != [state_name, result_name]:
    raise SystemExit(1)
with open(os.path.join(root, result_name), "rb") as stream:
    payload = stream.read()
    info = os.fstat(stream.fileno())
result = json.loads(payload)
required = {
    "afterSnapshotSha256", "beforeGuardIdentity",
    "beforePythonRuntimeIdentity", "beforeSnapshotHelperIdentity",
    "beforeSnapshotSha256", "changedScopes", "changeState",
    "differenceOrigin", "eligible", "evidenceMeaning",
    "finalGuardIdentity", "finalPythonRuntimeIdentity",
    "finalSnapshotHelperIdentity", "integrityCheckPassed",
    "provesNoTransientWrites", "releaseState", "runId",
    "schemaVersion", "stateReceipt", "status", "verifiedAt",
}
identity_fields = (
    "beforeGuardIdentity", "finalGuardIdentity",
    "beforeSnapshotHelperIdentity", "finalSnapshotHelperIdentity",
    "beforePythonRuntimeIdentity", "finalPythonRuntimeIdentity",
)
if (
    set(result) != required
    or result["schemaVersion"] != "BIM_LW2_FORMAL_ZERO_CHANGE_RESULT_V1"
    or result["runId"] != run_id
    or result["releaseState"] != "NOT_RELEASED"
    or result["status"] != "FAIL"
    or result["changeState"] != "UNKNOWN_ORIGIN"
    or result["differenceOrigin"] != "UNKNOWN_ORIGIN"
    or not isinstance(result["changedScopes"], list)
    or not result["changedScopes"]
    or result["eligible"] is not False
    or result["integrityCheckPassed"] is not False
    or result["provesNoTransientWrites"] is not False
    or any(not isinstance(result[field], dict) for field in identity_fields)
    or not stat.S_ISREG(info.st_mode)
    or info.st_uid != os.getuid()
    or stat.S_IMODE(info.st_mode) != 0o600
):
    raise SystemExit(1)
PY
}

run_case() {
  local case_name=$1 mutate=$2 expected_status=$3 expected_change=$4
  local case_root="$FIXTURE_ROOT/$case_name"
  local run_parent="$case_root/runs"
  local run_root="$run_parent/e1-run"
  local config="$case_root/config"
  local snapshot_value="$case_root/snapshot-value"
  /bin/mkdir -m 0700 "$case_root" "$run_parent" "$run_root"
  /usr/bin/python3 -I -E -S - "$config" "$snapshot_value" <<'PY'
import json
import os
import sys

config, value = sys.argv[1], sys.argv[2]
with open(value, "x", encoding="utf-8") as stream:
    stream.write("stable-snapshot\n")
os.chmod(value, 0o600)
with open(config, "x", encoding="utf-8") as stream:
    stream.write(json.dumps({"snapshotFile": value}, sort_keys=True, separators=(",", ":")) + "\n")
os.chmod(config, 0o600)
PY

  local run_identity run_device run_inode
  run_identity="$(portable_file_identity "$run_root")"
  IFS=: read -r run_device run_inode <<<"$run_identity"

  local run_id
  if [[ "$case_name" == "unchanged" ]]; then
    run_id="e1offu0001"
  else
    run_id="e1offc0001"
  fi
  local state_root="$FIXTURE_STATE_ANCHOR/$(/usr/bin/id -u)/$run_id"
  /bin/mkdir -m 0700 "$state_root"
  local state_file="$state_root/$run_id-formal-state.json"
  local before before_fields state_sha state_device state_inode
  before="$(run_guard "$config" before "$run_id" "$state_file")"
  before_fields="$(parse_before_receipt "$before")" || {
    fail
    return
  }
  IFS=$'\t' read -r state_sha state_device state_inode <<<"$before_fields"
  pass

  remove_exact_empty_run_root \
    "$run_parent" "e1-run" "$run_device" "$run_inode" || {
    fail
    return
  }
  [[ ! -e "$run_root" && ! -L "$run_root" ]] || {
    fail
    return
  }
  pass

  if [[ "$mutate" == "true" ]]; then
    /usr/bin/python3 -I -E -S - "$snapshot_value" <<'PY'
import os
import sys

path = sys.argv[1]
descriptor = os.open(path, os.O_WRONLY | os.O_TRUNC | getattr(os, "O_NOFOLLOW", 0))
try:
    os.write(descriptor, b"deliberately-changed-snapshot\n")
    os.fsync(descriptor)
finally:
    os.close(descriptor)
PY
  fi

  local after_output after_status=0 stderr_file="$case_root/after.stderr"
  if after_output="$(run_guard "$config" after "$run_id" "$state_file" \
      "$state_sha" "$state_device" "$state_inode" 2>"$stderr_file")"; then
    after_status=0
  else
    after_status=$?
  fi
  [[ ! -s "$stderr_file" ]] || {
    fail
    return
  }
  if [[ "$expected_status" == "PASS" ]]; then
    [[ $after_status -eq 0 ]] || {
      fail
      return
    }
  else
    [[ $after_status -eq 1 ]] || {
      fail
      return
    }
  fi
  validate_after_receipt \
    "$after_output" "$expected_status" "$expected_change" \
    "$state_file.result.json" || {
    fail
    return
  }
  pass
}

main() {
  [[ $# -eq 1 && "$1" == "--self-test" ]] || {
    printf 'usage: check-bim-lw2-e1-formal-lifecycle-offline.sh --self-test\n' >&2
    exit 2
  }
  [[ -f "$REAL_GUARD" && ! -L "$REAL_GUARD" ]] || exit 2
  local fixture_base
  fixture_base="$(CDPATH= cd -- "${TMPDIR:-/tmp}" && pwd -P)"
  FIXTURE_ROOT="$(/usr/bin/mktemp -d \
    "${fixture_base}/bim-lw2-e1-formal-offline.XXXXXX")"
  /bin/chmod 0700 "$FIXTURE_ROOT"
  /bin/mkdir -m 0700 "$FIXTURE_ROOT/guard"
  PROBE_LAUNCHER="$FIXTURE_ROOT/bim-lw2-e1-launcher"
  FIXTURE_GUARD="$FIXTURE_ROOT/guard/check-bim-lw2-formal-zero-change.sh"
  FIXTURE_HELPER="$FIXTURE_ROOT/guard/bim-lw2-formal-readonly-snapshot.py"
  FIXTURE_STATE_ANCHOR="$FIXTURE_ROOT/formal-state"
  /bin/mkdir -m 0711 "$FIXTURE_STATE_ANCHOR"
  /bin/mkdir -m 0700 "$FIXTURE_STATE_ANCHOR/$(/usr/bin/id -u)"

  /usr/bin/python3 -I -E -S - \
    "$REAL_GUARD" "$FIXTURE_ROOT/guard/check-bim-lw2-formal-zero-change.sh" \
    "$FIXTURE_ROOT/guard/bim-lw2-formal-readonly-snapshot.py" \
    "$FIXTURE_STATE_ANCHOR" "$(/usr/bin/id -u)" <<'PY'
import hashlib
import os
import re
import sys

source_path, guard_path, helper_path, state_anchor, state_anchor_owner = sys.argv[1:]
helper = r'''import hashlib
import json
import os
import stat

fd = int(os.environ["BIM_LW2_FORMAL_SNAPSHOT_CONFIG_FD"])
info = os.fstat(fd)
os.lseek(fd, 0, os.SEEK_SET)
raw = os.read(fd, 65_537)
if (
    not stat.S_ISREG(info.st_mode)
    or info.st_uid != os.getuid()
    or stat.S_IMODE(info.st_mode) != 0o600
    or info.st_dev != int(os.environ["BIM_LW2_FORMAL_SNAPSHOT_CONFIG_DEVICE"])
    or info.st_ino != int(os.environ["BIM_LW2_FORMAL_SNAPSHOT_CONFIG_INODE"])
    or hashlib.sha256(raw).hexdigest() != os.environ["BIM_LW2_FORMAL_SNAPSHOT_CONFIG_SHA256"]
):
    raise SystemExit(1)
config = json.loads(raw)
if set(config) != {"snapshotFile"} or not os.path.isabs(config["snapshotFile"]):
    raise SystemExit(1)
value_fd = os.open(config["snapshotFile"], os.O_RDONLY | getattr(os, "O_NOFOLLOW", 0))
try:
    value_info = os.fstat(value_fd)
    value = os.read(value_fd, 4097)
finally:
    os.close(value_fd)
if (
    not stat.S_ISREG(value_info.st_mode)
    or value_info.st_uid != os.getuid()
    or stat.S_IMODE(value_info.st_mode) != 0o600
    or not value
    or len(value) > 4096
):
    raise SystemExit(1)
snapshot = {"schemaVersion": "BIM_LW2_FORMAL_SNAPSHOT_V1"}
for field, domain in (
    ("appSha256", b"app:"),
    ("databaseSha256", b"database:"),
    ("minioSha256", b"minio:"),
    ("workerSha256", b"worker:"),
):
    snapshot[field] = hashlib.sha256(domain + value).hexdigest()
print(json.dumps(snapshot, sort_keys=True, separators=(",", ":")))
'''
helper_bytes = helper.encode("utf-8")
with open(helper_path, "xb") as stream:
    stream.write(helper_bytes)
os.chmod(helper_path, 0o644)
approved = hashlib.sha256(helper_bytes).hexdigest()
with open(source_path, "r", encoding="utf-8") as stream:
    guard = stream.read()
pattern = re.compile(r'(?m)^readonly SNAPSHOT_HELPER_APPROVED_SHA256="[0-9a-f]{64}"$')
patched, replacements = pattern.subn(
    f'readonly SNAPSHOT_HELPER_APPROVED_SHA256="{approved}"', guard
)
if replacements != 1:
    raise SystemExit(1)
def normalize(text):
    return pattern.sub(
        'readonly SNAPSHOT_HELPER_APPROVED_SHA256="<FIXTURE>"', text
    )
normalized = normalize(guard)
normalized_patched = normalize(patched)
if normalized != normalized_patched:
    raise SystemExit(1)
with open(guard_path, "x", encoding="utf-8") as stream:
    stream.write(patched)
os.chmod(guard_path, 0o755)
PY

  "$LAUNCHER_BUILD" "$PROBE_LAUNCHER" \
    UNCONFIGURED UNCONFIGURED UNCONFIGURED UNCONFIGURED UNCONFIGURED \
    UNCONFIGURED UNCONFIGURED UNCONFIGURED UNCONFIGURED UNCONFIGURED \
    UNCONFIGURED UNCONFIGURED \
    "$FIXTURE_STATE_ANCHOR" "$(/usr/bin/id -u)"

  run_case "unchanged" false PASS FINAL_STATE_UNCHANGED
  run_case "changed" true FAIL UNKNOWN_ORIGIN

  CURRENT_CASE=e1snapmiss; run_armed_failure_case e1snapmiss snapshot missing && pass || fail
  CURRENT_CASE=e1snapmode; run_armed_failure_case e1snapmode snapshot mode && pass || fail
  CURRENT_CASE=e1snapacl1; run_armed_failure_case e1snapacl1 snapshot acl && pass || fail
  CURRENT_CASE=e1recpmiss; run_armed_failure_case e1recpmiss receipt missing && pass || fail
  CURRENT_CASE=e1recpmode; run_armed_failure_case e1recpmode receipt mode && pass || fail
  CURRENT_CASE=e1recpacl1; run_armed_failure_case e1recpacl1 receipt acl && pass || fail

  CURRENT_CASE=e1sigint01; run_signal_case e1sigint01 SIGINT 2 && pass || fail
  CURRENT_CASE=e1sigterm1; run_signal_case e1sigterm1 SIGTERM 15 && pass || fail
  CURRENT_CASE=e1sighup01; run_signal_case e1sighup01 SIGHUP 1 && pass || fail
  CURRENT_CASE=e1canonfail; run_canonical_fail_case && pass || fail

  if ((FAIL != 0 || PASS != 16)); then
    printf 'BIM_LW2_E1_FORMAL_LIFECYCLE_OFFLINE_FAIL PASS=%d FAIL=%d\n' \
      "$PASS" "$FAIL" >&2
    exit 1
  fi
  printf 'BIM_LW2_E1_FORMAL_LIFECYCLE_OFFLINE_PASS PASS=%d FAIL=%d externalResourcesTouched=false\n' \
    "$PASS" "$FAIL"
}

main "$@"
