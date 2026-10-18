#!/usr/bin/env bash
# MAIN-DIRECTORY V82 isolated MySQL 8.4 gate.
#
# This script owns exactly one run-id-labelled MySQL container and two
# run-id-scoped schemas. It does not start an application listener. Formal
# state is read before and after only through the reviewed SELECT-only helper;
# this scale process never receives formal database credentials.
set -euo pipefail
set +x
umask 077

ROOT_DIR="$(cd "$(dirname "$0")/../.." && pwd)"
MODE="${1:-}"
FILE_COUNT=""
MYSQL_IMAGE="${MYSQL_IMAGE:-mysql:8.4}"
MAVEN_IMAGE="${MAVEN_IMAGE:-maven:3.9.9-eclipse-temurin-21}"
MYSQL_IMAGE_ID=""
MYSQL_IMAGE_REPO_DIGEST=""
MAVEN_IMAGE_ID=""
MAVEN_IMAGE_REPO_DIGEST=""
RUN_ID="$(date +%Y%m%d%H%M%S)_$$_$(openssl rand -hex 5)"
SAFE_RUN_ID="${RUN_ID//[^A-Za-z0-9]/}"
SHORT_ID="$(printf '%s' "${RUN_ID}" | shasum -a 256 | cut -c1-12)"
CONTAINER="zhuoyu-main-directory-v82-${SHORT_ID}"
MAVEN_CONTAINER="${CONTAINER}-maven"
CONTAINER_LABEL_KEY="com.zhuoyu.acceptance.run-id"
CONTAINER_PURPOSE_KEY="com.zhuoyu.acceptance.purpose"
CONTAINER_PURPOSE="main-directory-v82"
MAVEN_CONTAINER_PURPOSE="main-directory-v82-maven"
FRESH_DB="delivery_main_directory_v82_fresh_${SHORT_ID}"
UPGRADE_DB="delivery_main_directory_v82_upgrade_${SHORT_ID}"
DB_USER="main_directory_$(printf '%s' "${RUN_ID}" | shasum -a 256 | cut -c1-16)"
ROOT_PASSWORD="$(openssl rand -hex 24)"
DB_PASSWORD="$(openssl rand -hex 24)"
RUNTIME_DIR="/tmp/zhuoyu-main-directory-v82-${SAFE_RUN_ID}"
STATE_FILE="${RUNTIME_DIR}/owned-state"
FROZEN_FORMAL_HELPER="${RUNTIME_DIR}/formal-readonly-helper"
FROZEN_FORMAL_CONFIG="${RUNTIME_DIR}/formal-readonly.conf"
MYSQL_CONTAINER_ID_FILE="${RUNTIME_DIR}/mysql.cid"
MAVEN_CONTAINER_ID_FILE="${RUNTIME_DIR}/maven.cid"
MAVEN_REPOSITORY_DIR="${RUNTIME_DIR}/maven-repository"
MAVEN_HOME_DIR="${RUNTIME_DIR}/maven-home"
MAVEN_TARGET_ROOT="${RUNTIME_DIR}/maven-targets"
MAVEN_EXCHANGE_DIR="${RUNTIME_DIR}/maven-exchange"
MAVEN_SOURCE_ROOT=""
MAVEN_SOURCE_ROOT_DEVICE=""
MAVEN_SOURCE_ROOT_INODE=""
EVIDENCE_DIR="${MAIN_DIRECTORY_V82_EVIDENCE_DIR:-${HOME}/.zhuoyu-delivery/acceptance/main-directory-v82-${SAFE_RUN_ID}}"
SUMMARY_FILE="${EVIDENCE_DIR}/summary.json"
SUMMARY_TEMP_FILE="${EVIDENCE_DIR}/.summary-${SAFE_RUN_ID}.tmp"
METRICS_FILE="${MAVEN_EXCHANGE_DIR}/query-metrics.json"
CONTAINER_DIAGNOSTICS_FILE="${EVIDENCE_DIR}/container-diagnostics.json"
MYSQL_TAIL_FILE="${EVIDENCE_DIR}/mysql-tail.log"
MAVEN_LOG_FILE="${EVIDENCE_DIR}/maven-redacted.log"
FORMAL_READONLY_FINGERPRINT_HELPER="${FORMAL_READONLY_FINGERPRINT_HELPER:-}"
FORMAL_READONLY_CONFIG_FILE="${FORMAL_READONLY_CONFIG_FILE:-}"
FORMAL_READONLY_REQUIRED_PRINCIPAL="${FORMAL_READONLY_REQUIRED_PRINCIPAL:-}"
FORMAL_READONLY_EXPECTED_CONTAINER="${FORMAL_READONLY_EXPECTED_CONTAINER:-}"
FORMAL_READONLY_EXPECTED_DATABASE="${FORMAL_READONLY_EXPECTED_DATABASE:-}"
FORMAL_READONLY_EXPECTED_DOCKER_BIN="${FORMAL_READONLY_EXPECTED_DOCKER_BIN:-}"
FORMAL_READONLY_EXPECTED_DOCKER_BIN_SHA256="${FORMAL_READONLY_EXPECTED_DOCKER_BIN_SHA256:-}"
FORMAL_READONLY_EXPECTED_DOCKER_HOST="${FORMAL_READONLY_EXPECTED_DOCKER_HOST:-}"
FORMAL_READONLY_HELPER_SHA256=45fad03adde3712dd20cdfee6afb9296770dc16fe4793adc86c4356bbaecdfa5
SAFE_HELPER_PATH="/usr/bin:/bin:/usr/sbin:/sbin"
SAFE_HELPER_HOME="${HOME:-/tmp}"
SAFE_HELPER_LANG="${LANG:-C.UTF-8}"
FORMAL_BEFORE=""
FORMAL_AFTER=""
FORMAL_AUDIT_BEFORE_MAX_ID=""
FORMAL_HELPER_FROZEN="false"
FORMAL_READONLY_CONFIG_SHA256=""
FORMAL_READONLY_CONFIG_TARGET=""
FORMAL_DOCKER_BIN_REALPATH=""
FORMAL_DOCKER_BIN_SHA256=""
FORMAL_DOCKER_BIN_FINGERPRINT=""
FORMAL_DOCKER_HOST=""
FORMAL_DOCKER_SOCKET_FINGERPRINT=""
FORMAL_DOCKER_DAEMON_ID=""
FORMAL_CONTAINER_ID=""
GIT_HEAD=""
BACKEND_SOURCE_SHA256=""
GATE_SCRIPT_SHA256=""
LEGACY_TEST_SOURCE_SHA256=""
CONTRACT_TEST_SOURCE_SHA256=""
V82_MIGRATION_SHA256=""
LEGACY_TESTS_EXECUTED=0
CONTRACT_TESTS_EXECUTED=0
PASS=0
FAIL=0
ROOT_P95_MS=0
DEPTH_P95_MS=0
TAIL_P95_MS=0
LATENCY_SAMPLES=0
# Always discard an inherited value. self_test applies a one-call override only
# to prove that pathname replacement after open is rejected.
SECURE_EVIDENCE_TEST_REPLACE_PATH=""
RECORDED_CONTAINER_ID=""
RECORDED_MAVEN_CONTAINER_ID=""
MAVEN_TARGET_MOUNTS=()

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
  scripts/dev/check-main-directory-v82-isolated.sh --self-test
  scripts/dev/check-main-directory-v82-isolated.sh --files 5001
  scripts/dev/check-main-directory-v82-isolated.sh --files 100000

The --files modes create one run-id-owned MySQL 8.4 container without publishing
any host port. Tests run in a run-id-owned Maven/JDK 21 container that directly
shares the MySQL network namespace. No application port is started. Only the two
accepted scale sizes are allowed so a typo cannot accidentally create an
unreviewed load.

Required for --files:
  FORMAL_READONLY_FINGERPRINT_HELPER=/absolute/private/executable
  FORMAL_READONLY_CONFIG_FILE=/absolute/private-0600-config
  FORMAL_READONLY_REQUIRED_PRINCIPAL=dedicated_main_directory_ro@localhost
  FORMAL_READONLY_EXPECTED_CONTAINER=reviewed-formal-mysql-container
  FORMAL_READONLY_EXPECTED_DATABASE=reviewed_formal_database
  FORMAL_READONLY_EXPECTED_DOCKER_BIN=/absolute/reviewed/docker
  FORMAL_READONLY_EXPECTED_DOCKER_BIN_SHA256=<64-lowercase-hex>
  FORMAL_READONLY_EXPECTED_DOCKER_HOST=unix:///absolute/reviewed/docker.sock

The executable must be a private copy of the main-owned
scripts/dev/main-directory-formal-readonly-fingerprint.sh with the frozen
SHA-256 required by this gate. The reviewed external 0600 config is copied to
one private 0400 run-owned file before the helper is invoked; both formal reads
use only that hash-bound copy. The helper emits the exact
MAIN_DIRECTORY_FORMAL_READONLY_V3 JSON contract. The post-run call receives
the frozen pre-run audit max ID and attributes only the bounded append. root and
hermes_agent_ro are prohibited; the dedicated account must have exactly the
seven reviewed table-level SELECT grants. A machine-readable summary is retained at
${MAIN_DIRECTORY_V82_EVIDENCE_DIR:-$HOME/.zhuoyu-delivery/acceptance/<run-id>}/summary.json.
The 5001-file run is PRECHECK_ONLY. A successful 100000-file run is only
DB_SCALE_PASS. releaseEligible remains false until the four HTTP API E2E checks
pass in a separate gate.
USAGE
}

valid_file_count() {
  [[ "$1" == "5001" || "$1" == "100000" ]]
}

sha256_file() {
  local path="$1"
  [[ -f "${path}" && ! -L "${path}" ]] || return 1
  shasum -a 256 -- "${path}" | awk '{print $1}'
}

bind_reviewed_gate_docker_bin() {
  local metadata
  [[ "${FORMAL_READONLY_EXPECTED_DOCKER_BIN}" == /* \
    && "${FORMAL_READONLY_EXPECTED_DOCKER_BIN_SHA256}" \
      =~ ^[0-9a-f]{64}$ ]] || return 1
  metadata="$(EXPECTED_DOCKER_BIN="${FORMAL_READONLY_EXPECTED_DOCKER_BIN}" \
    EXPECTED_DOCKER_SHA="${FORMAL_READONLY_EXPECTED_DOCKER_BIN_SHA256}" \
    python3 -I - <<'PY'
import hashlib
import os
import stat

path = os.path.realpath(os.environ["EXPECTED_DOCKER_BIN"])
if not os.path.isabs(path):
    raise SystemExit(1)
flags = os.O_RDONLY
if not hasattr(os, "O_NOFOLLOW"):
    raise SystemExit(1)
flags |= os.O_NOFOLLOW
try:
    descriptor = os.open(path, flags)
except OSError:
    raise SystemExit(1) from None
try:
    info = os.fstat(descriptor)
    if not stat.S_ISREG(info.st_mode) or info.st_mode & 0o022 \
            or info.st_mode & 0o111 == 0:
        raise SystemExit(1)
    digest = hashlib.sha256()
    while True:
        block = os.read(descriptor, 1024 * 1024)
        if not block:
            break
        digest.update(block)
finally:
    os.close(descriptor)
actual = digest.hexdigest()
if actual != os.environ["EXPECTED_DOCKER_SHA"]:
    raise SystemExit(1)
fingerprint = ":".join(map(str, (
    info.st_dev, info.st_ino, info.st_size, info.st_mtime_ns,
    info.st_ctime_ns, info.st_uid, stat.S_IMODE(info.st_mode),
)))
print(path + "|" + actual + "|" + fingerprint)
PY
  )" || return 1
  IFS='|' read -r FORMAL_DOCKER_BIN_REALPATH FORMAL_DOCKER_BIN_SHA256 \
    FORMAL_DOCKER_BIN_FINGERPRINT <<<"${metadata}"
  [[ "${FORMAL_DOCKER_BIN_REALPATH}" == /* \
    && "${FORMAL_DOCKER_BIN_SHA256}" \
      == "${FORMAL_READONLY_EXPECTED_DOCKER_BIN_SHA256}" \
    && -n "${FORMAL_DOCKER_BIN_FINGERPRINT}" ]]
}

verify_reviewed_gate_docker_bin() {
  [[ -n "${FORMAL_DOCKER_BIN_REALPATH}" \
    && -n "${FORMAL_DOCKER_BIN_SHA256}" \
    && -n "${FORMAL_DOCKER_BIN_FINGERPRINT}" ]] || return 1
  EXPECTED_DOCKER_BIN="${FORMAL_DOCKER_BIN_REALPATH}" \
  EXPECTED_DOCKER_SHA="${FORMAL_DOCKER_BIN_SHA256}" \
  EXPECTED_DOCKER_FINGERPRINT="${FORMAL_DOCKER_BIN_FINGERPRINT}" \
    python3 -I - <<'PY'
import hashlib
import os
import stat

path = os.environ["EXPECTED_DOCKER_BIN"]
flags = os.O_RDONLY
if hasattr(os, "O_NOFOLLOW"):
    flags |= os.O_NOFOLLOW
try:
    descriptor = os.open(path, flags)
except OSError:
    raise SystemExit(1) from None
try:
    info = os.fstat(descriptor)
    if not stat.S_ISREG(info.st_mode) or info.st_mode & 0o022 \
            or info.st_mode & 0o111 == 0:
        raise SystemExit(1)
    digest = hashlib.sha256()
    while True:
        block = os.read(descriptor, 1024 * 1024)
        if not block:
            break
        digest.update(block)
finally:
    os.close(descriptor)
fingerprint = ":".join(map(str, (
    info.st_dev, info.st_ino, info.st_size, info.st_mtime_ns,
    info.st_ctime_ns, info.st_uid, stat.S_IMODE(info.st_mode),
)))
raise SystemExit(0 if (
    digest.hexdigest() == os.environ["EXPECTED_DOCKER_SHA"]
    and fingerprint == os.environ["EXPECTED_DOCKER_FINGERPRINT"]
) else 1)
PY
}

bind_reviewed_docker_endpoint() {
  local metadata
  metadata="$(EXPECTED_DOCKER_HOST="${FORMAL_READONLY_EXPECTED_DOCKER_HOST}" \
    python3 -I - <<'PY'
import os
import stat

host = os.environ["EXPECTED_DOCKER_HOST"]
if not host.startswith("unix://"):
    raise SystemExit(1)
source = host[len("unix://"):]
if not source.startswith("/"):
    raise SystemExit(1)
path = os.path.realpath(source)
info = os.stat(path)
if not stat.S_ISSOCK(info.st_mode):
    raise SystemExit(1)
print("unix://" + path + "|" + ":".join(map(str, (
    info.st_dev, info.st_ino, info.st_uid, stat.S_IMODE(info.st_mode),
))))
PY
  )" || return 1
  IFS='|' read -r FORMAL_DOCKER_HOST FORMAL_DOCKER_SOCKET_FINGERPRINT \
    <<<"${metadata}"
  [[ "${FORMAL_DOCKER_HOST}" == unix:///* \
    && -n "${FORMAL_DOCKER_SOCKET_FINGERPRINT}" ]]
}

verify_frozen_docker_endpoint() {
  [[ -n "${FORMAL_DOCKER_HOST}" \
    && -n "${FORMAL_DOCKER_SOCKET_FINGERPRINT}" ]] || return 1
  DOCKER_HOST_TO_VERIFY="${FORMAL_DOCKER_HOST}" \
  EXPECTED_SOCKET_FINGERPRINT="${FORMAL_DOCKER_SOCKET_FINGERPRINT}" \
    python3 -I - <<'PY'
import os
import stat

host = os.environ["DOCKER_HOST_TO_VERIFY"]
if not host.startswith("unix://"):
    raise SystemExit(1)
path = host[len("unix://"):]
info = os.stat(path)
actual = ":".join(map(str, (
    info.st_dev, info.st_ino, info.st_uid, stat.S_IMODE(info.st_mode),
)))
raise SystemExit(0 if stat.S_ISSOCK(info.st_mode) \
    and actual == os.environ["EXPECTED_SOCKET_FINGERPRINT"] else 1)
PY
}

# Daemon freezing must not recurse through docker(), because docker() itself
# verifies the already-frozen daemon before and after every lifecycle command.
run_reviewed_docker_raw() {
  local status
  verify_reviewed_gate_docker_bin \
    && verify_frozen_docker_endpoint || return 126
  env -i PATH="/usr/bin:/bin" HOME="/tmp" LANG=C LC_ALL=C \
    DOCKER_HOST="${FORMAL_DOCKER_HOST}" \
    "${FORMAL_DOCKER_BIN_REALPATH}" "$@" || status=$?
  status="${status:-0}"
  verify_reviewed_gate_docker_bin \
    && verify_frozen_docker_endpoint || return 126
  return "${status}"
}

freeze_docker_daemon_id() {
  FORMAL_DOCKER_DAEMON_ID="$(run_reviewed_docker_raw \
    info --format '{{.ID}}')" || return 1
  [[ "${FORMAL_DOCKER_DAEMON_ID}" \
    =~ ^[A-Za-z0-9][A-Za-z0-9_.:-]{2,127}$ ]]
}

verify_frozen_docker_daemon_id() {
  local actual
  [[ -n "${FORMAL_DOCKER_DAEMON_ID}" ]] || return 1
  actual="$(run_reviewed_docker_raw info --format '{{.ID}}')" || return 1
  [[ "${actual}" == "${FORMAL_DOCKER_DAEMON_ID}" ]]
}

# Every image, lifecycle, inspection and cleanup command uses the reviewed
# executable and proves that it still reaches the frozen daemon both before
# and after the command.
docker() {
  local status=0
  verify_frozen_docker_daemon_id || return 126
  run_reviewed_docker_raw "$@" || status=$?
  verify_frozen_docker_daemon_id || return 126
  return "${status}"
}

freeze_formal_container_id() {
  local metadata container_name container_running
  metadata="$(docker inspect --type container \
    --format '{{.Id}}|{{.Name}}|{{.State.Running}}' \
    "${FORMAL_READONLY_EXPECTED_CONTAINER}")" || return 1
  IFS='|' read -r FORMAL_CONTAINER_ID container_name container_running \
    <<<"${metadata}"
  [[ "${FORMAL_CONTAINER_ID}" =~ ^[0-9a-f]{64}$ \
    && "${container_name}" == "/${FORMAL_READONLY_EXPECTED_CONTAINER}" \
    && "${container_running}" == "true" ]]
}

verify_frozen_formal_container_id() {
  local metadata actual_id container_name container_running
  [[ "${FORMAL_CONTAINER_ID}" =~ ^[0-9a-f]{64}$ ]] || return 1
  metadata="$(docker inspect --type container \
    --format '{{.Id}}|{{.Name}}|{{.State.Running}}' \
    "${FORMAL_READONLY_EXPECTED_CONTAINER}")" || return 1
  IFS='|' read -r actual_id container_name container_running <<<"${metadata}"
  [[ "${actual_id}" == "${FORMAL_CONTAINER_ID}" \
    && "${container_name}" == "/${FORMAL_READONLY_EXPECTED_CONTAINER}" \
    && "${container_running}" == "true" ]]
}

require_clean_git() {
  [[ -z "$(git -C "${ROOT_DIR}" status --porcelain=v1 --untracked-files=all)" ]]
}

backend_source_digest() {
  git -C "${ROOT_DIR}" ls-tree -r -z --full-tree HEAD backend \
    | shasum -a 256 | awk '{print $1}'
}

freeze_source_identity() {
  require_clean_git || return 1
  GIT_HEAD="$(git -C "${ROOT_DIR}" rev-parse --verify HEAD)" || return 1
  BACKEND_SOURCE_SHA256="$(backend_source_digest)" || return 1
  GATE_SCRIPT_SHA256="$(sha256_file \
    "${ROOT_DIR}/scripts/dev/check-main-directory-v82-isolated.sh")" || return 1
  LEGACY_TEST_SOURCE_SHA256="$(sha256_file \
    "${ROOT_DIR}/backend/delivery-app/src/test/java/com/zhuoyu/delivery/app/LegacyDirectoryProjectionV82MysqlIntegrationTest.java")" \
    || return 1
  CONTRACT_TEST_SOURCE_SHA256="$(sha256_file \
    "${ROOT_DIR}/backend/delivery-app/src/test/java/com/zhuoyu/delivery/app/MainDirectoryV82IsolatedScriptContractTest.java")" \
    || return 1
  V82_MIGRATION_SHA256="$(sha256_file \
    "${ROOT_DIR}/backend/delivery-app/src/main/resources/db/migration/V82__legacy_directory_projection.sql")" \
    || return 1
  [[ "${GIT_HEAD}" =~ ^[0-9a-f]{40}$ \
    && "${BACKEND_SOURCE_SHA256}" =~ ^[0-9a-f]{64}$ \
    && "${GATE_SCRIPT_SHA256}" =~ ^[0-9a-f]{64}$ \
    && "${LEGACY_TEST_SOURCE_SHA256}" =~ ^[0-9a-f]{64}$ \
    && "${CONTRACT_TEST_SOURCE_SHA256}" =~ ^[0-9a-f]{64}$ \
    && "${V82_MIGRATION_SHA256}" =~ ^[0-9a-f]{64}$ ]]
}

verify_frozen_source_identity() {
  local current_head current_backend current_gate current_legacy current_contract
  local current_v82
  require_clean_git || return 1
  current_head="$(git -C "${ROOT_DIR}" rev-parse --verify HEAD)" || return 1
  current_backend="$(backend_source_digest)" || return 1
  current_gate="$(sha256_file \
    "${ROOT_DIR}/scripts/dev/check-main-directory-v82-isolated.sh")" || return 1
  current_legacy="$(sha256_file \
    "${ROOT_DIR}/backend/delivery-app/src/test/java/com/zhuoyu/delivery/app/LegacyDirectoryProjectionV82MysqlIntegrationTest.java")" \
    || return 1
  current_contract="$(sha256_file \
    "${ROOT_DIR}/backend/delivery-app/src/test/java/com/zhuoyu/delivery/app/MainDirectoryV82IsolatedScriptContractTest.java")" \
    || return 1
  current_v82="$(sha256_file \
    "${ROOT_DIR}/backend/delivery-app/src/main/resources/db/migration/V82__legacy_directory_projection.sql")" \
    || return 1
  [[ "${current_head}" == "${GIT_HEAD}" \
    && "${current_backend}" == "${BACKEND_SOURCE_SHA256}" \
    && "${current_gate}" == "${GATE_SCRIPT_SHA256}" \
    && "${current_legacy}" == "${LEGACY_TEST_SOURCE_SHA256}" \
    && "${current_contract}" == "${CONTRACT_TEST_SOURCE_SHA256}" \
    && "${current_v82}" == "${V82_MIGRATION_SHA256}" ]]
}

resolve_image_identity() {
  local image_ref="$1" inspect_json
  inspect_json="$(docker image inspect -- "${image_ref}")" || return 1
  IMAGE_INSPECT_JSON="${inspect_json}" IMAGE_REF_VALUE="${image_ref}" \
    python3 -I - <<'PY'
import json
import os
import re

payload = json.loads(os.environ["IMAGE_INSPECT_JSON"])
if not isinstance(payload, list) or len(payload) != 1:
    raise SystemExit(1)
image_id = payload[0].get("Id")
repo_digests = payload[0].get("RepoDigests")
if not isinstance(image_id, str) or not re.fullmatch(r"sha256:[0-9a-f]{64}", image_id):
    raise SystemExit(1)
if not isinstance(repo_digests, list) or not repo_digests:
    raise SystemExit(1)
valid = sorted({
    value for value in repo_digests
    if isinstance(value, str)
    and re.fullmatch(r"[^@\s]+@sha256:[0-9a-f]{64}", value)
})
reference = os.environ["IMAGE_REF_VALUE"].split("@", 1)[0]
tail = reference.rsplit("/", 1)[-1]
repository = reference.rsplit(":", 1)[0] if ":" in tail else reference
matching = [value for value in valid if value.split("@", 1)[0] == repository]
if len(matching) != 1:
    raise SystemExit(1)
print(image_id + "|" + matching[0])
PY
}

freeze_image_identities() {
  local mysql_identity maven_identity
  mysql_identity="$(resolve_image_identity "${MYSQL_IMAGE}")" || return 1
  maven_identity="$(resolve_image_identity "${MAVEN_IMAGE}")" || return 1
  IFS='|' read -r MYSQL_IMAGE_ID MYSQL_IMAGE_REPO_DIGEST \
    <<<"${mysql_identity}"
  IFS='|' read -r MAVEN_IMAGE_ID MAVEN_IMAGE_REPO_DIGEST \
    <<<"${maven_identity}"
  [[ "${MYSQL_IMAGE_ID}" =~ ^sha256:[0-9a-f]{64}$ \
    && "${MAVEN_IMAGE_ID}" =~ ^sha256:[0-9a-f]{64}$ \
    && "${MYSQL_IMAGE_REPO_DIGEST}" =~ @sha256:[0-9a-f]{64}$ \
    && "${MAVEN_IMAGE_REPO_DIGEST}" =~ @sha256:[0-9a-f]{64}$ ]]
}

verify_frozen_image_identities() {
  local mysql_identity maven_identity
  mysql_identity="$(resolve_image_identity "${MYSQL_IMAGE}")" || return 1
  maven_identity="$(resolve_image_identity "${MAVEN_IMAGE}")" || return 1
  [[ "${mysql_identity}" == "${MYSQL_IMAGE_ID}|${MYSQL_IMAGE_REPO_DIGEST}" \
    && "${maven_identity}" == "${MAVEN_IMAGE_ID}|${MAVEN_IMAGE_REPO_DIGEST}" ]]
}

verify_container_image() {
  local container_id="$1" expected_image_id="$2" actual_image_id
  [[ "${expected_image_id}" =~ ^sha256:[0-9a-f]{64}$ ]] || return 1
  actual_image_id="$(docker inspect --type container "${container_id}" \
    --format '{{.Image}}')" || return 1
  [[ "${actual_image_id}" == "${expected_image_id}" ]]
}

valid_owned_resource_name() {
  [[ "$1" == "${CONTAINER}" \
    || "$1" == "${MAVEN_CONTAINER}" \
    || "$1" == "${FRESH_DB}" \
    || "$1" == "${UPGRADE_DB}" \
    || "$1" == "${DB_USER}" ]]
}

classify_container_inspect() {
  local inspect_status="$1" inspect_output="$2"
  if [[ "${inspect_status}" -eq 0 ]]; then
    printf 'EXISTS'
  elif [[ "${inspect_status}" -eq 1 \
    && "${inspect_output}" =~ (No[[:space:]]such[[:space:]](object|container)) ]]; then
    printf 'ABSENT'
  else
    printf 'UNKNOWN'
  fi
}

container_state_for() {
  local target="$1" inspect_output inspect_status
  if inspect_output="$(docker inspect --type container "${target}" 2>&1)"; then
    inspect_status=0
  else
    inspect_status=$?
  fi
  classify_container_inspect "${inspect_status}" "${inspect_output}"
}

actual_container_id() {
  docker inspect --type container "${CONTAINER}" --format '{{.Id}}'
}

actual_maven_container_id() {
  docker inspect --type container "${MAVEN_CONTAINER}" --format '{{.Id}}'
}

container_label() {
  local target="$1" key="$2"
  docker inspect --type container "${target}" \
    --format "{{index .Config.Labels \"${key}\"}}"
}

container_name() {
  docker inspect --type container "$1" --format '{{.Name}}'
}

read_container_id_file() {
  local path="$1"
  [[ -f "${path}" && ! -L "${path}" ]] || return 1
  CIDFILE_TO_CHECK="${path}" python3 -I - <<'PY'
import os
import re
import stat

path = os.environ["CIDFILE_TO_CHECK"]
info = os.lstat(path)
if (
    not stat.S_ISREG(info.st_mode)
    or info.st_uid != os.getuid()
    or info.st_mode & 0o077
):
    raise SystemExit(1)
with open(path, encoding="ascii") as handle:
    value = handle.read().strip()
if not re.fullmatch(r"[0-9a-f]{64}", value):
    raise SystemExit(1)
print(value)
PY
}

cidfile_matches() {
  local path="$1" expected="$2" actual
  [[ "${expected}" =~ ^[0-9a-f]{64}$ ]] || return 1
  actual="$(read_container_id_file "${path}")" || return 1
  [[ "${actual}" == "${expected}" ]]
}

container_has_no_published_ports() {
  local container_id="$1" bindings publish_all_ports network_ports
  [[ "${container_id}" =~ ^[0-9a-f]{64}$ ]] || return 1
  bindings="$(docker inspect --type container \
    --format '{{json .HostConfig.PortBindings}}' "${container_id}")" \
    || return 1
  publish_all_ports="$(docker inspect --type container \
    --format '{{json .HostConfig.PublishAllPorts}}' "${container_id}")" \
    || return 1
  network_ports="$(docker inspect --type container \
    --format '{{json .NetworkSettings.Ports}}' "${container_id}")" \
    || return 1
  PORT_BINDINGS_JSON="${bindings}" \
    PUBLISH_ALL_PORTS_JSON="${publish_all_ports}" \
    NETWORK_PORTS_JSON="${network_ports}" \
    python3 -I - <<'PY'
import json
import os

def has_no_bindings(value):
    if value is None:
        return True
    if not isinstance(value, dict):
        return False
    return all(item in (None, []) for item in value.values())

port_bindings = json.loads(os.environ["PORT_BINDINGS_JSON"])
publish_all_ports = json.loads(os.environ["PUBLISH_ALL_PORTS_JSON"])
network_ports = json.loads(os.environ["NETWORK_PORTS_JSON"])
raise SystemExit(
    0
    if publish_all_ports is False
    and has_no_bindings(port_bindings)
    and has_no_bindings(network_ports)
    else 1
)
PY
}

owned_maven_container() {
  local actual_id actual_name actual_run_label actual_purpose_label
  [[ "${RECORDED_MAVEN_CONTAINER_ID}" =~ ^[0-9a-f]{64}$ ]] || return 1
  state_matches_run || return 1
  cidfile_matches "${MAVEN_CONTAINER_ID_FILE}" \
    "${RECORDED_MAVEN_CONTAINER_ID}" || return 1
  actual_id="$(actual_maven_container_id)" || return 1
  actual_name="$(container_name "${RECORDED_MAVEN_CONTAINER_ID}")" \
    || return 1
  actual_run_label="$(container_label "${RECORDED_MAVEN_CONTAINER_ID}" \
    "${CONTAINER_LABEL_KEY}")" || return 1
  actual_purpose_label="$(container_label "${RECORDED_MAVEN_CONTAINER_ID}" \
    "${CONTAINER_PURPOSE_KEY}")" || return 1
  [[ "${actual_id}" == "${RECORDED_MAVEN_CONTAINER_ID}" \
    && "${actual_name}" == "/${MAVEN_CONTAINER}" \
    && "${actual_run_label}" == "${RUN_ID}" \
    && "${actual_purpose_label}" == "${MAVEN_CONTAINER_PURPOSE}" ]]
}

owned_container() {
  local actual_id actual_name actual_run_label actual_purpose_label
  [[ "${RECORDED_CONTAINER_ID}" =~ ^[0-9a-f]{64}$ ]] || return 1
  state_matches_run || return 1
  cidfile_matches "${MYSQL_CONTAINER_ID_FILE}" \
    "${RECORDED_CONTAINER_ID}" || return 1
  actual_id="$(actual_container_id)" || return 1
  actual_name="$(container_name "${RECORDED_CONTAINER_ID}")" || return 1
  actual_run_label="$(container_label "${RECORDED_CONTAINER_ID}" \
    "${CONTAINER_LABEL_KEY}")" || return 1
  actual_purpose_label="$(container_label "${RECORDED_CONTAINER_ID}" \
    "${CONTAINER_PURPOSE_KEY}")" || return 1
  [[ "${actual_id}" == "${RECORDED_CONTAINER_ID}" \
    && "${actual_name}" == "/${CONTAINER}" \
    && "${actual_run_label}" == "${RUN_ID}" \
    && "${actual_purpose_label}" == "${CONTAINER_PURPOSE}" ]]
}

secure_capture_file() {
  local path="$1"
  FILE_TO_CREATE="${path}" \
  SECURE_CAPTURE_TEST_FAIL_AFTER_BYTES="${SECURE_CAPTURE_TEST_FAIL_AFTER_BYTES:-}" \
    python3 -I -c '
import os
import stat
import sys

path = os.environ["FILE_TO_CREATE"]
parent = os.path.dirname(path) or "."
name = os.path.basename(path)
if not name or name in (".", ".."):
    raise SystemExit(1)
parent_flags = os.O_RDONLY
if hasattr(os, "O_DIRECTORY"):
    parent_flags |= os.O_DIRECTORY
if hasattr(os, "O_NOFOLLOW"):
    parent_flags |= os.O_NOFOLLOW
parent_fd = os.open(parent, parent_flags)
flags = os.O_WRONLY | os.O_CREAT | os.O_EXCL
if hasattr(os, "O_NOFOLLOW"):
    flags |= os.O_NOFOLLOW
descriptor = -1
identity = None
try:
    descriptor = os.open(name, flags, 0o600, dir_fd=parent_fd)
    info = os.fstat(descriptor)
    if (
        not stat.S_ISREG(info.st_mode)
        or info.st_uid != os.getuid()
        or stat.S_IMODE(info.st_mode) != 0o600
    ):
        raise OSError("unsafe capture target")
    identity = (info.st_dev, info.st_ino)
    fail_after_raw = os.environ.get("SECURE_CAPTURE_TEST_FAIL_AFTER_BYTES", "")
    fail_after = int(fail_after_raw) if fail_after_raw else None
    written = 0
    while True:
        block = sys.stdin.buffer.read(1024 * 1024)
        if not block:
            break
        view = memoryview(block)
        while view:
            count = os.write(descriptor, view)
            if count <= 0:
                raise OSError("short capture write")
            written += count
            view = view[count:]
            if fail_after is not None and written >= fail_after:
                raise OSError("injected secure capture failure")
    os.fsync(descriptor)
    os.close(descriptor)
    descriptor = -1
    os.fsync(parent_fd)
except BaseException:
    if descriptor >= 0:
        try:
            os.close(descriptor)
        except OSError:
            pass
    if identity is not None:
        try:
            current = os.stat(name, dir_fd=parent_fd, follow_symlinks=False)
            if (
                stat.S_ISREG(current.st_mode)
                and (current.st_dev, current.st_ino) == identity
            ):
                os.unlink(name, dir_fd=parent_fd)
                os.fsync(parent_fd)
        except FileNotFoundError:
            pass
    raise SystemExit(1) from None
finally:
    os.close(parent_fd)
'
}

capture_container_diagnostics() {
  state_matches_run && owned_container || return 1
  docker inspect "${RECORDED_CONTAINER_ID}" --format '{{json .State}}' \
    | jq '{
        status: .Status,
        running: .Running,
        oomKilled: .OOMKilled,
        exitCode: .ExitCode,
        error: .Error,
        startedAt: .StartedAt,
        finishedAt: .FinishedAt
      }' | secure_capture_file "${CONTAINER_DIAGNOSTICS_FILE}" || return 1
  docker logs --tail 200 "${RECORDED_CONTAINER_ID}" 2>&1 \
    | ROOT_SECRET="${ROOT_PASSWORD}" \
      DB_SECRET="${DB_PASSWORD}" \
      DB_USER_SECRET="${DB_USER}" \
      python3 -I -c '
import os
import sys

text = sys.stdin.read()
for secret in (
    os.environ.get("ROOT_SECRET", ""),
    os.environ.get("DB_SECRET", ""),
    os.environ.get("DB_USER_SECRET", ""),
):
    if secret:
        text = text.replace(secret, "<redacted>")
sys.stdout.write(text)
' | secure_capture_file "${MYSQL_TAIL_FILE}" || return 1
}

write_state_file() {
  {
    printf 'run_id=%s\n' "${RUN_ID}"
    printf 'container=%s\n' "${CONTAINER}"
    printf 'container_id=%s\n' "${RECORDED_CONTAINER_ID}"
    printf 'maven_container=%s\n' "${MAVEN_CONTAINER}"
    printf 'maven_container_id=%s\n' "${RECORDED_MAVEN_CONTAINER_ID}"
    printf 'fresh_db=%s\n' "${FRESH_DB}"
    printf 'upgrade_db=%s\n' "${UPGRADE_DB}"
    printf 'db_user=%s\n' "${DB_USER}"
  } >"${STATE_FILE}"
  chmod 600 "${STATE_FILE}"
}

write_state() {
  [[ ! -e "${RUNTIME_DIR}" ]] || die "运行目录已存在，拒绝复用：${RUNTIME_DIR}"
  mkdir -m 700 -- "${RUNTIME_DIR}"
  write_state_file
}

state_matches_run() {
  [[ -f "${STATE_FILE}" && ! -L "${STATE_FILE}" ]] || return 1
  STATE_TO_CHECK="${STATE_FILE}" \
  EXPECTED_RUN_ID="${RUN_ID}" \
  EXPECTED_CONTAINER="${CONTAINER}" \
  EXPECTED_CONTAINER_ID="${RECORDED_CONTAINER_ID}" \
  EXPECTED_MAVEN_CONTAINER="${MAVEN_CONTAINER}" \
  EXPECTED_MAVEN_CONTAINER_ID="${RECORDED_MAVEN_CONTAINER_ID}" \
  EXPECTED_FRESH_DB="${FRESH_DB}" \
  EXPECTED_UPGRADE_DB="${UPGRADE_DB}" \
  EXPECTED_DB_USER="${DB_USER}" python3 -I - <<'PY'
import os
import stat

path = os.environ["STATE_TO_CHECK"]
info = os.lstat(path)
if not stat.S_ISREG(info.st_mode) or info.st_uid != os.getuid() or info.st_mode & 0o077:
    raise SystemExit(1)
with open(path, encoding="utf-8") as handle:
    values = dict(line.rstrip("\n").split("=", 1) for line in handle if "=" in line)
expected = {
    "run_id": os.environ["EXPECTED_RUN_ID"],
    "container": os.environ["EXPECTED_CONTAINER"],
    "container_id": os.environ["EXPECTED_CONTAINER_ID"],
    "maven_container": os.environ["EXPECTED_MAVEN_CONTAINER"],
    "maven_container_id": os.environ["EXPECTED_MAVEN_CONTAINER_ID"],
    "fresh_db": os.environ["EXPECTED_FRESH_DB"],
    "upgrade_db": os.environ["EXPECTED_UPGRADE_DB"],
    "db_user": os.environ["EXPECTED_DB_USER"],
}
raise SystemExit(0 if values == expected else 1)
PY
}

state_static_matches_run() {
  [[ -f "${STATE_FILE}" && ! -L "${STATE_FILE}" ]] || return 1
  STATE_TO_CHECK="${STATE_FILE}" \
  EXPECTED_RUN_ID="${RUN_ID}" \
  EXPECTED_CONTAINER="${CONTAINER}" \
  EXPECTED_MAVEN_CONTAINER="${MAVEN_CONTAINER}" \
  EXPECTED_FRESH_DB="${FRESH_DB}" \
  EXPECTED_UPGRADE_DB="${UPGRADE_DB}" \
  EXPECTED_DB_USER="${DB_USER}" python3 -I - <<'PY'
import os
import re
import stat

path = os.environ["STATE_TO_CHECK"]
info = os.lstat(path)
if not stat.S_ISREG(info.st_mode) or info.st_uid != os.getuid() or info.st_mode & 0o077:
    raise SystemExit(1)
with open(path, encoding="utf-8") as handle:
    values = dict(line.rstrip("\n").split("=", 1) for line in handle if "=" in line)
expected = {
    "run_id": os.environ["EXPECTED_RUN_ID"],
    "container": os.environ["EXPECTED_CONTAINER"],
    "maven_container": os.environ["EXPECTED_MAVEN_CONTAINER"],
    "fresh_db": os.environ["EXPECTED_FRESH_DB"],
    "upgrade_db": os.environ["EXPECTED_UPGRADE_DB"],
    "db_user": os.environ["EXPECTED_DB_USER"],
}
if set(values) != set(expected) | {"container_id", "maven_container_id"}:
    raise SystemExit(1)
if any(values[key] != value for key, value in expected.items()):
    raise SystemExit(1)
for key in ("container_id", "maven_container_id"):
    if values[key] and not re.fullmatch(r"[0-9a-f]{64}", values[key]):
        raise SystemExit(1)
PY
}

state_value() {
  local key="$1"
  awk -F= -v wanted="${key}" '$1 == wanted {print substr($0, length($1) + 2)}' \
    "${STATE_FILE}"
}

recover_recorded_container_ids() {
  local state_mysql_id state_maven_id cidfile_id changed=false
  state_static_matches_run || return 1
  state_mysql_id="$(state_value container_id)" || return 1
  state_maven_id="$(state_value maven_container_id)" || return 1

  if [[ -n "${RECORDED_CONTAINER_ID}" \
    && -n "${state_mysql_id}" \
    && "${RECORDED_CONTAINER_ID}" != "${state_mysql_id}" ]]; then
    return 1
  fi
  if [[ -n "${RECORDED_MAVEN_CONTAINER_ID}" \
    && -n "${state_maven_id}" \
    && "${RECORDED_MAVEN_CONTAINER_ID}" != "${state_maven_id}" ]]; then
    return 1
  fi
  if [[ -z "${RECORDED_CONTAINER_ID}" && -n "${state_mysql_id}" ]]; then
    RECORDED_CONTAINER_ID="${state_mysql_id}"
  fi
  if [[ -z "${RECORDED_MAVEN_CONTAINER_ID}" && -n "${state_maven_id}" ]]; then
    RECORDED_MAVEN_CONTAINER_ID="${state_maven_id}"
  fi
  if [[ -z "${RECORDED_CONTAINER_ID}" && -e "${MYSQL_CONTAINER_ID_FILE}" ]]; then
    cidfile_id="$(read_container_id_file "${MYSQL_CONTAINER_ID_FILE}")" || return 1
    RECORDED_CONTAINER_ID="${cidfile_id}"
    changed=true
  fi
  if [[ -z "${RECORDED_MAVEN_CONTAINER_ID}" \
    && -e "${MAVEN_CONTAINER_ID_FILE}" ]]; then
    cidfile_id="$(read_container_id_file "${MAVEN_CONTAINER_ID_FILE}")" \
      || return 1
    RECORDED_MAVEN_CONTAINER_ID="${cidfile_id}"
    changed=true
  fi
  if [[ "${changed}" == "true" \
    || "${state_mysql_id}" != "${RECORDED_CONTAINER_ID}" \
    || "${state_maven_id}" != "${RECORDED_MAVEN_CONTAINER_ID}" ]]; then
    write_state_file || return 1
  fi
  state_matches_run
}

safe_remove_runtime() {
  [[ -d "${RUNTIME_DIR}" ]] || return 0
  state_matches_run || return 1
  rm -rf -- "${RUNTIME_DIR}"
}

is_private_regular() {
  local path="$1"
  [[ "${path}" == /* && -f "${path}" && ! -L "${path}" ]] || return 1
  FILE_TO_CHECK="${path}" python3 -I - <<'PY'
import os
import stat

info = os.lstat(os.environ["FILE_TO_CHECK"])
raise SystemExit(
    0 if stat.S_ISREG(info.st_mode)
    and info.st_uid == os.getuid()
    and info.st_mode & 0o077 == 0
    else 1
)
PY
}

is_private_executable() {
  local path="$1"
  is_private_regular "${path}" && [[ -x "${path}" ]]
}

is_private_0600_config() {
  local path="$1"
  is_private_regular "${path}" || return 1
  CONFIG_TO_CHECK="${path}" python3 -I - <<'PY'
import os
import stat

info = os.lstat(os.environ["CONFIG_TO_CHECK"])
raise SystemExit(0 if stat.S_IMODE(info.st_mode) == 0o600 else 1)
PY
}

freeze_formal_config() {
  local metadata config_container config_database config_principal
  local docker_bin_realpath docker_bin_sha256
  [[ ! -e "${FROZEN_FORMAL_CONFIG}" && ! -L "${FROZEN_FORMAL_CONFIG}" ]] \
    || return 1
  metadata="$(SOURCE_CONFIG="${FORMAL_READONLY_CONFIG_FILE}" \
    TARGET_CONFIG="${FROZEN_FORMAL_CONFIG}" \
    EXPECTED_PRINCIPAL="${FORMAL_READONLY_REQUIRED_PRINCIPAL}" \
    EXPECTED_CONTAINER="${FORMAL_READONLY_EXPECTED_CONTAINER}" \
    EXPECTED_DATABASE="${FORMAL_READONLY_EXPECTED_DATABASE}" \
    EXPECTED_DOCKER_BIN="${FORMAL_READONLY_EXPECTED_DOCKER_BIN}" \
    EXPECTED_DOCKER_BIN_SHA256="${FORMAL_READONLY_EXPECTED_DOCKER_BIN_SHA256}" \
    python3 -I - <<'PY'
import hashlib
import os
import re
import stat

source = os.environ["SOURCE_CONFIG"]
target = os.environ["TARGET_CONFIG"]
source_flags = os.O_RDONLY
if hasattr(os, "O_NOFOLLOW"):
    source_flags |= os.O_NOFOLLOW
source_fd = os.open(source, source_flags)
try:
    before = os.fstat(source_fd)
    if not stat.S_ISREG(before.st_mode) or before.st_uid != os.getuid() \
            or stat.S_IMODE(before.st_mode) != 0o600:
        raise SystemExit(1)
    chunks = []
    while True:
        block = os.read(source_fd, 65536)
        if not block:
            break
        chunks.append(block)
    after = os.fstat(source_fd)
    if (before.st_dev, before.st_ino, before.st_size, before.st_mtime_ns) != \
            (after.st_dev, after.st_ino, after.st_size, after.st_mtime_ns):
        raise SystemExit(1)
    content = b"".join(chunks)
finally:
    os.close(source_fd)

try:
    text = content.decode("utf-8")
except UnicodeDecodeError:
    raise SystemExit(1)
values = {}
for line in text.splitlines():
    if not line or line.startswith("#"):
        continue
    if "\r" in line or "=" not in line:
        raise SystemExit(1)
    key, value = line.split("=", 1)
    if not key or not value or key in values:
        raise SystemExit(1)
    values[key] = value
required = {
    "schemaVersion", "transport", "dockerBin", "containerName",
    "database", "username", "accountHost", "password",
}
if set(values) != required:
    raise SystemExit(1)
if values["schemaVersion"] != "MAIN_DIRECTORY_FORMAL_READONLY_CONFIG_V1" \
        or values["transport"] != "DOCKER_EXEC_SOCKET":
    raise SystemExit(1)
if not values["dockerBin"].startswith("/"):
    raise SystemExit(1)
if not re.fullmatch(r"[A-Za-z0-9][A-Za-z0-9_.-]{0,127}", values["containerName"]):
    raise SystemExit(1)
if not re.fullmatch(r"[A-Za-z][A-Za-z0-9_]{0,63}", values["database"]):
    raise SystemExit(1)
if not re.fullmatch(r"[A-Za-z][A-Za-z0-9_]{2,31}", values["username"]):
    raise SystemExit(1)
if values["accountHost"] != "localhost" \
        or not re.fullmatch(r"[A-Za-z0-9_-]{32,128}", values["password"]):
    raise SystemExit(1)
principal = f'{values["username"]}@{values["accountHost"]}'
if principal != os.environ["EXPECTED_PRINCIPAL"]:
    raise SystemExit(1)
if values["containerName"] != os.environ["EXPECTED_CONTAINER"] \
        or values["database"] != os.environ["EXPECTED_DATABASE"]:
    raise SystemExit(1)
expected_docker_bin = os.path.realpath(os.environ["EXPECTED_DOCKER_BIN"])
config_docker_bin = os.path.realpath(values["dockerBin"])
if config_docker_bin != expected_docker_bin:
    raise SystemExit(1)
docker_flags = os.O_RDONLY
if hasattr(os, "O_NOFOLLOW"):
    docker_flags |= os.O_NOFOLLOW
docker_fd = os.open(config_docker_bin, docker_flags)
try:
    docker_info = os.fstat(docker_fd)
    if not stat.S_ISREG(docker_info.st_mode) or docker_info.st_mode & 0o022 \
            or docker_info.st_mode & 0o111 == 0:
        raise SystemExit(1)
    docker_digest = hashlib.sha256()
    while True:
        block = os.read(docker_fd, 1024 * 1024)
        if not block:
            break
        docker_digest.update(block)
finally:
    os.close(docker_fd)
docker_sha256 = docker_digest.hexdigest()
if not re.fullmatch(r"[0-9a-f]{64}", os.environ["EXPECTED_DOCKER_BIN_SHA256"]) \
        or docker_sha256 != os.environ["EXPECTED_DOCKER_BIN_SHA256"]:
    raise SystemExit(1)

target_flags = os.O_WRONLY | os.O_CREAT | os.O_EXCL
if hasattr(os, "O_NOFOLLOW"):
    target_flags |= os.O_NOFOLLOW
target_fd = os.open(target, target_flags, 0o400)
try:
    offset = 0
    while offset < len(content):
        offset += os.write(target_fd, content[offset:])
    os.fsync(target_fd)
finally:
    os.close(target_fd)
os.chmod(target, 0o400)
info = os.lstat(target)
if not stat.S_ISREG(info.st_mode) or info.st_uid != os.getuid() \
        or stat.S_IMODE(info.st_mode) != 0o400:
    raise SystemExit(1)
print("|".join((
    hashlib.sha256(content).hexdigest(), values["containerName"],
    values["database"], principal, config_docker_bin, docker_sha256,
)))
PY
  )" || return 1
  IFS='|' read -r FORMAL_READONLY_CONFIG_SHA256 config_container \
    config_database config_principal docker_bin_realpath docker_bin_sha256 \
    <<<"${metadata}"
  [[ "${FORMAL_READONLY_CONFIG_SHA256}" =~ ^[0-9a-f]{64}$ \
    && "${config_container}" == "${FORMAL_READONLY_EXPECTED_CONTAINER}" \
    && "${config_database}" == "${FORMAL_READONLY_EXPECTED_DATABASE}" \
    && "${config_principal}" == "${FORMAL_READONLY_REQUIRED_PRINCIPAL}" \
    && "${docker_bin_sha256}" == "${FORMAL_READONLY_EXPECTED_DOCKER_BIN_SHA256}" ]] \
    || return 1
  FORMAL_READONLY_CONFIG_TARGET="${config_container}|${config_database}|${config_principal}"
  FORMAL_DOCKER_BIN_REALPATH="${docker_bin_realpath}"
  FORMAL_DOCKER_BIN_SHA256="${docker_bin_sha256}"
  verify_frozen_formal_config
}

verify_frozen_formal_config() {
  FROZEN_CONFIG="${FROZEN_FORMAL_CONFIG}" \
  EXPECTED_SHA="${FORMAL_READONLY_CONFIG_SHA256}" python3 -I - <<'PY'
import hashlib
import os
import stat

path = os.environ["FROZEN_CONFIG"]
info = os.lstat(path)
if not stat.S_ISREG(info.st_mode) or info.st_uid != os.getuid() \
        or stat.S_IMODE(info.st_mode) != 0o400:
    raise SystemExit(1)
with open(path, "rb") as handle:
    digest = hashlib.sha256(handle.read()).hexdigest()
raise SystemExit(0 if digest == os.environ["EXPECTED_SHA"] else 1)
PY
}

freeze_formal_target() {
  [[ "${FORMAL_READONLY_EXPECTED_CONTAINER}" \
      =~ ^[A-Za-z0-9][A-Za-z0-9_.-]{0,127}$ \
    && "${FORMAL_READONLY_EXPECTED_DATABASE}" \
      =~ ^[A-Za-z][A-Za-z0-9_]{0,63}$ \
    && "${FORMAL_READONLY_EXPECTED_DOCKER_BIN}" == /* \
    && "${FORMAL_READONLY_EXPECTED_DOCKER_BIN_SHA256}" \
      =~ ^[0-9a-f]{64}$ ]] || return 1
  freeze_formal_config || return 1
  verify_frozen_formal_target
}

verify_frozen_formal_target() {
  verify_reviewed_gate_docker_bin || return 1
  verify_frozen_formal_config || return 1
  if ! FROZEN_CONFIG="${FROZEN_FORMAL_CONFIG}" \
  EXPECTED_CONTAINER="${FORMAL_READONLY_EXPECTED_CONTAINER}" \
  EXPECTED_DATABASE="${FORMAL_READONLY_EXPECTED_DATABASE}" \
  EXPECTED_PRINCIPAL="${FORMAL_READONLY_REQUIRED_PRINCIPAL}" \
  EXPECTED_DOCKER_REALPATH="${FORMAL_DOCKER_BIN_REALPATH}" \
  EXPECTED_DOCKER_SHA256="${FORMAL_DOCKER_BIN_SHA256}" python3 -I - <<'PY'
import hashlib
import os
import stat

values = {}
with open(os.environ["FROZEN_CONFIG"], encoding="utf-8") as handle:
    for line in handle:
        line = line.rstrip("\n")
        if not line or line.startswith("#"):
            continue
        key, value = line.split("=", 1)
        values[key] = value
principal = f'{values.get("username")}@{values.get("accountHost")}'
docker_realpath = os.path.realpath(values.get("dockerBin", ""))
if values.get("containerName") != os.environ["EXPECTED_CONTAINER"] \
        or values.get("database") != os.environ["EXPECTED_DATABASE"] \
        or principal != os.environ["EXPECTED_PRINCIPAL"] \
        or docker_realpath != os.environ["EXPECTED_DOCKER_REALPATH"]:
    raise SystemExit(1)
flags = os.O_RDONLY
if hasattr(os, "O_NOFOLLOW"):
    flags |= os.O_NOFOLLOW
descriptor = os.open(docker_realpath, flags)
try:
    info = os.fstat(descriptor)
    if not stat.S_ISREG(info.st_mode) or info.st_mode & 0o022 \
            or info.st_mode & 0o111 == 0:
        raise SystemExit(1)
    digest = hashlib.sha256()
    while True:
        block = os.read(descriptor, 1024 * 1024)
        if not block:
            break
        digest.update(block)
finally:
    os.close(descriptor)
raise SystemExit(0 if digest.hexdigest() == os.environ["EXPECTED_DOCKER_SHA256"] else 1)
PY
  then
    return 1
  fi
  verify_reviewed_gate_docker_bin
}

formal_readonly_principal_preflight() {
  local principal_name principal_lower
  [[ "${FORMAL_READONLY_REQUIRED_PRINCIPAL}" =~ ^([A-Za-z][A-Za-z0-9_]{2,31})@localhost$ ]] \
    || return 1
  principal_name="${BASH_REMATCH[1]}"
  principal_lower="$(printf '%s' "${principal_name}" | tr '[:upper:]' '[:lower:]')"
  case "${principal_lower}" in
    root|hermes_agent_ro) return 1 ;;
  esac
  return 0
}

verify_frozen_formal_helper() {
  local helper_mode helper_sha
  [[ -f "${FROZEN_FORMAL_HELPER}" && ! -L "${FROZEN_FORMAL_HELPER}" ]] \
    || return 1
  helper_mode="$(stat -f '%Lp' "${FROZEN_FORMAL_HELPER}" 2>/dev/null \
    || stat -c '%a' "${FROZEN_FORMAL_HELPER}")" || return 1
  [[ "${helper_mode}" == "500" ]] || return 1
  helper_sha="$(shasum -a 256 "${FROZEN_FORMAL_HELPER}" | awk '{print $1}')" \
    || return 1
  [[ "${helper_sha}" == "${FORMAL_READONLY_HELPER_SHA256}" ]]
}

freeze_formal_helper() {
  [[ ! -e "${FROZEN_FORMAL_HELPER}" && ! -L "${FROZEN_FORMAL_HELPER}" ]] \
    || return 1
  cp -- "${FORMAL_READONLY_FINGERPRINT_HELPER}" "${FROZEN_FORMAL_HELPER}" \
    || return 1
  chmod 500 "${FROZEN_FORMAL_HELPER}" || return 1
  verify_frozen_formal_helper || return 1
  FORMAL_HELPER_FROZEN="true"
}

run_formal_helper() {
  local audit_after_id="${1:-}" result helper_status postcheck_status
  [[ -z "${audit_after_id}" || "${audit_after_id}" =~ ^[0-9]+$ ]] \
    || return 1
  verify_frozen_formal_target || return 1
  verify_frozen_formal_helper || return 1
  verify_frozen_docker_endpoint || return 1
  verify_frozen_docker_daemon_id || return 1
  verify_frozen_formal_container_id || return 1
  if result="$(
  HELPER_PATH="${FROZEN_FORMAL_HELPER}" \
  HELPER_CONFIG="${FROZEN_FORMAL_CONFIG}" \
  HELPER_EXPECTED_PRINCIPAL="${FORMAL_READONLY_REQUIRED_PRINCIPAL}" \
  HELPER_SHA_EXPECTED="${FORMAL_READONLY_HELPER_SHA256}" \
  HELPER_PATH_ENV="${SAFE_HELPER_PATH}" \
  HELPER_HOME_ENV="${SAFE_HELPER_HOME}" \
  HELPER_LANG_ENV="${SAFE_HELPER_LANG}" \
  HELPER_AUDIT_AFTER_ID="${audit_after_id}" \
  HELPER_DOCKER_HOST="${FORMAL_DOCKER_HOST}" python3 -I - <<'PY'
import hashlib
import json
import os
import re
import subprocess

helper_path = os.environ["HELPER_PATH"]
with open(helper_path, "rb") as helper_file:
    helper_sha = hashlib.sha256(helper_file.read()).hexdigest()
if helper_sha != os.environ["HELPER_SHA_EXPECTED"]:
    raise SystemExit(1)

helper_environment = {
    "PATH": os.environ["HELPER_PATH_ENV"],
    "HOME": os.environ["HELPER_HOME_ENV"],
    "LANG": os.environ["HELPER_LANG_ENV"],
    "LC_ALL": "C",
    "DOCKER_HOST": os.environ["HELPER_DOCKER_HOST"],
    "FORMAL_READONLY_CONFIG_FILE": os.environ["HELPER_CONFIG"],
    "FORMAL_READONLY_REQUIRED_PRINCIPAL": os.environ["HELPER_EXPECTED_PRINCIPAL"],
}
audit_after_id = os.environ.get("HELPER_AUDIT_AFTER_ID", "")
if audit_after_id:
    if not re.fullmatch(r"[0-9]+", audit_after_id):
        raise SystemExit(1)
    helper_environment["FORMAL_READONLY_AUDIT_AFTER_ID"] = audit_after_id

completed = subprocess.run(
    [helper_path],
    env=helper_environment,
    capture_output=True,
    text=True,
    timeout=120,
    check=True,
)
with open(helper_path, "rb") as helper_file:
    if hashlib.sha256(helper_file.read()).hexdigest() != os.environ["HELPER_SHA_EXPECTED"]:
        raise SystemExit(1)
if completed.stderr.strip():
    raise SystemExit(1)
payload = json.loads(completed.stdout)
expected_keys = {
    "schemaVersion", "principalMode", "authenticatedPrincipal",
    "effectivePrincipal", "principalIsRoot", "sessionReadOnly",
    "requiredObjectsCovered", "missingRequiredObjects",
    "prohibitedPrivileges", "normalizedGrants", "flywayMaxVersion",
    "flywayFailedCount", "flywaySha256", "businessSha256",
    "grantsSha256", "auditBoundaryId", "auditMaxId",
    "auditAutoIncrement", "auditPrefixCount", "auditPrefixSha256",
    "auditDeltaCount", "auditDeltaAllowedCount",
    "auditDeltaUnexpectedCount", "auditDeltaMinId", "auditDeltaMaxId",
    "auditDeltaGapCount", "auditDeltaSha256", "auditAttribution"
}
if set(payload) != expected_keys:
    raise SystemExit(1)
if payload["schemaVersion"] != "MAIN_DIRECTORY_FORMAL_READONLY_V3":
    raise SystemExit(1)
if payload["principalMode"] != "SELECT_ONLY_VERIFIED":
    raise SystemExit(1)
expected_principal = os.environ["HELPER_EXPECTED_PRINCIPAL"]
expected_username = expected_principal.split("@", 1)[0]
authenticated_principal = payload["authenticatedPrincipal"]
if (
    not isinstance(authenticated_principal, str)
    or "@" not in authenticated_principal
    or authenticated_principal.split("@", 1)[0] != expected_username
):
    raise SystemExit(1)
if payload["effectivePrincipal"] != expected_principal:
    raise SystemExit(1)
if payload["principalIsRoot"] is not False:
    raise SystemExit(1)
if payload["sessionReadOnly"] is not True:
    raise SystemExit(1)
if payload["requiredObjectsCovered"] is not True:
    raise SystemExit(1)
if payload["missingRequiredObjects"] != [] or payload["prohibitedPrivileges"] != []:
    raise SystemExit(1)
required_tables = (
    "core_audit_logs", "core_projects", "core_users",
    "data_file_resources", "data_nas_directory_records",
    "data_project_storage_workspaces", "flyway_schema_history"
)
expected_grants = sorted(f"{table}:SELECT" for table in required_tables)
if payload["normalizedGrants"] != expected_grants:
    raise SystemExit(1)
grants_digest = hashlib.sha256((
    payload["effectivePrincipal"] + "\n"
    + "\n".join(expected_grants) + "\n"
).encode()).hexdigest()
if payload["grantsSha256"] != grants_digest:
    raise SystemExit(1)
if not re.fullmatch(r"[0-9]+", str(payload["flywayMaxVersion"])):
    raise SystemExit(1)
if payload["flywayFailedCount"] != 0:
    raise SystemExit(1)
for key in (
    "flywaySha256", "businessSha256", "grantsSha256",
    "auditPrefixSha256", "auditDeltaSha256",
):
    if not isinstance(payload[key], str) or not re.fullmatch(r"[0-9a-f]{64}", payload[key]):
        raise SystemExit(1)
integer_keys = (
    "auditBoundaryId", "auditMaxId", "auditAutoIncrement",
    "auditPrefixCount", "auditDeltaCount", "auditDeltaAllowedCount",
    "auditDeltaUnexpectedCount", "auditDeltaGapCount",
)
if any(not isinstance(payload[key], int) or payload[key] < 0 for key in integer_keys):
    raise SystemExit(1)
if payload["auditAutoIncrement"] <= payload["auditMaxId"]:
    raise SystemExit(1)
if payload["auditBoundaryId"] > payload["auditMaxId"]:
    raise SystemExit(1)
if audit_after_id:
    if payload["auditBoundaryId"] != int(audit_after_id):
        raise SystemExit(1)
elif payload["auditBoundaryId"] != payload["auditMaxId"]:
    raise SystemExit(1)
delta_count = payload["auditDeltaCount"]
allowed_count = payload["auditDeltaAllowedCount"]
unexpected_count = payload["auditDeltaUnexpectedCount"]
if delta_count > 1000 or allowed_count + unexpected_count != delta_count:
    raise SystemExit(1)
if delta_count == 0:
    if payload["auditDeltaMinId"] is not None \
            or payload["auditDeltaMaxId"] is not None \
            or payload["auditDeltaGapCount"] != 0 \
            or payload["auditAttribution"] != "NO_AUDIT_DELTA":
        raise SystemExit(1)
else:
    minimum = payload["auditDeltaMinId"]
    maximum = payload["auditDeltaMaxId"]
    if not isinstance(minimum, int) or not isinstance(maximum, int):
        raise SystemExit(1)
    if minimum <= payload["auditBoundaryId"] or maximum != payload["auditMaxId"]:
        raise SystemExit(1)
    if payload["auditDeltaGapCount"] != maximum - minimum + 1 - delta_count:
        raise SystemExit(1)
    expected_attribution = (
        "UNEXPECTED_AUDIT_DELTA" if unexpected_count
        else "ALLOWED_MOBILE_REFRESH_ONLY"
    )
    if payload["auditAttribution"] != expected_attribution:
        raise SystemExit(1)
print(json.dumps(payload, ensure_ascii=True, separators=(",", ":"), sort_keys=True))
PY
  )"; then
    helper_status=0
  else
    helper_status=$?
  fi
  # A fail-closed helper must not skip the identity checks proving that the
  # attempted observation stayed on the frozen helper, Docker endpoint,
  # daemon, formal container and read-only target for its entire lifetime.
  postcheck_status=0
  verify_frozen_formal_target || postcheck_status=1
  verify_frozen_formal_helper || postcheck_status=1
  verify_frozen_docker_endpoint || postcheck_status=1
  verify_frozen_docker_daemon_id || postcheck_status=1
  verify_frozen_formal_container_id || postcheck_status=1
  [[ "${postcheck_status}" -eq 0 ]] || return 1
  [[ "${helper_status}" -eq 0 ]] || return "${helper_status}"
  printf '%s' "${result}"
}

process_jar_fingerprint() {
  PID_TO_CHECK="$1" python3 -I - <<'PY'
import hashlib
import os
import shlex
import subprocess

pid = os.environ["PID_TO_CHECK"]
command = subprocess.check_output(
    ["ps", "-p", pid, "-o", "command="], text=True
).strip()
tokens = shlex.split(command)
jar = os.path.realpath(tokens[tokens.index("-jar") + 1])
digest = hashlib.sha256()
with open(jar, "rb") as handle:
    for block in iter(lambda: handle.read(1024 * 1024), b""):
        digest.update(block)
print(hashlib.sha256(jar.encode()).hexdigest() + "|" + digest.hexdigest())
PY
}

formal_fingerprint() {
  local audit_after_id="${1:-}" pid jar_fingerprint health helper_fingerprint
  local pid_after jar_fingerprint_after health_after
  pid="$(lsof -nP -tiTCP:8080 -sTCP:LISTEN 2>/dev/null | head -n 1 || true)"
  [[ -n "${pid}" ]] || return 1
  jar_fingerprint="$(process_jar_fingerprint "${pid}")" || return 1
  health="$(curl -fsS --max-time 2 \
    http://127.0.0.1:8080/actuator/health 2>/dev/null \
    | jq -r '.status // empty' 2>/dev/null || true)"
  helper_fingerprint="$(run_formal_helper "${audit_after_id}")" || return 1
  [[ "${jar_fingerprint}" =~ ^[0-9a-f]{64}\|[0-9a-f]{64}$ \
    && "${health}" == "UP" ]] || return 1
  pid_after="$(lsof -nP -tiTCP:8080 -sTCP:LISTEN 2>/dev/null \
    | head -n 1 || true)"
  [[ -n "${pid_after}" ]] || return 1
  jar_fingerprint_after="$(process_jar_fingerprint "${pid_after}")" \
    || return 1
  health_after="$(curl -fsS --max-time 2 \
    http://127.0.0.1:8080/actuator/health 2>/dev/null \
    | jq -r '.status // empty' 2>/dev/null || true)"
  [[ "${pid_after}" == "${pid}" \
    && "${jar_fingerprint_after}" == "${jar_fingerprint}" \
    && "${health_after}" == "${health}" ]] || return 1
  RUNTIME_PID="${pid}" RUNTIME_JAR="${jar_fingerprint}" \
  RUNTIME_HEALTH="${health}" DATABASE_FINGERPRINT="${helper_fingerprint}" \
    python3 -I - <<'PY'
import json
import os

jar_path_sha, jar_sha = os.environ["RUNTIME_JAR"].split("|", 1)
payload = {
    "pid": int(os.environ["RUNTIME_PID"]),
    "jarPathSha256": jar_path_sha,
    "jarSha256": jar_sha,
    "health": os.environ["RUNTIME_HEALTH"],
    "database": json.loads(os.environ["DATABASE_FINGERPRINT"]),
}
print(json.dumps(payload, ensure_ascii=True, separators=(",", ":"), sort_keys=True))
PY
}

formal_audit_max_id() {
  FORMAL_FINGERPRINT_JSON="$1" python3 -I - <<'PY'
import json
import os

payload = json.loads(os.environ["FORMAL_FINGERPRINT_JSON"])
value = payload["database"]["auditMaxId"]
if not isinstance(value, int) or value < 0:
    raise SystemExit(1)
print(value)
PY
}

validate_formal_transition() {
  FORMAL_BEFORE_JSON="$1" FORMAL_AFTER_JSON="$2" python3 -I - <<'PY'
import json
import os

before = json.loads(os.environ["FORMAL_BEFORE_JSON"])
after = json.loads(os.environ["FORMAL_AFTER_JSON"])
if set(before) != {"pid", "jarPathSha256", "jarSha256", "health", "database"}:
    raise SystemExit(1)
if set(after) != set(before):
    raise SystemExit(1)
for key in ("pid", "jarPathSha256", "jarSha256", "health"):
    if after[key] != before[key]:
        raise SystemExit(1)
before_db = before["database"]
after_db = after["database"]
immutable_database_keys = (
    "schemaVersion", "principalMode", "authenticatedPrincipal",
    "effectivePrincipal", "principalIsRoot", "sessionReadOnly",
    "requiredObjectsCovered", "missingRequiredObjects",
    "prohibitedPrivileges", "normalizedGrants", "flywayMaxVersion",
    "flywayFailedCount", "flywaySha256", "businessSha256", "grantsSha256",
)
for key in immutable_database_keys:
    if after_db.get(key) != before_db.get(key):
        raise SystemExit(1)
if before_db["auditBoundaryId"] != before_db["auditMaxId"]:
    raise SystemExit(1)
if before_db["auditDeltaCount"] != 0 \
        or before_db["auditDeltaAllowedCount"] != 0 \
        or before_db["auditDeltaUnexpectedCount"] != 0:
    raise SystemExit(1)
boundary = before_db["auditMaxId"]
if after_db["auditBoundaryId"] != boundary or after_db["auditMaxId"] < boundary:
    raise SystemExit(1)
if after_db["auditPrefixCount"] != before_db["auditPrefixCount"] \
        or after_db["auditPrefixSha256"] != before_db["auditPrefixSha256"]:
    raise SystemExit(1)
if after_db["auditAutoIncrement"] < before_db["auditAutoIncrement"]:
    raise SystemExit(1)
count = after_db["auditDeltaCount"]
allowed = after_db["auditDeltaAllowedCount"]
unexpected = after_db["auditDeltaUnexpectedCount"]
if count > 1000 or allowed != count or unexpected != 0:
    raise SystemExit(1)
if count == 0:
    if after_db["auditMaxId"] != boundary \
            or after_db["auditAutoIncrement"] \
                != before_db["auditAutoIncrement"] \
            or after_db["auditAttribution"] != "NO_AUDIT_DELTA":
        raise SystemExit(1)
else:
    if after_db["auditAttribution"] != "ALLOWED_MOBILE_REFRESH_ONLY":
        raise SystemExit(1)
    minimum = after_db["auditDeltaMinId"]
    maximum = after_db["auditDeltaMaxId"]
    if minimum != before_db["auditAutoIncrement"] \
            or maximum != after_db["auditMaxId"]:
        raise SystemExit(1)
    # Gaps frozen before the gate are tolerated. Every allocation created
    # inside the gate must be represented by one visible, allowed audit row.
    if after_db["auditDeltaGapCount"] != 0 \
            or maximum - minimum + 1 != count \
            or after_db["auditAutoIncrement"] != maximum + 1:
        raise SystemExit(1)
raise SystemExit(0)
PY
}

prepare_maven_source_snapshot() {
  local metadata source_root source_device source_inode source_token
  [[ "${GIT_HEAD}" =~ ^[0-9a-f]{40}$ \
    && -z "${MAVEN_SOURCE_ROOT}" \
    && -d "${RUNTIME_DIR}" \
    && ! -L "${RUNTIME_DIR}" ]] || return 1
  metadata="$(
    git -C "${ROOT_DIR}" archive --format=tar "${GIT_HEAD}" \
      backend \
      scripts/dev/check-main-directory-v82-isolated.sh \
      scripts/dev/main-directory-formal-readonly-fingerprint.sh \
      | MAVEN_RUNTIME_DIR="${RUNTIME_DIR}" python3 -I -c '
import io
import os
from pathlib import PurePosixPath
import secrets
import stat
import sys
import tarfile

runtime = os.environ["MAVEN_RUNTIME_DIR"]
if not os.path.isabs(runtime) or os.path.normpath(runtime) != runtime:
    raise SystemExit(1)
if not hasattr(os, "O_NOFOLLOW") or not hasattr(os, "O_DIRECTORY"):
    raise SystemExit(1)
flags = os.O_RDONLY | os.O_DIRECTORY | os.O_NOFOLLOW
if hasattr(os, "O_CLOEXEC"):
    flags |= os.O_CLOEXEC
runtime_fd = os.open(runtime, flags)
snapshot_fd = None
try:
    runtime_info = os.fstat(runtime_fd)
    if (
        not stat.S_ISDIR(runtime_info.st_mode)
        or runtime_info.st_uid != os.geteuid()
        or stat.S_IMODE(runtime_info.st_mode) & 0o077
    ):
        raise SystemExit(1)
    for _ in range(32):
        name = "workspace-" + secrets.token_hex(10)
        try:
            os.mkdir(name, 0o700, dir_fd=runtime_fd)
            break
        except FileExistsError:
            continue
    else:
        raise SystemExit(1)
    snapshot_fd = os.open(name, flags, dir_fd=runtime_fd)
    snapshot_info = os.fstat(snapshot_fd)
    payload = sys.stdin.buffer.read()
    with tarfile.open(fileobj=io.BytesIO(payload), mode="r:") as archive:
        members = archive.getmembers()
        if not members:
            raise SystemExit(1)
        for member in members:
            path = PurePosixPath(member.name)
            if (
                path.is_absolute()
                or any(part in ("", ".", "..") for part in path.parts)
                or member.issym() or member.islnk()
                or not (member.isdir() or member.isfile())
            ):
                raise SystemExit(1)
        os.fchdir(snapshot_fd)
        archive.extractall(path=".", members=members)
    print(
        f"{runtime}/{name}|{snapshot_info.st_dev}|"
        f"{snapshot_info.st_ino}"
    )
finally:
    if snapshot_fd is not None:
        os.close(snapshot_fd)
    os.close(runtime_fd)
'
  )" || return 1
  IFS='|' read -r source_root source_device source_inode <<<"${metadata}"
  source_token="${source_root#"${RUNTIME_DIR}/workspace-"}"
  [[ "${source_token}" != "${source_root}" \
    && "${source_token}" =~ ^[0-9a-f]{20}$ \
    && "${source_device}" =~ ^[0-9]+$ \
    && "${source_inode}" =~ ^[0-9]+$ ]] || return 1
  MAVEN_SOURCE_ROOT="${source_root}"
  MAVEN_SOURCE_ROOT_DEVICE="${source_device}"
  MAVEN_SOURCE_ROOT_INODE="${source_inode}"
  verify_maven_source_snapshot
}

verify_maven_source_snapshot() {
  local source_token snapshot_symlink
  source_token="${MAVEN_SOURCE_ROOT#"${RUNTIME_DIR}/workspace-"}"
  [[ "${source_token}" != "${MAVEN_SOURCE_ROOT}" \
    && "${source_token}" =~ ^[0-9a-f]{20}$ \
    && "${MAVEN_SOURCE_ROOT_DEVICE}" =~ ^[0-9]+$ \
    && "${MAVEN_SOURCE_ROOT_INODE}" =~ ^[0-9]+$ ]] || return 1
  MAVEN_SOURCE_TO_VERIFY="${MAVEN_SOURCE_ROOT}" \
  MAVEN_SOURCE_DEVICE="${MAVEN_SOURCE_ROOT_DEVICE}" \
  MAVEN_SOURCE_INODE="${MAVEN_SOURCE_ROOT_INODE}" \
    python3 -I - <<'PY' || return 1
import os
import stat

path = os.environ["MAVEN_SOURCE_TO_VERIFY"]
if not hasattr(os, "O_NOFOLLOW") or not hasattr(os, "O_DIRECTORY"):
    raise SystemExit(1)
flags = os.O_RDONLY | os.O_DIRECTORY | os.O_NOFOLLOW
if hasattr(os, "O_CLOEXEC"):
    flags |= os.O_CLOEXEC
descriptor = os.open(path, flags)
try:
    info = os.fstat(descriptor)
finally:
    os.close(descriptor)
expected = (
    int(os.environ["MAVEN_SOURCE_DEVICE"]),
    int(os.environ["MAVEN_SOURCE_INODE"]),
)
raise SystemExit(0 if (
    stat.S_ISDIR(info.st_mode)
    and info.st_uid == os.geteuid()
    and (info.st_dev, info.st_ino) == expected
) else 1)
PY
  snapshot_symlink="$(find "${MAVEN_SOURCE_ROOT}/backend" \
    -type l -print -quit)" || return 1
  [[ -z "${snapshot_symlink}" \
    && -f "${MAVEN_SOURCE_ROOT}/backend/pom.xml" \
    && ! -L "${MAVEN_SOURCE_ROOT}/backend/pom.xml" \
    && "$(sha256_file \
      "${MAVEN_SOURCE_ROOT}/scripts/dev/check-main-directory-v82-isolated.sh")" \
      == "${GATE_SCRIPT_SHA256}" \
    && "$(sha256_file \
      "${MAVEN_SOURCE_ROOT}/scripts/dev/main-directory-formal-readonly-fingerprint.sh")" \
      == "${FORMAL_READONLY_HELPER_SHA256}" \
    && "$(sha256_file \
      "${MAVEN_SOURCE_ROOT}/backend/delivery-app/src/test/java/com/zhuoyu/delivery/app/LegacyDirectoryProjectionV82MysqlIntegrationTest.java")" \
      == "${LEGACY_TEST_SOURCE_SHA256}" \
    && "$(sha256_file \
      "${MAVEN_SOURCE_ROOT}/backend/delivery-app/src/test/java/com/zhuoyu/delivery/app/MainDirectoryV82IsolatedScriptContractTest.java")" \
      == "${CONTRACT_TEST_SOURCE_SHA256}" \
    && "$(sha256_file \
      "${MAVEN_SOURCE_ROOT}/backend/delivery-app/src/main/resources/db/migration/V82__legacy_directory_projection.sql")" \
      == "${V82_MIGRATION_SHA256}" ]]
}

prepare_maven_writable_mounts() {
  local pom pom_list project_dir relative key host_target
  [[ -d "${MAVEN_SOURCE_ROOT}/backend" \
    && ! -L "${MAVEN_SOURCE_ROOT}/backend" ]] || return 1
  mkdir -m 700 -- "${MAVEN_REPOSITORY_DIR}" "${MAVEN_HOME_DIR}" \
    "${MAVEN_TARGET_ROOT}" "${MAVEN_EXCHANGE_DIR}" || return 1
  MAVEN_TARGET_MOUNTS=()
  pom_list="$(find "${MAVEN_SOURCE_ROOT}/backend" \
    -name pom.xml -type f -not -path '*/target/*' -print \
    | LC_ALL=C sort)" || return 1
  [[ -n "${pom_list}" ]] || return 1
  while IFS= read -r pom; do
    project_dir="$(dirname "${pom}")"
    relative="${project_dir#"${MAVEN_SOURCE_ROOT}/"}"
    [[ "${relative}" != "${project_dir}" && -n "${relative}" ]] || return 1
    [[ ! -e "${project_dir}/target" \
      && ! -L "${project_dir}/target" ]] || return 1
    mkdir -m 700 -- "${project_dir}/target" || return 1
    key="$(printf '%s' "${relative}" | shasum -a 256 | cut -c1-20)"
    host_target="${MAVEN_TARGET_ROOT}/${key}"
    mkdir -m 700 -- "${host_target}" || return 1
    MAVEN_TARGET_MOUNTS+=(
      --mount
      "type=bind,src=${host_target},dst=/workspace/${relative}/target"
    )
  done <<<"${pom_list}"
  [[ "${#MAVEN_TARGET_MOUNTS[@]}" -gt 0 ]]
}

capture_redacted_maven_log() {
  docker logs "${RECORDED_MAVEN_CONTAINER_ID}" 2>&1 \
    | ROOT_SECRET="${ROOT_PASSWORD}" \
      DB_SECRET="${DB_PASSWORD}" \
      DB_USER_SECRET="${DB_USER}" \
      FRESH_DB_SECRET="${FRESH_DB}" \
      UPGRADE_DB_SECRET="${UPGRADE_DB}" \
      python3 -I -c '
import os
import re
import sys

text = sys.stdin.read()
for secret, replacement in (
    (os.environ.get("ROOT_SECRET", ""), "<redacted-root-secret>"),
    (os.environ.get("DB_SECRET", ""), "<redacted-db-secret>"),
    (os.environ.get("DB_USER_SECRET", ""), "<redacted-db-user>"),
    (os.environ.get("FRESH_DB_SECRET", ""), "<redacted-fresh-db>"),
    (os.environ.get("UPGRADE_DB_SECRET", ""), "<redacted-upgrade-db>"),
):
    if secret:
        text = text.replace(secret, replacement)
text = re.sub(r"jdbc:mysql://[^\s\"\x27<>]+", "<redacted-jdbc>", text)
text = re.sub(
    r"(?i)(password|passwd|pwd)(\s*[=:]\s*)[^\s,;]+",
    lambda match: match.group(1) + match.group(2) + "<redacted>",
    text,
)
sys.stdout.write(text)
' | secure_capture_file "${MAVEN_LOG_FILE}" || return 1
  scan_redacted_maven_log
}

scan_redacted_maven_log() {
  MAVEN_LOG_TO_SCAN="${MAVEN_LOG_FILE}" \
  ROOT_SECRET="${ROOT_PASSWORD}" \
  DB_SECRET="${DB_PASSWORD}" \
  DB_USER_SECRET="${DB_USER}" \
  FRESH_DB_SECRET="${FRESH_DB}" \
  UPGRADE_DB_SECRET="${UPGRADE_DB}" python3 -I - <<'PY'
import os
import re
import stat

path = os.environ["MAVEN_LOG_TO_SCAN"]
flags = os.O_RDONLY | getattr(os, "O_CLOEXEC", 0) \
    | getattr(os, "O_NONBLOCK", 0)
if not hasattr(os, "O_NOFOLLOW"):
    raise SystemExit(1)
flags |= os.O_NOFOLLOW
try:
    descriptor = os.open(path, flags)
except OSError:
    raise SystemExit(1) from None
try:
    before = os.fstat(descriptor)
    if not stat.S_ISREG(before.st_mode) or before.st_uid != os.getuid() \
            or stat.S_IMODE(before.st_mode) != 0o600 \
            or before.st_size > 128 * 1024 * 1024:
        raise SystemExit(1)
    if os.environ.get("SECURE_EVIDENCE_TEST_REPLACE_PATH") == path:
        replacement = path + ".replacement"
        replacement_fd = os.open(
            replacement,
            os.O_WRONLY | os.O_CREAT | os.O_EXCL | getattr(os, "O_NOFOLLOW", 0),
            0o600,
        )
        try:
            os.write(replacement_fd, b"safe replacement\n")
            os.fsync(replacement_fd)
        finally:
            os.close(replacement_fd)
        os.replace(replacement, path)
    content = os.read(descriptor, before.st_size + 1)
    after = os.fstat(descriptor)
finally:
    os.close(descriptor)
try:
    current = os.stat(path, follow_symlinks=False)
except OSError:
    raise SystemExit(1) from None
identity = lambda info: (
    info.st_dev, info.st_ino, info.st_size,
    info.st_mtime_ns, info.st_ctime_ns,
)
if len(content) != before.st_size \
        or identity(before) != identity(after) \
        or (current.st_dev, current.st_ino) != (before.st_dev, before.st_ino):
    raise SystemExit(1)
try:
    text = content.decode("utf-8", errors="strict")
except UnicodeDecodeError:
    raise SystemExit(1) from None
for key in (
    "ROOT_SECRET", "DB_SECRET", "DB_USER_SECRET",
    "FRESH_DB_SECRET", "UPGRADE_DB_SECRET",
):
    value = os.environ.get(key, "")
    if value and value in text:
        raise SystemExit(1)
if re.search(r"jdbc:mysql://|(?i:(?:password|passwd|pwd)\s*[=:]\s*(?!<redacted>))", text):
    raise SystemExit(1)
PY
}

parse_surefire_evidence() {
  local result failures errors
  result="$(SUREFIRE_ROOT="${MAVEN_TARGET_ROOT}" python3 -I - <<'PY'
import os
import stat
import xml.etree.ElementTree as ET

def read_report_once(path):
    flags = os.O_RDONLY | getattr(os, "O_CLOEXEC", 0) \
        | getattr(os, "O_NONBLOCK", 0)
    if not hasattr(os, "O_NOFOLLOW"):
        raise SystemExit(1)
    flags |= os.O_NOFOLLOW
    try:
        descriptor = os.open(path, flags)
    except OSError:
        raise SystemExit(1) from None
    try:
        before = os.fstat(descriptor)
        if not stat.S_ISREG(before.st_mode) or before.st_uid != os.getuid() \
                or stat.S_IMODE(before.st_mode) & 0o022 \
                or before.st_size <= 0 or before.st_size > 32 * 1024 * 1024:
            raise SystemExit(1)
        if os.environ.get("SECURE_EVIDENCE_TEST_REPLACE_PATH") == path:
            replacement = path + ".replacement"
            replacement_fd = os.open(
                replacement,
                os.O_WRONLY | os.O_CREAT | os.O_EXCL
                | getattr(os, "O_NOFOLLOW", 0),
                0o600,
            )
            try:
                os.write(replacement_fd, b"<testsuite/>\n")
                os.fsync(replacement_fd)
            finally:
                os.close(replacement_fd)
            os.replace(replacement, path)
        content = os.read(descriptor, before.st_size + 1)
        after = os.fstat(descriptor)
    finally:
        os.close(descriptor)
    try:
        current = os.stat(path, follow_symlinks=False)
    except OSError:
        raise SystemExit(1) from None
    identity = lambda info: (
        info.st_dev, info.st_ino, info.st_size,
        info.st_mtime_ns, info.st_ctime_ns,
    )
    if len(content) != before.st_size \
            or identity(before) != identity(after) \
            or (current.st_dev, current.st_ino) != (before.st_dev, before.st_ino):
        raise SystemExit(1)
    return content

root = os.environ["SUREFIRE_ROOT"]
wanted = {
    "com.zhuoyu.delivery.app.LegacyDirectoryProjectionV82MysqlIntegrationTest": {
        "tests": 0, "skipped": 0,
    },
    "com.zhuoyu.delivery.app.MainDirectoryV82IsolatedScriptContractTest": {
        "tests": 0, "skipped": 0,
    },
}
failures = 0
errors = 0
reports = 0
for directory, _, names in os.walk(root, followlinks=False):
    for name in names:
        if not name.startswith("TEST-") or not name.endswith(".xml"):
            continue
        path = os.path.join(directory, name)
        try:
            suite = ET.fromstring(read_report_once(path))
        except ET.ParseError:
            raise SystemExit(1) from None
        reports += 1
        failures += int(suite.attrib.get("failures", "0"))
        errors += int(suite.attrib.get("errors", "0"))
        suite_name = suite.attrib.get("name", "")
        if suite_name in wanted:
            wanted[suite_name]["tests"] += int(suite.attrib.get("tests", "0"))
            wanted[suite_name]["skipped"] += int(suite.attrib.get("skipped", "0"))
if reports <= 0 or failures != 0 or errors != 0 or any(
    value["tests"] <= 0 or value["tests"] - value["skipped"] <= 0
    for value in wanted.values()
):
    raise SystemExit(1)
legacy = wanted[
    "com.zhuoyu.delivery.app.LegacyDirectoryProjectionV82MysqlIntegrationTest"
]
contract = wanted[
    "com.zhuoyu.delivery.app.MainDirectoryV82IsolatedScriptContractTest"
]
print("|".join((
    str(legacy["tests"] - legacy["skipped"]),
    str(contract["tests"] - contract["skipped"]),
    str(failures), str(errors),
)))
PY
  )" || return 1
  IFS='|' read -r LEGACY_TESTS_EXECUTED CONTRACT_TESTS_EXECUTED \
    failures errors <<<"${result}"
  [[ "${LEGACY_TESTS_EXECUTED}" =~ ^[1-9][0-9]*$ \
    && "${CONTRACT_TESTS_EXECUTED}" =~ ^[1-9][0-9]*$ \
    && "${failures}" == "0" && "${errors}" == "0" ]]
}

parse_query_metrics_evidence() {
  local result
  result="$(METRICS_TO_PARSE="${METRICS_FILE}" \
    METRICS_FILE_COUNT="${FILE_COUNT}" python3 -I - <<'PY'
import json
import math
import os
import stat

path = os.environ["METRICS_TO_PARSE"]
flags = os.O_RDONLY | getattr(os, "O_CLOEXEC", 0) \
    | getattr(os, "O_NONBLOCK", 0)
if not hasattr(os, "O_NOFOLLOW"):
    raise SystemExit(1)
flags |= os.O_NOFOLLOW
try:
    descriptor = os.open(path, flags)
except OSError:
    raise SystemExit(1) from None
try:
    before = os.fstat(descriptor)
    if not stat.S_ISREG(before.st_mode) or before.st_uid != os.getuid() \
            or stat.S_IMODE(before.st_mode) & 0o022 \
            or before.st_size <= 0 or before.st_size > 1024 * 1024:
        raise SystemExit(1)
    if os.environ.get("SECURE_EVIDENCE_TEST_REPLACE_PATH") == path:
        replacement = path + ".replacement"
        replacement_fd = os.open(
            replacement,
            os.O_WRONLY | os.O_CREAT | os.O_EXCL | getattr(os, "O_NOFOLLOW", 0),
            0o600,
        )
        try:
            os.write(replacement_fd, b'{"rootP95Ms":0}')
            os.fsync(replacement_fd)
        finally:
            os.close(replacement_fd)
        os.replace(replacement, path)
    content = os.read(descriptor, before.st_size + 1)
    after = os.fstat(descriptor)
finally:
    os.close(descriptor)
try:
    current = os.stat(path, follow_symlinks=False)
except OSError:
    raise SystemExit(1) from None
identity = lambda info: (
    info.st_dev, info.st_ino, info.st_size,
    info.st_mtime_ns, info.st_ctime_ns,
)
if len(content) != before.st_size \
        or identity(before) != identity(after) \
        or (current.st_dev, current.st_ino) != (before.st_dev, before.st_ino):
    raise SystemExit(1)
try:
    metrics = json.loads(content)
except (UnicodeDecodeError, json.JSONDecodeError):
    raise SystemExit(1) from None
if not isinstance(metrics, dict):
    raise SystemExit(1)

def finite_number(name):
    value = metrics.get(name)
    if isinstance(value, bool) or not isinstance(value, (int, float)) \
            or not math.isfinite(value) or value < 0:
        raise SystemExit(1)
    return value

root = finite_number("rootP95Ms")
depth = finite_number("depthP95Ms")
tail = finite_number("tailP95Ms")
samples = metrics.get("samplesPerQuery")
if isinstance(samples, bool) or not isinstance(samples, int) or samples < 10:
    raise SystemExit(1)
if os.environ["METRICS_FILE_COUNT"] == "100000" \
        and any(value > 1000 for value in (root, depth, tail)):
    raise SystemExit(1)
print("|".join((
    json.dumps(root, separators=(",", ":")),
    json.dumps(depth, separators=(",", ":")),
    json.dumps(tail, separators=(",", ":")),
    str(samples),
)))
PY
  )" || return 1
  IFS='|' read -r ROOT_P95_MS DEPTH_P95_MS TAIL_P95_MS \
    LATENCY_SAMPLES <<<"${result}"
  [[ "${ROOT_P95_MS}" =~ ^(0|[1-9][0-9]*)([.][0-9]+)?([eE][+-]?[0-9]+)?$ \
    && "${DEPTH_P95_MS}" =~ ^(0|[1-9][0-9]*)([.][0-9]+)?([eE][+-]?[0-9]+)?$ \
    && "${TAIL_P95_MS}" =~ ^(0|[1-9][0-9]*)([.][0-9]+)?([eE][+-]?[0-9]+)?$ \
    && "${LATENCY_SAMPLES}" =~ ^[1-9][0-9]*$ ]]
}

prepare_evidence() {
  [[ "${EVIDENCE_DIR}" == /* && ! -L "${EVIDENCE_DIR}" ]] \
    || die "MAIN_DIRECTORY_V82_EVIDENCE_DIR 必须是非符号链接绝对路径"
  if [[ ! -e "${EVIDENCE_DIR}" ]]; then
    mkdir -p -m 700 -- "${EVIDENCE_DIR}"
  fi
  EVIDENCE_TO_CHECK="${EVIDENCE_DIR}" python3 -I - <<'PY'
import os
import stat

info = os.lstat(os.environ["EVIDENCE_TO_CHECK"])
raise SystemExit(
    0 if stat.S_ISDIR(info.st_mode)
    and info.st_uid == os.getuid()
    and info.st_mode & 0o077 == 0
    else 1
)
PY
}

prepare_summary_file() {
  [[ ! -e "${SUMMARY_FILE}" && ! -L "${SUMMARY_FILE}" \
    && ! -e "${SUMMARY_TEMP_FILE}" && ! -L "${SUMMARY_TEMP_FILE}" ]]
}

publish_summary_atomically() {
  SUMMARY_SOURCE="${SUMMARY_TEMP_FILE}" \
  SUMMARY_TARGET="${SUMMARY_FILE}" python3 -I - <<'PY'
import json
import os
import stat

source = os.environ["SUMMARY_SOURCE"]
target = os.environ["SUMMARY_TARGET"]
flags = os.O_RDONLY
if hasattr(os, "O_NOFOLLOW"):
    flags |= os.O_NOFOLLOW
descriptor = os.open(source, flags)
with os.fdopen(descriptor, encoding="utf-8") as handle:
    info = os.fstat(handle.fileno())
    if (
        not stat.S_ISREG(info.st_mode)
        or info.st_uid != os.getuid()
        or stat.S_IMODE(info.st_mode) != 0o600
    ):
        raise SystemExit(1)
    payload = json.load(handle)
    os.fsync(handle.fileno())
if not isinstance(payload, dict):
    raise SystemExit(1)
if os.path.lexists(target):
    raise SystemExit(1)
os.link(source, target, follow_symlinks=False)
published = os.lstat(target)
if (
    not stat.S_ISREG(published.st_mode)
    or published.st_uid != os.getuid()
    or stat.S_IMODE(published.st_mode) != 0o600
    or (published.st_dev, published.st_ino) != (info.st_dev, info.st_ino)
):
    os.unlink(target)
    raise SystemExit(1)
directory_fd = os.open(os.path.dirname(target), os.O_RDONLY)
try:
    os.fsync(directory_fd)
finally:
    os.close(directory_fd)
current_source = os.lstat(source)
if (current_source.st_dev, current_source.st_ino) != (info.st_dev, info.st_ino):
    os.unlink(target)
    raise SystemExit(1)
os.unlink(source)
directory_fd = os.open(os.path.dirname(target), os.O_RDONLY)
try:
    os.fsync(directory_fd)
finally:
    os.close(directory_fd)
PY
}

write_summary() {
  local exit_code="$1"
  local before_json="null" after_json="null"
  local config_container="NOT_MEASURED" config_database="NOT_MEASURED"
  local config_principal="NOT_MEASURED"
  local stage="FAILED" summary_status="FAIL"
  if [[ -n "${FORMAL_BEFORE}" ]]; then
    before_json="$(printf '%s' "${FORMAL_BEFORE}" | jq -ce '.')" || return 1
  fi
  if [[ -n "${FORMAL_AFTER}" ]]; then
    after_json="$(printf '%s' "${FORMAL_AFTER}" | jq -ce '.')" || return 1
  fi
  if [[ -n "${FORMAL_READONLY_CONFIG_TARGET}" ]]; then
    IFS='|' read -r config_container config_database config_principal \
      <<<"${FORMAL_READONLY_CONFIG_TARGET}"
  fi
  if [[ "${exit_code}" -eq 0 && "${FILE_COUNT}" == "100000" ]]; then
    stage="DB_SCALE_PASS"
  elif [[ "${exit_code}" -eq 0 && "${FILE_COUNT}" == "5001" ]]; then
    stage="PRECHECK_ONLY"
  fi
  if [[ "${exit_code}" -eq 0 ]]; then
    if [[ "${after_json}" != "null" \
      && "$(printf '%s' "${after_json}" \
        | jq -r '.database.auditAttribution')" \
        == "ALLOWED_MOBILE_REFRESH_ONLY" ]]; then
      summary_status="PASS_WITH_ALLOWED_AUDIT_APPEND"
    else
      summary_status="PASS"
    fi
  fi
  prepare_summary_file || return 1
  jq -n \
    --arg runId "${RUN_ID}" \
    --arg status "${summary_status}" \
    --arg stage "${stage}" \
    --argjson fileCount "${FILE_COUNT:-0}" \
    --argjson releaseEligible false \
    --arg formalHelperSha256 "${FORMAL_READONLY_HELPER_SHA256}" \
    --arg formalConfigSha256 "${FORMAL_READONLY_CONFIG_SHA256:-NOT_MEASURED}" \
    --arg formalConfigContainer "${config_container}" \
    --arg formalConfigDatabase "${config_database}" \
    --arg formalConfigPrincipal "${config_principal}" \
    --arg formalRequiredPrincipal "${FORMAL_READONLY_REQUIRED_PRINCIPAL}" \
    --arg formalExpectedContainer "${FORMAL_READONLY_EXPECTED_CONTAINER}" \
    --arg formalExpectedDatabase "${FORMAL_READONLY_EXPECTED_DATABASE}" \
    --arg formalExpectedDockerBin "${FORMAL_READONLY_EXPECTED_DOCKER_BIN}" \
    --arg formalExpectedDockerSha "${FORMAL_READONLY_EXPECTED_DOCKER_BIN_SHA256}" \
    --arg formalExpectedDockerHost "${FORMAL_READONLY_EXPECTED_DOCKER_HOST}" \
    --arg dockerBinRealpath "${FORMAL_DOCKER_BIN_REALPATH:-NOT_MEASURED}" \
    --arg dockerBinSha256 "${FORMAL_DOCKER_BIN_SHA256:-NOT_MEASURED}" \
    --arg dockerBinFingerprint "${FORMAL_DOCKER_BIN_FINGERPRINT:-NOT_MEASURED}" \
    --arg dockerHost "${FORMAL_DOCKER_HOST:-NOT_MEASURED}" \
    --arg dockerSocketFingerprint "${FORMAL_DOCKER_SOCKET_FINGERPRINT:-NOT_MEASURED}" \
    --arg dockerDaemonId "${FORMAL_DOCKER_DAEMON_ID:-NOT_MEASURED}" \
    --arg formalContainerId "${FORMAL_CONTAINER_ID:-NOT_MEASURED}" \
    --arg gitHead "${GIT_HEAD:-NOT_MEASURED}" \
    --arg backendSourceSha256 "${BACKEND_SOURCE_SHA256:-NOT_MEASURED}" \
    --arg gateScriptSha256 "${GATE_SCRIPT_SHA256:-NOT_MEASURED}" \
    --arg legacyTestSourceSha256 "${LEGACY_TEST_SOURCE_SHA256:-NOT_MEASURED}" \
    --arg contractTestSourceSha256 "${CONTRACT_TEST_SOURCE_SHA256:-NOT_MEASURED}" \
    --arg v82MigrationSha256 "${V82_MIGRATION_SHA256:-NOT_MEASURED}" \
    --arg mysqlImageRef "${MYSQL_IMAGE}" \
    --arg mysqlImageId "${MYSQL_IMAGE_ID:-NOT_MEASURED}" \
    --arg mysqlImageRepoDigest "${MYSQL_IMAGE_REPO_DIGEST:-NOT_MEASURED}" \
    --arg mavenImageRef "${MAVEN_IMAGE}" \
    --arg mavenImageId "${MAVEN_IMAGE_ID:-NOT_MEASURED}" \
    --arg mavenImageRepoDigest "${MAVEN_IMAGE_REPO_DIGEST:-NOT_MEASURED}" \
    --argjson formalBefore "${before_json}" \
    --argjson formalAfter "${after_json}" \
    --argjson passCount "${PASS}" \
    --argjson failCount "${FAIL}" \
    --argjson rootP95Ms "${ROOT_P95_MS}" \
    --argjson depthP95Ms "${DEPTH_P95_MS}" \
    --argjson tailP95Ms "${TAIL_P95_MS}" \
    --argjson latencySamples "${LATENCY_SAMPLES}" \
    --argjson legacyTestsExecuted "${LEGACY_TESTS_EXECUTED}" \
    --argjson contractTestsExecuted "${CONTRACT_TESTS_EXECUTED}" \
    '{
      runId: $runId,
      status: $status,
      stage: $stage,
      fileCount: $fileCount,
      releaseEligible: $releaseEligible,
      httpE2e: false,
      httpE2eRequiredBeforeRelease: true,
      migrations: {fresh: "V1->V82", upgrade: "V81->V82"},
      formalHelperSha256: $formalHelperSha256,
      formalConfigSha256: $formalConfigSha256,
      formalConfigTarget: {
        containerName: $formalConfigContainer,
        database: $formalConfigDatabase,
        principal: $formalConfigPrincipal,
        dockerBinRealpath: $dockerBinRealpath,
        dockerBinSha256: $dockerBinSha256,
        dockerBinFingerprint: $dockerBinFingerprint
      },
      formalRequiredPrincipal: $formalRequiredPrincipal,
      formalExpectedTarget: {
        containerName: $formalExpectedContainer,
        database: $formalExpectedDatabase,
        dockerBinRealpath: $formalExpectedDockerBin,
        dockerBinSha256: $formalExpectedDockerSha,
        dockerHost: $formalExpectedDockerHost
      },
      formalDockerEndpoint: {
        host: $dockerHost,
        socketFingerprint: $dockerSocketFingerprint,
        daemonId: $dockerDaemonId,
        containerId: $formalContainerId
      },
      sourceIdentity: {
        gitHead: $gitHead,
        backendSourceSha256: $backendSourceSha256,
        gateScriptSha256: $gateScriptSha256,
        legacyTestSourceSha256: $legacyTestSourceSha256,
        contractTestSourceSha256: $contractTestSourceSha256,
        v82MigrationSha256: $v82MigrationSha256
      },
      images: {
        mysql: {
          reference: $mysqlImageRef,
          imageId: $mysqlImageId,
          repoDigest: $mysqlImageRepoDigest
        },
        maven: {
          reference: $mavenImageRef,
          imageId: $mavenImageId,
          repoDigest: $mavenImageRepoDigest
        }
      },
      formalBefore: $formalBefore,
      formalAfter: $formalAfter,
      formalAuditDelta: (if $formalAfter == null then null else {
        boundaryId: $formalAfter.database.auditBoundaryId,
        beforeMaxId: $formalBefore.database.auditMaxId,
        afterMaxId: $formalAfter.database.auditMaxId,
        beforeAutoIncrement: $formalBefore.database.auditAutoIncrement,
        afterAutoIncrement: $formalAfter.database.auditAutoIncrement,
        count: $formalAfter.database.auditDeltaCount,
        allowedCount: $formalAfter.database.auditDeltaAllowedCount,
        unexpectedCount: $formalAfter.database.auditDeltaUnexpectedCount,
        minId: $formalAfter.database.auditDeltaMinId,
        maxId: $formalAfter.database.auditDeltaMaxId,
        gapCount: $formalAfter.database.auditDeltaGapCount,
        digestSha256: $formalAfter.database.auditDeltaSha256,
        attribution: $formalAfter.database.auditAttribution
      } end),
      tests: {
        pass: $passCount,
        fail: $failCount,
        testsExecuted: {
          legacyProjection: $legacyTestsExecuted,
          gateContract: $contractTestsExecuted
        }
      },
      queryLatency: {
        rootP95Ms: $rootP95Ms,
        depthP95Ms: $depthP95Ms,
        tailP95Ms: $tailP95Ms,
        samplesPerQuery: $latencySamples
      },
      diagnostics: {
        containerState: "container-diagnostics.json",
        mysqlTail: "mysql-tail.log",
        mavenLog: "maven-redacted.log",
        containerDiagnosticsRetainedOnFailureOnly: true,
        mavenLogAlwaysRetained: true
      },
      limitations: [
        "This database gate does not start port 18184.",
        "The four unified-file HTTP API E2E checks require a separate release gate.",
        "Formal business rows and the frozen audit prefix are fully normalized and hashed.",
        "Allowed audit appends are attributed separately and do not assert that the online service emitted no audit records."
      ]
    }' | secure_capture_file "${SUMMARY_TEMP_FILE}" || return 1
  publish_summary_atomically
}

mysql_root() {
  [[ "${RECORDED_CONTAINER_ID}" =~ ^[0-9a-f]{64}$ ]] || return 1
  docker exec -e MYSQL_PWD="${ROOT_PASSWORD}" "${RECORDED_CONTAINER_ID}" \
    mysql --default-character-set=utf8mb4 -uroot -N -B -e "$1"
}

formal_transition_fixture() {
  FORMAL_FIXTURE_SCENARIO="$1" python3 -I - <<'PY'
import copy
import json
import os

hexes = {letter: letter * 64 for letter in "abcdef"}
database = {
    "schemaVersion": "MAIN_DIRECTORY_FORMAL_READONLY_V3",
    "principalMode": "SELECT_ONLY_VERIFIED",
    "authenticatedPrincipal": "directory_gate_ro@localhost",
    "effectivePrincipal": "directory_gate_ro@localhost",
    "principalIsRoot": False,
    "sessionReadOnly": True,
    "requiredObjectsCovered": True,
    "missingRequiredObjects": [],
    "prohibitedPrivileges": [],
    "normalizedGrants": ["fixture:SELECT"],
    "flywayMaxVersion": "81",
    "flywayFailedCount": 0,
    "flywaySha256": hexes["a"],
    "businessSha256": hexes["b"],
    "grantsSha256": hexes["c"],
    "auditBoundaryId": 100,
    "auditMaxId": 100,
    "auditAutoIncrement": 105,
    "auditPrefixCount": 100,
    "auditPrefixSha256": hexes["d"],
    "auditDeltaCount": 0,
    "auditDeltaAllowedCount": 0,
    "auditDeltaUnexpectedCount": 0,
    "auditDeltaMinId": None,
    "auditDeltaMaxId": None,
    "auditDeltaGapCount": 0,
    "auditDeltaSha256": hexes["e"],
    "auditAttribution": "NO_AUDIT_DELTA",
}
payload = {
    "pid": 123,
    "jarPathSha256": hexes["e"],
    "jarSha256": hexes["f"],
    "health": "UP",
    "database": database,
}
scenario = os.environ["FORMAL_FIXTURE_SCENARIO"]
if scenario not in ("BEFORE", "ZERO", "ZERO_AUTO_INCREMENT_JUMP"):
    payload = copy.deepcopy(payload)
    after = payload["database"]
    after.update({
        "auditBoundaryId": 100,
        "auditMaxId": 106,
        "auditAutoIncrement": 107,
        "auditDeltaCount": 2,
        "auditDeltaAllowedCount": 2,
        "auditDeltaUnexpectedCount": 0,
        "auditDeltaMinId": 105,
        "auditDeltaMaxId": 106,
        "auditDeltaGapCount": 0,
        "auditDeltaSha256": "0" * 64,
        "auditAttribution": "ALLOWED_MOBILE_REFRESH_ONLY",
    })
if scenario == "UNKNOWN_ACTION":
    payload["database"].update({
        "auditDeltaAllowedCount": 1,
        "auditDeltaUnexpectedCount": 1,
        "auditAttribution": "UNEXPECTED_AUDIT_DELTA",
    })
elif scenario == "PREFIX_CHANGED":
    payload["database"]["auditPrefixSha256"] = "1" * 64
elif scenario == "BUSINESS_CHANGED":
    payload["database"]["businessSha256"] = "2" * 64
elif scenario == "OVER_LIMIT":
    payload["database"].update({
        "auditMaxId": 1105,
        "auditAutoIncrement": 1106,
        "auditDeltaCount": 1001,
        "auditDeltaAllowedCount": 1001,
        "auditDeltaMinId": 105,
        "auditDeltaMaxId": 1105,
    })
elif scenario == "LEADING_GAP":
    payload["database"].update({
        "auditMaxId": 107,
        "auditAutoIncrement": 108,
        "auditDeltaMinId": 106,
        "auditDeltaMaxId": 107,
    })
elif scenario == "INTERNAL_GAP":
    payload["database"].update({
        "auditMaxId": 107,
        "auditAutoIncrement": 108,
        "auditDeltaMinId": 105,
        "auditDeltaMaxId": 107,
        "auditDeltaGapCount": 1,
    })
elif scenario == "TRAILING_GAP":
    payload["database"]["auditAutoIncrement"] = 108
elif scenario == "ZERO_AUTO_INCREMENT_JUMP":
    payload["database"]["auditAutoIncrement"] = 106
elif scenario == "MALFORMED":
    payload["database"]["auditDeltaCount"] = "2"
print(json.dumps(payload, separators=(",", ":"), sort_keys=True))
PY
}

cleanup() {
  local exit_code="${1:-$?}"
  local runtime_removal_safe=true
  local maven_name_state="ABSENT" maven_id_state="ABSENT"
  local mysql_name_state="ABSENT" mysql_id_state="ABSENT"
  trap - EXIT INT TERM
  set +e
  set +x
  # A failed daemon query is UNKNOWN, never ABSENT. Exact cidfile IDs, names,
  # private state and labels must all agree before either resource is removed.
  if [[ -d "${RUNTIME_DIR}" ]] && ! recover_recorded_container_ids; then
    fail "无法从私有 state/cidfile 恢复本轮容器 ID"
    runtime_removal_safe=false
    exit_code=1
  fi

  maven_name_state="$(container_state_for "${MAVEN_CONTAINER}")"
  if [[ -n "${RECORDED_MAVEN_CONTAINER_ID}" ]]; then
    maven_id_state="$(container_state_for "${RECORDED_MAVEN_CONTAINER_ID}")"
  fi
  if [[ "${maven_name_state}" == "UNKNOWN" \
    || "${maven_id_state}" == "UNKNOWN" ]]; then
    fail "Docker 守护进程无法确认 Maven 容器状态，保留现场"
    runtime_removal_safe=false
    exit_code=1
  elif [[ "${maven_name_state}" == "EXISTS" \
    || "${maven_id_state}" == "EXISTS" ]]; then
    if state_matches_run && owned_maven_container; then
      docker rm -f -- "${RECORDED_MAVEN_CONTAINER_ID}" >/dev/null 2>&1 \
        || { fail "无法清理本轮 Maven 容器"; exit_code=1; }
    else
      fail "拒绝清理未知或所有权不匹配的 Maven 容器 ${MAVEN_CONTAINER}"
      runtime_removal_safe=false
      exit_code=1
    fi
  fi
  maven_name_state="$(container_state_for "${MAVEN_CONTAINER}")"
  if [[ -n "${RECORDED_MAVEN_CONTAINER_ID}" ]]; then
    maven_id_state="$(container_state_for "${RECORDED_MAVEN_CONTAINER_ID}")"
  fi
  if [[ "${maven_name_state}" != "ABSENT" \
    || "${maven_id_state}" != "ABSENT" ]]; then
    fail "Maven 容器名称或精确 ID 未确认为 ABSENT，保留现场"
    runtime_removal_safe=false
    exit_code=1
  fi

  mysql_name_state="$(container_state_for "${CONTAINER}")"
  if [[ -n "${RECORDED_CONTAINER_ID}" ]]; then
    mysql_id_state="$(container_state_for "${RECORDED_CONTAINER_ID}")"
  fi
  if [[ "${mysql_name_state}" == "UNKNOWN" \
    || "${mysql_id_state}" == "UNKNOWN" ]]; then
    fail "Docker 守护进程无法确认 MySQL 容器状态，保留现场"
    runtime_removal_safe=false
    exit_code=1
  elif [[ "${mysql_name_state}" == "EXISTS" \
    || "${mysql_id_state}" == "EXISTS" ]]; then
    if state_matches_run && owned_container; then
      if [[ "${exit_code}" -ne 0 ]]; then
        capture_container_diagnostics \
          || { fail "无法保存隔离 MySQL 失败诊断"; exit_code=1; }
      fi
      docker rm -f -- "${RECORDED_CONTAINER_ID}" >/dev/null 2>&1 \
        || { fail "无法清理本轮 MySQL 容器"; exit_code=1; }
    else
      fail "拒绝清理未知或所有权不匹配的容器 ${CONTAINER}"
      runtime_removal_safe=false
      exit_code=1
    fi
  fi
  mysql_name_state="$(container_state_for "${CONTAINER}")"
  if [[ -n "${RECORDED_CONTAINER_ID}" ]]; then
    mysql_id_state="$(container_state_for "${RECORDED_CONTAINER_ID}")"
  fi
  if [[ "${mysql_name_state}" != "ABSENT" \
    || "${mysql_id_state}" != "ABSENT" ]]; then
    fail "MySQL 容器名称或精确 ID 未确认为 ABSENT，保留现场"
    runtime_removal_safe=false
    exit_code=1
  fi
  if [[ -n "${GIT_HEAD}" ]] && ! verify_frozen_source_identity; then
    fail "验收源码或 Git HEAD 在运行期间发生漂移"
    exit_code=1
  fi
  if [[ -n "${MAVEN_SOURCE_ROOT}" ]] \
    && ! verify_maven_source_snapshot; then
    fail "本轮 Maven 源码快照路径或关键内容发生漂移"
    runtime_removal_safe=false
    exit_code=1
  fi
  if [[ -n "${MYSQL_IMAGE_ID}" ]] && ! verify_frozen_image_identities; then
    fail "MySQL 或 Maven 本机镜像标签在运行期间发生漂移"
    exit_code=1
  fi
  if [[ -n "${FORMAL_BEFORE}" ]]; then
    if ! verify_frozen_formal_helper || ! verify_frozen_formal_target; then
      fail "正式只读目标或 Docker 可执行文件发生漂移"
      exit_code=1
    elif [[ ! "${FORMAL_AUDIT_BEFORE_MAX_ID}" =~ ^[0-9]+$ ]]; then
      fail "正式审计前置最大 ID 未被冻结"
      exit_code=1
    elif ! FORMAL_AFTER="$(formal_fingerprint "${FORMAL_AUDIT_BEFORE_MAX_ID}")"; then
      fail "无法取得正式 PID/JAR/health/Flyway/业务与审计增量后置指纹"
      exit_code=1
    fi
  fi
  if [[ -n "${FORMAL_BEFORE}" && -n "${FORMAL_AFTER}" ]] \
    && ! validate_formal_transition "${FORMAL_BEFORE}" "${FORMAL_AFTER}"; then
    fail "正式业务/Flyway/授权/运行态或审计增量归因不满足门禁"
    exit_code=1
  fi
  if [[ "${FORMAL_HELPER_FROZEN}" == "true" ]] \
    && ! verify_frozen_formal_helper; then
    fail "正式只读 helper 在清理前发生漂移"
    exit_code=1
  fi
  if [[ -e "${FROZEN_FORMAL_CONFIG}" ]] \
    && ! verify_frozen_formal_target; then
    fail "正式只读 0400 配置、目标或 Docker 可执行文件在清理前发生漂移"
    exit_code=1
  fi
  if [[ -d "${RUNTIME_DIR}" \
    && ( "${runtime_removal_safe}" != "true" || ! safe_remove_runtime ) ]]; then
    fail "拒绝清理 run-id 不匹配的运行目录 ${RUNTIME_DIR}"
    exit_code=1
  fi
  if [[ "${exit_code}" -ne 0 && "${FAIL}" -eq 0 ]]; then
    fail "隔离门禁在未记录阶段失败"
  fi
  if ! write_summary "${exit_code}"; then
    fail "无法原子写入验收摘要"
    exit_code=1
  fi
  printf '\nMAIN-DIRECTORY V82 isolated result: PASS=%s FAIL=%s\n' \
    "${PASS}" "${FAIL}"
  printf 'Evidence: %s\n' "${SUMMARY_FILE}"
  exit "${exit_code}"
}

self_test() {
  local original_runtime="${RUNTIME_DIR}" original_state="${STATE_FILE}"
  local original_evidence="${EVIDENCE_DIR}" original_summary="${SUMMARY_FILE}"
  local original_summary_temp="${SUMMARY_TEMP_FILE}"
  local original_frozen_helper="${FROZEN_FORMAL_HELPER}"
  local original_frozen_config="${FROZEN_FORMAL_CONFIG}"
  local original_helper="${FORMAL_READONLY_FINGERPRINT_HELPER}"
  local original_config_source="${FORMAL_READONLY_CONFIG_FILE}"
  local original_principal="${FORMAL_READONLY_REQUIRED_PRINCIPAL}"
  local original_expected_container="${FORMAL_READONLY_EXPECTED_CONTAINER}"
  local original_expected_database="${FORMAL_READONLY_EXPECTED_DATABASE}"
  local original_expected_docker_bin="${FORMAL_READONLY_EXPECTED_DOCKER_BIN}"
  local original_expected_docker_sha="${FORMAL_READONLY_EXPECTED_DOCKER_BIN_SHA256}"
  local original_expected_docker_host="${FORMAL_READONLY_EXPECTED_DOCKER_HOST}"
  local original_config_sha="${FORMAL_READONLY_CONFIG_SHA256}"
  local original_config_target="${FORMAL_READONLY_CONFIG_TARGET}"
  local original_docker_realpath="${FORMAL_DOCKER_BIN_REALPATH}"
  local original_docker_sha="${FORMAL_DOCKER_BIN_SHA256}"
  local original_docker_fingerprint="${FORMAL_DOCKER_BIN_FINGERPRINT}"
  local original_docker_host="${FORMAL_DOCKER_HOST}"
  local original_docker_socket="${FORMAL_DOCKER_SOCKET_FINGERPRINT}"
  local original_docker_daemon_id="${FORMAL_DOCKER_DAEMON_ID}"
  local original_formal_container_id="${FORMAL_CONTAINER_ID}"
  local original_maven_target_root="${MAVEN_TARGET_ROOT}"
  local original_maven_log="${MAVEN_LOG_FILE}"
  local original_metrics_file="${METRICS_FILE}"
  local original_file_count="${FILE_COUNT}"
  local original_helper_frozen_state="${FORMAL_HELPER_FROZEN}"
  local test_root helper_source config_fixture docker_fixture
  local transition_before transition_after
  valid_file_count 5001 || die "self-test: 5001 被错误拒绝"
  valid_file_count 100000 || die "self-test: 100000 被错误拒绝"
  ! valid_file_count 5000 || die "self-test: 未批准规模 5000 被错误接受"
  ! valid_file_count 100001 || die "self-test: 未批准规模 100001 被错误接受"
  valid_owned_resource_name "${CONTAINER}" \
    || die "self-test: 本 run-id 容器被错误拒绝"
  valid_owned_resource_name "${MAVEN_CONTAINER}" \
    || die "self-test: 本 run-id Maven 容器被错误拒绝"
  ! valid_owned_resource_name "delivery-mysql" \
    || die "self-test: 正式容器被错误接受"
  ! valid_owned_resource_name "unknown-${RUN_ID}" \
    || die "self-test: 未知资源被错误接受"
  pass "规模白名单、run-id 和未知资源拒绝规则有效"

  [[ "$(classify_container_inspect 0 '{"Id":"fixture"}')" == "EXISTS" ]] \
    || die "self-test: successful inspect was not EXISTS"
  [[ "$(classify_container_inspect 1 'Error: No such object: fixture')" == "ABSENT" ]] \
    || die "self-test: exact missing object was not ABSENT"
  [[ "$(classify_container_inspect 1 'permission denied')" == "UNKNOWN" ]] \
    || die "self-test: permission denied was mistaken for ABSENT"
  [[ "$(classify_container_inspect 125 'daemon unavailable')" == "UNKNOWN" ]] \
    || die "self-test: daemon unavailable was mistaken for ABSENT"
  pass "container inspect uses EXISTS/ABSENT/UNKNOWN and fails closed"

  transition_before="$(formal_transition_fixture BEFORE)"
  transition_after="$(formal_transition_fixture ZERO)"
  validate_formal_transition "${transition_before}" "${transition_after}" \
    || die "self-test: zero audit append was rejected"
  pass "zero audit append is accepted"
  transition_after="$(formal_transition_fixture ALLOWED)"
  validate_formal_transition "${transition_before}" "${transition_after}" \
    || die "self-test: allowed audit append was rejected"
  pass "allowed audit append is accepted"
  ! validate_formal_transition "${transition_before}" \
      "$(formal_transition_fixture UNKNOWN_ACTION)" \
    || die "self-test: unknown audit action was accepted"
  pass "unknown audit action is rejected"
  ! validate_formal_transition "${transition_before}" \
      "$(formal_transition_fixture PREFIX_CHANGED)" \
    || die "self-test: changed audit prefix was accepted"
  pass "changed audit prefix is rejected"
  ! validate_formal_transition "${transition_before}" \
      "$(formal_transition_fixture BUSINESS_CHANGED)" \
    || die "self-test: business row drift was accepted"
  pass "business row drift is rejected"
  ! validate_formal_transition "${transition_before}" \
      "$(formal_transition_fixture LEADING_GAP)" \
    || die "self-test: new leading audit id gap was accepted"
  pass "new leading audit id gap is rejected"
  ! validate_formal_transition "${transition_before}" \
      "$(formal_transition_fixture INTERNAL_GAP)" \
    || die "self-test: new internal audit id gap was accepted"
  pass "new internal audit id gap is rejected"
  ! validate_formal_transition "${transition_before}" \
      "$(formal_transition_fixture TRAILING_GAP)" \
    || die "self-test: new trailing audit id gap was accepted"
  pass "new trailing audit id gap is rejected"
  ! validate_formal_transition "${transition_before}" \
      "$(formal_transition_fixture ZERO_AUTO_INCREMENT_JUMP)" \
    || die "self-test: zero-delta auto-increment drift was accepted"
  pass "zero-delta auto-increment drift is rejected"
  ! validate_formal_transition "${transition_before}" \
      "$(formal_transition_fixture OVER_LIMIT)" \
    || die "self-test: over-limit audit delta was accepted"
  pass "over-limit audit delta is rejected"
  ! validate_formal_transition "${transition_before}" \
      "$(formal_transition_fixture MALFORMED)" >/dev/null 2>&1 \
    || die "self-test: malformed audit delta was accepted"
  pass "malformed audit delta is rejected"

  test_root="$(mktemp -d /tmp/main-directory-v82-self-test.XXXXXX)"
  printf 'captured once\n' \
    | secure_capture_file "${test_root}/secure-capture.log" \
    || die "self-test: secure capture rejected a private regular file"
  printf 'do-not-overwrite\n' >"${test_root}/secure-capture-victim"
  ln -s "${test_root}/secure-capture-victim" \
    "${test_root}/secure-capture-link"
  if printf 'attacker data\n' \
    | secure_capture_file "${test_root}/secure-capture-link"; then
    die "self-test: secure capture followed a symlink"
  fi
  [[ "$(cat "${test_root}/secure-capture-victim")" == "do-not-overwrite" ]] \
    || die "self-test: secure capture modified a symlink victim"
  if printf 'second write\n' \
    | secure_capture_file "${test_root}/secure-capture.log"; then
    die "self-test: secure capture overwrote an existing file"
  fi
  if printf 'partial write must be removed\n' \
    | SECURE_CAPTURE_TEST_FAIL_AFTER_BYTES=1 \
      secure_capture_file "${test_root}/secure-capture-failure.log"; then
    die "self-test: injected secure capture failure was accepted"
  fi
  [[ ! -e "${test_root}/secure-capture-failure.log" \
    && ! -L "${test_root}/secure-capture-failure.log" ]] \
    || die "self-test: failed secure capture left a partial file"
  pass "secure capture is no-clobber, refuses symlinks and cleans only its failed inode"

  RUNTIME_DIR="${test_root}/owned"
  STATE_FILE="${RUNTIME_DIR}/owned-state"
  write_state
  printf 'run_id=forged\n' >"${STATE_FILE}"
  chmod 600 "${STATE_FILE}"
  ! safe_remove_runtime && [[ -d "${RUNTIME_DIR}" ]] \
    || die "self-test: forged state was allowed to clean a resource"
  pass "refuses forged state without cleanup"

  write_state_file
  mv "${STATE_FILE}" "${STATE_FILE}.real"
  ln -s "${STATE_FILE}.real" "${STATE_FILE}"
  ! safe_remove_runtime && [[ -d "${RUNTIME_DIR}" ]] \
    || die "self-test: symlink state was allowed to clean a resource"
  unlink "${STATE_FILE}"
  mv "${STATE_FILE}.real" "${STATE_FILE}"
  pass "refuses symlink state without cleanup"

  chmod 644 "${STATE_FILE}"
  ! safe_remove_runtime && [[ -d "${RUNTIME_DIR}" ]] \
    || die "self-test: unsafe state owner or mode was allowed to clean a resource"
  chmod 600 "${STATE_FILE}"
  pass "refuses unsafe owner or mode without cleanup"
  safe_remove_runtime || die "self-test: valid owned runtime could not be cleaned"

  FORMAL_READONLY_REQUIRED_PRINCIPAL="directory_gate_ro@localhost"
  formal_readonly_principal_preflight \
    || die "self-test: dedicated username@localhost was rejected"
  FORMAL_READONLY_REQUIRED_PRINCIPAL="root@localhost"
  ! formal_readonly_principal_preflight \
    || die "self-test: root principal was accepted"
  FORMAL_READONLY_REQUIRED_PRINCIPAL="hermes_agent_ro@localhost"
  ! formal_readonly_principal_preflight \
    || die "self-test: hermes_agent_ro principal was accepted"
  FORMAL_READONLY_REQUIRED_PRINCIPAL="directory_gate_ro@127.0.0.1"
  ! formal_readonly_principal_preflight \
    || die "self-test: non-localhost principal was accepted"
  FORMAL_READONLY_REQUIRED_PRINCIPAL="directory_gate_ro@localhost"
  pass "dedicated username@localhost is required; root/hermes_agent_ro are rejected"

  config_fixture="${test_root}/formal-readonly-source.conf"
  docker_fixture="${test_root}/docker-fixture"
  local docker_socket_fixture="${test_root}/docker.sock"
  cat >"${docker_fixture}" <<'SH'
#!/bin/sh
if [ "${1:-}" = "info" ]; then
  printf '%s\n' 'self-test-daemon-id'
fi
exit 0
SH
  chmod 700 "${docker_fixture}"
  DOCKER_SOCKET_FIXTURE="${docker_socket_fixture}" python3 -I - <<'PY'
import os
import socket

sock = socket.socket(socket.AF_UNIX, socket.SOCK_STREAM)
sock.bind(os.environ["DOCKER_SOCKET_FIXTURE"])
sock.close()
PY
  cat >"${config_fixture}" <<CONFIG
schemaVersion=MAIN_DIRECTORY_FORMAL_READONLY_CONFIG_V1
transport=DOCKER_EXEC_SOCKET
dockerBin=${docker_fixture}
containerName=formal-fixture
database=delivery_fixture
username=directory_gate_ro
accountHost=localhost
password=aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa
CONFIG
  chmod 600 "${config_fixture}"
  FORMAL_READONLY_CONFIG_FILE="${config_fixture}"
  FROZEN_FORMAL_CONFIG="${test_root}/formal-readonly-frozen.conf"
  FORMAL_READONLY_EXPECTED_CONTAINER="formal-fixture"
  FORMAL_READONLY_EXPECTED_DATABASE="delivery_fixture"
  FORMAL_READONLY_EXPECTED_DOCKER_BIN="${docker_fixture}"
  FORMAL_READONLY_EXPECTED_DOCKER_BIN_SHA256="$(sha256_file "${docker_fixture}")"
  FORMAL_READONLY_EXPECTED_DOCKER_HOST="unix://${docker_socket_fixture}"
  bind_reviewed_gate_docker_bin \
    || die "self-test: reviewed Docker binary could not be frozen"
  bind_reviewed_docker_endpoint \
    || die "self-test: reviewed Docker socket could not be frozen"
  freeze_docker_daemon_id \
    || die "self-test: Docker daemon ID could not be frozen without recursion"
  verify_reviewed_gate_docker_bin && verify_frozen_docker_endpoint \
    && verify_frozen_docker_daemon_id \
    || die "self-test: frozen Docker binary/socket identity was rejected"
  docker version >/dev/null \
    || die "self-test: Docker wrapper rejected the frozen daemon"
  is_private_0600_config "${config_fixture}" \
    || die "self-test: 0600 formal config was rejected"
  freeze_formal_target || die "self-test: formal target freeze failed"
  [[ "$(stat -f '%Lp' "${FROZEN_FORMAL_CONFIG}" 2>/dev/null \
      || stat -c '%a' "${FROZEN_FORMAL_CONFIG}")" == "400" \
    && "${FORMAL_READONLY_CONFIG_TARGET}" \
      == "formal-fixture|delivery_fixture|directory_gate_ro@localhost" ]] \
    || die "self-test: frozen formal config metadata is invalid"
  printf '# source changed after freeze\n' >>"${config_fixture}"
  verify_frozen_formal_target \
    || die "self-test: source drift changed the frozen config"
  printf '#!/bin/sh\nexit 1\n' >"${docker_fixture}"
  chmod 700 "${docker_fixture}"
  ! verify_frozen_formal_target \
    || die "self-test: formal Docker binary drift was not detected"
  cat >"${docker_fixture}" <<'SH'
#!/bin/sh
if [ "${1:-}" = "info" ]; then
  printf '%s\n' 'self-test-daemon-id'
fi
exit 0
SH
  chmod 700 "${docker_fixture}"
  bind_reviewed_gate_docker_bin \
    || die "self-test: restored Docker metadata could not be re-frozen"
  verify_frozen_formal_target \
    || die "self-test: restored formal Docker binary was rejected"
  FORMAL_DOCKER_DAEMON_ID="wrong-self-test-daemon"
  ! verify_frozen_docker_daemon_id \
    || die "self-test: Docker daemon drift was not detected"
  FORMAL_DOCKER_DAEMON_ID="self-test-daemon-id"
  verify_frozen_docker_daemon_id \
    || die "self-test: restored Docker daemon ID was rejected"
  pass "formal container/database are independent inputs and Docker realpath/SHA drift is rejected"
  chmod 600 "${FROZEN_FORMAL_CONFIG}"
  printf '# frozen tamper\n' >>"${FROZEN_FORMAL_CONFIG}"
  chmod 400 "${FROZEN_FORMAL_CONFIG}"
  ! verify_frozen_formal_target \
    || die "self-test: frozen formal config tamper was not detected"
  pass "formal helper only uses a 0400 frozen config; source drift is isolated and frozen tampering is rejected"
  rm -f -- \
    "${FROZEN_FORMAL_CONFIG}" \
    "${config_fixture}" \
    "${docker_fixture}" \
    "${docker_socket_fixture}"

  RUNTIME_DIR="${test_root}/helper-runtime"
  mkdir -m 700 -- "${RUNTIME_DIR}"
  FROZEN_FORMAL_HELPER="${RUNTIME_DIR}/formal-readonly-helper"
  helper_source="${test_root}/formal-helper-source"
  cp -- "${ROOT_DIR}/scripts/dev/main-directory-formal-readonly-fingerprint.sh" \
    "${helper_source}"
  chmod 500 "${helper_source}"
  FORMAL_READONLY_FINGERPRINT_HELPER="${helper_source}"
  freeze_formal_helper \
    || die "self-test: main-owned formal helper could not be frozen"
  verify_frozen_formal_helper \
    || die "self-test: frozen formal helper was rejected"
  local original_verify_target original_verify_helper original_verify_endpoint
  local original_verify_daemon original_verify_container forced_helper_status
  original_verify_target="$(declare -f verify_frozen_formal_target)"
  original_verify_helper="$(declare -f verify_frozen_formal_helper)"
  original_verify_endpoint="$(declare -f verify_frozen_docker_endpoint)"
  original_verify_daemon="$(declare -f verify_frozen_docker_daemon_id)"
  original_verify_container="$(declare -f verify_frozen_formal_container_id)"
  SELF_TEST_FORMAL_POSTCHECK_COUNT=0
  verify_frozen_formal_target() {
    SELF_TEST_FORMAL_POSTCHECK_COUNT=$((SELF_TEST_FORMAL_POSTCHECK_COUNT + 1))
  }
  verify_frozen_formal_helper() {
    SELF_TEST_FORMAL_POSTCHECK_COUNT=$((SELF_TEST_FORMAL_POSTCHECK_COUNT + 1))
  }
  verify_frozen_docker_endpoint() {
    SELF_TEST_FORMAL_POSTCHECK_COUNT=$((SELF_TEST_FORMAL_POSTCHECK_COUNT + 1))
  }
  verify_frozen_docker_daemon_id() {
    SELF_TEST_FORMAL_POSTCHECK_COUNT=$((SELF_TEST_FORMAL_POSTCHECK_COUNT + 1))
  }
  verify_frozen_formal_container_id() {
    SELF_TEST_FORMAL_POSTCHECK_COUNT=$((SELF_TEST_FORMAL_POSTCHECK_COUNT + 1))
  }
  python3() { return 23; }
  if run_formal_helper >/dev/null; then
    die "self-test: forced formal helper failure was accepted"
  else
    forced_helper_status=$?
  fi
  unset -f python3
  eval "${original_verify_target}"
  eval "${original_verify_helper}"
  eval "${original_verify_endpoint}"
  eval "${original_verify_daemon}"
  eval "${original_verify_container}"
  [[ "${forced_helper_status}" -eq 23 \
    && "${SELF_TEST_FORMAL_POSTCHECK_COUNT}" -eq 10 ]] \
    || die "self-test: failed formal helper skipped frozen identity postchecks"
  pass "failed formal helper still executes every frozen identity postcheck"
  chmod 700 "${FROZEN_FORMAL_HELPER}"
  printf '\n# tampered\n' >>"${FROZEN_FORMAL_HELPER}"
  ! verify_frozen_formal_helper \
    || die "self-test: tampered formal helper was accepted"
  pass "main-owned formal helper is SHA-frozen and tampering is rejected"
  rm -rf -- "${RUNTIME_DIR}" "${helper_source}"

  MAVEN_TARGET_ROOT="${test_root}/maven-targets"
  mkdir -p -m 700 -- "${MAVEN_TARGET_ROOT}/delivery-app/surefire-reports"
  cat >"${MAVEN_TARGET_ROOT}/delivery-app/surefire-reports/TEST-legacy.xml" <<'XML'
<testsuite name="com.zhuoyu.delivery.app.LegacyDirectoryProjectionV82MysqlIntegrationTest" tests="2" failures="0" errors="0"/>
XML
  cat >"${MAVEN_TARGET_ROOT}/delivery-app/surefire-reports/TEST-contract.xml" <<'XML'
<testsuite name="com.zhuoyu.delivery.app.MainDirectoryV82IsolatedScriptContractTest" tests="3" failures="0" errors="0"/>
XML
  parse_surefire_evidence \
    || die "self-test: exact Surefire suites were not recognized"
  [[ "${LEGACY_TESTS_EXECUTED}" == "2" \
    && "${CONTRACT_TESTS_EXECUTED}" == "3" ]] \
    || die "self-test: Surefire execution counts are wrong"
  legacy_report="${MAVEN_TARGET_ROOT}/delivery-app/surefire-reports/TEST-legacy.xml"
  mv -- "${legacy_report}" "${legacy_report}.real"
  ln -s "${legacy_report}.real" "${legacy_report}"
  ! parse_surefire_evidence \
    || die "self-test: symlink Surefire XML was accepted"
  unlink "${legacy_report}"
  mv -- "${legacy_report}.real" "${legacy_report}"
  chmod 666 "${legacy_report}"
  ! parse_surefire_evidence \
    || die "self-test: group/world-writable Surefire XML was accepted"
  chmod 600 "${legacy_report}"
  ! SECURE_EVIDENCE_TEST_REPLACE_PATH="${legacy_report}" \
      parse_surefire_evidence \
    || die "self-test: replaced Surefire inode was accepted"
  cat >"${legacy_report}" <<'XML'
<testsuite name="com.zhuoyu.delivery.app.LegacyDirectoryProjectionV82MysqlIntegrationTest" tests="2" failures="0" errors="0"/>
XML
  MAVEN_LOG_FILE="${test_root}/maven-redacted.log"
  printf 'safe Maven output\n' | secure_capture_file "${MAVEN_LOG_FILE}"
  scan_redacted_maven_log \
    || die "self-test: safe private Maven log was rejected"
  mv -- "${MAVEN_LOG_FILE}" "${MAVEN_LOG_FILE}.real"
  ln -s "${MAVEN_LOG_FILE}.real" "${MAVEN_LOG_FILE}"
  ! scan_redacted_maven_log \
    || die "self-test: symlink Maven log was accepted"
  unlink "${MAVEN_LOG_FILE}"
  mv -- "${MAVEN_LOG_FILE}.real" "${MAVEN_LOG_FILE}"
  chmod 644 "${MAVEN_LOG_FILE}"
  ! scan_redacted_maven_log \
    || die "self-test: broadly-readable Maven log was accepted"
  chmod 600 "${MAVEN_LOG_FILE}"
  ! SECURE_EVIDENCE_TEST_REPLACE_PATH="${MAVEN_LOG_FILE}" \
      scan_redacted_maven_log \
    || die "self-test: replaced Maven log inode was accepted"
  rm -f -- "${MAVEN_LOG_FILE}"
  printf 'jdbc:mysql://secret-host/database\n' \
    | secure_capture_file "${MAVEN_LOG_FILE}"
  ! scan_redacted_maven_log \
    || die "self-test: sensitive Maven log was accepted"
  rm -f -- "${MAVEN_LOG_FILE}"
  printf 'safe Maven output\n' | secure_capture_file "${MAVEN_LOG_FILE}"
  METRICS_FILE="${test_root}/query-metrics.json"
  FILE_COUNT="100000"
  printf '%s\n' \
    '{"rootP95Ms":12.5,"depthP95Ms":20,"tailP95Ms":30,"samplesPerQuery":10}' \
    | secure_capture_file "${METRICS_FILE}"
  parse_query_metrics_evidence \
    || die "self-test: private query metrics were rejected"
  [[ "${ROOT_P95_MS}" == "12.5" && "${DEPTH_P95_MS}" == "20" \
    && "${TAIL_P95_MS}" == "30" && "${LATENCY_SAMPLES}" == "10" ]] \
    || die "self-test: query metrics values were not parsed from one snapshot"
  mv -- "${METRICS_FILE}" "${METRICS_FILE}.real"
  ln -s "${METRICS_FILE}.real" "${METRICS_FILE}"
  ! parse_query_metrics_evidence \
    || die "self-test: symlink query metrics were accepted"
  unlink "${METRICS_FILE}"
  mv -- "${METRICS_FILE}.real" "${METRICS_FILE}"
  chmod 666 "${METRICS_FILE}"
  ! parse_query_metrics_evidence \
    || die "self-test: group/world-writable query metrics were accepted"
  chmod 600 "${METRICS_FILE}"
  ! SECURE_EVIDENCE_TEST_REPLACE_PATH="${METRICS_FILE}" \
      parse_query_metrics_evidence \
    || die "self-test: replaced query metrics inode was accepted"
  rm -f -- "${METRICS_FILE}"
  printf '%s\n' \
    '{"rootP95Ms":1001,"depthP95Ms":20,"tailP95Ms":30,"samplesPerQuery":10}' \
    | secure_capture_file "${METRICS_FILE}"
  ! parse_query_metrics_evidence \
    || die "self-test: 100k query metrics over 1 second were accepted"
  rm -f -- "${METRICS_FILE}"
  pass "Maven log, Surefire XML and query metrics use private one-fd snapshots and reject inode drift"

  EVIDENCE_DIR="${test_root}/evidence"
  SUMMARY_FILE="${EVIDENCE_DIR}/summary.json"
  SUMMARY_TEMP_FILE="${EVIDENCE_DIR}/.summary-self-test.tmp"
  mkdir -m 700 -- "${EVIDENCE_DIR}"
  printf 'do-not-overwrite\n' >"${test_root}/victim"
  ln -s "${test_root}/victim" "${SUMMARY_FILE}"
  ! prepare_summary_file \
    || die "self-test: summary symlink was accepted"
  [[ "$(cat "${test_root}/victim")" == "do-not-overwrite" ]] \
    || die "self-test: summary symlink target was modified"
  unlink "${SUMMARY_FILE}"
  prepare_summary_file \
    || die "self-test: safe summary destination was rejected"
  [[ ! -e "${SUMMARY_FILE}" && ! -e "${SUMMARY_TEMP_FILE}" ]] \
    || die "self-test: summary destination was created before publication"
  FILE_COUNT="100000"
  FORMAL_BEFORE="$(formal_transition_fixture BEFORE)"
  FORMAL_AFTER="$(formal_transition_fixture ALLOWED)"
  if SECURE_CAPTURE_TEST_FAIL_AFTER_BYTES=1 write_summary 0; then
    die "self-test: failed summary capture was accepted"
  fi
  [[ ! -e "${SUMMARY_FILE}" && ! -L "${SUMMARY_FILE}" \
    && ! -e "${SUMMARY_TEMP_FILE}" && ! -L "${SUMMARY_TEMP_FILE}" ]] \
    || die "self-test: failed summary capture left a partial destination"
  write_summary 0 || die "self-test: atomic summary publication failed"
  SUMMARY_TO_CHECK="${SUMMARY_FILE}" python3 -I - <<'PY'
import os
import stat

info = os.lstat(os.environ["SUMMARY_TO_CHECK"])
raise SystemExit(
    0 if stat.S_ISREG(info.st_mode)
    and info.st_uid == os.getuid()
    and info.st_mode & 0o077 == 0
    else 1
)
PY
  summary_sha_before="$(shasum -a 256 "${SUMMARY_FILE}" | awk '{print $1}')"
  ! write_summary 0 \
    || die "self-test: existing summary was overwritten"
  summary_sha_after="$(shasum -a 256 "${SUMMARY_FILE}" | awk '{print $1}')"
  [[ "${summary_sha_before}" == "${summary_sha_after}" ]] \
    || die "self-test: failed publication changed existing summary"
  pass "refuses summary symlink and atomically publishes without overwrite"
  jq -e '
    .stage == "DB_SCALE_PASS"
    and .releaseEligible == false
    and .httpE2e == false
    and .httpE2eRequiredBeforeRelease == true
    and .status == "PASS_WITH_ALLOWED_AUDIT_APPEND"
    and .formalHelperSha256 == "45fad03adde3712dd20cdfee6afb9296770dc16fe4793adc86c4356bbaecdfa5"
    and (.formalConfigSha256 | length) == 64
    and .formalConfigTarget.containerName == "formal-fixture"
    and .formalConfigTarget.database == "delivery_fixture"
    and .formalConfigTarget.principal == "directory_gate_ro@localhost"
    and .formalRequiredPrincipal == "directory_gate_ro@localhost"
    and .formalBefore.database.flywayMaxVersion == "81"
    and .formalBefore.database.flywayFailedCount == 0
    and (.formalBefore.database.flywaySha256 | length) == 64
    and (.formalBefore.database.auditPrefixSha256 | length) == 64
    and (.formalBefore.database.businessSha256 | length) == 64
    and (.formalBefore.database.grantsSha256 | length) == 64
    and .formalAuditDelta.count == 2
    and .formalAuditDelta.allowedCount == 2
    and .formalAuditDelta.unexpectedCount == 0
    and .formalAuditDelta.attribution == "ALLOWED_MOBILE_REFRESH_ONLY"
  ' "${SUMMARY_FILE}" >/dev/null \
    || die "self-test: DB scale result incorrectly became release eligible"
  pass "DB_SCALE_PASS remains releaseEligible=false until HTTP E2E"
  rm -rf -- "${EVIDENCE_DIR}" "${test_root}/victim" \
    "${test_root}/secure-capture.log" \
    "${test_root}/secure-capture-link" \
    "${test_root}/secure-capture-victim"
  rm -rf -- "${MAVEN_TARGET_ROOT}" "${MAVEN_LOG_FILE}"
  rm -f -- "${METRICS_FILE}"
  rmdir "${test_root}"
  RUNTIME_DIR="${original_runtime}"
  STATE_FILE="${original_state}"
  FROZEN_FORMAL_HELPER="${original_frozen_helper}"
  FROZEN_FORMAL_CONFIG="${original_frozen_config}"
  EVIDENCE_DIR="${original_evidence}"
  SUMMARY_FILE="${original_summary}"
  SUMMARY_TEMP_FILE="${original_summary_temp}"
  FORMAL_READONLY_FINGERPRINT_HELPER="${original_helper}"
  FORMAL_READONLY_CONFIG_FILE="${original_config_source}"
  FORMAL_READONLY_REQUIRED_PRINCIPAL="${original_principal}"
  FORMAL_READONLY_EXPECTED_CONTAINER="${original_expected_container}"
  FORMAL_READONLY_EXPECTED_DATABASE="${original_expected_database}"
  FORMAL_READONLY_EXPECTED_DOCKER_BIN="${original_expected_docker_bin}"
  FORMAL_READONLY_EXPECTED_DOCKER_BIN_SHA256="${original_expected_docker_sha}"
  FORMAL_READONLY_EXPECTED_DOCKER_HOST="${original_expected_docker_host}"
  FORMAL_READONLY_CONFIG_SHA256="${original_config_sha}"
  FORMAL_READONLY_CONFIG_TARGET="${original_config_target}"
  FORMAL_DOCKER_BIN_REALPATH="${original_docker_realpath}"
  FORMAL_DOCKER_BIN_SHA256="${original_docker_sha}"
  FORMAL_DOCKER_BIN_FINGERPRINT="${original_docker_fingerprint}"
  FORMAL_DOCKER_HOST="${original_docker_host}"
  FORMAL_DOCKER_SOCKET_FINGERPRINT="${original_docker_socket}"
  FORMAL_DOCKER_DAEMON_ID="${original_docker_daemon_id}"
  FORMAL_CONTAINER_ID="${original_formal_container_id}"
  MAVEN_TARGET_ROOT="${original_maven_target_root}"
  MAVEN_LOG_FILE="${original_maven_log}"
  METRICS_FILE="${original_metrics_file}"
  FILE_COUNT="${original_file_count}"
  FORMAL_HELPER_FROZEN="${original_helper_frozen_state}"
  pass "默认模式不会启动端口或连接正式数据库"
  printf '\nMAIN-DIRECTORY V82 self-test: PASS=%s FAIL=%s\n' "${PASS}" "${FAIL}"
}

if [[ "${MODE}" == "--help" ]]; then
  usage
  exit 0
fi
if [[ "${MODE}" == "--self-test" ]]; then
  [[ "$#" -eq 1 ]] || { usage >&2; exit 2; }
  self_test
  exit 0
fi
if [[ "${MODE}" != "--files" || "$#" -ne 2 ]]; then
  usage >&2
  exit 2
fi
FILE_COUNT="$2"
valid_file_count "${FILE_COUNT}" || die "--files 只允许 5001 或 100000"
for command in openssl python3 shasum lsof curl jq git; do
  command -v "${command}" >/dev/null 2>&1 || die "缺少隔离验收依赖：${command}"
done

[[ "${FORMAL_READONLY_EXPECTED_CONTAINER}" \
    =~ ^[A-Za-z0-9][A-Za-z0-9_.-]{0,127}$ \
  && "${FORMAL_READONLY_EXPECTED_DATABASE}" \
    =~ ^[A-Za-z][A-Za-z0-9_]{0,63}$ \
  && "${FORMAL_READONLY_EXPECTED_DOCKER_BIN}" == /* \
  && "${FORMAL_READONLY_EXPECTED_DOCKER_BIN_SHA256}" \
    =~ ^[0-9a-f]{64}$ \
  && "${FORMAL_READONLY_EXPECTED_DOCKER_HOST}" == unix:///* ]] \
  || die "必须提供独立审核的正式 container/database/Docker 路径和 SHA-256 期望值"
bind_reviewed_gate_docker_bin \
  || die "验收 Docker 程序必须与独立审核的路径和 SHA-256 完全一致"
bind_reviewed_docker_endpoint \
  || die "验收 Docker daemon 必须是独立审核的本机 Unix socket"
freeze_docker_daemon_id \
  || die "无法冻结验收 Docker daemon ID"

freeze_source_identity \
  || die "--files 要求干净 Git，且必须冻结 HEAD/backend/闸门/关键测试/V82 哈希"
freeze_image_identities \
  || die "MySQL/Maven 镜像必须已存在本机且具有合法 image ID 和 RepoDigest"
prepare_evidence || die "无法创建私有 evidence 目录"
prepare_summary_file || die "summary.json 和临时文件必须在本轮前不存在"
write_state
trap cleanup EXIT
trap 'cleanup 130' INT TERM
is_private_executable "${FORMAL_READONLY_FINGERPRINT_HELPER}" \
  || die "必须提供当前用户私有的 FORMAL_READONLY_FINGERPRINT_HELPER"
freeze_formal_helper \
  || die "正式只读 helper 与 main-owned SHA-256 不一致或无法冻结"
is_private_0600_config "${FORMAL_READONLY_CONFIG_FILE}" \
  || die "必须提供当前用户拥有的 0600 FORMAL_READONLY_CONFIG_FILE"
formal_readonly_principal_preflight \
  || die "必须使用专用 username@localhost 只读账号；拒绝 root/hermes_agent_ro"
freeze_formal_target \
  || die "无法冻结正式容器/数据库/Docker 可执行文件和 0400 私有配置"
freeze_formal_container_id \
  || die "无法冻结正式 MySQL 的 Docker daemon/socket/容器 ID"
FORMAL_BEFORE="$(formal_fingerprint)" \
  || die "无法取得正式 PID/JAR/health/Flyway/业务与审计前置指纹"
FORMAL_AUDIT_BEFORE_MAX_ID="$(formal_audit_max_id "${FORMAL_BEFORE}")" \
  || die "无法冻结正式审计前置最大 ID"
docker run -d \
  --cidfile "${MYSQL_CONTAINER_ID_FILE}" \
  --name "${CONTAINER}" \
  --label "${CONTAINER_LABEL_KEY}=${RUN_ID}" \
  --label "${CONTAINER_PURPOSE_KEY}=${CONTAINER_PURPOSE}" \
  -e MYSQL_ROOT_PASSWORD="${ROOT_PASSWORD}" \
  "${MYSQL_IMAGE_ID}" \
  --log-bin-trust-function-creators=1 \
  >/dev/null
RECORDED_CONTAINER_ID="$(read_container_id_file "${MYSQL_CONTAINER_ID_FILE}")" \
  || die "无法取得本轮 MySQL 精确容器 ID"
write_state_file
[[ "$(container_state_for "${CONTAINER}")" == "EXISTS" \
  && "$(container_state_for "${RECORDED_CONTAINER_ID}")" == "EXISTS" ]] \
  && state_matches_run \
  && owned_container \
  && verify_container_image "${RECORDED_CONTAINER_ID}" "${MYSQL_IMAGE_ID}" \
  || die "MySQL 容器的 name/cidfile/state/label 所有权校验失败"

ready=false
for _ in {1..120}; do
  if mysql_root 'SELECT 1;' >/dev/null 2>&1; then
    ready=true
    break
  fi
  sleep 0.5
done
[[ "${ready}" == "true" ]] || die "MySQL 8.4 未能就绪"

container_has_no_published_ports "${RECORDED_CONTAINER_ID}" \
  || die "隔离 MySQL 不应发布宿主端口"

mysql_root "
  CREATE DATABASE \`${FRESH_DB}\`
    CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci;
  CREATE DATABASE \`${UPGRADE_DB}\`
    CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci;
  CREATE USER '${DB_USER}'@'%' IDENTIFIED BY '${DB_PASSWORD}';
  GRANT ALL PRIVILEGES ON \`${FRESH_DB}\`.* TO '${DB_USER}'@'%';
  GRANT ALL PRIVILEGES ON \`${UPGRADE_DB}\`.* TO '${DB_USER}'@'%';
  GRANT PROCESS ON *.* TO '${DB_USER}'@'%';
"

JDBC_SUFFIX='?useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=UTC&characterEncoding=utf8'
prepare_maven_source_snapshot \
  || die "无法从冻结提交创建本轮只读 Maven 源码快照"
prepare_maven_writable_mounts \
  || die "无法准备本轮私有 Maven 依赖库和独立 target 目录"
verify_maven_source_snapshot \
  || die "本轮 Maven 源码快照在启动容器前发生漂移"
docker run -d \
  --cidfile "${MAVEN_CONTAINER_ID_FILE}" \
  --name "${MAVEN_CONTAINER}" \
  --label "${CONTAINER_LABEL_KEY}=${RUN_ID}" \
  --label "${CONTAINER_PURPOSE_KEY}=${MAVEN_CONTAINER_PURPOSE}" \
  --network "container:${RECORDED_CONTAINER_ID}" \
  --user "$(id -u):$(id -g)" \
  -e HOME=/maven-home \
  -e MAVEN_CONFIG=/maven-home/.m2 \
  -e MAIN_DIRECTORY_V82_FRESH_URL="jdbc:mysql://127.0.0.1:3306/${FRESH_DB}${JDBC_SUFFIX}" \
  -e MAIN_DIRECTORY_V82_UPGRADE_URL="jdbc:mysql://127.0.0.1:3306/${UPGRADE_DB}${JDBC_SUFFIX}" \
  -e MAIN_DIRECTORY_V82_TEST_USERNAME="${DB_USER}" \
  -e MAIN_DIRECTORY_V82_TEST_PASSWORD="${DB_PASSWORD}" \
  -e MAIN_DIRECTORY_V82_FILE_COUNT="${FILE_COUNT}" \
  -e MAIN_DIRECTORY_V82_METRICS_FILE=/maven-exchange/query-metrics.json \
  --mount "type=bind,src=${MAVEN_SOURCE_ROOT},dst=/workspace,readonly" \
  --mount "type=bind,src=${MAVEN_REPOSITORY_DIR},dst=/maven-repository" \
  --mount "type=bind,src=${MAVEN_HOME_DIR},dst=/maven-home" \
  --mount "type=bind,src=${MAVEN_EXCHANGE_DIR},dst=/maven-exchange" \
  "${MAVEN_TARGET_MOUNTS[@]}" \
  -w /workspace/backend \
  "${MAVEN_IMAGE_ID}" \
  /usr/bin/mvn -f /workspace/backend/pom.xml \
    -pl delivery-app -am \
    -Dtest=LegacyDirectoryProjectionV82MysqlIntegrationTest,MainDirectoryV82IsolatedScriptContractTest \
    -Dsurefire.failIfNoSpecifiedTests=false \
    -Dmaven.repo.local=/maven-repository \
    test \
  >/dev/null
RECORDED_MAVEN_CONTAINER_ID="$(read_container_id_file "${MAVEN_CONTAINER_ID_FILE}")" \
  || die "无法取得本轮 Maven 精确容器 ID"
write_state_file
[[ "$(container_state_for "${MAVEN_CONTAINER}")" == "EXISTS" \
  && "$(container_state_for "${RECORDED_MAVEN_CONTAINER_ID}")" == "EXISTS" ]] \
  && state_matches_run \
  && owned_maven_container \
  && verify_container_image "${RECORDED_MAVEN_CONTAINER_ID}" "${MAVEN_IMAGE_ID}" \
  || die "Maven 容器的 name/cidfile/state/label 所有权校验失败"
if ! maven_exit_code="$(docker wait "${RECORDED_MAVEN_CONTAINER_ID}")"; then
  die "无法等待本轮 Maven 容器"
fi
capture_redacted_maven_log \
  || die "无法生成并扫描 0600 Maven 脱敏日志"
[[ "${maven_exit_code}" =~ ^[0-9]+$ && "${maven_exit_code}" -eq 0 ]] \
  || die "Maven 隔离测试失败，退出码 ${maven_exit_code}"
parse_surefire_evidence \
  || die "Surefire XML 未证明两个关键测试套件都实际执行且零失败"

parse_query_metrics_evidence \
  || die "目录查询延迟证据缺失、身份漂移或 p95 不合法"

for database in "${FRESH_DB}" "${UPGRADE_DB}"; do
  result="$(mysql_root "
    SELECT CONCAT(MAX(CAST(version AS UNSIGNED)), ':', SUM(success = 0))
    FROM \`${database}\`.flyway_schema_history
    WHERE version IS NOT NULL;
  ")"
  [[ "${result}" == '82:0' ]] \
    || die "${database} 未干净停在 V82：${result}"
done
pass "fresh V1→V82 与 V81→V82、规模 ${FILE_COUNT} 的 MySQL 8.4 门禁通过"
