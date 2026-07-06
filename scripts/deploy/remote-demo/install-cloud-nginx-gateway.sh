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

BACKEND_HOST_PORT="${REMOTE_DEMO_LOCAL_BACKEND#http://}"
BACKEND_HOST_PORT="${BACKEND_HOST_PORT#https://}"
BACKEND_HOST_PORT="${BACKEND_HOST_PORT%/}"

if ! command -v nginx >/dev/null 2>&1; then
  apt-get update
  apt-get install -y nginx
fi

mkdir -p "${REMOTE_DEMO_WEB_ROOT}"
tar -xzf "${SCRIPT_DIR}/frontend-dist.tar.gz" -C "${REMOTE_DEMO_WEB_ROOT}"
chown -R www-data:www-data "${REMOTE_DEMO_WEB_ROOT}" 2>/dev/null || true

sed \
  -e "s#server_name datahub.zhuoyusmart.top;#server_name ${REMOTE_DEMO_DOMAIN};#g" \
  -e "s#/opt/zhuoyu-datahub/frontend#${REMOTE_DEMO_WEB_ROOT}#g" \
  -e "s#http://REPLACE_WITH_LOCAL_TAILSCALE_BACKEND:8080#http://${BACKEND_HOST_PORT}#g" \
  "${SCRIPT_DIR}/nginx-datahub.conf.template" \
  > "/etc/nginx/sites-available/${REMOTE_DEMO_DOMAIN}"

ln -sfn "/etc/nginx/sites-available/${REMOTE_DEMO_DOMAIN}" "/etc/nginx/sites-enabled/${REMOTE_DEMO_DOMAIN}"
nginx -t
systemctl reload nginx

echo "Nginx cloud gateway installed for ${REMOTE_DEMO_DOMAIN}."
echo "Backend target: http://${BACKEND_HOST_PORT}"
