#!/usr/bin/env bash
# FM-1: candidate-only collaboration file manager verification.
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "$0")/../.." && pwd)"

cd "${ROOT_DIR}"

corepack pnpm --dir collaboration-frontend test
corepack pnpm --dir collaboration-frontend typecheck
VITE_COLLAB_UNIFIED_FILE_MANAGER=true \
  corepack pnpm --dir collaboration-frontend build

bash scripts/dev/check-main-query1-unified-file-read.sh

git diff --check

printf '\nFM-1 readonly file manager candidate: PASS\n'
