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
if [[ "$(/usr/bin/uname -s)" == Darwin ]]; then
  readonly CANONICAL_TMP_ROOT="/private/tmp"
else
  readonly CANONICAL_TMP_ROOT="/tmp"
fi
readonly SOURCE_18497_SHA256="77d1872ecc1def057afc3c73e873d65eb8429d8b64b272fa96094cbb3dc3acf1"
readonly SOURCE_18498_SHA256="c6a4ead6127e60df880434907865dda11441e03565645f0f9c9d3e99d1e25de9"
readonly SOURCE_18497_SIZE="34639036"
readonly SOURCE_18498_SIZE="35589609"

not_provisioned() {
  printf 'status=NOT_PROVISIONED reason=%s worker=OFF release=NOT_RELEASED\n' \
    "$1" >&2
  exit 1
}

require_safe_token() {
  [[ "$2" =~ ^[a-z0-9_-]{6,12}$ ]] \
    || not_provisioned "invalid_$1"
}

require_absolute_executable() {
  [[ "$2" == /* && -f "$2" && ! -L "$2" && -x "$2" ]] \
    || not_provisioned "invalid_$1"
}

require_digest_image() {
  [[ "$2" =~ ^[A-Za-z0-9][A-Za-z0-9./:_-]*@sha256:[a-f0-9]{64}$ ]] \
    || not_provisioned "$1_not_digest_pinned"
}

stat_device() {
  if /usr/bin/stat -f '%d' "$1" >/dev/null 2>&1; then
    /usr/bin/stat -f '%d' "$1"
  else
    /usr/bin/stat -c '%d' "$1"
  fi
}

stat_inode() {
  if /usr/bin/stat -f '%i' "$1" >/dev/null 2>&1; then
    /usr/bin/stat -f '%i' "$1"
  else
    /usr/bin/stat -c '%i' "$1"
  fi
}

stat_owner_mode() {
  if /usr/bin/stat -f '%u %Lp' "$1" >/dev/null 2>&1; then
    /usr/bin/stat -f '%u %Lp' "$1"
  else
    /usr/bin/stat -c '%u %a' "$1"
  fi
}

require_inherited_descriptor() {
  [[ -r "/dev/fd/$1" ]] \
    || not_provisioned "missing_fd_$1"
}

require_exact_source() {
  local path="$1" expected_sha="$2" expected_size="$3"
  local actual_sha actual_size actual_owner actual_mode
  [[ -f "$path" && ! -L "$path" ]] \
    || not_provisioned "source_not_materialized"
  read -r actual_owner actual_mode < <(stat_owner_mode "$path")
  [[ "$actual_owner" == "$(/usr/bin/id -u)" && "$actual_mode" == 400 ]] \
    || not_provisioned "source_mode_mismatch"
  actual_sha="$(/usr/bin/shasum -a 256 "$path" | /usr/bin/awk '{print $1}')"
  actual_size="$(/usr/bin/wc -c < "$path" | /usr/bin/tr -d ' ')"
  [[ "$actual_sha" == "$expected_sha" && "$actual_size" == "$expected_size" ]] \
    || not_provisioned "source_identity_mismatch"
  [[ "$(LC_ALL=C /usr/bin/head -c 12 "$path")" == "ISO-10303-21" ]] \
    || not_provisioned "source_header_mismatch"
}

self_test() {
  require_safe_token fixture e1test01
  require_digest_image image \
    "registry.invalid/worker@sha256:$(printf 'a%.0s' {1..64})"
  if (require_safe_token fixture '../escape') >/dev/null 2>&1; then
    not_provisioned "self_test_accepted_escape"
  fi
  if (require_digest_image image worker:latest) >/dev/null 2>&1; then
    not_provisioned "self_test_accepted_mutable_image"
  fi
  printf '%s\n' \
    'BIM_LW2_E1_REGENERATION_SELF_TEST_PASS tests=4 externalResourcesTouched=false worker=OFF release=NOT_RELEASED'
}

native_run() {
  [[ "${BIM_LW2_E1_NATIVE_LAUNCH:-}" == 1 ]] \
    || not_provisioned "native_launcher_marker_missing"
  local required=(
    BIM_LW2_E1_RUN_ID BIM_LW2_E1_RUN_ROOT BIM_LW2_E1_EXPECTED_GIT_SHA
    BIM_LW2_E1_SOURCE_EXPORTER BIM_LW2_E1_ROOTLESS_RUNTIME
    BIM_LW2_E1_CANARY_EXECUTOR BIM_LW2_E1_CANARY_RUNNER
    BIM_LW2_E1_NATIVE_LAUNCHER BIM_LW2_E1_MYSQL_IMAGE
    BIM_LW2_E1_MINIO_IMAGE
    BIM_LW2_E1_IFCOPENSHELL_IMAGE BIM_LW2_E1_IFCOPENSHELL_BUILD
    BIM_LW2_E1_FRAGMENTS_IMAGE
  )
  local name
  for name in "${required[@]}"; do
    [[ -n "${!name:-}" ]] || not_provisioned "missing_${name}"
  done
  for descriptor in 7 8 9 10 11 12 14; do
    require_inherited_descriptor "$descriptor"
  done
  require_safe_token run_id "$BIM_LW2_E1_RUN_ID"
  require_absolute_executable source_exporter "$BIM_LW2_E1_SOURCE_EXPORTER"
  require_absolute_executable rootless_runtime "$BIM_LW2_E1_ROOTLESS_RUNTIME"
  require_absolute_executable canary_executor "$BIM_LW2_E1_CANARY_EXECUTOR"
  require_absolute_executable canary_runner "$BIM_LW2_E1_CANARY_RUNNER"
  require_absolute_executable native_launcher "$BIM_LW2_E1_NATIVE_LAUNCHER"
  require_digest_image ifcopenshell_image "$BIM_LW2_E1_IFCOPENSHELL_IMAGE"
  require_digest_image mysql_image "$BIM_LW2_E1_MYSQL_IMAGE"
  require_digest_image minio_image "$BIM_LW2_E1_MINIO_IMAGE"
  require_digest_image fragments_image "$BIM_LW2_E1_FRAGMENTS_IMAGE"
  [[ "$BIM_LW2_E1_IFCOPENSHELL_BUILD" =~ ^[A-Za-z0-9._-]{1,96}$ ]] \
    || not_provisioned "invalid_ifcopenshell_build"
  [[ "$BIM_LW2_E1_EXPECTED_GIT_SHA" =~ ^[a-f0-9]{40}([a-f0-9]{24})?$ ]] \
    || not_provisioned "invalid_expected_git_sha"

  local expected_root="${CANONICAL_TMP_ROOT}/bim-lw2-e1-${BIM_LW2_E1_RUN_ID}"
  [[ "$BIM_LW2_E1_RUN_ROOT" == "$expected_root" ]] \
    || not_provisioned "run_root_not_bound"
  local path_owner path_mode fd_owner fd_mode
  read -r path_owner path_mode < <(stat_owner_mode "$expected_root")
  read -r fd_owner fd_mode < <(stat_owner_mode /dev/fd/14)
  [[ "$path_owner" == "$(/usr/bin/id -u)" && "$path_mode" == 700 \
    && "$fd_owner" == "$path_owner" && "$fd_mode" == 700 \
    && "$(stat_device "$expected_root")" == "$(stat_device /dev/fd/14)" \
    && "$(stat_inode "$expected_root")" == "$(stat_inode /dev/fd/14)" ]] \
    || not_provisioned "run_root_identity_changed"
  /bin/mkdir -p \
    "$expected_root/home" \
    "$expected_root/attempts/18497/input" \
    "$expected_root/attempts/18498/input"
  /bin/chmod 700 "$expected_root/home"
  local source_18497="$expected_root/attempts/18497/input/source.ifc"
  local source_18498="$expected_root/attempts/18498/input/source.ifc"

  /usr/bin/env -i PATH="$FIXED_PATH" HOME="$expected_root/home" LANG=C LC_ALL=C \
    "$BIM_LW2_E1_SOURCE_EXPORTER" --consume-purpose-v1 \
      --purpose EXPORT_EXACT_SOURCE_SET \
      --capability-fd 9 --launch-receipt-fd 7 --run-root-fd 14 \
      --run-id "$BIM_LW2_E1_RUN_ID" --authorized-source-count 2 \
      --source-1-project-id 505 --source-1-file-id 18497 \
      --source-1-object-version-id 11458 \
      --source-1-checksum "$SOURCE_18497_SHA256" \
      --source-1-size "$SOURCE_18497_SIZE" --source-1-output "$source_18497" \
      --source-2-project-id 505 --source-2-file-id 18498 \
      --source-2-object-version-id 11459 \
      --source-2-checksum "$SOURCE_18498_SHA256" \
      --source-2-size "$SOURCE_18498_SIZE" --source-2-output "$source_18498" \
      8<&- 10<&- 11>&- 12<&-
  exec 9<&-
  /bin/chmod 0400 "$source_18497" "$source_18498"
  require_exact_source "$source_18497" "$SOURCE_18497_SHA256" "$SOURCE_18497_SIZE"
  require_exact_source "$source_18498" "$SOURCE_18498_SHA256" "$SOURCE_18498_SIZE"

  /usr/bin/env -i PATH="$FIXED_PATH" HOME="$expected_root/home" LANG=C LC_ALL=C \
    "$BIM_LW2_E1_CANARY_EXECUTOR" --consume-purpose-v1 \
      --purpose RUN_TWO_IFC_CANARY \
      --capability-fd 10 --launch-receipt-fd 7 --canary-script-fd 12 \
      --run-root-fd 14 --native-launcher "$BIM_LW2_E1_NATIVE_LAUNCHER" \
      --rootless-runtime "$BIM_LW2_E1_ROOTLESS_RUNTIME" \
      --prebuilt-test-runner "$BIM_LW2_E1_CANARY_RUNNER" \
      --run-id "$BIM_LW2_E1_RUN_ID" \
      --git-head "$BIM_LW2_E1_EXPECTED_GIT_SHA" \
      --mysql-image "$BIM_LW2_E1_MYSQL_IMAGE" \
      --minio-image "$BIM_LW2_E1_MINIO_IMAGE" \
      --ifcopenshell-image "$BIM_LW2_E1_IFCOPENSHELL_IMAGE" \
      --ifcopenshell-build "$BIM_LW2_E1_IFCOPENSHELL_BUILD" \
      --fragments-image "$BIM_LW2_E1_FRAGMENTS_IMAGE" \
      --source-18497 "$source_18497" --source-18498 "$source_18498" \
      8<&- 9<&- 11>&-
  exec 10<&-

  printf 'BIM_LW2_E1_NATIVE_CHILD_COMPLETE_V1' >&11
}

case "${1:-}" in
  --self-test)
    [[ "$#" == 1 ]] || not_provisioned "invalid_self_test_arguments"
    self_test
    ;;
  --native-run)
    [[ "$#" == 1 ]] || not_provisioned "invalid_native_arguments"
    native_run
    ;;
  --run)
    not_provisioned "direct_run_forbidden_use_native_launcher"
    ;;
  *)
    not_provisioned "use_--self-test_or_native_launcher"
    ;;
esac
