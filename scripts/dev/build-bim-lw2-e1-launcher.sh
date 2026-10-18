#!/bin/bash -p
[[ $- == *p* ]] || exit 2
trap - DEBUG RETURN
unset BASH_ENV ENV CDPATH GIT_DIR GIT_WORK_TREE JAVA_TOOL_OPTIONS \
  JDK_JAVA_OPTIONS MAVEN_ARGS MAVEN_OPTS
set -Eeuo pipefail
set +x
umask 077

readonly FIXED_PATH="/usr/bin:/bin:/usr/sbin:/sbin"
export PATH="${FIXED_PATH}"
readonly ROOT_DIR="$(CDPATH= cd -- "$(/usr/bin/dirname -- "$0")/../.." && pwd)"
readonly SOURCE="${ROOT_DIR}/scripts/dev/native/bim-lw2-e1-launcher.c"
readonly OUTPUT="${1:-}"
readonly HELPER_SHA256="${2:-UNCONFIGURED}"
readonly WRAPPER_SHA256="${3:-UNCONFIGURED}"
readonly EXPORTER_SHA256="${4:-UNCONFIGURED}"
readonly RUNTIME_SHA256="${5:-UNCONFIGURED}"
readonly CANARY_EXECUTOR_SHA256="${6:-UNCONFIGURED}"
readonly CANARY_SCRIPT_SHA256="${7:-UNCONFIGURED}"
readonly CANARY_RUNNER_SHA256="${8:-UNCONFIGURED}"
readonly MYSQL_IMAGE="${9:-UNCONFIGURED}"
readonly MINIO_IMAGE="${10:-UNCONFIGURED}"
readonly IFC_IMAGE="${11:-UNCONFIGURED}"
readonly IFC_BUILD="${12:-UNCONFIGURED}"
readonly FRAGMENTS_IMAGE="${13:-UNCONFIGURED}"
readonly FORMAL_STATE_ANCHOR="${14:-/private/var/db/zhuoyu/acceptance/bim-lw2-e1-formal-state}"
readonly FORMAL_STATE_ANCHOR_OWNER="${15:-0}"
readonly WORKER_ACCOUNT="${16:-UNCONFIGURED}"
readonly WORKER_UID="${17:-0}"
readonly WORKER_GID="${18:-0}"
readonly WORKER_HOME="${19:-UNCONFIGURED}"
readonly WORKER_SHELL="${20:-UNCONFIGURED}"
readonly FORMAL_PYTHON_PATH="${21:-/usr/bin/python3}"
readonly FORMAL_PYTHON_SHA256="${22:-12bed4523661307059b879b9b54e77a73176e9d27d27a0e40363271d8f0668ba}"

is_canonical_absolute_path() {
  local value="${1:-}"
  [[ "${value}" =~ ^/[A-Za-z0-9._-]+(/[A-Za-z0-9._-]+)*$ \
    && "${value}" != */. && "${value}" != */.. \
    && "${value}" != *"/./"* && "${value}" != *"/../"* ]]
}

[[ "$#" -ge 1 && "$#" -le 22 && "${OUTPUT}" == /* \
  && -f "${SOURCE}" && ! -L "${SOURCE}" ]] || exit 2
[[ "${FORMAL_STATE_ANCHOR}" == /* \
  && "${FORMAL_STATE_ANCHOR}" != *'"'* \
  && "${FORMAL_STATE_ANCHOR}" != *'\'* \
  && "${FORMAL_STATE_ANCHOR_OWNER}" =~ ^[0-9]+$ ]] || exit 2
[[ "${WORKER_ACCOUNT}" == UNCONFIGURED \
  || "${WORKER_ACCOUNT}" =~ ^[a-z_][a-z0-9_-]{0,31}$ ]] || exit 2
[[ "${WORKER_UID}" =~ ^[0-9]+$ && "${WORKER_GID}" =~ ^[0-9]+$ ]] \
  || exit 2
if [[ "${WORKER_HOME}" != UNCONFIGURED ]]; then
  is_canonical_absolute_path "${WORKER_HOME}" || exit 2
fi
if [[ "${WORKER_SHELL}" != UNCONFIGURED ]]; then
  [[ "${WORKER_SHELL}" == /*/nologin ]] || exit 2
  is_canonical_absolute_path "${WORKER_SHELL}" || exit 2
fi
is_canonical_absolute_path "${FORMAL_PYTHON_PATH}" || exit 2
[[ "${FORMAL_PYTHON_SHA256}" =~ ^[0-9a-f]{64}$ ]] || exit 2
for digest in \
  "${HELPER_SHA256}" "${WRAPPER_SHA256}" "${EXPORTER_SHA256}" \
  "${RUNTIME_SHA256}" "${CANARY_EXECUTOR_SHA256}" \
  "${CANARY_SCRIPT_SHA256}" "${CANARY_RUNNER_SHA256}"; do
  [[ "${digest}" == UNCONFIGURED || "${digest}" =~ ^[0-9a-f]{64}$ ]] \
    || exit 2
done
for image in "${MYSQL_IMAGE}" "${MINIO_IMAGE}"; do
  [[ "${image}" == UNCONFIGURED \
    || "${image}" =~ ^[A-Za-z0-9][A-Za-z0-9./:_-]*@sha256:[0-9a-f]{64}$ ]] \
    || exit 2
done
[[ "${IFC_IMAGE}" == UNCONFIGURED \
  || "${IFC_IMAGE}" =~ ^[A-Za-z0-9][A-Za-z0-9./:_-]*@sha256:[0-9a-f]{64}$ ]] \
  || exit 2
[[ "${FRAGMENTS_IMAGE}" == UNCONFIGURED \
  || "${FRAGMENTS_IMAGE}" =~ ^[A-Za-z0-9][A-Za-z0-9./:_-]*@sha256:[0-9a-f]{64}$ ]] \
  || exit 2
[[ "${IFC_BUILD}" == UNCONFIGURED \
  || "${IFC_BUILD}" =~ ^[A-Za-z0-9._-]{1,96}$ ]] || exit 2

readonly OUTPUT_PARENT="$(/usr/bin/dirname -- "${OUTPUT}")"
readonly OUTPUT_NAME="$(/usr/bin/basename -- "${OUTPUT}")"
[[ -d "${OUTPUT_PARENT}" && ! -L "${OUTPUT_PARENT}" \
  && ! -e "${OUTPUT}" && ! -L "${OUTPUT}" \
  && "${OUTPUT_NAME}" != .* && "${OUTPUT_NAME}" != */* ]] || exit 2
readonly PARTIAL="${OUTPUT_PARENT}/.${OUTPUT_NAME}.partial.$$"
COMPILER_TMPDIR=""

cleanup() {
  [[ ! -e "${PARTIAL}" ]] || /bin/rm -f -- "${PARTIAL}"
  [[ -z "${COMPILER_TMPDIR}" || ! -e "${COMPILER_TMPDIR}" ]] \
    || /bin/rm -rf -- "${COMPILER_TMPDIR}"
}
trap cleanup EXIT HUP INT TERM

create_compiler_tmpdir() {
  local candidate identity operating_system
  candidate="$(
    /usr/bin/mktemp -d /tmp/bim-lw2-e1-launcher-compiler.XXXXXX
  )" || exit 2
  [[ "${candidate}" == /tmp/bim-lw2-e1-launcher-compiler.?????? ]] || exit 2
  COMPILER_TMPDIR="${candidate}"
  [[ -d "${candidate}" && ! -L "${candidate}" && -O "${candidate}" ]] \
    || exit 2
  /bin/chmod 0700 "${candidate}" || exit 2
  operating_system="$(/usr/bin/uname -s)" || exit 2
  case "${operating_system}" in
    Darwin)
      identity="$(/usr/bin/stat -f '%u:%Lp' "${candidate}")" || exit 2
      ;;
    Linux)
      identity="$(/usr/bin/stat -c '%u:%a' "${candidate}")" || exit 2
      ;;
    *)
      exit 2
      ;;
  esac
  [[ "${identity}" == "${EUID}:700" ]] || exit 2
}

create_compiler_tmpdir
readonly COMPILER_TMPDIR

/usr/bin/env -i \
  PATH="${FIXED_PATH}" \
  TMPDIR="${COMPILER_TMPDIR}" \
  /usr/bin/clang \
  -std=c17 \
  -O2 \
  -Wall \
  -Wextra \
  -Werror \
  -Wpedantic \
  -fstack-protector-strong \
  -D_FORTIFY_SOURCE=2 \
  -DE1_CONSUMPTION_HELPER_SHA256=\"${HELPER_SHA256}\" \
  -DE1_WRAPPER_SHA256=\"${WRAPPER_SHA256}\" \
  -DE1_SOURCE_EXPORTER_SHA256=\"${EXPORTER_SHA256}\" \
  -DE1_ROOTLESS_RUNTIME_SHA256=\"${RUNTIME_SHA256}\" \
  -DE1_CANARY_EXECUTOR_SHA256=\"${CANARY_EXECUTOR_SHA256}\" \
  -DE1_CANARY_SCRIPT_SHA256=\"${CANARY_SCRIPT_SHA256}\" \
  -DE1_CANARY_RUNNER_SHA256=\"${CANARY_RUNNER_SHA256}\" \
  -DE1_MYSQL_IMAGE=\"${MYSQL_IMAGE}\" \
  -DE1_MINIO_IMAGE=\"${MINIO_IMAGE}\" \
  -DE1_IFC_IMAGE=\"${IFC_IMAGE}\" \
  -DE1_IFC_BUILD=\"${IFC_BUILD}\" \
  -DE1_FRAGMENTS_IMAGE=\"${FRAGMENTS_IMAGE}\" \
  -DE1_FORMAL_STATE_ANCHOR=\"${FORMAL_STATE_ANCHOR}\" \
  -DE1_FORMAL_STATE_ANCHOR_OWNER=${FORMAL_STATE_ANCHOR_OWNER} \
  -DE1_WORKER_ACCOUNT=\"${WORKER_ACCOUNT}\" \
  -DE1_WORKER_UID=${WORKER_UID} \
  -DE1_WORKER_GID=${WORKER_GID} \
  -DE1_WORKER_HOME=\"${WORKER_HOME}\" \
  -DE1_WORKER_SHELL=\"${WORKER_SHELL}\" \
  -DE1_FORMAL_PYTHON_PATH=\"${FORMAL_PYTHON_PATH}\" \
  -DE1_FORMAL_PYTHON_SHA256=\"${FORMAL_PYTHON_SHA256}\" \
  -Wl,-pie \
  -o "${PARTIAL}" \
  "${SOURCE}"
/bin/chmod 0500 "${PARTIAL}"
/bin/ln "${PARTIAL}" "${OUTPUT}"
/bin/rm -f -- "${PARTIAL}"
cleanup
trap - EXIT HUP INT TERM
