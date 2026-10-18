#!/usr/bin/env bash
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
SERVICE_FILE="${ROOT_DIR}/backend/delivery-data-steward/src/main/java/com/zhuoyu/delivery/datasteward/storage/StorageMigrationApplicationService.java"
CAPACITY_FILE="${ROOT_DIR}/backend/delivery-data-steward/src/main/java/com/zhuoyu/delivery/datasteward/storage/StorageObjectificationQueueCapacityPolicy.java"
STORAGE_FILE="${ROOT_DIR}/backend/delivery-data-steward/src/main/java/com/zhuoyu/delivery/datasteward/storage/StorageService.java"

pass_count=0
fail_count=0

pass() {
  pass_count=$((pass_count + 1))
  printf 'PASS %s\n' "$1"
}

fail() {
  fail_count=$((fail_count + 1))
  printf 'FAIL %s\n' "$1"
}

assert_contains() {
  local file="$1"
  local pattern="$2"
  local message="$3"
  if rg -q "${pattern}" "${file}"; then
    pass "${message}"
  else
    fail "${message}"
  fi
}

printf 'M3Y-5B-F2 large historical objectification checks\n'

assert_contains "${CAPACITY_FILE}" \
  'MAX_FILE_SIZE_BYTES = 16L \* 1024L \* 1024L \* 1024L' \
  'single-file safety limit is explicitly bounded at 16 GiB'
assert_contains "${SERVICE_FILE}" \
  'QUEUE_MAX_TOTAL_BYTES = 4L \* 1024L \* 1024L \* 1024L' \
  'ordinary queue batch budget remains bounded at 4 GiB'
assert_contains "${CAPACITY_FILE}" \
  'candidateSizeBytes > ordinaryBatchBudgetBytes' \
  'files above the ordinary batch budget use explicit singleton admission'

admission_usage_count="$(rg -c 'queueCapacityPolicy\.evaluateBatchAdmission' "${SERVICE_FILE}")"
if [[ "${admission_usage_count}" -ge 2 ]]; then
  pass 'manual queue and Autopilot both use the shared singleton admission policy'
else
  fail 'manual queue and Autopilot both use the shared singleton admission policy'
fi

assert_contains "${SERVICE_FILE}" \
  'if \(admission\.singleton\(\)\)' \
  'Autopilot stops planning after admitting one oversized file'
assert_contains "${STORAGE_FILE}" \
  'multipartUploadPolicy\.upload' \
  'objectification continues to reuse the existing streaming multipart uploader'

if (
  cd "${ROOT_DIR}/backend"
  ./mvnw -pl delivery-data-steward \
    -Dtest=StorageObjectificationQueueCapacityPolicyTest test
); then
  pass 'focused Java policy tests pass'
else
  fail 'focused Java policy tests pass'
fi

printf 'PASS=%s FAIL=%s\n' "${pass_count}" "${fail_count}"
if [[ "${fail_count}" -ne 0 ]]; then
  exit 1
fi
