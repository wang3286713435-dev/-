#!/bin/bash -p
[[ $- == *p* ]] || exit 2
trap - DEBUG RETURN
unset BASH_ENV ENV CDPATH GIT_DIR GIT_WORK_TREE JAVA_TOOL_OPTIONS \
  JDK_JAVA_OPTIONS MAVEN_ARGS MAVEN_OPTS MAVEN_CONFIG MAVEN_USER_HOME
set -Eeuo pipefail
set +x
umask 077
SYSTEM_PATH="/usr/bin:/bin:/usr/sbin:/sbin"
export PATH="$SYSTEM_PATH"
if [[ "$(/usr/bin/uname -s)" == Darwin ]]; then
  CANONICAL_TMP_ROOT="/private/tmp"
else
  CANONICAL_TMP_ROOT="/tmp"
fi
readonly CANONICAL_TMP_ROOT

die() {
  printf 'CANARY-2 REFUSED: %s\n' "$1" >&2
  exit 1
}

require_env() {
  local name="$1"
  [[ -n "${!name:-}" ]] || die "${name} must be explicitly set"
}

require_digest_image() {
  local name="$1"
  local value="${!name}"
  [[ "$value" =~ ^[A-Za-z0-9][A-Za-z0-9./:_-]*@sha256:[a-f0-9]{64}$ ]] \
    || die "${name} must be an immutable digest-pinned image"
  "$BIM_LW_CANARY2_DOCKER_BIN" image inspect "$value" >/dev/null 2>&1 \
    || die "${name} is not already installed; this gate never pulls images"
}

require_isolated_port() {
  local name="$1"
  local port="${!name}"
  [[ "$port" =~ ^[0-9]{4,5}$ ]] || die "${name} must be a numeric host port"
  (( port >= 20000 && port <= 60999 )) \
    || die "${name} must be in the disposable port range 20000-60999"
  case "$port" in
    3306|8080|9000|18184)
      die "${name} may not use a formal or persistent service port"
      ;;
  esac
  if /usr/sbin/lsof -nP -iTCP:"$port" -sTCP:LISTEN >/dev/null 2>&1; then
    die "${name} is already in use; refusing to touch its owner"
  fi
}

path_refused() {
  printf 'CANARY-2 PATH REFUSED: %s\n' "$1" >&2
  return 1
}

require_clean_absolute_path() {
  local label="$1"
  local value="$2"
  [[ "$value" == /* ]] \
    || { path_refused "${label} must be absolute"; return 1; }
  case "/${value#/}/" in
    *'/../'*|*'/./'*|*'//'*)
      path_refused "${label} contains a forbidden path component"
      ;;
  esac
}

canonical_existing_path() {
  local value="$1"
  local parent
  local leaf
  local canonical_parent
  parent="$(/usr/bin/dirname -- "$value")"
  leaf="$(/usr/bin/basename -- "$value")"
  canonical_parent="$(cd "$parent" && pwd -P)" || return 1
  printf '%s/%s\n' "$canonical_parent" "$leaf"
}

owner_and_mode() {
  local value="$1"
  if /usr/bin/stat -f '%u %Lp' "$value" >/dev/null 2>&1; then
    /usr/bin/stat -f '%u %Lp' "$value"
  else
    /usr/bin/stat -c '%u %a' "$value"
  fi
}

sha256_file() {
  local value="$1"
  if [[ -x /usr/bin/shasum ]]; then
    /usr/bin/shasum -a 256 "$value" | /usr/bin/awk '{print $1}'
  elif [[ -x /usr/bin/sha256sum ]]; then
    /usr/bin/sha256sum "$value" | /usr/bin/awk '{print $1}'
  else
    path_refused "no fixed SHA-256 tool is available"
  fi
}

file_size() {
  /usr/bin/wc -c < "$1" | /usr/bin/tr -d ' '
}

validate_one_run_path() {
  local label="$1"
  local value="$2"
  local expected="$3"
  local kind="$4"
  require_clean_absolute_path "$label" "$value" || return 1
  [[ "$value" == "$expected" ]] \
    || path_refused "${label} is not the exact current-run path" || return 1
  [[ ! -L "$value" ]] \
    || path_refused "${label} may not be a symbolic link" || return 1
  if [[ "$kind" == "file" ]]; then
    [[ -f "$value" ]] \
      || path_refused "${label} is not a regular file" || return 1
  else
    [[ -d "$value" ]] \
      || path_refused "${label} is not a directory" || return 1
  fi
  [[ "$(canonical_existing_path "$value")" == "$value" ]] \
    || path_refused "${label} traverses a symbolic link or escapes its root"
}

validate_run_owned_inputs() {
  local run_id="$1"
  local input_root="$2"
  local package_18497="$3"
  local package_18498="$4"
  local source_18497="$5"
  local source_18498="$6"
  local checksum_18497="$7"
  local size_18497="$8"
  local checksum_18498="$9"
  local size_18498="${10}"
  local expected_root="${CANONICAL_TMP_ROOT}/bim-lw2-e1-${run_id}"
  local owner mode

  require_clean_absolute_path "input root" "$input_root" || return 1
  [[ "$input_root" == "$expected_root" ]] \
    || path_refused "input root does not bind the current run ID" || return 1
  [[ -d "$input_root" && ! -L "$input_root" ]] \
    || path_refused "input root must be a real directory" || return 1
  [[ "$(cd "$input_root" && pwd -P)" == "$input_root" ]] \
    || path_refused "input root may not traverse symbolic links" || return 1
  read -r owner mode < <(owner_and_mode "$input_root")
  [[ "$owner" == "$(/usr/bin/id -u)" && "$mode" == "700" ]] \
    || path_refused "input root must be owned by the invoking user with mode 0700" \
    || return 1

  validate_one_run_path \
    "18497 package" "$package_18497" \
    "$input_root/attempts/18497/output/fragments-candidate-stage/candidate-package" \
    directory || return 1
  validate_one_run_path \
    "18498 package" "$package_18498" \
    "$input_root/attempts/18498/output/fragments-candidate-stage/candidate-package" \
    directory || return 1
  validate_one_run_path \
    "18497 source" "$source_18497" \
    "$input_root/attempts/18497/input/source.ifc" file || return 1
  validate_one_run_path \
    "18498 source" "$source_18498" \
    "$input_root/attempts/18498/input/source.ifc" file || return 1

  [[ "$(sha256_file "$source_18497")" == "$checksum_18497" ]] \
    || path_refused "18497 source checksum changed" || return 1
  [[ "$(file_size "$source_18497")" == "$size_18497" ]] \
    || path_refused "18497 source size changed" || return 1
  [[ "$(sha256_file "$source_18498")" == "$checksum_18498" ]] \
    || path_refused "18498 source checksum changed" || return 1
  [[ "$(file_size "$source_18498")" == "$size_18498" ]] \
    || path_refused "18498 source size changed"
}

cleanup_self_test_mode=0
cleanup_self_test_present=0
cleanup_self_test_id=""
cleanup_self_test_name=""
cleanup_self_test_role=""

container_runtime() {
  if (( cleanup_self_test_mode == 0 )); then
    "$BIM_LW_CANARY2_DOCKER_BIN" "$@"
    return
  fi
  if [[ "$1 $2" == "container inspect" ]]; then
    local target="${@: -1}"
    (( cleanup_self_test_present == 1 )) \
      && [[ "$target" == "$cleanup_self_test_id" \
        || "$target" == "$cleanup_self_test_name" ]] || return 1
    if [[ "${3:-}" == --format ]]; then
      printf '%s|/%s|%s|%s\n' \
        "$cleanup_self_test_id" "$cleanup_self_test_name" \
        "$BIM_LW_CANARY2_RUN_ID" "$cleanup_self_test_role"
    fi
    return 0
  fi
  if [[ "$1" == ps && "$2" == -aq ]]; then
    (( cleanup_self_test_present == 1 )) \
      && printf '%s\n' "$cleanup_self_test_id"
    return 0
  fi
  if [[ "$1" == rm && "$2" == --force \
    && "$3" == "$cleanup_self_test_id" \
    && "$#" == 3 ]]; then
    cleanup_self_test_present=0
    return 0
  fi
  return 1
}

container_identity_matches() {
  local container_id="$1" expected_name="$2" expected_role="$3"
  [[ "$container_id" =~ ^[a-f0-9]{12,64}$ ]] || return 1
  local record actual_id actual_name actual_run actual_role
  record="$(container_runtime container inspect \
    --format '{{.Id}}|{{.Name}}|{{index .Config.Labels "com.zhuoyu.bim-lw.canary2"}}|{{index .Config.Labels "com.zhuoyu.bim-lw.role"}}' \
    "$container_id" 2>/dev/null)" || return 1
  IFS='|' read -r actual_id actual_name actual_run actual_role <<<"$record"
  [[ "$actual_id" == "$container_id" \
    && "${actual_name#/}" == "$expected_name" \
    && "$actual_run" == "$BIM_LW_CANARY2_RUN_ID" \
    && "$actual_role" == "$expected_role" ]]
}

container_identity_absent() {
  local container_id="$1" expected_name="$2"
  [[ "$container_id" =~ ^[a-f0-9]{12,64}$ ]] || return 1
  ! container_runtime container inspect "$container_id" >/dev/null 2>&1 \
    && ! container_runtime container inspect \
      "$expected_name" >/dev/null 2>&1
}

role_label_absent() {
  local expected_role="$1"
  local remaining
  remaining="$(container_runtime ps -aq \
    --filter "label=com.zhuoyu.bim-lw.canary2=${BIM_LW_CANARY2_RUN_ID}" \
    --filter "label=com.zhuoyu.bim-lw.role=${expected_role}" 2>/dev/null)" \
    || return 1
  [[ -z "$remaining" ]]
}

cid_file_matches() {
  local cid_file="$1" expected_id="$2"
  [[ -f "$cid_file" && ! -L "$cid_file" ]] || return 1
  local cid
  cid="$(<"$cid_file")"
  [[ "$cid" == "$expected_id" ]]
}

remove_exact_container() {
  local container_id="$1" expected_name="$2" expected_role="$3"
  container_identity_matches "$container_id" "$expected_name" "$expected_role" \
    || return 1
  container_runtime rm --force "$container_id" >/dev/null 2>&1 \
    && container_identity_absent "$container_id" "$expected_name" \
    && role_label_absent "$expected_role"
}

remove_exact_probe_container() {
  local container_id="$1"
  [[ "$container_id" =~ ^[a-f0-9]{12,64}$ ]] || return 1
  local record actual_id actual_name actual_run actual_role
  record="$(container_runtime container inspect \
    --format '{{.Id}}|{{.Name}}|{{index .Config.Labels "com.zhuoyu.bim-lw.canary2"}}|{{index .Config.Labels "com.zhuoyu.bim-lw.role"}}' \
    "$container_id" 2>/dev/null)" || return 1
  IFS='|' read -r actual_id actual_name actual_run actual_role <<<"$record"
  actual_name="${actual_name#/}"
  [[ "$actual_id" == "$container_id" \
    && "$actual_run" == "$BIM_LW_CANARY2_RUN_ID" \
    && "$actual_role" == probe \
    && "$actual_name" =~ ^bim-lw-canary2-probe-${BIM_LW_CANARY2_RUN_ID}-[a-f0-9]{32}$ ]] \
    || return 1
  container_runtime rm --force "$container_id" >/dev/null 2>&1 \
    && container_identity_absent "$container_id" "$actual_name"
}

self_test() {
  require_clean_absolute_path fixture /tmp/bim-lw-canary2-e1test01
  if (require_clean_absolute_path fixture relative/path) >/dev/null 2>&1; then
    die "self-test accepted a relative path"
  fi
  if (require_clean_absolute_path fixture /tmp/a/../b) >/dev/null 2>&1; then
    die "self-test accepted dot-dot traversal"
  fi
  if (require_clean_absolute_path fixture /tmp/a//b) >/dev/null 2>&1; then
    die "self-test accepted an empty path component"
  fi
  BIM_LW_CANARY2_RUN_ID=e1test01
  cleanup_self_test_mode=1
  cleanup_self_test_present=1
  cleanup_self_test_id="$(printf 'a%.0s' {1..64})"
  cleanup_self_test_name="bim-lw-canary2-mysql-e1test01"
  cleanup_self_test_role=mysql
  if remove_exact_container \
      "$cleanup_self_test_id" wrong-name mysql >/dev/null 2>&1; then
    die "self-test accepted a wrong container name"
  fi
  (( cleanup_self_test_present == 1 )) \
    || die "self-test touched a container after wrong-name refusal"
  if remove_exact_container \
      "$cleanup_self_test_id" "$cleanup_self_test_name" minio \
      >/dev/null 2>&1; then
    die "self-test accepted a wrong ownership label"
  fi
  (( cleanup_self_test_present == 1 )) \
    || die "self-test touched a container after wrong-label refusal"
  remove_exact_container \
    "$cleanup_self_test_id" "$cleanup_self_test_name" mysql \
    || die "self-test could not prove exact cleanup and absence"
  (( cleanup_self_test_present == 0 )) \
    || die "self-test left the exact container present"
  cleanup_self_test_mode=0
  printf 'BIM_LW2_E1_CANARY_PATH_SELF_TEST_PASS tests=7 externalResourcesTouched=false\n'
}

if [[ "${1:-}" == "--self-test" ]]; then
  [[ "$#" == 1 ]] || die "--self-test accepts no other arguments"
  self_test
  exit 0
fi

[[ "$#" == 1 && "$1" == "--execute-two-ifc-v1" ]] \
  || die "only --execute-two-ifc-v1 is accepted"

required_variables=(
  BIM_LW_CANARY2_NATIVE_EXECUTOR
  BIM_LW_CANARY2_NATIVE_LAUNCHER
  BIM_LW_CANARY2_PREBUILT_TEST_RUNNER
  BIM_LW_CANARY2_E2E_ENABLED
  BIM_LW_CANARY2_RUN_ID
  BIM_LW_CANARY2_DOCKER_BIN
  BIM_LW_CANARY2_MYSQL_IMAGE
  BIM_LW_CANARY2_MYSQL_CONTAINER
  BIM_LW_CANARY2_MYSQL_PORT
  BIM_LW_CANARY2_MYSQL_SCHEMA
  BIM_LW_CANARY2_MYSQL_USER
  BIM_LW_CANARY2_MYSQL_PASSWORD
  BIM_LW_CANARY2_MYSQL_ROOT_PASSWORD
  BIM_LW_CANARY2_MYSQL_URL
  BIM_LW_CANARY2_MINIO_IMAGE
  BIM_LW_CANARY2_MINIO_CONTAINER
  BIM_LW_CANARY2_MINIO_PORT
  BIM_LW_CANARY2_MINIO_ENDPOINT
  BIM_LW_CANARY2_MINIO_ACCESS_KEY
  BIM_LW_CANARY2_MINIO_SECRET_KEY
  BIM_LW_CANARY2_MINIO_BUCKET
  BIM_LW_CANARY2_MINIO_SOURCE_BUCKET
  BIM_LW_CANARY2_FRAGMENTS_IMAGE
  BIM_LW_CANARY2_INPUT_ROOT
  BIM_LW_CANARY2_PACKAGE_18497
  BIM_LW_CANARY2_PACKAGE_18498
  BIM_LW_CANARY2_SOURCE_18497
  BIM_LW_CANARY2_SOURCE_18498
  BIM_LW_CANARY2_WORK_ROOT
  BIM_LW_CANARY2_PROBE_WORK_ROOT
  BIM_LW_CANARY2_HOST_UID
  BIM_LW_CANARY2_HOST_GID
  BIM_LW_CANARY2_HOST_HOME
  BIM_LW_CANARY2_XDG_RUNTIME_DIR
)

for variable in "${required_variables[@]}"; do
  require_env "$variable"
done

[[ "$BIM_LW_CANARY2_NATIVE_EXECUTOR" == 1 ]] \
  || die "native canary executor marker is required"
[[ "$BIM_LW_CANARY2_NATIVE_LAUNCHER" == /* \
  && -f "$BIM_LW_CANARY2_NATIVE_LAUNCHER" \
  && ! -L "$BIM_LW_CANARY2_NATIVE_LAUNCHER" \
  && -x "$BIM_LW_CANARY2_NATIVE_LAUNCHER" ]] \
  || die "native cleanup launcher is not the pinned executable"
[[ "$BIM_LW_CANARY2_PREBUILT_TEST_RUNNER" == /* \
  && -f "$BIM_LW_CANARY2_PREBUILT_TEST_RUNNER" \
  && ! -L "$BIM_LW_CANARY2_PREBUILT_TEST_RUNNER" \
  && -x "$BIM_LW_CANARY2_PREBUILT_TEST_RUNNER" ]] \
  || die "prebuilt test runner is not the pinned executable"

[[ "$BIM_LW_CANARY2_E2E_ENABLED" == "true" ]] \
  || die "BIM_LW_CANARY2_E2E_ENABLED must equal true"
[[ "$BIM_LW_CANARY2_RUN_ID" =~ ^[a-z0-9]{6,12}$ ]] \
  || die "BIM_LW_CANARY2_RUN_ID must be 6-12 lowercase letters or digits"
[[ "$BIM_LW_CANARY2_DOCKER_BIN" == /* ]] \
  || die "BIM_LW_CANARY2_DOCKER_BIN must be absolute"
[[ -x "$BIM_LW_CANARY2_DOCKER_BIN" ]] \
  || die "BIM_LW_CANARY2_DOCKER_BIN is not executable"

SAFE_RUN_ID="${BIM_LW_CANARY2_RUN_ID//-/_}"
EXPECTED_SCHEMA="bim_lw_canary2_${SAFE_RUN_ID}"
EXPECTED_USER="bim_lw_canary2_${SAFE_RUN_ID}"
EXPECTED_MYSQL_CONTAINER="bim-lw-canary2-mysql-${BIM_LW_CANARY2_RUN_ID}"
EXPECTED_MINIO_CONTAINER="bim-lw-canary2-minio-${BIM_LW_CANARY2_RUN_ID}"
EXPECTED_BUCKET="bim-lw-canary2-${BIM_LW_CANARY2_RUN_ID}-bim-lw"
EXPECTED_SOURCE_BUCKET="bim-lw-canary2-${BIM_LW_CANARY2_RUN_ID}-source"
EXPECTED_WORK_ROOT="${CANONICAL_TMP_ROOT}/bim-lw-canary2-${BIM_LW_CANARY2_RUN_ID}"
EXPECTED_PROBE_ROOT="${EXPECTED_WORK_ROOT}/probe"
EXPECTED_PROBE_CID_ROOT="${EXPECTED_WORK_ROOT}/probe-cids"
EXPECTED_MYSQL_CID_FILE="${EXPECTED_WORK_ROOT}/mysql.cid"
EXPECTED_MINIO_CID_FILE="${EXPECTED_WORK_ROOT}/minio.cid"
EXPECTED_XDG_ROOT="${EXPECTED_WORK_ROOT}/xdg"
EXPECTED_MYSQL_URL="jdbc:mysql://127.0.0.1:${BIM_LW_CANARY2_MYSQL_PORT}/${EXPECTED_SCHEMA}?allowPublicKeyRetrieval=true&serverTimezone=UTC&useSSL=false"
EXPECTED_MINIO_ENDPOINT="http://127.0.0.1:${BIM_LW_CANARY2_MINIO_PORT}"
SOURCE_18497_CHECKSUM="77d1872ecc1def057afc3c73e873d65eb8429d8b64b272fa96094cbb3dc3acf1"
SOURCE_18498_CHECKSUM="c6a4ead6127e60df880434907865dda11441e03565645f0f9c9d3e99d1e25de9"
SOURCE_18497_SIZE="34639036"
SOURCE_18498_SIZE="35589609"

[[ "$BIM_LW_CANARY2_MYSQL_SCHEMA" == "$EXPECTED_SCHEMA" ]] \
  || die "MySQL schema is not derived from this disposable run ID"
[[ "$BIM_LW_CANARY2_MYSQL_USER" == "$EXPECTED_USER" ]] \
  || die "MySQL user is not derived from this disposable run ID"
[[ ${#BIM_LW_CANARY2_MYSQL_PASSWORD} -ge 16 ]] \
  || die "MySQL test password must be at least 16 characters"
[[ ${#BIM_LW_CANARY2_MYSQL_ROOT_PASSWORD} -ge 16 ]] \
  || die "MySQL root test password must be at least 16 characters"
[[ "$BIM_LW_CANARY2_MYSQL_URL" == "$EXPECTED_MYSQL_URL" ]] \
  || die "MySQL URL is not the exact loopback disposable schema URL"
[[ "$BIM_LW_CANARY2_MYSQL_CONTAINER" == "$EXPECTED_MYSQL_CONTAINER" ]] \
  || die "MySQL container name is not owned by this run"

[[ "$BIM_LW_CANARY2_MINIO_CONTAINER" == "$EXPECTED_MINIO_CONTAINER" ]] \
  || die "MinIO container name is not owned by this run"
[[ "$BIM_LW_CANARY2_MINIO_ENDPOINT" == "$EXPECTED_MINIO_ENDPOINT" ]] \
  || die "MinIO endpoint is not the exact loopback disposable endpoint"
[[ "$BIM_LW_CANARY2_MINIO_ACCESS_KEY" =~ ^canary2-[a-z0-9]{8,24}$ ]] \
  || die "MinIO access key is not test-scoped"
[[ ${#BIM_LW_CANARY2_MINIO_SECRET_KEY} -ge 16 ]] \
  || die "MinIO test secret must be at least 16 characters"
[[ "$BIM_LW_CANARY2_MINIO_BUCKET" == "$EXPECTED_BUCKET" ]] \
  || die "MinIO bucket is not the isolated versioned bucket for this run"
[[ "$BIM_LW_CANARY2_MINIO_SOURCE_BUCKET" == "$EXPECTED_SOURCE_BUCKET" ]] \
  || die "MinIO source bucket is not derived from this disposable run ID"
(( ${#BIM_LW_CANARY2_MINIO_BUCKET} <= 63 )) \
  || die "MinIO bucket name is too long"
(( ${#BIM_LW_CANARY2_MINIO_SOURCE_BUCKET} <= 63 )) \
  || die "MinIO source bucket name is too long"

validate_run_owned_inputs \
  "$BIM_LW_CANARY2_RUN_ID" \
  "$BIM_LW_CANARY2_INPUT_ROOT" \
  "$BIM_LW_CANARY2_PACKAGE_18497" \
  "$BIM_LW_CANARY2_PACKAGE_18498" \
  "$BIM_LW_CANARY2_SOURCE_18497" \
  "$BIM_LW_CANARY2_SOURCE_18498" \
  "$SOURCE_18497_CHECKSUM" \
  "$SOURCE_18497_SIZE" \
  "$SOURCE_18498_CHECKSUM" \
  "$SOURCE_18498_SIZE" \
  || die "source/package tree is not the exact current-run regeneration"

[[ "$BIM_LW_CANARY2_WORK_ROOT" == "$EXPECTED_WORK_ROOT" ]] \
  || die "work root is not the run-owned /tmp path"
[[ "$BIM_LW_CANARY2_PROBE_WORK_ROOT" == "$EXPECTED_PROBE_ROOT" ]] \
  || die "probe root is not inside the run-owned work root"
[[ "$BIM_LW_CANARY2_XDG_RUNTIME_DIR" == "$EXPECTED_XDG_ROOT" ]] \
  || die "XDG runtime root is not inside the run-owned work root"
[[ ! -e "$BIM_LW_CANARY2_WORK_ROOT" ]] \
  || die "work root already exists; refusing to delete or reuse it"
[[ "$BIM_LW_CANARY2_HOST_UID" == "$(/usr/bin/id -u)" ]] \
  || die "host UID must equal the invoking non-root user"
[[ "$BIM_LW_CANARY2_HOST_GID" == "$(/usr/bin/id -g)" ]] \
  || die "host GID must equal the invoking user group"
(( BIM_LW_CANARY2_HOST_UID > 0 )) \
  || die "root execution is forbidden"
[[ "$BIM_LW_CANARY2_HOST_HOME" == "$HOME" ]] \
  || die "host HOME must be explicit and match the invoking user"
[[ -d "$BIM_LW_CANARY2_HOST_HOME" ]] \
  || die "host HOME does not exist"

require_isolated_port BIM_LW_CANARY2_MYSQL_PORT
require_isolated_port BIM_LW_CANARY2_MINIO_PORT
[[ "$BIM_LW_CANARY2_MYSQL_PORT" != "$BIM_LW_CANARY2_MINIO_PORT" ]] \
  || die "MySQL and MinIO ports must be distinct"

require_digest_image BIM_LW_CANARY2_MYSQL_IMAGE
require_digest_image BIM_LW_CANARY2_MINIO_IMAGE
require_digest_image BIM_LW_CANARY2_FRAGMENTS_IMAGE

if "$BIM_LW_CANARY2_DOCKER_BIN" container inspect \
  "$BIM_LW_CANARY2_MYSQL_CONTAINER" >/dev/null 2>&1; then
  die "MySQL container name already exists; refusing to touch it"
fi
if "$BIM_LW_CANARY2_DOCKER_BIN" container inspect \
  "$BIM_LW_CANARY2_MINIO_CONTAINER" >/dev/null 2>&1; then
  die "MinIO container name already exists; refusing to touch it"
fi
existing_run_containers="$(
  "$BIM_LW_CANARY2_DOCKER_BIN" ps -aq \
    --filter "label=com.zhuoyu.bim-lw.canary2=${BIM_LW_CANARY2_RUN_ID}"
)"
[[ -z "$existing_run_containers" ]] \
  || die "the disposable run label is already owned; refusing cleanup authority"

mysql_container_id=""
minio_container_id=""
work_root_created=0
work_root_device=""
work_root_inode=""

cleanup() {
  local status=$?
  local cleanup_failed=0
  trap - EXIT INT TERM
  set +e

  probe_ids="$("$BIM_LW_CANARY2_DOCKER_BIN" ps -aq \
    --filter "label=com.zhuoyu.bim-lw.canary2=${BIM_LW_CANARY2_RUN_ID}" \
    --filter "label=com.zhuoyu.bim-lw.role=probe" 2>/dev/null)" \
    || cleanup_failed=1
  for probe_id in $probe_ids; do
    remove_exact_probe_container "$probe_id" || cleanup_failed=1
  done
  role_label_absent probe || cleanup_failed=1

  if [[ ! "$minio_container_id" =~ ^[a-f0-9]{12,64}$ ]] \
    && [[ -f "$EXPECTED_MINIO_CID_FILE" ]]; then
    minio_container_id="$(<"$EXPECTED_MINIO_CID_FILE")"
  fi
  if [[ ! "$mysql_container_id" =~ ^[a-f0-9]{12,64}$ ]] \
    && [[ -f "$EXPECTED_MYSQL_CID_FILE" ]]; then
    mysql_container_id="$(<"$EXPECTED_MYSQL_CID_FILE")"
  fi

  if [[ "$minio_container_id" =~ ^[a-f0-9]{12,64}$ ]]; then
    cid_file_matches "$EXPECTED_MINIO_CID_FILE" "$minio_container_id" \
      || cleanup_failed=1
    remove_exact_container \
      "$minio_container_id" "$EXPECTED_MINIO_CONTAINER" minio \
      || cleanup_failed=1
  fi
  if [[ "$mysql_container_id" =~ ^[a-f0-9]{12,64}$ ]]; then
    cid_file_matches "$EXPECTED_MYSQL_CID_FILE" "$mysql_container_id" \
      || cleanup_failed=1
    remove_exact_container \
      "$mysql_container_id" "$EXPECTED_MYSQL_CONTAINER" mysql \
      || cleanup_failed=1
  fi
  if (( cleanup_failed == 0 && work_root_created == 1 )); then
    "$BIM_LW_CANARY2_NATIVE_LAUNCHER" --cleanup-owned-tree-v1 \
      --kind canary2 --run-id "$BIM_LW_CANARY2_RUN_ID" \
      --device "$work_root_device" --inode "$work_root_inode" \
      >/dev/null 2>&1 || status=70
    [[ ! -e "$BIM_LW_CANARY2_WORK_ROOT" \
      && ! -L "$BIM_LW_CANARY2_WORK_ROOT" \
      && ! -e "$EXPECTED_MYSQL_CID_FILE" \
      && ! -L "$EXPECTED_MYSQL_CID_FILE" \
      && ! -e "$EXPECTED_MINIO_CID_FILE" \
      && ! -L "$EXPECTED_MINIO_CID_FILE" ]] || status=70
  fi
  (( cleanup_failed == 0 )) || status=70
  exit "$status"
}
trap cleanup EXIT
trap 'exit 130' INT
trap 'exit 143' TERM

/bin/mkdir -m 700 "$BIM_LW_CANARY2_WORK_ROOT"
work_root_created=1
if /usr/bin/stat -f '%d %i' "$BIM_LW_CANARY2_WORK_ROOT" >/dev/null 2>&1; then
  read -r work_root_device work_root_inode \
    < <(/usr/bin/stat -f '%d %i' "$BIM_LW_CANARY2_WORK_ROOT")
else
  read -r work_root_device work_root_inode \
    < <(/usr/bin/stat -c '%d %i' "$BIM_LW_CANARY2_WORK_ROOT")
fi
/bin/mkdir -m 700 "$BIM_LW_CANARY2_PROBE_WORK_ROOT"
/bin/mkdir -m 700 "$EXPECTED_PROBE_CID_ROOT"
/bin/mkdir -m 700 "$BIM_LW_CANARY2_XDG_RUNTIME_DIR"

printf 'CANARY-2: starting disposable MySQL and MinIO containers\n'
mysql_container_id="$("$BIM_LW_CANARY2_DOCKER_BIN" run --detach --rm \
  --name "$BIM_LW_CANARY2_MYSQL_CONTAINER" \
  --cidfile "$EXPECTED_MYSQL_CID_FILE" \
  --label "com.zhuoyu.bim-lw.canary2=${BIM_LW_CANARY2_RUN_ID}" \
  --label "com.zhuoyu.bim-lw.role=mysql" \
  --pull=never \
  --cpus=2 \
  --memory=2048m \
  --publish "127.0.0.1:${BIM_LW_CANARY2_MYSQL_PORT}:3306" \
  --env "MYSQL_ROOT_PASSWORD=${BIM_LW_CANARY2_MYSQL_ROOT_PASSWORD}" \
  --env "MYSQL_DATABASE=${BIM_LW_CANARY2_MYSQL_SCHEMA}" \
  --env "MYSQL_USER=${BIM_LW_CANARY2_MYSQL_USER}" \
  --env "MYSQL_PASSWORD=${BIM_LW_CANARY2_MYSQL_PASSWORD}" \
  "$BIM_LW_CANARY2_MYSQL_IMAGE" \
  --character-set-server=utf8mb4 \
  --collation-server=utf8mb4_unicode_ci)"
[[ "$mysql_container_id" =~ ^[a-f0-9]{12,64}$ ]] \
  || die "Docker did not return the exact disposable MySQL container ID"
container_identity_matches \
  "$mysql_container_id" "$EXPECTED_MYSQL_CONTAINER" mysql \
  || die "disposable MySQL identity or ownership label changed"

mysql_ready=0
for _ in $(seq 1 120); do
  if "$BIM_LW_CANARY2_DOCKER_BIN" exec \
    --env "MYSQL_PWD=${BIM_LW_CANARY2_MYSQL_ROOT_PASSWORD}" \
    "$BIM_LW_CANARY2_MYSQL_CONTAINER" \
    mysqladmin ping --host=127.0.0.1 --user=root --silent \
    >/dev/null 2>&1; then
    mysql_ready=1
    break
  fi
  sleep 1
done
(( mysql_ready == 1 )) || die "disposable MySQL did not become ready"

minio_container_id="$("$BIM_LW_CANARY2_DOCKER_BIN" run --detach --rm \
  --name "$BIM_LW_CANARY2_MINIO_CONTAINER" \
  --cidfile "$EXPECTED_MINIO_CID_FILE" \
  --label "com.zhuoyu.bim-lw.canary2=${BIM_LW_CANARY2_RUN_ID}" \
  --label "com.zhuoyu.bim-lw.role=minio" \
  --pull=never \
  --cpus=2 \
  --memory=1024m \
  --publish "127.0.0.1:${BIM_LW_CANARY2_MINIO_PORT}:9000" \
  --env "MINIO_ROOT_USER=${BIM_LW_CANARY2_MINIO_ACCESS_KEY}" \
  --env "MINIO_ROOT_PASSWORD=${BIM_LW_CANARY2_MINIO_SECRET_KEY}" \
  "$BIM_LW_CANARY2_MINIO_IMAGE" \
  server /data --address=:9000)"
[[ "$minio_container_id" =~ ^[a-f0-9]{12,64}$ ]] \
  || die "Docker did not return the exact disposable MinIO container ID"
container_identity_matches \
  "$minio_container_id" "$EXPECTED_MINIO_CONTAINER" minio \
  || die "disposable MinIO identity or ownership label changed"

minio_ready=0
for _ in $(seq 1 120); do
  if /usr/bin/curl --fail --silent --show-error \
    "${BIM_LW_CANARY2_MINIO_ENDPOINT}/minio/health/live" \
    >/dev/null 2>&1; then
    minio_ready=1
    break
  fi
  sleep 1
done
(( minio_ready == 1 )) || die "disposable MinIO did not become ready"

printf 'CANARY-2: running the pinned prebuilt two-IFC test runner\n'
/usr/bin/env -i PATH="$SYSTEM_PATH" \
  HOME="$BIM_LW_CANARY2_HOST_HOME" LANG=C LC_ALL=C \
  BIM_LW_CANARY2_NATIVE_EXECUTOR="$BIM_LW_CANARY2_NATIVE_EXECUTOR" \
  BIM_LW_CANARY2_NATIVE_LAUNCHER="$BIM_LW_CANARY2_NATIVE_LAUNCHER" \
  BIM_LW_CANARY2_PREBUILT_TEST_RUNNER="$BIM_LW_CANARY2_PREBUILT_TEST_RUNNER" \
  BIM_LW_CANARY2_E2E_ENABLED="$BIM_LW_CANARY2_E2E_ENABLED" \
  BIM_LW_CANARY2_RUN_ID="$BIM_LW_CANARY2_RUN_ID" \
  BIM_LW_CANARY2_DOCKER_BIN="$BIM_LW_CANARY2_DOCKER_BIN" \
  BIM_LW_CANARY2_MYSQL_IMAGE="$BIM_LW_CANARY2_MYSQL_IMAGE" \
  BIM_LW_CANARY2_MYSQL_CONTAINER="$BIM_LW_CANARY2_MYSQL_CONTAINER" \
  BIM_LW_CANARY2_MYSQL_PORT="$BIM_LW_CANARY2_MYSQL_PORT" \
  BIM_LW_CANARY2_MYSQL_SCHEMA="$BIM_LW_CANARY2_MYSQL_SCHEMA" \
  BIM_LW_CANARY2_MYSQL_USER="$BIM_LW_CANARY2_MYSQL_USER" \
  BIM_LW_CANARY2_MYSQL_PASSWORD="$BIM_LW_CANARY2_MYSQL_PASSWORD" \
  BIM_LW_CANARY2_MYSQL_ROOT_PASSWORD="$BIM_LW_CANARY2_MYSQL_ROOT_PASSWORD" \
  BIM_LW_CANARY2_MYSQL_URL="$BIM_LW_CANARY2_MYSQL_URL" \
  BIM_LW_CANARY2_MINIO_IMAGE="$BIM_LW_CANARY2_MINIO_IMAGE" \
  BIM_LW_CANARY2_MINIO_CONTAINER="$BIM_LW_CANARY2_MINIO_CONTAINER" \
  BIM_LW_CANARY2_MINIO_PORT="$BIM_LW_CANARY2_MINIO_PORT" \
  BIM_LW_CANARY2_MINIO_ENDPOINT="$BIM_LW_CANARY2_MINIO_ENDPOINT" \
  BIM_LW_CANARY2_MINIO_ACCESS_KEY="$BIM_LW_CANARY2_MINIO_ACCESS_KEY" \
  BIM_LW_CANARY2_MINIO_SECRET_KEY="$BIM_LW_CANARY2_MINIO_SECRET_KEY" \
  BIM_LW_CANARY2_MINIO_BUCKET="$BIM_LW_CANARY2_MINIO_BUCKET" \
  BIM_LW_CANARY2_MINIO_SOURCE_BUCKET="$BIM_LW_CANARY2_MINIO_SOURCE_BUCKET" \
  BIM_LW_CANARY2_FRAGMENTS_IMAGE="$BIM_LW_CANARY2_FRAGMENTS_IMAGE" \
  BIM_LW_CANARY2_INPUT_ROOT="$BIM_LW_CANARY2_INPUT_ROOT" \
  BIM_LW_CANARY2_PACKAGE_18497="$BIM_LW_CANARY2_PACKAGE_18497" \
  BIM_LW_CANARY2_PACKAGE_18498="$BIM_LW_CANARY2_PACKAGE_18498" \
  BIM_LW_CANARY2_SOURCE_18497="$BIM_LW_CANARY2_SOURCE_18497" \
  BIM_LW_CANARY2_SOURCE_18498="$BIM_LW_CANARY2_SOURCE_18498" \
  BIM_LW_CANARY2_WORK_ROOT="$BIM_LW_CANARY2_WORK_ROOT" \
  BIM_LW_CANARY2_PROBE_WORK_ROOT="$BIM_LW_CANARY2_PROBE_WORK_ROOT" \
  BIM_LW_CANARY2_HOST_UID="$BIM_LW_CANARY2_HOST_UID" \
  BIM_LW_CANARY2_HOST_GID="$BIM_LW_CANARY2_HOST_GID" \
  BIM_LW_CANARY2_HOST_HOME="$BIM_LW_CANARY2_HOST_HOME" \
  BIM_LW_CANARY2_XDG_RUNTIME_DIR="$BIM_LW_CANARY2_XDG_RUNTIME_DIR" \
  "$BIM_LW_CANARY2_PREBUILT_TEST_RUNNER" --execute-two-ifc-v1 \
    --run-id "$BIM_LW_CANARY2_RUN_ID" \
    --work-root "$BIM_LW_CANARY2_WORK_ROOT" \
    --mysql-container-id "$mysql_container_id" \
    --minio-container-id "$minio_container_id"

printf 'CANARY-2: PASS (isolated candidate evidence only; not a formal release)\n'
