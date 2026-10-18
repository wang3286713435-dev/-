#!/usr/bin/env bash
# FM-1: candidate-only collaboration file manager verification.
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "$0")/../.." && pwd)"

cd "${ROOT_DIR}"

corepack pnpm --dir collaboration-frontend test
corepack pnpm --dir collaboration-frontend typecheck
VITE_DATAHUB_BASE_URL=https://datahub.zhuoyusmart.top/ \
  corepack pnpm --dir collaboration-frontend build

DIST_ASSETS="${ROOT_DIR}/collaboration-frontend/dist/assets"
if ! rg -F -l -- 'files-v2/root' "${DIST_ASSETS}" >/dev/null; then
  printf 'Unified files-v2 route is missing from the production bundle.\n' >&2
  exit 1
fi
if ! rg -F -l -- '按项目目录浏览、搜索、预览和下载你有权访问的文件' "${DIST_ASSETS}" >/dev/null; then
  printf 'Unified file manager entry copy is missing from the production bundle.\n' >&2
  exit 1
fi
if rg -F -l -- 'VITE_COLLAB_UNIFIED_FILE_MANAGER' "${DIST_ASSETS}" >/dev/null; then
  printf 'Legacy unified file manager feature flag leaked into production.\n' >&2
  exit 1
fi

bash scripts/dev/check-main-query1-unified-file-read.sh

git diff --check

printf '\nFM-1 readonly file manager candidate: PASS\n'
