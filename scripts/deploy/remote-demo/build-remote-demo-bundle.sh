#!/usr/bin/env bash
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/../../.." && pwd)"
OUT_DIR="${ROOT_DIR}/tmp/remote-demo-1"
BUNDLE="${OUT_DIR}/zhuoyu-datahub-remote-demo.tar.gz"

rm -rf "${OUT_DIR}"
mkdir -p "${OUT_DIR}/bundle"

corepack pnpm --dir "${ROOT_DIR}/frontend" build

tar -czf "${OUT_DIR}/bundle/frontend-dist.tar.gz" -C "${ROOT_DIR}/frontend/dist" .
cp "${ROOT_DIR}/scripts/deploy/remote-demo/Caddyfile.template" "${OUT_DIR}/bundle/Caddyfile.template"
cp "${ROOT_DIR}/scripts/deploy/remote-demo/remote-demo.env.example" "${OUT_DIR}/bundle/remote-demo.env.example"
cp "${ROOT_DIR}/scripts/deploy/remote-demo/install-cloud-gateway.sh" "${OUT_DIR}/bundle/install-cloud-gateway.sh"
cp "${ROOT_DIR}/scripts/deploy/remote-demo/install-cloud-nginx-gateway.sh" "${OUT_DIR}/bundle/install-cloud-nginx-gateway.sh"
cp "${ROOT_DIR}/scripts/deploy/remote-demo/check-remote-demo.sh" "${OUT_DIR}/bundle/check-remote-demo.sh"
cp "${ROOT_DIR}/scripts/deploy/remote-demo/nginx-datahub.conf.template" "${OUT_DIR}/bundle/nginx-datahub.conf.template"

tar -czf "${BUNDLE}" -C "${OUT_DIR}/bundle" .

echo "${BUNDLE}"
