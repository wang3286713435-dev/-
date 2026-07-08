#!/usr/bin/env bash
set -euo pipefail

BASE_URL="${BASE_URL:-http://127.0.0.1:8080}"
LOCAL_BACKEND_FROM_CLOUD="${LOCAL_BACKEND_FROM_CLOUD:-http://100.127.30.53:8080}"
REMOTE_HOST="${REMOTE_HOST:-root@134.175.238.186}"
PROJECT_ID="${PROJECT_ID:-503}"
PROJECT_CODE="${PROJECT_CODE:-105}"
ADMIN_USER="${ADMIN_USER:-admin}"
ADMIN_PASSWORD="${ADMIN_PASSWORD:-123456}"
MAX_CACHE_BYTES="${MAX_CACHE_BYTES:-21474836480}" # 20 GiB
FILE_IDS="${FILE_IDS:-}"
REMOTE_CACHE_ROOT="${REMOTE_CACHE_ROOT:-/srv/datahub-download-cache/files}"
DB_CONTAINER="${DB_CONTAINER:-delivery-mysql}"
DB_NAME="${DB_NAME:-delivery_platform}"
DB_USER="${DB_USER:-root}"
DB_PASSWORD="${DB_PASSWORD:-root123}"

PASS_COUNT=0
FAIL_COUNT=0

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

mysql_exec() {
  docker exec "${DB_CONTAINER}" mysql -u"${DB_USER}" -p"${DB_PASSWORD}" "${DB_NAME}" -N -B -e "$1"
}

login() {
  local response
  response="$(curl -sS -X POST "${BASE_URL}/api/core/auth/login" \
    -H 'Content-Type: application/json' \
    -d "{\"username\":\"${ADMIN_USER}\",\"password\":\"${ADMIN_PASSWORD}\"}")"
  assert_ok "${response}"
  parse_json 'import json,sys; print(json.load(sys.stdin)["data"]["accessToken"])' <<< "${response}"
}

switch_project() {
  local token="$1"
  local response
  response="$(curl -sS -X POST "${BASE_URL}/api/core/projects/${PROJECT_ID}:switch" \
    -H "Authorization: Bearer ${token}")"
  assert_ok "${response}"
  parse_json 'import json,sys; print(json.load(sys.stdin)["data"]["accessToken"])' <<< "${response}"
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

cache_name_for() {
  local file_id="$1"
  local file_name="$2"
  python3 - "$file_id" "$file_name" <<'PY'
import pathlib, re, sys
file_id = sys.argv[1]
name = sys.argv[2] or ""
suffix = pathlib.Path(name).suffix.lower()
if not suffix or not re.fullmatch(r"\.[a-z0-9]{1,12}", suffix):
    suffix = ".bin"
print(f"file-{file_id}{suffix}")
PY
}

remote_file_size() {
  local remote_path="$1"
  ssh -o BatchMode=yes -o ConnectTimeout=8 "${REMOTE_HOST}" bash -s -- "${remote_path}" <<'REMOTE'
set -euo pipefail
remote_path="$1"
if [[ -f "${remote_path}" ]]; then
  stat -c %s "${remote_path}"
else
  echo -1
fi
REMOTE
}

current_cache_bytes() {
  ssh -o BatchMode=yes -o ConnectTimeout=8 "${REMOTE_HOST}" bash -s -- "${REMOTE_CACHE_ROOT}" <<'REMOTE'
set -euo pipefail
cache_root="$1"
du -sb "${cache_root}" 2>/dev/null | awk '{print $1}' || echo 0
REMOTE
}

select_candidates() {
  if [[ -n "${FILE_IDS}" ]]; then
    local clean_ids
    clean_ids="$(python3 - "${FILE_IDS}" <<'PY'
import re, sys
ids = [item for item in re.split(r"[,\s]+", sys.argv[1].strip()) if item]
ids = [item for item in ids if re.fullmatch(r"\d+", item)]
print(",".join(ids) if ids else "0")
PY
)"
    mysql_exec "
SELECT id, original_name, size_bytes
FROM data_file_resources
WHERE deleted = 0
  AND project_id = ${PROJECT_ID}
  AND size_bytes > 0
  AND id IN (${clean_ids})
ORDER BY FIELD(id, ${clean_ids});
"
    return
  fi
  mysql_exec "
SELECT id, original_name, size_bytes
FROM data_file_resources
WHERE deleted = 0
  AND project_id = ${PROJECT_ID}
  AND size_bytes > 0
ORDER BY
  CASE file_kind
    WHEN 'MODEL' THEN 0
    WHEN 'DRAWING' THEN 1
    WHEN 'PRESENTATION' THEN 2
    WHEN 'DOCUMENT' THEN 3
    ELSE 4
  END,
  size_bytes DESC,
  id ASC;
"
}

printf '=== REMOTE-DEMO-3: cache project %s showcase files to cloud ===\n' "${PROJECT_CODE}"

ssh -o BatchMode=yes -o ConnectTimeout=8 "${REMOTE_HOST}" bash -s -- "${REMOTE_CACHE_ROOT}" <<'REMOTE'
set -euo pipefail
cache_root="$1"
mkdir -p "${cache_root}"
chmod 755 "${cache_root}"
REMOTE
pass "云端缓存目录可用"

token="$(login)"
token="$(switch_project "${token}")"
pass "管理员登录并切换项目成功"

existing_bytes="$(current_cache_bytes)"
cached_now=0
skipped_now=0
failed_now=0
planned_bytes="${existing_bytes}"

while IFS=$'\t' read -r file_id file_name size_bytes; do
  if [[ -z "${file_id:-}" || -z "${size_bytes:-}" ]]; then
    continue
  fi
  if (( planned_bytes + size_bytes > MAX_CACHE_BYTES )); then
    continue
  fi
  cache_name="$(cache_name_for "${file_id}" "${file_name}")"
  remote_dir="${REMOTE_CACHE_ROOT}/${file_id}"
  remote_path="${remote_dir}/${cache_name}"
  remote_size="$(remote_file_size "${remote_path}")"
  if [[ "${remote_size}" == "${size_bytes}" ]]; then
    skipped_now=$((skipped_now + 1))
    planned_bytes=$((planned_bytes + size_bytes))
    continue
  fi

  ticket_response="$(api_post "${token}" "/api/data-steward/assets/files/${file_id}/access-tickets" '{"action":"DOWNLOAD"}' || true)"
  if ! assert_ok "${ticket_response}" 2>/dev/null; then
    fail "fileId=${file_id} 下载票据创建失败"
    failed_now=$((failed_now + 1))
    continue
  fi
  access_url="$(parse_json 'import json,sys; print(json.load(sys.stdin)["data"]["accessUrl"])' <<< "${ticket_response}")"
  if [[ "${access_url}" == http* ]]; then
    source_url="${access_url}"
  else
    source_url="${LOCAL_BACKEND_FROM_CLOUD}${access_url}"
  fi

  if ssh -o BatchMode=yes -o ConnectTimeout=8 "${REMOTE_HOST}" bash -s -- "${remote_dir}" "${remote_path}" "${source_url}" "${size_bytes}" <<'REMOTE'
set -euo pipefail
remote_dir="$1"
remote_path="$2"
source_url="$3"
size_bytes="$4"
mkdir -p "${remote_dir}"
chmod 755 "${remote_dir}"
curl -fsSL --connect-timeout 10 --max-time 1800 "${source_url}" -o "${remote_path}.part"
test "$(stat -c %s "${remote_path}.part")" -eq "${size_bytes}"
mv "${remote_path}.part" "${remote_path}"
chmod 644 "${remote_path}"
REMOTE
  then
    cached_now=$((cached_now + 1))
    planned_bytes=$((planned_bytes + size_bytes))
    pass "fileId=${file_id} 已缓存到云端"
  else
    ssh -o BatchMode=yes -o ConnectTimeout=8 "${REMOTE_HOST}" bash -s -- "${remote_path}.part" <<'REMOTE' >/dev/null 2>&1 || true
set -euo pipefail
rm -f "$1"
REMOTE
    failed_now=$((failed_now + 1))
    fail "fileId=${file_id} 云端缓存失败"
  fi
done < <(select_candidates)

final_bytes="$(current_cache_bytes)"
printf 'REMOTE_DEMO3_CACHE_SUMMARY projectId=%s cachedNow=%s skipped=%s failed=%s cacheBytesBefore=%s cacheBytesAfter=%s maxCacheBytes=%s\n' \
  "${PROJECT_ID}" "${cached_now}" "${skipped_now}" "${failed_now}" "${existing_bytes}" "${final_bytes}" "${MAX_CACHE_BYTES}"

if (( failed_now > 0 )); then
  fail "存在云端缓存失败项"
fi

printf 'REMOTE-DEMO-3 RESULT: PASS=%s FAIL=%s\n' "${PASS_COUNT}" "${FAIL_COUNT}"
if (( FAIL_COUNT > 0 )); then
  exit 1
fi
