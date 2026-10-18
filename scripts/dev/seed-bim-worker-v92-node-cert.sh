#!/usr/bin/env bash
set -euo pipefail
umask 077

fail() {
  printf 'BIM worker V92 node/certificate seed failed: %s\n' "$1" >&2
  exit 1
}

private_mode() {
  stat -f '%Lp' "$1" 2>/dev/null || stat -c '%a' "$1"
}

manifest_value() {
  local manifest="$1"
  local key="$2"
  awk -F= -v wanted="${key}" '
    $1 == wanted {
      if (seen++) exit 2
      sub(/^[^=]*=/, "")
      value=$0
    }
    END {
      if (seen == 1) print value
      else exit 1
    }
  ' "${manifest}"
}

update_manifest_value() {
  local manifest="$1"
  local key="$2"
  local value="$3"
  local temporary="${manifest}.tmp.$$"
  awk -F= -v wanted="${key}" -v replacement="${value}" '
    BEGIN { changed=0 }
    $1 == wanted {
      if (changed++) exit 2
      print wanted "=" replacement
      next
    }
    { print }
    END { if (changed != 1) exit 1 }
  ' "${manifest}" >"${temporary}" \
    || { rm -f "${temporary}"; fail "manifest key is invalid: ${key}"; }
  chmod 600 "${temporary}"
  mv "${temporary}" "${manifest}"
}

certificate_time() {
  CERTIFICATE_TIME_VALUE="$1" python3 - <<'PY'
import datetime
import os
import re

raw = os.environ["CERTIFICATE_TIME_VALUE"].split("=", 1)[-1]
raw = re.sub(r"\s+", " ", raw.strip())
parsed = datetime.datetime.strptime(raw, "%b %d %H:%M:%S %Y %Z")
print(parsed.strftime("%Y-%m-%d %H:%M:%S.%f"))
PY
}

hex_utf8() {
  TEXT_TO_HEX="$1" python3 - <<'PY'
import os
print(os.environ["TEXT_TO_HEX"].encode("utf-8").hex())
PY
}

RUN_DIR="${BIM_WORKER_GATEWAY_RUN_DIR:-}"
MYSQL_EXECUTOR="${BIM_WORKER_GATEWAY_MYSQL_EXECUTOR:-}"
DATABASE="${BIM_WORKER_GATEWAY_DATABASE:-}"
DISPLAY_NAME="${BIM_WORKER_NODE_DISPLAY_NAME:-Windows BIM Worker Candidate}"
MAX_CONCURRENCY="${BIM_WORKER_NODE_MAX_CONCURRENCY:-1}"

[[ "${RUN_DIR}" == /* && -d "${RUN_DIR}" && ! -L "${RUN_DIR}" ]] \
  || fail 'BIM_WORKER_GATEWAY_RUN_DIR must be an absolute non-symlink directory'
RUN_DIR="$(cd "${RUN_DIR}" && pwd -P)"
MANIFEST="${RUN_DIR}/run.manifest"
[[ -f "${MANIFEST}" && ! -L "${MANIFEST}" ]] \
  || fail 'run manifest is unavailable'
[[ "$(private_mode "${MANIFEST}")" == '600' ]] \
  || fail 'run manifest must have mode 0600'
[[ "$(manifest_value "${MANIFEST}" manifest_version)" == '1' \
  && "$(manifest_value "${MANIFEST}" run_dir)" == "${RUN_DIR}" ]] \
  || fail 'run manifest ownership is invalid'

[[ "${MYSQL_EXECUTOR}" == "${RUN_DIR}/"* \
  && -f "${MYSQL_EXECUTOR}" && -x "${MYSQL_EXECUTOR}" \
  && ! -L "${MYSQL_EXECUTOR}" ]] \
  || fail 'candidate MySQL executor must be a run-owned non-symlink executable'
[[ "$(private_mode "${MYSQL_EXECUTOR}")" == '700' ]] \
  || fail 'candidate MySQL executor must have mode 0700'
[[ "${DATABASE}" =~ ^bim_worker_gateway_candidate_[A-Za-z0-9_]{6,64}$ ]] \
  || fail 'candidate database name is outside the approved namespace'
[[ "${MAX_CONCURRENCY}" =~ ^[0-9]+$ ]] \
  || fail 'node max concurrency must be an integer'
(( MAX_CONCURRENCY >= 1 && MAX_CONCURRENCY <= 4 )) \
  || fail 'candidate node concurrency must be between 1 and 4'
(( ${#DISPLAY_NAME} >= 1 && ${#DISPLAY_NAME} <= 128 )) \
  || fail 'node display name must contain 1-128 characters'

WINDOWS_CERT="$(manifest_value "${MANIFEST}" windows_node_certificate)"
[[ "${WINDOWS_CERT}" == "${RUN_DIR}/"* \
  && -f "${WINDOWS_CERT}" && ! -L "${WINDOWS_CERT}" ]] \
  || fail 'run-owned Windows node certificate is unavailable'
CERTIFICATE_PURPOSE="$(
  openssl x509 -in "${WINDOWS_CERT}" -noout -purpose 2>/dev/null
)"
[[ "${CERTIFICATE_PURPOSE}" == *'SSL client : Yes'* ]] \
  || fail 'Windows node certificate lacks ClientAuth usage'

CERTIFICATE_FINGERPRINT="$(
  openssl x509 -in "${WINDOWS_CERT}" -noout -fingerprint -sha256 \
    | sed -E 's/^[^=]+=//; s/://g' | tr '[:upper:]' '[:lower:]'
)"
SERIAL_HEX="$(
  openssl x509 -in "${WINDOWS_CERT}" -noout -serial \
    | sed -E 's/^[^=]+=//; s/://g' | tr '[:upper:]' '[:lower:]'
)"
SERIAL_DIGEST="$(printf '%s' "${SERIAL_HEX}" | shasum -a 256 | awk '{print $1}')"
PUBLIC_KEY_DIGEST="$(
  openssl x509 -in "${WINDOWS_CERT}" -pubkey -noout \
    | openssl pkey -pubin -outform DER 2>/dev/null \
    | shasum -a 256 | awk '{print $1}'
)"
NODE_HANDLE="${BIM_WORKER_NODE_HANDLE:-bimnode_${PUBLIC_KEY_DIGEST}}"
[[ "${NODE_HANDLE}" =~ ^bimnode_[0-9a-f]{64}$ ]] \
  || fail 'node handle must be one opaque bimnode SHA-256 handle'
[[ "${CERTIFICATE_FINGERPRINT}" =~ ^[0-9a-f]{64}$ \
  && "${SERIAL_DIGEST}" =~ ^[0-9a-f]{64}$ ]] \
  || fail 'certificate identity could not be normalized'

VALID_FROM="$(certificate_time "$(openssl x509 -in "${WINDOWS_CERT}" -noout -startdate)")"
VALID_UNTIL="$(certificate_time "$(openssl x509 -in "${WINDOWS_CERT}" -noout -enddate)")"
DISPLAY_NAME_HEX="$(hex_utf8 "${DISPLAY_NAME}")"

SCHEMA_STATUS="$("${MYSQL_EXECUTOR}" "${DATABASE}" <<'SQL'
SELECT IF(
  EXISTS(
    SELECT 1 FROM information_schema.tables
    WHERE table_schema = DATABASE()
      AND table_name = 'visualization_bim_worker_nodes'
  ) AND EXISTS(
    SELECT 1 FROM information_schema.tables
    WHERE table_schema = DATABASE()
      AND table_name = 'visualization_bim_worker_node_certificates'
  ),
  'SCHEMA_OK',
  'SCHEMA_MISSING'
);
SQL
)"
[[ "${SCHEMA_STATUS}" == *'SCHEMA_OK'* ]] \
  || fail 'candidate database has not completed V92'

EXISTING="$("${MYSQL_EXECUTOR}" "${DATABASE}" <<SQL
SELECT CONCAT('node=', COUNT(*))
FROM visualization_bim_worker_nodes
WHERE node_handle = '${NODE_HANDLE}';
SELECT CONCAT('certificate=', COUNT(*))
FROM visualization_bim_worker_node_certificates
WHERE certificate_fingerprint_sha256 = '${CERTIFICATE_FINGERPRINT}';
SELECT CONCAT('active_other=', COUNT(*))
FROM visualization_bim_worker_node_certificates certificate
JOIN visualization_bim_worker_nodes node ON node.id = certificate.node_id
WHERE node.node_handle = '${NODE_HANDLE}'
  AND certificate.state = 'ACTIVE'
  AND certificate.certificate_fingerprint_sha256 <> '${CERTIFICATE_FINGERPRINT}';
SQL
)"
NODE_EXISTED="$(printf '%s\n' "${EXISTING}" | sed -nE 's/^node=([0-9]+)$/\1/p' | tail -1)"
CERTIFICATE_EXISTED="$(printf '%s\n' "${EXISTING}" | sed -nE 's/^certificate=([0-9]+)$/\1/p' | tail -1)"
ACTIVE_OTHER="$(printf '%s\n' "${EXISTING}" | sed -nE 's/^active_other=([0-9]+)$/\1/p' | tail -1)"
[[ "${NODE_EXISTED}" =~ ^[01]$ \
  && "${CERTIFICATE_EXISTED}" =~ ^[01]$ \
  && "${ACTIVE_OTHER}" =~ ^[0-9]+$ ]] \
  || fail 'candidate database returned an invalid seed preflight result'
[[ "${ACTIVE_OTHER}" == '0' ]] \
  || fail 'node already has a different active certificate'

SEEDED="$("${MYSQL_EXECUTOR}" "${DATABASE}" <<SQL
START TRANSACTION;
INSERT INTO visualization_bim_worker_nodes (
  node_handle, display_name, node_kind, status, max_concurrency
) VALUES (
  '${NODE_HANDLE}', CONVERT(UNHEX('${DISPLAY_NAME_HEX}') USING utf8mb4),
  'WINDOWS_ONE_STOP', 'ACTIVE', ${MAX_CONCURRENCY}
) ON DUPLICATE KEY UPDATE
  id = LAST_INSERT_ID(id),
  display_name = VALUES(display_name),
  max_concurrency = VALUES(max_concurrency);
SET @node_id = (
  SELECT id FROM visualization_bim_worker_nodes
  WHERE node_handle = '${NODE_HANDLE}' AND status = 'ACTIVE'
);
INSERT INTO visualization_bim_worker_node_certificates (
  node_id, certificate_fingerprint_sha256, certificate_serial_digest,
  state, valid_from, valid_until
) SELECT
  @node_id, '${CERTIFICATE_FINGERPRINT}', '${SERIAL_DIGEST}',
  'ACTIVE', '${VALID_FROM}', '${VALID_UNTIL}'
WHERE @node_id IS NOT NULL
ON DUPLICATE KEY UPDATE id = LAST_INSERT_ID(id);
SELECT CONCAT('node_id=', @node_id);
SELECT CONCAT('certificate_id=', id)
FROM visualization_bim_worker_node_certificates
WHERE node_id = @node_id
  AND certificate_fingerprint_sha256 = '${CERTIFICATE_FINGERPRINT}'
  AND state = 'ACTIVE';
COMMIT;
SQL
)"
NODE_ID="$(printf '%s\n' "${SEEDED}" | sed -nE 's/^node_id=([0-9]+)$/\1/p' | tail -1)"
CERTIFICATE_ID="$(printf '%s\n' "${SEEDED}" | sed -nE 's/^certificate_id=([0-9]+)$/\1/p' | tail -1)"
[[ "${NODE_ID}" =~ ^[0-9]+$ && "${CERTIFICATE_ID}" =~ ^[0-9]+$ ]] \
  || fail 'candidate node/certificate seed did not commit exactly one identity'

SEED_STATE="${RUN_DIR}/seed.state"
NODE_CREATED=$((1 - NODE_EXISTED))
CERTIFICATE_CREATED=$((1 - CERTIFICATE_EXISTED))
if [[ -e "${SEED_STATE}" ]]; then
  [[ -f "${SEED_STATE}" && ! -L "${SEED_STATE}" \
    && "$(private_mode "${SEED_STATE}")" == '600' ]] \
    || fail 'existing seed state is not a private regular file'
  [[ "$(manifest_value "${SEED_STATE}" state_version)" == '1' \
    && "$(manifest_value "${SEED_STATE}" database)" == "${DATABASE}" \
    && "$(manifest_value "${SEED_STATE}" node_id)" == "${NODE_ID}" \
    && "$(manifest_value "${SEED_STATE}" node_handle)" == "${NODE_HANDLE}" \
    && "$(manifest_value "${SEED_STATE}" certificate_id)" == "${CERTIFICATE_ID}" \
    && "$(manifest_value "${SEED_STATE}" certificate_fingerprint_sha256)" == "${CERTIFICATE_FINGERPRINT}" ]] \
    || fail 'existing seed state belongs to a different candidate identity'
  NODE_CREATED="$(manifest_value "${SEED_STATE}" node_created)"
  CERTIFICATE_CREATED="$(
    manifest_value "${SEED_STATE}" certificate_created
  )"
  [[ "${NODE_CREATED}" =~ ^[01]$ \
    && "${CERTIFICATE_CREATED}" =~ ^[01]$ ]] \
    || fail 'existing seed ownership flags are invalid'
fi
cat >"${SEED_STATE}" <<EOF
state_version=1
database=${DATABASE}
node_id=${NODE_ID}
node_handle=${NODE_HANDLE}
node_created=${NODE_CREATED}
certificate_id=${CERTIFICATE_ID}
certificate_fingerprint_sha256=${CERTIFICATE_FINGERPRINT}
certificate_created=${CERTIFICATE_CREATED}
EOF
chmod 600 "${SEED_STATE}"
update_manifest_value "${MANIFEST}" seed_state_file "${SEED_STATE}"
chmod 600 "${MANIFEST}"

printf 'status=SEEDED node_handle=%s node_id=%s certificate_id=%s\n' \
  "${NODE_HANDLE}" "${NODE_ID}" "${CERTIFICATE_ID}"
