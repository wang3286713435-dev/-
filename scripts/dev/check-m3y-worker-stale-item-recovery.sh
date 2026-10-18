#!/usr/bin/env bash
# M3Y Worker: stale item recovery must not steal or clear an active job lease.
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "$0")/../.." && pwd)"
SERVICE_FILE="${ROOT_DIR}/backend/delivery-data-steward/src/main/java/com/zhuoyu/delivery/datasteward/storage/StorageMigrationApplicationService.java"
TEST_FILE="${ROOT_DIR}/backend/delivery-data-steward/src/test/java/com/zhuoyu/delivery/datasteward/storage/StorageMigrationStaleQueueRecoveryTest.java"
PASS=0
FAIL=0

pass() {
  PASS=$((PASS + 1))
  printf '  [PASS] %s\n' "$1"
}

fail() {
  FAIL=$((FAIL + 1))
  printf '  [FAIL] %s\n' "$1" >&2
}

printf 'M3Y Worker stale item recovery checks\n'

POLL_METHOD="$(
  sed -n '/public void pollObjectificationQueue/,/^    }/p' "${SERVICE_FILE}"
)"
ITEM_RECOVERY_LINE="$(grep -n 'recoverStaleQueueItems();' <<<"${POLL_METHOD}" | cut -d: -f1)"
LEASE_RECOVERY_LINE="$(grep -n 'recoverExpiredQueueJobLeases();' <<<"${POLL_METHOD}" | cut -d: -f1)"
if [[ -n "${ITEM_RECOVERY_LINE}" && -n "${LEASE_RECOVERY_LINE}" ]] \
  && (( ITEM_RECOVERY_LINE < LEASE_RECOVERY_LINE )); then
  pass "item recovery and expired job lease recovery are separate steps"
else
  fail "item recovery and expired job lease recovery are not separated"
fi

ITEM_RECOVERY="$(
  sed -n '/private void recoverStaleQueueItems()/,/^    }/p' "${SERVICE_FILE}"
)"
if ! grep -q 'worker_lease_owner = NULL' <<<"${ITEM_RECOVERY}" \
  && ! grep -q 'worker_lease_until < CURRENT_TIMESTAMP' <<<"${ITEM_RECOVERY}" \
  && grep -q 'i.last_heartbeat_at < TIMESTAMPADD' <<<"${ITEM_RECOVERY}"; then
  pass "stale item recovery uses its own heartbeat and leaves the job lease intact"
else
  fail "stale item recovery still depends on or mutates the job lease"
fi

LEASE_RECOVERY="$(
  sed -n '/private void recoverExpiredQueueJobLeases()/,/^    }/p' "${SERVICE_FILE}"
)"
if grep -q 'j.worker_lease_until < CURRENT_TIMESTAMP' <<<"${LEASE_RECOVERY}" \
  && grep -q 'NOT EXISTS' <<<"${LEASE_RECOVERY}" \
  && grep -q "running_item.item_status = 'RUNNING'" <<<"${LEASE_RECOVERY}"; then
  pass "expired job lease is released only after all RUNNING items are gone"
else
  fail "expired job lease recovery can overlap a RUNNING item"
fi

if rg -q 'currentJobWithFreshRunningItemCannotBeLeasedBySecondWorker' "${TEST_FILE}" \
  && rg -q 'leaseClaimRechecksThatNoRunningItemAppearedAfterSelection' "${TEST_FILE}"; then
  pass "fresh item and lease claim race regressions are covered"
else
  fail "required stale/fresh item regression coverage is missing"
fi

if (
  cd "${ROOT_DIR}/backend"
  ./mvnw -q -pl delivery-data-steward -am \
    -Dtest=StorageMigrationStaleQueueRecoveryTest \
    -Dsurefire.failIfNoSpecifiedTests=false test
); then
  pass "focused stale recovery tests pass"
else
  fail "focused stale recovery tests failed"
fi

printf 'PASS=%d FAIL=%d\n' "${PASS}" "${FAIL}"
[[ "${FAIL}" -eq 0 ]]
