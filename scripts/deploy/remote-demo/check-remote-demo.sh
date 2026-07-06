#!/usr/bin/env bash
set -euo pipefail

BASE_URL="${1:-https://datahub.zhuoyusmart.top}"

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

if curl -fsS "${BASE_URL}/" >/dev/null; then
  pass "frontend is reachable"
else
  fail "frontend is not reachable"
fi

if curl -fsS "${BASE_URL}/api/visualization-adapter/glandar/static/ThreeJsEngine/glendale.v1.umd.js" >/dev/null; then
  pass "Glandar engine script is proxied through public domain"
else
  fail "Glandar engine script is not reachable through public domain"
fi

if curl -fsS "${BASE_URL}/api/core/auth/me" >/dev/null; then
  fail "unauthenticated /api/core/auth/me should not be public"
else
  pass "backend auth boundary is active"
fi

echo "PASS=${PASS} FAIL=${FAIL}"
if [[ "${FAIL}" -gt 0 ]]; then
  exit 1
fi
