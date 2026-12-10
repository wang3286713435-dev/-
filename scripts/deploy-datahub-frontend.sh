#!/usr/bin/env bash
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
REPO_ROOT="$(cd "${SCRIPT_DIR}/.." && pwd)"
DIST_DIR="${REPO_ROOT}/frontend/dist"

CLOUD_HOST="${ZHUOYU_CLOUD_HOST:-root@134.175.238.186}"
CLOUD_RELEASE_BASE="/opt/zhuoyu-datahub/releases"
CLOUD_SITES_AVAILABLE="/etc/nginx/sites-available"
CLOUD_SITE_LINK="/etc/nginx/sites-enabled/datahub.zhuoyusmart.top"
CLOUD_WORKER_FALLBACK="/opt/zhuoyu-datahub/releases/project-catalog-cards-20261120-f1076fbd/office-file-route-worker.js"

LAN_RUNTIME_DIR="/Users/vc/.zhuoyu-delivery/releases/datahub-lan-5173-fallback-preflight-20261119/runtime"
LAN_ACTIVE_CONF="${LAN_RUNTIME_DIR}/active.conf"
LAN_RELEASES_BASE="/Users/vc/.zhuoyu-delivery/releases"
LAN_SERVICE_LABEL="com.zhuoyu.datahub.lan.static.20261119"

ACTION="${1:-deploy}"

verify_dist() {
  for required in \
    "${DIST_DIR}/index.html" \
    "${DIST_DIR}/zhuoyusmart/logo-mark.png" \
    "${DIST_DIR}/zhuoyusmart/favicon.svg" \
    "${DIST_DIR}/zhuoyusmart/favicon-32.png"
  do
    if [[ ! -f "${required}" ]]; then
      echo "Missing built asset: ${required}. Run pnpm --dir frontend build first." >&2
      exit 1
    fi
  done
  if [[ -e "${DIST_DIR}/bim-viewer.html" ]]; then
    echo "Unexpected bim-viewer.html in DataHub dist." >&2
    exit 1
  fi
}

render_nginx_conf() {
  local release_dir="$1"
  cat <<EOF
server {
    listen 80;
    server_name datahub.zhuoyusmart.top;

    root ${release_dir};
    index index.html;

    client_max_body_size 1024m;

    location /api/ {
        proxy_pass http://127.0.0.1:18080;
        proxy_http_version 1.1;
        proxy_set_header Host \$host;
        proxy_set_header X-Real-IP \$remote_addr;
        proxy_set_header X-Forwarded-For \$proxy_add_x_forwarded_for;
        proxy_set_header X-Forwarded-Proto \$scheme;
        proxy_read_timeout 300;
        proxy_send_timeout 300;
        proxy_buffering off;
        proxy_request_buffering off;
    }

    location /Tools/output/model/ {
        proxy_pass http://127.0.0.1:18080;
        proxy_http_version 1.1;
        proxy_set_header Host \$host;
        proxy_set_header X-Real-IP \$remote_addr;
        proxy_set_header X-Forwarded-For \$proxy_add_x_forwarded_for;
        proxy_set_header X-Forwarded-Proto \$scheme;
        proxy_read_timeout 300;
        proxy_send_timeout 300;
        proxy_buffering off;
        proxy_request_buffering off;
    }

    location = /office-file-route-worker.js {
        types { application/javascript js; }
        default_type application/javascript;
        try_files \$uri =404;
        add_header Cache-Control "private, no-store, no-cache, max-age=0, must-revalidate" always;
        add_header CDN-Cache-Control "no-store" always;
        add_header Cloudflare-CDN-Cache-Control "no-store" always;
        add_header X-Content-Type-Options nosniff always;
    }

    location = /index.html {
        add_header Cache-Control "no-store" always;
        add_header CDN-Cache-Control "no-store" always;
        add_header Cloudflare-CDN-Cache-Control "no-store" always;
    }

    location /assets/ {
        root ${release_dir};
        try_files \$uri =404;
        add_header Cache-Control "public, max-age=31536000, immutable" always;
    }

    location /zhuoyusmart/ {
        root ${release_dir};
        try_files \$uri =404;
        add_header Cache-Control "public, max-age=86400" always;
    }

    location / {
        try_files \$uri \$uri/ /index.html;
    }
}
EOF
}

deploy_cloud() {
  local release_id="$1"
  local remote_release_dir="${CLOUD_RELEASE_BASE}/${release_id}"
  local remote_site_conf="${CLOUD_SITES_AVAILABLE}/datahub.zhuoyusmart.top.${release_id}"
  local prev_site_record="${CLOUD_RELEASE_BASE}/${release_id}.previous-site"

  local prev_site
  prev_site="$(ssh -o BatchMode=yes -o ConnectTimeout=8 "${CLOUD_HOST}" "readlink -f '${CLOUD_SITE_LINK}' || true")"
  echo "Cloud previous site target: ${prev_site}" >&2

  ssh -o BatchMode=yes -o ConnectTimeout=8 "${CLOUD_HOST}" \
    "mkdir -p '${remote_release_dir}' && printf '%s\n' '${prev_site}' > '${prev_site_record}'"

  COPYFILE_DISABLE=1 tar -C "${DIST_DIR}" -cf - . | \
    ssh -o BatchMode=yes -o ConnectTimeout=15 "${CLOUD_HOST}" "tar -C '${remote_release_dir}' -xf -"

  render_nginx_conf "${remote_release_dir}" | \
    ssh -o BatchMode=yes -o ConnectTimeout=8 "${CLOUD_HOST}" "cat > '${remote_site_conf}'"

  ssh -o BatchMode=yes -o ConnectTimeout=8 "${CLOUD_HOST}" bash -s -- \
    "${remote_release_dir}" "${remote_site_conf}" "${CLOUD_SITE_LINK}" "${CLOUD_WORKER_FALLBACK}" "${prev_site}" <<'REMOTE_EOF'
set -euo pipefail
remote_release_dir="$1"
remote_site_conf="$2"
cloud_site_link="$3"
worker_fallback="$4"
prev_site="$5"

prev_root=""
if [[ -n "${prev_site}" && -f "${prev_site}" ]]; then
  prev_root="$(awk '/^[[:space:]]*root[[:space:]]+/{gsub(/;/, "", $2); print $2; exit}' "${prev_site}")"
fi

if [[ -n "${prev_root}" && -f "${prev_root}/office-file-route-worker.js" ]]; then
  cp "${prev_root}/office-file-route-worker.js" "${remote_release_dir}/office-file-route-worker.js"
elif [[ -f "${worker_fallback}" ]]; then
  cp "${worker_fallback}" "${remote_release_dir}/office-file-route-worker.js"
fi

ln -sfn "${remote_site_conf}" "${cloud_site_link}.next"
mv -Tf "${cloud_site_link}.next" "${cloud_site_link}"

if ! nginx -t; then
  echo "nginx -t failed; restoring previous symlink ${prev_site}" >&2
  if [[ -n "${prev_site}" ]]; then
    ln -sfn "${prev_site}" "${cloud_site_link}"
  fi
  exit 1
fi

systemctl reload nginx
REMOTE_EOF
  echo "Cloud deployed: ${remote_site_conf} (previous: ${prev_site})" >&2
  echo "${prev_site}"
}

deploy_lan() {
  local release_id="$1"
  local lan_static_dir="${LAN_RELEASES_BASE}/${release_id}/static"
  local backup_conf="${LAN_RUNTIME_DIR}/active.conf.bak-${release_id}"
  local tmp_conf="${LAN_RUNTIME_DIR}/active.conf.tmp-${release_id}"

  mkdir -p "${lan_static_dir}"
  cp -R "${DIST_DIR}/." "${lan_static_dir}/"

  if [[ -f "${LAN_ACTIVE_CONF}" && ! -f "${backup_conf}" ]]; then
    cp "${LAN_ACTIVE_CONF}" "${backup_conf}"
  fi

  python3 - "${LAN_ACTIVE_CONF}" "${tmp_conf}" "${lan_static_dir}" <<'PY'
import re
import sys
from pathlib import Path

src_path, tmp_path, new_root = sys.argv[1], sys.argv[2], sys.argv[3]
text = Path(src_path).read_text(encoding='utf-8')
text, n1 = re.subn(r'^(DocumentRoot\s+)"[^"]+"', rf'\1"{new_root}"', text, count=1, flags=re.M)
text, n2 = re.subn(r'^(<Directory\s+)"[^"]+">', rf'\1"{new_root}">', text, count=1, flags=re.M)
if n1 != 1 or n2 != 1:
    raise SystemExit(f'Failed to update active.conf cleanly (DocumentRoot={n1}, Directory={n2})')
Path(tmp_path).write_text(text, encoding='utf-8')
PY

  mv "${tmp_conf}" "${LAN_ACTIVE_CONF}"
  if ! /usr/sbin/httpd -t -f "${LAN_ACTIVE_CONF}" >/dev/null 2>&1; then
    echo "httpd config test failed; restoring ${backup_conf}" >&2
    cp "${backup_conf}" "${LAN_ACTIVE_CONF}"
    /usr/sbin/httpd -t -f "${LAN_ACTIVE_CONF}"
    exit 1
  fi

  launchctl kickstart -k "gui/$(id -u)/${LAN_SERVICE_LABEL}"
  echo "LAN :5173 updated to ${lan_static_dir} (backup: ${backup_conf})"
}

rollback_both() {
  local target_cloud_site="${1:?Usage: $0 rollback <cloud-site-conf-path> [lan-active-conf-backup]}"
  local target_lan_backup="${2:-}"

  ssh -o BatchMode=yes -o ConnectTimeout=8 "${CLOUD_HOST}" bash -s -- "${target_cloud_site}" "${CLOUD_SITE_LINK}" <<'REMOTE_EOF'
set -euo pipefail
target="$1"
link_path="$2"
if [[ ! -f "${target}" ]]; then
  echo "Cloud rollback target does not exist: ${target}" >&2
  exit 1
fi
ln -sfn "${target}" "${link_path}.next"
mv -Tf "${link_path}.next" "${link_path}"
nginx -t
systemctl reload nginx
REMOTE_EOF
  echo "Cloud rolled back to: ${target_cloud_site}"

  if [[ -n "${target_lan_backup}" ]]; then
    if [[ ! -f "${target_lan_backup}" ]]; then
      echo "LAN backup not found: ${target_lan_backup}" >&2
      exit 1
    fi
    cp "${target_lan_backup}" "${LAN_ACTIVE_CONF}"
    /usr/sbin/httpd -t -f "${LAN_ACTIVE_CONF}"
    launchctl kickstart -k "gui/$(id -u)/${LAN_SERVICE_LABEL}"
    echo "LAN :5173 rolled back using: ${target_lan_backup}"
  fi
}

case "${ACTION}" in
  deploy)
    verify_dist
    SHORT_SHA="$(git -C "${REPO_ROOT}" rev-parse --short HEAD 2>/dev/null || echo nogit)"
    RELEASE_ID="${RELEASE_ID:-datahub-$(date +%Y%m%d-%H%M%S)-${SHORT_SHA}}"
    PREV_CLOUD_SITE="$(deploy_cloud "${RELEASE_ID}" | tail -n 1)"
    deploy_lan "${RELEASE_ID}"
    echo ""
    echo "=== DEPLOY COMPLETE ==="
    echo "RELEASE_ID=${RELEASE_ID}"
    echo "Rollback command:"
    echo "  bash ${REPO_ROOT}/scripts/deploy-datahub-frontend.sh rollback '${PREV_CLOUD_SITE}' '${LAN_RUNTIME_DIR}/active.conf.bak-${RELEASE_ID}'"
    ;;
  rollback)
    shift
    rollback_both "$@"
    ;;
  *)
    echo "Usage: $0 [deploy | rollback <cloud-site-conf-path> [lan-active-conf-backup]]" >&2
    exit 1
    ;;
esac
