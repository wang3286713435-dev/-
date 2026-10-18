#!/bin/bash
set -euo pipefail

CONFIG="${1:-${FILE_DELIVERY_COS_CONFIG:-$HOME/.zhuoyu-delivery/file-delivery-cos.properties}}"
ROOT="$(cd "$(dirname "$0")/../.." && pwd)"

if [[ ! -f "$CONFIG" ]]; then
  printf 'COS test configuration is missing: %s\n' "$CONFIG" >&2
  exit 2
fi
if [[ "$(stat -f '%Lp' "$CONFIG")" != "600" ]]; then
  printf 'COS test configuration must use mode 0600.\n' >&2
  exit 2
fi

FILE_DELIVERY_COS_TEST_CONFIG="$CONFIG" \
  "$ROOT/backend/mvnw" \
  -f "$ROOT/backend/pom.xml" \
  -pl delivery-data-steward -am \
  -Dtest=TencentCosCacheGatewayIntegrationTest \
  -Dsurefire.failIfNoSpecifiedTests=false \
  test
