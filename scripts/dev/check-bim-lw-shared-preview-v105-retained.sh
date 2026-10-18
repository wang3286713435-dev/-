#!/usr/bin/env bash
# Recheck an already-retained V105 acceptance environment without recreating it.
set -euo pipefail

umask 077

ACCEPTANCE_DIR="${BIM_LW_ACCEPTANCE_DIR:?BIM_LW_ACCEPTANCE_DIR is required}"
BASE_URL="${BIM_LW_BASE_URL:-http://127.0.0.1:18184}"
FORMAL_URL="${FORMAL_URL:-http://127.0.0.1:8080}"
CREDS="${ACCEPTANCE_DIR}/private/credentials.json"
CONFIG="${ACCEPTANCE_DIR}/private/candidate.properties"
RUNTIME="${ACCEPTANCE_DIR}/runtime"
EVIDENCE="${ACCEPTANCE_DIR}/evidence/opaque-url-fix-gate.log"
READY_FRAGMENT="${ACCEPTANCE_DIR}/ready-package/model.frag"
PASS=0
FAIL=0
FORMAL_BEFORE=""
POINTER_ID=""
ORIGINAL_EPOCH=""
DB_CONTAINER=""
DB_USER=""
DB_PASSWORD=""
DB_NAME=""

pass() {
  PASS=$((PASS + 1))
  printf '[PASS] %s\n' "$1" | tee -a "${EVIDENCE}"
}

fail() {
  FAIL=$((FAIL + 1))
  printf '[FAIL] %s\n' "$1" | tee -a "${EVIDENCE}" >&2
  exit 1
}

listener_pid() {
  lsof -nP -tiTCP:"$1" -sTCP:LISTEN 2>/dev/null | head -1 || true
}

formal_fingerprint() {
  local pid health command_hash
  pid="$(listener_pid 8080)"
  health="$(curl -fsS --max-time 5 "${FORMAL_URL}/actuator/health" | jq -r '.status')"
  command_hash="$(ps -ww -p "${pid}" -o command= | shasum -a 256 | awk '{print $1}')"
  printf '%s:%s:%s' "${pid}" "${health}" "${command_hash}"
}

mysql_query() {
  docker exec -e MYSQL_PWD="${DB_PASSWORD}" "${DB_CONTAINER}" \
    mysql --default-character-set=utf8mb4 -u"${DB_USER}" -N -B "${DB_NAME}" -e "$1"
}

cleanup() {
  if [[ -n "${POINTER_ID}" && -n "${ORIGINAL_EPOCH}" ]]; then
    mysql_query "UPDATE visualization_bim_lw_ready_pointers SET pointer_epoch=${ORIGINAL_EPOCH} WHERE id=${POINTER_ID};" >/dev/null 2>&1 || true
  fi
  if [[ -n "${FORMAL_BEFORE}" ]]; then
    local formal_after
    formal_after="$(formal_fingerprint 2>/dev/null || true)"
    [[ "${formal_after}" == "${FORMAL_BEFORE}" ]] || printf '[FAIL] formal fingerprint drifted\n' >&2
  fi
}
trap cleanup EXIT

for command in curl jq lsof ps shasum awk sed docker dd cmp wc tee date chmod mv; do
  command -v "${command}" >/dev/null 2>&1 || fail "missing command: ${command}"
done
[[ -r "${CREDS}" && -r "${CONFIG}" && -r "${READY_FRAGMENT}" ]] || fail "retained acceptance inputs are incomplete"
[[ "$(stat -f '%Lp' "${CREDS}")" == "600" ]] || fail "credentials file must be 0600"
[[ "$(stat -f '%Lp' "${CONFIG}")" == "600" ]] || fail "candidate config must be 0600"
[[ "$(sed -n 's/^delivery.bim-lw.public-viewer.base-url=//p' "${CONFIG}")" == "https://collab.zhuoyusmart.top" ]] \
  || fail "public viewer base URL must be the origin"
FORMAL_BEFORE="$(formal_fingerprint)"
: >"${EVIDENCE}"

PROJECT_ID="$(jq -er '.projectId' "${CREDS}")"
MODEL_ID="$(jq -er '.model.modelId' "${CREDS}")"
REVISION_ID="$(jq -er '.model.revisionId' "${CREDS}")"
MOBILE_TOKEN="$(jq -er '.mobile.accessToken' "${CREDS}")"
LOGIN_NAME="$(jq -er '.collaboration.loginName' "${CREDS}")"
PASSWORD="$(jq -er '.collaboration.password' "${CREDS}")"

DATAHUB_LOGIN="${RUNTIME}/opaque-fix-datahub-login.json"
jq -n --arg username "${LOGIN_NAME}" --arg password "${PASSWORD}" \
  '{username:$username,password:$password}' \
  | curl -sS --connect-timeout 2 --max-time 30 -o "${DATAHUB_LOGIN}" -w '%{http_code}' \
      -H 'Content-Type: application/json' --data-binary @- "${BASE_URL}/api/core/auth/login" \
      >"${RUNTIME}/opaque-fix-datahub-login.status"
[[ "$(cat "${RUNTIME}/opaque-fix-datahub-login.status")" == "200" ]] || fail "DataHub login failed"
DATAHUB_TOKEN="$(jq -er '.data.accessToken' "${DATAHUB_LOGIN}")"

COLLAB_COOKIE="${RUNTIME}/opaque-fix-collab.cookies"
COLLAB_LOGIN="${RUNTIME}/opaque-fix-collab-login.json"
jq -n --arg loginName "${LOGIN_NAME}" --arg password "${PASSWORD}" \
  '{loginName:$loginName,password:$password}' \
  | curl -sS --connect-timeout 2 --max-time 30 -c "${COLLAB_COOKIE}" -o "${COLLAB_LOGIN}" -w '%{http_code}' \
      -H 'Content-Type: application/json' -H "Origin: ${BASE_URL}" --data-binary @- \
      "${BASE_URL}/api/collaboration/auth/password-login" \
      >"${RUNTIME}/opaque-fix-collab-login.status"
[[ "$(cat "${RUNTIME}/opaque-fix-collab-login.status")" == "200" ]] || fail "Collab login failed"
CSRF_TOKEN="$(jq -er '.data.csrfToken' "${COLLAB_LOGIN}")"
COLLAB_ENTER="${RUNTIME}/opaque-fix-collab-enter.json"
COLLAB_ENTER_STATUS="$(curl -sS --connect-timeout 2 --max-time 30 -b "${COLLAB_COOKIE}" \
  -o "${COLLAB_ENTER}" -w '%{http_code}' -X POST -H "Origin: ${BASE_URL}" \
  -H "X-CSRF-Token: ${CSRF_TOKEN}" "${BASE_URL}/api/collaboration/projects/${PROJECT_ID}:enter")"
[[ "${COLLAB_ENTER_STATUS}" == "200" ]] || fail "Collab project entry failed"
pass "three isolated sessions are ready"

exercise_surface() {
  local surface="$1"
  local root="$2"
  local launch="${RUNTIME}/opaque-fix-${surface}-launch.json"
  local exchange="${RUNTIME}/opaque-fix-${surface}-exchange.json"
  local catalog="${RUNTIME}/opaque-fix-${surface}-catalog.json"
  local range="${RUNTIME}/opaque-fix-${surface}-range.bin"
  local status launch_code session fragment
  local auth=()
  case "${surface}" in
    mobile) auth=(-H "Authorization: Bearer ${MOBILE_TOKEN}") ;;
    datahub) auth=(-H "Authorization: Bearer ${DATAHUB_TOKEN}") ;;
    collaboration) auth=(-b "${COLLAB_COOKIE}" -H "Origin: ${BASE_URL}" -H "X-CSRF-Token: ${CSRF_TOKEN}") ;;
  esac
  status="$(curl -sS --connect-timeout 2 --max-time 30 -o "${launch}" -w '%{http_code}' \
    -X POST "${auth[@]}" -H 'Content-Type: application/json' -d '{}' \
    "${BASE_URL}${root}/models/${MODEL_ID}/revisions/${REVISION_ID}/viewer-launches")"
  [[ "${status}" == "200" ]] || return 1
  launch_code="$(jq -er '.data.launchCode' "${launch}")"
  status="$(jq -n --arg launchCode "${launch_code}" '{launchCode:$launchCode}' \
    | curl -sS --connect-timeout 2 --max-time 30 -o "${exchange}" -w '%{http_code}' \
      -X POST "${auth[@]}" -H 'Content-Type: application/json' --data-binary @- \
      "${BASE_URL}${root}/viewer-launches:exchange")"
  [[ "${status}" == "200" ]] || return 1
  session="$(jq -er '.data.sessionHandle' "${exchange}")"
  status="$(curl -sS --connect-timeout 2 --max-time 30 -o "${catalog}" -w '%{http_code}' \
    -H "X-Zhuoyu-BIM-Viewer-Session: ${session}" "${BASE_URL}${root}/viewer-session/artifacts")"
  [[ "${status}" == "200" ]] || return 1
  fragment="$(jq -er '.data.artifacts[] | select(.artifactCode=="FRAGMENTS_MODEL") | .artifactHandle' "${catalog}")"
  status="$(curl -sS --connect-timeout 2 --max-time 60 -o "${range}" -w '%{http_code}' \
    -H "X-Zhuoyu-BIM-Viewer-Session: ${session}" -H 'Range: bytes=0-63' \
    "${BASE_URL}${root}/viewer-session/artifacts/${fragment}/content")"
  [[ "${status}" == "206" ]] || return 1
  [[ "$(wc -c <"${range}" | tr -d ' ')" == "64" ]] || return 1
  dd if="${READY_FRAGMENT}" bs=64 count=1 2>/dev/null | cmp - "${range}" >/dev/null
}

exercise_surface mobile "/api/mobile/v1/projects/${PROJECT_ID}/bim-lw" || fail "Mobile opaque launch flow failed"
pass "Mobile opaque launch/exchange and FRAGMENTS Range 206"
exercise_surface datahub "/api/data-steward/projects/${PROJECT_ID}/bim-lw" || fail "DataHub opaque launch flow failed"
pass "DataHub opaque launch/exchange and FRAGMENTS Range 206"
exercise_surface collaboration "/api/collaboration/projects/${PROJECT_ID}/bim-lw" || fail "Collab opaque launch flow failed"
pass "Collab opaque launch/exchange and FRAGMENTS Range 206"

MALICIOUS_STATUS="$(curl -sS --connect-timeout 2 --max-time 30 \
  -o "${RUNTIME}/opaque-fix-malicious.json" -w '%{http_code}' -X POST \
  -H "Authorization: Bearer ${DATAHUB_TOKEN}" -H 'Content-Type: application/json' -d '{}' \
  "${BASE_URL}/api/data-steward/projects/${PROJECT_ID}/bim-lw/models/bmm_invalid/revisions/${REVISION_ID}/viewer-launches")"
[[ "${MALICIOUS_STATUS}" =~ ^(400|403|404)$ ]] || fail "malicious opaque model id did not fail closed"
pass "malicious opaque model id fails closed without 5xx"
CROSS_STATUS="$(curl -sS --connect-timeout 2 --max-time 30 \
  -o "${RUNTIME}/opaque-fix-cross-project.json" -w '%{http_code}' -X POST \
  -H "Authorization: Bearer ${DATAHUB_TOKEN}" -H 'Content-Type: application/json' -d '{}' \
  "${BASE_URL}/api/data-steward/projects/506/bim-lw/models/${MODEL_ID}/revisions/${REVISION_ID}/viewer-launches")"
[[ "${CROSS_STATUS}" =~ ^(401|403|404)$ ]] || fail "cross-project opaque ids did not fail closed"
pass "cross-project opaque ids fail closed"

DB_USER="$(sed -n 's/^spring.datasource.username=//p' "${CONFIG}")"
DB_PASSWORD="$(sed -n 's/^spring.datasource.password=//p' "${CONFIG}")"
DB_NAME="$(sed -n 's#^spring.datasource.url=jdbc:mysql://[^/]*/\([^?]*\).*$#\1#p' "${CONFIG}")"
DB_CONTAINER="$(docker ps --format '{{.Names}} {{.Ports}}' | awk '$0 ~ /13328->3306/ {print $1; exit}')"
POINTER_ID="$(mysql_query 'SELECT id FROM visualization_bim_lw_ready_pointers ORDER BY id LIMIT 1;')"
ORIGINAL_EPOCH="$(mysql_query "SELECT pointer_epoch FROM visualization_bim_lw_ready_pointers WHERE id=${POINTER_ID};")"
DRIFT_LAUNCH="${RUNTIME}/opaque-fix-drift-launch.json"
DRIFT_LAUNCH_STATUS="$(curl -sS --connect-timeout 2 --max-time 30 -o "${DRIFT_LAUNCH}" -w '%{http_code}' \
  -X POST -H "Authorization: Bearer ${MOBILE_TOKEN}" -H 'Content-Type: application/json' -d '{}' \
  "${BASE_URL}/api/mobile/v1/projects/${PROJECT_ID}/bim-lw/models/${MODEL_ID}/revisions/${REVISION_ID}/viewer-launches")"
[[ "${DRIFT_LAUNCH_STATUS}" == "200" ]] || fail "pre-drift launch failed"
DRIFT_CODE="$(jq -er '.data.launchCode' "${DRIFT_LAUNCH}")"
mysql_query "UPDATE visualization_bim_lw_ready_pointers SET pointer_epoch=pointer_epoch+1 WHERE id=${POINTER_ID};" >/dev/null
DRIFT_EXCHANGE_STATUS="$(jq -n --arg launchCode "${DRIFT_CODE}" '{launchCode:$launchCode}' \
  | curl -sS --connect-timeout 2 --max-time 30 -o "${RUNTIME}/opaque-fix-drift-exchange.json" -w '%{http_code}' \
      -X POST -H "Authorization: Bearer ${MOBILE_TOKEN}" -H 'Content-Type: application/json' --data-binary @- \
      "${BASE_URL}/api/mobile/v1/projects/${PROJECT_ID}/bim-lw/viewer-launches:exchange")"
[[ "${DRIFT_EXCHANGE_STATUS}" =~ ^(404|409|410)$ ]] || fail "READY drift did not invalidate launch code"
mysql_query "UPDATE visualization_bim_lw_ready_pointers SET pointer_epoch=${ORIGINAL_EPOCH} WHERE id=${POINTER_ID};" >/dev/null
POINTER_ID=""
ORIGINAL_EPOCH=""
pass "READY pointer drift invalidates the old launch code"

EXPIRES_AT="$(date -u -v+7d '+%Y-%m-%dT%H:%M:%SZ')"
PUBLIC_CREATE="${RUNTIME}/opaque-fix-public-create.json"
PUBLIC_STATUS="$(jq -n --arg expiresAt "${EXPIRES_AT}" '{expiresAt:$expiresAt}' \
  | curl -sS --connect-timeout 2 --max-time 30 -o "${PUBLIC_CREATE}" -w '%{http_code}' \
      -X POST -H "Authorization: Bearer ${MOBILE_TOKEN}" -H 'Content-Type: application/json' --data-binary @- \
      "${BASE_URL}/api/mobile/v1/projects/${PROJECT_ID}/bim-lw/models/${MODEL_ID}/revisions/${REVISION_ID}/preview-shares")"
[[ "${PUBLIC_STATUS}" == "200" ]] || fail "public preview share create/reuse failed"
PUBLIC_URL="$(jq -er '.data.publicUrl' "${PUBLIC_CREATE}")"
case "${PUBLIC_URL}" in
  https://collab.zhuoyusmart.top/public/model-preview\#*) ;;
  *) fail "public preview URL is not rooted at the exact page" ;;
esac
PUBLIC_FRAGMENT="${PUBLIC_URL#https://collab.zhuoyusmart.top/public/model-preview#}"
[[ "${PUBLIC_FRAGMENT}" != *'/public/model-preview'* ]] || fail "public preview URL contains a duplicate page path"
jq --arg publicUrl "${PUBLIC_URL}" '.publicPreview.publicUrl=$publicUrl' "${CREDS}" >"${CREDS}.tmp"
chmod 600 "${CREDS}.tmp"
mv "${CREDS}.tmp" "${CREDS}"
pass "public preview URL contains /public/model-preview exactly once"

[[ "$(formal_fingerprint)" == "${FORMAL_BEFORE}" ]] || fail "formal 8080 changed during retained gate"
pass "formal 8080 fingerprint is unchanged"
printf 'PASS=%s FAIL=%s\n' "${PASS}" "${FAIL}" | tee -a "${EVIDENCE}"
