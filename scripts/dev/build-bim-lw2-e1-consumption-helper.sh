#!/bin/bash -p
[[ $- == *p* ]] || exit 2
trap - DEBUG RETURN
unset BASH_ENV ENV CDPATH GIT_DIR GIT_WORK_TREE JAVA_TOOL_OPTIONS \
  JDK_JAVA_OPTIONS MAVEN_ARGS MAVEN_OPTS MAVEN_CONFIG MAVEN_USER_HOME
set -Eeuo pipefail
set +x
umask 077

readonly FIXED_PATH="/usr/bin:/bin:/usr/sbin:/sbin"
export PATH="${FIXED_PATH}"
readonly ROOT_DIR="$(CDPATH= cd -- "$(/usr/bin/dirname -- "$0")/../.." && pwd)"
readonly SOURCE="${ROOT_DIR}/scripts/dev/native/bim-lw2-e1-consume-authorization.c"
readonly OUTPUT="${1:-}"
[[ ("$#" == 1 || "$#" == 4 || "$#" == 5) && "$OUTPUT" == /* \
  && -f "$SOURCE" && ! -L "$SOURCE" ]] \
  || exit 2
declare -a DEFINES=()
if [[ "$#" == 4 || "$#" == 5 ]]; then
  readonly E1_ISSUER_KEY_PATH="$2"
  readonly E1_ISSUER_KEY_SHA256="$3"
  readonly E1_ISSUER_KEY_ID="$4"
  [[ "$E1_ISSUER_KEY_PATH" == /* \
    && "$E1_ISSUER_KEY_PATH" != *'"'* \
    && "$E1_ISSUER_KEY_PATH" != *'\'* \
    && -f "$E1_ISSUER_KEY_PATH" && ! -L "$E1_ISSUER_KEY_PATH" \
    && "$E1_ISSUER_KEY_SHA256" =~ ^[0-9a-f]{64}$ \
    && "$E1_ISSUER_KEY_ID" =~ ^[A-Za-z0-9._-]{8,128}$ ]] || exit 2
  DEFINES+=(
    "-DE1_ISSUER_KEY_PATH=\"${E1_ISSUER_KEY_PATH}\""
    "-DE1_ISSUER_KEY_SHA256=\"${E1_ISSUER_KEY_SHA256}\""
    "-DE1_ISSUER_KEY_ID=\"${E1_ISSUER_KEY_ID}\""
  )
  if [[ "$#" == 5 ]]; then
    readonly E1_FORMAL_STATE_ANCHOR="$5"
    [[ "$E1_FORMAL_STATE_ANCHOR" == /* \
      && "$E1_FORMAL_STATE_ANCHOR" != *'"'* \
      && "$E1_FORMAL_STATE_ANCHOR" != *'\'* \
      && -d "$E1_FORMAL_STATE_ANCHOR" \
      && ! -L "$E1_FORMAL_STATE_ANCHOR" ]] || exit 2
    DEFINES+=(
      "-DE1_FORMAL_STATE_ANCHOR=\"${E1_FORMAL_STATE_ANCHOR}\""
    )
  fi
fi
readonly PARENT="$(/usr/bin/dirname -- "$OUTPUT")"
readonly NAME="$(/usr/bin/basename -- "$OUTPUT")"
[[ -d "$PARENT" && ! -L "$PARENT" && ! -e "$OUTPUT" \
  && "$NAME" != .* && "$NAME" != */* ]] || exit 2
readonly PARTIAL="${PARENT}/.${NAME}.partial.$$"
COMPILER_TMPDIR=""
cleanup() {
  [[ ! -e "$PARTIAL" ]] || /bin/rm -f -- "$PARTIAL"
  [[ -z "$COMPILER_TMPDIR" || ! -e "$COMPILER_TMPDIR" ]] \
    || /bin/rm -rf -- "$COMPILER_TMPDIR"
}
trap cleanup EXIT HUP INT TERM

create_compiler_tmpdir() {
  local candidate identity operating_system
  candidate="$(
    /usr/bin/mktemp -d /tmp/bim-lw2-e1-helper-compiler.XXXXXX
  )" || exit 2
  [[ "$candidate" == /tmp/bim-lw2-e1-helper-compiler.?????? ]] || exit 2
  COMPILER_TMPDIR="$candidate"
  [[ -d "$candidate" && ! -L "$candidate" && -O "$candidate" ]] || exit 2
  /bin/chmod 0700 "$candidate" || exit 2
  operating_system="$(/usr/bin/uname -s)" || exit 2
  case "$operating_system" in
    Darwin)
      identity="$(/usr/bin/stat -f '%u:%Lp' "$candidate")" || exit 2
      ;;
    Linux)
      identity="$(/usr/bin/stat -c '%u:%a' "$candidate")" || exit 2
      ;;
    *)
      exit 2
      ;;
  esac
  [[ "$identity" == "${EUID}:700" ]] || exit 2
}

create_compiler_tmpdir
readonly COMPILER_TMPDIR
if [[ "$#" == 4 || "$#" == 5 ]]; then
  /usr/bin/env -i \
    PATH="${FIXED_PATH}" \
    TMPDIR="${COMPILER_TMPDIR}" \
    /usr/bin/clang -std=c17 -O2 -Wall -Wextra -Werror -Wpedantic \
    -fstack-protector-strong -D_FORTIFY_SOURCE=2 -Wl,-pie \
    "${DEFINES[@]}" \
    -o "$PARTIAL" "$SOURCE"
else
  /usr/bin/env -i \
    PATH="${FIXED_PATH}" \
    TMPDIR="${COMPILER_TMPDIR}" \
    /usr/bin/clang -std=c17 -O2 -Wall -Wextra -Werror -Wpedantic \
    -fstack-protector-strong -D_FORTIFY_SOURCE=2 -Wl,-pie \
    -o "$PARTIAL" "$SOURCE"
fi
/bin/chmod 0500 "$PARTIAL"
/bin/ln "$PARTIAL" "$OUTPUT"
/bin/rm -f -- "$PARTIAL"
cleanup
trap - EXIT HUP INT TERM
