#!/usr/bin/env bash
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
DETAIL_FILE="${ROOT_DIR}/frontend/src/modules/data-steward/pages/AssetProjectDetailPage.vue"
UTIL_FILE="${ROOT_DIR}/frontend/src/modules/data-steward/utils/projectGovernanceMode.ts"

PASS=0
FAIL=0

pass() {
  PASS=$((PASS + 1))
  echo "PASS $1"
}

fail() {
  FAIL=$((FAIL + 1))
  echo "FAIL $1"
}

contains() {
  local file="$1"
  local needle="$2"
  local label="$3"
  if grep -qF "${needle}" "${file}"; then
    pass "${label}"
  else
    fail "${label}"
  fi
}

not_contains() {
  local file="$1"
  local needle="$2"
  local label="$3"
  if grep -qF "${needle}" "${file}"; then
    fail "${label}"
  else
    pass "${label}"
  fi
}

echo "=== MD-GATE: project governance mode frontend contract ==="

if [[ -f "${UTIL_FILE}" ]]; then
  pass "governance mode utility exists"
else
  fail "governance mode utility exists"
fi

if [[ -f "${UTIL_FILE}" ]]; then
  contains "${UTIL_FILE}" "LEGACY_ASSET_ONLY" "legacy asset-only mode is defined"
  contains "${UTIL_FILE}" "resolveProjectGovernanceMode" "governance mode resolver is exported"
fi

contains "${DETAIL_FILE}" "legacyProjectMode" "project workbench has legacy-mode branch"
contains "${DETAIL_FILE}" "visibleProjectWorkspaceTabs" "project tabs are filtered by mode"
contains "${DETAIL_FILE}" "ensureAllowedWorkspaceTab" "direct route tabs are normalized by mode"
contains "${DETAIL_FILE}" "masterDataStatusLabel" "master-data badge uses mode-aware label"
not_contains "${DETAIL_FILE}" "v-for=\"item in projectWorkspaceTabs\"" "template no longer renders every workspace tab directly"

echo "PASS=${PASS} FAIL=${FAIL}"
if [[ "${FAIL}" -gt 0 ]]; then
  exit 1
fi
