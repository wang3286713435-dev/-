#!/usr/bin/env bash
set -euo pipefail
umask 077

GATEWAY_PORT=18443

fail() {
  printf 'BIM worker mTLS candidate provisioning failed: %s\n' "$1" >&2
  exit 1
}

require_command() {
  command -v "$1" >/dev/null 2>&1 || fail "required command is unavailable: $1"
}

require_absolute_regular_file() {
  local path="$1"
  local label="$2"
  [[ "${path}" == /* ]] || fail "${label} must be an absolute path"
  [[ -f "${path}" && ! -L "${path}" ]] \
    || fail "${label} must be a regular non-symlink file"
}

validate_run_id() {
  [[ "$1" =~ ^[A-Za-z0-9][A-Za-z0-9._-]{5,79}$ ]] \
    || fail 'run id must contain 6-80 safe characters'
}

validate_bind_address() {
  BIND_ADDRESS_VALUE="$1" python3 - <<'PY'
import ipaddress
import os

raw = os.environ["BIND_ADDRESS_VALUE"].strip()
try:
    address = ipaddress.ip_address(raw)
except ValueError as error:
    raise SystemExit(f"bind address must be one literal IP address: {error}")
if address.is_unspecified or address.is_loopback or address.is_multicast:
    raise SystemExit("bind address must be non-loopback and non-wildcard")
PY
}

usage() {
  printf '%s\n' \
    'Usage: BIM_WORKER_WINDOWS_CSR=/absolute/node.csr.pem \' \
    '       BIM_WORKER_GATEWAY_BIND_ADDRESS=192.168.1.x \' \
    '       BIM_WORKER_GATEWAY_RUN_ID=run-identifier \' \
    '       scripts/dev/provision-bim-worker-mtls-candidate.sh'
}

if [[ "${1:-}" == '--help' ]]; then
  usage
  exit 0
fi

require_command openssl
require_command keytool
require_command python3

WINDOWS_CSR="${BIM_WORKER_WINDOWS_CSR:-}"
BIND_ADDRESS="${BIM_WORKER_GATEWAY_BIND_ADDRESS:-}"
RUN_ID="${BIM_WORKER_GATEWAY_RUN_ID:-$(date -u +%Y%m%dT%H%M%SZ)-$$}"
RUN_ROOT="${BIM_WORKER_GATEWAY_RUN_ROOT:-/private/tmp/zhuoyu-bim-worker-gateway-candidate}"
VALID_DAYS="${BIM_WORKER_GATEWAY_CERTIFICATE_DAYS:-14}"

[[ -n "${WINDOWS_CSR}" ]] || fail 'BIM_WORKER_WINDOWS_CSR is required'
[[ -n "${BIND_ADDRESS}" ]] \
  || fail 'BIM_WORKER_GATEWAY_BIND_ADDRESS is required'
[[ "${RUN_ROOT}" == /* ]] || fail 'run root must be an absolute path'
[[ "${VALID_DAYS}" =~ ^[0-9]+$ ]] \
  || fail 'certificate lifetime must be an integer number of days'
(( VALID_DAYS >= 1 && VALID_DAYS <= 30 )) \
  || fail 'candidate certificate lifetime must be between 1 and 30 days'
validate_run_id "${RUN_ID}"
validate_bind_address "${BIND_ADDRESS}"
require_absolute_regular_file "${WINDOWS_CSR}" 'Windows CSR'

openssl req -in "${WINDOWS_CSR}" -noout -verify >/dev/null 2>&1 \
  || fail 'Windows CSR signature is invalid'
CSR_TEXT="$(openssl req -in "${WINDOWS_CSR}" -noout -text)"
[[ "${CSR_TEXT}" == *'Public Key Algorithm: rsaEncryption'* ]] \
  || fail 'Windows CSR must use RSA'
RSA_BITS="$(
  printf '%s\n' "${CSR_TEXT}" \
    | sed -nE 's/.*RSA Public-Key: \(([0-9]+) bit\).*/\1/p' \
    | head -1
)"
[[ "${RSA_BITS}" =~ ^[0-9]+$ && "${RSA_BITS}" -ge 3072 ]] \
  || fail 'Windows CSR RSA key must be at least 3072 bits'
[[ "${CSR_TEXT}" == *'Requested Extensions:'* \
  && "${CSR_TEXT}" == *'CA:FALSE'* \
  && "${CSR_TEXT}" == *'TLS Web Client Authentication'* ]] \
  || fail 'Windows CSR must explicitly request non-CA ClientAuth usage'

mkdir -p "${RUN_ROOT}"
chmod 700 "${RUN_ROOT}"
[[ ! -L "${RUN_ROOT}" ]] || fail 'run root must not be a symlink'
RUN_ROOT_REAL="$(cd "${RUN_ROOT}" && pwd -P)"
RUN_DIR="${RUN_ROOT_REAL}/${RUN_ID}"
[[ ! -e "${RUN_DIR}" ]] || fail 'run directory already exists'
mkdir "${RUN_DIR}"
chmod 700 "${RUN_DIR}"

PKI_DIR="${RUN_DIR}/pki"
mkdir "${PKI_DIR}"
chmod 700 "${PKI_DIR}"

CA_KEY="${PKI_DIR}/candidate-ca.key.pem"
CA_CERT="${PKI_DIR}/candidate-ca.crt.pem"
SERVER_KEY="${PKI_DIR}/gateway-server.key.pem"
SERVER_CSR="${PKI_DIR}/gateway-server.csr.pem"
SERVER_CERT="${PKI_DIR}/gateway-server.crt.pem"
WINDOWS_CSR_COPY="${PKI_DIR}/windows-node.csr.pem"
WINDOWS_CERT="${PKI_DIR}/windows-node.crt.pem"
SERVER_KEYSTORE="${PKI_DIR}/gateway-server.p12"
CLIENT_TRUSTSTORE="${PKI_DIR}/windows-client-ca-truststore.p12"
SERVER_EXT="${PKI_DIR}/gateway-server.ext.cnf"
CLIENT_EXT="${PKI_DIR}/windows-node.ext.cnf"
CA_EXT="${PKI_DIR}/candidate-ca.ext.cnf"
RUNTIME_PROPERTIES="${RUN_DIR}/gateway-runtime.properties"
RUN_MANIFEST="${RUN_DIR}/run.manifest"
SERVER_PASSWORD_FILE="${RUN_DIR}/.gateway-server-store.pass"
TRUST_PASSWORD_FILE="${RUN_DIR}/.gateway-trust-store.pass"

cp "${WINDOWS_CSR}" "${WINDOWS_CSR_COPY}"

RUN_DIGEST="$(printf '%s' "${RUN_ID}" | shasum -a 256 | cut -c1-16)"
openssl genrsa -out "${CA_KEY}" 3072 >/dev/null 2>&1
printf '%s\n' \
  '[req]' \
  'distinguished_name=candidate_ca_dn' \
  'prompt=no' \
  'x509_extensions=candidate_ca' \
  '[candidate_ca_dn]' \
  "CN=Zhuoyu BIM Candidate ${RUN_DIGEST}" \
  '[candidate_ca]' \
  'basicConstraints=critical,CA:TRUE,pathlen:0' \
  'keyUsage=critical,keyCertSign,cRLSign' \
  'subjectKeyIdentifier=hash' >"${CA_EXT}"
openssl req -x509 -new -sha256 -days "${VALID_DAYS}" \
  -key "${CA_KEY}" \
  -config "${CA_EXT}" -extensions candidate_ca \
  -out "${CA_CERT}" >/dev/null 2>&1
CA_TEXT="$(openssl x509 -in "${CA_CERT}" -noout -text)"
[[ "${CA_TEXT}" == *'CA:TRUE'* \
  && "${CA_TEXT}" == *'Certificate Sign'* \
  && "${CA_TEXT}" == *'CRL Sign'* ]] \
  || fail 'candidate issuer must be an explicit CA with signing-only usage'

openssl genrsa -out "${SERVER_KEY}" 3072 >/dev/null 2>&1
openssl req -new -sha256 -key "${SERVER_KEY}" \
  -subj "/CN=${BIND_ADDRESS}" -out "${SERVER_CSR}" >/dev/null 2>&1

printf '%s\n' \
  '[gateway_server]' \
  'basicConstraints=critical,CA:FALSE' \
  'keyUsage=critical,digitalSignature,keyEncipherment' \
  'extendedKeyUsage=serverAuth' \
  "subjectAltName=IP:${BIND_ADDRESS}" >"${SERVER_EXT}"
printf '%s\n' \
  '[windows_node]' \
  'basicConstraints=critical,CA:FALSE' \
  'keyUsage=critical,digitalSignature,keyEncipherment' \
  'extendedKeyUsage=clientAuth' >"${CLIENT_EXT}"

openssl x509 -req -sha256 -days "${VALID_DAYS}" \
  -in "${SERVER_CSR}" -CA "${CA_CERT}" -CAkey "${CA_KEY}" \
  -CAserial "${PKI_DIR}/candidate-ca.srl" -CAcreateserial \
  -extfile "${SERVER_EXT}" -extensions gateway_server \
  -out "${SERVER_CERT}" >/dev/null 2>&1
openssl x509 -req -sha256 -days "${VALID_DAYS}" \
  -in "${WINDOWS_CSR_COPY}" -CA "${CA_CERT}" -CAkey "${CA_KEY}" \
  -CAserial "${PKI_DIR}/candidate-ca.srl" \
  -extfile "${CLIENT_EXT}" -extensions windows_node \
  -out "${WINDOWS_CERT}" >/dev/null 2>&1

SERVER_STORE_PASSWORD="$(openssl rand -base64 36 | tr -d '\n')"
TRUST_STORE_PASSWORD="$(openssl rand -base64 36 | tr -d '\n')"
TOKEN_HMAC_KEY="$(openssl rand -base64 32 | tr -d '\n')"
printf '%s\n' "${SERVER_STORE_PASSWORD}" >"${SERVER_PASSWORD_FILE}"
printf '%s\n' "${TRUST_STORE_PASSWORD}" >"${TRUST_PASSWORD_FILE}"
chmod 600 "${SERVER_PASSWORD_FILE}" "${TRUST_PASSWORD_FILE}"
cleanup_ephemeral_password_files() {
  rm -f -- "${SERVER_PASSWORD_FILE}" "${TRUST_PASSWORD_FILE}"
}
trap cleanup_ephemeral_password_files EXIT INT TERM

openssl pkcs12 -export -name zhuoyu-bim-worker-gateway \
  -inkey "${SERVER_KEY}" -in "${SERVER_CERT}" -certfile "${CA_CERT}" \
  -out "${SERVER_KEYSTORE}" \
  -passout "file:${SERVER_PASSWORD_FILE}" >/dev/null 2>&1
keytool -importcert -noprompt -alias zhuoyu-bim-worker-candidate-ca \
  -file "${CA_CERT}" -keystore "${CLIENT_TRUSTSTORE}" \
  -storetype PKCS12 -storepass:file "${TRUST_PASSWORD_FILE}" >/dev/null 2>&1

cleanup_ephemeral_password_files
trap - EXIT INT TERM

cat >"${RUNTIME_PROPERTIES}" <<EOF
server.address=${BIND_ADDRESS}
server.port=${GATEWAY_PORT}
server.ssl.enabled=true
server.ssl.client-auth=need
server.ssl.key-store=file:${SERVER_KEYSTORE}
server.ssl.key-store-type=PKCS12
server.ssl.key-store-password=${SERVER_STORE_PASSWORD}
server.ssl.trust-store=file:${CLIENT_TRUSTSTORE}
server.ssl.trust-store-type=PKCS12
server.ssl.trust-store-password=${TRUST_STORE_PASSWORD}
spring.flyway.enabled=false
springdoc.api-docs.enabled=false
springdoc.swagger-ui.enabled=false
delivery.asset.job-worker.enabled=false
delivery.storage.objectification.queue-worker.enabled=false
delivery.bim-lw.activation.worker=false
delivery.bim-lw.activation.retry=false
delivery.mobile.enabled=false
delivery.bim-lw.remote-gateway.enabled=true
delivery.bim-lw.remote-gateway.token-hmac-key-base64=${TOKEN_HMAC_KEY}
EOF
chmod 600 "${RUNTIME_PROPERTIES}"

CA_FINGERPRINT="$(
  openssl x509 -in "${CA_CERT}" -noout -fingerprint -sha256 \
    | sed -E 's/^[^=]+=//; s/://g' | tr '[:upper:]' '[:lower:]'
)"
NODE_FINGERPRINT="$(
  openssl x509 -in "${WINDOWS_CERT}" -noout -fingerprint -sha256 \
    | sed -E 's/^[^=]+=//; s/://g' | tr '[:upper:]' '[:lower:]'
)"

cat >"${RUN_MANIFEST}" <<EOF
manifest_version=1
run_id=${RUN_ID}
run_dir=${RUN_DIR}
bind_address=${BIND_ADDRESS}
port=${GATEWAY_PORT}
runtime_properties=${RUNTIME_PROPERTIES}
server_keystore=${SERVER_KEYSTORE}
client_truststore=${CLIENT_TRUSTSTORE}
candidate_ca_certificate=${CA_CERT}
windows_node_certificate=${WINDOWS_CERT}
candidate_ca_fingerprint_sha256=${CA_FINGERPRINT}
windows_node_fingerprint_sha256=${NODE_FINGERPRINT}
process_pid=
process_command_sha256=
process_started_at=
jar_path=
jar_sha256=
seed_state_file=
EOF
chmod 600 "${RUN_MANIFEST}"

find "${RUN_DIR}" -type f -exec chmod 600 {} +

printf 'status=PROVISIONED run_id=%s run_dir=%s bind=%s port=%s\n' \
  "${RUN_ID}" "${RUN_DIR}" "${BIND_ADDRESS}" "${GATEWAY_PORT}"
printf 'windows_ca_certificate=%s\n' "${CA_CERT}"
printf 'windows_signed_certificate=%s\n' "${WINDOWS_CERT}"
