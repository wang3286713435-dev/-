#!/usr/bin/env bash
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
PROVISION_SCRIPT="${ROOT_DIR}/scripts/dev/provision-bim-worker-mtls-candidate.sh"
START_SCRIPT="${ROOT_DIR}/scripts/dev/start-bim-worker-gateway-18443.sh"
SEED_SCRIPT="${ROOT_DIR}/scripts/dev/seed-bim-worker-v92-node-cert.sh"
CLEANUP_SCRIPT="${ROOT_DIR}/scripts/dev/cleanup-bim-worker-gateway-candidate.sh"

fail() {
  printf 'BIM worker gateway provisioning contract failed: %s\n' "$1" >&2
  exit 1
}

TEST_ID="contract-$(date -u +%Y%m%dT%H%M%SZ)-$$"
TEST_ROOT="$(mktemp -d /private/tmp/bim-worker-gateway-contract.XXXXXX)"
WEAK_RUN_DIR="/private/tmp/zhuoyu-bim-worker-gateway-candidate/${TEST_ID}-weak"
STRONG_RUN_DIR="/private/tmp/zhuoyu-bim-worker-gateway-candidate/${TEST_ID}-strong"
SENTINEL_DIR="/private/tmp/zhuoyu-bim-worker-gateway-candidate/${TEST_ID}-sentinel"

cleanup_test() {
  rm -rf -- \
    "${TEST_ROOT}" "${WEAK_RUN_DIR}" "${STRONG_RUN_DIR}" "${SENTINEL_DIR}"
}
trap cleanup_test EXIT INT TERM

[[ -x "${PROVISION_SCRIPT}" ]] \
  || fail 'mTLS provisioning script is missing or not executable'
[[ -x "${START_SCRIPT}" ]] \
  || fail 'dedicated gateway launcher is missing or not executable'
[[ -x "${SEED_SCRIPT}" ]] \
  || fail 'V92 node/certificate seed script is missing or not executable'
[[ -x "${CLEANUP_SCRIPT}" ]] \
  || fail 'manifest-owned cleanup script is missing or not executable'

PROVISION_SOURCE="$(<"${PROVISION_SCRIPT}")"
[[ "${PROVISION_SOURCE}" == *'BIM_WORKER_WINDOWS_CSR'* ]] \
  || fail 'provisioning must consume a Windows-generated CSR'
[[ "${PROVISION_SOURCE}" == *'openssl x509 -req'* ]] \
  || fail 'provisioning must sign the Windows-generated CSR'
[[ "${PROVISION_SOURCE}" != *'client.key'* ]] \
  || fail 'Mac provisioning must never create a Windows client private key'
[[ "${PROVISION_SOURCE}" != *'-passout "pass:${SERVER_STORE_PASSWORD}"'* \
  && "${PROVISION_SOURCE}" != *'-storepass "${TRUST_STORE_PASSWORD}"'* ]] \
  || fail 'keystore secrets must not appear in child-process command lines'

openssl genrsa -out "${TEST_ROOT}/weak-client.key.pem" 2048 >/dev/null 2>&1
openssl req -new -sha256 -key "${TEST_ROOT}/weak-client.key.pem" \
  -subj '/CN=weak-windows-candidate' \
  -addext 'basicConstraints=critical,CA:FALSE' \
  -addext 'extendedKeyUsage=clientAuth' \
  -out "${TEST_ROOT}/weak-client.csr.pem" >/dev/null 2>&1
if BIM_WORKER_WINDOWS_CSR="${TEST_ROOT}/weak-client.csr.pem" \
  BIM_WORKER_GATEWAY_BIND_ADDRESS=192.168.1.67 \
  BIM_WORKER_GATEWAY_RUN_ID="${TEST_ID}-weak" \
  "${PROVISION_SCRIPT}" >/dev/null 2>&1; then
  fail 'provisioning accepted an RSA key smaller than 3072 bits'
fi

openssl genrsa -out "${TEST_ROOT}/strong-client.key.pem" 3072 >/dev/null 2>&1
openssl req -new -sha256 -key "${TEST_ROOT}/strong-client.key.pem" \
  -subj '/CN=windows-candidate-contract' \
  -addext 'basicConstraints=critical,CA:FALSE' \
  -addext 'extendedKeyUsage=clientAuth' \
  -out "${TEST_ROOT}/strong-client.csr.pem" >/dev/null 2>&1
PROVISION_OUTPUT="$(
  BIM_WORKER_WINDOWS_CSR="${TEST_ROOT}/strong-client.csr.pem" \
  BIM_WORKER_GATEWAY_BIND_ADDRESS=192.168.1.67 \
  BIM_WORKER_GATEWAY_RUN_ID="${TEST_ID}-strong" \
  "${PROVISION_SCRIPT}"
)"
[[ "${PROVISION_OUTPUT}" == *'status=PROVISIONED'* \
  && -f "${STRONG_RUN_DIR}/pki/windows-node.crt.pem" \
  && -f "${STRONG_RUN_DIR}/gateway-runtime.properties" \
  && -f "${STRONG_RUN_DIR}/run.manifest" ]] \
  || fail 'disposable CSR provisioning did not create the candidate bundle'
[[ "$(stat -f '%Lp' "${STRONG_RUN_DIR}/gateway-runtime.properties")" == '600' \
  && "$(stat -f '%Lp' "${STRONG_RUN_DIR}/run.manifest")" == '600' ]] \
  || fail 'candidate secrets and manifest are not owner-only'
NODE_PURPOSE="$(openssl x509 \
  -in "${STRONG_RUN_DIR}/pki/windows-node.crt.pem" -noout -purpose)"
[[ "${NODE_PURPOSE}" == *'SSL client : Yes'* ]] \
  || fail 'signed disposable node certificate lacks ClientAuth'
CA_TEXT="$(openssl x509 \
  -in "${STRONG_RUN_DIR}/pki/candidate-ca.crt.pem" -noout -text)"
[[ "${CA_TEXT}" == *'CA:TRUE'* \
  && "${CA_TEXT}" == *'Certificate Sign'* \
  && "${CA_TEXT}" == *'CRL Sign'* ]] \
  || fail 'candidate issuer lacks explicit CA signing constraints'
if grep -R -Fq -- 'PRIVATE KEY' \
    "${STRONG_RUN_DIR}/pki/windows-node.csr.pem" \
    "${STRONG_RUN_DIR}/pki/windows-node.crt.pem"; then
  fail 'Windows client private key leaked into the Mac candidate run'
fi

START_SOURCE="$(<"${START_SCRIPT}")"
CLEANUP_SOURCE="$(<"${CLEANUP_SCRIPT}")"
for required in \
  'jar_sha256' \
  'process_started_at' \
  '--spring.profiles.active=production,bim-worker-gateway' \
  '--spring.flyway.enabled=false' \
  '--delivery.bim-lw.activation.worker=false' \
  '--delivery.bim-lw.activation.retry=false' \
  '--delivery.mobile.enabled=false' \
  '--delivery.mobile.development-password-login.enabled=false' \
  '--delivery.mobile.registration.enabled=false' \
  '--delivery.mobile.upload.enabled=false' \
  '--delivery.mobile.viewer.enabled=false'; do
  [[ "${START_SOURCE}" == *"${required}"* ]] \
    || fail "launcher is missing required identity/safety control: ${required}"
done
for required in 'jar_sha256' 'process_started_at' 'verify_process_identity'; do
  [[ "${CLEANUP_SOURCE}" == *"${required}"* ]] \
    || fail "cleanup is missing exact process proof: ${required}"
done
[[ "${CLEANUP_SOURCE}" != *'lsof -ti'* \
  && "${CLEANUP_SOURCE}" != *'pkill'* \
  && "${CLEANUP_SOURCE}" != *'killall'* ]] \
  || fail 'cleanup must never select processes by port, name, or wildcard'

MYSQL_FIXTURE="${STRONG_RUN_DIR}/mysql-executor-fixture"
cat >"${MYSQL_FIXTURE}" <<'FIXTURE'
#!/usr/bin/env bash
set -euo pipefail
database="$1"
sql="$(cat)"
state="$(dirname "$0")/fake-candidate-db.state"
[[ "${database}" == bim_worker_gateway_candidate_* ]] || exit 91
if [[ "${sql}" == *"SCHEMA_OK"* ]]; then
  printf 'SCHEMA_OK\n'
elif [[ "${sql}" == *"active_other="* ]]; then
  if [[ -f "${state}" ]]; then
    printf 'node=1\ncertificate=1\nactive_other=0\n'
  else
    printf 'node=0\ncertificate=0\nactive_other=0\n'
  fi
elif [[ "${sql}" == *"INSERT INTO visualization_bim_worker_nodes"* ]]; then
  : >"${state}"
  printf 'node_id=17\ncertificate_id=31\n'
elif [[ "${sql}" == *"DELETE FROM visualization_bim_worker_node_certificates"* ]]; then
  rm -f "${state}"
  printf 'certificate_remaining=0\nnode_remaining=0\n'
else
  printf 'unexpected fixture SQL\n' >&2
  exit 92
fi
FIXTURE
chmod 700 "${MYSQL_FIXTURE}"

SEED_ENV=(
  BIM_WORKER_GATEWAY_RUN_DIR="${STRONG_RUN_DIR}"
  BIM_WORKER_GATEWAY_MYSQL_EXECUTOR="${MYSQL_FIXTURE}"
  BIM_WORKER_GATEWAY_DATABASE=bim_worker_gateway_candidate_contract_123456
)
env "${SEED_ENV[@]}" "${SEED_SCRIPT}" >/dev/null
[[ "$(sed -nE 's/^node_created=([01])$/\1/p' "${STRONG_RUN_DIR}/seed.state")" == '1' \
  && "$(sed -nE 's/^certificate_created=([01])$/\1/p' "${STRONG_RUN_DIR}/seed.state")" == '1' ]] \
  || fail 'first candidate seed did not record run ownership'
env "${SEED_ENV[@]}" "${SEED_SCRIPT}" >/dev/null
[[ "$(sed -nE 's/^node_created=([01])$/\1/p' "${STRONG_RUN_DIR}/seed.state")" == '1' \
  && "$(sed -nE 's/^certificate_created=([01])$/\1/p' "${STRONG_RUN_DIR}/seed.state")" == '1' ]] \
  || fail 'idempotent reseed lost the original run ownership'

mkdir -p "${SENTINEL_DIR}"
printf 'must-survive\n' >"${SENTINEL_DIR}/sentinel.txt"
env \
  BIM_WORKER_GATEWAY_RUN_DIR="${STRONG_RUN_DIR}" \
  BIM_WORKER_GATEWAY_MYSQL_EXECUTOR="${MYSQL_FIXTURE}" \
  "${CLEANUP_SCRIPT}" >/dev/null
[[ ! -e "${STRONG_RUN_DIR}" \
  && -f "${SENTINEL_DIR}/sentinel.txt" ]] \
  || fail 'cleanup did not stay inside the manifest-owned run directory'
env \
  BIM_WORKER_GATEWAY_RUN_DIR="${STRONG_RUN_DIR}" \
  BIM_WORKER_GATEWAY_MYSQL_EXECUTOR="${MYSQL_FIXTURE}" \
  "${CLEANUP_SCRIPT}" >/dev/null \
  || fail 'repeated cleanup is not idempotent'

printf 'BIM worker gateway provisioning contract passed\n'
