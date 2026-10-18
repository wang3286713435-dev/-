#!/usr/bin/env bash
# MAIN-DIRECTORY V82 real HTTP gate on one loopback listener and one run-owned
# MySQL 8.4 container. The gate is a candidate check only: it never authorizes
# a formal migration, a formal worker, or BIM lightweight binding.
set -Eeuo pipefail
set +x
umask 077

MODE="${1:-}"
ROOT_DIR="$(cd "$(dirname "$0")/../.." && pwd)"
BACKEND_DIR="${ROOT_DIR}/backend"
APP_JAR="${APP_JAR:-${BACKEND_DIR}/delivery-app/target/delivery-app-1.0.0-SNAPSHOT.jar}"
BUILD_MANIFEST="${MAIN_DIRECTORY_V82_HTTP_BUILD_MANIFEST:-${APP_JAR}.build-manifest.json}"
BUILD_MANIFEST_GENERATOR_FILE="${ROOT_DIR}/scripts/dev/create-main-directory-v82-build-manifest.sh"
BUILD_MANIFEST_CONTRACT_FILE="${BACKEND_DIR}/delivery-app/src/test/java/com/zhuoyu/delivery/app/MainDirectoryV82BuildManifestScriptContractTest.java"
MAVEN_WRAPPER_FILE="${BACKEND_DIR}/mvnw"
MAVEN_WRAPPER_PROPERTIES_FILE="${BACKEND_DIR}/.mvn/wrapper/maven-wrapper.properties"
CANDIDATE_PORT=18184
BASE_URL="http://127.0.0.1:${CANDIDATE_PORT}"
MYSQL_IMAGE="${MYSQL_IMAGE:-mysql:8.4}"
HTTP_GATE_FILE="${ROOT_DIR}/scripts/dev/check-main-directory-v82-http-isolated.sh"
HTTP_CONTRACT_FILE="${BACKEND_DIR}/delivery-app/src/test/java/com/zhuoyu/delivery/app/MainDirectoryV82HttpScriptContractTest.java"

# Do not invoke openssl/date/shasum before the --run EXIT finalizer exists.
# These names are collision-resistant enough for preflight; cryptographic
# secrets are generated only after dependency checks have passed.
RUN_ID="$$_${RANDOM}_${RANDOM}_${RANDOM}"
SAFE_RUN_ID="${RUN_ID//[^A-Za-z0-9]/}"
printf -v SHORT_ID '%x%x%x' "$$" "${RANDOM}" "${RANDOM}"
SHORT_ID="${SHORT_ID:0:12}"
CONTAINER="zhuoyu-main-directory-v82-http-${SHORT_ID}"
CONTAINER_LABEL_KEY="com.zhuoyu.acceptance.run-id"
CONTAINER_PURPOSE_KEY="com.zhuoyu.acceptance.purpose"
CONTAINER_PURPOSE="main-directory-v82-http"
CANDIDATE_DB="delivery_main_directory_v82_http_${SHORT_ID}"
CANDIDATE_USER="directory_http_${SHORT_ID}"

RUNTIME_DIR="/tmp/zhuoyu-main-directory-v82-http-${SAFE_RUN_ID}"
STATE_FILE="${RUNTIME_DIR}/owned-state"
CONFIG_FILE="${RUNTIME_DIR}/candidate.properties"
LOG_FILE="${RUNTIME_DIR}/candidate.log"
MYSQL_ENV_FILE="${RUNTIME_DIR}/mysql.env"
CONTAINER_ID_FILE="${RUNTIME_DIR}/container-id"
FROZEN_APP_JAR="${RUNTIME_DIR}/candidate.jar"
FROZEN_BUILD_MANIFEST="${RUNTIME_DIR}/build-manifest.json"
FROZEN_FORMAL_HELPER="${RUNTIME_DIR}/formal-readonly-helper"
FROZEN_FORMAL_CONFIG="${RUNTIME_DIR}/formal-readonly.conf"
AUTH_CURL_CONFIG="${RUNTIME_DIR}/curl-auth.conf"
BASE_CURL_CONFIG="${RUNTIME_DIR}/curl-base.conf"
SECRETS_FILE="${RUNTIME_DIR}/generated-secrets"
REQUESTED_EVIDENCE_DIR="${MAIN_DIRECTORY_V82_HTTP_EVIDENCE_DIR:-${HOME:-/tmp}/.zhuoyu-delivery/acceptance/main-directory-v82-http-${SAFE_RUN_ID}}"
EVIDENCE_DIR="${REQUESTED_EVIDENCE_DIR}"
SUMMARY_FILE="${EVIDENCE_DIR}/summary.json"
SUMMARY_TEMP_FILE="${EVIDENCE_DIR}/.summary-${SAFE_RUN_ID}.tmp"
SANITIZED_LOG_FILE="${EVIDENCE_DIR}/candidate-sanitized.log"

FORMAL_READONLY_FINGERPRINT_HELPER="${FORMAL_READONLY_FINGERPRINT_HELPER:-}"
FORMAL_READONLY_CONFIG_FILE="${FORMAL_READONLY_CONFIG_FILE:-}"
FORMAL_READONLY_REQUIRED_PRINCIPAL="${FORMAL_READONLY_REQUIRED_PRINCIPAL:-}"
FORMAL_READONLY_EXPECTED_CONTAINER="${FORMAL_READONLY_EXPECTED_CONTAINER:-}"
FORMAL_READONLY_EXPECTED_DATABASE="${FORMAL_READONLY_EXPECTED_DATABASE:-}"
FORMAL_READONLY_EXPECTED_DOCKER_BIN="${FORMAL_READONLY_EXPECTED_DOCKER_BIN:-}"
FORMAL_READONLY_EXPECTED_DOCKER_BIN_SHA256="${FORMAL_READONLY_EXPECTED_DOCKER_BIN_SHA256:-}"
FORMAL_READONLY_EXPECTED_DOCKER_HOST="${FORMAL_READONLY_EXPECTED_DOCKER_HOST:-}"
MAIN_DIRECTORY_V82_EXPECTED_JAVA_BIN="${MAIN_DIRECTORY_V82_EXPECTED_JAVA_BIN:-}"
MAIN_DIRECTORY_V82_EXPECTED_JAVA_BIN_SHA256="${MAIN_DIRECTORY_V82_EXPECTED_JAVA_BIN_SHA256:-}"
FORMAL_READONLY_HELPER_SHA256=45fad03adde3712dd20cdfee6afb9296770dc16fe4793adc86c4356bbaecdfa5
SAFE_JAVA_PATH="/usr/bin:/bin:/usr/sbin:/sbin"
SAFE_JAVA_HOME="${HOME:-/tmp}"
SAFE_JAVA_LANG="${LANG:-C.UTF-8}"
JAVA_BIN=""
JAVA_BIN_SHA256=""
JAVA_BIN_IDENTITY=""
JAVA_VERSION=""
CANDIDATE_JAVA_PROCESS_EVIDENCE=""

ROOT_PASSWORD=""
CANDIDATE_PASSWORD=""
JWT_SECRET=""
SEED_USERNAME=""
SEED_PASSWORD=""
TEST_ACCOUNT_PASSWORD=""
ACCESS_TOKEN=""
REFRESH_TOKEN=""
RECORDED_CONTAINER_ID=""
DB_PORT=""
CANDIDATE_PID=""
CANDIDATE_START_TOKEN=""
FORMAL_BEFORE=""
FORMAL_AFTER=""
FORMAL_AUDIT_BEFORE_MAX_ID=""
FORMAL_READONLY_CONFIG_SHA256=""
FORMAL_READONLY_CONFIG_TARGET=""
FORMAL_DOCKER_BIN_REALPATH=""
FORMAL_DOCKER_BIN_SHA256=""
FORMAL_DOCKER_BIN_IDENTITY=""
FORMAL_DOCKER_HOST=""
FORMAL_DOCKER_SOCKET_FINGERPRINT=""
FORMAL_DOCKER_DAEMON_ID=""
FORMAL_CONTAINER_ID=""
PROJECT_ID=""
USER_ID=""
DEEP_FILE_DB_ID=""
CURRENT_SOURCE_SHA256=""
CANDIDATE_JAR_SHA256=""
BUILD_MANIFEST_SHA256=""
BUILD_GENERATOR_SHA256=""
BUILD_GENERATOR_CONTRACT_SHA256=""
MAVEN_WRAPPER_SHA256=""
MAVEN_WRAPPER_PROPERTIES_SHA256=""
GIT_HEAD=""
HTTP_GATE_SHA256=""
HTTP_CONTRACT_SHA256=""
MYSQL_IMAGE_ID=""
MYSQL_IMAGE_REPO_DIGEST=""
FLYWAY_STATE="NOT_MEASURED"
PROJECTION_STATE="NOT_MEASURED"
HTTP_E2E_STATE="NOT_MEASURED"
BUILD_STATE="NOT_MEASURED"
FORMAL_STATE="NOT_MEASURED"
CLEANUP_STATE="NOT_MEASURED"
WORKER_STATE="NOT_MEASURED"
RUNTIME_WORKER_ISOLATION_STATE="NOT_MEASURED"
WORKER_FINGERPRINT_BEFORE=""
WORKER_FINGERPRINT_AFTER=""
PASS=0
FAIL=0
FINALIZING="false"
SUMMARY_WRITTEN="false"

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
  scripts/dev/check-main-directory-v82-http-isolated.sh --self-test
  scripts/dev/check-main-directory-v82-http-isolated.sh --run

--run requires two pre-reviewed 0600 inputs:

  MAIN_DIRECTORY_V82_HTTP_BUILD_MANIFEST=/absolute/build-manifest.json
  FORMAL_READONLY_CONFIG_FILE=/absolute/select-only-helper.conf
  FORMAL_READONLY_REQUIRED_PRINCIPAL=dedicated_main_directory_ro@localhost
  FORMAL_READONLY_EXPECTED_CONTAINER=reviewed-formal-container
  FORMAL_READONLY_EXPECTED_DATABASE=reviewed_formal_database
  FORMAL_READONLY_EXPECTED_DOCKER_BIN=/absolute/reviewed/docker
  FORMAL_READONLY_EXPECTED_DOCKER_BIN_SHA256=<64-lowercase-hex>
  FORMAL_READONLY_EXPECTED_DOCKER_HOST=unix:///absolute/reviewed/docker.sock
  MAIN_DIRECTORY_V82_EXPECTED_JAVA_BIN=/absolute/reviewed/java
  MAIN_DIRECTORY_V82_EXPECTED_JAVA_BIN_SHA256=<64-lowercase-hex>

and one private executable:

  FORMAL_READONLY_FINGERPRINT_HELPER=/absolute/fingerprint-helper

The build manifest schema is MAIN_DIRECTORY_V82_BUILD_V2 and binds the current
backend source tree, Git HEAD, V82 source/JAR migration bytes, exact candidate
JAR, Java/Maven wrapper toolchain, private repository policy, generator and
contract SHA-256 to mavenResult=PASS. The JAR and manifest are copied into the
private run directory, made 0400, and all later checks use only those frozen
copies.
The expected container/database/Docker values are independent operator
assertions; they must exactly match the frozen SELECT-only config and reviewed
Docker binary. The formal docker client realpath and SHA-256, this gate, its
contract test, and the actual MySQL image ID/RepoDigest are bound into the
evidence. The formal helper must load its own 0600 config and emit
MAIN_DIRECTORY_FORMAL_READONLY_V3 with the authenticated and effective
principals, session read-only state, normalized table-level SELECT grants, full
required-object coverage, exact Flyway/business fingerprints, and a hashed audit
prefix plus bounded delta attribution. The post-run helper receives only the
frozen pre-run auditMaxId. Zero audit growth and exact mobile refresh audit
appends are accepted; every unknown or malformed delta fails closed.

The current main environment has no qualifying dedicated principal. Do not run
--run until an administrator has provisioned and independently reviewed one.
This gate never creates, expands, or reuses root/hermes_agent_ro credentials.
The reviewed Java candidate profile excludes non-directory schedulers, event
listeners and self-managed worker pools; runtime startup must still emit the
exact directory-only inventory marker before any candidate HTTP assertion.

A successful result is HTTP_E2E_PASS / NOT_RELEASED. Human review of the build
manifest, helper implementation, SELECT-only grants and retained summary is
still required before anyone may execute --run or consider a formal action.
USAGE
}

is_private_regular() {
  local path="$1"
  [[ "${path}" == /* && -f "${path}" && ! -L "${path}" ]] || return 1
  FILE_TO_CHECK="${path}" python3 -I - <<'PY'
import os
import stat

info = os.lstat(os.environ["FILE_TO_CHECK"])
raise SystemExit(0 if (
    stat.S_ISREG(info.st_mode)
    and info.st_uid == os.getuid()
    and info.st_mode & 0o077 == 0
) else 1)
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
  local metadata config_container config_database config_principal config_docker_bin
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
if values["containerName"] != os.environ["EXPECTED_CONTAINER"] \
        or values["database"] != os.environ["EXPECTED_DATABASE"]:
    raise SystemExit(1)
if not re.fullmatch(r"[A-Za-z][A-Za-z0-9_]{2,31}", values["username"]):
    raise SystemExit(1)
if values["accountHost"] != "localhost" \
        or not re.fullmatch(r"[A-Za-z0-9_-]{32,128}", values["password"]):
    raise SystemExit(1)
principal = f'{values["username"]}@{values["accountHost"]}'
if principal != os.environ["EXPECTED_PRINCIPAL"]:
    raise SystemExit(1)
expected_docker_bin = os.path.realpath(os.environ["EXPECTED_DOCKER_BIN"])
configured_docker_bin = os.path.realpath(values["dockerBin"])
if configured_docker_bin != expected_docker_bin:
    raise SystemExit(1)
docker_flags = os.O_RDONLY
if hasattr(os, "O_NOFOLLOW"):
    docker_flags |= os.O_NOFOLLOW
docker_fd = os.open(configured_docker_bin, docker_flags)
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
    values["database"], principal, configured_docker_bin,
)))
PY
  )" || return 1
  IFS='|' read -r FORMAL_READONLY_CONFIG_SHA256 config_container \
    config_database config_principal config_docker_bin <<<"${metadata}"
  [[ "${FORMAL_READONLY_CONFIG_SHA256}" =~ ^[0-9a-f]{64}$ \
    && -n "${config_container}" && -n "${config_database}" \
    && "${config_principal}" == "${FORMAL_READONLY_REQUIRED_PRINCIPAL}" ]] \
    || return 1
  FORMAL_READONLY_CONFIG_TARGET="${config_container}|${config_database}|${config_principal}"
  bind_formal_docker_bin "${config_docker_bin}" \
    && [[ "${FORMAL_DOCKER_BIN_REALPATH}" \
      == "$(python3 -I -c 'import os,sys; print(os.path.realpath(sys.argv[1]))' \
        "${FORMAL_READONLY_EXPECTED_DOCKER_BIN}")" ]] \
    && [[ "${FORMAL_DOCKER_BIN_SHA256}" \
      == "${FORMAL_READONLY_EXPECTED_DOCKER_BIN_SHA256}" ]] \
    && verify_frozen_formal_config \
    && verify_frozen_formal_docker_bin
}

bind_formal_docker_bin() {
  local configured_path="$1" metadata
  metadata="$(DOCKER_BIN_TO_BIND="${configured_path}" python3 -I - <<'PY'
import hashlib
import os
import stat

configured = os.environ["DOCKER_BIN_TO_BIND"]
realpath = os.path.realpath(configured)
if not os.path.isabs(configured) or not os.path.isabs(realpath):
    raise SystemExit(1)
flags = os.O_RDONLY
if hasattr(os, "O_NOFOLLOW"):
    flags |= os.O_NOFOLLOW
descriptor = os.open(realpath, flags)
try:
    info = os.fstat(descriptor)
    if not stat.S_ISREG(info.st_mode) or info.st_mode & 0o022 \
            or not os.access(realpath, os.X_OK):
        raise SystemExit(1)
    digest = hashlib.sha256()
    while True:
        block = os.read(descriptor, 1024 * 1024)
        if not block:
            break
        digest.update(block)
finally:
    os.close(descriptor)
identity = ":".join(map(str, (
    info.st_dev, info.st_ino, info.st_size, info.st_mtime_ns,
    info.st_ctime_ns, info.st_uid, stat.S_IMODE(info.st_mode),
)))
print(realpath + "|" + digest.hexdigest() + "|" + identity)
PY
  )" || return 1
  IFS='|' read -r FORMAL_DOCKER_BIN_REALPATH FORMAL_DOCKER_BIN_SHA256 \
    FORMAL_DOCKER_BIN_IDENTITY <<<"${metadata}"
  [[ "${FORMAL_DOCKER_BIN_REALPATH}" == /* \
    && "${FORMAL_DOCKER_BIN_SHA256}" =~ ^[0-9a-f]{64}$ \
    && "${FORMAL_DOCKER_BIN_IDENTITY}" =~ ^[0-9]+(:[0-9]+){6}$ ]]
}

bind_reviewed_gate_docker_bin() {
  local expected_realpath
  [[ "${FORMAL_READONLY_EXPECTED_DOCKER_BIN}" == /* \
    && "${FORMAL_READONLY_EXPECTED_DOCKER_BIN_SHA256}" \
      =~ ^[0-9a-f]{64}$ ]] || return 1
  bind_formal_docker_bin "${FORMAL_READONLY_EXPECTED_DOCKER_BIN}" \
    || return 1
  expected_realpath="$(python3 -I -c \
    'import os,sys; print(os.path.realpath(sys.argv[1]))' \
    "${FORMAL_READONLY_EXPECTED_DOCKER_BIN}")" || return 1
  [[ "${FORMAL_DOCKER_BIN_REALPATH}" == "${expected_realpath}" \
    && "${FORMAL_DOCKER_BIN_SHA256}" \
      == "${FORMAL_READONLY_EXPECTED_DOCKER_BIN_SHA256}" ]]
}

verify_frozen_formal_docker_bin() {
  [[ -n "${FORMAL_DOCKER_BIN_REALPATH}" \
    && -n "${FORMAL_DOCKER_BIN_SHA256}" \
    && -n "${FORMAL_DOCKER_BIN_IDENTITY}" ]] || return 1
  DOCKER_BIN_TO_VERIFY="${FORMAL_DOCKER_BIN_REALPATH}" \
  EXPECTED_DOCKER_SHA="${FORMAL_DOCKER_BIN_SHA256}" \
  EXPECTED_DOCKER_IDENTITY="${FORMAL_DOCKER_BIN_IDENTITY}" python3 -I - <<'PY'
import hashlib
import os
import stat

path = os.environ["DOCKER_BIN_TO_VERIFY"]
flags = os.O_RDONLY
if hasattr(os, "O_NOFOLLOW"):
    flags |= os.O_NOFOLLOW
descriptor = os.open(path, flags)
try:
    info = os.fstat(descriptor)
    if not stat.S_ISREG(info.st_mode) or info.st_mode & 0o022 \
            or not os.access(path, os.X_OK):
        raise SystemExit(1)
    digest = hashlib.sha256()
    while True:
        block = os.read(descriptor, 1024 * 1024)
        if not block:
            break
        digest.update(block)
finally:
    os.close(descriptor)
identity = ":".join(map(str, (
    info.st_dev, info.st_ino, info.st_size, info.st_mtime_ns,
    info.st_ctime_ns, info.st_uid, stat.S_IMODE(info.st_mode),
)))
raise SystemExit(0 if digest.hexdigest() == os.environ["EXPECTED_DOCKER_SHA"]
    and identity == os.environ["EXPECTED_DOCKER_IDENTITY"] else 1)
PY
}

bind_reviewed_docker_endpoint() {
  local metadata
  metadata="$(EXPECTED_DOCKER_HOST="${FORMAL_READONLY_EXPECTED_DOCKER_HOST}" \
    python3 -I - <<'PY'
import os
import socket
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

# The raw function is used only to freeze/verify the daemon identity. It still
# verifies the complete Docker binary and Unix socket identity before/after.
raw_reviewed_docker() {
  local status
  verify_frozen_formal_docker_bin \
    && verify_frozen_docker_endpoint || return 126
  if env -i PATH="/usr/bin:/bin" HOME="/tmp" LANG=C LC_ALL=C \
    DOCKER_HOST="${FORMAL_DOCKER_HOST}" \
    "${FORMAL_DOCKER_BIN_REALPATH}" "$@"; then
    status=0
  else
    status=$?
  fi
  verify_frozen_formal_docker_bin \
    && verify_frozen_docker_endpoint || return 126
  return "${status}"
}

# Every lifecycle call additionally verifies the already-frozen daemon ID both
# before and after execution. A context switch cannot redirect one command.
docker() {
  local status
  [[ -n "${FORMAL_DOCKER_DAEMON_ID}" ]] || return 126
  verify_frozen_docker_daemon_id || return 126
  if raw_reviewed_docker "$@"; then
    status=0
  else
    status=$?
  fi
  verify_frozen_docker_daemon_id || return 126
  return "${status}"
}

freeze_docker_daemon_id() {
  FORMAL_DOCKER_DAEMON_ID="$(raw_reviewed_docker info --format '{{.ID}}')" \
    || return 1
  [[ "${FORMAL_DOCKER_DAEMON_ID}" \
    =~ ^[A-Za-z0-9][A-Za-z0-9_.:-]{2,127}$ ]]
}

verify_frozen_docker_daemon_id() {
  local actual
  [[ -n "${FORMAL_DOCKER_DAEMON_ID}" ]] || return 1
  actual="$(raw_reviewed_docker info --format '{{.ID}}')" || return 1
  [[ "${actual}" == "${FORMAL_DOCKER_DAEMON_ID}" ]]
}

freeze_formal_container_id() {
  local metadata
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

bind_reviewed_java_bin() {
  local metadata version_line status
  [[ "${MAIN_DIRECTORY_V82_EXPECTED_JAVA_BIN}" == /* \
    && "${MAIN_DIRECTORY_V82_EXPECTED_JAVA_BIN_SHA256}" \
      =~ ^[0-9a-f]{64}$ ]] || return 1
  metadata="$(JAVA_BIN_TO_BIND="${MAIN_DIRECTORY_V82_EXPECTED_JAVA_BIN}" \
    EXPECTED_JAVA_SHA="${MAIN_DIRECTORY_V82_EXPECTED_JAVA_BIN_SHA256}" \
    python3 -I - <<'PY'
import hashlib
import os
import stat

path = os.path.realpath(os.environ["JAVA_BIN_TO_BIND"])
if not os.path.isabs(path):
    raise SystemExit(1)
flags = os.O_RDONLY
if hasattr(os, "O_NOFOLLOW"):
    flags |= os.O_NOFOLLOW
descriptor = os.open(path, flags)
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
if actual != os.environ["EXPECTED_JAVA_SHA"]:
    raise SystemExit(1)
identity = ":".join(map(str, (
    info.st_dev, info.st_ino, info.st_size, info.st_mtime_ns,
    info.st_ctime_ns, info.st_uid, stat.S_IMODE(info.st_mode),
)))
print(path + "|" + actual + "|" + identity)
PY
  )" || return 1
  IFS='|' read -r JAVA_BIN JAVA_BIN_SHA256 JAVA_BIN_IDENTITY <<<"${metadata}"
  if version_line="$(env -i PATH="${SAFE_JAVA_PATH}" HOME="${SAFE_JAVA_HOME}" \
    LANG=C LC_ALL=C "${JAVA_BIN}" -version 2>&1 | sed -n '1p')"; then
    status=0
  else
    status=$?
  fi
  # This post-check must run even when java -version fails. Otherwise a
  # failed/replaced executable can escape the frozen-toolchain evidence under
  # `set -e` before its identity is re-read.
  verify_frozen_java_bin || return 1
  [[ "${status}" -eq 0 ]] || return "${status}"
  JAVA_VERSION="${version_line}"
  [[ "${JAVA_BIN}" == /* \
    && "${JAVA_BIN_SHA256}" == "${MAIN_DIRECTORY_V82_EXPECTED_JAVA_BIN_SHA256}" \
    && "${JAVA_BIN_IDENTITY}" =~ ^[0-9]+(:[0-9]+){6}$ \
    && "${version_line}" =~ ^(openjdk|java)[[:space:]]version[[:space:]]\"21\. ]]
}

verify_frozen_java_bin() {
  [[ -n "${JAVA_BIN}" && -n "${JAVA_BIN_SHA256}" \
    && -n "${JAVA_BIN_IDENTITY}" ]] || return 1
  JAVA_BIN_TO_VERIFY="${JAVA_BIN}" EXPECTED_JAVA_SHA="${JAVA_BIN_SHA256}" \
  EXPECTED_JAVA_IDENTITY="${JAVA_BIN_IDENTITY}" \
    python3 -I - <<'PY'
import hashlib
import os
import stat

path = os.environ["JAVA_BIN_TO_VERIFY"]
flags = os.O_RDONLY
if hasattr(os, "O_NOFOLLOW"):
    flags |= os.O_NOFOLLOW
descriptor = os.open(path, flags)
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
identity = ":".join(map(str, (
    info.st_dev, info.st_ino, info.st_size, info.st_mtime_ns,
    info.st_ctime_ns, info.st_uid, stat.S_IMODE(info.st_mode),
)))
raise SystemExit(0 if digest.hexdigest() == os.environ["EXPECTED_JAVA_SHA"]
    and identity == os.environ["EXPECTED_JAVA_IDENTITY"] else 1)
PY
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

is_private_directory() {
  local path="$1"
  [[ "${path}" == /* && -d "${path}" && ! -L "${path}" ]] || return 1
  DIR_TO_CHECK="${path}" python3 -I - <<'PY'
import os
import stat

info = os.lstat(os.environ["DIR_TO_CHECK"])
raise SystemExit(0 if (
    stat.S_ISDIR(info.st_mode)
    and info.st_uid == os.getuid()
    and info.st_mode & 0o077 == 0
) else 1)
PY
}

prepare_evidence() {
  [[ "${EVIDENCE_DIR}" == /* && ! -L "${EVIDENCE_DIR}" ]] || return 1
  if [[ ! -e "${EVIDENCE_DIR}" ]]; then
    mkdir -p -m 700 -- "${EVIDENCE_DIR}" || return 1
  fi
  is_private_directory "${EVIDENCE_DIR}" || return 1
  [[ ! -e "${SUMMARY_FILE}" && ! -L "${SUMMARY_FILE}" ]] || return 1
}

ensure_summary_destination() {
  prepare_evidence \
    && [[ ! -e "${SUMMARY_TEMP_FILE}" && ! -L "${SUMMARY_TEMP_FILE}" ]]
}

source_tree_sha256() {
  SOURCE_ROOT="${ROOT_DIR}" python3 -I - <<'PY'
import hashlib
import os
from pathlib import Path

root = Path(os.environ["SOURCE_ROOT"]).resolve()
backend = root / "backend"
paths = []
for path in backend.rglob("*"):
    if not path.is_file() or path.is_symlink():
        continue
    relative = path.relative_to(root)
    if "target" in relative.parts:
        continue
    if path.name == "pom.xml" or "src" in relative.parts:
        paths.append(path)
digest = hashlib.sha256()
for path in sorted(paths, key=lambda item: item.relative_to(root).as_posix()):
    relative = path.relative_to(root).as_posix().encode()
    file_hash = hashlib.sha256(path.read_bytes()).hexdigest().encode()
    digest.update(relative + b"\0" + file_hash + b"\0")
print(digest.hexdigest())
PY
}

file_sha256() {
  [[ "$1" == /* && -f "$1" && ! -L "$1" ]] || return 1
  shasum -a 256 "$1" | awk '{print $1}'
}

bind_clean_gate_inputs() {
  local dirty
  dirty="$(git -C "${ROOT_DIR}" status --porcelain=v1 --untracked-files=all)" \
    || return 1
  [[ -z "${dirty}" ]] || return 1
  HTTP_GATE_SHA256="$(file_sha256 "${HTTP_GATE_FILE}")" || return 1
  HTTP_CONTRACT_SHA256="$(file_sha256 "${HTTP_CONTRACT_FILE}")" || return 1
  [[ "${HTTP_GATE_SHA256}" =~ ^[0-9a-f]{64}$ \
    && "${HTTP_CONTRACT_SHA256}" =~ ^[0-9a-f]{64}$ ]]
}

resolve_mysql_image() {
  local metadata
  metadata="$(docker image inspect "${MYSQL_IMAGE}" 2>/dev/null \
    | IMAGE_REF_VALUE="${MYSQL_IMAGE}" python3 -I -c '
import json, os, re, sys
images = json.load(sys.stdin)
if len(images) != 1:
    raise SystemExit(1)
image = images[0]
image_id = image.get("Id", "")
digests = sorted(image.get("RepoDigests") or [])
if re.fullmatch(r"sha256:[0-9a-f]{64}", image_id) is None or not digests:
    raise SystemExit(1)
if any(re.fullmatch(r"[^@\s]+@sha256:[0-9a-f]{64}", item) is None for item in digests):
    raise SystemExit(1)
reference = os.environ["IMAGE_REF_VALUE"].split("@", 1)[0]
tail = reference.rsplit("/", 1)[-1]
repository = reference.rsplit(":", 1)[0] if ":" in tail else reference
matching = [item for item in digests if item.split("@", 1)[0] == repository]
if len(matching) != 1:
    raise SystemExit(1)
print(image_id + "|" + matching[0])
')" || return 1
  IFS='|' read -r MYSQL_IMAGE_ID MYSQL_IMAGE_REPO_DIGEST <<<"${metadata}"
  [[ "${MYSQL_IMAGE_ID}" =~ ^sha256:[0-9a-f]{64}$ \
    && "${MYSQL_IMAGE_REPO_DIGEST}" =~ @sha256:[0-9a-f]{64}$ ]]
}

freeze_and_verify_build_manifest() {
  local metadata
  is_private_regular "${BUILD_MANIFEST}" || return 1
  [[ ! -e "${FROZEN_BUILD_MANIFEST}" && ! -L "${FROZEN_BUILD_MANIFEST}" ]] \
    || return 1
  BUILD_GENERATOR_SHA256="$(file_sha256 "${BUILD_MANIFEST_GENERATOR_FILE}")" \
    || return 1
  BUILD_GENERATOR_CONTRACT_SHA256="$(file_sha256 "${BUILD_MANIFEST_CONTRACT_FILE}")" \
    || return 1
  MAVEN_WRAPPER_SHA256="$(file_sha256 "${MAVEN_WRAPPER_FILE}")" || return 1
  MAVEN_WRAPPER_PROPERTIES_SHA256="$(file_sha256 "${MAVEN_WRAPPER_PROPERTIES_FILE}")" \
    || return 1
  metadata="$(MANIFEST_TO_CHECK="${BUILD_MANIFEST}" \
  FROZEN_MANIFEST_TARGET="${FROZEN_BUILD_MANIFEST}" \
  MANIFEST_JAR_PATH="${APP_JAR}" JAR_TO_CHECK="${FROZEN_APP_JAR}" \
  MIGRATION_TO_CHECK="${ROOT_DIR}/backend/delivery-app/src/main/resources/db/migration/V82__legacy_directory_projection.sql" \
  EXPECTED_SOURCE_SHA="${CURRENT_SOURCE_SHA256}" \
  EXPECTED_JAR_SHA="${CANDIDATE_JAR_SHA256}" \
  EXPECTED_GIT_HEAD="${GIT_HEAD}" EXPECTED_JAVA_REALPATH="${JAVA_BIN}" \
  EXPECTED_JAVA_SHA="${JAVA_BIN_SHA256}" EXPECTED_JAVA_VERSION="${JAVA_VERSION}" \
  EXPECTED_MVNW_SHA="${MAVEN_WRAPPER_SHA256}" \
  EXPECTED_WRAPPER_PROPERTIES_SHA="${MAVEN_WRAPPER_PROPERTIES_SHA256}" \
  EXPECTED_GENERATOR_SHA="${BUILD_GENERATOR_SHA256}" \
  EXPECTED_GENERATOR_CONTRACT_SHA="${BUILD_GENERATOR_CONTRACT_SHA256}" \
  python3 -I - <<'PY'
import hashlib
import json
import os
import re
import stat
import zipfile
from pathlib import Path

manifest_path = Path(os.environ["MANIFEST_TO_CHECK"])
frozen_manifest_path = Path(os.environ["FROZEN_MANIFEST_TARGET"])
jar_path = Path(os.environ["JAR_TO_CHECK"]).resolve()
manifest_jar_path = Path(os.environ["MANIFEST_JAR_PATH"]).resolve()
migration_path = Path(os.environ["MIGRATION_TO_CHECK"])
flags = os.O_RDONLY
if hasattr(os, "O_NOFOLLOW"):
    flags |= os.O_NOFOLLOW
source_fd = os.open(manifest_path, flags)
try:
    source_info = os.fstat(source_fd)
    if not stat.S_ISREG(source_info.st_mode) or source_info.st_uid != os.getuid() \
            or stat.S_IMODE(source_info.st_mode) & 0o077:
        raise SystemExit(1)
    blocks = []
    while True:
        block = os.read(source_fd, 1024 * 1024)
        if not block:
            break
        blocks.append(block)
finally:
    os.close(source_fd)
content = b"".join(blocks)
manifest_sha = hashlib.sha256(content).hexdigest()
manifest = json.loads(content.decode("utf-8"))

target_flags = os.O_WRONLY | os.O_CREAT | os.O_EXCL
if hasattr(os, "O_NOFOLLOW"):
    target_flags |= os.O_NOFOLLOW
target_fd = os.open(frozen_manifest_path, target_flags, 0o400)
published = False
try:
    view = memoryview(content)
    while view:
        written = os.write(target_fd, view)
        if written <= 0:
            raise SystemExit(1)
        view = view[written:]
    os.fsync(target_fd)
finally:
    os.close(target_fd)
os.chmod(frozen_manifest_path, 0o400)
target_info = os.lstat(frozen_manifest_path)
if not stat.S_ISREG(target_info.st_mode) or target_info.st_uid != os.getuid() \
        or stat.S_IMODE(target_info.st_mode) != 0o400:
    raise SystemExit(1)
directory_fd = os.open(frozen_manifest_path.parent, os.O_RDONLY)
try:
    os.fsync(directory_fd)
finally:
    os.close(directory_fd)

expected_keys = {
    "schemaVersion", "gitHead", "sourceSha256", "jarPath", "jarSha256",
    "migrationSha256", "jarMigrationSha256", "mavenResult",
    "repositoryPolicy", "generatorSha256", "generatorContractSha256",
    "toolchain", "testReportsSha256", "testSummary", "requiredGateSuites"
}
def require(condition):
    if not condition:
        raise SystemExit(1)

require(set(manifest) == expected_keys)
require(manifest["schemaVersion"] == "MAIN_DIRECTORY_V82_BUILD_V2")
require(manifest["mavenResult"] == "PASS")
require(manifest["repositoryPolicy"] == "PRIVATE_EPHEMERAL")
require(manifest["generatorSha256"] == os.environ["EXPECTED_GENERATOR_SHA"])
require(manifest["generatorContractSha256"]
        == os.environ["EXPECTED_GENERATOR_CONTRACT_SHA"])
toolchain = manifest["toolchain"]
require(set(toolchain) == {
    "javaBinRealpath", "javaBinSha256", "javaVersion",
    "mavenWrapperSha256", "mavenWrapperPropertiesSha256",
    "mavenVersion", "mavenJavaVersion",
})
require(toolchain["javaBinRealpath"] == os.environ["EXPECTED_JAVA_REALPATH"])
require(toolchain["javaBinSha256"] == os.environ["EXPECTED_JAVA_SHA"])
require(toolchain["javaVersion"] == os.environ["EXPECTED_JAVA_VERSION"])
require(toolchain["mavenWrapperSha256"] == os.environ["EXPECTED_MVNW_SHA"])
require(toolchain["mavenWrapperPropertiesSha256"]
        == os.environ["EXPECTED_WRAPPER_PROPERTIES_SHA"])
require(toolchain["mavenVersion"] == "3.9.9")
require(re.fullmatch(r"21(?:\..*)?", toolchain["mavenJavaVersion"]) is not None)
require(set(manifest["testSummary"]) == {
    "tests", "passed", "failures", "errors", "skipped", "reportFiles"
})
require(isinstance(manifest["testSummary"]["tests"], int))
require(manifest["testSummary"]["tests"] > 0)
require(manifest["testSummary"]["failures"] == 0)
require(manifest["testSummary"]["errors"] == 0)
require(manifest["testSummary"]["passed"] + manifest["testSummary"]["skipped"]
        == manifest["testSummary"]["tests"])
require(manifest["testSummary"]["reportFiles"] > 0)
require(re.fullmatch(r"[0-9a-f]{64}", manifest["testReportsSha256"]) is not None)
required_gate_suites = (
    "com.zhuoyu.delivery.app.MainDirectoryV82BuildManifestScriptContractTest",
    "com.zhuoyu.delivery.app.MainDirectoryV82HttpScriptContractTest",
    "com.zhuoyu.delivery.app.MainDirectoryV82IsolatedScriptContractTest",
    "com.zhuoyu.delivery.app.MainDirectoryV82CandidateWorkerIsolationConfigurationTest",
    "com.zhuoyu.delivery.datasteward.CandidateDirectoryWorkerProfileTest",
    "com.zhuoyu.delivery.collaboration.messaging.MessageNotificationDeliveryWorkerProfileTest",
    "com.zhuoyu.delivery.visualization.orchestration.BlenderConversionWorkerProfileTest",
    "com.zhuoyu.delivery.datasteward.asset.application.AssetNasScanPatrolWorkerTest",
)
gate_suites = manifest["requiredGateSuites"]
require(isinstance(gate_suites, list) and len(gate_suites) == 8)
require([suite.get("name") for suite in gate_suites] == list(required_gate_suites))
for suite in gate_suites:
    require(set(suite) == {"name", "tests", "passed", "skipped"})
    require(isinstance(suite["tests"], int) and suite["tests"] > 0)
    require(isinstance(suite["passed"], int) and suite["passed"] > 0)
    require(isinstance(suite["skipped"], int) and suite["skipped"] >= 0)
    require(suite["passed"] + suite["skipped"] == suite["tests"])
require(manifest["gitHead"] == os.environ["EXPECTED_GIT_HEAD"])
require(manifest["sourceSha256"] == os.environ["EXPECTED_SOURCE_SHA"])
require(Path(manifest["jarPath"]).resolve() == manifest_jar_path)
require(manifest["jarSha256"] == os.environ["EXPECTED_JAR_SHA"])
with zipfile.ZipFile(jar_path) as archive:
    jar_migration = archive.read(
        "BOOT-INF/classes/db/migration/V82__legacy_directory_projection.sql"
    )
source_migration = migration_path.read_bytes()
require(jar_migration == source_migration)
require(hashlib.sha256(source_migration).hexdigest() == manifest["migrationSha256"])
require(hashlib.sha256(jar_migration).hexdigest()
        == manifest["jarMigrationSha256"])
print(manifest_sha)
PY
  )" || {
    rm -f -- "${FROZEN_BUILD_MANIFEST}" 2>/dev/null || true
    return 1
  }
  BUILD_MANIFEST_SHA256="${metadata}"
  [[ "${BUILD_MANIFEST_SHA256}" =~ ^[0-9a-f]{64}$ ]]
}

verify_build_manifest() {
  [[ -f "${APP_JAR}" && ! -L "${APP_JAR}" ]] || return 1
  freeze_candidate_jar || return 1
  CURRENT_SOURCE_SHA256="$(source_tree_sha256)" || return 1
  GIT_HEAD="$(git -C "${ROOT_DIR}" rev-parse HEAD)" || return 1
  CANDIDATE_JAR_SHA256="$(shasum -a 256 "${FROZEN_APP_JAR}" | awk '{print $1}')" \
    || return 1
  [[ "${CURRENT_SOURCE_SHA256}" =~ ^[0-9a-f]{64}$ \
    && "${CANDIDATE_JAR_SHA256}" =~ ^[0-9a-f]{64}$ \
    && "${GIT_HEAD}" =~ ^[0-9a-f]{40}$ ]] || return 1
  freeze_and_verify_build_manifest || return 1
  BUILD_STATE="BUILD_VERIFIED"
}

freeze_candidate_jar() {
  [[ ! -e "${FROZEN_APP_JAR}" && ! -L "${FROZEN_APP_JAR}" ]] || return 1
  cp -- "${APP_JAR}" "${FROZEN_APP_JAR}" || return 1
  chmod 400 "${FROZEN_APP_JAR}" || return 1
  [[ -f "${FROZEN_APP_JAR}" && ! -L "${FROZEN_APP_JAR}" ]] || return 1
}

verify_frozen_inputs_unchanged() {
  local current_source current_git current_jar current_manifest current_gate
  local current_contract mode manifest_mode helper_mode helper_sha
  local current_generator current_generator_contract current_mvnw
  local current_wrapper_properties
  [[ -f "${FROZEN_APP_JAR}" && ! -L "${FROZEN_APP_JAR}" ]] || return 1
  mode="$(stat -f '%Lp' "${FROZEN_APP_JAR}" 2>/dev/null || stat -c '%a' "${FROZEN_APP_JAR}")" || return 1
  [[ "${mode}" == "400" ]] || return 1
  current_source="$(source_tree_sha256)" || return 1
  current_git="$(git -C "${ROOT_DIR}" rev-parse HEAD)" || return 1
  current_jar="$(shasum -a 256 "${FROZEN_APP_JAR}" | awk '{print $1}')" || return 1
  [[ -f "${FROZEN_BUILD_MANIFEST}" && ! -L "${FROZEN_BUILD_MANIFEST}" ]] \
    || return 1
  manifest_mode="$(stat -f '%Lp' "${FROZEN_BUILD_MANIFEST}" 2>/dev/null \
    || stat -c '%a' "${FROZEN_BUILD_MANIFEST}")" || return 1
  [[ "${manifest_mode}" == "400" ]] || return 1
  current_manifest="$(shasum -a 256 "${FROZEN_BUILD_MANIFEST}" | awk '{print $1}')" \
    || return 1
  current_gate="$(file_sha256 "${HTTP_GATE_FILE}")" || return 1
  current_contract="$(file_sha256 "${HTTP_CONTRACT_FILE}")" || return 1
  current_generator="$(file_sha256 "${BUILD_MANIFEST_GENERATOR_FILE}")" || return 1
  current_generator_contract="$(file_sha256 "${BUILD_MANIFEST_CONTRACT_FILE}")" \
    || return 1
  current_mvnw="$(file_sha256 "${MAVEN_WRAPPER_FILE}")" || return 1
  current_wrapper_properties="$(file_sha256 "${MAVEN_WRAPPER_PROPERTIES_FILE}")" \
    || return 1
  verify_frozen_java_bin || return 1
  if [[ -e "${FROZEN_FORMAL_HELPER}" || -n "${FORMAL_BEFORE}" ]]; then
    [[ -f "${FROZEN_FORMAL_HELPER}" && ! -L "${FROZEN_FORMAL_HELPER}" ]] || return 1
    helper_mode="$(stat -f '%Lp' "${FROZEN_FORMAL_HELPER}" 2>/dev/null \
      || stat -c '%a' "${FROZEN_FORMAL_HELPER}")" || return 1
    [[ "${helper_mode}" == "500" ]] || return 1
    helper_sha="$(shasum -a 256 "${FROZEN_FORMAL_HELPER}" | awk '{print $1}')" || return 1
    [[ "${helper_sha}" == "${FORMAL_READONLY_HELPER_SHA256}" ]] || return 1
  fi
  if [[ -e "${FROZEN_FORMAL_CONFIG}" || -n "${FORMAL_BEFORE}" ]]; then
    verify_frozen_formal_config || return 1
    verify_frozen_formal_docker_bin || return 1
  fi
  [[ "${current_source}" == "${CURRENT_SOURCE_SHA256}"
    && "${current_git}" == "${GIT_HEAD}"
    && "${current_jar}" == "${CANDIDATE_JAR_SHA256}"
    && "${current_manifest}" == "${BUILD_MANIFEST_SHA256}"
    && "${current_gate}" == "${HTTP_GATE_SHA256}"
    && "${current_contract}" == "${HTTP_CONTRACT_SHA256}"
    && "${current_generator}" == "${BUILD_GENERATOR_SHA256}"
    && "${current_generator_contract}" == "${BUILD_GENERATOR_CONTRACT_SHA256}"
    && "${current_mvnw}" == "${MAVEN_WRAPPER_SHA256}"
    && "${current_wrapper_properties}" == "${MAVEN_WRAPPER_PROPERTIES_SHA256}" ]]
}

write_state_file() {
  {
    printf 'run_id=%s\n' "${RUN_ID}"
    printf 'container=%s\n' "${CONTAINER}"
    printf 'container_id=%s\n' "${RECORDED_CONTAINER_ID}"
    printf 'candidate_db=%s\n' "${CANDIDATE_DB}"
    printf 'candidate_user=%s\n' "${CANDIDATE_USER}"
    printf 'candidate_port=%s\n' "${CANDIDATE_PORT}"
  } >"${STATE_FILE}"
  chmod 600 "${STATE_FILE}"
}

write_state() {
  [[ ! -e "${RUNTIME_DIR}" ]] || die "运行目录已存在，拒绝复用"
  mkdir -m 700 -- "${RUNTIME_DIR}"
  write_state_file
}

state_matches_run() {
  [[ -f "${STATE_FILE}" && ! -L "${STATE_FILE}" ]] || return 1
  STATE_TO_CHECK="${STATE_FILE}" \
  EXPECTED_RUN_ID="${RUN_ID}" \
  EXPECTED_CONTAINER="${CONTAINER}" \
  EXPECTED_CONTAINER_ID="${RECORDED_CONTAINER_ID}" \
  EXPECTED_DB="${CANDIDATE_DB}" \
  EXPECTED_USER="${CANDIDATE_USER}" \
  EXPECTED_PORT="${CANDIDATE_PORT}" python3 -I - <<'PY'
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
    "candidate_db": os.environ["EXPECTED_DB"],
    "candidate_user": os.environ["EXPECTED_USER"],
    "candidate_port": os.environ["EXPECTED_PORT"],
}
raise SystemExit(0 if values == expected else 1)
PY
}

state_allows_container_recovery() {
  [[ -f "${STATE_FILE}" && ! -L "${STATE_FILE}" ]] || return 1
  STATE_TO_CHECK="${STATE_FILE}" EXPECTED_RUN_ID="${RUN_ID}" \
  EXPECTED_CONTAINER="${CONTAINER}" EXPECTED_CONTAINER_ID="${RECORDED_CONTAINER_ID}" \
  EXPECTED_DB="${CANDIDATE_DB}" EXPECTED_USER="${CANDIDATE_USER}" \
  EXPECTED_PORT="${CANDIDATE_PORT}" python3 -I - <<'PY'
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
    "candidate_db": os.environ["EXPECTED_DB"],
    "candidate_user": os.environ["EXPECTED_USER"],
    "candidate_port": os.environ["EXPECTED_PORT"],
}
container_id = values.pop("container_id", None)
valid_id = container_id in ("", os.environ["EXPECTED_CONTAINER_ID"])
raise SystemExit(0 if values == expected and valid_id else 1)
PY
}

cidfile_matches() {
  local value extra
  is_private_regular "${CONTAINER_ID_FILE}" || return 1
  IFS= read -r value <"${CONTAINER_ID_FILE}" || return 1
  extra="$(sed -n '2,$p' "${CONTAINER_ID_FILE}")" || return 1
  [[ -z "${extra}" && "${value}" =~ ^[0-9a-f]{64}$
    && "${value}" == "${RECORDED_CONTAINER_ID}" ]]
}

recover_recorded_container_id() {
  local value
  [[ -z "${RECORDED_CONTAINER_ID}" ]] || return 0
  is_private_regular "${CONTAINER_ID_FILE}" || return 1
  IFS= read -r value <"${CONTAINER_ID_FILE}" || return 1
  [[ "${value}" =~ ^[0-9a-f]{64}$ ]] || return 1
  RECORDED_CONTAINER_ID="${value}"
  cidfile_matches
}

classify_container_inspect() {
  local status="$1" output="$2"
  if [[ "${status}" -eq 0 ]]; then
    printf 'EXISTS'
    return 0
  fi
  if [[ "${status}" -eq 1 && "${output}" == *"No such object"* ]]; then
    printf 'ABSENT'
  else
    printf 'UNKNOWN'
  fi
}

container_state_for() {
  local target="$1" output status
  if output="$(docker inspect "${target}" 2>&1)"; then
    status=0
  else
    status=$?
  fi
  classify_container_inspect "${status}" "${output}"
}

container_state() {
  container_state_for "${CONTAINER}"
}

actual_container_id() {
  docker inspect "${CONTAINER}" --format '{{.Id}}' 2>/dev/null
}

owned_container() {
  local actual_id
  cidfile_matches || return 1
  actual_id="$(actual_container_id)" || return 1
  [[ -n "${RECORDED_CONTAINER_ID}"
    && "${actual_id}" == "${RECORDED_CONTAINER_ID}"
    && "$(docker inspect "${CONTAINER}" --format '{{.Image}}' 2>/dev/null)" == "${MYSQL_IMAGE_ID}"
    && "$(docker inspect "${CONTAINER}" --format "{{index .Config.Labels \"${CONTAINER_LABEL_KEY}\"}}" 2>/dev/null)" == "${RUN_ID}"
    && "$(docker inspect "${CONTAINER}" --format "{{index .Config.Labels \"${CONTAINER_PURPOSE_KEY}\"}}" 2>/dev/null)" == "${CONTAINER_PURPOSE}" ]]
}

listener_pids() {
  lsof -nP -tiTCP:"$1" -sTCP:LISTEN 2>/dev/null | sort -u || true
}

listener_pid() {
  local pids
  pids="$(listener_pids "$1")"
  [[ "${pids}" =~ ^[1-9][0-9]*$ ]] || return 1
  printf '%s' "${pids}"
}

assert_loopback_listener() {
  local pid="$1" endpoints
  endpoints="$(lsof -nP -a -p "${pid}" -iTCP:"${CANDIDATE_PORT}" -sTCP:LISTEN -Fn 2>/dev/null \
    | sed -n 's/^n//p')" || return 1
  ENDPOINTS_TO_CHECK="${endpoints}" EXPECTED_PORT="${CANDIDATE_PORT}" python3 -I - <<'PY'
import os

values = [line for line in os.environ["ENDPOINTS_TO_CHECK"].splitlines() if line]
expected = f"127.0.0.1:{os.environ['EXPECTED_PORT']}"
raise SystemExit(0 if values == [expected] else 1)
PY
}

candidate_pid_owned() {
  local pid="${1:-}"
  [[ "${pid}" =~ ^[1-9][0-9]*$ ]] || return 1
  kill -0 "${pid}" >/dev/null 2>&1 || return 1
  PID_TO_CHECK="${pid}" EXPECTED_JAR="${FROZEN_APP_JAR}" \
  EXPECTED_CONFIG="${CONFIG_FILE}" EXPECTED_START="${CANDIDATE_START_TOKEN}" \
  python3 -I - <<'PY'
import os
import shlex
import subprocess

try:
    pid = os.environ["PID_TO_CHECK"]
    command = subprocess.check_output(["ps", "-p", pid, "-o", "command="], text=True).strip()
    started = subprocess.check_output(["ps", "-p", pid, "-o", "lstart="], text=True).strip()
    tokens = shlex.split(command)
    jar = os.path.realpath(tokens[tokens.index("-jar") + 1])
    expected_jar = os.path.realpath(os.environ["EXPECTED_JAR"])
    expected_config = "--spring.config.location=classpath:/application.yml,file:" + os.environ["EXPECTED_CONFIG"]
    valid = (
        jar == expected_jar
        and expected_config in tokens
        and started == os.environ["EXPECTED_START"]
    )
    raise SystemExit(0 if valid else 1)
except Exception:
    raise SystemExit(1)
PY
}

assert_candidate_environment_clean() {
  local pid="$1"
  PID_TO_CHECK="${pid}" python3 -I - <<'PY'
import os
import re
import subprocess

text = subprocess.check_output(
    ["ps", "eww", "-p", os.environ["PID_TO_CHECK"], "-o", "command="],
    text=True,
)
blocked = re.compile(
    r"(?:^|\s)(?:SPRING_[A-Z0-9_]*|DELIVERY_[A-Z0-9_]*|JAVA_[A-Z0-9_]*|"
    r"JDK_JAVA_OPTIONS|_JAVA_OPTIONS|SERVER_PORT)="
)
raise SystemExit(1 if blocked.search(text) else 0)
PY
}

stop_candidate() {
  local pid="${CANDIDATE_PID:-}"
  [[ -n "${pid}" ]] || return 0
  if ! kill -0 "${pid}" >/dev/null 2>&1; then
    CANDIDATE_PID=""
    CANDIDATE_START_TOKEN=""
    return 0
  fi
  if ! candidate_pid_owned "${pid}"; then
    fail "拒绝停止所有权或启动时刻不匹配的候选 PID ${pid}"
    return 1
  fi
  kill "${pid}" >/dev/null 2>&1 || return 1
  local attempt
  for attempt in {1..60}; do
    if ! kill -0 "${pid}" >/dev/null 2>&1; then
      CANDIDATE_PID=""
      CANDIDATE_START_TOKEN=""
      return 0
    fi
    sleep 0.25
  done
  candidate_pid_owned "${pid}" || return 1
  kill -9 "${pid}" >/dev/null 2>&1 || return 1
  CANDIDATE_PID=""
  CANDIDATE_START_TOKEN=""
}

generate_private_inputs() {
  ROOT_PASSWORD="$(openssl rand -hex 24)"
  CANDIDATE_PASSWORD="$(openssl rand -hex 24)"
  JWT_SECRET="$(openssl rand -hex 32)"
  SEED_USERNAME="seed.disabled.${SHORT_ID}.$(openssl rand -hex 4)"
  SEED_PASSWORD="$(openssl rand -hex 24)"
  TEST_ACCOUNT_PASSWORD="$(openssl rand -hex 24)"
  ACCESS_TOKEN="directory-http-${RUN_ID}-$(openssl rand -hex 24)"
  REFRESH_TOKEN="directory-http-refresh-${RUN_ID}-$(openssl rand -hex 24)"
  {
    printf '%s\n' "${ROOT_PASSWORD}" "${CANDIDATE_PASSWORD}" "${JWT_SECRET}"
    printf '%s\n' "${SEED_PASSWORD}" "${TEST_ACCOUNT_PASSWORD}"
    printf '%s\n' "${ACCESS_TOKEN}" "${REFRESH_TOKEN}"
  } >"${SECRETS_FILE}"
  chmod 600 "${SECRETS_FILE}"
  : >"${LOG_FILE}"
  chmod 600 "${LOG_FILE}"
  printf 'MYSQL_ROOT_PASSWORD=%s\n' "${ROOT_PASSWORD}" >"${MYSQL_ENV_FILE}"
  chmod 600 "${MYSQL_ENV_FILE}"
  cat >"${BASE_CURL_CONFIG}" <<'EOF'
silent
show-error
connect-timeout = 3
max-time = 30
EOF
  chmod 600 "${BASE_CURL_CONFIG}"
  {
    cat "${BASE_CURL_CONFIG}"
    printf 'header = "Authorization: Bearer %s"\n' "${ACCESS_TOKEN}"
  } >"${AUTH_CURL_CONFIG}"
  chmod 600 "${AUTH_CURL_CONFIG}"
}

write_candidate_config() {
  local projection_enabled="$1" web_type="$2"
  cat >"${CONFIG_FILE}" <<EOF
server.address=127.0.0.1
server.port=${CANDIDATE_PORT}
spring.main.web-application-type=${web_type}
spring.main.lazy-initialization=false
spring.main.banner-mode=off
spring.profiles.active=main-directory-v82-candidate
spring.datasource.url=jdbc:mysql://127.0.0.1:${DB_PORT}/${CANDIDATE_DB}?useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=UTC&characterEncoding=utf8
spring.datasource.username=${CANDIDATE_USER}
spring.datasource.password=${CANDIDATE_PASSWORD}
spring.flyway.enabled=true
spring.flyway.target=82
spring.flyway.clean-disabled=true
spring.flyway.validate-on-migrate=true
spring.task.scheduling.enabled=false
spring.task.scheduling.pool.size=1
spring.task.scheduling.thread-name-prefix=main-directory-v82-scheduling-
delivery.security.jwt.secret=${JWT_SECRET}
delivery.asset.job-worker.enabled=false
delivery.asset.nas-scan-patrol.enabled=false
delivery.notification.data-steward.enabled=false
delivery.directory.projection.enabled=${projection_enabled}
delivery.directory.projection.candidate-worker-isolation.enabled=${projection_enabled}
delivery.directory.projection.initial-delay-ms=200
delivery.directory.projection.fixed-delay-ms=200
delivery.directory.projection.batch-size=2
delivery.directory.projection.automatic-project-limit=1
delivery.directory.projection.lease-duration-ms=30000
delivery.directory.projection.retry-delay-ms=200
delivery.storage.objectification.queue-worker.enabled=false
delivery.storage.objectification.integrity-sweep.enabled=false
delivery.storage.high-confidence-governance.auto-apply-enabled=false
delivery.storage.minio.enabled=false
delivery.storage.s3-compatible.enabled=false
delivery.storage.read-policy.object-first-enabled=true
delivery.storage.read-policy.nas-fallback-enabled=false
delivery.mobile.enabled=true
delivery.mobile.development-password-login.enabled=false
delivery.mobile.registration.enabled=false
delivery.mobile.upload.enabled=false
delivery.mobile.viewer.enabled=false
delivery.collaboration.viewer-enabled=false
delivery.collaboration.business-writes-enabled=false
delivery.collaboration.model-mutations-enabled=false
delivery.collaboration.asset-share-enabled=false
delivery.collaboration.model-upload.enabled=false
delivery.collaboration.model-upload-cleanup.enabled=false
delivery.collaboration.legacy-file-access.enabled=false
delivery.collaboration.messaging.notifications.enabled=false
delivery.collaboration.messaging.notifications.worker-enabled=false
delivery.visualization.blender.enabled=false
bim.blender.enabled=false
delivery.bim-lw.activation.worker=false
delivery.bim-lw.activation.retry=false
delivery.remote-download.enabled=false
delivery.feishu.bitable.enabled=false
EOF
  chmod 600 "${CONFIG_FILE}"
  is_private_regular "${CONFIG_FILE}"
}

capture_http() {
  local name="$1" auth_mode="$2" url="$3"
  shift 3
  local config_file="${BASE_CURL_CONFIG}"
  [[ "${auth_mode}" == "auth" ]] && config_file="${AUTH_CURL_CONFIG}"
  HTTP_BODY_FILE="${RUNTIME_DIR}/${name}.body"
  HTTP_HEADERS_FILE="${RUNTIME_DIR}/${name}.headers"
  HTTP_STATUS_FILE="${RUNTIME_DIR}/${name}.status"
  if ! curl --config "${config_file}" \
    --dump-header "${HTTP_HEADERS_FILE}" \
    --output "${HTTP_BODY_FILE}" \
    --write-out '%{http_code}' \
    "$@" "${url}" >"${HTTP_STATUS_FILE}"; then
    return 1
  fi
  chmod 600 "${HTTP_BODY_FILE}" "${HTTP_HEADERS_FILE}" "${HTTP_STATUS_FILE}"
  HTTP_STATUS="$(tr -d '\r\n' <"${HTTP_STATUS_FILE}")"
  [[ "${HTTP_STATUS}" =~ ^[0-9]{3}$ ]]
}

assert_headers_allowlist() {
  local headers="$1"
  HEADERS_TO_CHECK="${headers}" python3 -I - <<'PY'
import os
from pathlib import Path

allowed = {
    "cache-control", "connection", "content-length", "content-type", "date",
    "expires", "keep-alive", "pragma", "transfer-encoding", "vary",
    "x-content-type-options", "x-frame-options", "x-xss-protection",
    "referrer-policy", "cross-origin-opener-policy",
    "cross-origin-resource-policy", "permissions-policy"
}
lines = Path(os.environ["HEADERS_TO_CHECK"]).read_text(errors="replace")
for raw in lines.splitlines():
    line = raw.strip("\r")
    if not line or line.startswith("HTTP/"):
        continue
    if line[:1].isspace():
        raise SystemExit(1)
    name, separator, _ = line.partition(":")
    if not separator or name.lower() not in allowed:
        raise SystemExit(1)
PY
}

assert_sensitive_free_artifact() {
  local body="$1" headers="$2"
  BODY_TO_CHECK="${body}" HEADERS_TO_CHECK="${headers}" \
  SECRETS_TO_CHECK="${SECRETS_FILE}" python3 -I - <<'PY'
import os
import re
from pathlib import Path

text = (
    Path(os.environ["BODY_TO_CHECK"]).read_text(errors="replace")
    + "\n"
    + Path(os.environ["HEADERS_TO_CHECK"]).read_text(errors="replace")
)
lower = text.lower()
blocked = (
    "jdbc:mysql", "/srv/company/project", "/volumes/", "/users/",
    "smb://", "nas://", "storage_uri", "storageuri", "storage_key",
    "storagekey", "object_key", "objectkey", '"bucket"', "access_key",
    "accesskey", "secret_key", "secretkey", "authorization: bearer"
)
if any(value in lower for value in blocked):
    raise SystemExit(1)
for secret in Path(os.environ["SECRETS_TO_CHECK"]).read_text().splitlines():
    if secret and secret in text:
        raise SystemExit(1)
if re.search(r"(?i)(password|secret|token)\s*[:=]\s*[^\s,}\"]{8,}", text):
    raise SystemExit(1)
PY
}

assert_response_allowlist() {
  local body="$1" schema="$2"
  BODY_TO_CHECK="${body}" RESPONSE_SCHEMA="${schema}" python3 -I - <<'PY'
import json
import os
from pathlib import Path

raw = Path(os.environ["BODY_TO_CHECK"]).read_text(encoding="utf-8")
schema = os.environ["RESPONSE_SCHEMA"]
if schema == "error" and not raw.strip():
    raise SystemExit(0)
payload = json.loads(raw)

def exact(value, keys):
    if not isinstance(value, dict) or set(value) != set(keys):
        raise SystemExit(1)

if schema == "health":
    exact(payload, {"status", "groups"} if "groups" in payload else {"status"})
    if payload["status"] != "UP":
        raise SystemExit(1)
    raise SystemExit(0)

exact(payload, {"code", "message", "data", "traceId", "timestamp"})
if not isinstance(payload["code"], str) or not isinstance(payload["message"], str):
    raise SystemExit(1)
if not isinstance(payload["traceId"], str) or not payload["traceId"]:
    raise SystemExit(1)
if not isinstance(payload["timestamp"], str) or not payload["timestamp"]:
    raise SystemExit(1)
if schema == "error":
    if payload["code"] == "OK" or payload["data"] is not None:
        raise SystemExit(1)
    raise SystemExit(0)
if payload["code"] != "OK":
    raise SystemExit(1)

identity_keys = {
    "directoryId", "parentId", "fileId", "revisionId", "trashEntryId",
    "copyTaskId", "zipTaskId", "uploadSessionId"
}
access_keys = {
    "projectId", "identity", "resourceType", "lifecycleState",
    "storageState", "allowedActions"
}
entry_keys = {
    "access", "name", "extension", "mimeType", "sizeBytes",
    "revisionNumber", "modifiedAt", "hasChildren", "locationLabel"
}

def check_access(access):
    exact(access, access_keys)
    exact(access["identity"], identity_keys)
    if not isinstance(access["allowedActions"], list):
        raise SystemExit(1)

if schema == "browser":
    data = payload["data"]
    exact(data, {
        "projectId", "directoryId", "identityMode", "breadcrumbs", "items",
        "nextCursor", "hasMore", "total"
    })
    for crumb in data["breadcrumbs"]:
        exact(crumb, {"directoryId", "name"})
    for item in data["items"]:
        exact(item, entry_keys)
        check_access(item["access"])
elif schema == "detail":
    data = payload["data"]
    exact(data, {
        "access", "name", "extension", "mimeType", "fileKind", "sizeBytes",
        "revisionNumber", "versionLabel", "disciplineCode", "businessCategory",
        "createdAt", "modifiedAt", "createdByName", "modifiedByName",
        "locationLabel", "previewState", "modelState"
    })
    check_access(data["access"])
else:
    raise SystemExit(1)
PY
}

assert_http_artifact() {
  local label="$1" body="$2" headers="$3" status="$4" expected="$5" schema="$6"
  [[ ",${expected}," == *",${status},"* ]] || {
    fail "${label}: HTTP ${status} 不在允许状态 ${expected}"
    return 1
  }
  assert_headers_allowlist "${headers}" || {
    fail "${label}: 响应 headers 超出 allowlist"
    return 1
  }
  assert_sensitive_free_artifact "${body}" "${headers}" || {
    fail "${label}: body/headers 命中敏感信息扫描"
    return 1
  }
  assert_response_allowlist "${body}" "${schema}" || {
    fail "${label}: body 超出 ${schema} DTO allowlist"
    return 1
  }
  pass "${label}: status/body/headers allowlist 与敏感扫描通过"
}

wait_for_health() {
  local attempt
  for attempt in {1..240}; do
    if capture_http "candidate-health" noauth "${BASE_URL}/actuator/health" \
      && [[ "${HTTP_STATUS}" == "200" ]] \
      && assert_headers_allowlist "${HTTP_HEADERS_FILE}" \
      && assert_sensitive_free_artifact "${HTTP_BODY_FILE}" "${HTTP_HEADERS_FILE}" \
      && assert_response_allowlist "${HTTP_BODY_FILE}" health; then
      return 0
    fi
    sleep 0.5
  done
  return 1
}

verify_candidate_worker_isolation_marker() {
  local attempt
  [[ -f "${LOG_FILE}" && ! -L "${LOG_FILE}" ]] || return 1
  for attempt in {1..40}; do
    if [[ "$(grep -Fc 'MAIN_DIRECTORY_V82_DIRECTORY_ONLY_PROFILE_VERIFIED' \
      "${LOG_FILE}" || true)" == "1" ]]; then
      return 0
    fi
    candidate_pid_owned "${CANDIDATE_PID}" || return 1
    sleep 0.1
  done
  return 1
}

sanitize_candidate_log() {
  [[ -f "${LOG_FILE}" && ! -L "${LOG_FILE}" ]] || return 0
  ensure_summary_destination || return 1
  RAW_LOG="${LOG_FILE}" SANITIZED_LOG="${SANITIZED_LOG_FILE}" \
  SECRETS_TO_REDACT="${SECRETS_FILE}" python3 -I - <<'PY'
import os
import re
from pathlib import Path

raw = Path(os.environ["RAW_LOG"]).read_text(errors="replace")
for secret in Path(os.environ["SECRETS_TO_REDACT"]).read_text().splitlines():
    if secret:
        raw = raw.replace(secret, "<redacted>")
patterns = (
    (r"(?i)jdbc:mysql://[^\s]+", "<jdbc-redacted>"),
    (r"(?i)(?:nas|smb)://[^\s]+", "<storage-uri-redacted>"),
    (r"(?i)/srv/company/project[^\s]*", "<nas-path-redacted>"),
    (r"(?i)(password|secret|token)\s*[:=]\s*[^\s,}]+", r"\1=<redacted>"),
)
for pattern, replacement in patterns:
    raw = re.sub(pattern, replacement, raw)
target = Path(os.environ["SANITIZED_LOG"])
temp = target.with_name(target.name + ".tmp")
flags = os.O_WRONLY | os.O_CREAT | os.O_EXCL
if hasattr(os, "O_NOFOLLOW"):
    flags |= os.O_NOFOLLOW
descriptor = os.open(temp, flags, 0o600)
with os.fdopen(descriptor, "w", encoding="utf-8") as handle:
    handle.write(raw)
os.replace(temp, target)
os.chmod(target, 0o600)
PY
}

show_sanitized_tail() {
  sanitize_candidate_log || return 1
  [[ -f "${SANITIZED_LOG_FILE}" ]] || return 0
  tail -n 120 "${SANITIZED_LOG_FILE}" >&2
}

verify_candidate_java_process() {
  local pid="$1" command evidence
  [[ "${pid}" =~ ^[1-9][0-9]*$ ]] || return 1
  verify_frozen_java_bin || return 1
  command="$(ps -p "${pid}" -o command= 2>/dev/null)" || return 1
  evidence="$(CANDIDATE_PID_TO_VERIFY="${pid}" \
    CANDIDATE_COMMAND_TO_VERIFY="${command}" \
    EXPECTED_JAVA_REALPATH="${JAVA_BIN}" \
    EXPECTED_JAVA_SHA="${JAVA_BIN_SHA256}" \
    EXPECTED_JAVA_IDENTITY="${JAVA_BIN_IDENTITY}" python3 -I - <<'PY'
import ctypes
import hashlib
import os
import platform
import shlex
import stat

pid = int(os.environ["CANDIDATE_PID_TO_VERIFY"])
command = os.environ["CANDIDATE_COMMAND_TO_VERIFY"].strip()
tokens = shlex.split(command)
if not tokens:
    raise SystemExit(1)
expected = os.path.realpath(os.environ["EXPECTED_JAVA_REALPATH"])
command_executable = os.path.realpath(tokens[0])
system = platform.system()
if system == "Linux":
    proc_executable = f"/proc/{pid}/exe"
    actual = os.path.realpath(os.readlink(proc_executable))
    method = "proc-exe"
elif system == "Darwin":
    libproc = ctypes.CDLL("/usr/lib/libproc.dylib", use_errno=True)
    proc_pidpath = libproc.proc_pidpath
    proc_pidpath.argtypes = [ctypes.c_int, ctypes.c_void_p, ctypes.c_uint32]
    proc_pidpath.restype = ctypes.c_int
    buffer = ctypes.create_string_buffer(4096)
    size = proc_pidpath(pid, buffer, len(buffer))
    if size <= 0:
        raise SystemExit(1)
    actual = os.path.realpath(buffer.value.decode("utf-8"))
    method = "proc_pidpath"
else:
    # No command-line fallback: it proves only argv[0], not the executable
    # image the kernel actually attached to this PID.
    raise SystemExit(1)
if command_executable != expected or actual != expected:
    raise SystemExit(1)

flags = os.O_RDONLY
if hasattr(os, "O_NOFOLLOW"):
    flags |= os.O_NOFOLLOW
descriptor = os.open(actual, flags)
try:
    before = os.fstat(descriptor)
    if not stat.S_ISREG(before.st_mode) or before.st_mode & 0o022 \
            or before.st_mode & 0o111 == 0:
        raise SystemExit(1)
    digest = hashlib.sha256()
    while True:
        block = os.read(descriptor, 1024 * 1024)
        if not block:
            break
        digest.update(block)
    after = os.fstat(descriptor)
finally:
    os.close(descriptor)
before_identity = (
    before.st_dev, before.st_ino, before.st_size, before.st_mtime_ns,
    before.st_ctime_ns, before.st_uid, stat.S_IMODE(before.st_mode),
)
after_identity = (
    after.st_dev, after.st_ino, after.st_size, after.st_mtime_ns,
    after.st_ctime_ns, after.st_uid, stat.S_IMODE(after.st_mode),
)
identity = ":".join(map(str, before_identity))
actual_sha = digest.hexdigest()
if before_identity != after_identity \
        or actual_sha != os.environ["EXPECTED_JAVA_SHA"] \
        or identity != os.environ["EXPECTED_JAVA_IDENTITY"]:
    raise SystemExit(1)
command_sha = hashlib.sha256(command.encode()).hexdigest()
print("|".join((method, actual, actual_sha, identity, command_sha)))
PY
  )" || return 1
  verify_frozen_java_bin || return 1
  local method executable executable_sha executable_identity command_sha
  IFS='|' read -r method executable executable_sha executable_identity command_sha \
    <<<"${evidence}"
  [[ ("${method}" == "proc-exe" || "${method}" == "proc_pidpath") \
    && "${executable}" == "${JAVA_BIN}" \
    && "${executable_sha}" == "${JAVA_BIN_SHA256}" \
    && "${executable_identity}" == "${JAVA_BIN_IDENTITY}" \
    && "${command_sha}" =~ ^[0-9a-f]{64}$ ]] || return 1
  CANDIDATE_JAVA_PROCESS_EVIDENCE="${evidence}"
}

start_candidate() {
  local projection_enabled="$1" web_type="$2" attempt
  verify_frozen_java_bin || die "候选 Java 程序在启动前发生漂移"
  write_candidate_config "${projection_enabled}" "${web_type}" \
    || die "无法生成 0600 隔离候选配置"
  printf '\n=== candidate projection=%s web=%s ===\n' \
    "${projection_enabled}" "${web_type}" >>"${LOG_FILE}"
  chmod 600 "${LOG_FILE}"
  env -i \
    PATH="${SAFE_JAVA_PATH}" \
    HOME="${SAFE_JAVA_HOME}" \
    LANG="${SAFE_JAVA_LANG}" \
    LC_ALL=C \
    "${JAVA_BIN}" \
    -Djava.io.tmpdir="${RUNTIME_DIR}/tmp" \
    -Ddelivery.local-minio-env-file="${RUNTIME_DIR}/no-private-minio.env" \
    -jar "${FROZEN_APP_JAR}" \
    --spring.config.location="classpath:/application.yml,file:${CONFIG_FILE}" \
    >>"${LOG_FILE}" 2>&1 &
  CANDIDATE_PID=$!
  CANDIDATE_START_TOKEN=""
  for attempt in {1..20}; do
    CANDIDATE_START_TOKEN="$(ps -p "${CANDIDATE_PID}" -o lstart= 2>/dev/null | sed 's/^ *//;s/ *$//' || true)"
    [[ -n "${CANDIDATE_START_TOKEN}" ]] && break
    sleep 0.1
  done
  [[ -n "${CANDIDATE_START_TOKEN}" ]] || {
    show_sanitized_tail || true
    die "无法记录候选进程启动时刻"
  }
  verify_candidate_java_process "${CANDIDATE_PID}" \
    || die "候选 PID 的实际 executable/command 不是冻结 Java"
  candidate_pid_owned "${CANDIDATE_PID}" || die "候选 PID/JAR/config 所有权校验失败"
  assert_candidate_environment_clean "${CANDIDATE_PID}" \
    || die "候选进程继承了被禁止的 SPRING_/DELIVERY_/JAVA_ 环境"
  if [[ "${web_type}" == "servlet" ]]; then
    if ! wait_for_health; then
      show_sanitized_tail || true
      die "18184 候选启动失败"
    fi
    [[ "$(listener_pid "${CANDIDATE_PORT}" 2>/dev/null || true)" == "${CANDIDATE_PID}" ]] \
      || die "18184 监听进程不是本 run-id 候选"
    assert_loopback_listener "${CANDIDATE_PID}" \
      || die "18184 未严格绑定 127.0.0.1 或存在额外 listener"
    assert_http_artifact "候选 health" "${HTTP_BODY_FILE}" "${HTTP_HEADERS_FILE}" \
      "${HTTP_STATUS}" "200" health || die "候选 health 响应审计失败"
  else
    [[ -z "$(listener_pids "${CANDIDATE_PORT}")" ]] \
      || die "无 Web Flyway 阶段不应监听 18184"
  fi
}

token_digest() {
  RAW_TOKEN="$1" python3 -I - <<'PY'
import base64
import hashlib
import os

print(base64.urlsafe_b64encode(
    hashlib.sha256(os.environ["RAW_TOKEN"].encode()).digest()
).rstrip(b"=").decode())
PY
}

json_file_value() {
  RESPONSE_FILE="$1" EXPR="$2" python3 -I - <<'PY'
import json
import os

with open(os.environ["RESPONSE_FILE"], encoding="utf-8") as handle:
    payload = json.load(handle)
scope = {
    "__builtins__": {},
    "payload": payload,
    "data": payload.get("data"),
    "len": len,
    "next": next,
    "iter": iter,
    "set": set,
}
value = eval(os.environ["EXPR"], scope, scope)
if value is None:
    print("")
elif isinstance(value, bool):
    print("true" if value else "false")
else:
    print(value)
PY
}

install_mysql_client_config() {
  {
    printf '[client]\nuser=root\npassword=%s\n' "${ROOT_PASSWORD}"
  } | docker exec -i "${RECORDED_CONTAINER_ID}" sh -c \
    'umask 077; cat > /tmp/zhuoyu-root-client.cnf'
}

mysql_root() {
  printf '%s\n' "$1" | docker exec -i "${RECORDED_CONTAINER_ID}" \
    mysql --defaults-extra-file=/tmp/zhuoyu-root-client.cnf \
    --default-character-set=utf8mb4 -N -B 2>>"${LOG_FILE}"
}

mysql_db() {
  printf '%s\n' "$1" | docker exec -i "${RECORDED_CONTAINER_ID}" \
    mysql --defaults-extra-file=/tmp/zhuoyu-root-client.cnf \
    --default-character-set=utf8mb4 -N -B "${CANDIDATE_DB}" 2>>"${LOG_FILE}"
}

non_projection_worker_fingerprint() {
  mysql_db "
    SELECT SHA2(CONCAT_WS('|',
      (SELECT CONCAT_WS(':', COUNT(*), COALESCE(MAX(id), 0),
        COALESCE(DATE_FORMAT(MAX(updated_at), '%Y%m%d%H%i%s.%f'), ''))
       FROM data_asset_jobs),
      (SELECT CONCAT_WS(':', COUNT(*), COALESCE(MAX(id), 0),
        COALESCE(DATE_FORMAT(MAX(updated_at), '%Y%m%d%H%i%s.%f'), ''))
       FROM data_asset_scan_tasks),
      (SELECT CONCAT_WS(':', COUNT(*), COALESCE(MAX(id), 0),
        COALESCE(DATE_FORMAT(MAX(updated_at), '%Y%m%d%H%i%s.%f'), ''))
       FROM data_objectification_jobs),
      (SELECT CONCAT_WS(':', COUNT(*), COALESCE(MAX(id), 0),
        COALESCE(DATE_FORMAT(MAX(updated_at), '%Y%m%d%H%i%s.%f'), ''))
       FROM data_objectification_job_items),
      (SELECT CONCAT_WS(':', autopilot_status, COALESCE(operator_user_id, 0),
        COALESCE(last_tick_at, ''), COALESCE(last_created_job_id, 0),
        COALESCE(last_outcome_code, ''))
       FROM data_objectification_autopilot WHERE id=1),
      (SELECT CONCAT_WS(':', COUNT(*), COALESCE(MAX(id), 0),
        COALESCE(DATE_FORMAT(MAX(updated_at), '%Y%m%d%H%i%s.%f'), ''))
       FROM core_notifications),
      (SELECT CONCAT_WS(':', COUNT(*), COALESCE(MAX(id), ''),
        COALESCE(DATE_FORMAT(MAX(updated_at), '%Y%m%d%H%i%s.%f'), ''))
       FROM collab_model_upload_sessions),
      (SELECT CONCAT_WS(':', COUNT(*), COALESCE(MAX(id), 0),
        COALESCE(DATE_FORMAT(MAX(updated_at), '%Y%m%d%H%i%s.%f'), ''))
       FROM collab_message_notification_outbox),
      (SELECT CONCAT_WS(':', COUNT(*), COALESCE(MAX(id), 0),
        COALESCE(DATE_FORMAT(MAX(updated_at), '%Y%m%d%H%i%s.%f'), ''))
       FROM visualization_lightweight_jobs),
      (SELECT CONCAT_WS(':', COUNT(*), COALESCE(MAX(id), 0),
        COALESCE(DATE_FORMAT(MAX(updated_at), '%Y%m%d%H%i%s.%f'), ''))
       FROM visualization_conversion_jobs),
      (SELECT CONCAT_WS(':', COUNT(*), COALESCE(MAX(id), 0),
        COALESCE(DATE_FORMAT(MAX(updated_at), '%Y%m%d%H%i%s.%f'), ''))
       FROM visualization_bim_lw_jobs)
    ), 256);
  "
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

run_formal_helper() {
  local audit_after_id="${1:-}" result helper_status postcheck_status
  [[ -z "${audit_after_id}" || "${audit_after_id}" =~ ^[0-9]+$ ]] \
    || return 1
  verify_frozen_formal_config || return 1
  verify_frozen_formal_docker_bin || return 1
  verify_frozen_docker_endpoint || return 1
  verify_frozen_docker_daemon_id || return 1
  verify_frozen_formal_container_id || return 1
  if result="$(
  HELPER_PATH="${FROZEN_FORMAL_HELPER}" \
  HELPER_CONFIG="${FROZEN_FORMAL_CONFIG}" \
  HELPER_EXPECTED_PRINCIPAL="${FORMAL_READONLY_REQUIRED_PRINCIPAL}" \
  HELPER_SHA_EXPECTED="${FORMAL_READONLY_HELPER_SHA256}" \
  HELPER_PATH_ENV="${SAFE_JAVA_PATH}" \
  HELPER_HOME_ENV="${SAFE_JAVA_HOME}" \
  HELPER_LANG_ENV="${SAFE_JAVA_LANG}" \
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
if any(type(payload[key]) is not int or payload[key] < 0 for key in integer_keys):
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
    if type(minimum) is not int or type(maximum) is not int:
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
  # The helper is allowed to fail closed, but failure must not bypass the
  # identity checks that prove it stayed on the frozen Docker endpoint,
  # daemon, and formal container for the whole attempted observation.
  postcheck_status=0
  verify_frozen_formal_config || postcheck_status=1
  verify_frozen_formal_docker_bin || postcheck_status=1
  verify_frozen_docker_endpoint || postcheck_status=1
  verify_frozen_docker_daemon_id || postcheck_status=1
  verify_frozen_formal_container_id || postcheck_status=1
  [[ "${postcheck_status}" -eq 0 ]] || return 1
  [[ "${helper_status}" -eq 0 ]] || return "${helper_status}"
  printf '%s' "${result}"
}

freeze_formal_helper() {
  [[ ! -e "${FROZEN_FORMAL_HELPER}" && ! -L "${FROZEN_FORMAL_HELPER}" ]] \
    || return 1
  cp -- "${FORMAL_READONLY_FINGERPRINT_HELPER}" "${FROZEN_FORMAL_HELPER}" \
    || return 1
  chmod 500 "${FROZEN_FORMAL_HELPER}" || return 1
  [[ "$(shasum -a 256 "${FROZEN_FORMAL_HELPER}" | awk '{print $1}')" \
    == "${FORMAL_READONLY_HELPER_SHA256}" ]]
}

process_jar_fingerprint() {
  PID_TO_CHECK="$1" python3 -I - <<'PY'
import hashlib
import os
import shlex
import subprocess

pid = os.environ["PID_TO_CHECK"]
command = subprocess.check_output(["ps", "-p", pid, "-o", "command="], text=True).strip()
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
  local phase="${1:-}" audit_after_id="${2:-}"
  local pid_before jar_before pid_after jar_after helper_fingerprint
  [[ "${phase}" == "before" || "${phase}" == "after" ]] || return 1
  [[ -z "${audit_after_id}" || "${audit_after_id}" =~ ^[0-9]+$ ]] \
    || return 1
  pid_before="$(listener_pid 8080)" || return 1
  jar_before="$(process_jar_fingerprint "${pid_before}")" || return 1
  capture_http "formal-${phase}-health-before-helper" noauth \
    "http://127.0.0.1:8080/actuator/health" || return 1
  [[ "${HTTP_STATUS}" == "200" ]] || return 1
  assert_headers_allowlist "${HTTP_HEADERS_FILE}" || return 1
  assert_sensitive_free_artifact "${HTTP_BODY_FILE}" "${HTTP_HEADERS_FILE}" || return 1
  assert_response_allowlist "${HTTP_BODY_FILE}" health || return 1
  helper_fingerprint="$(run_formal_helper "${audit_after_id}")" || return 1
  pid_after="$(listener_pid 8080)" || return 1
  jar_after="$(process_jar_fingerprint "${pid_after}")" || return 1
  capture_http "formal-${phase}-health-after-helper" noauth \
    "http://127.0.0.1:8080/actuator/health" || return 1
  [[ "${HTTP_STATUS}" == "200" ]] || return 1
  assert_headers_allowlist "${HTTP_HEADERS_FILE}" || return 1
  assert_sensitive_free_artifact "${HTTP_BODY_FILE}" "${HTTP_HEADERS_FILE}" || return 1
  assert_response_allowlist "${HTTP_BODY_FILE}" health || return 1
  [[ "${pid_after}" == "${pid_before}" \
    && "${jar_after}" == "${jar_before}" \
    && "${jar_before}" =~ ^[0-9a-f]{64}\|[0-9a-f]{64}$ ]] || return 1
  RUNTIME_PID="${pid_before}" RUNTIME_JAR="${jar_before}" \
  RUNTIME_HEALTH="UP" DATABASE_FINGERPRINT="${helper_fingerprint}" \
    python3 -I - <<'PY'
import json
import os
import re

pid = os.environ["RUNTIME_PID"]
jar_parts = os.environ["RUNTIME_JAR"].split("|")
if not re.fullmatch(r"[1-9][0-9]*", pid) or len(jar_parts) != 2:
    raise SystemExit(1)
if any(not re.fullmatch(r"[0-9a-f]{64}", value) for value in jar_parts):
    raise SystemExit(1)
database = json.loads(os.environ["DATABASE_FINGERPRINT"])
if not isinstance(database, dict):
    raise SystemExit(1)
payload = {
    "pid": int(pid),
    "jarPathSha256": jar_parts[0],
    "jarSha256": jar_parts[1],
    "health": os.environ["RUNTIME_HEALTH"],
    "database": database,
}
print(json.dumps(payload, ensure_ascii=True, separators=(",", ":"), sort_keys=True))
PY
}

formal_audit_max_id() {
  FORMAL_FINGERPRINT_JSON="$1" python3 -I - <<'PY'
import json
import os

payload = json.loads(os.environ["FORMAL_FINGERPRINT_JSON"])
if set(payload) != {"pid", "jarPathSha256", "jarSha256", "health", "database"}:
    raise SystemExit(1)
value = payload["database"].get("auditMaxId")
if type(value) is not int or value < 0:
    raise SystemExit(1)
print(value)
PY
}

validate_formal_transition() {
  FORMAL_BEFORE_JSON="$1" FORMAL_AFTER_JSON="$2" python3 -I - <<'PY'
import json
import os
import re

before = json.loads(os.environ["FORMAL_BEFORE_JSON"])
after = json.loads(os.environ["FORMAL_AFTER_JSON"])
runtime_keys = {"pid", "jarPathSha256", "jarSha256", "health", "database"}
database_keys = {
    "schemaVersion", "principalMode", "authenticatedPrincipal",
    "effectivePrincipal", "principalIsRoot", "sessionReadOnly",
    "requiredObjectsCovered", "missingRequiredObjects",
    "prohibitedPrivileges", "normalizedGrants", "flywayMaxVersion",
    "flywayFailedCount", "flywaySha256", "businessSha256",
    "grantsSha256", "auditBoundaryId", "auditMaxId",
    "auditAutoIncrement", "auditPrefixCount", "auditPrefixSha256",
    "auditDeltaCount", "auditDeltaAllowedCount",
    "auditDeltaUnexpectedCount", "auditDeltaMinId", "auditDeltaMaxId",
    "auditDeltaGapCount", "auditDeltaSha256", "auditAttribution",
}
if not isinstance(before, dict) or not isinstance(after, dict):
    raise SystemExit(1)
if set(before) != runtime_keys or set(after) != runtime_keys:
    raise SystemExit(1)
for payload in (before, after):
    if type(payload["pid"]) is not int or payload["pid"] <= 0:
        raise SystemExit(1)
    for key in ("jarPathSha256", "jarSha256"):
        if not isinstance(payload[key], str) \
                or not re.fullmatch(r"[0-9a-f]{64}", payload[key]):
            raise SystemExit(1)
    if payload["health"] != "UP" or not isinstance(payload["database"], dict):
        raise SystemExit(1)
    if set(payload["database"]) != database_keys:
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
    if after_db[key] != before_db[key]:
        raise SystemExit(1)
for payload in (before_db, after_db):
    for key in (
        "flywaySha256", "businessSha256", "grantsSha256",
        "auditPrefixSha256", "auditDeltaSha256",
    ):
        if not isinstance(payload[key], str) \
                or not re.fullmatch(r"[0-9a-f]{64}", payload[key]):
            raise SystemExit(1)
    for key in (
        "auditBoundaryId", "auditMaxId", "auditAutoIncrement",
        "auditPrefixCount", "auditDeltaCount", "auditDeltaAllowedCount",
        "auditDeltaUnexpectedCount", "auditDeltaGapCount",
    ):
        if type(payload[key]) is not int or payload[key] < 0:
            raise SystemExit(1)
    if payload["auditAutoIncrement"] <= payload["auditMaxId"]:
        raise SystemExit(1)

if before_db["auditBoundaryId"] != before_db["auditMaxId"]:
    raise SystemExit(1)
if before_db["auditDeltaCount"] != 0 \
        or before_db["auditDeltaAllowedCount"] != 0 \
        or before_db["auditDeltaUnexpectedCount"] != 0 \
        or before_db["auditDeltaMinId"] is not None \
        or before_db["auditDeltaMaxId"] is not None \
        or before_db["auditDeltaGapCount"] != 0 \
        or before_db["auditAttribution"] != "NO_AUDIT_DELTA":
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
if count > 1000 or allowed + unexpected != count:
    raise SystemExit(1)
if count == 0:
    if allowed != 0 or unexpected != 0 \
            or after_db["auditMaxId"] != boundary \
            or after_db["auditAutoIncrement"] \
                != before_db["auditAutoIncrement"] \
            or after_db["auditDeltaMinId"] is not None \
            or after_db["auditDeltaMaxId"] is not None \
            or after_db["auditDeltaGapCount"] != 0 \
            or after_db["auditDeltaSha256"] != before_db["auditDeltaSha256"] \
            or after_db["auditAttribution"] != "NO_AUDIT_DELTA":
        raise SystemExit(1)
else:
    minimum = after_db["auditDeltaMinId"]
    maximum = after_db["auditDeltaMaxId"]
    if allowed != count or unexpected != 0 \
            or after_db["auditAttribution"] != "ALLOWED_MOBILE_REFRESH_ONLY":
        raise SystemExit(1)
    if type(minimum) is not int or type(maximum) is not int:
        raise SystemExit(1)
    if minimum != before_db["auditAutoIncrement"] \
            or maximum != after_db["auditMaxId"]:
        raise SystemExit(1)
    if after_db["auditDeltaGapCount"] != 0 \
            or maximum - minimum + 1 != count \
            or after_db["auditAutoIncrement"] != maximum + 1:
        raise SystemExit(1)
raise SystemExit(0)
PY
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
delta_scenarios = {
    "ALLOWED", "UNKNOWN_ACTION", "PREFIX_CHANGED", "BUSINESS_CHANGED",
    "OVER_LIMIT", "MALFORMED", "LEADING_GAP", "INTERNAL_GAP",
    "TRAILING_GAP",
}
if scenario in delta_scenarios:
    payload = copy.deepcopy(payload)
    payload["database"].update({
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
elif scenario not in {
    "BEFORE", "ZERO", "ZERO_AUTO_INCREMENT_JUMP", "UNKNOWN_FORMAT",
}:
    raise SystemExit(1)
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
elif scenario == "UNKNOWN_FORMAT":
    payload["database"]["unexpectedField"] = True
print(json.dumps(payload, ensure_ascii=True, separators=(",", ":"), sort_keys=True))
PY
}

write_summary() {
  local exit_code="$1" status="FAIL" stage="FAILED"
  [[ "${exit_code}" -eq 0 && "${FAIL}" -eq 0 ]] && status="PASS"
  if [[ "${status}" == "PASS" && "${HTTP_E2E_STATE}" == "HTTP_E2E_PASS" ]]; then
    stage="HTTP_E2E_PASS"
  fi
  ensure_summary_destination || return 1
  SUMMARY_FILE_TO_WRITE="${SUMMARY_FILE}" \
  SUMMARY_TEMP_FILE="${SUMMARY_TEMP_FILE}" \
  RUN_ID_VALUE="${RUN_ID}" STATUS_VALUE="${status}" STAGE_VALUE="${stage}" \
  PASS_VALUE="${PASS}" FAIL_VALUE="${FAIL}" PROJECT_ID_VALUE="${PROJECT_ID}" \
  BUILD_STATE_VALUE="${BUILD_STATE}" SOURCE_SHA_VALUE="${CURRENT_SOURCE_SHA256}" \
  JAR_SHA_VALUE="${CANDIDATE_JAR_SHA256}" MANIFEST_SHA_VALUE="${BUILD_MANIFEST_SHA256}" \
  JAVA_REALPATH_VALUE="${JAVA_BIN}" JAVA_SHA_VALUE="${JAVA_BIN_SHA256}" \
  JAVA_IDENTITY_VALUE="${JAVA_BIN_IDENTITY}" JAVA_VERSION_VALUE="${JAVA_VERSION}" \
  JAVA_PROCESS_EVIDENCE_VALUE="${CANDIDATE_JAVA_PROCESS_EVIDENCE}" \
  GIT_HEAD_VALUE="${GIT_HEAD}" FLYWAY_STATE_VALUE="${FLYWAY_STATE}" \
  GATE_SHA_VALUE="${HTTP_GATE_SHA256}" CONTRACT_SHA_VALUE="${HTTP_CONTRACT_SHA256}" \
  MYSQL_IMAGE_ID_VALUE="${MYSQL_IMAGE_ID}" \
  MYSQL_IMAGE_REPO_DIGEST_VALUE="${MYSQL_IMAGE_REPO_DIGEST}" \
  PROJECTION_STATE_VALUE="${PROJECTION_STATE}" HTTP_STATE_VALUE="${HTTP_E2E_STATE}" \
  WORKER_STATE_VALUE="${WORKER_STATE}" \
  RUNTIME_ISOLATION_STATE_VALUE="${RUNTIME_WORKER_ISOLATION_STATE}" \
  FORMAL_STATE_VALUE="${FORMAL_STATE}" \
  CLEANUP_STATE_VALUE="${CLEANUP_STATE}" FORMAL_BEFORE_VALUE="${FORMAL_BEFORE}" \
  FORMAL_AFTER_VALUE="${FORMAL_AFTER}" \
  FORMAL_HELPER_SHA_VALUE="${FORMAL_READONLY_HELPER_SHA256}" \
  FORMAL_CONFIG_SHA_VALUE="${FORMAL_READONLY_CONFIG_SHA256}" \
  FORMAL_EXPECTED_CONTAINER_VALUE="${FORMAL_READONLY_EXPECTED_CONTAINER}" \
  FORMAL_EXPECTED_DATABASE_VALUE="${FORMAL_READONLY_EXPECTED_DATABASE}" \
  FORMAL_EXPECTED_DOCKER_REALPATH_VALUE="${FORMAL_READONLY_EXPECTED_DOCKER_BIN}" \
  FORMAL_EXPECTED_DOCKER_SHA_VALUE="${FORMAL_READONLY_EXPECTED_DOCKER_BIN_SHA256}" \
  FORMAL_EXPECTED_DOCKER_HOST_VALUE="${FORMAL_READONLY_EXPECTED_DOCKER_HOST}" \
  FORMAL_DOCKER_REALPATH_VALUE="${FORMAL_DOCKER_BIN_REALPATH}" \
  FORMAL_DOCKER_SHA_VALUE="${FORMAL_DOCKER_BIN_SHA256}" \
  FORMAL_DOCKER_IDENTITY_VALUE="${FORMAL_DOCKER_BIN_IDENTITY}" \
  FORMAL_DOCKER_HOST_VALUE="${FORMAL_DOCKER_HOST}" \
  FORMAL_DOCKER_SOCKET_VALUE="${FORMAL_DOCKER_SOCKET_FINGERPRINT}" \
  FORMAL_DOCKER_DAEMON_ID_VALUE="${FORMAL_DOCKER_DAEMON_ID}" \
  FORMAL_CONTAINER_ID_VALUE="${FORMAL_CONTAINER_ID}" \
  FORMAL_CONFIG_TARGET_VALUE="${FORMAL_READONLY_CONFIG_TARGET}" python3 -I - <<'PY' || return 1
import json
import os
import stat

def formal(value):
    if not value:
        return None
    payload = json.loads(value)
    if not isinstance(payload, dict):
        raise SystemExit(1)
    return payload

formal_before = formal(os.environ["FORMAL_BEFORE_VALUE"])
formal_after = formal(os.environ["FORMAL_AFTER_VALUE"])
summary_status = os.environ["STATUS_VALUE"]
if summary_status == "PASS" and formal_after is not None \
        and formal_after.get("database", {}).get("auditAttribution") \
        == "ALLOWED_MOBILE_REFRESH_ONLY":
    summary_status = "PASS_WITH_ALLOWED_AUDIT_APPEND"
formal_audit_delta = None
if formal_after is not None:
    if formal_before is None:
        raise SystemExit(1)
    before_database = formal_before["database"]
    after_database = formal_after["database"]
    formal_audit_delta = {
        "boundaryId": after_database["auditBoundaryId"],
        "beforeMaxId": before_database["auditMaxId"],
        "afterMaxId": after_database["auditMaxId"],
        "beforeAutoIncrement": before_database["auditAutoIncrement"],
        "afterAutoIncrement": after_database["auditAutoIncrement"],
        "count": after_database["auditDeltaCount"],
        "allowedCount": after_database["auditDeltaAllowedCount"],
        "unexpectedCount": after_database["auditDeltaUnexpectedCount"],
        "minId": after_database["auditDeltaMinId"],
        "maxId": after_database["auditDeltaMaxId"],
        "gapCount": after_database["auditDeltaGapCount"],
        "digestSha256": after_database["auditDeltaSha256"],
        "attribution": after_database["auditAttribution"],
    }

target = os.environ["FORMAL_CONFIG_TARGET_VALUE"].split("|") \
    if os.environ["FORMAL_CONFIG_TARGET_VALUE"] else []
target += ["NOT_MEASURED"] * (3 - len(target))

payload = {
    "runId": os.environ["RUN_ID_VALUE"],
    "status": summary_status,
    "stage": os.environ["STAGE_VALUE"],
    "releaseEligible": False,
    "releaseState": "NOT_RELEASED",
    "candidate": {
        "port": 18184,
        "projectId": os.environ["PROJECT_ID_VALUE"] or "NOT_MEASURED",
        "buildState": os.environ["BUILD_STATE_VALUE"],
        "sourceSha256": os.environ["SOURCE_SHA_VALUE"] or "NOT_MEASURED",
        "jarSha256": os.environ["JAR_SHA_VALUE"] or "NOT_MEASURED",
        "javaBinRealpath": os.environ["JAVA_REALPATH_VALUE"] or "NOT_MEASURED",
        "javaBinSha256": os.environ["JAVA_SHA_VALUE"] or "NOT_MEASURED",
        "javaBinIdentity": os.environ["JAVA_IDENTITY_VALUE"] or "NOT_MEASURED",
        "javaVersion": os.environ["JAVA_VERSION_VALUE"] or "NOT_MEASURED",
        "javaProcessEvidence": os.environ["JAVA_PROCESS_EVIDENCE_VALUE"] or "NOT_MEASURED",
        "manifestSha256": os.environ["MANIFEST_SHA_VALUE"] or "NOT_MEASURED",
        "gateSha256": os.environ["GATE_SHA_VALUE"] or "NOT_MEASURED",
        "contractTestSha256": os.environ["CONTRACT_SHA_VALUE"] or "NOT_MEASURED",
        "gitHead": os.environ["GIT_HEAD_VALUE"] or "NOT_MEASURED",
        "flywayState": os.environ["FLYWAY_STATE_VALUE"],
        "projectionState": os.environ["PROJECTION_STATE_VALUE"],
        "httpE2eState": os.environ["HTTP_STATE_VALUE"],
        "nonProjectionWorkers": os.environ["WORKER_STATE_VALUE"],
        "runtimeWorkerIsolation": os.environ["RUNTIME_ISOLATION_STATE_VALUE"],
        "listener": "127.0.0.1:18184" if os.environ["HTTP_STATE_VALUE"] == "HTTP_E2E_PASS" else "NOT_MEASURED",
        "mysqlImageId": os.environ["MYSQL_IMAGE_ID_VALUE"] or "NOT_MEASURED",
        "mysqlImageRepoDigest": os.environ["MYSQL_IMAGE_REPO_DIGEST_VALUE"] or "NOT_MEASURED",
    },
    "formalWorkerOperation": "NOT_OPERATED_BY_THIS_GATE",
    "formalHelperSha256": os.environ["FORMAL_HELPER_SHA_VALUE"],
    "formalConfigSha256": os.environ["FORMAL_CONFIG_SHA_VALUE"] or "NOT_MEASURED",
    "formalConfigTarget": {
        "containerName": target[0],
        "database": target[1],
        "principal": target[2],
    },
    "formalExpectedTarget": {
        "containerName": os.environ["FORMAL_EXPECTED_CONTAINER_VALUE"] or "NOT_MEASURED",
        "database": os.environ["FORMAL_EXPECTED_DATABASE_VALUE"] or "NOT_MEASURED",
        "dockerBinRealpath": os.environ["FORMAL_EXPECTED_DOCKER_REALPATH_VALUE"] or "NOT_MEASURED",
        "dockerBinSha256": os.environ["FORMAL_EXPECTED_DOCKER_SHA_VALUE"] or "NOT_MEASURED",
        "dockerHost": os.environ["FORMAL_EXPECTED_DOCKER_HOST_VALUE"] or "NOT_MEASURED",
    },
    "formalDockerBin": {
        "realpath": os.environ["FORMAL_DOCKER_REALPATH_VALUE"] or "NOT_MEASURED",
        "sha256": os.environ["FORMAL_DOCKER_SHA_VALUE"] or "NOT_MEASURED",
        "identity": os.environ["FORMAL_DOCKER_IDENTITY_VALUE"] or "NOT_MEASURED",
    },
    "formalDockerEndpoint": {
        "host": os.environ["FORMAL_DOCKER_HOST_VALUE"] or "NOT_MEASURED",
        "socketFingerprint": os.environ["FORMAL_DOCKER_SOCKET_VALUE"] or "NOT_MEASURED",
        "daemonId": os.environ["FORMAL_DOCKER_DAEMON_ID_VALUE"] or "NOT_MEASURED",
        "containerId": os.environ["FORMAL_CONTAINER_ID_VALUE"] or "NOT_MEASURED",
    },
    "formalState": os.environ["FORMAL_STATE_VALUE"],
    "formalBefore": formal_before,
    "formalAfter": formal_after,
    "formalAuditDelta": formal_audit_delta,
    "cleanupState": os.environ["CLEANUP_STATE_VALUE"],
    "tests": {"pass": int(os.environ["PASS_VALUE"]), "fail": int(os.environ["FAIL_VALUE"])},
    "limitations": [
        "HTTP_E2E_PASS does not authorize formal release.",
        "BIM lightweight binding remains blocked until directory mapping is formally released.",
        "Current main has no dedicated principal with the required exact table-level SELECT grants.",
        "Formal business rows and the frozen audit prefix are fully normalized and hashed.",
        "Allowed audit appends are attributed separately and contain no target, trace or details values.",
        "Human review of the build manifest, helper and SELECT-only grants remains required."
    ],
}
target = os.environ["SUMMARY_FILE_TO_WRITE"]
temp = os.environ["SUMMARY_TEMP_FILE"]
flags = os.O_WRONLY | os.O_CREAT | os.O_EXCL
if hasattr(os, "O_NOFOLLOW"):
    flags |= os.O_NOFOLLOW
descriptor = os.open(temp, flags, 0o600)
published = False
source_info = None
try:
    with os.fdopen(descriptor, "w", encoding="utf-8") as handle:
        json.dump(payload, handle, ensure_ascii=False, indent=2, sort_keys=True)
        handle.write("\n")
        handle.flush()
        os.fsync(handle.fileno())
    os.chmod(temp, 0o600)
    read_flags = os.O_RDONLY
    if hasattr(os, "O_NOFOLLOW"):
        read_flags |= os.O_NOFOLLOW
    read_descriptor = os.open(temp, read_flags)
    with os.fdopen(read_descriptor, encoding="utf-8") as handle:
        source_info = os.fstat(handle.fileno())
        if not stat.S_ISREG(source_info.st_mode) \
                or source_info.st_uid != os.getuid() \
                or stat.S_IMODE(source_info.st_mode) != 0o600:
            raise SystemExit(1)
        if json.load(handle) != payload:
            raise SystemExit(1)
    if os.path.lexists(target):
        raise SystemExit(1)
    os.link(temp, target, follow_symlinks=False)
    published = True
    target_info = os.lstat(target)
    if not stat.S_ISREG(target_info.st_mode) \
            or target_info.st_uid != os.getuid() \
            or stat.S_IMODE(target_info.st_mode) != 0o600 \
            or (target_info.st_dev, target_info.st_ino) != \
               (source_info.st_dev, source_info.st_ino):
        raise SystemExit(1)
    directory = os.path.dirname(target)
    directory_fd = os.open(directory, os.O_RDONLY)
    try:
        os.fsync(directory_fd)
    finally:
        os.close(directory_fd)
    current_source = os.lstat(temp)
    if (current_source.st_dev, current_source.st_ino) != \
            (source_info.st_dev, source_info.st_ino):
        raise SystemExit(1)
    os.unlink(temp)
    directory_fd = os.open(directory, os.O_RDONLY)
    try:
        os.fsync(directory_fd)
    finally:
        os.close(directory_fd)
except BaseException:
    if published:
        try:
            current_target = os.lstat(target)
            if source_info is not None and \
                    (current_target.st_dev, current_target.st_ino) == \
                    (source_info.st_dev, source_info.st_ino):
                os.unlink(target)
        except OSError:
            pass
    raise
finally:
    try:
        if os.path.lexists(temp) and source_info is not None:
            current_temp = os.lstat(temp)
            if (current_temp.st_dev, current_temp.st_ino) == \
                    (source_info.st_dev, source_info.st_ino):
                os.unlink(temp)
    except OSError:
        pass
PY
  SUMMARY_WRITTEN="true"
}

write_emergency_summary() {
  local emergency_dir
  emergency_dir="/tmp/zhuoyu-main-directory-v82-http-emergency-${SAFE_RUN_ID}"
  SUMMARY_FILE="${emergency_dir}/summary.json"
  EMERGENCY_DIR="${emergency_dir}" EMERGENCY_SUMMARY="${SUMMARY_FILE}" \
  RUN_ID_VALUE="${SAFE_RUN_ID}" PASS_VALUE="${PASS}" FAIL_VALUE="${FAIL}" \
    python3 -I - <<'PY' || return 1
import json
import os
import stat

directory = os.environ["EMERGENCY_DIR"]
target = os.environ["EMERGENCY_SUMMARY"]
try:
    os.mkdir(directory, 0o700)
except FileExistsError:
    pass
directory_info = os.lstat(directory)
if not stat.S_ISDIR(directory_info.st_mode) \
        or directory_info.st_uid != os.getuid() \
        or stat.S_IMODE(directory_info.st_mode) != 0o700:
    raise SystemExit(1)
temp = os.path.join(directory, ".summary-emergency.tmp")
flags = os.O_WRONLY | os.O_CREAT | os.O_EXCL
if hasattr(os, "O_NOFOLLOW"):
    flags |= os.O_NOFOLLOW
descriptor = os.open(temp, flags, 0o600)
source_info = None
published = False
payload = {
    "runId": os.environ["RUN_ID_VALUE"],
    "status": "FAIL",
    "stage": "FAILED",
    "releaseEligible": False,
    "releaseState": "NOT_RELEASED",
    "candidate": {
        "buildState": "NOT_MEASURED",
        "flywayState": "NOT_MEASURED",
        "projectionState": "NOT_MEASURED",
        "httpE2eState": "NOT_MEASURED",
    },
    "formalState": "NOT_MEASURED",
    "cleanupState": "FAIL",
    "tests": {
        "pass": int(os.environ["PASS_VALUE"]),
        "fail": max(1, int(os.environ["FAIL_VALUE"])),
    },
}
try:
    with os.fdopen(descriptor, "w", encoding="utf-8") as handle:
        json.dump(payload, handle, ensure_ascii=False, indent=2, sort_keys=True)
        handle.write("\n")
        handle.flush()
        os.fsync(handle.fileno())
        source_info = os.fstat(handle.fileno())
    if os.path.lexists(target):
        raise SystemExit(1)
    os.link(temp, target, follow_symlinks=False)
    published = True
    target_info = os.lstat(target)
    if not stat.S_ISREG(target_info.st_mode) \
            or target_info.st_uid != os.getuid() \
            or stat.S_IMODE(target_info.st_mode) != 0o600 \
            or (target_info.st_dev, target_info.st_ino) != \
               (source_info.st_dev, source_info.st_ino):
        raise SystemExit(1)
    directory_fd = os.open(directory, os.O_RDONLY)
    try:
        os.fsync(directory_fd)
    finally:
        os.close(directory_fd)
    os.unlink(temp)
    directory_fd = os.open(directory, os.O_RDONLY)
    try:
        os.fsync(directory_fd)
    finally:
        os.close(directory_fd)
except BaseException:
    if published:
        try:
            current_target = os.lstat(target)
            if source_info is not None and \
                    (current_target.st_dev, current_target.st_ino) == \
                    (source_info.st_dev, source_info.st_ino):
                os.unlink(target)
        except OSError:
            pass
    raise
finally:
    try:
        if os.path.lexists(temp):
            current_temp = os.lstat(temp)
            if source_info is None or \
                    (current_temp.st_dev, current_temp.st_ino) == \
                    (source_info.st_dev, source_info.st_ino):
                os.unlink(temp)
    except OSError:
        pass
PY
  SUMMARY_WRITTEN="true"
}

on_error() {
  local exit_code="$1" line="$2"
  if [[ "${FINALIZING}" != "true" ]]; then
    fail "未处理的门禁错误（line=${line}, exit=${exit_code}）"
  fi
  return "${exit_code}"
}

cleanup() {
  local exit_code="${1:-$?}" docker_state id_state cleanup_failed="false"
  local runtime_removal_safe="true"
  trap - EXIT ERR INT TERM
  FINALIZING="true"
  set +e
  set +x
  if [[ "${exit_code}" -ne 0 && "${FAIL}" -eq 0 ]]; then
    fail "门禁异常退出但此前未记录失败"
  fi

  if [[ -f "${LOG_FILE}" ]]; then
    sanitize_candidate_log || {
      fail "候选日志无法生成私有脱敏副本"
      cleanup_failed="true"
    }
  fi
  if ! stop_candidate; then
    cleanup_failed="true"
    runtime_removal_safe="false"
  fi
  if [[ -n "${JAVA_BIN}" ]] && ! verify_frozen_java_bin; then
    fail "候选 Java 程序在清理前发生漂移"
    cleanup_failed="true"
    runtime_removal_safe="false"
  fi

  if [[ -z "${RECORDED_CONTAINER_ID}" && -e "${CONTAINER_ID_FILE}" ]]; then
    if recover_recorded_container_id && state_allows_container_recovery; then
      write_state_file || {
        fail "已从 cidfile 恢复容器 ID，但无法原子更新本轮状态"
        cleanup_failed="true"
        runtime_removal_safe="false"
      }
    else
      fail "Docker cidfile、run-id 状态不一致；拒绝猜测清理目标"
      cleanup_failed="true"
      runtime_removal_safe="false"
    fi
  fi

  docker_state="$(container_state)"
  case "${docker_state}" in
    EXISTS)
      if ! state_matches_run || ! owned_container; then
        fail "容器 ID 与本轮记录不一致；拒绝清理未知容器"
        cleanup_failed="true"
        runtime_removal_safe="false"
      elif ! docker rm -f -- "${RECORDED_CONTAINER_ID}" >/dev/null 2>&1; then
        fail "精确删除本轮 MySQL 容器失败"
        cleanup_failed="true"
        runtime_removal_safe="false"
      fi
      ;;
    ABSENT)
      ;;
    UNKNOWN)
      fail "Docker 容器状态 UNKNOWN；不能把不可查询误报为已清理"
      cleanup_failed="true"
      runtime_removal_safe="false"
      ;;
  esac
  if [[ -n "${RECORDED_CONTAINER_ID}" ]]; then
    id_state="$(container_state_for "${RECORDED_CONTAINER_ID}")"
    if [[ "${id_state}" != "ABSENT" ]]; then
      fail "精确容器 ID 未确认清理（state=${id_state}）"
      cleanup_failed="true"
      runtime_removal_safe="false"
    fi
  fi
  docker_state="$(container_state)"
  if [[ "${docker_state}" != "ABSENT" ]]; then
    fail "run-id 容器名未确认清理（state=${docker_state}）"
    cleanup_failed="true"
    runtime_removal_safe="false"
  fi

  if [[ -n "${FORMAL_BEFORE}" ]]; then
    if [[ ! "${FORMAL_AUDIT_BEFORE_MAX_ID}" =~ ^[0-9]+$ ]]; then
      FORMAL_STATE="FAIL"
      fail "正式审计前置最大 ID 未被冻结"
      cleanup_failed="true"
    elif FORMAL_AFTER="$(formal_fingerprint after "${FORMAL_AUDIT_BEFORE_MAX_ID}")"; then
      if validate_formal_transition "${FORMAL_BEFORE}" "${FORMAL_AFTER}"; then
        FORMAL_STATE="PASS"
        pass "正式 PID/JAR/health/Flyway/业务/授权及审计前缀与增量归因逐项验证通过"
      else
        FORMAL_STATE="FAIL"
        fail "正式业务/Flyway/授权/运行态或审计增量归因不满足门禁"
        cleanup_failed="true"
      fi
    else
      FORMAL_STATE="FAIL"
      fail "formal helper 及双重 PID/JAR/health 后置指纹失败，不能宣称正式环境未变化"
      cleanup_failed="true"
    fi
  fi

  if [[ "${BUILD_STATE}" == "BUILD_VERIFIED" ]] \
    && ! verify_frozen_inputs_unchanged; then
    BUILD_STATE="INPUT_DRIFT"
    fail "源码、Git HEAD、build manifest 或本轮 0400 JAR 在验收期间发生漂移"
    cleanup_failed="true"
  fi

  if [[ -d "${RUNTIME_DIR}" ]]; then
    if ! state_matches_run; then
      fail "拒绝清理 run-id 不匹配的运行目录"
      cleanup_failed="true"
      runtime_removal_safe="false"
    elif [[ "${runtime_removal_safe}" == "true" ]]; then
      rm -rf -- "${RUNTIME_DIR}" || cleanup_failed="true"
    else
      fail "候选资源未确认清理，保留 0600 运行状态供人工恢复"
      cleanup_failed="true"
    fi
  fi
  if [[ -n "$(listener_pids "${CANDIDATE_PORT}")" ]]; then
    fail "18184 未确认释放"
    cleanup_failed="true"
  fi

  if [[ "${cleanup_failed}" == "true" ]]; then
    CLEANUP_STATE="FAIL"
    exit_code=1
  else
    CLEANUP_STATE="PASS"
    pass "18184、隔离数据库、候选账号和临时凭据已精确清理"
  fi
  if [[ "${FAIL}" -gt 0 ]]; then
    exit_code=1
  fi
  [[ "${exit_code}" -eq 0 || "${FAIL}" -gt 0 ]] || fail "失败汇总缺少 failCount"
  if ! write_summary "${exit_code}"; then
    fail "summary.json 原子写入或 JSON 校验失败"
    exit_code=1
    write_emergency_summary || {
      fail "紧急保守摘要也无法写入"
      exit_code=1
    }
  fi
  printf '\nMAIN-DIRECTORY V82 HTTP result: PASS=%s FAIL=%s\n' "${PASS}" "${FAIL}"
  printf 'Evidence: %s\n' "${SUMMARY_FILE}"
  exit "${exit_code}"
}

self_test() {
  local test_root original_runtime original_state original_config original_log
  local original_evidence original_summary original_temp original_sanitized
  local original_secrets original_db_port original_db_password original_jwt
  local original_frozen_formal_config original_formal_config_source
  local original_formal_principal original_formal_config_sha original_formal_target
  local original_formal_expected_container original_formal_expected_database
  local original_formal_expected_docker_bin original_formal_expected_docker_sha
  local original_formal_expected_docker_host original_formal_docker_host
  local original_formal_docker_socket original_formal_container_id
  local original_formal_docker_realpath original_formal_docker_sha
  local original_formal_docker_identity
  local original_expected_java_bin original_expected_java_sha
  local original_java_bin original_java_sha original_java_identity
  local original_java_version original_java_process_evidence
  local original_fail source_sha helper_fixture helper_fixture_sha config_fixture
  local original_formal_before original_formal_after original_formal_boundary
  local original_http_state original_formal_state transition_before transition_after
  source_sha="$(source_tree_sha256)" || die "self-test: source digest failed"
  [[ "${source_sha}" =~ ^[0-9a-f]{64}$ ]] || die "self-test: source digest invalid"
  pass "当前 backend 构建输入可生成稳定 SHA-256"

  if PYTHONOPTIMIZE=1 python3 -I - <<'PY'
if not False:
    raise SystemExit(1)
PY
  then
    die "self-test: 显式 Python 安全失败未被拒绝"
  fi
  pass "PYTHONOPTIMIZE 无法关闭显式 Python 安全校验"

  [[ "$(classify_container_inspect 0 'fixture')" == "EXISTS"
    && "$(classify_container_inspect 1 'Error: No such object: fixture')" == "ABSENT"
    && "$(classify_container_inspect 1 'permission denied')" == "UNKNOWN"
    && "$(classify_container_inspect 125 'daemon unavailable')" == "UNKNOWN" ]] \
    || die "self-test: Docker inspect 三态分类错误"
  pass "Docker inspect 退出码按 EXISTS/ABSENT/UNKNOWN 保守分类"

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
  ! validate_formal_transition "${transition_before}" \
      "$(formal_transition_fixture UNKNOWN_FORMAT)" \
    || die "self-test: unknown fingerprint field was accepted"
  pass "unknown fingerprint format is rejected"

  test_root="$(mktemp -d /tmp/main-directory-v82-http-self-test.XXXXXX)"
  original_runtime="${RUNTIME_DIR}"
  original_state="${STATE_FILE}"
  original_config="${CONFIG_FILE}"
  original_log="${LOG_FILE}"
  original_evidence="${EVIDENCE_DIR}"
  original_summary="${SUMMARY_FILE}"
  original_temp="${SUMMARY_TEMP_FILE}"
  original_sanitized="${SANITIZED_LOG_FILE}"
  original_secrets="${SECRETS_FILE}"
  original_db_port="${DB_PORT}"
  original_db_password="${CANDIDATE_PASSWORD}"
  original_jwt="${JWT_SECRET}"
  original_fail="${FAIL}"
  original_frozen_formal_config="${FROZEN_FORMAL_CONFIG}"
  original_formal_config_source="${FORMAL_READONLY_CONFIG_FILE}"
  original_formal_principal="${FORMAL_READONLY_REQUIRED_PRINCIPAL}"
  original_formal_config_sha="${FORMAL_READONLY_CONFIG_SHA256}"
  original_formal_target="${FORMAL_READONLY_CONFIG_TARGET}"
  original_formal_expected_container="${FORMAL_READONLY_EXPECTED_CONTAINER}"
  original_formal_expected_database="${FORMAL_READONLY_EXPECTED_DATABASE}"
  original_formal_expected_docker_bin="${FORMAL_READONLY_EXPECTED_DOCKER_BIN}"
  original_formal_expected_docker_sha="${FORMAL_READONLY_EXPECTED_DOCKER_BIN_SHA256}"
  original_formal_expected_docker_host="${FORMAL_READONLY_EXPECTED_DOCKER_HOST}"
  original_formal_docker_host="${FORMAL_DOCKER_HOST}"
  original_formal_docker_socket="${FORMAL_DOCKER_SOCKET_FINGERPRINT}"
  original_formal_container_id="${FORMAL_CONTAINER_ID}"
  original_formal_docker_realpath="${FORMAL_DOCKER_BIN_REALPATH}"
  original_formal_docker_sha="${FORMAL_DOCKER_BIN_SHA256}"
  original_formal_docker_identity="${FORMAL_DOCKER_BIN_IDENTITY}"
  original_expected_java_bin="${MAIN_DIRECTORY_V82_EXPECTED_JAVA_BIN}"
  original_expected_java_sha="${MAIN_DIRECTORY_V82_EXPECTED_JAVA_BIN_SHA256}"
  original_java_bin="${JAVA_BIN}"
  original_java_sha="${JAVA_BIN_SHA256}"
  original_java_identity="${JAVA_BIN_IDENTITY}"
  original_java_version="${JAVA_VERSION}"
  original_java_process_evidence="${CANDIDATE_JAVA_PROCESS_EVIDENCE}"
  original_formal_before="${FORMAL_BEFORE}"
  original_formal_after="${FORMAL_AFTER}"
  original_formal_boundary="${FORMAL_AUDIT_BEFORE_MAX_ID}"
  original_http_state="${HTTP_E2E_STATE}"
  original_formal_state="${FORMAL_STATE}"

  RUNTIME_DIR="${test_root}/runtime"
  STATE_FILE="${RUNTIME_DIR}/owned-state"
  CONFIG_FILE="${RUNTIME_DIR}/candidate.properties"
  LOG_FILE="${RUNTIME_DIR}/candidate.log"
  SECRETS_FILE="${RUNTIME_DIR}/generated-secrets"
  FROZEN_FORMAL_CONFIG="${RUNTIME_DIR}/formal-readonly-frozen.conf"
  DB_PORT="13306"
  CANDIDATE_PASSWORD="self-test-db-secret"
  JWT_SECRET="self-test-jwt-secret-with-more-than-32-characters"
  mkdir -m 700 "${RUNTIME_DIR}"
  local docker_socket_fixture="${RUNTIME_DIR}/docker.sock"
  DOCKER_SOCKET_FIXTURE="${docker_socket_fixture}" python3 -I - <<'PY'
import os
import socket

sock = socket.socket(socket.AF_UNIX, socket.SOCK_STREAM)
sock.bind(os.environ["DOCKER_SOCKET_FIXTURE"])
sock.close()
PY
  FORMAL_READONLY_EXPECTED_DOCKER_HOST="unix://${docker_socket_fixture}"
  bind_reviewed_docker_endpoint \
    || die "self-test: reviewed Docker socket could not be frozen"
  verify_frozen_docker_endpoint \
    || die "self-test: frozen Docker socket identity was rejected"
  pass "Docker daemon 使用独立审核的 Unix socket 与 inode 指纹"

  MAIN_DIRECTORY_V82_EXPECTED_JAVA_BIN="$(command -v java)"
  MAIN_DIRECTORY_V82_EXPECTED_JAVA_BIN_SHA256="$(
    shasum -a 256 "$(python3 -I -c \
      'import os,sys; print(os.path.realpath(sys.argv[1]))' \
      "${MAIN_DIRECTORY_V82_EXPECTED_JAVA_BIN}")" | awk '{print $1}'
  )"
  bind_reviewed_java_bin \
    || die "self-test: reviewed Java 21 path/SHA could not be frozen"
  verify_frozen_java_bin \
    || die "self-test: frozen Java path/SHA was rejected"
  local reviewed_java_sha="${MAIN_DIRECTORY_V82_EXPECTED_JAVA_BIN_SHA256}"
  MAIN_DIRECTORY_V82_EXPECTED_JAVA_BIN_SHA256="$(printf '0%.0s' {1..64})"
  ! bind_reviewed_java_bin \
    || die "self-test: mismatched independent Java SHA was accepted"
  MAIN_DIRECTORY_V82_EXPECTED_JAVA_BIN_SHA256="${reviewed_java_sha}"
  pass "候选 Java 21 真实路径、SHA 和执行权限被独立绑定"

  printf '%s\n' "self-test-secret" >"${SECRETS_FILE}"
  chmod 600 "${SECRETS_FILE}"
  write_candidate_config false none || die "self-test: private config failed"
  [[ "$(stat -f '%Lp' "${CONFIG_FILE}" 2>/dev/null || stat -c '%a' "${CONFIG_FILE}")" == "600" ]] \
    || die "self-test: config mode is not 0600"
  grep -Fqx 'server.address=127.0.0.1' "${CONFIG_FILE}" \
    && grep -Fqx 'spring.profiles.active=main-directory-v82-candidate' "${CONFIG_FILE}" \
    && grep -Fqx 'spring.task.scheduling.enabled=false' "${CONFIG_FILE}" \
    && grep -Fqx 'delivery.directory.projection.enabled=false' "${CONFIG_FILE}" \
    && grep -Fqx 'delivery.directory.projection.candidate-worker-isolation.enabled=false' \
      "${CONFIG_FILE}" \
    || die "self-test: loopback/scheduler config drift"
  pass "候选配置为 0600、loopback，且 objectification autopilot 条件关闭"

  helper_fixture="${RUNTIME_DIR}/formal-helper-fixture"
  cp -- "${ROOT_DIR}/scripts/dev/main-directory-formal-readonly-fingerprint.sh" \
    "${helper_fixture}"
  chmod 500 "${helper_fixture}"
  helper_fixture_sha="$(shasum -a 256 "${helper_fixture}" | awk '{print $1}')"
  [[ "${helper_fixture_sha}" == "${FORMAL_READONLY_HELPER_SHA256}" ]] \
    || die "self-test: main-owned helper SHA contract drift"
  chmod 700 "${helper_fixture}"
  printf '\n# tamper fixture\n' >>"${helper_fixture}"
  helper_fixture_sha="$(shasum -a 256 "${helper_fixture}" | awk '{print $1}')"
  [[ "${helper_fixture_sha}" != "${FORMAL_READONLY_HELPER_SHA256}" ]] \
    || die "self-test: helper tamper was not detected"
  pass "main-owned formal helper SHA 漂移和篡改会被拒绝"

  config_fixture="${RUNTIME_DIR}/formal-readonly-source.conf"
  cat >"${config_fixture}" <<'CONFIG'
schemaVersion=MAIN_DIRECTORY_FORMAL_READONLY_CONFIG_V1
transport=DOCKER_EXEC_SOCKET
dockerBin=/usr/bin/true
containerName=formal-fixture
database=delivery_fixture
username=directory_fixture
accountHost=localhost
password=aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa
CONFIG
  chmod 600 "${config_fixture}"
  FORMAL_READONLY_CONFIG_FILE="${config_fixture}"
  FORMAL_READONLY_REQUIRED_PRINCIPAL="directory_fixture@localhost"
  FORMAL_READONLY_EXPECTED_CONTAINER="formal-fixture"
  FORMAL_READONLY_EXPECTED_DATABASE="delivery_fixture"
  FORMAL_READONLY_EXPECTED_DOCKER_BIN="/usr/bin/true"
  FORMAL_READONLY_EXPECTED_DOCKER_BIN_SHA256="$(shasum -a 256 /usr/bin/true | awk '{print $1}')"
  is_private_0600_config "${config_fixture}" \
    || die "self-test: 0600 formal config was rejected"
  local reviewed_docker_sha="${FORMAL_READONLY_EXPECTED_DOCKER_BIN_SHA256}"
  FORMAL_READONLY_EXPECTED_DOCKER_BIN_SHA256="$(printf '0%.0s' {1..64})"
  ! freeze_formal_config \
    || die "self-test: mismatched independent Docker SHA was accepted"
  [[ ! -e "${FROZEN_FORMAL_CONFIG}" ]] \
    || die "self-test: rejected Docker identity still froze formal config"
  FORMAL_READONLY_EXPECTED_DOCKER_BIN_SHA256="${reviewed_docker_sha}"
  pass "正式 Docker 路径和 SHA 必须与独立审核值完全一致"
  freeze_formal_config || die "self-test: formal config freeze failed"
  [[ "$(stat -f '%Lp' "${FROZEN_FORMAL_CONFIG}" 2>/dev/null \
      || stat -c '%a' "${FROZEN_FORMAL_CONFIG}")" == "400" \
    && "${FORMAL_READONLY_CONFIG_TARGET}" \
      == "formal-fixture|delivery_fixture|directory_fixture@localhost" \
    && "${FORMAL_DOCKER_BIN_REALPATH}" == /* \
    && "${FORMAL_DOCKER_BIN_SHA256}" =~ ^[0-9a-f]{64}$ ]] \
    || die "self-test: frozen formal config metadata is invalid"
  printf '# source changed after freeze\n' >>"${config_fixture}"
  verify_frozen_formal_config \
    || die "self-test: source drift changed the frozen config"
  chmod 600 "${FROZEN_FORMAL_CONFIG}"
  printf '# frozen tamper\n' >>"${FROZEN_FORMAL_CONFIG}"
  chmod 400 "${FROZEN_FORMAL_CONFIG}"
  ! verify_frozen_formal_config \
    || die "self-test: frozen formal config tamper was not detected"
  pass "formal helper 只使用 0400 冻结配置，源文件漂移不影响本轮且冻结副本篡改必被拒绝"

  local body headers
  body="${RUNTIME_DIR}/fixture.body"
  headers="${RUNTIME_DIR}/fixture.headers"
  cat >"${body}" <<'JSON'
{"code":"OK","message":"success","data":{"projectId":"1","directoryId":"ldh_root","identityMode":"LEGACY_HYBRID","breadcrumbs":[],"items":[],"nextCursor":null,"hasMore":false,"total":0},"traceId":"self-test","timestamp":"2026-08-03T00:00:00Z"}
JSON
  printf 'HTTP/1.1 200\r\nContent-Type: application/json\r\nCache-Control: no-store\r\n\r\n' >"${headers}"
  chmod 600 "${body}" "${headers}"
  assert_http_artifact "self-test HTTP fixture" "${body}" "${headers}" 200 200 browser \
    || die "self-test: HTTP artifact allowlist failed"

  EVIDENCE_DIR="${test_root}/evidence"
  SUMMARY_FILE="${EVIDENCE_DIR}/summary.json"
  SUMMARY_TEMP_FILE="${EVIDENCE_DIR}/summary.tmp"
  SANITIZED_LOG_FILE="${EVIDENCE_DIR}/candidate-sanitized.log"
  mkdir -m 700 "${EVIDENCE_DIR}"
  FAIL=1
  write_summary 1 || die "self-test: failed summary write failed"
  jq -e '
    .status == "FAIL"
    and .stage == "FAILED"
    and .releaseEligible == false
    and .candidate.flywayState == "NOT_MEASURED"
    and .candidate.projectionState == "NOT_MEASURED"
    and .candidate.httpE2eState == "NOT_MEASURED"
    and .formalExpectedTarget.dockerBinRealpath == "/usr/bin/true"
    and (.formalExpectedTarget.dockerBinSha256 | length) == 64
    and .tests.fail >= 1
  ' "${SUMMARY_FILE}" >/dev/null || die "self-test: failure summary was optimistic"
  pass "任意失败摘要保持 FAIL>=1 且未测门槛为 NOT_MEASURED"

  EVIDENCE_DIR="${test_root}/allowed-summary-evidence"
  SUMMARY_FILE="${EVIDENCE_DIR}/summary.json"
  SUMMARY_TEMP_FILE="${EVIDENCE_DIR}/summary.tmp"
  SANITIZED_LOG_FILE="${EVIDENCE_DIR}/candidate-sanitized.log"
  mkdir -m 700 "${EVIDENCE_DIR}"
  FAIL=0
  HTTP_E2E_STATE="HTTP_E2E_PASS"
  FORMAL_STATE="PASS"
  FORMAL_BEFORE="${transition_before}"
  FORMAL_AFTER="$(formal_transition_fixture ALLOWED)"
  FORMAL_AUDIT_BEFORE_MAX_ID="$(formal_audit_max_id "${FORMAL_BEFORE}")"
  write_summary 0 || die "self-test: allowed audit summary write failed"
  jq -e '
    .status == "PASS_WITH_ALLOWED_AUDIT_APPEND"
    and .stage == "HTTP_E2E_PASS"
    and .releaseEligible == false
    and .releaseState == "NOT_RELEASED"
    and .formalAuditDelta.boundaryId == .formalAuditDelta.beforeMaxId
    and .formalAuditDelta.count == 2
    and .formalAuditDelta.allowedCount == 2
    and .formalAuditDelta.unexpectedCount == 0
    and .formalAuditDelta.attribution == "ALLOWED_MOBILE_REFRESH_ONLY"
    and (([.formalBefore, .formalAfter, .formalAuditDelta] | tostring
      | contains("targetId")) | not)
    and (([.formalBefore, .formalAfter, .formalAuditDelta] | tostring
      | contains("traceId")) | not)
    and (([.formalBefore, .formalAfter, .formalAuditDelta] | tostring
      | contains("detailsJson")) | not)
  ' "${SUMMARY_FILE}" >/dev/null \
    || die "self-test: allowed audit append summary was not fail-closed"
  pass "allowed audit append summary is PASS_WITH_ALLOWED_AUDIT_APPEND and NOT_RELEASED"

  EVIDENCE_DIR="${test_root}/race-evidence"
  SUMMARY_FILE="${EVIDENCE_DIR}/summary.json"
  SUMMARY_TEMP_FILE="${EVIDENCE_DIR}/summary.tmp"
  SANITIZED_LOG_FILE="${EVIDENCE_DIR}/candidate-sanitized.log"
  mkdir -m 700 "${EVIDENCE_DIR}"
  (set +e; write_summary 1 >/dev/null 2>&1; printf '%s\n' "$?" >"${test_root}/race-one") &
  local race_one=$!
  (set +e; write_summary 1 >/dev/null 2>&1; printf '%s\n' "$?" >"${test_root}/race-two") &
  local race_two=$!
  wait "${race_one}" || true
  wait "${race_two}" || true
  [[ "$(sort "${test_root}/race-one" "${test_root}/race-two" | tr '\n' ':')" == "0:1:" \
    && -f "${SUMMARY_FILE}" && ! -L "${SUMMARY_FILE}" ]] \
    || die "self-test: summary no-clobber publication did not select one winner"
  pass "summary 并发发布只允许一个 no-clobber 胜者"

  rm -rf -- "${test_root}"
  RUNTIME_DIR="${original_runtime}"
  STATE_FILE="${original_state}"
  CONFIG_FILE="${original_config}"
  LOG_FILE="${original_log}"
  EVIDENCE_DIR="${original_evidence}"
  SUMMARY_FILE="${original_summary}"
  SUMMARY_TEMP_FILE="${original_temp}"
  SANITIZED_LOG_FILE="${original_sanitized}"
  SECRETS_FILE="${original_secrets}"
  DB_PORT="${original_db_port}"
  CANDIDATE_PASSWORD="${original_db_password}"
  JWT_SECRET="${original_jwt}"
  FROZEN_FORMAL_CONFIG="${original_frozen_formal_config}"
  FORMAL_READONLY_CONFIG_FILE="${original_formal_config_source}"
  FORMAL_READONLY_REQUIRED_PRINCIPAL="${original_formal_principal}"
  FORMAL_READONLY_CONFIG_SHA256="${original_formal_config_sha}"
  FORMAL_READONLY_CONFIG_TARGET="${original_formal_target}"
  FORMAL_READONLY_EXPECTED_CONTAINER="${original_formal_expected_container}"
  FORMAL_READONLY_EXPECTED_DATABASE="${original_formal_expected_database}"
  FORMAL_READONLY_EXPECTED_DOCKER_BIN="${original_formal_expected_docker_bin}"
  FORMAL_READONLY_EXPECTED_DOCKER_BIN_SHA256="${original_formal_expected_docker_sha}"
  FORMAL_READONLY_EXPECTED_DOCKER_HOST="${original_formal_expected_docker_host}"
  FORMAL_DOCKER_HOST="${original_formal_docker_host}"
  FORMAL_DOCKER_SOCKET_FINGERPRINT="${original_formal_docker_socket}"
  FORMAL_CONTAINER_ID="${original_formal_container_id}"
  FORMAL_DOCKER_BIN_REALPATH="${original_formal_docker_realpath}"
  FORMAL_DOCKER_BIN_SHA256="${original_formal_docker_sha}"
  FORMAL_DOCKER_BIN_IDENTITY="${original_formal_docker_identity}"
  MAIN_DIRECTORY_V82_EXPECTED_JAVA_BIN="${original_expected_java_bin}"
  MAIN_DIRECTORY_V82_EXPECTED_JAVA_BIN_SHA256="${original_expected_java_sha}"
  JAVA_BIN="${original_java_bin}"
  JAVA_BIN_SHA256="${original_java_sha}"
  JAVA_BIN_IDENTITY="${original_java_identity}"
  JAVA_VERSION="${original_java_version}"
  CANDIDATE_JAVA_PROCESS_EVIDENCE="${original_java_process_evidence}"
  FORMAL_BEFORE="${original_formal_before}"
  FORMAL_AFTER="${original_formal_after}"
  FORMAL_AUDIT_BEFORE_MAX_ID="${original_formal_boundary}"
  HTTP_E2E_STATE="${original_http_state}"
  FORMAL_STATE="${original_formal_state}"
  FAIL="${original_fail}"
  SUMMARY_WRITTEN="false"
  [[ -z "$(listener_pids "${CANDIDATE_PORT}")" ]] \
    || die "self-test: 18184 已被占用；self-test 不得抢占"
  pass "self-test 未启动 MySQL、18184、候选 Java 或正式 worker"
  printf '\nMAIN-DIRECTORY V82 HTTP self-test: PASS=%s FAIL=%s\n' "${PASS}" "${FAIL}"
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
if [[ "${MODE}" != "--run" || "$#" -ne 1 ]]; then
  usage >&2
  exit 2
fi

# The finalizer is deliberately installed before dependency, JAR, manifest,
# helper, listener, Docker and evidence preflights.
trap cleanup EXIT
trap 'on_error "$?" "$LINENO"' ERR
trap 'exit 130' INT TERM

for command in openssl python3 shasum lsof curl jq git ps sed; do
  command -v "${command}" >/dev/null 2>&1 \
    || die "缺少隔离 HTTP 验收依赖：${command}"
done
JAVA_BIN="$(command -v java)"
[[ "${FORMAL_READONLY_EXPECTED_CONTAINER}" =~ ^[A-Za-z0-9][A-Za-z0-9_.-]{0,127}$ \
  && "${FORMAL_READONLY_EXPECTED_DATABASE}" =~ ^[A-Za-z][A-Za-z0-9_]{0,63}$ \
  && "${FORMAL_READONLY_EXPECTED_DOCKER_BIN}" == /* \
  && "${FORMAL_READONLY_EXPECTED_DOCKER_BIN_SHA256}" =~ ^[0-9a-f]{64}$ \
  && "${FORMAL_READONLY_EXPECTED_DOCKER_HOST}" == unix:///* \
  && "${MAIN_DIRECTORY_V82_EXPECTED_JAVA_BIN}" == /* \
  && "${MAIN_DIRECTORY_V82_EXPECTED_JAVA_BIN_SHA256}" =~ ^[0-9a-f]{64}$ ]] \
  || die "必须提供独立审核的正式 container/database/Docker 和 Java 路径/SHA-256"
bind_reviewed_gate_docker_bin \
  || die "验收 Docker 程序必须与独立审核的路径和 SHA-256 完全一致"
bind_reviewed_docker_endpoint \
  || die "验收 Docker daemon 必须是独立审核的本机 Unix socket"
freeze_docker_daemon_id \
  || die "无法冻结验收 Docker daemon ID"
bind_reviewed_java_bin \
  || die "候选 Java 必须是独立审核的 Java 21 路径和 SHA-256"
bind_clean_gate_inputs \
  || die "HTTP 门禁必须从 clean Git 执行并绑定脚本/契约测试 SHA-256"
resolve_mysql_image \
  || die "MySQL 镜像必须已存在且具备可记录的 immutable ID/RepoDigest"
RUNTIME_WORKER_ISOLATION_STATE="PENDING_RUNTIME_VERIFICATION"
prepare_evidence || die "无法创建本轮私有 evidence 目录"
write_state
mkdir -m 700 -- "${RUNTIME_DIR}/tmp"
generate_private_inputs
verify_build_manifest || die "候选 JAR 未与当前源码和 MAIN_DIRECTORY_V82_BUILD_V2 manifest 绑定"
pass "当前源码/JAR/build manifest SHA-256 已绑定"
[[ -z "$(listener_pids "${CANDIDATE_PORT}")" ]] \
  || die "18184 已被其他任务占用，拒绝抢占"
case "$(container_state)" in
  ABSENT) ;;
  EXISTS) die "同名 run-id MySQL 容器已存在，拒绝复用" ;;
  UNKNOWN) die "Docker 容器状态 UNKNOWN，拒绝创建候选资源" ;;
esac
is_private_executable "${FORMAL_READONLY_FINGERPRINT_HELPER}" \
  || die "必须提供当前用户私有的 FORMAL_READONLY_FINGERPRINT_HELPER"
freeze_formal_helper \
  || die "正式只读 helper 与 main-owned SHA-256 不一致或无法冻结"
is_private_0600_config "${FORMAL_READONLY_CONFIG_FILE}" \
  || die "必须提供 0600 FORMAL_READONLY_CONFIG_FILE"
formal_readonly_principal_preflight \
  || die "当前 main 环境没有合规专用只读账号；拒绝 root/hermes_agent_ro 或不完整授权"
freeze_formal_config \
  || die "无法将正式只读配置冻结为本轮 0400 私有副本"
freeze_formal_container_id \
  || die "无法冻结正式 MySQL 的 Docker daemon/socket/容器 ID"
FORMAL_BEFORE="$(formal_fingerprint before)" \
  || die "无法取得正式 PID/JAR/health/Flyway/业务与审计前缀指纹"
FORMAL_AUDIT_BEFORE_MAX_ID="$(formal_audit_max_id "${FORMAL_BEFORE}")" \
  || die "无法冻结正式审计前置最大 ID"
pass "正式 8080、SELECT-only helper 及 0400 连接配置已在候选资源前冻结"

[[ ! -e "${CONTAINER_ID_FILE}" && ! -L "${CONTAINER_ID_FILE}" ]] \
  || die "本轮 Docker cidfile 已存在，拒绝复用"
docker run -d --rm \
  --cidfile "${CONTAINER_ID_FILE}" \
  --name "${CONTAINER}" \
  --label "${CONTAINER_LABEL_KEY}=${RUN_ID}" \
  --label "${CONTAINER_PURPOSE_KEY}=${CONTAINER_PURPOSE}" \
  -p 127.0.0.1::3306 \
  --env-file "${MYSQL_ENV_FILE}" \
  "${MYSQL_IMAGE_ID}" \
  --log-bin-trust-function-creators=1 >/dev/null \
  || die "无法创建本轮 MySQL 容器"
recover_recorded_container_id \
  || die "Docker 已返回但私有 cidfile 无法恢复精确容器 ID"
[[ "${RECORDED_CONTAINER_ID}" =~ ^[0-9a-f]{64}$ ]] \
  || die "Docker 未返回精确 64 位容器 ID"
chmod 600 "${CONTAINER_ID_FILE}"
write_state_file
owned_container || die "新建容器的 run-id/purpose/ID 所有权校验失败"

client_config_ready="false"
for _ in {1..40}; do
  if install_mysql_client_config >/dev/null 2>&1; then
    client_config_ready="true"
    break
  fi
  sleep 0.25
done
[[ "${client_config_ready}" == "true" ]] || die "无法通过 stdin 安装私有 MySQL client 配置"
mysql_ready="false"
for _ in {1..180}; do
  if mysql_root 'SELECT 1;' >/dev/null 2>&1; then
    mysql_ready="true"
    break
  fi
  sleep 0.5
done
[[ "${mysql_ready}" == "true" ]] || die "run-id MySQL 8.4 未就绪"
DB_PORT="$(docker port "${RECORDED_CONTAINER_ID}" 3306/tcp \
  | sed -nE 's#.*:([0-9]+)$#\1#p' | head -1)"
[[ "${DB_PORT}" =~ ^[0-9]+$ ]] || die "无法解析隔离 MySQL loopback 随机端口"

mysql_root "
  CREATE DATABASE \`${CANDIDATE_DB}\`
    CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci;
  CREATE USER '${CANDIDATE_USER}'@'%' IDENTIFIED BY '${CANDIDATE_PASSWORD}';
  GRANT ALL PRIVILEGES ON \`${CANDIDATE_DB}\`.* TO '${CANDIDATE_USER}'@'%';
"
if [[ "$(mysql_root "SHOW GRANTS FOR '${CANDIDATE_USER}'@'%';")" == *"\`${CANDIDATE_DB}\`.*"* ]]; then
  pass "候选数据库账号只授权本 run-id schema"
else
  die "候选数据库账号隔离授权失败"
fi

# Phase 1: V1 -> V82 runs without any HTTP listener. This prevents migration
# seed credentials from ever becoming reachable, even on loopback.
start_candidate false none
for _ in {1..300}; do
  FLYWAY_STATE="$(mysql_db "
    SELECT CONCAT(MAX(CAST(version AS UNSIGNED)), ':',
                  SUM(CASE WHEN success = 0 THEN 1 ELSE 0 END))
    FROM flyway_schema_history WHERE version IS NOT NULL;
  " 2>/dev/null || true)"
  [[ "${FLYWAY_STATE}" == "82:0" ]] && break
  candidate_pid_owned "${CANDIDATE_PID}" || break
  sleep 0.2
done
[[ "${FLYWAY_STATE}" == "82:0" ]] || {
  show_sanitized_tail || true
  die "候选 JAR Flyway 未达到 V82:0（实际 ${FLYWAY_STATE}）"
}
pass "候选 JAR 在无 Web 隔离进程中完成 V1->V82"
stop_candidate || die "Flyway 阶段候选进程未按精确 PID 清理"
[[ -z "$(listener_pids "${CANDIDATE_PORT}")" ]] \
  || die "Flyway 阶段后 18184 未释放"

ACCESS_HASH="$(token_digest "${ACCESS_TOKEN}")"
REFRESH_HASH="$(token_digest "${REFRESH_TOKEN}")"
UNIQUE_MARKER="V82_HTTP_UNIQUE_${SHORT_ID}"

# Disable and randomize migration seed identities before the HTTP phase.
mysql_db "
  UPDATE core_users
  SET username=CONCAT('${SEED_USERNAME}.', id),
      password_hash='{noop}${SEED_PASSWORD}',
      status='DISABLED', deleted=1, auth_version=auth_version+1
  WHERE id IN (1, 2);
  UPDATE core_user_system_roles SET deleted=1 WHERE user_id IN (1, 2);
  UPDATE core_user_project_roles SET deleted=1 WHERE user_id IN (1, 2);

  UPDATE data_project_storage_workspaces
  SET storage_mode='OBJECT_PRIMARY', workspace_status='READY'
  WHERE storage_mode='LEGACY_HYBRID' AND deleted=0;

  INSERT INTO core_users (
    username, password_hash, display_name, status, account_type, auth_version
  ) VALUES (
    'directory.http.${SHORT_ID}.$(openssl rand -hex 3)',
    '{noop}${TEST_ACCOUNT_PASSWORD}',
    '目录映射隔离项目管理员', 'ACTIVE', 'COMPANY', 1
  );
  SET @user_id = LAST_INSERT_ID();

  INSERT INTO core_projects (code, name, industry_type, status)
  VALUES ('DIR-HTTP-${SHORT_ID}', '目录映射 HTTP 隔离项目', 'BIM', 'ACTIVE');
  SET @project_id = LAST_INSERT_ID();

  INSERT INTO data_nas_directory_records (
    project_id, parent_id, relative_path, display_name,
    parent_relative_path, sort_order, directory_mode,
    legacy_identity_source, directory_identity_digest,
    root_node, status
  ) VALUES (
    @project_id, NULL, '', '项目文件', NULL, 0, 'LEGACY_NAS',
    'STORED_ID', NULL, 1, 'ACTIVE'
  );
  SET @root_id = LAST_INSERT_ID();

  INSERT INTO data_project_storage_workspaces (
    project_id, namespace_key, root_directory_id,
    storage_provider, storage_mode, workspace_status,
    directory_projection_state
  ) VALUES (
    @project_id, REPLACE(UUID(), '-', ''), @root_id,
    'MINIO', 'LEGACY_HYBRID', 'LEGACY_COMPATIBLE', 'FALLBACK'
  );
  SET @namespace = (
    SELECT namespace_key FROM data_project_storage_workspaces
    WHERE project_id=@project_id
  );
  UPDATE data_nas_directory_records
  SET directory_identity_digest=SHA2(CONCAT(@namespace, ':D:', id), 256)
  WHERE id=@root_id AND project_id=@project_id;

  INSERT INTO data_asset_project_path_mappings (
    project_id, provider_code, nas_path, match_strategy, enabled, sort_order
  ) VALUES (@project_id, 'NAS', '/srv/company/project', 'PREFIX', 1, 0);

  INSERT INTO data_file_resources (
    project_id, original_name, file_kind, mime_type, size_bytes,
    storage_uri, storage_provider, storage_key, logical_path,
    checksum, process_status, source_type
  ) VALUES
  (
    @project_id, '${UNIQUE_MARKER}.ifc', 'MODEL', 'application/octet-stream', 2048,
    CONCAT('nas:///isolated/', @project_id, '/${UNIQUE_MARKER}.ifc'),
    'NAS', CONCAT('/srv/company/project/深层目录A/深化目录B/交付目录C/${UNIQUE_MARKER}.ifc'),
    CONCAT('/srv/company/project/深层目录A/深化目录B/交付目录C/${UNIQUE_MARKER}.ifc'),
    SHA2('${UNIQUE_MARKER}', 256), 'ACTIVE', 'NAS_SCAN'
  ),
  (
    @project_id, '根目录分页甲-${SHORT_ID}.pdf', 'DOCUMENT', 'application/pdf', 1024,
    CONCAT('nas:///isolated/', @project_id, '/page-a.pdf'),
    'NAS', '/srv/company/project/根目录分页甲.pdf',
    '/srv/company/project/根目录分页甲.pdf', SHA2('page-a-${SHORT_ID}', 256),
    'ACTIVE', 'NAS_SCAN'
  ),
  (
    @project_id, '根目录分页乙-${SHORT_ID}.pdf', 'DOCUMENT', 'application/pdf', 1024,
    CONCAT('nas:///isolated/', @project_id, '/page-b.pdf'),
    'NAS', '/srv/company/project/根目录分页乙.pdf',
    '/srv/company/project/根目录分页乙.pdf', SHA2('page-b-${SHORT_ID}', 256),
    'ACTIVE', 'NAS_SCAN'
  );

  INSERT INTO core_user_project_roles (
    user_id, project_id, role_id, grant_source, created_by, updated_by, deleted
  ) SELECT @user_id, @project_id, role.id, 'MANUAL', @user_id, @user_id, 0
    FROM core_roles role WHERE role.code='PROJECT_ADMIN' AND role.deleted=0;

  INSERT INTO mobile_device_sessions (
    user_id, user_auth_version, device_id, device_name, platform, system_info,
    access_token_hash, refresh_token_hash,
    access_expires_at, refresh_expires_at, current_project_id,
    status, rotation_counter, last_seen_at
  ) VALUES (
    @user_id, 1, 'directory-http-${SHORT_ID}', 'V82 HTTP isolated',
    'WECHAT_MINIAPP', 'run-id isolated', '${ACCESS_HASH}', '${REFRESH_HASH}',
    DATE_ADD(UTC_TIMESTAMP(), INTERVAL 30 MINUTE),
    DATE_ADD(UTC_TIMESTAMP(), INTERVAL 1 DAY),
    @project_id, 'ACTIVE', 0, UTC_TIMESTAMP()
  );
"

PROJECT_ID="$(mysql_db "SELECT id FROM core_projects WHERE code='DIR-HTTP-${SHORT_ID}';")"
USER_ID="$(mysql_db "SELECT user_id FROM mobile_device_sessions WHERE device_id='directory-http-${SHORT_ID}';")"
DEEP_FILE_DB_ID="$(mysql_db "SELECT id FROM data_file_resources WHERE project_id=${PROJECT_ID} AND original_name='${UNIQUE_MARKER}.ifc';")"
[[ "${PROJECT_ID}" =~ ^[1-9][0-9]*$ && "${USER_ID}" =~ ^[1-9][0-9]*$
  && "${DEEP_FILE_DB_ID}" =~ ^[1-9][0-9]*$ ]] \
  || die "隔离项目、随机项目管理员或唯一深层文件夹具无效"
KNOWN_SEED_STATE="$(mysql_db "
  SELECT COUNT(*) FROM core_users
  WHERE id IN (1,2)
    AND (username NOT LIKE '${SEED_USERNAME}.%'
      OR password_hash <> '{noop}${SEED_PASSWORD}'
      OR status <> 'DISABLED' OR deleted <> 1);
")"
[[ "${KNOWN_SEED_STATE}" == "0" ]] \
  || die "迁移种子账号未在 HTTP 启动前随机化并禁用"
pass "JWT、迁移种子身份和候选项目账号均为本轮随机值"

CLAIMABLE_COUNT="$(mysql_db "
  SELECT COUNT(*) FROM data_project_storage_workspaces
  WHERE storage_mode='LEGACY_HYBRID' AND deleted=0 AND project_id=${PROJECT_ID};
")"
ALL_LEGACY_COUNT="$(mysql_db "
  SELECT COUNT(*) FROM data_project_storage_workspaces
  WHERE storage_mode='LEGACY_HYBRID' AND deleted=0;
")"
[[ "${CLAIMABLE_COUNT}" == "1" && "${ALL_LEGACY_COUNT}" == "1" ]] \
  || die "隔离调度器并非只开放目标项目"
pass "隔离库只开放本 run-id 的目录投影项目"
WORKER_FINGERPRINT_BEFORE="$(non_projection_worker_fingerprint)"
[[ "${WORKER_FINGERPRINT_BEFORE}" =~ ^[0-9A-Fa-f]{64}$ ]] \
  || die "无法建立非目录 worker 前置指纹"

# Phase 2 uses a code-level profile that excludes every non-directory
# @Scheduled Bean and self-managed worker thread pool. Its pre-instantiation
# verifier emits one exact marker only after the bean inventory is accepted.
start_candidate true servlet
verify_candidate_worker_isolation_marker \
  || die "目录映射专用 profile 未通过 Bean 级运行时隔离验证"
RUNTIME_WORKER_ISOLATION_STATE="VERIFIED_DIRECTORY_ONLY_BEAN_PROFILE"
pass "18184 仅注册目录投影调度器，其他 Worker 在实例化前被排除"
CANDIDATE_CONNECTION_STATE="$(mysql_root "
  SELECT CONCAT(
    COALESCE(SUM(USER='${CANDIDATE_USER}' AND DB='${CANDIDATE_DB}'), 0), ':',
    COALESCE(SUM(USER='${CANDIDATE_USER}' AND COALESCE(DB, '')<>'${CANDIDATE_DB}'), 0), ':',
    COALESCE(SUM(USER<>'${CANDIDATE_USER}' AND DB='${CANDIDATE_DB}'), 0)
  )
  FROM information_schema.PROCESSLIST WHERE ID<>CONNECTION_ID();
")"
[[ "${CANDIDATE_CONNECTION_STATE}" =~ ^[1-9][0-9]*:0:0$ ]] \
  || die "候选 Java 未证明只以本轮账号连接本轮 schema（${CANDIDATE_CONNECTION_STATE}）"
pass "候选 Java 连接仅使用本轮账号与本轮 schema"
READY_STATE=""
for _ in {1..300}; do
  READY_STATE="$(mysql_db "
    SELECT CONCAT(
      workspace.directory_projection_state, ':', job.projection_status, ':',
      job.eligible_file_count, ':', job.bound_file_count, ':',
      job.uncovered_file_count, ':',
      workspace.directory_projection_generation, ':', job.projection_generation
    )
    FROM data_project_storage_workspaces workspace
    JOIN data_legacy_directory_projection_jobs job ON job.project_id=workspace.project_id
    WHERE workspace.project_id=${PROJECT_ID};
  " 2>/dev/null || true)"
  [[ "${READY_STATE}" == "READY:READY:3:3:0:"* ]] && break
  sleep 0.2
done
if [[ ! "${READY_STATE}" =~ ^READY:READY:3:3:0:([0-9]+):([0-9]+)$
  || "${BASH_REMATCH[1]:-}" != "${BASH_REMATCH[2]:-}" ]]; then
  show_sanitized_tail || true
  die "目录投影未达到 workspace/job READY 与 100% 覆盖（${READY_STATE}）"
fi
PROJECTION_STATE="READY:READY:3:3:0;coverage=100%"
pass "目录投影 workspace/job READY，3/3 绑定且 coverage=100%"

capture_http "unauth" noauth \
  "${BASE_URL}/api/mobile/v1/projects/${PROJECT_ID}/files-v2/root" \
  || die "未登录错误响应无法捕获"
UNAUTH_BODY="${HTTP_BODY_FILE}"
UNAUTH_HEADERS="${HTTP_HEADERS_FILE}"
UNAUTH_STATUS="${HTTP_STATUS}"
assert_http_artifact "未登录目录查询" "${UNAUTH_BODY}" "${UNAUTH_HEADERS}" \
  "${UNAUTH_STATUS}" "401,403" error || die "未登录目录查询未 fail-closed"

capture_http "root-first" auth \
  "${BASE_URL}/api/mobile/v1/projects/${PROJECT_ID}/files-v2/root?limit=1" \
  || die "READY 根目录 HTTP 失败"
ROOT_FIRST_BODY="${HTTP_BODY_FILE}"
ROOT_FIRST_HEADERS="${HTTP_HEADERS_FILE}"
assert_http_artifact "READY 根目录真实 HTTP 查询" "${ROOT_FIRST_BODY}" \
  "${ROOT_FIRST_HEADERS}" "${HTTP_STATUS}" 200 browser || die "READY 根目录响应审计失败"
ROOT_CURSOR="$(json_file_value "${ROOT_FIRST_BODY}" "data['nextCursor']")"
ROOT_FIRST_KEY="$(json_file_value "${ROOT_FIRST_BODY}" "data['items'][0]['access']['identity']['directoryId'] or data['items'][0]['access']['identity']['fileId']")"
if [[ "$(json_file_value "${ROOT_FIRST_BODY}" "data['identityMode'] == 'LEGACY_HYBRID' and data['hasMore'] and data['total'] == 3 and len(data['items']) == 1")" == "true"
  && "${ROOT_CURSOR}" == ufc_* ]]; then
  pass "READY 根目录采用服务端游标分页而非全量读取"
else
  fail "根目录 READY/分页语义异常"
fi

capture_http "root-second" auth \
  "${BASE_URL}/api/mobile/v1/projects/${PROJECT_ID}/files-v2/root" \
  --get --data-urlencode 'limit=1' --data-urlencode "cursor=${ROOT_CURSOR}" \
  || die "根目录下一页游标 HTTP 失败"
ROOT_SECOND_BODY="${HTTP_BODY_FILE}"
ROOT_SECOND_HEADERS="${HTTP_HEADERS_FILE}"
assert_http_artifact "根目录下一页游标查询" "${ROOT_SECOND_BODY}" \
  "${ROOT_SECOND_HEADERS}" "${HTTP_STATUS}" 200 browser || die "下一页响应审计失败"
ROOT_SECOND_KEY="$(json_file_value "${ROOT_SECOND_BODY}" "data['items'][0]['access']['identity']['directoryId'] or data['items'][0]['access']['identity']['fileId']")"
if [[ -n "${ROOT_FIRST_KEY}" && -n "${ROOT_SECOND_KEY}"
  && "${ROOT_FIRST_KEY}" != "${ROOT_SECOND_KEY}" ]]; then
  pass "分页前后无重复资源"
else
  fail "分页资源重复或缺失"
fi

capture_http "root-all" auth \
  "${BASE_URL}/api/mobile/v1/projects/${PROJECT_ID}/files-v2/root?limit=20" \
  || die "根目录全层 HTTP 失败"
ROOT_ALL_BODY="${HTTP_BODY_FILE}"
ROOT_ALL_HEADERS="${HTTP_HEADERS_FILE}"
assert_http_artifact "根目录当前层" "${ROOT_ALL_BODY}" "${ROOT_ALL_HEADERS}" \
  "${HTTP_STATUS}" 200 browser || die "根目录当前层响应审计失败"
DEEP_A_ID="$(json_file_value "${ROOT_ALL_BODY}" "next((item['access']['identity']['directoryId'] for item in data['items'] if item['name'] == '深层目录A'), '')")"
DEEP_A_DIGEST="$(mysql_db "
  SELECT directory_identity_digest FROM data_nas_directory_records
  WHERE project_id=${PROJECT_ID} AND BINARY relative_path=BINARY '深层目录A';
")"
if [[ "${DEEP_A_ID}" == "ldh_${DEEP_A_DIGEST}" && "${DEEP_A_ID}" =~ ^ldh_[0-9a-f]{64}$ ]]; then
  pass "目录 opaque handle 与持久化身份 digest 一致"
else
  die "深层一级目录未使用 READY digest opaque handle"
fi

capture_http "entries-a" auth \
  "${BASE_URL}/api/mobile/v1/projects/${PROJECT_ID}/files-v2/directories/${DEEP_A_ID}/entries?limit=20" \
  || die "深层目录第一级 HTTP 失败"
ENTRIES_A_BODY="${HTTP_BODY_FILE}"
ENTRIES_A_HEADERS="${HTTP_HEADERS_FILE}"
assert_http_artifact "深层目录第一级按层读取" "${ENTRIES_A_BODY}" \
  "${ENTRIES_A_HEADERS}" "${HTTP_STATUS}" 200 browser || die "第一级目录响应审计失败"
DEEP_B_ID="$(json_file_value "${ENTRIES_A_BODY}" "next((item['access']['identity']['directoryId'] for item in data['items'] if item['name'] == '深化目录B'), '')")"

capture_http "entries-b" auth \
  "${BASE_URL}/api/mobile/v1/projects/${PROJECT_ID}/files-v2/directories/${DEEP_B_ID}/entries?limit=20" \
  || die "深层目录第二级 HTTP 失败"
ENTRIES_B_BODY="${HTTP_BODY_FILE}"
ENTRIES_B_HEADERS="${HTTP_HEADERS_FILE}"
assert_http_artifact "深层目录第二级按层读取" "${ENTRIES_B_BODY}" \
  "${ENTRIES_B_HEADERS}" "${HTTP_STATUS}" 200 browser || die "第二级目录响应审计失败"
DEEP_C_ID="$(json_file_value "${ENTRIES_B_BODY}" "next((item['access']['identity']['directoryId'] for item in data['items'] if item['name'] == '交付目录C'), '')")"

capture_http "entries-c" auth \
  "${BASE_URL}/api/mobile/v1/projects/${PROJECT_ID}/files-v2/directories/${DEEP_C_ID}/entries?limit=20" \
  || die "深层目录第三级 HTTP 失败"
ENTRIES_C_BODY="${HTTP_BODY_FILE}"
ENTRIES_C_HEADERS="${HTTP_HEADERS_FILE}"
assert_http_artifact "深层目录第三级返回唯一文件" "${ENTRIES_C_BODY}" \
  "${ENTRIES_C_HEADERS}" "${HTTP_STATUS}" 200 browser || die "第三级目录响应审计失败"
DEEP_FILE_ID="$(json_file_value "${ENTRIES_C_BODY}" "next((item['access']['identity']['fileId'] for item in data['items'] if item['name'] == '${UNIQUE_MARKER}.ifc'), '')")"
DEEP_ASSET_UUID="$(mysql_db "SELECT asset_uuid FROM data_file_resources WHERE id=${DEEP_FILE_DB_ID} AND project_id=${PROJECT_ID};")"
if [[ "${DEEP_FILE_ID}" == "lfh_${DEEP_ASSET_UUID}"
  && "$(json_file_value "${ENTRIES_C_BODY}" "len(data['breadcrumbs']) == 4 and data['total'] == 1")" == "true" ]]; then
  pass "唯一深层 logical_path 已映射且 file handle 不暴露数据库主键"
else
  die "深层 logical_path 或 opaque file handle 异常"
fi

capture_http "search" auth \
  "${BASE_URL}/api/mobile/v1/projects/${PROJECT_ID}/files-v2/search" \
  --get --data-urlencode "q=${UNIQUE_MARKER}" --data-urlencode 'scope=PROJECT' \
  --data-urlencode 'limit=1' || die "项目级搜索 HTTP 失败"
SEARCH_BODY="${HTTP_BODY_FILE}"
SEARCH_HEADERS="${HTTP_HEADERS_FILE}"
assert_http_artifact "项目级搜索唯一深层文件" "${SEARCH_BODY}" "${SEARCH_HEADERS}" \
  "${HTTP_STATUS}" 200 browser || die "搜索响应审计失败"
SEARCH_FILE_ID="$(json_file_value "${SEARCH_BODY}" "next((item['access']['identity']['fileId'] for item in data['items'] if item['name'] == '${UNIQUE_MARKER}.ifc'), '')")"
if [[ "${SEARCH_FILE_ID}" == "${DEEP_FILE_ID}"
  && "$(json_file_value "${SEARCH_BODY}" "data['total'] == 1 and len(data['items']) == 1")" == "true" ]]; then
  pass "目录、搜索返回同一个 opaque file handle"
else
  fail "目录与搜索文件身份不一致"
fi

capture_http "detail" auth \
  "${BASE_URL}/api/mobile/v1/projects/${PROJECT_ID}/files-v2/files/${DEEP_FILE_ID}" \
  || die "唯一深层文件详情 HTTP 失败"
DETAIL_BODY="${HTTP_BODY_FILE}"
DETAIL_HEADERS="${HTTP_HEADERS_FILE}"
assert_http_artifact "唯一深层文件详情" "${DETAIL_BODY}" "${DETAIL_HEADERS}" \
  "${HTTP_STATUS}" 200 detail || die "详情响应审计失败"
if [[ "$(json_file_value "${DETAIL_BODY}" "data['access']['identity']['fileId'] == '${DEEP_FILE_ID}' and data['name'] == '${UNIQUE_MARKER}.ifc'")" == "true" ]]; then
  pass "目录、搜索、详情身份一致"
else
  fail "详情与目录/搜索身份不一致"
fi

mysql_db "
  UPDATE core_user_project_roles SET deleted=1
  WHERE user_id=${USER_ID} AND project_id=${PROJECT_ID} AND deleted=0;
"
capture_http "revoked" auth \
  "${BASE_URL}/api/mobile/v1/projects/${PROJECT_ID}/files-v2/root" \
  || die "撤权后错误响应无法捕获"
REVOKED_BODY="${HTTP_BODY_FILE}"
REVOKED_HEADERS="${HTTP_HEADERS_FILE}"
REVOKED_STATUS="${HTTP_STATUS}"
assert_http_artifact "项目成员撤权后旧移动 token 立即失效" \
  "${REVOKED_BODY}" "${REVOKED_HEADERS}" "${REVOKED_STATUS}" "403,404" error \
  || die "撤权后旧 token 仍可读取目录或响应不安全"

WORKER_FINGERPRINT_AFTER="$(non_projection_worker_fingerprint)"
if [[ "${WORKER_FINGERPRINT_AFTER}" == "${WORKER_FINGERPRINT_BEFORE}" ]]; then
  WORKER_STATE="PASS"
  pass "对象化/资产/NAS/Blender/BIM-LW/通知/清理 worker 数据指纹未变"
else
  WORKER_STATE="FAIL"
  fail "非目录 projection worker 表指纹发生变化"
fi
if [[ "${FAIL}" -ne 0 ]]; then
  die "HTTP 验收存在失败断言"
fi
HTTP_E2E_STATE="HTTP_E2E_PASS"
pass "HTTP_E2E_PASS；结果仍为 NOT_RELEASED，本门禁未操作正式 worker"
