#!/usr/bin/env bash
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
COMPONENT="${ROOT_DIR}/frontend/src/modules/data-steward/components/AssetProjectFileBrowser.vue"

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
  local needle="$1"
  local label="$2"
  if grep -qF "${needle}" "${COMPONENT}"; then
    pass "${label}"
  else
    fail "${label}"
  fi
}

echo "=== FM-PERF-1: file browser cache/preload contract ==="

contains "directoryChildrenCache" "directory children cache exists"
contains "getDirectoryChildrenCacheKey" "cache key includes directory/filter/page context"
contains "applyDirectoryChildrenCache" "cached directory result can hydrate UI immediately"
contains "prefetchLikelyDirectories" "neighbor directories are prefetched in background"
contains "invalidateDirectoryChildrenCache" "cache invalidates after write operations"
contains "void prefetchLikelyDirectories()" "load flow triggers background prefetch"

echo "PASS=${PASS} FAIL=${FAIL}"
if [[ "${FAIL}" -gt 0 ]]; then
  exit 1
fi
