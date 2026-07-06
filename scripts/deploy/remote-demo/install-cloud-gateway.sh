#!/usr/bin/env bash
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
ENV_FILE="${SCRIPT_DIR}/remote-demo.env"

if [[ ! -f "${ENV_FILE}" ]]; then
  echo "Missing ${ENV_FILE}. Copy remote-demo.env.example to remote-demo.env and fill it first." >&2
  exit 1
fi

set -a
# shellcheck source=/dev/null
source "${ENV_FILE}"
set +a

: "${REMOTE_DEMO_DOMAIN:?REMOTE_DEMO_DOMAIN is required}"
: "${REMOTE_DEMO_WEB_ROOT:?REMOTE_DEMO_WEB_ROOT is required}"
: "${REMOTE_DEMO_LOCAL_BACKEND:?REMOTE_DEMO_LOCAL_BACKEND is required}"

if ! command -v caddy >/dev/null 2>&1; then
  if command -v apt-get >/dev/null 2>&1; then
    apt-get update
    apt-get install -y debian-keyring debian-archive-keyring apt-transport-https curl
    curl -1sLf 'https://dl.cloudsmith.io/public/caddy/stable/gpg.key' \
      | gpg --dearmor -o /usr/share/keyrings/caddy-stable-archive-keyring.gpg
    curl -1sLf 'https://dl.cloudsmith.io/public/caddy/stable/debian.deb.txt' \
      > /etc/apt/sources.list.d/caddy-stable.list
    apt-get update
    apt-get install -y caddy
  else
    echo "Caddy is not installed and this installer only supports apt-based Linux." >&2
    exit 1
  fi
fi

mkdir -p "${REMOTE_DEMO_WEB_ROOT}"
tar -xzf "${SCRIPT_DIR}/frontend-dist.tar.gz" -C "${REMOTE_DEMO_WEB_ROOT}"
chown -R caddy:caddy "${REMOTE_DEMO_WEB_ROOT}" 2>/dev/null || true

mkdir -p /etc/caddy
cat > /etc/caddy/Caddyfile <<CADDY
${REMOTE_DEMO_DOMAIN} {
	root * ${REMOTE_DEMO_WEB_ROOT}
	encode zstd gzip

	header {
		X-Content-Type-Options nosniff
		Referrer-Policy strict-origin-when-cross-origin
	}

	@backend path /api/* /Tools/output/model/*
	reverse_proxy @backend ${REMOTE_DEMO_LOCAL_BACKEND} {
		transport http {
			dial_timeout 10s
			response_header_timeout 60s
		}
	}

	try_files {path} /index.html
	file_server
}
CADDY

systemctl enable caddy
systemctl reload caddy || systemctl restart caddy

echo "Cloud gateway installed for ${REMOTE_DEMO_DOMAIN}."
echo "Backend target: ${REMOTE_DEMO_LOCAL_BACKEND}"
