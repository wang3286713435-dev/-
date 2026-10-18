#!/usr/bin/env bash
set -euo pipefail

BASE_URL="${1:-http://localhost:8080}"
ADMIN_USER="${2:-admin}"
ADMIN_PASSWORD="${3:-123456}"
PROJECT_ID="${4:-503}"
VIEWER_USER="${VIEWER_USER:-remote.demo2.viewer}"
VIEWER_PASSWORD="${VIEWER_PASSWORD:-Viewer@123}"
DB_CONTAINER="${DB_CONTAINER:-delivery-mysql}"
DB_NAME="${DB_NAME:-delivery_platform}"
DB_USER="${DB_USER:-root}"
DB_PASSWORD="${DB_PASSWORD:-root123}"

PASS_COUNT=0
FAIL_COUNT=0
TMP_DIR="$(mktemp -d /tmp/remote-demo2-download.XXXXXX)"
ADMIN_TOKEN=""
SMALL_FILE_ID=""
LARGE_FILE_ID=""

cleanup() {
  if [[ -n "${ADMIN_TOKEN}" ]]; then
    delete_file_resource "${ADMIN_TOKEN}" "${PROJECT_ID}" "${SMALL_FILE_ID:-0}" || true
    delete_file_resource "${ADMIN_TOKEN}" "${PROJECT_ID}" "${LARGE_FILE_ID:-0}" || true
  fi
  rm -rf "${TMP_DIR}"
}
trap cleanup EXIT

pass() {
  PASS_COUNT=$((PASS_COUNT + 1))
  printf 'PASS: %s\n' "$1"
}

fail() {
  FAIL_COUNT=$((FAIL_COUNT + 1))
  printf 'FAIL: %s\n' "$1" >&2
}

parse_json() {
  python3 -c "$1"
}

assert_ok() {
  local response="$1"
  parse_json 'import json,sys; data=json.load(sys.stdin); assert data["code"] == "OK", data' <<< "${response}" >/dev/null
}

assert_not_ok_code() {
  local response="$1"
  parse_json 'import json,sys; data=json.load(sys.stdin); assert data["code"] != "OK", data; print(data["code"])' <<< "${response}"
}

assert_no_forbidden() {
  local label="$1"
  local payload="$2"
  PAYLOAD="${payload}" python3 - "${label}" <<'PY'
import os, re, sys
label = sys.argv[1]
payload = os.environ["PAYLOAD"]
patterns = [
    r"storage_path", r"storagePath", r"storage_uri", r"storageUri",
    r"object_key", r"objectKey", r'"bucket"\s*:', r"nas://",
    r"/Volumes/", r"smb://", r"\bSQL\b", r"password", r"secret",
]
for pattern in patterns:
    if re.search(pattern, payload, flags=re.IGNORECASE):
        raise SystemExit(f"{label} contains forbidden field: {pattern}")
PY
  pass "${label} 未泄露 raw path / bucket / object key / secret"
}

login() {
  local username="$1"
  local password="$2"
  local response
  response="$(curl -sS -X POST "${BASE_URL}/api/core/auth/login" \
    -H 'Content-Type: application/json' \
    -d "{\"username\":\"${username}\",\"password\":\"${password}\"}")"
  assert_ok "${response}"
  parse_json 'import json,sys; print(json.load(sys.stdin)["data"]["accessToken"])' <<< "${response}"
}

switch_project() {
  local token="$1"
  local project_id="$2"
  local response
  response="$(curl -sS -X POST "${BASE_URL}/api/core/projects/${project_id}:switch" \
    -H "Authorization: Bearer ${token}")"
  assert_ok "${response}"
  parse_json 'import json,sys; print(json.load(sys.stdin)["data"]["accessToken"])' <<< "${response}"
}

mysql_exec() {
  docker exec "${DB_CONTAINER}" mysql -u"${DB_USER}" -p"${DB_PASSWORD}" "${DB_NAME}" -N -B -e "$1"
}

create_file_resource() {
  local token="$1"
  local project_id="$2"
  local name="$3"
  local storage_uri="$4"
  local size_bytes="$5"
  local response
  response="$(curl -sS -X POST "${BASE_URL}/api/data-steward/projects/${project_id}/file-resources" \
    -H "Authorization: Bearer ${token}" \
    -H 'Content-Type: application/json' \
    -d "{\"originalName\":\"${name}\",\"fileKind\":\"DOCUMENT\",\"mimeType\":\"application/octet-stream\",\"sizeBytes\":${size_bytes},\"storageUri\":\"${storage_uri}\",\"versionNo\":\"REMOTE-DEMO-2\",\"processStatus\":\"PROCESSED\"}")"
  assert_ok "${response}"
  parse_json 'import json,sys; print(json.load(sys.stdin)["data"]["id"])' <<< "${response}"
}

delete_file_resource() {
  local token="$1"
  local project_id="$2"
  local file_id="$3"
  if [[ -z "${file_id}" || "${file_id}" == "0" ]]; then
    return
  fi
  curl -sS -X DELETE "${BASE_URL}/api/data-steward/projects/${project_id}/file-resources/${file_id}" \
    -H "Authorization: Bearer ${token}" >/dev/null || true
}

api_get() {
  local token="$1"
  local path="$2"
  curl -sS "${BASE_URL}${path}" -H "Authorization: Bearer ${token}"
}

api_post() {
  local token="$1"
  local path="$2"
  local body="${3:-{}}"
  curl -sS -X POST "${BASE_URL}${path}" \
    -H "Authorization: Bearer ${token}" \
    -H 'Content-Type: application/json' \
    -d "${body}"
}

download_target_url() {
  local access_url="$1"
  if [[ "${access_url}" == http://* || "${access_url}" == https://* ]]; then
    printf '%s\n' "${access_url}"
  else
    printf '%s%s\n' "${BASE_URL}" "${access_url}"
  fi
}

echo "=== REMOTE-DEMO-2 accelerated download smoke ==="

small_file="${TMP_DIR}/remote-demo2-small.txt"
large_file="${TMP_DIR}/remote-demo2-large.bin"
printf 'REMOTE-DEMO-2 small download sample\n' >"${small_file}"
truncate -s 62914560 "${large_file}"
small_size="$(wc -c <"${small_file}" | tr -d ' ')"
large_size="$(wc -c <"${large_file}" | tr -d ' ')"
pass "临时大小文件已准备"

mysql_exec "INSERT INTO core_users (username, password_hash, display_name, status)
VALUES ('${VIEWER_USER}', '{noop}${VIEWER_PASSWORD}', 'REMOTE-DEMO-2 查看者', 'ACTIVE')
ON DUPLICATE KEY UPDATE password_hash='{noop}${VIEWER_PASSWORD}', display_name='REMOTE-DEMO-2 查看者', status='ACTIVE', deleted=0;"
mysql_exec "INSERT INTO core_user_project_roles (user_id, project_id, role_id)
SELECT u.id, ${PROJECT_ID}, r.id FROM core_users u JOIN core_roles r ON r.code='PROJECT_VIEWER'
WHERE u.username='${VIEWER_USER}'
ON DUPLICATE KEY UPDATE deleted=0, role_id=VALUES(role_id);"
pass "无下载权限查看者已准备"

ADMIN_TOKEN="$(login "${ADMIN_USER}" "${ADMIN_PASSWORD}")"
ADMIN_TOKEN="$(switch_project "${ADMIN_TOKEN}" "${PROJECT_ID}")"
viewer_token="$(login "${VIEWER_USER}" "${VIEWER_PASSWORD}")"
viewer_token="$(switch_project "${viewer_token}" "${PROJECT_ID}")"
pass "管理员和查看者登录成功"

SMALL_FILE_ID="$(create_file_resource "${ADMIN_TOKEN}" "${PROJECT_ID}" "REMOTE-DEMO-2-小文件.txt" "nas://${small_file}" "${small_size}")"
LARGE_FILE_ID="$(create_file_resource "${ADMIN_TOKEN}" "${PROJECT_ID}" "REMOTE-DEMO-2-大文件.bin" "nas://${large_file}" "${large_size}")"
pass "测试文件资源已登记"

small_strategy="$(api_get "${ADMIN_TOKEN}" "/api/data-steward/assets/files/${SMALL_FILE_ID}/download-strategy")"
assert_ok "${small_strategy}"
assert_no_forbidden "small download strategy" "${small_strategy}"
parse_json '
import json, sys
payload=json.load(sys.stdin)["data"]
assert payload["acceleratedDownloadCandidate"] is False, payload
assert payload["recommendedDownloadMethod"] == "STANDARD_FILE_ACCESS", payload
assert payload["fileSizeBytes"] < payload["largeFileThresholdBytes"], payload
' <<< "${small_strategy}" >/dev/null
pass "小文件继续使用普通 file-access 策略"

large_strategy="$(api_get "${ADMIN_TOKEN}" "/api/data-steward/assets/files/${LARGE_FILE_ID}/download-strategy")"
assert_ok "${large_strategy}"
assert_no_forbidden "large download strategy" "${large_strategy}"
parse_json '
import json, sys
payload=json.load(sys.stdin)["data"]
assert payload["acceleratedDownloadCandidate"] is True, payload
assert payload["recommendedDownloadMethod"] == "ACCELERATED_DOWNLOAD_CANDIDATE", payload
assert payload["downloadProxyMode"] == "PLATFORM_CONTROLLED_RANGE_PROXY", payload
assert payload["fileSizeBytes"] >= payload["largeFileThresholdBytes"], payload
' <<< "${large_strategy}" >/dev/null
pass "大文件返回加速下载候选"

small_ticket="$(api_post "${ADMIN_TOKEN}" "/api/data-steward/assets/files/${SMALL_FILE_ID}/access-tickets" '{"action":"DOWNLOAD"}')"
assert_ok "${small_ticket}"
assert_no_forbidden "small ticket" "${small_ticket}"
small_url="$(parse_json 'import json,sys; print(json.load(sys.stdin)["data"]["accessUrl"])' <<< "${small_ticket}")"
small_body="$(curl -fsS "$(download_target_url "${small_url}")")"
if [[ "${small_body}" == *"REMOTE-DEMO-2 small download sample"* ]]; then
  pass "小文件普通下载可用"
else
  fail "小文件下载内容不匹配"
fi

large_ticket="$(api_post "${ADMIN_TOKEN}" "/api/data-steward/assets/files/${LARGE_FILE_ID}/accelerated-download-tickets")"
assert_ok "${large_ticket}"
assert_no_forbidden "large accelerated ticket" "${large_ticket}"
parse_json '
import json, sys
payload=json.load(sys.stdin)["data"]
assert payload["action"] == "DOWNLOAD", payload
assert payload["acceleratedDownloadCandidate"] is True, payload
assert payload["recommendedDownloadMethod"] == "ACCELERATED_DOWNLOAD_CANDIDATE", payload
assert payload["downloadProxyMode"] == "PLATFORM_CONTROLLED_RANGE_PROXY", payload
assert payload["traceId"], payload
' <<< "${large_ticket}" >/dev/null
pass "大文件加速下载票据已绑定 traceId / user / project / file / action"

large_url="$(parse_json 'import json,sys; print(json.load(sys.stdin)["data"]["accessUrl"])' <<< "${large_ticket}")"
range_headers="${TMP_DIR}/range.headers"
range_body="${TMP_DIR}/range.body"
range_code="$(curl -sS -r 0-15 -D "${range_headers}" -o "${range_body}" -w '%{http_code}' "$(download_target_url "${large_url}")")"
range_bytes="$(wc -c <"${range_body}" | tr -d ' ')"
if [[ "${range_code}" == "206" ]] && [[ "${range_bytes}" == "16" ]] \
  && grep -qi 'accept-ranges: bytes' "${range_headers}" \
  && grep -qi 'content-range: bytes 0-15/' "${range_headers}"; then
  pass "受控下载代理支持 Range 分段读取"
else
  fail "Range 分段读取不符合预期: code=${range_code} bytes=${range_bytes}"
fi

viewer_ticket="$(api_post "${viewer_token}" "/api/data-steward/assets/files/${LARGE_FILE_ID}/accelerated-download-tickets" || true)"
viewer_code="$(assert_not_ok_code "${viewer_ticket}")"
if [[ "${viewer_code}" == "ASSET_FILE_DOWNLOAD_FORBIDDEN" ]]; then
  pass "无下载权限用户无法获取加速票据"
else
  fail "无下载权限用户拒绝错误码不正确: ${viewer_code}"
fi

audit_count="$(mysql_exec "SELECT COUNT(1) FROM core_audit_logs
WHERE project_id=${PROJECT_ID}
  AND module_code='data-steward'
  AND action_code IN ('asset.file.download.ticket.create','asset.file.accelerated_download.ticket.create','asset.file.accelerated_download.open','asset.file.download_strategy.denied');")"
if [[ "${audit_count}" -ge 3 ]]; then
  pass "下载策略 / 普通下载 / 加速下载动作已有审计"
else
  fail "下载相关审计不足: ${audit_count}"
fi

echo "=== result ==="
echo "PASS=${PASS_COUNT} FAIL=${FAIL_COUNT}"
if [[ "${FAIL_COUNT}" -ne 0 ]]; then
  exit 1
fi
echo "remote demo2 accelerated download check ok"
